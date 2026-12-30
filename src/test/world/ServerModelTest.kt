package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.sync.Audience
import io.github.micheanl.rendermesh.world.sync.LevelModels
import kotlin.math.abs
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes

private const val RESOURCE = "demo:models/gate.glb"
private val floor = Shapes.box(-32.0, -1.0, -32.0, 32.0, 0.0, 32.0)
private val box = Aabb(-.5, 0.0, -.25, .5, 1.0, .25)

internal fun gateModel() = RenderDSL.model {
    skeleton { joint("panel") }
    part {
        val a = vertex(-.5f, 0f, -.25f)
        weights(0)
        val b = vertex(.5f, 1f, .25f)
        weights(0)
        val c = vertex(-.5f, 1f, -.25f)
        weights(0)
        triangle(a, b, c)
    }
    animation("Still") {
        joint(0, 0f) { _, delta -> delta.translation(1f, 0f, 0f) }
    }
    animation("Open") {
        joint(0, 2f) { t, delta -> delta.translation(t, 0f, 0f) }
    }
}

internal fun serverModelChecks() {
    val fixture = Fixture(listOf(floor))
    val area = AABB(-10.0, -10.0, -10.0, 10.0, 10.0, 10.0)
    var loads = 0
    val gate = gateModel()
    val models = LevelModels(fixture) {
        check(it.toString() == RESOURCE)
        ++loads
        gate
    }
    val malformed = listOf("", "gate", "test:/path", ":path", "a:../model.obj", "a:path//model",
        "a:path/./model", "..:model.glb", ".:model.glb")
    for (invalid in malformed) {
        check(runCatching { models.spawn(invalid, Vec3.ZERO) }.isFailure) { invalid }
    }
    check(runCatching {
        models.spawn(RESOURCE, Vec3.ZERO) {
            solid(box)
            error("Cancel")
        }
    }.isFailure)
    check(models.size == 0 && fixture.space.shapes(area).isEmpty())
    val model = models.spawn(RESOURCE, Vec3(0.0, 3.0, 0.0)).solid(box).physics(mass = 2.0)
    check(loads == 0)
    check(fixture.space.shapes(area).single().bounds().minY == 3.0)
    repeat(20) { models.tick() }
    val atRest = model.snapshot()
    check(atRest.physical && atRest.grounded && abs(atRest.position.y) < 1e-6)
    check(atRest.velocity == Vec3.ZERO)
    model.impulse(0.0, 8.0, 0.0)
    check(!model.snapshot().grounded && model.snapshot().velocity.y == 4.0)
    models.tick()
    check(abs(model.snapshot().position.y - (.2 - .5 * 9.81 * .05 * .05)) < 1e-6)
    model.stopPhysics().teleport(3.0, 2.0, -1.0).rotate(90f).scale(2.0).solid(box, .5)
    val moved = model.snapshot()
    check(!moved.physical && moved.restitution == .5)
    check(abs(moved.boxes.single().width - 1.0) < 1e-7 && abs(moved.boxes.single().depth - 2.0) < 1e-7)
    check(fixture.space.shapes(area).single().bounds() == WorldCollisions.shape(moved.boxes.single()).bounds())
    check(runCatching { model.solid(emptyList()) }.isFailure)
    check(runCatching { model.moveTo(Double.NaN, 5.0, 6.0) }.isFailure)
    check(runCatching { model.physics(-1.0) }.isFailure)
    check(runCatching { model.scale(0.0) }.isFailure)
    check(model.snapshot() == moved)
    var failure: Throwable? = null
    Thread.ofPlatform().start { failure = runCatching { model.close() }.exceptionOrNull() }.join()
    check(failure is IllegalStateException && !model.isClosed)
    model.play("Open").rotate(0f).scale(1.0).animatedHitboxes()
    val other = models.spawn(RESOURCE, Vec3.ZERO).solid().play("Open", loop = false, speed = 2f)
    check(loads == 1 && models.size == 2)
    repeat(10) { models.tick() }
    val open = model.snapshot()
    check(open.animationSeconds == .5 && open.boxes.single() == box.moved(3.5, 2.0, -1.0))
    model.pause()
    repeat(16) { models.tick() }
    check(model.snapshot().boxes == open.boxes && model.snapshot().animationSeconds == .5)
    check(other.snapshot().paused && other.snapshot().animationSeconds == 2.0)
    check(runCatching { model.play("Unknown") }.isFailure)
    model.seek(1.0).speed(2f).resume()
    models.tick()
    check(model.snapshot().animationSeconds == 1.1)
    model.stop()
    check(model.snapshot().clip == null && model.snapshot().boxes.single() == box.moved(3.0, 2.0, -1.0))
    model.close()
    model.close()
    check(models[model.id] == null && models[other.id] === other && !gate.isClosed)
    check(runCatching { model.moveTo(0.0, 0.0, 0.0) }.isFailure)
    check(fixture.space.shapes(area).size == 1)
    models.close()
    check(fixture.space.shapes(area).isEmpty() && gate.isClosed && other.isClosed)
    check(runCatching { models.spawn(RESOURCE, Vec3.ZERO) }.isFailure)
}

internal fun compoundBodyChecks() {
    val legs = listOf(box.moved(0.0, 0.0, 1.0), box.moved(0.0, 0.0, -1.0))
    for (offset in listOf(0.0, .5, 1.0, 1.5)) {
        val post = Shapes.box(-.25, 0.0, offset - .25, .25, 2.0, offset + .25)
        val world = Fixture(listOf(post))
        val models = LevelModels(world) { error("Explicit solids need no server asset") }
        models.use {
            val actor = it.spawn(RESOURCE, Vec3(-2.0, 0.0, 0.0))
            actor.solid(legs).physics(gravity = 0.0).impulse(80.0, 0.0, 0.0)
            it.tick()
            val expected = if (offset == 1.0) -.75 else 2.0
            check(abs(actor.snapshot().position.x - expected) < 1e-8) {
                "Unexpected obstruction at offset $offset: ${actor.snapshot().position.x}"
            }
            check(actor.snapshot().boxes.size == 2)
        }
    }
}

internal fun pausedReplicationChecks() {
    val models = LevelModels(Fixture()) { gateModel() }
    val view = ChunkTrackingView.of(ChunkPos(0, 0), 2)
    val observer = Audience(Identifier.parse("test:clock"), 1L)
    models.use {
        val gate = it.spawn(RESOURCE, Vec3.ZERO) {
            play("Open")
            pause()
        }
        fun deliver(): Int {
            val count = observer.frames(it, view).size
            it.finishDelivery()
            return count
        }
        check(deliver() == 1)
        repeat(5) { _ ->
            it.tick()
            gate.pause().speed(1f)
            check(deliver() == 0) { "Repeated pause and speed sent a redundant update" }
        }
        gate.resume()
        check(deliver() == 1)
        it.tick()
        check(deliver() == 1)
        val tick = gate.snapshot().serverTick
        check(deliver() == 0 && gate.snapshot().serverTick == tick)
        gate.pause()
        check(deliver() == 1)
        it.tick()
        check(deliver() == 0)
        gate.play("Still").animatedHitboxes()
        check(gate.snapshot().paused)
        check(gate.snapshot().boxes.single() == box.moved(1.0, 0.0, 0.0))
        check(deliver() == 1)
        it.tick()
        check(deliver() == 0)
        gate.close()
        check(deliver() == 1)
        it.tick()
        check(deliver() == 0)
    }
}
