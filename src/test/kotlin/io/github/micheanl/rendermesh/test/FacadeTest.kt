package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.PlacedModel
import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.nio.file.Path
import org.joml.Matrix4x3d
import org.joml.Vector3d

internal fun facadeChecks() {
    closeFromScene()
    val loader = RenderAPI()
    check(loader.extensionOf("scene.glb") == "glb")
    check(runCatching { loader.place(Path.of("missing.glb"), Double.NaN, 0.0, 0.0) }
        .exceptionOrNull() is IllegalArgumentException)
    val failure = IllegalStateException("Builder failed")
    check(runCatching {
        RenderDSL.place(1.0, 2.0, 3.0) {
            point(vertex(0f, 0f, 0f))
            throw failure
        }
    }.exceptionOrNull() === failure)
    val model = RenderDSL.model {
        point(vertex(0f, 0f, 0f))
        morph("height") { morphOffset(0, 0f, 1f, 0f) }
        animation("lift") {
            loop = true
            weights(0, 1, 1f) { seconds, _ -> seconds }
        }
    }
    val resources = GpuResources()
    val transform = Matrix4x3d().rotateY(0.4).scale(2.0, 3.0, 4.0)
    val actor = PlacedModel.bind(model, model.newState(), transform, resources, resources)
    check(actor.model === model && actor.bounds == model.mesh.bounds)
    val expected = Matrix4x3d(transform).setTranslation(8.0, 4.0, -2.0)
    actor.moveTo(5.0, 6.0, 7.0).moveBy(Vector3d(3.0, -2.0, -9.0))
    check(transform == expected)
    check(runCatching { actor.moveBy(Vector3d(0.0, Double.POSITIVE_INFINITY, 0.0)) }.isFailure)
    check(transform == expected)
    check(actor.worldBounds() == Aabb(8.0, 4.0, -2.0, 8.0, 4.0, -2.0))
    actor.moveBy(Vector3d(-1.0, 0.0, 2.0))
    check(actor.worldBounds() == Aabb(7.0, 4.0, 0.0, 7.0, 4.0, 0.0))
    val weights = checkNotNull(actor.state.morphs)
    actor.play("lift").advance(1.25f)
    check(actor.isPlaying && weights[0] == 0.25f)
    check(runCatching { actor.play("missing") }.exceptionOrNull() is NoSuchElementException)
    for (invalid in listOf(Float.NaN, Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, -0.01f)) {
        check(runCatching { actor.advance(invalid) }.exceptionOrNull() is IllegalArgumentException)
    }
    actor.advance(0.25f)
    check(weights[0] == 0.5f)
    actor.play("lift", false).advance(2f).advance(1f)
    check(!actor.isPlaying && weights[0] == 1f)
    actor.play("lift").animate("lift", 0.75f).advance(0.25f)
    check(!actor.isPlaying && weights[0] == 0.75f)
    actor.stop()
    check(weights[0] == 0f)
    actor.close()
    actor.close()
    check(actor.isClosed && model.isClosed)
    check(runCatching { actor.play("lift") }.exceptionOrNull() is IllegalStateException)
    check(runCatching { actor.moveTo(0.0, 0.0, 0.0) }.exceptionOrNull() is IllegalStateException)
}

private fun closeFromScene() {
    val resources = GpuResources()
    val model = RenderDSL.model { point(vertex(0f, 0f, 0f)) }
    var closedOwner = false
    val actor = PlacedModel.bind(model, model.newState(), Matrix4x3d(), resources) {
        closedOwner = true
        resources.close()
    }
    val events = mutableListOf<String>()
    actor.own(AutoCloseable {
        check(!model.isClosed)
        events += "registration"
    })
    val failure = IllegalStateException("Fixture close")
    actor.own(AutoCloseable { throw failure })
    check(runCatching { resources.close() }.exceptionOrNull() === failure)
    check(actor.isClosed && model.isClosed && events == listOf("registration"))
    actor.close()
    check(!closedOwner)
    val rejected = AutoCloseable { events += "rejected" }
    check(runCatching { actor.own(rejected) }.exceptionOrNull() is IllegalStateException)
    check(events == listOf("registration", "rejected"))
}
