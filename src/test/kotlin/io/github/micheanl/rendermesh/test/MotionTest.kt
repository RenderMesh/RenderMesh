package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.motion.CollisionField
import io.github.micheanl.rendermesh.collision.motion.MotionSolver
import kotlin.random.Random
import org.joml.Vector3d

fun motionChecks() {
    val floor = Aabb(-8.0, -1.0, -8.0, 8.0, 0.0, 8.0)
    val body = Aabb(0.0, 1.0, 0.0, 1.0, 2.0, 1.0)
    val source = mutableListOf(floor)
    val field = CollisionField(source)
    source.clear()
    check(field.size == 1 && field[0] == floor)
    val solver = MotionSolver()
    val travel = Vector3d(0.0, -4.0, 0.0)
    check(solver.move(body, travel, field).y() == -1.0)
    check(solver.firstImpact == 0.25 && solver.grounded && solver.normal.y() == 1.0)
    check(solver.move(body, travel, field, 0.5).y() == 0.5 && solver.velocity.y() == 2.0)
    check(solver.move(body, travel, source) == travel && !solver.grounded && solver.firstImpact.isInfinite())
    check(runCatching { solver.move(body, travel, field, Double.NaN) }.isFailure)
    val random = Random(0x2ace)
    for (n in listOf(0, 1, 7, 8, 9, 16, 64, 257, 1024)) {
        val obstacles = List(n) {
            val p = DoubleArray(3) { random.nextInt(-12, 13).toDouble() }
            Aabb(p[0], p[1], p[2], p[0] + 1, p[1] + 1, p[2] + 1)
        }
        val frozen = CollisionField(obstacles)
        repeat(125) { test ->
            val pieces = List(test % 4 + 1) { body.moved(it * 0.5, test % 10 - 4.0, -it * 0.3) }
            val step = Vector3d().apply { for (a in 0..2) setComponent(a, random.nextInt(-20, 21).toDouble()) }
            fun sample(walls: List<Aabb>): List<Any> {
                val delta = solver.move(pieces, step, walls, (test % 3) / 2.0)
                return listOf(Vector3d(delta), Vector3d(solver.velocity), Vector3d(solver.normal), solver.firstImpact, solver.grounded)
            }
            check(sample(obstacles) == sample(frozen)) { "Field mismatch at size $n sample $test" }
        }
    }
}
