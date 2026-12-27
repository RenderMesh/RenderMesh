package io.github.micheanl.rendermesh.format.collada.boundary

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.SurfaceWriter
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import java.lang.foreign.Arena
import java.nio.ByteOrder.LITTLE_ENDIAN
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.tan
import org.joml.Matrix4d
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector2d
import org.joml.Vector3d
import org.w3c.dom.Element

private class Profile(val x: Float, val y: Float, val slope: Float = 0f, val minor: Float = 0f) {
    fun angle(p: Vector3d): Double = if (x == y) atan2(p.y, p.x) else atan2(p.y / y, p.x / x)

    fun project(p: Vector3d): Vector2d {
        val height = if (minor == 0f) p.z else atan2(p.z, hypot(p.x, p.y) - x)
        return Vector2d(angle(p), height)
    }
}

private fun ModelBuilder.profile(shape: Element, wires: List<List<Trim>>, inverse: Matrix4d): Profile {
    val radii = shape.components("radius")
    val radius = radii.first()
    return when (shape.localName) {
        "sphere" -> Profile(0f, 0f, minor = radius)
        "torus" -> Profile(radius, radius, minor = radii[1])
        "cylinder" -> Profile(radius, radii.getOrElse(1) { radius })
        "cone" -> {
            val angle = shape.components("angle").single().toDouble()
            val points = wires.flatten().map { inverse.transformPosition(it.start, Vector3d()) }
            fun error(slope: Double) = points.sumOf {
                val delta = radius + slope * it.z - hypot(it.x, it.y)
                delta * delta
            }
            val radians = if (abs(angle) < PI / 2) angle else Math.toRadians(angle)
            require(abs(radians) < PI / 2)
            val tangent = tan(radians)
            val slope = if (error(-tangent) < error(tangent)) -tangent else tangent
            if (radians != angle || slope != tangent) {
                report(ImportIssue.Kind.REPAIRED, "Resolved cone angle units and direction against the boundary vertices")
            }
            Profile(radius, radius, slope.toFloat())
        }
        else -> error("Unsupported boundary surface ${shape.localName}")
    }
}

private class ParameterLine(line: Element) {
    private val p = line.vector("origin")
    private val d = line.vector("direction")

    fun intersection(other: ParameterLine): Vector2d? {
        val determinant = d.x * other.d.y - d.y * other.d.x
        if (determinant == 0.0) return null
        val t = ((other.p.x - p.x) * other.d.y - (other.p.y - p.y) * other.d.x) / determinant
        return Vector2d(p.x + d.x * t, p.y + d.y * t).also { require(it.isFinite) }
    }
}

private fun Profile.intersections(loop: List<Trim>, inverse: Matrix4d): List<Vector2d>? {
    val lines = loop.map { ParameterLine(it.parameterCurve?.child("line") ?: return null) }
    val points = lines.indices.map { i ->
        val previous = if (i == 0) lines.last() else lines[i - 1]
        val p = previous.intersection(lines[i]) ?: return null
        p.x = snapAngle(p.x)
        if (minor > 0) p.y = snapAngle(p.y)
        p
    }
    val local = Vector3d()
    for ((i, trim) in loop.withIndex()) {
        inverse.transformPosition(trim.start, local)
        if (hypot(local.x, local.y) <= maxOf(x, y, minor) * 1e-7) continue
        val delta = angle(local) - points[i].x
        val correction = snapAngle(delta - round(delta / (2 * PI)) * 2 * PI)
        if (abs(correction) > 1e-6) points.forEach { it.x += correction }
        break
    }
    return points
}

private fun Profile.project(loop: List<Trim>, inverse: Matrix4d): List<Vector2d> {
    val samples = loop.flatMap { it.edge.samples(it.reversed) }
    val epsilon = maxOf(x, y, minor) * 1e-7
    val local = Vector3d()
    fun onAxis(point: Vector3d): Boolean {
        inverse.transformPosition(point, local)
        return hypot(local.x, local.y) <= epsilon
    }
    val start = samples.indexOfFirst { !onAxis(it) }
    require(start >= 0) { "Boundary lies on the rotation axis" }
    val contour = ArrayList<Vector2d>()
    fun append(p: Vector2d) {
        val b = contour.lastOrNull()
        if (b != null && p.distanceSquared(b) < 1e-22) return
        if (b != null && contour.size >= 2) {
            val a = contour[contour.lastIndex - 1]
            if (a.y == b.y && b.y == p.y || a.x == b.x && b.x == p.x) contour.removeLast()
        }
        contour.add(p)
    }
    var pole: Vector2d? = null
    for (offset in 0..samples.size) {
        val point = samples[(start + offset) % samples.size]
        val axis = onAxis(point)
        val uv = project(local)
        if (axis) {
            if (pole == null) append(Vector2d(contour.last().x, uv.y))
            pole = uv
        } else {
            uv.x = snapAngle(uv.x)
            if (contour.isNotEmpty()) uv.x += round((contour.last().x - uv.x) / (2 * PI)) * 2 * PI
            if (pole != null) append(Vector2d(uv.x, pole.y))
            pole = null
            if (offset < samples.size) append(uv)
        }
    }
    if (contour.size > 1 && contour.first().distanceSquared(contour.last()) < 1e-22) contour.removeLast()
    return contour
}

internal fun ModelBuilder.revolution(
    surface: Element, world: Matrix4fc, loops: List<List<Trim>>, reverse: Boolean,
) {
    val shape = surface.children().first { it.localName != "origin" && it.localName != "orient" }
    val frame = surface.frame()
    val inverse = frame.invertAffine(Matrix4d())
    val profile = profile(shape, loops, inverse)
    val contours = loops.map { loop ->
        profile.intersections(loop, inverse) ?: run {
            if (loop.any { it.parameterCurve != null }) {
                report(ImportIssue.Kind.REPAIRED, "Rebuilt surface trim from spatial curves")
            }
            profile.project(loop, inverse)
        }
    }
    val transform = Matrix4f(world).mul(Matrix4f(frame))
    Arena.ofConfined().use { arena ->
        val vertices = contours.sumOf { it.size.toLong() }
        val points = arena.allocate(vertices * 16, 8).asByteBuffer().order(LITTLE_ENDIAN)
        val counts = arena.allocate(contours.size * 4L, 4).asByteBuffer().order(LITTLE_ENDIAN)
        for (contour in contours) {
            counts.putInt(contour.size)
            contour.forEach { points.putDouble(it.x).putDouble(it.y) }
        }
        val estimate = (circleSteps + 1) * if (profile.minor > 0) circleSteps / 2 + 1 else 2
        val first = indexCount
        SurfaceWriter.emit(this, transform, estimate, points.flip(), counts.flip(),
            profile.x.toBits(), profile.y.toBits(), profile.slope.toBits(), profile.minor.toBits(),
            if (reverse) 1 else 0, circleSteps)
        require(indexCount > first) { "Empty trimmed surface" }
    }
}
