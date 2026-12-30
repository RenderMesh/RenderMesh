package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import io.github.micheanl.rendermesh.collision.rig.ModelHitboxes
import io.github.micheanl.rendermesh.dynamics.RigidBody
import io.github.micheanl.rendermesh.simulation.ModelSimulation
import io.github.micheanl.rendermesh.world.sync.Audience
import io.github.micheanl.rendermesh.world.sync.Clip
import io.github.micheanl.rendermesh.world.sync.Deformation
import io.github.micheanl.rendermesh.world.sync.LevelModels
import io.github.micheanl.rendermesh.world.sync.Playback
import io.github.micheanl.rendermesh.world.sync.Replica
import io.github.micheanl.rendermesh.world.sync.applyTo
import io.github.micheanl.rendermesh.world.sync.createSurface
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import org.joml.Matrix4f
import org.joml.Matrix4x3d
import org.joml.Matrix4x3f
import org.joml.Vector3d
import org.joml.Vector3f

internal fun curtain() = RenderDSL.model {
    skeleton { joint("ring", rest = { translation(0f, 1f, 0f) }) }
    part {
        val a = vertex(-.12f, .9f, -.1f)
        weights(0)
        val b = vertex(.12f, .9f, -.1f)
        weights(0)
        val c = vertex(0f, 1.1f, .1f)
        weights(0)
        triangle(a, b, c)
    }
    val panel = part {
        val a = vertex(1.125f, 1.5f, .125f)
        val b = vertex(1.375f, 1.5f, .125f)
        val c = vertex(1.125f, 1.5f, .375f)
        triangle(a, b, c)
    }
    animation("Slide") {
        joint(0, 2f) { t, delta -> delta.translation(t, 0f, 0f) }
    }
    dynamics {
        body("ring", 0) {
            mode = RigidBody.Mode.DYNAMIC
            sphere(.125f)
        }
        cloth("sheet", panel) { margin = .025f }
    }
}

internal fun deformationChecks() {
    val dim = Identifier.parse("demo:stage")
    val floor = Shapes.box(-5.0, -1.0, -5.0, 5.0, 0.0, 5.0)
    val fixture = Fixture(listOf(floor))
    val level = LevelModels(fixture) { curtain() }
    val model = level.spawn("demo:models/curtain.pmx", Vec3.ZERO).animatedHitboxes().simulate()
    val audience = Audience(dim, 1)
    val replica = Replica(dim)
    val origin = Matrix4x3d()
    val before = model.snapshot()
    check(before.simulated)
    check(runCatching { model.scale(2.0, 1.0, 1.0) }.isFailure)
    check(before == model.snapshot())
    curtain().use { asset ->
        ModelSimulation(asset).use { reference ->
            val walls = WorldCollisions.boxes(floor)
            reference.update(origin, 0.0, walls)
            val surface = checkNotNull(model.record.deformation?.createSurface(asset))
            surface.use {
                val state = asset.newState(surface)
                repeat(24) { step ->
                    if (step == 4) {
                        val point = reference.rigidBodies!!.position(0, Vector3d())
                        reference.rigidBodies.impulse(0, point, Vector3d(1.0, 1.0, 0.0))
                        model.rigidImpulse(0, Vec3(point.x, point.y, point.z), Vec3(1.0, 1.0, 0.0))
                    }
                    reference.update(origin, .05, walls)
                    level.tick()
                    for (frame in audience.frames(level.clock, listOf(model.record))) {
                        check(replica.accept(decode(encode(frame))))
                    }
                    val output = checkNotNull(replica.record(model.id)?.deformation)
                    output.applyTo(state)
                    val joint = state.pose!!.jointTransform(0, Matrix4f())
                    check(reference.state.pose!!.jointTransform(0, Matrix4f()).equals(joint, 1e-6f))
                    val original = reference.state.surface!!
                    for (i in 0 until original.size) {
                        check(surface.position(i, Vector3f()) == original.position(i, Vector3f()))
                        check(surface.normal(i, Vector3f()) == original.normal(i, Vector3f()))
                    }
                    check(replica.snapshot(model.id)?.boxes == model.snapshot().boxes)
                }
            }
        }
    }
    check(model.snapshot().boxes != before.boxes)
    val frozen = checkNotNull(model.record.deformation)
    model.play("Slide").pause().seek(.75)
    check(frozen.particles.contentEquals(model.record.deformation!!.particles))
    curtain().use { asset ->
        val frame = checkNotNull(model.record.deformation)
        frame.createSurface(asset)!!.use { surface ->
            val state = asset.newState(surface)
            frame.applyTo(state)
            val rig = CollisionRig(
                ModelHitboxes.measure(asset).boxes,
            )
            rig.place(origin, state.pose)
            check(rig.solids() == model.snapshot().boxes) { "Paused pose and solids disagree before the next tick" }
        }
    }
    model.stop()
    model.stopSimulation()
    check(!model.snapshot().simulated && model.snapshot().boxes == before.boxes)
    check(replica.accept(decode(encode(audience.frames(level.clock, listOf(model.record)).single()))))
    check(replica.record(model.id)?.deformation == null)
    level.close()
}

internal fun constantPoseAnimation() {
    val asset = RenderDSL.model {
        skeleton { joint("hinge") }
        part {
            val a = vertex(0f, 0f, 0f)
            val b = vertex(1f, 0f, 0f)
            val c = vertex(0f, 1f, 0f)
            triangle(a, b, c)
        }
        morph("raise") { morphOffset(2, 0f, 1f, 0f) }
        animation("Lift") {
            joint(0, 1f) { time, delta -> delta.translation(2f * time, 0f, 0f) }
            weights(0, 1, 1f) { time, _ -> time }
        }
    }
    asset.use {
        val pose = Matrix4x3f().translation(-2f, 0f, 0f).get(FloatArray(12))
        val fixed = Deformation(pose, IntArray(0))
        val clip = Clip("Lift", 0L)
        val playback = Playback(asset)
        for (step in 0..19) {
            playback.present(clip, fixed, step.toLong(), .25f)
            check(playback.state.pose!!.jointTransform(0, Matrix4f()).m30() == -2f)
            check(playback.state.morphs!![0] == step / 20f)
        }
        playback.present(null, fixed, 20L, 1f)
        check(playback.state.morphs!![0] == 0f)
        check(playback.state.pose!!.jointTransform(0, Matrix4f()).m30() == -2f)
    }
}
