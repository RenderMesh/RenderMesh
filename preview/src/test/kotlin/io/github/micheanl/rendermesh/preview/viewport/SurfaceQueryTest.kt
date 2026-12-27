package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.RenderDSL
import kotlin.math.abs
import kotlin.random.Random
import org.joml.Matrix4x3d
import org.joml.Vector3d

internal fun surfaceQueryChecks() {
    grazingRays()
    thinPrimitives()
    val random = Random(67)
    val work = SurfaceQuery()
    val planes = (0..31).map { it.toDouble() }
    RenderDSL.model {
        for (z in planes) {
            val a = vertex(-1f, -1f, z.toFloat())
            val b = vertex(1f, -1f, z.toFloat())
            val c = vertex(0f, 1f, z.toFloat())
            triangle(a, b, c)
        }
    }.use { model ->
        val tree = SurfaceTree(model)
        val surface = SurfaceInstance(1, tree, Matrix4x3d())
        val eye = Vector3d(0.0, 0.0, -2.0)
        val forward = Vector3d(0.0, -0.0, 1.0)
        for (limit in listOf(2.0, 32768.0, Double.POSITIVE_INFINITY)) {
            check(surface.ray(eye, forward, limit, work, true) == 2.0) { "Missed a planar hit at limit $limit" }
        }
        check(work.triangle == 0)
        check(!surface.ray(eye, forward, 1.99, work).isFinite())
        check(work.triangle == -1)
        check(surface.ray(Vector3d(0.0, 1.0, -1.0), forward, 1.0, work) == 1.0)
        repeat(2000) {
            val x = random.nextDouble(-2.0, 2.0)
            val y = random.nextDouble(-2.0, 2.0)
            val z = random.nextDouble(-5.0, 36.0)
            val dx = random.nextDouble(-1.0, 1.0)
            val dy = random.nextDouble(-1.0, 1.0)
            val dz = if (it % 2 == 0) -1.0 else 1.0
            val limit = random.nextDouble(0.0, 30.0)
            val hit = planes.map { (it - z) / dz }.filter { t ->
                t in 0.0..limit && y + t * dy in -1.0..1.0 && 2 * abs(x + t * dx) <= 1 - (y + t * dy)
            }.minOrNull() ?: Double.POSITIVE_INFINITY
            val actual = surface.ray(Vector3d(x, y, z), Vector3d(dx, dy, dz), limit, work, it % 3 == 0)
            check(actual == hit || abs(actual - hit) < 1e-10) { "Expected $hit, got $actual" }
        }
        work.min.set(-1.0)
        work.max.set(32.0)
        var visits = 0
        tree.visit(work, { _, _, _ -> visits++ })
        check(visits == planes.size)
    }
}

private fun grazingRays() {
    RenderDSL.model {
        triangle(vertex(-1f, -1f, 0f), vertex(1f, -1f, 0f), vertex(0f, 1f, 0f))
    }.use { model ->
        val surface = SurfaceInstance(1, SurfaceTree(model), Matrix4x3d())
        val work = SurfaceQuery()
        fun hit(y: Double, dy: Double, dz: Double, limit: Double) {
            val distance = surface.ray(Vector3d(0.0, y, -0.1 * dz), Vector3d(0.0, dy, dz), limit, work)
            check(abs(distance - 0.1) < 1e-12) { "Lost hit for y=$y, dy=$dy, dz=$dz, limit=$limit" }
        }
        hit(0.0, 0.0, 1.5, 0.1)
        hit(-1.23, 2.3, 0.7, 10.0)
        hit(0.91, 0.9, 2.1, 10.0)
    }
}

private fun thinPrimitives() {
    for (line in listOf(false, true)) for (x in listOf(0f, 1000f, -1000f)) {
        RenderDSL.model {
            val start = vertex(x, 0f, x)
            if (line) line(start, vertex(x, 0.002f, x)) else point(start)
        }.use { model ->
            val surface = SurfaceInstance(1, SurfaceTree(model), Matrix4x3d())
            val work = SurfaceQuery()
            val step = Vector3d(1.0, 0.0, 1.0)
            val from = Vector3d(x - 1.0 + 2e-6, if (line) 0.001 else 0.0, x - 1.0)
            check(surface.ray(from, step, 2.0, work, true) in 0.99998..1.0)
            check(!surface.ray(from, step, 2.0, work, false).isFinite())
            check(!surface.ray(from.add(0.001, 0.0, 0.0), step, 2.0, work, true).isFinite())
        }
    }
}
