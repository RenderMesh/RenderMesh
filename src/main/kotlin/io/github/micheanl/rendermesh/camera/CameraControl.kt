package io.github.micheanl.rendermesh.camera

import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.camera.CameraView
import kotlin.math.atan2
import net.minecraft.client.Camera
import org.joml.Quaternionf
import org.joml.Vector3f

@ModelDsl
class CameraControl internal constructor(val camera: Camera) {
    private val rotation = Quaternionf()
    private val angles = Vector3f()
    var partialTick = 0f
        private set
    var x = 0.0
    var y = 0.0
    var z = 0.0
    var yaw = 0f
    var pitch = 0f
    var roll = 0f
    var fov = 0f
    var hudFov = 0f
    var detached = false

    fun position(x: Double, y: Double, z: Double) {
        this.x = x
        this.y = y
        this.z = z
    }

    fun lookAt(x: Double, y: Double, z: Double) {
        val dx = x - this.x
        val dy = y - this.y
        val dz = z - this.z
        val horizontal = Math.hypot(dx, dz)
        if (horizontal > 0.0) yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        if (horizontal > 0.0 || dy != 0.0) pitch = Math.toDegrees(atan2(-dy, horizontal)).toFloat()
    }

    fun follow(view: CameraView) {
        position(view.position.x(), view.position.y(), view.position.z())
        rotation.setFromNormalized(view.viewRotation).conjugate().getEulerAnglesYXZ(angles)
        yaw = 180f - Math.toDegrees(angles.y.toDouble()).toFloat()
        pitch = -Math.toDegrees(angles.x.toDouble()).toFloat()
        roll = Math.toDegrees(angles.z.toDouble()).toFloat()
        val projection = view.projection
        if (projection.m33() == 0f) fov = Math.toDegrees(2.0 * atan2(1.0, projection.m11().toDouble())).toFloat()
        detached = true
    }

    internal fun update(tick: Float, hud: Float) {
        val pos = camera.position()
        position(pos.x, pos.y, pos.z)
        partialTick = tick
        yaw = camera.yRot()
        pitch = camera.xRot()
        roll = 0f
        fov = camera.fov
        hudFov = hud
        detached = camera.isDetached
        GameCamera.update(this)
        require(x.isFinite() && y.isFinite() && z.isFinite())
        require(yaw.isFinite() && pitch.isFinite() && roll.isFinite())
        require(fov.isFinite() && hudFov.isFinite())
    }
}

internal object CameraHooks {
    @JvmStatic
    fun active() = GameCamera.active()

    @JvmStatic
    fun update(camera: CameraControl, tick: Float, hud: Float) = camera.update(tick, hud)
}
