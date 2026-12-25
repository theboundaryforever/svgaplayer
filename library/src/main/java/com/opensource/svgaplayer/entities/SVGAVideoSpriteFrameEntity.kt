package com.opensource.svgaplayer.entities

import android.graphics.Matrix

/**
 * 绘制时复用的一帧数据。数值来自 [SVGAVideoSpriteEntity] 的数组，
 * 不按帧分配对象；遮罩和矢量只在这一帧真有内容时才挂上引用。
 */
internal class SVGAVideoSpriteFrameEntity {
    var alpha: Double = 0.0
    var layoutWidth: Double = 0.0
    var layoutHeight: Double = 0.0
    var transformA = 1.0f
    var transformB = 0.0f
    var transformC = 0.0f
    var transformD = 1.0f
    var transformTx = 0.0f
    var transformTy = 0.0f
    var maskPath: SVGAPathEntity? = null
    var shapes: List<SVGAVideoShapeEntity> = emptyList()

    private val matrixValues = FloatArray(9)

    fun loadTransform(out: Matrix) {
        matrixValues[0] = transformA
        matrixValues[1] = transformC
        matrixValues[2] = transformTx
        matrixValues[3] = transformB
        matrixValues[4] = transformD
        matrixValues[5] = transformTy
        matrixValues[6] = 0.0f
        matrixValues[7] = 0.0f
        matrixValues[8] = 1.0f
        out.setValues(matrixValues)
    }
}
