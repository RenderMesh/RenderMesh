package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.animation.bezierTime
import io.github.micheanl.rendermesh.format.xml.*
import java.lang.foreign.Arena
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.StringTokenizer
import org.w3c.dom.Element

internal class ColladaCurve(
    sampler: Element, sources: Map<String, Element>, arena: Arena, private val width: Int,
) {
    private val data: FloatBuffer
    private val stride: Int
    private val count: Int
    val end: Float

    init {
        val inputs = sampler.inputs()
        fun source(key: String) = inputs[key]?.let { sources.getValue(it.ref("source")) }
        fun values(key: String) = source(key)?.let { ColladaInputs.Values(it, arena) }
        val times = requireNotNull(values("INPUT"))
        val output = requireNotNull(values("OUTPUT"))
        count = times.count
        require(count > 0 && output.count == count && width in 1..output.stride)
        val modes = source("INTERPOLATION")?.child("Name_array")?.let { StringTokenizer(it.textContent) }
        val incoming = values("IN_TANGENT")
        val outgoing = values("OUT_TANGENT")
        val controls = incoming != null && outgoing != null
        stride = 2 + width * if (controls) 5 else 1
        data = Arena.ofAuto().allocate(Math.multiplyExact(count, stride) * 4L, 16)
            .asByteBuffer().order(ByteOrder.nativeOrder()).asFloatBuffer()
        var previous = Float.NEGATIVE_INFINITY
        for (i in 0 until count) {
            val time = times[i, 0]
            require(time.isFinite() && time >= previous)
            val mode = when (if (modes?.hasMoreTokens() == true) modes.nextToken() else null) {
                "STEP" -> STEP
                "BEZIER" -> if (controls) BEZIER else LINEAR
                "HERMITE" -> if (controls) HERMITE else LINEAR
                else -> LINEAR
            }
            data.put(time).put(mode)
            for (k in 0 until width) data.put(output[i, k].also { require(it.isFinite()) })
            if (incoming != null && outgoing != null) {
                tangents(incoming, i, time)
                tangents(outgoing, i, time)
            }
            previous = time
        }
        end = previous
    }

    private fun tangents(source: ColladaInputs.Values, i: Int, time: Float) {
        require(i < source.count && source.stride >= width)
        for (k in 0 until width) {
            when {
                source.stride >= width * 2 -> data.put(source[i, k * 2]).put(source[i, k * 2 + 1])
                source.stride == width + 1 -> data.put(source[i, 0]).put(source[i, k + 1])
                else -> data.put(time).put(source[i, k])
            }
        }
    }

    fun sample(time: Float, values: FloatArray, offset: Int) {
        sample(time, 0, width) { i, v -> values[offset + i] = v }
    }

    fun value(time: Float, component: Int): Float {
        var result = 0f
        sample(time, component, component + 1) { _, v -> result = v }
        return result
    }

    private inline fun sample(time: Float, first: Int, end: Int, write: (Int, Float) -> Unit) {
        var low = 0
        var high = count
        while (low + 1 < high) {
            val mid = (low + high) ushr 1
            if (data[mid * stride] <= time) low = mid else high = mid
        }
        val a = low * stride
        val b = high * stride
        val mode = data[a + 1]
        if (time <= data[a] || high == count || mode == STEP) {
            for (i in first until end) write(i, data[a + 2 + i])
            return
        }
        val length = data[b] - data[a]
        val t = (time - data[a]) / length
        for (k in first until end) {
            val from = data[a + 2 + k]
            val to = data[b + 2 + k]
            val value = if (mode == LINEAR) from + t * (to - from) else {
                val left = a + 2 + 3 * width + 2 * k
                val right = b + 2 + width + 2 * k
                val u = data[left + 1]
                val v = data[right + 1]
                if (mode == BEZIER) {
                    val f = bezierTime(t, (data[left] - data[a]) / length, (data[right] - data[a]) / length)
                    val g = 1f - f
                    g * g * (g * from + 3f * f * u) + f * f * (3f * g * v + f * to)
                } else {
                    val m = if (data[left] == data[a]) u else (u - from) / (data[left] - data[a])
                    val n = if (data[right] == data[b]) v else (to - v) / (data[b] - data[right])
                    from + (to - from) * t * t * (3f - 2f * t) +
                        length * t * (t - 1f) * ((t - 1f) * m + t * n)
                }
            }
            write(k, value)
        }
    }

    private companion object {
        const val STEP = 0f
        const val LINEAR = 1f
        const val BEZIER = 2f
        const val HERMITE = 3f
    }
}
