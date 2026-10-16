package com.opensource.svgaplayer.bitmap

import android.graphics.Bitmap
import java.util.ArrayDeque

/**
 * 只回收已经没有任何 SVGAVideoEntity 持有的 Bitmap，供下一次同尺寸解码复用。
 */
internal object SVGABitmapPool {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private val pool = ArrayDeque<Bitmap>()
    private var bytes = 0

    fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap? {
        if (width <= 0 || height <= 0) return null
        synchronized(pool) {
            val iterator = pool.iterator()
            while (iterator.hasNext()) {
                val candidate = iterator.next()
                if (candidate.isRecycled) {
                    iterator.remove()
                    continue
                }
                if (candidate.width == width && candidate.height == height && candidate.config == config) {
                    iterator.remove()
                    bytes -= candidate.allocationByteCount
                    return candidate
                }
            }
        }
        return null
    }

    fun offer(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled || !bitmap.isMutable) return false
        synchronized(pool) {
            val size = bitmap.allocationByteCount
            if (bytes + size > MAX_BYTES) return false
            pool.addLast(bitmap)
            bytes += size
            return true
        }
    }

    fun clear() {
        val drained = synchronized(pool) {
            val list = pool.toList()
            pool.clear()
            bytes = 0
            list
        }
        drained.forEach { if (!it.isRecycled) it.recycle() }
    }
}
