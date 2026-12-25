package com.opensource.svgaplayer.entities

import com.opensource.svgaplayer.proto.ShapeEntity
import com.opensource.svgaplayer.proto.SpriteEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一个图层的全部帧。透明度、宽高和变换打进数组，避免一帧一个对象。
 * 遮罩路径和矢量只在出现过的图层上分配稀疏表。
 */
internal class SVGAVideoSpriteEntity private constructor(
    val imageKey: String?,
    val matteKey: String?,
    val frameCount: Int,
    private val alphas: FloatArray,
    private val sizes: FloatArray,
    private val transforms: FloatArray,
    private val masks: Array<SVGAPathEntity?>?,
    private val shapes: Array<List<SVGAVideoShapeEntity>?>?
) {

    constructor(obj: JSONObject) : this(packJson(obj))

    constructor(obj: SpriteEntity) : this(packProto(obj))

    private constructor(packed: Packed) : this(
        packed.imageKey,
        packed.matteKey,
        packed.count,
        packed.alphas,
        packed.sizes,
        packed.transforms,
        packed.masks,
        packed.shapes
    )

    fun alphaAt(frameIndex: Int): Float = alphas[frameIndex]

    fun layoutWidthAt(frameIndex: Int): Float = sizes[frameIndex * 2]

    fun layoutHeightAt(frameIndex: Int): Float = sizes[frameIndex * 2 + 1]

    fun transformAAt(frameIndex: Int): Float = transforms[frameIndex * 6]

    fun transformBAt(frameIndex: Int): Float = transforms[frameIndex * 6 + 1]

    fun transformCAt(frameIndex: Int): Float = transforms[frameIndex * 6 + 2]

    fun transformDAt(frameIndex: Int): Float = transforms[frameIndex * 6 + 3]

    fun writeFrame(frameIndex: Int, out: SVGAVideoSpriteFrameEntity) {
        val sizeOffset = frameIndex * 2
        val transformOffset = frameIndex * 6
        out.alpha = alphas[frameIndex].toDouble()
        out.layoutWidth = sizes[sizeOffset].toDouble()
        out.layoutHeight = sizes[sizeOffset + 1].toDouble()
        out.transformA = transforms[transformOffset]
        out.transformB = transforms[transformOffset + 1]
        out.transformC = transforms[transformOffset + 2]
        out.transformD = transforms[transformOffset + 3]
        out.transformTx = transforms[transformOffset + 4]
        out.transformTy = transforms[transformOffset + 5]
        out.maskPath = masks?.get(frameIndex)
        out.shapes = shapes?.get(frameIndex) ?: emptyList()
    }

    private class Packed(
        val imageKey: String?,
        val matteKey: String?,
        val count: Int,
        val alphas: FloatArray,
        val sizes: FloatArray,
        val transforms: FloatArray,
        val masks: Array<SVGAPathEntity?>?,
        val shapes: Array<List<SVGAVideoShapeEntity>?>?
    )

    private class ShapeFrames(private val count: Int) {
        var masks: Array<SVGAPathEntity?>? = null
        var shapes: Array<List<SVGAVideoShapeEntity>?>? = null
        private var hasLast = false
        private var lastShapes: List<SVGAVideoShapeEntity> = emptyList()

        fun addMask(index: Int, path: String?) {
            if (path.isNullOrEmpty()) return
            val table = masks ?: arrayOfNulls<SVGAPathEntity>(count).also { masks = it }
            table[index] = SVGAPathEntity(path)
        }

        fun addShapes(index: Int, keep: Boolean, parse: () -> List<SVGAVideoShapeEntity>) {
            val resolved = if (keep && hasLast) lastShapes else parse()
            hasLast = true
            lastShapes = resolved
            if (resolved.isEmpty()) return
            val table = shapes ?: arrayOfNulls<List<SVGAVideoShapeEntity>>(count).also { shapes = it }
            table[index] = resolved
        }
    }

    private companion object {
        fun packJson(obj: JSONObject): Packed {
            val framesJson = obj.optJSONArray("frames")
            val frames = ArrayList<JSONObject>()
            if (framesJson != null) {
                for (index in 0 until framesJson.length()) {
                    framesJson.optJSONObject(index)?.let { frames.add(it) }
                }
            }
            return pack(obj.optString("imageKey"), obj.optString("matteKey"), frames.size) { index, shapes ->
                val frame = frames[index]
                shapes.addMask(index, frame.optString("clipPath"))
                val shapesJson = frame.optJSONArray("shapes")
                shapes.addShapes(index, isKeep(shapesJson)) {
                    readJsonShapes(shapesJson)
                }
                FrameValues(
                    frame.optDouble("alpha", 0.0).toFloat(),
                    frame.optJSONObject("layout"),
                    frame.optJSONObject("transform")
                )
            }
        }

        fun packProto(obj: SpriteEntity): Packed {
            val frames = obj.frames ?: emptyList()
            return pack(obj.imageKey, obj.matteKey, frames.size) { index, shapes ->
                val frame = frames[index]
                shapes.addMask(index, frame.clipPath)
                val shapeList = frame.shapes
                val keep = !shapeList.isNullOrEmpty() && shapeList[0].type == ShapeEntity.ShapeType.KEEP
                shapes.addShapes(index, keep) {
                    if (shapeList.isNullOrEmpty()) {
                        emptyList()
                    } else {
                        shapeList.map { SVGAVideoShapeEntity(it) }
                    }
                }
                FrameValues(frame.alpha ?: 0f, frame.layout, frame.transform)
            }
        }

        private fun pack(
            imageKey: String?,
            matteKey: String?,
            count: Int,
            read: (Int, ShapeFrames) -> FrameValues
        ): Packed {
            val alphas = FloatArray(count)
            val sizes = FloatArray(count * 2)
            val transforms = newTransforms(count)
            val shapes = ShapeFrames(count)
            for (index in 0 until count) {
                val values = read(index, shapes)
                alphas[index] = values.alpha
                val sizeOffset = index * 2
                sizes[sizeOffset] = values.width
                sizes[sizeOffset + 1] = values.height
                if (!values.identity) {
                    val transformOffset = index * 6
                    transforms[transformOffset] = values.a
                    transforms[transformOffset + 1] = values.b
                    transforms[transformOffset + 2] = values.c
                    transforms[transformOffset + 3] = values.d
                    transforms[transformOffset + 4] = values.tx
                    transforms[transformOffset + 5] = values.ty
                }
            }
            return Packed(imageKey, matteKey, count, alphas, sizes, transforms, shapes.masks, shapes.shapes)
        }

        private fun newTransforms(count: Int): FloatArray {
            val values = FloatArray(count * 6)
            var index = 0
            while (index < values.size) {
                values[index] = 1f
                values[index + 3] = 1f
                index += 6
            }
            return values
        }

        private fun isKeep(shapes: JSONArray?): Boolean {
            if (shapes == null) return false
            for (index in 0 until shapes.length()) {
                val item = shapes.optJSONObject(index) ?: continue
                return item.optString("type").equals("keep", ignoreCase = true)
            }
            return false
        }

        private fun readJsonShapes(shapes: JSONArray?): List<SVGAVideoShapeEntity> {
            if (shapes == null || shapes.length() == 0) return emptyList()
            val list = ArrayList<SVGAVideoShapeEntity>(shapes.length())
            for (index in 0 until shapes.length()) {
                shapes.optJSONObject(index)?.let { list.add(SVGAVideoShapeEntity(it)) }
            }
            return list
        }
    }

    private class FrameValues(
        val alpha: Float,
        val width: Float,
        val height: Float,
        val a: Float,
        val b: Float,
        val c: Float,
        val d: Float,
        val tx: Float,
        val ty: Float,
        val identity: Boolean
    ) {
        constructor(alpha: Float, layout: org.json.JSONObject?, transform: org.json.JSONObject?) : this(
            alpha,
            layout?.optDouble("width", 0.0)?.toFloat() ?: 0f,
            layout?.optDouble("height", 0.0)?.toFloat() ?: 0f,
            transform?.optDouble("a", 1.0)?.toFloat() ?: 1f,
            transform?.optDouble("b", 0.0)?.toFloat() ?: 0f,
            transform?.optDouble("c", 0.0)?.toFloat() ?: 0f,
            transform?.optDouble("d", 1.0)?.toFloat() ?: 1f,
            transform?.optDouble("tx", 0.0)?.toFloat() ?: 0f,
            transform?.optDouble("ty", 0.0)?.toFloat() ?: 0f,
            transform == null
        )

        constructor(alpha: Float, layout: com.opensource.svgaplayer.proto.Layout?, transform: com.opensource.svgaplayer.proto.Transform?) : this(
            alpha,
            layout?.width ?: 0f,
            layout?.height ?: 0f,
            transform?.a ?: 1f,
            transform?.b ?: 0f,
            transform?.c ?: 0f,
            transform?.d ?: 1f,
            transform?.tx ?: 0f,
            transform?.ty ?: 0f,
            transform == null
        )
    }
}
