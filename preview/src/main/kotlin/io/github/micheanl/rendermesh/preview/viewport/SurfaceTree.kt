package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.geometry.Topology
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import org.joml.Intersectiond
import org.joml.Matrix3d
import org.joml.Matrix4x3d
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.Vector3f

internal class SurfaceTree(model: Model) {
    private val triangleEnd = model.mesh.triangleCount * 3
    private val lineEnd = triangleEnd + model.mesh.lineCount * 2
    private val tolerance = if (model.mesh.trianglesOnly) 0f else max(1e-5f, model.mesh.bounds.radius * 0.004f)
    private val points = storage(model.mesh.vertexCount, 12).asFloatBuffer()
    private val indices = storage(model.mesh.indexCount, 4).asIntBuffer()
    private val count = model.mesh.triangleCount + model.mesh.lineCount + model.mesh.pointCount
    private val order = storage(count, 4).asIntBuffer()
    private val leaves = Integer.highestOneBit(max(1, (count + 11) / 12 - 1)) * 2
    private val nodes = storage(leaves * 2, 32)
    private var next = 1

    init {
        require(model.isRenderable)
        val mesh = model.mesh
        val v = Vector3f()
        for (i in 0 until mesh.vertexCount) {
            mesh.position(i, v)
            points.put(v.x).put(v.y).put(v.z)
        }
        if (mesh.trianglesOnly) {
            for (i in 0 until mesh.indexCount) indices.put(mesh.indexAt(i) * 3)
            for (i in 0 until count) order.put(i * 3)
        } else {
            for (topology in arrayOf(Topology.TRIANGLES, Topology.LINES, Topology.POINTS)) {
                for (part in model.parts) {
                    if (part.topology != topology) continue
                    for (i in part.firstIndex until part.firstIndex + part.indexCount step topology.arity) {
                        order.put(indices.position())
                        for (j in i until i + topology.arity) indices.put(mesh.indexAt(j) * 3)
                    }
                }
            }
            check(!indices.hasRemaining() && !order.hasRemaining())
        }
        build(0, count)
    }

    private fun arity(index: Int) = when {
        index < triangleEnd -> 3
        index < lineEnd -> 2
        else -> 1
    }

    private fun centroid(index: Int, axis: Int): Double {
        val a = points[indices[index] + axis].toDouble()
        if (index >= lineEnd) return a
        val ab = a + points[indices[index + 1] + axis]
        return if (index >= triangleEnd) ab * 0.5 else (ab + points[indices[index + 2] + axis]) / 3.0
    }

    private fun partition(begin: Int, end: Int, center: Int, axis: Int) {
        var left = begin
        var right = end - 1
        var rounds = 0
        while (left < right && rounds++ < 48) {
            val pivot = centroid(order[(left + right) ushr 1], axis)
            var lo = left
            var hi = right
            while (lo <= hi) {
                while (centroid(order[lo], axis) < pivot) lo++
                while (centroid(order[hi], axis) > pivot) hi--
                if (lo <= hi) {
                    val swapped = order[lo]
                    order.put(lo++, order[hi])
                    order.put(hi--, swapped)
                }
            }
            when {
                center <= hi -> right = hi
                center >= lo -> left = lo
                else -> return
            }
        }
    }

    private fun build(start: Int, end: Int): Int {
        val offset = next++ * 32
        var x0 = Float.POSITIVE_INFINITY
        var y0 = Float.POSITIVE_INFINITY
        var z0 = Float.POSITIVE_INFINITY
        var x1 = Float.NEGATIVE_INFINITY
        var y1 = Float.NEGATIVE_INFINITY
        var z1 = Float.NEGATIVE_INFINITY
        var padding = 0f
        for (i in start until end) {
            val face = order[i]
            if (face >= triangleEnd) padding = tolerance
            for (n in face until face + arity(face)) {
                val v = indices[n]
                val x = points[v]
                val y = points[v + 1]
                val z = points[v + 2]
                x0 = min(x0, x)
                y0 = min(y0, y)
                z0 = min(z0, z)
                x1 = max(x1, x)
                y1 = max(y1, y)
                z1 = max(z1, z)
            }
        }
        fun upper(value: Float) = if (padding == 0f) value else Math.nextUp(value + padding).coerceAtMost(Float.MAX_VALUE)
        nodes.putFloat(offset, -upper(-x0)).putFloat(offset + 4, -upper(-y0)).putFloat(offset + 8, -upper(-z0))
        nodes.putFloat(offset + 12, upper(x1)).putFloat(offset + 16, upper(y1)).putFloat(offset + 20, upper(z1))
        if (end - start <= 12) {
            nodes.putInt(offset + 24, start.inv()).putInt(offset + 28, end)
        } else {
            val middle = (start + end) ushr 1
            val dx = x1 - x0
            val dy = y1 - y0
            val dz = z1 - z0
            val axis = if (dx >= dy && dx >= dz) 0 else if (dy > dz) 1 else 2
            partition(start, end, middle, axis)
            nodes.putInt(offset + 24, build(start, middle))
            nodes.putInt(offset + 28, build(middle, end))
        }
        return offset
    }

    private fun point(index: Int, out: Vector3d) {
        val p = indices[index]
        out.set(points[p].toDouble(), points[p + 1].toDouble(), points[p + 2].toDouble())
    }

    fun triangle(index: Int, a: Vector3d, b: Vector3d, c: Vector3d) {
        require(index in 0 until triangleEnd / 3)
        point(index * 3, a)
        point(index * 3 + 1, b)
        point(index * 3 + 2, c)
    }

    fun visit(work: SurfaceQuery, visitor: TriangleConsumer) {
        val region = Aabb(work.min.x, work.min.y, work.min.z, work.max.x, work.max.y, work.max.z)
        traverse(work, visitor, false, region::overlaps)
    }

    fun trace(work: SurfaceQuery, pick: Boolean) = traverse(work, null, pick, work::intersects)

    private inline fun traverse(work: SurfaceQuery, visitor: TriangleConsumer?, pick: Boolean, accept: (Aabb) -> Boolean) {
        if (!pick && triangleEnd == 0) return
        val stack = work.stack
        var size = 0
        stack[size++] = 32
        while (size > 0) {
            val node = stack[--size]
            val box = Aabb(
                nodes.getFloat(node).toDouble(), nodes.getFloat(node + 4).toDouble(), nodes.getFloat(node + 8).toDouble(),
                nodes.getFloat(node + 12).toDouble(), nodes.getFloat(node + 16).toDouble(), nodes.getFloat(node + 20).toDouble(),
            )
            if (!accept(box)) continue
            val left = nodes.getInt(node + 24)
            val right = nodes.getInt(node + 28)
            if (left > 0) {
                stack[size++] = left
                stack[size++] = right
            } else {
                for (i in left.inv() until right) {
                    val index = order[i]
                    if (index >= triangleEnd) {
                        if (pick) {
                            point(index, work.a)
                            if (index < lineEnd) point(index + 1, work.b)
                            work.pickPrimitive(index < lineEnd, tolerance.toDouble())
                        }
                        continue
                    }
                    point(index, work.a)
                    point(index + 1, work.b)
                    point(index + 2, work.c)
                    if (visitor == null) work.pickTriangle(index / 3) else visitor.accept(work.a, work.b, work.c)
                }
            }
        }
    }

    fun bounds(transform: Matrix4x3d, min: Vector3d, max: Vector3d) {
        transform.transformAab(nodes.getFloat(32).toDouble(), nodes.getFloat(36).toDouble(), nodes.getFloat(40).toDouble(),
            nodes.getFloat(44).toDouble(), nodes.getFloat(48).toDouble(), nodes.getFloat(52).toDouble(), min, max)
    }

    private companion object {
        fun storage(count: Int, stride: Int): ByteBuffer =
            ByteBuffer.allocateDirect(Math.multiplyExact(count, stride)).order(ByteOrder.nativeOrder())
    }
}

internal fun interface TriangleConsumer {
    fun accept(a: Vector3d, b: Vector3d, c: Vector3d)
}

internal class SurfaceQuery(private val accepts: java.util.function.IntPredicate? = null) {
    var triangle = -1
        private set
    val min = Vector3d()
    val max = Vector3d()
    val stack = IntArray(64)
    val a = Vector3d()
    val b = Vector3d()
    val c = Vector3d()
    private val origin = Vector3d()
    private val direction = Vector3d()
    val normal = Vector3d()
    private val delta = Vector3d()
    private val axis = Vector3d()
    private val offset = Vector3d()
    private val projected = Vector3d()
    private val normals = Matrix3d()
    private var hit = Double.POSITIVE_INFINITY

    fun intersects(box: Aabb) = box.mayHit(origin, direction, hit)

    fun ray(target: SurfaceInstance, start: Vector3dc, step: Vector3dc, limit: Double, pick: Boolean): Double {
        triangle = -1
        if (!target.box.mayHit(start, step, limit)) return Double.POSITIVE_INFINITY
        target.inverse.transformPosition(start, origin)
        target.inverse.transformDirection(step, direction)
        hit = Math.nextUp(limit)
        target.tree.trace(this, pick)
        if (!hit.isFinite() || hit > limit) return Double.POSITIVE_INFINITY
        target.inverse.transpose3x3(normals).transform(normal).normalize()
        if (normal.dot(step) > 0.0) normal.negate()
        return hit
    }

    fun pickPrimitive(line: Boolean, radius: Double) {
        origin.sub(a, offset)
        intersect(offset, direction, radius)
        if (!line) return
        b.sub(a, axis)
        val length = axis.lengthSquared()
        if (length == 0.0) return
        val u = offset.dot(axis) / length
        val v = direction.dot(axis) / length
        projected.set(direction).fma(-v, axis)
        intersect(offset.fma(-u, axis), projected, radius, u, v)
        intersect(origin.sub(b, offset), direction, radius)
    }

    private fun intersect(start: Vector3d, step: Vector3d, radius: Double, u: Double = 0.0, v: Double = 0.0) {
        val square = step.lengthSquared()
        if (square == 0.0 && direction.lengthSquared() == 0.0) return
        val center = if (square == 0.0) 0.0 else -start.dot(step) / square
        delta.set(start).fma(center, step)
        val gap = radius * radius - delta.lengthSquared()
        if (gap < 0.0) return
        val half = if (square == 0.0) 0.0 else sqrt(gap / square)
        if (center + half < 0.0) return
        val t = max(0.0, center - half)
        if (t >= hit || u + t * v !in 0.0..1.0) return
        hit = t
        triangle = -1
        normal.set(start).fma(t, step)
        if (normal.lengthSquared() == 0.0) normal.set(direction).negate()
    }

    fun pickTriangle(index: Int) {
        val t = Intersectiond.intersectRayTriangle(origin, direction, a, b, c, 1e-12)
        if (t >= 0.0 && t < hit && accepts?.test(index) != false) {
            hit = t
            triangle = index
            b.sub(a, delta).cross(c.sub(a)).get(normal)
        }
    }
}

internal class SurfaceInstance(val id: Long, val tree: SurfaceTree, val pose: Matrix4x3d) {
    val inverse = pose.invert(Matrix4x3d())
    val min = Vector3d()
    val max = Vector3d()

    val box: Aabb

    init {
        tree.bounds(pose, min, max)
        box = Aabb(min.x, min.y, min.z, max.x, max.y, max.z)
    }

    fun near(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double) =
        min.x <= x1 && min.y <= y1 && min.z <= z1 && max.x >= x0 && max.y >= y0 && max.z >= z0

    fun ray(origin: Vector3dc, direction: Vector3dc, limit: Double, work: SurfaceQuery, pick: Boolean = false): Double {
        return work.ray(this, origin, direction, limit, pick)
    }
}

private fun Aabb.mayHit(origin: Vector3dc, direction: Vector3dc, limit: Double): Boolean {
    val magnitude = maxOf(
        maxOf(abs(minX), abs(minY), abs(minZ)),
        maxOf(abs(maxX), abs(maxY), abs(maxZ)),
        maxOf(abs(origin.x()), abs(origin.y()), abs(origin.z())),
    )
    return inflate(8 * Math.ulp(magnitude)).ray(origin, direction, limit).isFinite()
}
