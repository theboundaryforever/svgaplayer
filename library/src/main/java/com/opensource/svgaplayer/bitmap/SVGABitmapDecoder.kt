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
        config: Bitmap.Config = Bitmap.Config.ARGB_8888
    ): Bitmap? {
        val options = BitmapFactory.Options()
        options.inPreferredConfig = config
        options.inMutable = true
        val bitmap = if (reqWidth <= 0 || reqHeight <= 0) {
            onDecode(data, options)
        } else {
            options.inJustDecodeBounds = true
            onDecode(data, options)
            options.inSampleSize = BitmapSampleSizeCalculator.calculate(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            options.inPreferredConfig = config
            options.inMutable = true
            val expectedWidth = (options.outWidth / options.inSampleSize).coerceAtLeast(1)
            val expectedHeight = (options.outHeight / options.inSampleSize).coerceAtLeast(1)
            options.inBitmap = SVGABitmapPool.obtain(expectedWidth, expectedHeight, config)
            try {
                onDecode(data, options)
            } catch (error: IllegalArgumentException) {
                options.inBitmap = null
                onDecode(data, options)
            }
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
            if (scaled !== bitmap && !SVGABitmapPool.offer(bitmap)) {
                bitmap.recycle()
            }
            scaled
        } catch (error: OutOfMemoryError) {
            bitmap
        }
    }

    abstract fun onDecode(data: T, ops: BitmapFactory.Options): Bitmap?
}