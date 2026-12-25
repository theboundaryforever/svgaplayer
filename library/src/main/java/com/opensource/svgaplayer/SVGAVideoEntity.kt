package com.opensource.svgaplayer

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.opensource.svgaplayer.bitmap.ImageBounds
import com.opensource.svgaplayer.bitmap.SVGABitmapByteArrayDecoder
import com.opensource.svgaplayer.bitmap.SVGABitmapFileDecoder
import com.opensource.svgaplayer.bitmap.SVGABitmapPool
import com.opensource.svgaplayer.entities.SVGAAudioEntity
import com.opensource.svgaplayer.entities.SVGAVideoSpriteEntity
import com.opensource.svgaplayer.proto.AudioEntity
import com.opensource.svgaplayer.proto.MovieEntity
import com.opensource.svgaplayer.proto.MovieParams
import com.opensource.svgaplayer.utils.SVGARect
import com.opensource.svgaplayer.utils.log.LogUtils
import okio.ByteString
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.collections.ArrayList
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Created by PonyCui on 16/6/18.
 */
class SVGAVideoEntity {

    private val TAG = "SVGAVideoEntity"

    var antiAlias = true
    var movieItem: MovieEntity? = null

    var videoSize = SVGARect(0.0, 0.0, 0.0, 0.0)
        private set

    var FPS = 15
        private set

    var frames: Int = 0
        private set

    internal var spriteList: List<SVGAVideoSpriteEntity> = emptyList()
    internal var audioList: List<SVGAAudioEntity> = emptyList()
    internal var soundPool: SoundPool? = null
    private var soundCallback: SVGASoundManager.SVGASoundCallBack? = null
    internal var imageMap = HashMap<String, Bitmap>()
    private val imageLock = Any()
    private val visibilityByKey = HashMap<String, BitSet>()
    private var imageVisibility = emptyMap<String, BitSet>()
    private var retainedBudget = 1
    private var imageTargets = emptyMap<String, Pair<Int, Int>>()
    private var mCacheDir: File
    private var mFrameHeight = 0
    private var mFrameWidth = 0
    private val decodeLock = Any()
    private val decodeWaiters = ArrayList<() -> Unit>()
    private var decoding = false
    private var imagesDecoded = false
    private var requestedWidth = 0
    private var requestedHeight = 0
    private var pendingMovieImages: Map<String, ByteString>? = null
    private var pendingJsonImages: JSONObject? = null
    private var mPlayCallback: SVGAParser.PlayCallback?=null
    private lateinit var mCallback: () -> Unit
    private val refCount = AtomicInteger(0)
    private val recycled = AtomicBoolean(false)

    fun retain(): Boolean {
        if (recycled.get()) return false
        refCount.incrementAndGet()
        if (recycled.get()) {
            release()
            return false
        }
        return true
    }

    fun release() {
        while (true) {
            val current = refCount.get()
            if (current <= 0) return
            if (refCount.compareAndSet(current, current - 1)) {
                if (current == 1) recycleResources()
                return
            }
        }
    }

    fun estimateSize(): Int = max(retainedBudget, imageByteCount()).coerceAtLeast(1)

    fun imageByteCount(): Int {
        synchronized(imageLock) {
            var bytes = 0
            imageMap.values.forEach { bitmap ->
                if (!bitmap.isRecycled) {
                    bytes += bitmap.allocationByteCount
                }
            }
            return bytes
        }
    }

    internal fun bitmapFor(key: String): Bitmap? {
        synchronized(imageLock) {
            return imageMap[key]
        }
    }

    /**
     * 图片在解析阶段已全部解码，播放期间不需要再做任何按帧的加载或释放。
     * 保留这个空实现是为了兼容 SGVADrawer 每帧的调用点，避免再引入
     * 「异步解码完没人触发重绘」「后台淘汰和正在绘制的帧抢 Bitmap」这类问题。
     */
    internal fun onFrame(frameIndex: Int) {
        // no-op: 所有 Bitmap 已在 loadImages 中解码完成
    }

    constructor(json: JSONObject, cacheDir: File) : this(json, cacheDir, 0, 0)

    constructor(json: JSONObject, cacheDir: File, frameWidth: Int, frameHeight: Int) {
        mFrameWidth = frameWidth
        mFrameHeight = frameHeight
        mCacheDir = cacheDir
        val movieJsonObject = json.optJSONObject("movie") ?: return
        setupByJson(movieJsonObject)
        resetSprites(json)
        if (frameWidth > 0 && frameHeight > 0) {
            try {
                parserImages(json)
            } catch (e: Exception) {
                e.printStackTrace()
            } catch (e: OutOfMemoryError) {
                e.printStackTrace()
            }
            imagesDecoded = true
        } else {
            pendingJsonImages = json.optJSONObject("images")?.takeIf { it.length() > 0 }
            imagesDecoded = pendingJsonImages == null
        }
    }

    private fun setupByJson(movieObject: JSONObject) {
        movieObject.optJSONObject("viewBox")?.let { viewBoxObject ->
            val width = viewBoxObject.optDouble("width", 0.0)
            val height = viewBoxObject.optDouble("height", 0.0)
            videoSize = SVGARect(0.0, 0.0, width, height)
        }
        FPS = movieObject.optInt("fps", 20)
        frames = movieObject.optInt("frames", 0)
    }

    constructor(entity: MovieEntity, cacheDir: File) : this(entity, cacheDir, 0, 0)

    constructor(entity: MovieEntity, cacheDir: File, frameWidth: Int, frameHeight: Int) {
        this.mFrameWidth = frameWidth
        this.mFrameHeight = frameHeight
        this.mCacheDir = cacheDir
        entity.params?.let(this::setupByMovie)
        resetSprites(entity)
        if (frameWidth > 0 && frameHeight > 0) {
            try {
                parserImages(entity)
            } catch (e: Exception) {
                e.printStackTrace()
            } catch (e: OutOfMemoryError) {
                e.printStackTrace()
            }
            imagesDecoded = true
        } else {
            pendingMovieImages = entity.images?.takeIf { it.isNotEmpty() }
            imagesDecoded = pendingMovieImages == null
        }
        this.movieItem = withoutImageBytes(entity)
    }

    private fun setupByMovie(movieParams: MovieParams) {
        val width = (movieParams.viewBoxWidth ?: 0.0f).toDouble()
        val height = (movieParams.viewBoxHeight ?: 0.0f).toDouble()
        videoSize = SVGARect(0.0, 0.0, width, height)
        FPS = movieParams.fps ?: 20
        frames = movieParams.frames ?: 0
    }

    internal fun prepare(callback: () -> Unit, playCallback: SVGAParser.PlayCallback?) {
        mCallback = callback
        mPlayCallback = playCallback
        if (movieItem == null) {
            finishPrepare()
        } else {
            setupAudios(movieItem!!) {
                finishPrepare()
            }
        }
    }

    private fun finishPrepare() {
        movieItem = null
        mCallback()
    }

    private fun parserImages(json: JSONObject) {
        val imgJson = json.optJSONObject("images") ?: return
        val sources = ArrayList<ImageSource>()
        imgJson.keys().forEach { imgKey ->
            val request = decodeRequest(imgKey) ?: return@forEach
            val filePath = generateBitmapFilePath(imgJson[imgKey].toString(), imgKey)
            if (filePath.isEmpty()) {
                return@forEach
            }
            val storeKey = bitmapKey(imgKey)
            val header = readFileHeader(filePath)
            sources.add(
                ImageSource(
                    storeKey,
                    null,
                    filePath,
                    request.first,
                    request.second,
                    imageConfig(header),
                    header?.width ?: 0,
                    header?.height ?: 0,
                    imageVisibility[storeKey] ?: BitSet()
                )
            )
        }
        loadImages(sources)
    }

    private fun generateBitmapFilePath(imgName: String, imgKey: String): String {
        val path = mCacheDir.absolutePath + "/" + imgName
        val path1 = "$path.png"
        val path2 = mCacheDir.absolutePath + "/" + imgKey + ".png"

        return when {
            File(path).exists() -> path
            File(path1).exists() -> path1
            File(path2).exists() -> path2
            else -> ""
        }
    }

    private fun readFileHeader(filePath: String): ImageBounds.Header? {
        return try {
            File(filePath).inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                val read = input.read(buffer)
                if (read <= 0) null else ImageBounds.read(buffer, read)
            }
        } catch (error: Exception) {
            null
        }
    }

    private fun imageConfig(header: ImageBounds.Header?): Bitmap.Config {
        return if (header == null || header.hasAlpha) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
    }

    /**
     * 调用方没传解码尺寸时，图片先留着。控件绑上来之后按控件像素解，
     * 麦位头饰就不会按画布长边顶到 720。
     * 已经解过的实体直接复用，避免同一个缓存对象按两个尺寸各解一份。
     */
    internal fun decodeForView(width: Int, height: Int, onReady: () -> Unit) {
        val (targetWidth, targetHeight) = capToMaxSide(width.coerceAtLeast(1), height.coerceAtLeast(1))
        val start = synchronized(decodeLock) {
            if (imagesDecoded) {
                0
            } else {
                decodeWaiters.add(onReady)
                if (targetWidth > requestedWidth) requestedWidth = targetWidth
                if (targetHeight > requestedHeight) requestedHeight = targetHeight
                if (decoding) {
                    1
                } else {
                    decoding = true
                    2
                }
            }
        }
        when (start) {
            0 -> dispatchReady(listOf(onReady))
            2 -> viewDecodeExecutor.execute { runDeferredDecode() }
        }
    }

    private fun runDeferredDecode() {
        val (width, height) = synchronized(decodeLock) { requestedWidth to requestedHeight }
        mFrameWidth = width
        mFrameHeight = height
        imageTargets = buildImageTargets()
        measureBudget()
        try {
            pendingMovieImages?.let { parserImages(it) }
            if (pendingMovieImages == null) {
                pendingJsonImages?.let { images ->
                    parserImages(JSONObject().put("images", images))
                }
            }
        } catch (error: Exception) {
            error.printStackTrace()
        } catch (error: OutOfMemoryError) {
            error.printStackTrace()
        }
        val waiters = synchronized(decodeLock) {
            imagesDecoded = true
            decoding = false
            pendingMovieImages = null
            pendingJsonImages = null
            val copy = decodeWaiters.toList()
            decodeWaiters.clear()
            copy
        }
        dispatchReady(waiters)
    }

    private fun dispatchReady(callbacks: List<() -> Unit>) {
        if (callbacks.isEmpty()) return
        if (Looper.myLooper() == Looper.getMainLooper()) {
            callbacks.forEach { it.invoke() }
        } else {
            mainHandler.post { callbacks.forEach { it.invoke() } }
        }
    }

    private fun capToMaxSide(width: Int, height: Int): Pair<Int, Int> {
        val longSide = max(width, height)
        if (longSide <= MAX_DECODE_SIDE) return width to height
        val scale = MAX_DECODE_SIDE.toFloat() / longSide.toFloat()
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    private fun displaySize(): Pair<Int, Int> {
        val sourceWidth = if (mFrameWidth > 0) mFrameWidth else videoSize.width.toInt()
        val sourceHeight = if (mFrameHeight > 0) mFrameHeight else videoSize.height.toInt()
        if (sourceWidth <= 0 || sourceHeight <= 0) return MAX_DECODE_SIDE to MAX_DECODE_SIDE
        val longSide = maxOf(sourceWidth, sourceHeight)
        if (longSide <= MAX_DECODE_SIDE) return sourceWidth to sourceHeight
        val scale = MAX_DECODE_SIDE.toFloat() / longSide.toFloat()
        return (sourceWidth * scale).toInt().coerceAtLeast(1) to (sourceHeight * scale).toInt().coerceAtLeast(1)
    }

    private fun decodeRequest(imageKey: String): Pair<Int, Int>? {
        if (imageTargets.isEmpty()) return displaySize()
        return imageTargets[bitmapKey(imageKey)]
    }

    private fun bitmapKey(imageKey: String): String {
        return if (imageKey.endsWith(".matte")) imageKey.substring(0, imageKey.length - 6) else imageKey
    }

    /**
     * 按元素在画面上的最大像素解码。小图标不再按整页尺寸占用内存。
     * 没有可用布局时返回空表，调用方退回整页尺寸。
     */
    private fun buildImageTargets(): Map<String, Pair<Int, Int>> {
        val (viewWidth, viewHeight) = displaySize()
        val canvasWidth = videoSize.width
        val canvasHeight = videoSize.height
        if (spriteList.isEmpty() || canvasWidth <= 0.0 || canvasHeight <= 0.0) {
            imageVisibility = emptyMap()
            return emptyMap()
        }
        val scaleX = viewWidth / canvasWidth
        val scaleY = viewHeight / canvasHeight
        val result = HashMap<String, Pair<Int, Int>>()
        val visibility = HashMap<String, BitSet>()
        spriteList.forEach spriteLoop@{ sprite ->
            val key = sprite.imageKey ?: return@spriteLoop
            if (key.isEmpty()) return@spriteLoop
            val storeKey = bitmapKey(key)
            val isMatte = key.endsWith(".matte")
            sprite.frames.forEachIndexed frameLoop@{ frameIndex, frame ->
                if (!isMatte && frame.alpha <= 0.0) return@frameLoop
                val frameScaleX = hypot(frame.transformA.toDouble(), frame.transformB.toDouble())
                val frameScaleY = hypot(frame.transformC.toDouble(), frame.transformD.toDouble())
                val width = (frame.layout.width * frameScaleX * scaleX).toInt()
                val height = (frame.layout.height * frameScaleY * scaleY).toInt()
                if (width <= 0 || height <= 0) return@frameLoop
                visibility.getOrPut(storeKey) { BitSet() }.set(frameIndex)
                val targetWidth = width.coerceAtMost(viewWidth).coerceAtLeast(1)
                val targetHeight = height.coerceAtMost(viewHeight).coerceAtLeast(1)
                val previous = result[storeKey]
                result[storeKey] = if (previous == null) {
                    targetWidth to targetHeight
                } else {
                    maxOf(previous.first, targetWidth) to maxOf(previous.second, targetHeight)
                }
            }
        }
        imageVisibility = visibility
        return result
    }

    private fun parserImages(obj: MovieEntity) {
        val images = obj.images ?: return
        parserImages(images)
    }

    private fun parserImages(images: Map<String, ByteString>) {
        val sources = ArrayList<ImageSource>()
        images.forEach { (key, value) ->
            val request = decodeRequest(key) ?: return@forEach
            val bytes = value.toDecodeBytes()
            if (bytes.size < 4 || isAudioBytes(bytes)) {
                return@forEach
            }
            val header = ImageBounds.read(bytes)
            val filePath = try {
                generateBitmapFilePath(value.utf8(), key)
            } catch (error: Exception) {
                ""
            }
            sources.add(
                ImageSource(
                    key,
                    bytes,
                    filePath,
                    request.first,
                    request.second,
                    imageConfig(header),
                    header?.width ?: 0,
                    header?.height ?: 0,
                    imageVisibility[bitmapKey(key)] ?: BitSet()
                )
            )
        }
        loadImages(sources)
    }

    private fun withoutImageBytes(entity: MovieEntity): MovieEntity? {
        val audios = entity.audios
        if (audios.isNullOrEmpty()) return null
        val audioImages = HashMap<String, ByteString>()
        entity.images?.forEach { (key, value) ->
            if (value.size >= 3 && isAudioPrefix(value)) {
                audioImages[key] = value
            }
        }
        return MovieEntity(entity.version, entity.params, audioImages, emptyList(), audios)
    }

    private fun isAudioPrefix(value: ByteString): Boolean {
        val first = value[0].toInt()
        val second = value[1].toInt()
        val third = value[2].toInt()
        val id3 = first == 73 && second == 68 && third == 51
        val mp3 = first == -1 && second == -5 && third == -108
        return id3 || mp3
    }

    private fun logImageMemory(total: Int, startedMs: Long) {
        val resident: Int
        val bitmapBytes: Int
        synchronized(imageLock) {
            resident = imageMap.size
            bitmapBytes = imageMap.values.sumOf { bitmap ->
                if (bitmap.isRecycled) 0 else bitmap.allocationByteCount
            }
        }
        val elapsed = SystemClock.elapsedRealtime() - startedMs
        LogUtils.info(
            TAG,
            "images=$total, resident=$resident, bitmapBytes=$bitmapBytes, imageDecodeMs=$elapsed"
        )
    }

    private fun ByteString.toDecodeBytes(): ByteArray {
        val buffer = asByteBuffer()
        if (buffer.hasArray()) {
            val array = buffer.array()
            val start = buffer.arrayOffset() + buffer.position()
            val length = buffer.remaining()
            if (start == 0 && length == array.size) return array
            return array.copyOfRange(start, start + length)
        }
        return toByteArray()
    }

    private fun resetSprites(json: JSONObject) {
        val mutableList: MutableList<SVGAVideoSpriteEntity> = mutableListOf()
        json.optJSONArray("sprites")?.let { item ->
            for (i in 0 until item.length()) {
                item.optJSONObject(i)?.let { entryJson ->
                    mutableList.add(SVGAVideoSpriteEntity(entryJson))
                }
            }
        }
        spriteList = mutableList.toList()
        imageTargets = buildImageTargets()
        measureBudget()
    }

    private fun resetSprites(entity: MovieEntity) {
        spriteList = entity.sprites?.map {
            return@map SVGAVideoSpriteEntity(it)
        } ?: listOf()
        imageTargets = buildImageTargets()
        measureBudget()
    }

    private fun setupAudios(entity: MovieEntity, completionBlock: () -> Unit) {
        if (entity.audios == null || entity.audios.isEmpty()) {
            run(completionBlock)
            return
        }
        setupSoundPool(entity, completionBlock)
        val audiosFileMap = generateAudioFileMap(entity)
        //repair when audioEntity error can not callback
        //如果audiosFileMap为空 soundPool?.load 不会走 导致 setOnLoadCompleteListener 不会回调 导致外层prepare不回调卡住
        if (audiosFileMap.size == 0) {
            run(completionBlock)
            return
        }
        this.audioList = entity.audios.map { audio ->
            return@map createSvgaAudioEntity(audio, audiosFileMap)
        }
    }

    private fun createSvgaAudioEntity(audio: AudioEntity, audiosFileMap: HashMap<String, File>): SVGAAudioEntity {
        val item = SVGAAudioEntity(audio)
        val startTime = (audio.startTime ?: 0).toDouble()
        val totalTime = (audio.totalTime ?: 0).toDouble()
        if (totalTime.toInt() == 0) {
            // 除数不能为 0
            return item
        }
        // 直接回调文件,后续播放都不走
        mPlayCallback?.let {
            val fileList: MutableList<File> = ArrayList()
            audiosFileMap.forEach { entity ->
                fileList.add(entity.value)
            }
            it.onPlay(fileList)
            mCallback()
            return item
        }

        audiosFileMap[audio.audioKey]?.let { file ->
            FileInputStream(file).use {
                val length = it.available().toDouble()
                val offset = ((startTime / totalTime) * length).toLong()
                if (SVGASoundManager.isInit()) {
                    item.soundID = SVGASoundManager.load(soundCallback,
                            it.fd,
                            offset,
                            length.toLong(),
                            1)
                } else {
                    item.soundID = soundPool?.load(it.fd, offset, length.toLong(), 1)
                }
            }
        }
        return item
    }

    private fun generateAudioFile(audioCache: File, value: ByteArray): File {
        audioCache.createNewFile()
        FileOutputStream(audioCache).write(value)
        return audioCache
    }

    private fun generateAudioFileMap(entity: MovieEntity): HashMap<String, File> {
        val audiosDataMap = generateAudioMap(entity)
        val audiosFileMap = HashMap<String, File>()
        if (audiosDataMap.count() > 0) {
            audiosDataMap.forEach {
                val audioCache = SVGACache.buildAudioFile(it.key)
                audiosFileMap[it.key] =
                        audioCache.takeIf { file -> file.exists() } ?: generateAudioFile(
                                audioCache,
                                it.value
                        )
            }
        }
        return audiosFileMap
    }

    private fun generateAudioMap(entity: MovieEntity): HashMap<String, ByteArray> {
        val audiosDataMap = HashMap<String, ByteArray>()
        entity.images?.entries?.forEach {
            val imageKey = it.key
            val byteArray = it.value.toByteArray()
            if (byteArray.count() < 4) {
                return@forEach
            }
            val fileTag = byteArray.slice(IntRange(0, 3))
            if (fileTag[0].toInt() == 73 && fileTag[1].toInt() == 68 && fileTag[2].toInt() == 51) {
                audiosDataMap[imageKey] = byteArray
            }else if(fileTag[0].toInt() == -1 && fileTag[1].toInt() == -5 && fileTag[2].toInt() == -108){
                audiosDataMap[imageKey] = byteArray
            }
        }
        return audiosDataMap
    }

    private fun setupSoundPool(entity: MovieEntity, completionBlock: () -> Unit) {
        var soundLoaded = 0
        if (!SVGASoundManager.isInit()) {
            SVGASoundManager.init(SHARED_SOUND_STREAMS)
        }
        soundCallback = object : SVGASoundManager.SVGASoundCallBack {
            override fun onVolumeChange(value: Float) {
                SVGASoundManager.setVolume(value, this@SVGAVideoEntity)
            }

            override fun onComplete() {
                soundLoaded++
                if (soundLoaded >= entity.audios.count()) {
                    completionBlock()
                }
            }
        }
        if (SVGASoundManager.isInit()) {
            return
        }
        soundPool = generateSoundPool(entity)
        LogUtils.info("SVGAParser", "pool_start")
        soundPool?.setOnLoadCompleteListener { _, _, _ ->
            LogUtils.info("SVGAParser", "pool_complete")
            soundLoaded++
            if (soundLoaded >= entity.audios.count()) {
                completionBlock()
            }
        }
    }

    private fun generateSoundPool(entity: MovieEntity): SoundPool? {
        return try {
            if (Build.VERSION.SDK_INT >= 21) {
                val attributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                SoundPool.Builder().setAudioAttributes(attributes)
                        .setMaxStreams(12.coerceAtMost(entity.audios.count()))
                        .build()
            } else {
                SoundPool(12.coerceAtMost(entity.audios.count()), AudioManager.STREAM_MUSIC, 0)
            }
        } catch (e: Exception) {
            LogUtils.error(TAG, e)
            null
        }
    }

    fun clear() {
        release()
    }

    private fun recycleResources() {
        if (!recycled.compareAndSet(false, true)) return
        if (SVGASoundManager.isInit()) {
            audioList.forEach {
                it.soundID?.let { id -> SVGASoundManager.unload(id) }
            }
            soundCallback = null
        }
        soundPool?.release()
        soundPool = null
        audioList = emptyList()
        spriteList = emptyList()
        movieItem = null
        pendingMovieImages = null
        pendingJsonImages = null
        val bitmaps = synchronized(imageLock) {
            visibilityByKey.clear()
            val values = imageMap.values.toList()
            imageMap.clear()
            values
        }
        bitmaps.forEach { bitmap ->
            if (!bitmap.isRecycled && !SVGABitmapPool.offer(bitmap)) {
                bitmap.recycle()
            }
        }
    }

    private fun isAudioBytes(bytes: ByteArray): Boolean {
        if (bytes.size < 3) return false
        val id3 = bytes[0].toInt() == 73 && bytes[1].toInt() == 68 && bytes[2].toInt() == 51
        val mp3 = bytes[0].toInt() == -1 && bytes[1].toInt() == -5 && bytes[2].toInt() == -108
        return id3 || mp3
    }

    /**
     * 只解码开头紧接着几帧会出现的图层，其余先留压缩数据，播放靠近时再解（见 [onFrame]）。
     * 不是全程可见的图层都保留一份压缩数据，Bitmap 释放后还能重新解码；
     * 全程可见的图层不保留，省掉这份重复占用。
     */
    /**
     * 图片太多时的总量控制：如果所有图按目标尺寸解码后的总像素超过常驻上限，
     * 说明它们同时出现在画面上时淘汰谁都救不回来，只能按比例整体缩小解码尺寸，
     * 把最坏情况的总常驻压回上限内。图不多的动画不受影响。
     */
    private fun fitSourcesToBudget(sources: List<ImageSource>) {
        var totalBytes = 0L
        sources.forEach { source ->
            if (source.reqWidth <= 0 || source.reqHeight <= 0) return@forEach
            val bytesPerPixel = if (source.config == Bitmap.Config.RGB_565) 2L else 4L
            totalBytes += source.reqWidth.toLong() * source.reqHeight.toLong() * bytesPerPixel
        }
        if (totalBytes <= MAX_RESIDENT_BYTES) return
        val scale = sqrt(MAX_RESIDENT_BYTES.toDouble() / totalBytes.toDouble())
        sources.forEach { source ->
            if (source.reqWidth <= 0 || source.reqHeight <= 0) return@forEach
            source.reqWidth = (source.reqWidth * scale).toInt().coerceAtLeast(1)
            source.reqHeight = (source.reqHeight * scale).toInt().coerceAtLeast(1)
        }
        LogUtils.info(
            TAG,
            "too many images: ${sources.size} images, decoded total would be ${totalBytes / 1024}KB, scaled by $scale"
        )
    }

    /**
     * 所有图片在解析阶段一次性解码完成，播放期间不再动态解码或淘汰。
     * 之前的按帧懒加载会在某些情况下让图层缺失（暂停/单帧步进时异步解码完没人触发重绘、
     * 后台淘汰与正在绘制的帧抢 Bitmap），所以恢复成原始的 eager 语义；
     * 内存控制只在解码前做：按图层实际显示尺寸定解码目标（[buildImageTargets]），
     * 图片太多时整体降分辨率（[fitSourcesToBudget]），把总量压在上限内。
     */
    private fun loadImages(sources: List<ImageSource>) {
        val started = SystemClock.elapsedRealtime()
        if (sources.isEmpty()) {
            logImageMemory(0, started)
            return
        }
        fitSourcesToBudget(sources)
        sources.forEach { source -> visibilityByKey[source.key] = source.visibility }
        val decoded = decodeParallel(sources.map { source -> source.key to { decodeSource(source) } })
        synchronized(imageLock) {
            decoded.forEach { (key, bitmap) -> imageMap[key] = bitmap }
        }
        logImageMemory(sources.size, started)
    }

    private fun decodeSource(source: ImageSource): Bitmap? {
        return decodeImage(
            source.bytes,
            source.filePath,
            source.reqWidth,
            source.reqHeight,
            source.config,
            source.srcWidth,
            source.srcHeight
        )
    }

    private fun decodeImage(
        bytes: ByteArray?,
        filePath: String,
        reqWidth: Int,
        reqHeight: Int,
        config: Bitmap.Config,
        srcWidth: Int,
        srcHeight: Int
    ): Bitmap? {
        if (bytes != null) {
            SVGABitmapByteArrayDecoder.decodeBitmapFrom(bytes, reqWidth, reqHeight, config, srcWidth, srcHeight)?.let {
                return it
            }
        }
        if (filePath.isEmpty()) return null
        return SVGABitmapFileDecoder.decodeBitmapFrom(filePath, reqWidth, reqHeight, config, srcWidth, srcHeight)
    }

    private fun decodeParallel(jobs: List<Pair<String, () -> Bitmap?>>): Map<String, Bitmap> {
        if (jobs.isEmpty()) return emptyMap()
        if (jobs.size == 1) {
            val bitmap = decodeQuietly(jobs[0].second) ?: return emptyMap()
            return mapOf(jobs[0].first to bitmap)
        }
        val result = ConcurrentHashMap<String, Bitmap>()
        val latch = CountDownLatch(jobs.size)
        jobs.forEach { (key, decode) ->
            imageDecodeExecutor.execute {
                try {
                    decodeQuietly(decode)?.let { result[key] = it }
                } finally {
                    latch.countDown()
                }
            }
        }
        try {
            latch.await()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return result
    }

    private fun decodeQuietly(decode: () -> Bitmap?): Bitmap? {
        return try {
            decode()
        } catch (error: Exception) {
            error.printStackTrace()
            null
        } catch (error: OutOfMemoryError) {
            error.printStackTrace()
            null
        }
    }

    private fun visibleIn(bits: BitSet, start: Int, endInclusive: Int): Boolean {
        if (bits.isEmpty) return false
        val lastFrame = frames - 1
        if (lastFrame < 0) return false
        val from = start.coerceAtLeast(0)
        if (from <= lastFrame) {
            val found = bits.nextSetBit(from)
            if (found >= 0 && found <= minOf(endInclusive, lastFrame)) return true
        }
        if (endInclusive >= frames) {
            val found = bits.nextSetBit(0)
            if (found >= 0 && found <= endInclusive - frames) return true
        }
        return false
    }

    /**
     * 预取提前量。逐帧图序列每帧一张新图，窗口有几帧就多常驻几张全屏 Bitmap，
     * 所以只提前几帧——够两路并行解码跑在播放前面即可。
     */
    private fun lookaheadFrames(): Int = (FPS / 4).coerceIn(3, 6)

    private fun measureBudget() {
        if (imageVisibility.isEmpty() || frames <= 0) {
            retainedBudget = 1
            return
        }
        val window = lookaheadFrames()
        val step = (window / 2).coerceAtLeast(1)
        var peak = 0L
        var frame = 0
        while (frame < frames) {
            var sum = 0L
            imageVisibility.forEach { (key, bits) ->
                if (bits.isEmpty || !visibleIn(bits, frame, frame + window)) return@forEach
                val target = imageTargets[key] ?: return@forEach
                sum += target.first.toLong() * target.second.toLong() * 4L
            }
            if (sum > peak) peak = sum
            frame += step
        }
        // 常驻有硬上限，账面峰值也按上限报，保证 Parser 的内存缓存记账不被低估
        retainedBudget = peak.coerceAtMost(MAX_RESIDENT_BYTES.toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
    }

    private class ImageSource(
        val key: String,
        val bytes: ByteArray?,
        val filePath: String,
        var reqWidth: Int,
        var reqHeight: Int,
        val config: Bitmap.Config,
        val srcWidth: Int,
        val srcHeight: Int,
        val visibility: BitSet
    )

    private companion object {
        private const val MAX_DECODE_SIDE = 720

        /** 单个动画所有图片按目标尺寸解码后的总量上限，超过时整体降分辨率（见 fitSourcesToBudget）。 */
        private const val MAX_RESIDENT_BYTES = 24 * 1024 * 1024
        private const val SHARED_SOUND_STREAMS = 4
        private val imageThreadNum = AtomicInteger(0)
        private val imageDecodeExecutor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "SVGA-Bitmap-${imageThreadNum.getAndIncrement()}").apply { isDaemon = true }
        }
        private val viewDecodeExecutor = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "SVGA-ViewDecode-${imageThreadNum.getAndIncrement()}").apply { isDaemon = true }
        }
        private val mainHandler = Handler(Looper.getMainLooper())
    }
}

