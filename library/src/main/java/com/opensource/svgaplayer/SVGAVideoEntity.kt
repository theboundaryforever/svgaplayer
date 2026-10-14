package com.opensource.svgaplayer

import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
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
import java.nio.charset.Charset
import java.util.*
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.collections.ArrayList
import kotlin.math.hypot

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
    private var imageTargets = emptyMap<String, Pair<Int, Int>>()
    private var mCacheDir: File
    private var mFrameHeight = 0
    private var mFrameWidth = 0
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

    fun estimateSize(): Int = imageByteCount().coerceAtLeast(1)

    fun imageByteCount(): Int {
        var bytes = 0
        imageMap.values.forEach { bitmap ->
            if (!bitmap.isRecycled) {
                bytes += bitmap.allocationByteCount
            }
        }
        return bytes
    }

    constructor(json: JSONObject, cacheDir: File) : this(json, cacheDir, 0, 0)

    constructor(json: JSONObject, cacheDir: File, frameWidth: Int, frameHeight: Int) {
        mFrameWidth = frameWidth
        mFrameHeight = frameHeight
        mCacheDir = cacheDir
        val movieJsonObject = json.optJSONObject("movie") ?: return
        setupByJson(movieJsonObject)
        resetSprites(json)
        try {
            parserImages(json)
        } catch (e: Exception) {
            e.printStackTrace()
        } catch (e: OutOfMemoryError) {
            e.printStackTrace()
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
        try {
            parserImages(entity)
        } catch (e: Exception) {
            e.printStackTrace()
        } catch (e: OutOfMemoryError) {
            e.printStackTrace()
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
        imgJson.keys().forEach { imgKey ->
            val request = decodeRequest(imgKey) ?: return@forEach
            val filePath = generateBitmapFilePath(imgJson[imgKey].toString(), imgKey)
            if (filePath.isEmpty()) {
                return
            }
            val bitmapKey = imgKey.replace(".matte", "")
            val bitmap = createBitmap(filePath, request)
            if (bitmap != null) {
                imageMap[bitmapKey] = bitmap
            }
        }
        logImageMemory()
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

    private fun createBitmap(filePath: String, request: Pair<Int, Int>): Bitmap? {
        val config = if (fileHasAlpha(filePath)) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        return SVGABitmapFileDecoder.decodeBitmapFrom(filePath, request.first, request.second, config)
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
        if (spriteList.isEmpty() || canvasWidth <= 0.0 || canvasHeight <= 0.0) return emptyMap()
        val scaleX = viewWidth / canvasWidth
        val scaleY = viewHeight / canvasHeight
        val matrix = FloatArray(9)
        val result = HashMap<String, Pair<Int, Int>>()
        spriteList.forEach spriteLoop@{ sprite ->
            val key = sprite.imageKey ?: return@spriteLoop
            if (key.isEmpty()) return@spriteLoop
            val storeKey = bitmapKey(key)
            val isMatte = key.endsWith(".matte")
            sprite.frames.forEach frameLoop@{ frame ->
                if (!isMatte && frame.alpha <= 0.0) return@frameLoop
                frame.transform.getValues(matrix)
                val frameScaleX = hypot(matrix[0].toDouble(), matrix[3].toDouble())
                val frameScaleY = hypot(matrix[1].toDouble(), matrix[4].toDouble())
                val width = (frame.layout.width * frameScaleX * scaleX).toInt()
                val height = (frame.layout.height * frameScaleY * scaleY).toInt()
                if (width <= 0 || height <= 0) return@frameLoop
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
        return result
    }

    private fun parserImages(obj: MovieEntity) {
        obj.images?.entries?.forEach { entry ->
            val request = decodeRequest(entry.key) ?: return@forEach
            val bytes = entry.value.toDecodeBytes()
            if (bytes.size < 4 || isAudioBytes(bytes)) {
                return@forEach
            }
            val filePath = generateBitmapFilePath(entry.value.utf8(), entry.key)
            createBitmap(bytes, filePath, request)?.let { bitmap ->
                imageMap[entry.key] = bitmap
            }
        }
        logImageMemory()
    }

    private fun createBitmap(byteArray: ByteArray, filePath: String, request: Pair<Int, Int>): Bitmap? {
        val config = if (imageHasAlpha(byteArray)) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
        val bitmap = SVGABitmapByteArrayDecoder.decodeBitmapFrom(byteArray, request.first, request.second, config)
        return bitmap ?: createBitmap(filePath, request)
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

    private fun logImageMemory() {
        LogUtils.info(TAG, "decoded images=${imageMap.size}, bitmapBytes=${imageByteCount()}")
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
    }

    private fun resetSprites(entity: MovieEntity) {
        spriteList = entity.sprites?.map {
            return@map SVGAVideoSpriteEntity(it)
        } ?: listOf()
        imageTargets = buildImageTargets()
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
        val bitmaps = imageMap.values.toList()
        imageMap.clear()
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

    private fun imageHasAlpha(bytes: ByteArray): Boolean {
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) return false
        if (!isPng(bytes) || bytes.size < 26) return true
        val colorType = bytes[25].toInt() and 0xFF
        if (colorType == 4 || colorType == 6 || colorType == 3) return true
        return pngHasTrns(bytes)
    }

    private fun fileHasAlpha(filePath: String): Boolean {
        return try {
            File(filePath).inputStream().use { input ->
                val header = ByteArray(64 * 1024)
                val read = input.read(header)
                if (read <= 0) true else imageHasAlpha(header.copyOf(read))
            }
        } catch (error: Exception) {
            true
        }
    }

    private fun isPng(bytes: ByteArray): Boolean {
        return bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
    }

    private fun pngHasTrns(bytes: ByteArray): Boolean {
        var offset = 8
        val limit = minOf(bytes.size, 64 * 1024)
        while (offset + 8 <= limit) {
            val length = readPngInt(bytes, offset)
            if (length < 0 || offset + 8 + length > limit) return false
            val type = String(bytes, offset + 4, 4, Charset.forName("US-ASCII"))
            if (type == "tRNS") return true
            if (type == "IDAT" || type == "IEND") return false
            offset += 12 + length
        }
        return false
    }

    private fun readPngInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }

    private companion object {
        private const val MAX_DECODE_SIDE = 720
        private const val SHARED_SOUND_STREAMS = 4
    }
}

