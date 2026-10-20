package com.opensource.svgaplayer.entities

import android.graphics.Matrix
import com.opensource.svgaplayer.proto.FrameEntity
import com.opensource.svgaplayer.utils.SVGARect

import org.json.JSONObject

/**
 * Created by cuiminghui on 2016/10/17.
 *
 * 一部动画动辄几百图层 × 几百帧，帧对象有几十万个，所以这里不能给每帧都建
 * Matrix / Rect 对象（Matrix 还带 native 分配）。变换只存 6 个 float，
 * 绘制时再灌进共享的 Matrix；没有布局的帧共享同一个零布局对象。
 */
internal class SVGAVideoSpriteFrameEntity {

    var alpha: Double
    var layout: SVGARect = ZERO_LAYOUT
    var transformA = 1.0f
    var transformB = 0.0f
    var transformC = 0.0f
    var transformD = 1.0f
    var transformTx = 0.0f
    var transformTy = 0.0f
    var maskPath: SVGAPathEntity? = null
    var shapes: List<SVGAVideoShapeEntity> = emptyList()

    /** 把本帧变换写入给定的 Matrix（绘制时用共享 Matrix 反复调用，不新建对象）。 */
    fun loadTransform(out: Matrix) {
        val values = scratchValues
        values[0] = transformA
        values[1] = transformC
        values[2] = transformTx
        values[3] = transformB
        values[4] = transformD
        values[5] = transformTy
        values[6] = 0.0f
        values[7] = 0.0f
        values[8] = 1.0f
        out.setValues(values)
    }

    constructor(obj: JSONObject) {
        this.alpha = obj.optDouble("alpha", 0.0)
        obj.optJSONObject("layout")?.let {
            layout = SVGARect(it.optDouble("x", 0.0), it.optDouble("y", 0.0), it.optDouble("width", 0.0), it.optDouble("height", 0.0))
        }
        obj.optJSONObject("transform")?.let {
            transformA = it.optDouble("a", 1.0).toFloat()
            transformB = it.optDouble("b", 0.0).toFloat()
            transformC = it.optDouble("c", 0.0).toFloat()
            transformD = it.optDouble("d", 1.0).toFloat()
            transformTx = it.optDouble("tx", 0.0).toFloat()
            transformTy = it.optDouble("ty", 0.0).toFloat()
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

    constructor(obj: FrameEntity) {
        this.alpha = (obj.alpha ?: 0.0f).toDouble()
        obj.layout?.let {
            this.layout = SVGARect((it.x ?: 0.0f).toDouble(), (it.y
                    ?: 0.0f).toDouble(), (it.width ?: 0.0f).toDouble(), (it.height
                    ?: 0.0f).toDouble())
        }
        obj.transform?.let {
            transformA = it.a ?: 1.0f
            transformB = it.b ?: 0.0f
            transformC = it.c ?: 0.0f
            transformD = it.d ?: 1.0f
            transformTx = it.tx ?: 0.0f
            transformTy = it.ty ?: 0.0f
        }
        obj.clipPath?.takeIf { it.isNotEmpty() }?.let {
            maskPath = SVGAPathEntity(it)
        }
        this.shapes = if (obj.shapes.isEmpty()) {
            emptyList()
        } else {
            obj.shapes.map {
                return@map SVGAVideoShapeEntity(it)
            }
        }
    }

    private companion object {
        private val ZERO_LAYOUT = SVGARect(0.0, 0.0, 0.0, 0.0)
        private val scratchValues = FloatArray(9)
    }

}
