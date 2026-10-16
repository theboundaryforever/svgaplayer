package com.opensource.svgaplayer

import android.R.attr.height
import android.R.attr.width
import android.content.Context
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import com.opensource.svgaplayer.bitmap.SVGABitmapPool
import com.opensource.svgaplayer.utils.log.LogUtils
import okhttp3.*
import org.json.JSONObject
import java.io.*
import java.net.URL
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.InflaterInputStream
import java.util.zip.ZipInputStream

/**
 * SVGAParser - 优化与 OOM 防护版本
 *
 * 改进点见上方注释。
 */
class SVGAParser(context: Context?) {

    private var mContext = context?.applicationContext

    init {
        logD("SVGAParser Initializing...")
        mContext?.let {
            SVGACache.onCreate(it)
            logD("SVGA Cache Dir: ${it.cacheDir.absolutePath}")
        }
    }

    fun init(context: Context) {
        logD("SVGAParser re-initializing with new context.")
        this.mContext = context.applicationContext
        SVGACache.onCreate(context)
        val lowRam = isLowRamDevice(mContext)
        setDecodeConcurrency(if (lowRam) 1 else DECODE_THREADS)
        setMemoryCacheSize(if (lowRam) 6 * 1024 * 1024 else 12 * 1024 * 1024)
    }

    @Volatile
    private var mFrameWidth = 0

    @Volatile
    private var mFrameHeight = 0

    interface ParseCompletion {
        fun onComplete(videoItem: SVGAVideoEntity)
        fun onError()
    }

    interface PlayCallback {
        fun onPlay(file: List<File>)
    }

    private val fileLockMap = ConcurrentHashMap<String, Any>()
    private val downloadTasks = ConcurrentHashMap<String, MutableList<() -> Unit>>()

    // FileDownloader 支持并发与取消
    class FileDownloader(private val maxConcurrent: Int = 3) {
        private val client: OkHttpClient = OkHttpClient.Builder().retryOnConnectionFailure(true).build()
        private val semaphore = Semaphore(maxConcurrent)
        private val runningCalls = ConcurrentHashMap<String, Call>()

        /**
         * 开始下载，返回一个可调用的取消 lambda（类型: (() -> Unit)?）
         */
        fun download(
            url: String,
            cacheFile: File,
            onSuccess: (File) -> Unit,
            onFailure: (Exception) -> Unit
        ): (() -> Unit)? {
            // 取消标志（局部变量）
            @Suppress("LocalVariableName") // 只是为了避免 IDE 警告（可移除）
            var cancelled = false

            // 明确声明 cancelBlock 类型，避免类型推断歧义
            val cancelBlock: () -> Unit = {
                cancelled = true
                runningCalls[url]?.cancel()
            }

            // 获取信号量，若被中断则回调失败
            try {
                semaphore.acquire()
            } catch (ie: InterruptedException) {
                onFailure(ie)
                return null
            }

            val request = Request.Builder().url(url).build()
            val call = client.newCall(request)
            runningCalls[url] = call

            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    runningCalls.remove(url)
                    try {
                        semaphore.release()
                    } catch (_: Throwable) {}
                    if (!cancelled) {
                        try { cacheFile.delete() } catch (_: Throwable) {}
                        onFailure(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    runningCalls.remove(url)
                    try {
                        semaphore.release()
                    } catch (_: Throwable) {}
                    if (cancelled) {
                        try { cacheFile.delete() } catch (_: Throwable) {}
                        return
                    }
                    try {
                        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                        val tmpFile = File(cacheFile.absolutePath + ".tmp")
                        response.body?.byteStream()?.buffered()?.use { input ->
                            FileOutputStream(tmpFile).use { output ->
                                input.copyTo(output) // 使用流拷贝，避免一次性读入内存
                            }
                        } ?: throw IOException("Empty response body")
                        // 尝试重命名临时文件到最终文件
                        if (!tmpFile.renameTo(cacheFile)) {
                            // fallback: copy then delete tmp
                            tmpFile.inputStream().use { fis ->
                                FileOutputStream(cacheFile).use { fos ->
                                    fis.copyTo(fos)
                                }
                            }
                            tmpFile.delete()
                        }
                        onSuccess(cacheFile)
                    } catch (e: Exception) {
                        try { cacheFile.delete() } catch (_: Throwable) {}
                        onFailure(e)
                    } finally {
                        try { response.close() } catch (_: Throwable) {}
                    }
                }
            })

            // 正常返回 cancelBlock（方法签名需是 (() -> Unit)?）
            return cancelBlock
        }

        fun cancelAll() {
            runningCalls.values.forEach { try { it.cancel() } catch (_: Throwable) {} }
            runningCalls.clear()
        }
    }

    var fileDownloader = FileDownloader()

    companion object {
        private const val DECODE_THREADS = 1
        private val threadNum = AtomicInteger(0)
        internal val decodeQueue: PriorityBlockingQueue<DecodeTask> = PriorityBlockingQueue()
        private val decodeExecutor: ExecutorService = Executors.newFixedThreadPool(DECODE_THREADS) { runnable ->
            Thread(runnable, "SVGA-Decode-${threadNum.getAndIncrement()}").apply { isDaemon = true }
        }
        internal var threadPoolExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "SVGA-Cache").apply { isDaemon = true }
        }

        private val mainHandler = Handler(Looper.getMainLooper())

        // 所有 SVGAParser 实例共用一份缓存，否则每 new 一个 parser 就多一份上限。
        // 低内存设备在 init 时降到 6MB。
        @Volatile
        private var memoryCache = newMemoryCache(12 * 1024 * 1024)

        private fun newMemoryCache(maxBytes: Int) = object : LruCache<String, SVGAVideoEntity>(maxBytes) {
            override fun sizeOf(key: String, value: SVGAVideoEntity): Int {
                return value.estimateSize().coerceAtMost(maxSize())
            }

            override fun entryRemoved(evicted: Boolean, key: String, oldValue: SVGAVideoEntity, newValue: SVGAVideoEntity?) {
                if (oldValue !== newValue) {
                    oldValue.release()
                }
            }
        }

        private var mShareParser = SVGAParser(null)

        init {
            repeat(DECODE_THREADS) {
                decodeExecutor.execute {
                    while (!Thread.currentThread().isInterrupted) {
                        try {
                            val task = decodeQueue.take()
                            task.owner.decodeFileFlow(task)
                        } catch (interrupted: InterruptedException) {
                            break
                        } catch (error: Throwable) {
                            LogUtils.error("SVGAParser", "decode loop error: ${error.message}")
                        }
                    }
                }
            }
        }

        fun shareParser(): SVGAParser = mShareParser
    }

    fun setFrameSize(frameWidth: Int, frameHeight: Int) {
        logD("Setting frame size to W:$frameWidth, H:$frameHeight")
        mFrameWidth = frameWidth
        mFrameHeight = frameHeight
    }

    data class DecodeTask(
        val owner: SVGAParser,
        val file: File?,
        val inputStream: InputStream?,
        val cacheKey: String,
        val callback: ParseCompletion?,
        val playCallback: PlayCallback?,
        val alias: String?,
        val priority: Int = 0,
        val closeInputStream: Boolean = false,
        val reqWidth: Int = 0,
        val reqHeight: Int = 0
    ) : Comparable<DecodeTask> {
        override fun compareTo(other: DecodeTask) = other.priority - priority
    }

    // 限制并发解码（控制内存峰值）
    private var decodeSemaphore = Semaphore(1)

    // 序列化 prepare 的 semaphore
    private val prepareSemaphore = Semaphore(1)

    // 文件大小上限（保护）：50MB
    private var maxFileSize = 50L * 1024 * 1024

    @JvmOverloads
    fun decodeFromURL(
        url: URL,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        visible: Boolean = true,
        reqWidth: Int = 0,
        reqHeight: Int = 0
    ): (() -> Unit)? {
        logD("decodeFromURL called: ${url.toString()}")
        val cacheKey = SVGACache.buildCacheKey(url.toString())
        val cacheFile = SVGACache.buildSvgaFile(cacheKey)

        cachedEntity(cacheKey, reqWidth, reqHeight)?.let {
            logD("Memory cache hit for URL: ${url.toString()}")
            postComplete(it, callback)
            return null
        }

        if (SVGACache.isCached(cacheKey)) {
            logD("Disk cache hit (isCached) for URL: ${url.toString()}, submitting decode task.")
            submitDecodeTask(
                cacheFile,
                null,
                cacheKey,
                callback,
                playCallback,
                url.toString(),
                if (visible) 10 else 0,
                reqWidth = reqWidth,
                reqHeight = reqHeight
            )
            return null
        }

        synchronized(downloadTasks) {
            if (downloadTasks.containsKey(url.toString())) {
                logD("URL ${url.toString()} is already downloading, adding to wait list.")
                downloadTasks[url.toString()]?.add {
                    submitDecodeTask(
                        cacheFile,
                        null,
                        cacheKey,
                        callback,
                        playCallback,
                        url.toString(),
                        if (visible) 10 else 0,
                        reqWidth = reqWidth,
                        reqHeight = reqHeight
                    )
                }
                return null
            } else {
                logD("Starting new download task for URL: ${url.toString()}")
                downloadTasks[url.toString()] = mutableListOf({
                    submitDecodeTask(
                        cacheFile,
                        null,
                        cacheKey,
                        callback,
                        playCallback,
                        url.toString(),
                        if (visible) 10 else 0,
                        reqWidth = reqWidth,
                        reqHeight = reqHeight
                    )
                })
            }
        }

        return fileDownloader.download(url.toString(), cacheFile, { file ->
            logD("URL download succeeded: ${url.toString()}, invoking ${downloadTasks[url.toString()]?.size ?: 0} waiting tasks.")
            downloadTasks.remove(url.toString())?.forEach { it.invoke() }
        }, { e ->
            logE("URL download failed: ${url.toString()}, error: ${e.message}")
            downloadTasks.remove(url.toString())?.forEach { postError(callback) }
        })
    }

    @JvmOverloads
    fun decodeFromAssets(
        assetName: String,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        visible: Boolean = true,
        reqWidth: Int = 0,
        reqHeight: Int = 0
    ): (() -> Unit)? {
        logD("decodeFromAssets called (Stable InputStream Path): $assetName")
        val context = mContext ?: run {
            logE("Context is null for asset: $assetName")
            postError(callback)
            return null
        }
        val cacheKey = SVGACache.buildCacheKey("file:///assets/$assetName")

        cachedEntity(cacheKey, reqWidth, reqHeight)?.let {
            logD("Memory cache hit for asset: $assetName")
            postComplete(it, callback)
            return null
        }

        // exists() 和 assets.open 都是磁盘 IO，不放在调用方（通常是主线程）
        runIo {
            val cacheDir = SVGACache.buildCacheDir(cacheKey)
            if (cacheDir.exists() && (File(cacheDir, "movie.binary").exists() || File(
                    cacheDir,
                    "movie.spec"
                ).exists())
            ) {
                logD("Assets ZIP cache dir found, submitting decode from disk.")
                submitDecodeTask(
                    File(cacheDir, "movie.binary"),
                    null,
                    cacheKey,
                    callback,
                    playCallback,
                    assetName,
                    if (visible) 10 else 0,
                    reqWidth = reqWidth,
                    reqHeight = reqHeight
                )
                return@runIo
            }

            try {
                val inputStream = context.assets.open(assetName).buffered()
                logD("Assets stream opened and submitting decode task using stable InputStream path.")
                submitDecodeTask(
                    file = null,
                    inputStream = inputStream,
                    cacheKey = cacheKey,
                    callback = callback,
                    playCallback = playCallback,
                    alias = assetName,
                    priority = if (visible) 10 else 0,
                    closeInputStream = true,
                    reqWidth = reqWidth,
                    reqHeight = reqHeight
                )
            } catch (e: Exception) {
                logE("decodeFromAssets failed to open stream: ${e.message}")
                postError(callback)
            }
        }
        return null
    }

    private fun runIo(block: () -> Unit) {
        try {
            threadPoolExecutor.execute(block)
        } catch (rejected: RejectedExecutionException) {
            block()
        }
    }

    @JvmOverloads
    fun decodeFromInputStream(
        inputStream: InputStream,
        cacheKey: String,
        callback: ParseCompletion?,
        closeInputStream: Boolean = false,
        playCallback: PlayCallback? = null,
        alias: String? = null,
        reqWidth: Int = mFrameWidth,
        reqHeight: Int = mFrameHeight
    ) {
        if (mContext == null) {
            logE("在配置 SVGAParser context 前, 无法解析 SVGA 文件。")
            if (closeInputStream) {
                try {
                    inputStream.close()
                } catch (_: Exception) {
                }
            }
            postError(callback)
            return
        }
        logD("================ decode $alias from input stream ================")

        cachedEntity(cacheKey, reqWidth, reqHeight)?.let {
            logD("Memory cache hit for InputStream key: $cacheKey")
            postComplete(it, callback)
            return
        }

        val bufferedStream = if (inputStream.markSupported()) inputStream else BufferedInputStream(inputStream)

        submitDecodeTask(
            file = null,
            inputStream = bufferedStream,
            cacheKey = cacheKey,
            callback = callback,
            playCallback = playCallback,
            alias = alias,
            priority = 10,
            closeInputStream = closeInputStream,
            reqWidth = reqWidth,
            reqHeight = reqHeight
        )

        logD("decodeFromInputStream submitted task for alias: $alias")
    }

    @JvmOverloads
    fun decodeFromURL(
        target: View,
        url: URL,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        visible: Boolean = true
    ): (() -> Unit)? {
        SVGADecodeSize.resolve(target) { width, height ->
            decodeFromURL(url, callback, playCallback, visible, width, height)
        }
        return null
    }

    @JvmOverloads
    fun decodeFromAssets(
        target: View,
        assetName: String,
        callback: ParseCompletion?,
        playCallback: PlayCallback? = null,
        visible: Boolean = true
    ): (() -> Unit)? {
        SVGADecodeSize.resolve(target) { width, height ->
            decodeFromAssets(assetName, callback, playCallback, visible, width, height)
        }
        return null
    }

    @JvmOverloads
    fun decodeFromInputStream(
        target: View,
        inputStream: InputStream,
        cacheKey: String,
        callback: ParseCompletion?,
        closeInputStream: Boolean = false,
        playCallback: PlayCallback? = null,
        alias: String? = null
    ) {
        SVGADecodeSize.resolve(target) { width, height ->
            decodeFromInputStream(
                inputStream,
                cacheKey,
                callback,
                closeInputStream,
                playCallback,
                alias,
                width,
                height
            )
        }
    }

    private fun memoryKey(cacheKey: String, width: Int, height: Int): String {
        if (width <= 0 || height <= 0) return cacheKey
        return "$cacheKey#$width" + "x$height"
    }

    /**
     * 先找同尺寸；找不到时复用已解码的、不小于请求尺寸的同一份动画，避免同一文件按不同 View 尺寸各解一份。
     */
    private fun cachedEntity(cacheKey: String, width: Int, height: Int): SVGAVideoEntity? {
        val cache = memoryCache
        cache.get(memoryKey(cacheKey, width, height))?.let { if (!it.isReleased) return it }
        if (width <= 0 || height <= 0) return null
        val prefix = "$cacheKey#"
        var bestKey: String? = null
        var bestArea = Long.MAX_VALUE
        cache.snapshot().keys.forEach { key ->
            if (!key.startsWith(prefix)) return@forEach
            val size = key.substring(prefix.length).split('x')
            val cachedWidth = size.getOrNull(0)?.toIntOrNull() ?: return@forEach
            val cachedHeight = size.getOrNull(1)?.toIntOrNull() ?: return@forEach
            if (cachedWidth < width || cachedHeight < height) return@forEach
            val area = cachedWidth.toLong() * cachedHeight
            if (area < bestArea) {
                bestArea = area
                bestKey = key
            }
        }
        val key = bestKey ?: return null
        return cache.get(key)?.takeIf { !it.isReleased }
    }

    private fun submitDecodeTask(
        file: File?, inputStream: InputStream?, cacheKey: String,
        callback: ParseCompletion?, playCallback: PlayCallback?,
        alias: String?, priority: Int,
        closeInputStream: Boolean = false,
        reqWidth: Int = mFrameWidth,
        reqHeight: Int = mFrameHeight
    ) {
        logD("Submitting DecodeTask. Key: $cacheKey, File: ${file?.name}, Stream: ${inputStream != null}, Priority: $priority")
        decodeQueue.offer(
            DecodeTask(
                this,
                file,
                inputStream,
                cacheKey,
                callback,
                playCallback,
                alias,
                priority,
                closeInputStream,
                reqWidth,
                reqHeight
            )
        )
    }

    private fun decodeFileFlow(task: DecodeTask) {
        logD("Starting decodeFileFlow for cacheKey: ${task.cacheKey}. Source: ${if (task.file != null) "File" else if (task.inputStream != null) "Stream" else "None"}")
        try {
            // 限制并发解码，减少内存峰值
            decodeSemaphore.acquire()
            val lock = fileLockMap.getOrPut(task.cacheKey) { Any() }
            synchronized(lock) {
                logD("Acquired lock for cacheKey: ${task.cacheKey}")
                val videoItem = try {
                    when {
                        task.file != null -> {
                            val f = task.file
                            if (!f.exists()) throw IOException("Cache file not found: ${f.absolutePath}")
                            if (f.length() > maxFileSize) {
                                logE("File ${f.absolutePath} too large: ${f.length()} bytes. Skipping decode.")
                                f.delete()
                                throw IOException("SVGA file too large")
                            }
                            f.inputStream().buffered().use { bis ->
                                bis.mark(8)
                                val header = ByteArray(4)
                                val read = bis.read(header)
                                bis.reset()
                                if (read != 4) throw IOException("Failed to read file header")
                                if (isZipFile(header)) {
                                    logD("File stream identified as ZIP. Starting unzip...")
                                    unzipAndDecodeStream(bis, task)
                                } else {
                                    logD("File stream identified as GZIP/Binary. Starting Inflater decode.")
                                    decodeInflaterStream(bis, task)
                                }
                            }
                        }

                        task.inputStream != null -> {
                            val bufferedInputStream = task.inputStream
                            bufferedInputStream.mark(8)
                            val header = ByteArray(4)
                            val read = bufferedInputStream.read(header)
                            bufferedInputStream.reset()
                            if (read != 4) throw IOException("Failed to read stream header.")
                            if (isZipFile(header)) {
                                logD("Stream identified as ZIP. Starting stream unzip.")
                                unzipAndDecodeStream(bufferedInputStream, task)
                            } else {
                                logD("Stream identified as GZIP/Binary. Starting stream Inflater decode.")
                                decodeInflaterStream(bufferedInputStream, task)
                            }
                        }

                        else -> throw IllegalArgumentException("No source for decoding")
                    }
                } catch (e: Exception) {
                    logE("Error during decode: ${e.message}")
                    throw e
                }

                logD("Decoding successful for ${task.cacheKey}. Putting into memory cache.")
                videoItem.retain()
                memoryCache.put(memoryKey(task.cacheKey, task.reqWidth, task.reqHeight), videoItem)

                logD("Preparing video item for rendering...")
                // 序列化 prepare，避免同时 allocate 大量 Bitmap
                prepareSemaphore.acquire()
                try {
                    videoItem.prepare({
                        logD("Video item prepared. Posting completion for ${task.cacheKey}.")
                        postComplete(videoItem, task.callback)
                    }, task.playCallback)
                } finally {
                    prepareSemaphore.release()
                }
            }
        } catch (e: Throwable) {
            logE("decodeFileFlow failed for ${task.cacheKey}: ${e.message}")
            task.file?.delete()
            postError(task.callback)
        } finally {
            try {
                decodeSemaphore.release()
            } catch (t: Throwable) {
                // ignore
            }
            logD("decodeFileFlow finished for ${task.cacheKey}.")
            if (task.closeInputStream) {
                try {
                    task.inputStream?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * 直接从 zip 里的 movie.binary 解码，不把图片展开到磁盘。
     */
    private fun unzipAndDecodeStream(inputStream: InputStream, task: DecodeTask): SVGAVideoEntity {
        val cacheKey = task.cacheKey
        logD("unzipAndDecodeStream started for $cacheKey.")
        val cacheDir = SVGACache.buildCacheDir(cacheKey)
        if (!cacheDir.exists()) cacheDir.mkdirs()

        ZipInputStream(BufferedInputStream(inputStream)).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                if (entry.name.contains("../")) {
                    entry = zip.nextEntry
                    continue
                }
                if (entry.name == "movie.binary") {
                    logD("Found movie.binary in ZIP for $cacheKey. Decoding stream directly...")
                    val limitedStream = LimitedInputStream(zip, maxFileSize)
                    val videoEntity = SVGAVideoEntity(cacheDir, task.reqWidth, task.reqHeight)
                    BufferedInputStream(limitedStream).use { fis ->
                        videoEntity.readBinary(fis)
                    }
                    logD("ZIP stream decoding complete for $cacheKey.")
                    return videoEntity
                }
                entry = zip.nextEntry
            }
        }

        logD("ZIP extraction finished, movie.binary not found. Decoding from disk cache dir.")
        return decodeFromDisk(SVGACache.buildCacheDir(cacheKey), task.reqWidth, task.reqHeight)
    }

    /**
     * Inflater (gzip-like) 解码
     */
    private fun decodeInflaterStream(input: InputStream, task: DecodeTask): SVGAVideoEntity {
        logD("decodeInflaterStream started for ${task.cacheKey}.")
        val cacheDir = SVGACache.buildCacheDir(task.cacheKey)
        val entity = SVGAVideoEntity(cacheDir, task.reqWidth, task.reqHeight)
        InflaterInputStream(BufferedInputStream(input)).use { inflater ->
            entity.readBinary(inflater)
        }
        logD("Inflater decode complete for ${task.cacheKey}.")
        return entity
    }

    private fun decodeFromDisk(cacheDir: File, reqWidth: Int, reqHeight: Int): SVGAVideoEntity {
        logD("decodeFromDisk started for dir: ${cacheDir.name}")
        val binaryFile = File(cacheDir, "movie.binary")
        if (binaryFile.exists()) {
            logD("Found movie.binary, decoding...")
            val entity = SVGAVideoEntity(cacheDir, reqWidth, reqHeight)
            binaryFile.inputStream().buffered().use { entity.readBinary(it) }
            return entity
        }
        val specFile = File(cacheDir, "movie.spec")
        logD("Found movie.spec, decoding...")
        specFile.inputStream().buffered().use { fis ->
            InputStreamReader(fis, Charsets.UTF_8).use { reader ->
                val jsonString = reader.readText()
                val obj = JSONObject(jsonString)
                return SVGAVideoEntity(obj, cacheDir, reqWidth, reqHeight)
            }
        }
    }

    private fun postComplete(video: SVGAVideoEntity, callback: ParseCompletion?) {
        mainHandler.post { callback?.onComplete(video) }
    }

    private fun postError(callback: ParseCompletion?) {
        mainHandler.post { callback?.onError() }
    }

    private fun isZipFile(bytes: ByteArray): Boolean {
        val isZip =
            bytes.size >= 4 && bytes[0].toInt() == 0x50 && bytes[1].toInt() == 0x4B && bytes[2].toInt() == 0x03 && bytes[3].toInt() == 0x04
        logD("Checked file header. Is ZIP: $isZip")
        return isZip
    }

    fun updateTaskPriority(cacheKey: String, newPriority: Int) {
        synchronized(decodeQueue) {
            logD("Updating priority for $cacheKey to $newPriority.")
            val taskList = decodeQueue.filter { it.cacheKey == cacheKey }
            taskList.forEach {
                decodeQueue.remove(it)
                decodeQueue.offer(it.copy(priority = newPriority))
            }
        }
    }

    @Deprecated(
        "This method has been deprecated from 2.4.0.",
        ReplaceWith("this.decodeFromAssets(assetsName, callback)")
    )
    fun parse(assetsName: String, callback: ParseCompletion?) {
        this.decodeFromAssets(assetsName, callback, null)
    }

    @Deprecated(
        "This method has been deprecated from 2.4.0.",
        ReplaceWith("this.decodeFromURL(url, callback)")
    )
    fun parse(url: URL, callback: ParseCompletion?) {
        this.decodeFromURL(url, callback, null)
    }

    @Deprecated(
        "This method has been deprecated from 2.4.0.",
        ReplaceWith("this.decodeFromInputStream(inputStream, cacheKey, callback, closeInputStream)")
    )
    fun parse(
        inputStream: InputStream,
        cacheKey: String,
        callback: ParseCompletion?,
        closeInputStream: Boolean = false
    ) {
        this.decodeFromInputStream(inputStream, cacheKey, callback, closeInputStream, null)
    }

    // ------ 新增 API 用于内存与生命周期控制 ------

    /**
     * 清空内存缓存
     */
    fun clearMemoryCache() {
        logD("Clearing memory cache.")
        memoryCache.evictAll()
        SVGABitmapPool.clear()
    }

    /**
     * 主动调用以帮助回收，level 可用 Android 的 ComponentCallbacks2 常量
     */
    fun trimMemory(level: Int = ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
        logD("trimMemory called with level: $level")
        val dropCache = level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        SVGABitmapPool.clear()
        if (dropCache) {
            memoryCache.evictAll()
        }
    }

    /**
     * 关闭所有后台解码线程和下载
     */
    fun shutdown() {
        logD("Shutdown called: terminating thread pool and cancelling downloads.")
        try {
            threadPoolExecutor.shutdownNow()
        } catch (_: Exception) {
        }
        fileDownloader.cancelAll()
        clearMemoryCache()
    }

    /**
     * 调整最大并发解码数（运行时可调用）
     */
    fun setDecodeConcurrency(maxConcurrent: Int) {
        if (maxConcurrent <= 0) return
        logD("setDecodeConcurrency: $maxConcurrent")
        decodeSemaphore = Semaphore(maxConcurrent)
    }

    /**
     * 设置单文件最大允许大小（字节）
     */
    fun setMaxFileSize(bytes: Long) {
        if (bytes > 0) {
            maxFileSize = bytes
            logD("setMaxFileSize: $bytes")
        }
    }

    fun setMemoryCacheMaxBytes(bytes: Int) {
        setMemoryCacheSize(bytes)
    }

    /**
     * 调整内存缓存大小（字节）
     */
    fun setMemoryCacheSize(bytes: Int) {
        if (bytes <= 0) return
        synchronized(SVGAParser::class.java) {
            val previous = memoryCache
            if (previous.maxSize() == bytes) return
            val next = newMemoryCache(bytes)
            val snapshot = previous.snapshot()
            memoryCache = next
            snapshot.forEach { (key, value) ->
                if (value.retain()) next.put(key, value)
            }
            previous.evictAll()
        }
        logD("setMemoryCacheSize: $bytes")
    }

    private fun isLowRamDevice(context: Context?): Boolean {
        val manager = context?.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        return manager?.isLowRamDevice == true
    }

    private fun logD(msg: String) {
        LogUtils.info("SVGAParser D", " $msg")
    }

    private fun logE(msg: String) {
        LogUtils.error("SVGAParser E", "$msg")
    }

    // 限制输入流读取大小（防止单 entry 或流过大）
    private class LimitedInputStream(private val wrapped: InputStream, private val limit: Long) : InputStream() {
        private var readSoFar = 0L
        override fun read(): Int {
            if (readSoFar >= limit) throw IOException("Entry too large")
            val r = wrapped.read()
            if (r != -1) readSoFar++
            return r
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (readSoFar >= limit) throw IOException("Entry too large")
            val max = if (readSoFar + len > limit) (limit - readSoFar).toInt() else len
            val r = wrapped.read(b, off, max)
            if (r > 0) readSoFar += r
            return r
        }

        override fun available(): Int = wrapped.available()
        override fun close() {
            // 不关闭底层流，这由调用者或 ZipInputStream 管理
        }
    }
}
