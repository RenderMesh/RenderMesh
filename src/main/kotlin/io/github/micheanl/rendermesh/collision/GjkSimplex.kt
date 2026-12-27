package io.github.micheanl.rendermesh.collision

import org.joml.Vector3d
import org.joml.Vector3dc

internal class GjkSimplex {
    private val points = Array(4) { Vector3d() }
    private val edge = Vector3d()
    private val side = Vector3d()
    private val normal = Vector3d()
    private val candidate = Vector3d()
    private var count = 0
    private var keep = 0
    private var best = Double.POSITIVE_INFINITY
    val closest = Vector3d()

    fun reset() {
        count = 0
    }

    fun advance(time: Double, motion: Vector3dc) {
        for (i in 0 until count) points[i].fma(time, motion)
    }

    private fun consider(mask: Int) {
        val distance = candidate.lengthSquared()
        if (distance >= best) return
        best = distance
        closest.set(candidate)
        keep = mask
    }

    fun add(point: Vector3d) {
        points[count++].set(point)
        best = Double.POSITIVE_INFINITY
        var enclosed = count == 4
        for (i in 0 until count) {
            val a = points[i]
            val bit = 1 shl i
            candidate.set(a)
            consider(bit)
            for (j in i + 1 until count) {
                val pair = bit or (1 shl j)
                points[j].sub(a, edge)
                val length = edge.lengthSquared()
                if (length == 0.0) continue
                val t = -a.dot(edge) / length
                if (t > 0 && t < 1) {
                    candidate.set(a).fma(t, edge)
                    consider(pair)
                }
                for (k in j + 1 until count) {
                    val face = pair or (1 shl k)
                    points[k].sub(a, side)
                    edge.cross(side, normal)
                    val area = normal.lengthSquared()
                    if (area == 0.0) {
                        enclosed = false
                        continue
                    }
                    val height = normal.dot(a)
                    if (enclosed) {
                        val opposite = points[Integer.numberOfTrailingZeros(15 xor face)]
                        val volume = normal.dot(opposite) - height
                        if (volume == 0.0 || height * volume > 0.0) enclosed = false
                    }
                    val ab = edge.dot(side)
                    val s = (side.dot(a) * ab - edge.dot(a) * side.lengthSquared()) / area
                    val u = (edge.dot(a) * ab - side.dot(a) * length) / area
                    if (s >= 0 && u >= 0 && s + u <= 1) {
                        candidate.set(normal).mul(height / area)
                        consider(face)
                    }
                }
            }
        }
        if (enclosed) {
            closest.zero()
        } else {
            var size = 0
            for (i in 0 until count) if (keep and (1 shl i) != 0) points[size++].set(points[i])
            count = size
        }
    }
}
