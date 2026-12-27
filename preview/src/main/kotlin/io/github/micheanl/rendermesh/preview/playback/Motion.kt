package io.github.micheanl.rendermesh.preview.playback

import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.serialization.Serializable

internal const val FPS = 30
internal const val MAX_FRAME = 10_000_000

internal enum class Track(val axes: IntRange) {
    POSITION(0..2), ROTATION(6..8), SCALE(3..5), VISIBILITY(9..9), WEIGHT(10..10), SOURCE(11..11);

    companion object {
        fun of(axis: Int) = entries.first { axis in it.axes }
    }
}

internal enum class Interpolation { STEP, LINEAR, SMOOTH, BEZIER }

@Serializable
internal data class FramePoint(
    val frame: Int, val value: Double, val interpolation: Interpolation = Interpolation.LINEAR,
    val incoming: Double? = null, val outgoing: Double? = null,
    val inReach: Double = 1.0 / 3, val outReach: Double = 1.0 / 3,
)

internal fun channelValue(axis: Int, value: Double): Double = when (axis) {
    in 0..2 -> value.coerceIn(-30_000_000.0, 30_000_000.0)
    in 3..5 -> value.coerceIn(.001, 1_000_000.0)
    in 6..8 -> value.coerceIn(-3_600_000.0, 3_600_000.0)
    9 -> if (value >= .5) 1.0 else 0.0
    10 -> value.coerceIn(0.0, 1.0)
    11 -> value.coerceIn(0.0, MAX_FRAME.toDouble())
    else -> error("Invalid animation channel")
}

internal fun Placement.property(axis: Int): Double = when (axis) {
    in 0..2 -> if (category == Category.ITEM) values[axis] else origin[axis] + values[axis]
    in 3..8 -> values[axis]
    9 -> if (enabled) 1.0 else 0.0
    10 -> weight.toDouble()
    else -> 0.0
}

internal fun Placement.setProperty(axis: Int, value: Double) {
    val v = channelValue(axis, value)
    when (axis) {
        in 0..2 -> {
            if (category != Category.ITEM) origin[axis] = floor(v)
            values[axis] = if (category == Category.ITEM) v else v - origin[axis]
        }
        in 3..8 -> values[axis] = v
        9 -> enabled = v > .5
        10 -> weight = v.toFloat()
    }
}

internal fun List<FramePoint>.lowerBound(frame: Double): Int {
    var lo = 0
    var hi = size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (this[mid].frame < frame) lo = mid + 1 else hi = mid
    }
    return lo
}

internal fun List<FramePoint>.slope(index: Int, incoming: Boolean): Double {
    val key = this[index]
    val explicit = if (incoming) key.incoming else key.outgoing
    if (explicit != null) return explicit
    val a = getOrNull(index - 1) ?: return 0.0
    val b = getOrNull(index + 1) ?: return 0.0
    val left = (key.value - a.value) / (key.frame - a.frame)
    val right = (b.value - key.value) / (b.frame - key.frame)
    return if (left * right <= 0.0) 0.0 else 2.0 * left * right / (left + right)
}

internal fun List<FramePoint>.evaluate(frame: Double, axis: Int): Double {
    val i = lowerBound(frame)
    if (i == size) return last().value
    val b = this[i]
    if (i == 0 || frame == b.frame.toDouble()) return b.value
    val a = this[i - 1]
    if (axis == 9 || a.interpolation == Interpolation.STEP) return a.value
    val dt = (b.frame - a.frame).toDouble()
    val fraction = (frame - a.frame) / dt
    var t = fraction
    if (a.interpolation == Interpolation.BEZIER && (a.outReach != 1.0 / 3 || b.inReach != 1.0 / 3)) {
        var lo = 0.0
        var hi = 1.0
        repeat(22) {
            val u = 1.0 - t
            val x = t * (3 * u * u * a.outReach + 3 * u * t * (1 - b.inReach) + t * t)
            if (x < fraction) lo = t else hi = t
            t = (lo + hi) * .5
        }
    }
    val f = when (a.interpolation) {
        Interpolation.SMOOTH, Interpolation.BEZIER -> t * t * (3.0 - 2.0 * t)
        else -> t
    }
    val value = a.value + (b.value - a.value) * f
    if (a.interpolation != Interpolation.BEZIER) return value
    val curve = 3 * dt * t * (1.0 - t) *
        ((1.0 - t) * a.outReach * slope(i - 1, false) - t * b.inReach * slope(i, true))
    return channelValue(axis, value + curve)
}

@Serializable
internal data class Motion(
    val channels: Map<Int, List<FramePoint>> = emptyMap(),
    val locked: Set<Track> = emptySet(),
    val muted: Set<Track> = emptySet(),
    val markers: Map<Int, String> = emptyMap(),
    val length: Int = 0,
    val loop: Boolean = true,
) {
    val last: Int get() = maxOf(channels.values.maxOfOrNull { it.lastOrNull()?.frame ?: 0 } ?: 0, markers.keys.maxOrNull() ?: 0)
    val animated get() = channels.isNotEmpty()

    fun validate() {
        require(length in 0..MAX_FRAME)
        require(markers.all { (frame, name) -> frame in 0..MAX_FRAME && name.length <= 128 })
        for ((axis, keys) in channels) {
            require(axis in 0..11 && keys.isNotEmpty())
            var previous = -1
            for (key in keys) {
                require(key.frame in 0..MAX_FRAME && key.frame > previous)
                require(key.value.isFinite() && channelValue(axis, key.value) == key.value)
                require(key.incoming == null || key.incoming in -1e9..1e9)
                require(key.outgoing == null || key.outgoing in -1e9..1e9)
                require(key.inReach in .001..1.0 && key.outReach in .001..1.0)
                previous = key.frame
            }
        }
    }

    fun end(source: Double): Int {
        val native = if (source > 0.0) ceil(source * FPS - 1e-5).toInt().coerceIn(1, MAX_FRAME) else FPS * 8
        return maxOf(if (length > 0) length else native, last)
    }

    fun value(axis: Int, frame: Double, fallback: Double): Double {
        val keys = channels[axis] ?: return fallback
        return if (Track.of(axis) in muted) fallback else keys.evaluate(frame, axis)
    }

    fun apply(source: Placement, result: Placement, frame: Double) {
        source.origin.copyInto(result.origin)
        source.values.copyInto(result.values)
        result.enabled = source.enabled
        result.weight = source.weight
        for ((axis, keys) in channels) {
            if (axis != 11 && Track.of(axis) !in muted) result.setProperty(axis, keys.evaluate(frame, axis))
        }
    }

    fun insert(axis: Int, frame: Int, value: Double): Motion {
        if (Track.of(axis) in locked) return this
        require(frame in 0..MAX_FRAME && value.isFinite())
        val points = channels[axis].orEmpty().toMutableList()
        val index = points.binarySearchBy(frame) { it.frame }
        val v = channelValue(axis, value)
        if (index >= 0) points[index] = points[index].copy(value = v)
        else points.add(-index - 1, FramePoint(frame, v, if (axis == 9) Interpolation.STEP else Interpolation.LINEAR))
        return copy(channels = channels + (axis to points))
    }
}

internal fun Playback.frame(): Int {
    val seconds = time()
    return if (seconds >= duration) ceil(duration * FPS - 1e-5).toInt().coerceIn(0, MAX_FRAME)
    else (seconds * FPS).roundToInt().coerceIn(0, MAX_FRAME)
}
