package com.opensource.svgaplayer

import android.content.Context
import com.opensource.svgaplayer.utils.log.LogUtils
import java.io.File
import java.net.URL
import java.security.MessageDigest

/**
 * SVGA 缓存管理
 */
object SVGACache {
    enum class Type {
        DEFAULT,
        FILE
    }

    private const val TAG = "SVGACache"
    private var type: Type = Type.DEFAULT
    // 目录确认存在后不再每次 exists()/mkdirs()，这些 getter 会在主线程的 decodeFromXxx 里调用
    @Volatile
    private var dirReady = false

    private var cacheDir: String = "/"
        get() {
            if (field != "/" && !dirReady) {
                val dir = File(field)
                if (!dir.exists()) {
                    dir.mkdirs()
                }
                dirReady = dir.exists()
            }
            return field
        }


    fun onCreate(context: Context?) {
        onCreate(context, Type.DEFAULT)
    }

    fun onCreate(context: Context?, type: Type) {
        if (isInitialized()) return
        context ?: return
        dirReady = false
        cacheDir = "${context.cacheDir.absolutePath}/svga/"
        this.type = type
    }

    /**
     * 清理缓存
     */
    fun clearCache() {
        if (!isInitialized()) {
            LogUtils.error(TAG, "SVGACache is not init!")
            return
        }
        SVGAParser.threadPoolExecutor.execute {
            clearDir(cacheDir)
            dirReady = false
            LogUtils.info(TAG, "Clear svga cache done!")
        }
    }

    // 清除目录下的所有文件
    internal fun clearDir(path: String) {
        try {
            val dir = File(path)
            dir.takeIf { it.exists() }?.let { parentDir ->
                parentDir.listFiles()?.forEach { file ->
                    if (!file.exists()) {
                        return@forEach
                    }
                    if (file.isDirectory) {
                        clearDir(file.absolutePath)
                    }
                    file.delete()
                }
            }
        } catch (e: Exception) {
            LogUtils.error(TAG, "Clear svga cache path: $path fail", e)
        }
    }

    fun isInitialized(): Boolean {
        val dir = cacheDir
        return "/" != dir && (dirReady || File(dir).exists())
    }

    fun isDefaultCache(): Boolean = type == Type.DEFAULT

    fun isCached(cacheKey: String): Boolean {
        return if (isDefaultCache()) {
            buildCacheDir(cacheKey)
        } else {
            buildSvgaFile(
                    cacheKey
            )
        }.exists()
    }

    fun buildCacheKey(str: String): String {
        val messageDigest = MessageDigest.getInstance("MD5")
        messageDigest.update(str.toByteArray(charset("UTF-8")))
        val digest = messageDigest.digest()
        val chars = CharArray(digest.size * 2)
        digest.forEachIndexed { index, byte ->
            val value = byte.toInt() and 0xFF
            chars[index * 2] = HEX[value ushr 4]
            chars[index * 2 + 1] = HEX[value and 0x0F]
        }
        return String(chars)
    }

    private val HEX = "0123456789abcdef".toCharArray()

    fun buildCacheKey(url: URL): String = buildCacheKey(url.toString())

    fun buildCacheDir(cacheKey: String): File {
        return File("$cacheDir$cacheKey/")
    }

    fun buildSvgaFile(cacheKey: String): File {
        return File("$cacheDir$cacheKey.svga")
    }

    fun buildAudioFile(audio: String): File {
        return File("$cacheDir$audio.mp3")
    }

}