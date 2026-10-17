package com.opensource.svgaplayer.bitmap

import android.graphics.Bitmap
import android.os.Build
import java.util.ArrayDeque

/**
 * 回收已经没有 SVGAVideoEntity 持有的 Bitmap，供下一次解码复用。
 * API 19 起允许复用更大的画布，但只收 2 倍以内的，避免小图占着一块大缓冲。
 */
internal object SVGABitmapPool {
    private const val MAX_BYTES = 4 * 1024 * 1024
    private const val MAX_WASTE_FACTOR = 2
    private val pool = ArrayDeque<Entry>()
    private var bytes = 0

    private class Entry(val bitmap: Bitmap, val size: Int)

    fun obtain(width: Int, height: Int, config: Bitmap.Config): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val needed = width.toLong() * height * bytesPerPixel(config)
        if (needed <= 0L || needed > Int.MAX_VALUE) return null
        synchronized(pool) {
            var best: Entry? = null
            val iterator = pool.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.bitmap.isRecycled) {
                    iterator.remove()
                    bytes -= entry.size
                    continue
                }
                if (!reusable(entry, needed, config, width, height)) continue
                if (best == null || entry.size < best.size) best = entry
            }
            val chosen = best ?: return null
            pool.remove(chosen)
            bytes -= chosen.size
            if (bytes < 0) bytes = 0
            return chosen.bitmap
        }
    }

    fun offer(bitmap: Bitmap): Boolean {
        if (bitmap.isRecycled || !bitmap.isMutable) return false
        val size = bitmap.allocationByteCount
        if (size <= 0 || size > MAX_BYTES) return false
        val evicted = ArrayList<Bitmap>()
        val accepted = synchronized(pool) {
            if (bytes + size > MAX_BYTES) {
                val iterator = pool.iterator()
                while (bytes + size > MAX_BYTES && iterator.hasNext()) {
                    val entry = iterator.next()
                    if (entry.size >= size) continue
                    iterator.remove()
                    bytes -= entry.size
                    evicted.add(entry.bitmap)
                }
            }
            if (bytes + size > MAX_BYTES) {
                false
            } else {
                pool.addLast(Entry(bitmap, size))
                bytes += size
                true
            }
        }
        evicted.forEach { if (!it.isRecycled) it.recycle() }
        return accepted
    }

    fun clear() {
        val drained = synchronized(pool) {
            val list = pool.map { it.bitmap }
            pool.clear()
            bytes = 0
            list
        }
        drained.forEach { if (!it.isRecycled) it.recycle() }
    }

    private fun reusable(entry: Entry, needed: Long, config: Bitmap.Config, width: Int, height: Int): Boolean {
        val bitmap = entry.bitmap
        if (!bitmap.isMutable || bitmap.config != config) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
            return bitmap.width == width && bitmap.height == height
        }
        return entry.size >= needed && entry.size <= needed * MAX_WASTE_FACTOR
    }

    private fun bytesPerPixel(config: Bitmap.Config): Int {
        return when (config.name) {
            "ALPHA_8" -> 1
            "RGB_565", "ARGB_4444" -> 2
            "RGBA_F16" -> 8
            else -> 4
        }
    }
}
