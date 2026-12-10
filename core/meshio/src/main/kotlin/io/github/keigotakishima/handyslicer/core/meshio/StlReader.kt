package io.github.keigotakishima.handyslicer.core.meshio

import io.github.keigotakishima.handyslicer.core.model.Mesh
import java.nio.ByteBuffer
import java.nio.ByteOrder

class MeshFormatException(message: String) : Exception(message)

/**
 * STL 読み込み（バイナリ / ASCII の自動判別）。
 * ファイル内の法線は使わず、頂点から計算し直す（壊れた法線の STL が多いため）。
 */
object StlReader {

    fun read(bytes: ByteArray): Mesh {
        val positions = when {
            isBinary(bytes) -> readBinary(bytes)
            looksAscii(bytes) -> readAscii(bytes)
            bytes.size >= 84 -> readBinary(bytes, lenient = true)
            else -> throw MeshFormatException("STL ファイルとして読み込めません")
        }
        if (positions.isEmpty()) throw MeshFormatException("三角形が 1 つもありません")
        for (v in positions) if (!v.isFinite()) throw MeshFormatException("座標に不正な値（NaN / 無限大）が含まれています")
        return Mesh.fromTriangles(positions)
    }

    private fun isBinary(b: ByteArray): Boolean {
        if (b.size < 84) return false
        val n = ByteBuffer.wrap(b, 80, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL
        return 84L + n * 50L == b.size.toLong()
    }

    private fun looksAscii(b: ByteArray): Boolean {
        var i = 0
        while (i < b.size && (b[i] == ' '.code.toByte() || b[i] == '\t'.code.toByte() || b[i] == '\r'.code.toByte() || b[i] == '\n'.code.toByte())) i++
        val head = String(b, i, minOf(5, b.size - i), Charsets.US_ASCII)
        if (!head.equals("solid", ignoreCase = true)) return false
        // バイナリでもヘッダーが "solid" で始まるものがあるので、"facet" があるかも確認する
        val probe = String(b, 0, minOf(b.size, 4096), Charsets.US_ASCII)
        return probe.contains("facet", ignoreCase = true) || probe.contains("endsolid", ignoreCase = true)
    }

    private fun readBinary(b: ByteArray, lenient: Boolean = false): FloatArray {
        val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
        val declared = buf.getInt(80).toLong() and 0xffffffffL
        val available = (b.size - 84) / 50L
        val n = if (lenient) minOf(declared, available) else declared
        if (n <= 0L) throw MeshFormatException("三角形が 1 つもありません")
        if (n > Int.MAX_VALUE / 9) throw MeshFormatException("三角形が多すぎます")
        val out = FloatArray((n * 9).toInt())
        var o = 0
        for (t in 0 until n.toInt()) {
            val base = 84 + t * 50 + 12 // 法線 12 バイトを飛ばす
            for (k in 0 until 9) out[o++] = buf.getFloat(base + k * 4)
        }
        return out
    }

    private fun readAscii(b: ByteArray): FloatArray {
        val out = FloatList()
        var i = 0
        val n = b.size
        fun skipSpace() {
            while (i < n) {
                val c = b[i].toInt()
                if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) i++ else break
            }
        }
        fun token(): String? {
            skipSpace()
            if (i >= n) return null
            val start = i
            while (i < n) {
                val c = b[i].toInt()
                if (c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code) break
                i++
            }
            return String(b, start, i - start, Charsets.US_ASCII)
        }
        while (true) {
            val t = token() ?: break
            if (t.equals("vertex", ignoreCase = true)) {
                for (k in 0 until 3) {
                    val v = token() ?: throw MeshFormatException("ASCII STL の頂点が途中で終わっています")
                    out.add(v.toFloatOrNull() ?: throw MeshFormatException("ASCII STL の数値が読めません: $v"))
                }
            }
        }
        if (out.size % 9 != 0) throw MeshFormatException("ASCII STL の頂点数が 3 の倍数ではありません")
        return out.toArray()
    }

    private class FloatList {
        private var data = FloatArray(1024)
        var size = 0
            private set

        fun add(v: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = v
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }
}
