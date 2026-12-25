package com.opensource.svgaplayer

import android.animation.Animator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import com.opensource.svgaplayer.utils.SVGARange
import com.opensource.svgaplayer.utils.log.LogUtils
import java.lang.ref.WeakReference
import java.net.URL

/**
 * Created by PonyCui on 2017/3/29.
 */
open class SVGAImageView @JvmOverloads constructor(
        context: Context,
        attrs: AttributeSet? = null,
        defStyleAttr: Int = 0
) : ImageView(context, attrs, defStyleAttr) {

    private val TAG = "SVGAImageView"

    enum class FillMode {
        Backward,
        Forward,
        Clear,
    }

    var isAnimating = false
        private set

    var loops = 0

    @Deprecated(
            "It is recommended to use clearAfterDetached, or manually call to SVGAVideoEntity#clear." +
                    "If you just consider cleaning up the canvas after playing, you can use FillMode#Clear.",
            level = DeprecationLevel.WARNING
    )
    var clearsAfterStop = false
    var clearsAfterDetached = false
    var fillMode: FillMode = FillMode.Forward
    var callback: SVGACallback? = null

    private var mAnimator: ValueAnimator? = null
    private var retainedItem: SVGAVideoEntity? = null
    private var mItemClickAreaListener: SVGAClickAreaListener? = null
    private var mAntiAlias = true
    private var mAutoPlay = true
    private val mAnimatorListener = AnimatorListener(this)
    private val mAnimatorUpdateListener = AnimatorUpdateListener(this)
    private var mStartFrame = 0
    private var mEndFrame = 0
    private var mFrameStep = 1
    private var bindGeneration = 0
    private var playWhenReady = false
    private var pendingRange: SVGARange? = null
    private var pendingReverse = false
    private var pendingStepFrame: Int? = null

    init {
        SVGADeviceProfile.install(context)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR2) {
            this.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
        }
        attrs?.let { loadAttrs(it) }
    }

    private fun loadAttrs(attrs: AttributeSet) {
        val typedArray = context.theme.obtainStyledAttributes(attrs, R.styleable.SVGAImageView, 0, 0)
        loops = typedArray.getInt(R.styleable.SVGAImageView_loopCount, 0)
        clearsAfterStop = typedArray.getBoolean(R.styleable.SVGAImageView_clearsAfterStop, false)
        clearsAfterDetached = typedArray.getBoolean(R.styleable.SVGAImageView_clearsAfterDetached, false)
        mAntiAlias = typedArray.getBoolean(R.styleable.SVGAImageView_antiAlias, true)
        mAutoPlay = typedArray.getBoolean(R.styleable.SVGAImageView_autoPlay, true)
        typedArray.getString(R.styleable.SVGAImageView_fillMode)?.let {
            when (it) {
                "0" -> {
                    fillMode = FillMode.Backward
                }
                "1" -> {
                    fillMode = FillMode.Forward
                }
                "2" -> {
                    fillMode = FillMode.Clear
                }
            }
        }
        typedArray.getString(R.styleable.SVGAImageView_source)?.let {
            parserSource(it)
        }
        typedArray.recycle()
    }

    private fun parserSource(source: String) {
        val refImgView = WeakReference<SVGAImageView>(this)
        val parser = SVGAParser.shareParser()
        parser.ensureContext(context)
        // 按控件尺寸解析，不同大小的控件各用各的缓存
        if (source.startsWith("http://") || source.startsWith("https://")) {
            parser.decodeFromURL(this, URL(source), createParseCompletion(refImgView))
        } else {
            parser.decodeFromAssets(this, source, createParseCompletion(refImgView))
        }
    }

    private fun createParseCompletion(ref: WeakReference<SVGAImageView>): SVGAParser.ParseCompletion {
        return object : SVGAParser.ParseCompletion {
            override fun onComplete(videoItem: SVGAVideoEntity) {
                ref.get()?.startAnimation(videoItem)
            }

            override fun onError() {}
        }
    }

    private fun startAnimation(videoItem: SVGAVideoEntity) {
        this@SVGAImageView.post {
            videoItem.antiAlias = mAntiAlias
            setVideoItem(videoItem)
            getSVGADrawable()?.scaleType = scaleType
            if (mAutoPlay) {
                startAnimation()
            }
        }
    }

    fun startAnimation() {
        startAnimation(null, false)
    }

    fun startAnimation(range: SVGARange?, reverse: Boolean = false) {
        if (getSVGADrawable() == null) {
            if (retainedItem != null) {
                pendingRange = range
                pendingReverse = reverse
                playWhenReady = true
            }
            return
        }
        stopAnimation(false)
        play(range, reverse)
    }

    private fun play(range: SVGARange?, reverse: Boolean) {
        LogUtils.info(TAG, "================ start animation ================")
        val drawable = getSVGADrawable() ?: return
        setupDrawable()
        mStartFrame = Math.max(0, range?.location ?: 0)
        val videoItem = drawable.videoItem
        mEndFrame = Math.min(videoItem.frames - 1, ((range?.location ?: 0) + (range?.length ?: Int.MAX_VALUE) - 1))
        mFrameStep = SVGADeviceProfile.frameStep(videoItem.FPS)
        val animator = ValueAnimator.ofInt(mStartFrame, mEndFrame)
        animator.interpolator = LinearInterpolator()
        val fps = videoItem.FPS.coerceAtLeast(1)
        animator.duration = ((mEndFrame - mStartFrame + 1) * (1000 / fps) / generateScale()).toLong()
        animator.repeatCount = if (loops <= 0) 99999 else loops - 1
        animator.addUpdateListener(mAnimatorUpdateListener)
        animator.addListener(mAnimatorListener)
        if (reverse) {
            animator.reverse()
        } else {
            animator.start()
        }
        mAnimator = animator
    }

    private fun setupDrawable() {
        val drawable = getSVGADrawable() ?: return
        drawable.cleared = false
        drawable.scaleType = scaleType
    }

    private fun getSVGADrawable(): SVGADrawable? {
        return drawable as? SVGADrawable
    }

    private fun quantizeFrame(frame: Int): Int {
        if (mFrameStep <= 1 || frame >= mEndFrame) return frame
        val offset = (frame - mStartFrame).coerceAtLeast(0)
        val quantized = mStartFrame + (offset / mFrameStep) * mFrameStep
        return quantized.coerceAtMost(mEndFrame)
    }

    @Suppress("UNNECESSARY_SAFE_CALL")
    private fun generateScale(): Double {
        var scale = 1.0
        try {
            val animatorClass = Class.forName("android.animation.ValueAnimator") ?: return scale
            val getMethod = animatorClass.getDeclaredMethod("getDurationScale") ?: return scale
            scale = (getMethod.invoke(animatorClass) as Float).toDouble()
            if (scale == 0.0) {
                val setMethod = animatorClass.getDeclaredMethod("setDurationScale",Float::class.java) ?: return scale
                setMethod.isAccessible = true
                setMethod.invoke(animatorClass,1.0f)
                scale = 1.0
                LogUtils.info(TAG,
                        "The animation duration scale has been reset to" +
                                " 1.0x, because you closed it on developer options.")
            }
        } catch (ignore: Exception) {
            ignore.printStackTrace()
        }
        return scale
    }

    private fun onAnimatorUpdate(animator: ValueAnimator?) {
        val drawable = getSVGADrawable() ?: return
        val rawFrame = animator?.animatedValue as Int
        drawable.currentFrame = quantizeFrame(rawFrame)
        val percentage = (drawable.currentFrame + 1).toDouble() / drawable.videoItem.frames.toDouble()
        callback?.onStep(drawable.currentFrame, percentage)
    }

    private fun onAnimationEnd(animation: Animator?) {
        isAnimating = false
        stopAnimation()
        val drawable = getSVGADrawable()
        if (drawable != null) {
            when (fillMode) {
                FillMode.Backward -> {
                    drawable.currentFrame = mStartFrame
                }
                FillMode.Forward -> {
                    drawable.currentFrame = mEndFrame
                }
                FillMode.Clear -> {
                    drawable.cleared = true
                }
            }
        }
        callback?.onFinished()
    }

    fun clear() {
        bindGeneration++
        playWhenReady = false
        pendingRange = null
        pendingStepFrame = null
        getSVGADrawable()?.cleared = true
        getSVGADrawable()?.clear()
        setImageDrawable(null)
        hold(null)
    }

    fun pauseAnimation() {
        stopAnimation(false)
        callback?.onPause()
    }

    fun stopAnimation() {
        stopAnimation(clear = clearsAfterStop)
    }

    fun stopAnimation(clear: Boolean) {
        playWhenReady = false
        pendingRange = null
        pendingStepFrame = null
        mAnimator?.cancel()
        mAnimator?.removeAllListeners()
        mAnimator?.removeAllUpdateListeners()
        getSVGADrawable()?.stop()
        getSVGADrawable()?.cleared = clear
    }

    fun setVideoItem(videoItem: SVGAVideoEntity?) {
        setVideoItem(videoItem, SVGADynamicEntity())
    }

    fun setVideoItem(videoItem: SVGAVideoEntity?, dynamicItem: SVGADynamicEntity?) {
        val previousDrawable = getSVGADrawable()
        val generation = ++bindGeneration
        hold(videoItem)
        if (videoItem == null) {
            playWhenReady = false
            pendingRange = null
            setImageDrawable(null)
            if (previousDrawable != null) previousDrawable.clear()
            return
        }
        val dynamic = dynamicItem ?: SVGADynamicEntity()
        pendingStepFrame = null
        val drawable = SVGADrawable(videoItem, dynamic)
        drawable.cleared = true
        drawable.scaleType = scaleType
        setImageDrawable(drawable)
        if (previousDrawable != null && previousDrawable !== drawable) {
            previousDrawable.clear()
        }
        SVGADecodeSize.resolve(this) { width, height ->
            if (generation != bindGeneration || getSVGADrawable() !== drawable) return@resolve
            videoItem.decodeForView(width, height) {
                if (generation != bindGeneration || retainedItem !== videoItem) return@decodeForView
                if (getSVGADrawable() !== drawable) return@decodeForView
                val stepFrame = pendingStepFrame
                val shouldPlay = playWhenReady
                val range = pendingRange
                val reverse = pendingReverse
                pendingStepFrame = null
                playWhenReady = false
                pendingRange = null
                drawable.scaleType = scaleType
                if (stepFrame != null) {
                    drawable.currentFrame = stepFrame
                    drawable.cleared = false
                }
                if (shouldPlay) {
                    startAnimation(range, reverse)
                    if (stepFrame != null && stepFrame > 0) {
                        mAnimator?.let {
                            val frames = videoItem.frames.coerceAtLeast(1).toFloat()
                            it.currentPlayTime = (stepFrame / frames * it.duration).toLong()
                        }
                    }
                } else if (!drawable.cleared) {
                    drawable.invalidateSelf()
                }
            }
        }
    }

    private fun hold(videoItem: SVGAVideoEntity?) {
        if (retainedItem === videoItem) return
        val previous = retainedItem
        retainedItem = if (videoItem?.retain() == true) videoItem else null
        previous?.release()
    }

    fun stepToFrame(frame: Int, andPlay: Boolean) {
        val drawable = getSVGADrawable()
        if (drawable == null) {
            if (retainedItem != null) {
                pendingStepFrame = frame.coerceAtLeast(0)
                pendingRange = null
                pendingReverse = false
                playWhenReady = andPlay
            }
            return
        }
        pauseAnimation()
        drawable.currentFrame = frame
        drawable.cleared = false
        if (andPlay) {
            startAnimation()
            mAnimator?.let {
                val frames = drawable.videoItem.frames.coerceAtLeast(1).toFloat()
                it.currentPlayTime = (frame.coerceAtLeast(0) / frames * it.duration).toLong()
            }
        }
    }

    fun stepToPercentage(percentage: Double, andPlay: Boolean) {
        val item = getSVGADrawable()?.videoItem ?: retainedItem ?: return
        if (item.frames <= 0) return
        var frame = (item.frames * percentage).toInt()
        if (frame >= item.frames && frame > 0) {
            frame = item.frames - 1
        }
        stepToFrame(frame, andPlay)
    }

    fun setOnAnimKeyClickListener(clickListener : SVGAClickAreaListener){
        mItemClickAreaListener = clickListener
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event?.action != MotionEvent.ACTION_DOWN) {
            return super.onTouchEvent(event)
        }
        val drawable = getSVGADrawable() ?: return super.onTouchEvent(event)
        val clickAreas = drawable.dynamicItem.mClickMap
        if (clickAreas.isEmpty()) return super.onTouchEvent(event)
        val x = event.x - paddingLeft
        val y = event.y - paddingTop
        val keys = clickAreas.keys.toList()
        for (index in keys.size - 1 downTo 0) {
            val key = keys[index]
            val value = clickAreas[key] ?: continue
            if (x >= value[0] && x <= value[2] && y >= value[1] && y <= value[3]) {
                mItemClickAreaListener?.onClick(key)
                return true
            }
        }

        return super.onTouchEvent(event)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopAnimation(clearsAfterDetached)
        if (clearsAfterDetached) {
            clear()
        } else {
            hold(null)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val item = getSVGADrawable()?.videoItem
        hold(item)
        if (item != null && retainedItem == null) {
            setImageDrawable(null)
        }
    }

    private class AnimatorListener(view: SVGAImageView) : Animator.AnimatorListener {
        private val weakReference = WeakReference<SVGAImageView>(view)

        override fun onAnimationRepeat(animation: Animator) {
            weakReference.get()?.callback?.onRepeat()
        }

        override fun onAnimationEnd(animation: Animator) {
            weakReference.get()?.onAnimationEnd(animation)
        }

        override fun onAnimationCancel(animation: Animator) {
            weakReference.get()?.isAnimating = false
        }

        override fun onAnimationStart(animation: Animator) {
            weakReference.get()?.isAnimating = true
        }
    } // end of AnimatorListener


    private class AnimatorUpdateListener(view: SVGAImageView) : ValueAnimator.AnimatorUpdateListener {
        private val weakReference = WeakReference<SVGAImageView>(view)

        override fun onAnimationUpdate(animation: ValueAnimator) {
            weakReference.get()?.onAnimatorUpdate(animation)
        }
    } // end of AnimatorUpdateListener
}