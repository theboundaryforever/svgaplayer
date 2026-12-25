package com.opensource.svgaplayer.bitmap

import android.graphics.BitmapFactory

/**
 *
 * Create by im_dsd 2020/7/7 17:59
 */
internal object BitmapSampleSizeCalculator {

    fun calculate(options: BitmapFactory.Options, reqWidth: Int, reqHeight: Int): Int {
        val height = options.outHeight
        val width = options.outWidth
        if (reqHeight <= 0 || reqWidth <= 0 || height <= 0 || width <= 0) return 1
        var inSampleSize = 1
        while (height / (inSampleSize * 2) >= reqHeight && width / (inSampleSize * 2) >= reqWidth) {
            inSampleSize *= 2
        }
        val decodedWidth = width / inSampleSize
        val decodedHeight = height / inSampleSize
        val stillTooBig = decodedWidth >= reqWidth * 3 / 2 || decodedHeight >= reqHeight * 3 / 2
        if (stillTooBig && maxOf(decodedWidth, decodedHeight) > 512) {
            val next = inSampleSize * 2
            if (width / next >= 1 && height / next >= 1) {
                inSampleSize = next
            }
        }
        return inSampleSize
    }
}