package io.github.micheanl.rendermesh.animation

import java.lang.foreign.Arena
import java.nio.ByteOrder
import java.nio.FloatBuffer

enum class Interpolation { STEP, LINEAR, CUBICSPLINE }

class Keyframes private constructor(
    val size: Int, val width: Int, val interpolation: Interpolation, internal val data: FloatBuffer,
    internal val timing: FloatBuffer?,
) {
    val duration = data[size - 1]

    companion object {
        @JvmStatic
        @JvmOverloads
        fun of(times: FloatArray, values: FloatArray, interpolation: Interpolation = Interpolation.LINEAR): Keyframes {
            require(times.isNotEmpty())
            val rows = Math.multiplyExact(times.size, if (interpolation == Interpolation.CUBICSPLINE) 3 else 1)
            require(values.size % rows == 0)
            return read(times.size, values.size / rows, interpolation, times::get, values::get)
        }

        internal inline fun read(
            count: Int, width: Int, mode: Interpolation, time: (Int) -> Float, value: (Int) -> Float,
            timing: FloatBuffer? = null,
        ): Keyframes {
            require(count > 0 && width > 0)
            val cubic = mode == Interpolation.CUBICSPLINE
            require(!cubic || count > 1)
            val values = Math.multiplyExact(Math.multiplyExact(count, width), if (cubic) 3 else 1)
            val bytes = Math.multiplyExact(Math.addExact(count, values), Float.SIZE_BYTES)
            val data = Arena.ofAuto().allocate(bytes.toLong(), 16).asByteBuffer().order(ByteOrder.nativeOrder()).asFloatBuffer()
            var last = -1f
            repeat(count) { i ->
                val next = time(i)
                require(next.isFinite() && next >= 0f && next > last) { "Invalid keyframe time: $next" }
                data.put(next)
                last = next
            }
            repeat(values) { i ->
                val next = value(i)
                require(next.isFinite()) { "Invalid keyframe value: $next" }
                data.put(next)
            }
            return Keyframes(count, width, mode, data.flip().asReadOnlyBuffer(), timing?.asReadOnlyBuffer())
        }
    }
}

internal fun bezierTime(time: Float, a: Float, b: Float): Float {
    var t = time
    var low = 0f
    var high = 1f
    repeat(16) {
        val u = 1f - t
        val delta = t * (3f * u * (u * a + t * b) + t * t) - time
        if (kotlin.math.abs(delta) <= 1e-6f) return t
        if (delta < 0f) low = t else high = t
        val slope = 3f * (a * u * u + 2f * (b - a) * u * t + (1f - b) * t * t)
        val next = t - delta / slope
        t = if (next > low && next < high) next else (low + high) * 0.5f
    }
    return t
}
