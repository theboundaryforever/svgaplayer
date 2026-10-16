package com.opensource.svgaplayer.bitmap

import android.graphics.BitmapFactory

/**
 *
 * Create by im_dsd 2020/7/7 17:59
 */
internal object BitmapSampleSizeCalculator {

    /**
     * 等比缩放后能放进 req 的最终尺寸，不放大。
     */
    fun targetSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Pair<Int, Int> {
        if (reqHeight <= 0 || reqWidth <= 0 || height <= 0 || width <= 0) return width to height
        val scale = minOf(reqWidth.toDouble() / width, reqHeight.toDouble() / height, 1.0)
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }

    /**
     * 取不小于最终尺寸的最大 2 的幂采样，剩下的比例交给 inDensity/inTargetDensity。
     */
    fun calculate(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val height = options.outHeight
        val width = options.outWidth
        if (reqHeight <= 0 || reqWidth <= 0 || height <= 0 || width <= 0) return 1
        val (targetWidth, targetHeight) = targetSize(width, height, reqWidth, reqHeight)
        var inSampleSize = 1
        while (width / (inSampleSize * 2) >= targetWidth && height / (inSampleSize * 2) >= targetHeight) {
            inSampleSize *= 2
        }
        return inSampleSize
    }
}
