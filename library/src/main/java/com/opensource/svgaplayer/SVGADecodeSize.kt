package com.opensource.svgaplayer

import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import kotlin.math.max
import kotlin.math.min

/**
 * 按正在播放的 View 决定解码尺寸。调用方不用传宽高。
 */
internal object SVGADecodeSize {
    fun resolve(view: View, onReady: (Int, Int) -> Unit) {
        SVGADeviceProfile.install(view.context)
        if (Looper.myLooper() == Looper.getMainLooper()) {
            resolveOnMain(view, onReady)
        } else {
            view.post { resolveOnMain(view, onReady) }
        }
    }

    private fun resolveOnMain(view: View, onReady: (Int, Int) -> Unit) {
        read(view)?.let { size ->
            onReady(size.first, size.second)
            return
        }
        val observer = view.viewTreeObserver
        if (!observer.isAlive) {
            onReady(fallback(view).first, fallback(view).second)
            return
        }
        val listener = object : ViewTreeObserver.OnPreDrawListener {
            private var done = false

            override fun onPreDraw(): Boolean {
                // 挂载后原来的 observer 会失效，要从当前的 observer 上移除
                val current = view.viewTreeObserver
                if (current.isAlive) {
                    current.removeOnPreDrawListener(this)
                }
                if (done) return true
                done = true
                val size = read(view) ?: fallback(view)
                onReady(size.first, size.second)
                return true
            }
        }
        observer.addOnPreDrawListener(listener)
    }

    private fun read(view: View): Pair<Int, Int>? {
        val width = positive(view.width) ?: positive(view.measuredWidth) ?: positive(view.layoutParams?.width)
        val height = positive(view.height) ?: positive(view.measuredHeight) ?: positive(view.layoutParams?.height)
        if (width == null && height == null) return null
        return cap(width ?: height!!, height ?: width!!)
    }

    private fun fallback(view: View): Pair<Int, Int> {
        val metrics = view.resources.displayMetrics
        val side = min(metrics.widthPixels, metrics.heightPixels).coerceAtMost(SVGADeviceProfile.maxDecodeSide).coerceAtLeast(1)
        return side to side
    }

    private fun positive(value: Int?): Int? = value?.takeIf { it > 0 }

    private fun cap(width: Int, height: Int): Pair<Int, Int> {
        val longSide = max(width, height)
        val maxSide = SVGADeviceProfile.maxDecodeSide
        if (longSide <= maxSide) return width to height
        val scale = maxSide.toFloat() / longSide.toFloat()
        return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
    }
}
