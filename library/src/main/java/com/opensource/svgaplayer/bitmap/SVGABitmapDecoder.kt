package com.opensource.svgaplayer.bitmap

import android.graphics.Bitmap
import android.graphics.BitmapFactory

/**
 * Bitmap 解码器
 *
 * <T> 需要加载的数据类型
 *
 * Create by im_dsd 2020/7/7 17:39
 */
internal abstract class SVGABitmapDecoder<T> {

    fun decodeBitmapFrom(
        data: T,
        reqWidth: Int,
        reqHeight: Int,
        config: Bitmap.Config = Bitmap.Config.ARGB_8888,
        srcWidth: Int = 0,
        srcHeight: Int = 0
    ): Bitmap? {
        val options = BitmapFactory.Options()
        options.inPreferredConfig = config
        options.inScaled = false
        options.inTempStorage = decodeBuffer.get()
        val bitmap = if (reqWidth <= 0 || reqHeight <= 0) {
            onDecode(data, options)
        } else {
            var knownWidth = srcWidth
            var knownHeight = srcHeight
            if (knownWidth <= 0 || knownHeight <= 0) {
                readBounds(data)?.let { bounds ->
                    knownWidth = bounds.first
                    knownHeight = bounds.second
                }
            }
            if (knownWidth > 0 && knownHeight > 0) {
                options.outWidth = knownWidth
                options.outHeight = knownHeight
            } else {
                options.inJustDecodeBounds = true
                onDecode(data, options)
                options.inJustDecodeBounds = false
            }
            options.inSampleSize = BitmapSampleSizeCalculator.calculate(options, reqWidth, reqHeight)
            options.inPreferredConfig = config
            options.inScaled = false
            val expectedWidth = (options.outWidth / options.inSampleSize).coerceAtLeast(1)
            val expectedHeight = (options.outHeight / options.inSampleSize).coerceAtLeast(1)
            val reusable = SVGABitmapPool.obtain(expectedWidth, expectedHeight, config)
            options.inBitmap = reusable
            options.inMutable = reusable != null
            val decoded = try {
                onDecode(data, options)
            } catch (error: IllegalArgumentException) {
                options.inBitmap = null
                options.inMutable = false
                if (reusable != null && !SVGABitmapPool.offer(reusable)) {
                    reusable.recycle()
                }
                onDecode(data, options)
            }
            decoded
        }
        return bitmap?.let { fitDown(it, reqWidth, reqHeight) }
    }

    private fun fitDown(bitmap: Bitmap, reqWidth: Int, reqHeight: Int): Bitmap {
        if (reqWidth <= 0 || reqHeight <= 0) return bitmap
        val targetWidth = bitmap.width.coerceAtMost(reqWidth).coerceAtLeast(1)
        val targetHeight = bitmap.height.coerceAtMost(reqHeight).coerceAtLeast(1)
        if (targetWidth == bitmap.width && targetHeight == bitmap.height) return bitmap
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
            if (scaled !== bitmap) {
                bitmap.recycle()
            }
            scaled
        } catch (error: OutOfMemoryError) {
            bitmap
        }
    }

    protected abstract fun readBounds(data: T): Pair<Int, Int>?

    abstract fun onDecode(data: T, ops: BitmapFactory.Options): Bitmap?

    private companion object {
        private val decodeBuffer = object : ThreadLocal<ByteArray>() {
            override fun initialValue(): ByteArray = ByteArray(16 * 1024)
        }
    }
}
