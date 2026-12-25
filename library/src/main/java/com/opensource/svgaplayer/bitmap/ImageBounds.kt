package com.opensource.svgaplayer.bitmap

/**
 * 从 PNG / JPEG 文件头读出宽高和是否有透明通道，避免为了算采样率再整图解析一次。
 */
internal object ImageBounds {

    class Header(val width: Int, val height: Int, val hasAlpha: Boolean)

    fun read(bytes: ByteArray, length: Int = bytes.size): Header? {
        if (length >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            val size = jpegSize(bytes, length)
            return Header(size?.first ?: 0, size?.second ?: 0, false)
        }
        if (!isPng(bytes, length) || length < 26) return null
        val width = readInt(bytes, 16)
        val height = readInt(bytes, 20)
        val colorType = bytes[25].toInt() and 0xFF
        val hasAlpha = colorType == 4 || colorType == 6 || colorType == 3 || pngHasTrns(bytes, length)
        return Header(width, height, hasAlpha)
    }

    private fun isPng(bytes: ByteArray, length: Int): Boolean {
        return length >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
    }

    private fun jpegSize(bytes: ByteArray, length: Int): Pair<Int, Int>? {
        var offset = 2
        while (offset + 8 < length) {
            if (bytes[offset] != 0xFF.toByte()) {
                offset++
                continue
            }
            while (offset < length && bytes[offset] == 0xFF.toByte()) offset++
            if (offset >= length) return null
            val marker = bytes[offset].toInt() and 0xFF
            offset++
            if (marker == 0xD8 || marker == 0xD9 || marker == 0x01 || marker in 0xD0..0xD7) continue
            if (offset + 1 >= length) return null
            val segmentLength = ((bytes[offset].toInt() and 0xFF) shl 8) or (bytes[offset + 1].toInt() and 0xFF)
            if (segmentLength < 2 || offset + segmentLength > length) return null
            val startOfFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (startOfFrame) {
                if (segmentLength < 7) return null
                val height = ((bytes[offset + 3].toInt() and 0xFF) shl 8) or (bytes[offset + 4].toInt() and 0xFF)
                val width = ((bytes[offset + 5].toInt() and 0xFF) shl 8) or (bytes[offset + 6].toInt() and 0xFF)
                if (width > 0 && height > 0) return width to height
                return null
            }
            offset += segmentLength
        }
        return null
    }

    private fun pngHasTrns(bytes: ByteArray, length: Int): Boolean {
        var offset = 8
        val limit = minOf(length, 64 * 1024)
        while (offset + 8 <= limit) {
            val chunkLength = readInt(bytes, offset)
            if (chunkLength < 0 || offset + 12 + chunkLength > limit) return false
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            if (type == "tRNS") return true
            if (type == "IDAT" || type == "IEND") return false
            offset += 12 + chunkLength
        }
        return false
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int {
        return ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
    }
}
