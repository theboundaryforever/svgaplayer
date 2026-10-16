package com.opensource.svgaplayer.entities

import android.graphics.Path
import com.opensource.svgaplayer.utils.SVGAPoint
import java.util.*

private val VALID_METHODS: Set<String> = setOf("M", "L", "H", "V", "C", "S", "Q", "R", "A", "Z", "m", "l", "h", "v", "c", "s", "q", "r", "a", "z")

class SVGAPathEntity(originValue: String) {

    // 生成 Path 后置空，每帧的遮罩路径字符串不再常驻
    private var replacedValue: String? = if (originValue.contains(",")) originValue.replace(",", " ") else originValue

    @Volatile
    private var cachedPath: Path? = null

    fun buildPath(toPath: Path) {
        toPath.set(obtainPath(null))
    }

    /**
     * 在解码线程预先生成，首轮播放不再在主线程解析字符串。
     * 同一份动画里相同的路径字符串共用一个 Path，绘制时只读。
     */
    internal fun prepare(cache: MutableMap<String, Path>?) {
        obtainPath(cache)
    }

    private fun obtainPath(cache: MutableMap<String, Path>?): Path {
        cachedPath?.let { return it }
        val value = replacedValue ?: ""
        val path = cache?.getOrPut(value) { parse(value) } ?: parse(value)
        cachedPath = path
        replacedValue = null
        return path
    }

    private fun parse(value: String): Path {
        val path = Path()
        val segments = StringTokenizer(value, "MLHVCSQRAZmlhvcsqraz", true)
        var currentMethod = ""
        while (segments.hasMoreTokens()) {
            val segment = segments.nextToken()
            if (segment.isEmpty()) { continue }
            if (VALID_METHODS.contains(segment)) {
                currentMethod = segment
                if (currentMethod == "Z" || currentMethod == "z") { operate(path, currentMethod, StringTokenizer("", "")) }
            }
            else {
                operate(path, currentMethod, StringTokenizer(segment, " "))
            }
        }
        return path
    }

    private fun operate(finalPath: Path, method: String, args: StringTokenizer) {
        var x0 = 0.0f
        var y0 = 0.0f
        var x1 = 0.0f
        var y1 = 0.0f
        var x2 = 0.0f
        var y2 = 0.0f
        try {
            var index = 0
            while (args.hasMoreTokens()) {
                val s = args.nextToken()
                if (s.isEmpty()) {continue}
                if (index == 0) { x0 = s.toFloat() }
                if (index == 1) { y0 = s.toFloat() }
                if (index == 2) { x1 = s.toFloat() }
                if (index == 3) { y1 = s.toFloat() }
                if (index == 4) { x2 = s.toFloat() }
                if (index == 5) { y2 = s.toFloat() }
                index++
            }
        } catch (e: Exception) {}
        var currentPoint = SVGAPoint(0.0f, 0.0f, 0.0f)
        if (method == "M") {
            finalPath.moveTo(x0, y0)
            currentPoint = SVGAPoint(x0, y0, 0.0f)
        } else if (method == "m") {
            finalPath.rMoveTo(x0, y0)
            currentPoint = SVGAPoint(currentPoint.x + x0, currentPoint.y + y0, 0.0f)
        }
        if (method == "L") {
            finalPath.lineTo(x0, y0)
        } else if (method == "l") {
            finalPath.rLineTo(x0, y0)
        }
        if (method == "C") {
            finalPath.cubicTo(x0, y0, x1, y1, x2, y2)
        } else if (method == "c") {
            finalPath.rCubicTo(x0, y0, x1, y1, x2, y2)
        }
        if (method == "Q") {
            finalPath.quadTo(x0, y0, x1, y1)
        } else if (method == "q") {
            finalPath.rQuadTo(x0, y0, x1, y1)
        }
        if (method == "H") {
            finalPath.lineTo(x0, currentPoint.y)
        } else if (method == "h") {
            finalPath.rLineTo(x0, 0f)
        }
        if (method == "V") {
            finalPath.lineTo(currentPoint.x, x0)
        } else if (method == "v") {
            finalPath.rLineTo(0f, x0)
        }
        if (method == "Z") {
            finalPath.close()
        }
        else if (method == "z") {
            finalPath.close()
        }
    }

}
