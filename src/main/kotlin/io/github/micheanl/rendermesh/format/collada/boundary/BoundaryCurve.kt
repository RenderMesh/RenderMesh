package io.github.micheanl.rendermesh.format.collada.boundary

import io.github.micheanl.rendermesh.format.xml.*
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.round
import kotlin.math.sin
import org.joml.Matrix4d
import org.joml.Vector3d
import org.w3c.dom.Element

internal fun Element.components(name: String): FloatArray =
    requireNotNull(child(name)) { "Missing $name in $localName" }.textContent.floats().also { require(it.all(Float::isFinite)) }

internal fun Element.vector(name: String): Vector3d {
    val values = components(name)
    return Vector3d(values[0].toDouble(), values[1].toDouble(), values.getOrElse(2) { 0f }.toDouble())
}

internal fun Element.frame(): Matrix4d {
    val frame = Matrix4d()
    if (child("origin") != null) frame.translate(vector("origin"))
    for (orient in children("orient")) {
        val a = orient.textContent.floats()
        val axis = Vector3d(a[0].toDouble(), a[1].toDouble(), a[2].toDouble()).normalize()
        frame.rotate(Math.toRadians(a[3].toDouble()), axis)
    }
    return frame.also { require(it.isFinite) }
}

private const val CHORD_ERROR = 0.001
internal val circleSteps = ceil(PI / (4 * acos(1 - CHORD_ERROR))).toInt() * 4

internal fun snapAngle(value: Double): Double {
    val nearest = round(value / (PI / 2)) * (PI / 2)
    if (abs(value - nearest) <= 1e-11) return nearest
    if (abs(value - nearest) > 0.005) return value
    var precision = 100.0
    repeat(7) {
        if ((round(nearest * precision) / precision).toFloat() == value.toFloat()) return nearest
        precision *= 10
    }
    return value
}

internal class BoundaryEdge(
    val start: Vector3d, val end: Vector3d, private val curve: Element?, private val from: Double?, private val to: Double?,
) {
    private val arc = curve?.child("circle") ?: curve?.child("ellipse")

    fun samples(reverse: Boolean): List<Vector3d> {
        if (arc == null) {
            require(curve == null || curve.child("line") != null || start == end) { "Unsupported boundary curve" }
            return if (reverse) listOf(end, start) else listOf(start, end)
        }
        val radii = arc.components("radius")
        val x = radii[0].toDouble()
        val y = radii.getOrElse(1) { radii[0] }.toDouble()
        require(x >= 0 && y >= 0)
        val a = snapAngle(from ?: 0.0)
        val b = snapAngle(to ?: 2 * PI)
        val span = abs(b - a)
        require(span <= 4 * PI)
        val count = maxOf(1, ceil(span / (2 * PI) * circleSteps - 1e-7).toInt())
        val frame = requireNotNull(curve).frame()
        return List(count + 1) { i ->
            val t = (if (reverse) count - i else i).toDouble() / count
            val angle = a + (b - a) * t
            frame.transformPosition(Vector3d(x * cos(angle), y * sin(angle), 0.0))
        }
    }
}

internal class Trim(val edge: BoundaryEdge, val reversed: Boolean, val parameterCurve: Element?) {
    val start get() = if (reversed) edge.end else edge.start
}
