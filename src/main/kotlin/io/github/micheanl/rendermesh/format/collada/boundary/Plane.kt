package io.github.micheanl.rendermesh.format.collada.boundary

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.xml.child
import kotlin.math.abs
import org.joml.Matrix3d
import org.joml.Matrix4d
import org.joml.Matrix4fc
import org.joml.Vector3d
import org.w3c.dom.Element

private class Corner(val id: Int, val x: Double, val y: Double) {
    fun cross(b: Corner, c: Corner) = (b.x - x) * (c.y - y) - (b.y - y) * (c.x - x)

    fun distance(other: Corner): Double {
        val dx = other.x - x
        val dy = other.y - y
        return dx * dx + dy * dy
    }
}

private typealias Ring = List<Corner>

private inline fun Ring.walk(visit: (Corner, Corner) -> Unit) {
    var a = last()
    for (b in this) {
        visit(a, b)
        a = b
    }
}

private fun Ring.contains(x: Double, y: Double): Boolean {
    var inside = false
    walk { a, b ->
        if ((a.y > y) != (b.y > y) && x < a.x + (b.x - a.x) * (y - a.y) / (b.y - a.y)) inside = !inside
    }
    return inside
}

private fun Ring.intersects(a: Corner, b: Corner): Boolean {
    walk { c, d ->
        if (c != a && c != b && d != a && d != b &&
            a.cross(b, c) * a.cross(b, d) <= 0 && c.cross(d, a) * c.cross(d, b) <= 0 &&
            maxOf(a.x, b.x) >= minOf(c.x, d.x) && maxOf(c.x, d.x) >= minOf(a.x, b.x) &&
            maxOf(a.y, b.y) >= minOf(c.y, d.y) && maxOf(c.y, d.y) >= minOf(a.y, b.y)) return true
    }
    return false
}

private fun Ring.connect(holes: List<Ring>): Ring {
    var boundary = this
    for (hole in holes.sortedByDescending { ring -> ring.maxOf { it.x } }) {
        val start = hole.indices.maxBy { hole[it].x }
        val a = hole[start]
        val end = boundary.indices.sortedBy { a.distance(boundary[it]) }.first { i ->
            val b = boundary[i]
            val x = (a.x + b.x) / 2
            val y = (a.y + b.y) / 2
            contains(x, y) && !boundary.intersects(a, b) && holes.none { it.contains(x, y) || it.intersects(a, b) }
        }
        boundary = buildList(boundary.size + hole.size + 2) {
            addAll(boundary.subList(0, end + 1))
            for (j in 0..hole.size) add(hole[(start + j) % hole.size])
            addAll(boundary.subList(end, boundary.size))
        }
    }
    return boundary
}

private class Contour(val ring: Ring) {
    val area: Double
    var parent: Contour? = null
    var depth = 0

    init {
        require(ring.size >= 3)
        var sum = 0.0
        ring.walk { a, b -> sum += ring.first().cross(a, b) }
        require(sum.isFinite() && sum != 0.0)
        area = sum
    }

    fun oriented() = if ((area > 0) == (depth % 2 == 0)) ring else ring.asReversed()
}

internal fun ModelBuilder.plane(surface: Element, world: Matrix4fc, loops: List<List<Trim>>, reverse: Boolean) {
    val placement = Matrix4d(world)
    val frame = surface.frame()
    val equation = requireNotNull(surface.child("plane")).vector("equation")
    val normal = frame.transformDirection(equation)
    Matrix3d(placement).normal().transform(normal).normalize()
    if (reverse) normal.negate()
    val axis = if (abs(normal.x) < abs(normal.z)) Vector3d(1.0, 0.0, 0.0) else Vector3d(0.0, 0.0, 1.0)
    val u = axis.cross(normal).normalize()
    val v = normal.cross(u, Vector3d())
    val origin = placement.transformPosition(frame.getTranslation(Vector3d()))
    val contours = loops.map { loop ->
        Contour(buildList {
            val p = Vector3d()
            for (edge in loop) {
                val samples = edge.edge.samples(edge.reversed)
                for (i in 0 until samples.lastIndex) {
                    placement.transformPosition(samples[i], p)
                    val x = p.dot(u) - origin.dot(u)
                    val y = p.dot(v) - origin.dot(v)
                    val id = vertex(p.x.toFloat(), p.y.toFloat(), p.z.toFloat(), x.toFloat(), y.toFloat(),
                        normal.x.toFloat(), normal.y.toFloat(), normal.z.toFloat())
                    add(Corner(id, x, y))
                }
            }
        })
    }.sortedByDescending { abs(it.area) }
    for ((i, contour) in contours.withIndex()) {
        val p = contour.ring.first()
        for (j in i - 1 downTo 0) {
            val outer = contours[j]
            if (outer.ring.contains(p.x, p.y)) {
                contour.parent = outer
                contour.depth = outer.depth + 1
                break
            }
        }
    }
    for (contour in contours) {
        if (contour.depth % 2 != 0) continue
        val holes = contours.filter { it.parent === contour }.map { it.oriented() }
        val corners = contour.oriented().connect(holes)
        polygon(IntArray(corners.size) { corners[it].id })
    }
}
