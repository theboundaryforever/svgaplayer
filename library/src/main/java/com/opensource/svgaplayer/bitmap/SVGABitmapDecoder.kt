package com.opensource.svgaplayer.bitmap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build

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
        options.inScaled = false
        val bitmap = if (reqWidth <= 0 || reqHeight <= 0) {
            onDecode(data, options)
        } else {
            options.inJustDecodeBounds = true
            onDecode(data, options)
            options.inSampleSize = BitmapSampleSizeCalculator.calculate(options, reqWidth, reqHeight)
            options.inJustDecodeBounds = false
            options.inPreferredConfig = config
            options.inMutable = true
            val sampledWidth = (options.outWidth / options.inSampleSize).coerceAtLeast(1)
            val sampledHeight = (options.outHeight / options.inSampleSize).coerceAtLeast(1)
            val (targetWidth, targetHeight) =
                BitmapSampleSizeCalculator.targetSize(sampledWidth, sampledHeight, reqWidth, reqHeight)
            var expectedWidth = sampledWidth
            var expectedHeight = sampledHeight
            if (targetWidth < sampledWidth || targetHeight < sampledHeight) {
                // 解码时按 targetDensity / density 等比缩放，省掉 createScaledBitmap 的第二份内存
                if (targetWidth.toLong() * sampledHeight <= targetHeight.toLong() * sampledWidth) {
                    options.inDensity = sampledWidth
                    options.inTargetDensity = targetWidth
                } else {
                    options.inDensity = sampledHeight
                    options.inTargetDensity = targetHeight
                }
                options.inScaled = true
                val scale = options.inTargetDensity.toFloat() / options.inDensity.toFloat()
                expectedWidth = (sampledWidth * scale + 0.5f).toInt().coerceAtLeast(1)
                expectedHeight = (sampledHeight * scale + 0.5f).toInt().coerceAtLeast(1)
            } else {
                options.inScaled = false
            }
            val reused = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                SVGABitmapPool.obtain(expectedWidth, expectedHeight, config).also { options.inBitmap = it }
            } else {
                null
            }
            try {
                onDecode(data, options)
            } catch (error: IllegalArgumentException) {
                options.inBitmap = null
                if (reused != null && !reused.isRecycled && !SVGABitmapPool.offer(reused)) {
                    reused.recycle()
                }
                onDecode(data, options)
            }
        }
        return bitmap?.let { fitDown(it, reqWidth, reqHeight) }
    }

    private fun fitDown(bitmap: Bitmap, reqWidth: Int, reqHeight: Int): Bitmap {
        if (reqWidth <= 0 || reqHeight <= 0) return bitmap
        // 采样后尺寸的取整误差在 1~2 像素，不值得为此再复制一份 Bitmap
        if (bitmap.width <= reqWidth + FIT_TOLERANCE && bitmap.height <= reqHeight + FIT_TOLERANCE) return bitmap
        val targetWidth = bitmap.width.coerceAtMost(reqWidth).coerceAtLeast(1)
        val targetHeight = bitmap.height.coerceAtMost(reqHeight).coerceAtLeast(1)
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

    private companion object {
        private const val FIT_TOLERANCE = 2
    }
}
