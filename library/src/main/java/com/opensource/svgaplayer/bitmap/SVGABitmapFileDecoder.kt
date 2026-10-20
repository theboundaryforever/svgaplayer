package com.opensource.svgaplayer.bitmap

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * 通过文件解码 Bitmap
 *
 * Create by im_dsd 2020/7/7 17:50
 */
internal object SVGABitmapFileDecoder : SVGABitmapDecoder<String>() {

    override fun readBounds(data: String): Pair<Int, Int>? {
        val header = readHeader(data) ?: return null
        if (header.width <= 0 || header.height <= 0) return null
        return header.width to header.height
    }

    override fun onDecode(data: String, ops: BitmapFactory.Options): Bitmap? {
        return BitmapFactory.decodeFile(data, ops)
    }

    private fun readHeader(data: String): ImageBounds.Header? {
        return try {
            java.io.File(data).inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                val read = input.read(buffer)
                if (read <= 0) null else ImageBounds.read(buffer, read)
            }
        } catch (error: Exception) {
            null
        }
    }
}