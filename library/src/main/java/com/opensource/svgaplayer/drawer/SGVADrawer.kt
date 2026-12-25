package com.opensource.svgaplayer.drawer

import android.graphics.Canvas
import android.widget.ImageView
import com.opensource.svgaplayer.SVGAVideoEntity
import com.opensource.svgaplayer.entities.SVGAVideoSpriteEntity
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

    inner class SVGADrawerSprite(var _matteKey: String? = null, var _imageKey: String? = null) {
        private val frameSlot = SVGAVideoSpriteFrameEntity()
        val matteKey get() = _matteKey
        val imageKey get() = _imageKey
        val frameEntity get() = frameSlot

        fun bind(sprite: SVGAVideoSpriteEntity, frameIndex: Int) {
            _matteKey = sprite.matteKey
            _imageKey = sprite.imageKey
            sprite.writeFrame(frameIndex, frameSlot)
        }
    }

    internal fun requestFrameSprites(frameIndex: Int): List<SVGADrawerSprite> {
        return videoItem.spriteList.mapNotNull {
            if (frameIndex < 0 || frameIndex >= it.frameCount) return@mapNotNull null
            (spritePool.acquire() ?: SVGADrawerSprite()).apply { bind(it, frameIndex) }
        }
    }

    internal fun releaseFrameSprites(sprites: List<SVGADrawerSprite>) {
        sprites.forEach { spritePool.release(it) }
    }

    open fun drawFrame(canvas : Canvas, frameIndex: Int, scaleType: ImageView.ScaleType) {
        videoItem.onFrame(frameIndex)
        scaleInfo.performScaleType(canvas.width.toFloat(),canvas.height.toFloat(), videoItem.videoSize.width.toFloat(), videoItem.videoSize.height.toFloat(), scaleType)
    }

}
