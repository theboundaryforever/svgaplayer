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
        return BitmapFactory.Options().run {
            inPreferredConfig = config
            inMutable = true
            val sample = reqWidth > 0 && reqHeight > 0
            if (!sample) {
                return onDecode(data, this)
            }
            inJustDecodeBounds = true
            onDecode(data, this)
            inSampleSize = BitmapSampleSizeCalculator.calculate(this, reqWidth, reqHeight)
            inJustDecodeBounds = false
            inPreferredConfig = config
            inMutable = true
            val expectedWidth = (outWidth / inSampleSize).coerceAtLeast(1)
            val expectedHeight = (outHeight / inSampleSize).coerceAtLeast(1)
            inBitmap = SVGABitmapPool.obtain(expectedWidth, expectedHeight, config)
            try {
                onDecode(data, this)
            } catch (error: IllegalArgumentException) {
                inBitmap = null
                onDecode(data, this)
            }
        }
    }

    abstract fun onDecode(data: T, ops: BitmapFactory.Options): Bitmap?
}