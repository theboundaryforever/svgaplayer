package com.opensource.svgaplayer

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewTreeObserver
import com.opensource.svgaplayer.utils.log.LogUtils
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 用目标 View 的内容区域作为位图解码上限。
 * 已经布局完就立刻回调；否则等到下一次 layout。
 * 布局结果仍是 0 时退回屏幕尺寸，避免解码任务一直挂起。
 */
internal object SVGADecodeSize {

    private const val TAG = "SVGADecodeSize"
    private const val FALLBACK_DELAY_MS = 500L
    private const val MAX_PENDING_DRAWS = 3
    private val mainHandler = Handler(Looper.getMainLooper())

    fun resolve(target: View, callback: (width: Int, height: Int) -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            resolveOnMain(target, callback)
        } else {
            mainHandler.post { resolveOnMain(target, callback) }
        }
    }

    private fun resolveOnMain(target: View, callback: (width: Int, height: Int) -> Unit) {
        readSize(target)?.let { (width, height) ->
            callback(width, height)
            return
        }
        Waiter(target, callback).watch()
    }

    private class Waiter(
        private val target: View,
        private val callback: (Int, Int) -> Unit
    ) : View.OnLayoutChangeListener,
        View.OnAttachStateChangeListener,
        ViewTreeObserver.OnPreDrawListener {

        private val delivered = AtomicBoolean(false)
        private var observer: ViewTreeObserver? = null
        private var pendingDraws = 0
        private val fallbackRunnable = Runnable {
            deliver(displayFallback(target), fallback = true)
        }

        fun watch() {
            target.addOnLayoutChangeListener(this)
            target.addOnAttachStateChangeListener(this)
            if (isAttached(target)) {
                addPreDraw()
            }
            mainHandler.postDelayed(fallbackRunnable, FALLBACK_DELAY_MS)
            deliver(readSize(target), fallback = false)
        }

        override fun onLayoutChange(
            view: View,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            oldLeft: Int,
            oldTop: Int,
            oldRight: Int,
            oldBottom: Int
        ) {
            deliver(readSize(view), fallback = false)
        }

        override fun onViewAttachedToWindow(view: View) {
            addPreDraw()
            deliver(readSize(view), fallback = false)
        }

        override fun onViewDetachedFromWindow(view: View) {
            removePreDraw()
        }

        override fun onPreDraw(): Boolean {
            val size = readSize(target)
            if (size != null) {
                deliver(size, fallback = false)
                return true
            }
            pendingDraws += 1
            if (target.isLayoutRequested && pendingDraws < MAX_PENDING_DRAWS) return true
            deliver(displayFallback(target), fallback = true)
            return true
        }

        private fun deliver(size: Pair<Int, Int>?, fallback: Boolean) {
            if (size == null) return
            if (!delivered.compareAndSet(false, true)) return
            mainHandler.removeCallbacks(fallbackRunnable)
            target.removeOnLayoutChangeListener(this)
            target.removeOnAttachStateChangeListener(this)
            removePreDraw()
            if (fallback) {
                LogUtils.info(TAG, "view size unavailable, fallback ${size.first}x${size.second}")
            }
            val width = size.first
            val height = size.second
            mainHandler.post { callback(width, height) }
        }

        private fun addPreDraw() {
            val current = target.viewTreeObserver
            if (!current.isAlive || observer === current) return
            removePreDraw()
            current.addOnPreDrawListener(this)
            observer = current
        }

        private fun removePreDraw() {
            val current = observer ?: return
            if (current.isAlive) {
                current.removeOnPreDrawListener(this)
            }
            observer = null
        }
    }

    /**
     * 优先用已经量到的内容区；还没 layout 时，宽高都是具体 px 才直接采用 LayoutParams。
     */
    private fun readSize(view: View): Pair<Int, Int>? {
        val width = contentSize(view.width, view.paddingLeft, view.paddingRight)
            ?: exactLayoutSize(view.layoutParams?.width, view.paddingLeft + view.paddingRight)
        val height = contentSize(view.height, view.paddingTop, view.paddingBottom)
            ?: exactLayoutSize(view.layoutParams?.height, view.paddingTop + view.paddingBottom)
        if (width == null || height == null) return null
        return width to height
    }

    private fun displayFallback(view: View): Pair<Int, Int> {
        val metrics = view.resources.displayMetrics
        val width = contentSize(view.width, view.paddingLeft, view.paddingRight)
            ?: exactLayoutSize(view.layoutParams?.width, view.paddingLeft + view.paddingRight)
            ?: metrics.widthPixels.coerceAtLeast(1)
        val height = contentSize(view.height, view.paddingTop, view.paddingBottom)
            ?: exactLayoutSize(view.layoutParams?.height, view.paddingTop + view.paddingBottom)
            ?: metrics.heightPixels.coerceAtLeast(1)
        return width to height
    }

    private fun contentSize(outer: Int, paddingStart: Int, paddingEnd: Int): Int? {
        if (outer <= 0) return null
        val content = outer - paddingStart - paddingEnd
        if (content <= 0) return null
        return content
    }

    private fun exactLayoutSize(param: Int?, padding: Int): Int? {
        if (param == null || param <= 0) return null
        return (param - padding).coerceAtLeast(1)
    }

    private fun isAttached(view: View): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
            view.isAttachedToWindow
        } else {
            view.windowToken != null
        }
    }
}
