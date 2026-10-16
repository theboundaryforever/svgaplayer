package com.opensource.svgaplayer.drawer

import android.graphics.Canvas
import android.widget.ImageView
import com.opensource.svgaplayer.SVGAVideoEntity
import com.opensource.svgaplayer.entities.SVGAVideoSpriteFrameEntity
import com.opensource.svgaplayer.utils.Pools
import com.opensource.svgaplayer.utils.SVGAScaleInfo
import kotlin.math.max

/**
 * Created by cuiminghui on 2017/3/29.
 */

open internal class SGVADrawer(val videoItem: SVGAVideoEntity) {

    val scaleInfo = SVGAScaleInfo()

    private val spritePool = Pools.SimplePool<SVGADrawerSprite>(max(1, videoItem.spriteList.size))

    inner class SVGADrawerSprite(var _matteKey: String? = null, var _imageKey: String? = null, var _frameEntity: SVGAVideoSpriteFrameEntity? = null) {
        val matteKey get() = _matteKey
        val imageKey get() = _imageKey
        val frameEntity get() = _frameEntity!!
        internal var bitmapKey: String? = null
        internal var isMatte = false
    }

    private val frameSprites = ArrayList<SVGADrawerSprite>()

    /**
     * 返回的列表每帧复用，用完必须调用 releaseFrameSprites。
     */
    internal fun requestFrameSprites(frameIndex: Int): List<SVGADrawerSprite> {
        frameSprites.clear()
        videoItem.spriteList.forEach {
            if (frameIndex < 0 || frameIndex >= it.frames.size) return@forEach
            if (it.imageKey == null) return@forEach
            if (!it.isMatte && it.frames[frameIndex].alpha <= 0.0) return@forEach
            frameSprites.add((spritePool.acquire() ?: SVGADrawerSprite()).apply {
                _matteKey = it.matteKey
                _imageKey = it.imageKey
                _frameEntity = it.frames[frameIndex]
                bitmapKey = it.bitmapKey
                isMatte = it.isMatte
            })
        }
        return frameSprites
    }

    internal fun releaseFrameSprites(sprites: List<SVGADrawerSprite>) {
        sprites.forEach { spritePool.release(it) }
        if (sprites === frameSprites) frameSprites.clear()
    }

    open fun drawFrame(canvas : Canvas, frameIndex: Int, scaleType: ImageView.ScaleType) {
        scaleInfo.performScaleType(canvas.width.toFloat(),canvas.height.toFloat(), videoItem.videoSize.width.toFloat(), videoItem.videoSize.height.toFloat(), scaleType)
    }

}
