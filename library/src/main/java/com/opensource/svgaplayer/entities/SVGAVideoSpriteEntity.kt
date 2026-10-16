package com.opensource.svgaplayer.entities

import com.opensource.svgaplayer.proto.FrameEntity
import com.opensource.svgaplayer.proto.SpriteEntity
import org.json.JSONObject

/**
 * Created by cuiminghui on 2016/10/17.
 */
internal class SVGAVideoSpriteEntity {

    val imageKey: String?

    val matteKey: String?

    val frames: List<SVGAVideoSpriteFrameEntity>

    /** imageKey 以 .matte 结尾，绘制时每帧都要判断，这里只算一次 */
    val isMatte: Boolean

    /** 去掉 .matte 后缀的位图 key */
    val bitmapKey: String?

    constructor(obj: JSONObject) {
        this.imageKey = obj.optString("imageKey")
        this.matteKey = obj.optString("matteKey")
        val mutableFrames: MutableList<SVGAVideoSpriteFrameEntity> = mutableListOf()
        obj.optJSONArray("frames")?.let {
            for (i in 0 until it.length()) {
                it.optJSONObject(i)?.let {
                    val frameItem = SVGAVideoSpriteFrameEntity(it)
                    if (frameItem.shapes.isNotEmpty()) {
                        frameItem.shapes.first().let {
                            if (it.isKeep && mutableFrames.size > 0) {
                                frameItem.shapes = mutableFrames.last().shapes
                            }
                        }
                    }
                    mutableFrames.add(frameItem)
                }
            }
        }
        frames = mutableFrames.toList()
        isMatte = imageKey?.endsWith(MATTE_SUFFIX) == true
        bitmapKey = stripMatte(imageKey)
    }

    constructor(obj: SpriteEntity) {
        this.imageKey = obj.imageKey
        this.matteKey = obj.matteKey
        var lastFrame: SVGAVideoSpriteFrameEntity? = null
        var lastObj: FrameEntity? = null
        frames = obj.frames?.map {
            val frameItem = SVGAVideoSpriteFrameEntity(it, lastObj, lastFrame)
            if (frameItem.shapes.isNotEmpty()) {
                frameItem.shapes.first().let {
                    if (it.isKeep) {
                        lastFrame?.let {
                            frameItem.shapes = it.shapes
                        }
                    }
                }
            }
            lastFrame = frameItem
            lastObj = it
            return@map frameItem
        } ?: listOf()
        isMatte = imageKey?.endsWith(MATTE_SUFFIX) == true
        bitmapKey = stripMatte(imageKey)
    }

    private fun stripMatte(key: String?): String? {
        if (key == null || !key.endsWith(MATTE_SUFFIX)) return key
        return key.substring(0, key.length - MATTE_SUFFIX.length)
    }

    private companion object {
        private const val MATTE_SUFFIX = ".matte"
    }
}
