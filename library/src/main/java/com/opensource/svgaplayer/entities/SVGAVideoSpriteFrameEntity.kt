package com.opensource.svgaplayer.entities

import android.graphics.Matrix
import com.opensource.svgaplayer.proto.FrameEntity
import com.opensource.svgaplayer.utils.SVGARect

import org.json.JSONObject

/**
 * Created by cuiminghui on 2016/10/17.
 */
internal class SVGAVideoSpriteFrameEntity {

    var alpha: Double
    var layout = EMPTY_LAYOUT
    // 只读：可能与其他帧共用，不能原地修改
    var transform: Matrix = IDENTITY
    var maskPath: SVGAPathEntity? = null
    var shapes: List<SVGAVideoShapeEntity> = listOf()

    constructor(obj: JSONObject) {
        this.alpha = obj.optDouble("alpha", 0.0)
        obj.optJSONObject("layout")?.let {
            layout = SVGARect(it.optDouble("x", 0.0), it.optDouble("y", 0.0), it.optDouble("width", 0.0), it.optDouble("height", 0.0))
        }
        obj.optJSONObject("transform")?.let {
            val arr = FloatArray(9)
            val a = it.optDouble("a", 1.0)
            val b = it.optDouble("b", 0.0)
            val c = it.optDouble("c", 0.0)
            val d = it.optDouble("d", 1.0)
            val tx = it.optDouble("tx", 0.0)
            val ty = it.optDouble("ty", 0.0)
            arr[0] = a.toFloat()
            arr[1] = c.toFloat()
            arr[2] = tx.toFloat()
            arr[3] = b.toFloat()
            arr[4] = d.toFloat()
            arr[5] = ty.toFloat()
            arr[6] = 0.0.toFloat()
            arr[7] = 0.0.toFloat()
            arr[8] = 1.0.toFloat()
            if (!isIdentity(arr)) transform = Matrix().apply { setValues(arr) }
        }
        obj.optString("clipPath")?.let { d ->
            if (d.isNotEmpty()) {
                maskPath = SVGAPathEntity(d)
            }
        }
        obj.optJSONArray("shapes")?.let {
            val mutableList: MutableList<SVGAVideoShapeEntity> = mutableListOf()
            for (i in 0 until it.length()) {
                it.optJSONObject(i)?.let {
                    mutableList.add(SVGAVideoShapeEntity(it))
                }
            }
            shapes = mutableList.toList()
        }
    }

    constructor(obj: FrameEntity) : this(obj, null, null)

    /**
     * 与上一帧的 layout / transform / clipPath 相同时直接复用上一帧的对象。
     * 静止或只改透明度的精灵连续几百帧都一样，不必每帧各建一个 Matrix 和 Path。
     */
    constructor(obj: FrameEntity, previousObj: FrameEntity?, previous: SVGAVideoSpriteFrameEntity?) {
        this.alpha = (obj.alpha ?: 0.0f).toDouble()
        val reusable = previous != null && previousObj != null
        if (reusable && obj.layout == previousObj!!.layout) {
            this.layout = previous!!.layout
        } else obj.layout?.let {
            this.layout = SVGARect((it.x ?: 0.0f).toDouble(), (it.y
                    ?: 0.0f).toDouble(), (it.width ?: 0.0f).toDouble(), (it.height
                    ?: 0.0f).toDouble())
        }
        if (reusable && obj.transform == previousObj!!.transform) {
            this.transform = previous!!.transform
        } else obj.transform?.let {
            val arr = FloatArray(9)
            val a = it.a ?: 1.0f
            val b = it.b ?: 0.0f
            val c = it.c ?: 0.0f
            val d = it.d ?: 1.0f
            val tx = it.tx ?: 0.0f
            val ty = it.ty ?: 0.0f
            arr[0] = a
            arr[1] = c
            arr[2] = tx
            arr[3] = b
            arr[4] = d
            arr[5] = ty
            arr[6] = 0.0f
            arr[7] = 0.0f
            arr[8] = 1.0f
            if (!isIdentity(arr)) transform = Matrix().apply { setValues(arr) }
        }
        obj.clipPath?.takeIf { it.isNotEmpty() }?.let {
            maskPath = if (reusable && it == previousObj!!.clipPath) previous!!.maskPath else SVGAPathEntity(it)
        }
        // 导出器没写 keep、但内容和上一帧相同时，继续共用同一份 shape，避免每帧复制路径字符串和 Path
        this.shapes = if (reusable && obj.shapes == previousObj!!.shapes) {
            previous!!.shapes
        } else {
            obj.shapes.map { SVGAVideoShapeEntity(it) }
        }
    }

    private fun isIdentity(values: FloatArray): Boolean {
        return values[0] == 1f && values[1] == 0f && values[2] == 0f &&
            values[3] == 0f && values[4] == 1f && values[5] == 0f
    }

    private companion object {
        private val IDENTITY = Matrix()
        private val EMPTY_LAYOUT = SVGARect(0.0, 0.0, 0.0, 0.0)
    }
}
