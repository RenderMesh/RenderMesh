package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ModelDsl
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import org.joml.Quaternionfc
import org.joml.Vector3f
import org.joml.Vector3fc

@JvmInline
value class Curve<T> internal constructor(internal val keys: Keyframes) {
    val size get() = keys.size
    val duration get() = keys.duration.toDouble().seconds
    val interpolation get() = keys.interpolation
}

sealed class CurveType<T>(internal val width: Int) {
    internal abstract fun write(output: FloatArray, offset: Int, value: T)

    data object Scalar : CurveType<Float>(1) {
        override fun write(output: FloatArray, offset: Int, value: Float) {
            output[offset] = value
        }
    }

    data object Vector : CurveType<Vector3fc>(3) {
        override fun write(output: FloatArray, offset: Int, value: Vector3fc) {
            output[offset] = value.x()
            output[offset + 1] = value.y()
            output[offset + 2] = value.z()
        }
    }

    data object Rotation : CurveType<Quaternionfc>(4) {
        override fun write(output: FloatArray, offset: Int, value: Quaternionfc) {
            output[offset] = value.x()
            output[offset + 1] = value.y()
            output[offset + 2] = value.z()
            output[offset + 3] = value.w()
        }
    }
}

@OptIn(ExperimentalContracts::class)
inline fun <T> curve(
    type: CurveType<T>, interpolation: Interpolation = Interpolation.LINEAR, configure: CurveBuilder<T>.() -> Unit,
): Curve<T> {
    contract { callsInPlace(configure, InvocationKind.EXACTLY_ONCE) }
    return CurveBuilder(type, interpolation).apply(configure).build()
}

@ModelDsl
class CurveBuilder<T> @PublishedApi internal constructor(
    private val type: CurveType<T>, private val interpolation: Interpolation,
) {
    private val cubic = interpolation == Interpolation.CUBICSPLINE
    private val stride = type.width * if (cubic) 3 else 1
    private var times = FloatArray(4)
    private var values = FloatArray(times.size * stride)
    private var count = 0

    fun at(time: Duration, value: T) {
        val start = append(time)
        type.write(values, if (cubic) start + type.width else start, value)
    }

    fun at(time: Duration, value: T, incoming: T, outgoing: T) {
        require(cubic) { "Tangents require CUBICSPLINE interpolation" }
        val start = append(time)
        type.write(values, start, incoming)
        type.write(values, start + type.width, value)
        type.write(values, start + 2 * type.width, outgoing)
    }

    private fun append(time: Duration): Int {
        val seconds = time.secondsFloat()
        require(seconds >= 0f && (count == 0 || seconds > times[count - 1])) {
            "Keyframe times must be nonnegative and strictly increasing in float seconds: $time"
        }
        if (count == times.size) {
            times = times.copyOf(Math.multiplyExact(count, 2))
            values = values.copyOf(Math.multiplyExact(times.size, stride))
        }
        times[count] = seconds
        val start = count * stride
        ++count
        return start
    }

    @PublishedApi
    internal fun build(): Curve<T> {
        require(count > 0) { "A curve needs at least one keyframe" }
        return Curve(Keyframes.read(count, type.width, interpolation, times::get, values::get))
    }
}

fun CurveBuilder<Vector3fc>.at(time: Duration, x: Float, y: Float, z: Float) = at(time, Vector3f(x, y, z))

inline fun <T> CurveBuilder<T>.sample(
    count: Int, interval: Duration, start: Duration = Duration.ZERO, value: (Duration) -> T,
) {
    require(count > 0 && interval.isFinite() && interval.isPositive())
    require(start.isFinite() && !start.isNegative())
    repeat(count) { index ->
        val time = start + interval * index
        at(time, value(time))
    }
}

internal fun Duration.secondsFloat(): Float {
    require(isFinite()) { "Expected a finite time" }
    return toDouble(DurationUnit.SECONDS).toFloat()
}
