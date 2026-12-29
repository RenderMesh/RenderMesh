package io.github.micheanl.rendermesh.compat

import com.mojang.blaze3d.vertex.PoseStack
import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import net.minecraft.client.renderer.SubmitNodeCollector
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3d

internal object IrisShadows {
    private val poses = PoseStack()
    private val view = Matrix4f()
    private val projection = Matrix4f()
    private val camera = Vector3d()
    private var captured = false
    private var entities = false
    var submitted = false
        private set

    fun beginFrame() {
        submitted = false
    }

    fun capture(modelView: Matrix4fc, shadowProjection: Matrix4fc, x: Double, y: Double, z: Double) {
        view.set(modelView)
        projection.set(shadowProjection)
        camera.set(x, y, z)
        submitted = false
        captured = true
        entities = false
    }

    @JvmStatic
    fun includeEntities() {
        entities = captured
    }

    @JvmStatic
    fun submit(collector: SubmitNodeCollector) {
        if (!captured) return
        captured = false
        if (!entities || ShaderLoaders.active?.shadowPass != true) return
        poses.setIdentity()
        poses.mulPose(view)
        ClientEntrypoint.scene.submitShadows(collector, poses, view, projection, camera)
        submitted = true
    }
}
