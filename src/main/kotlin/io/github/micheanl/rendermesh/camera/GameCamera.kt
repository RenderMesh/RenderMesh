package io.github.micheanl.rendermesh.camera

import com.mojang.blaze3d.systems.RenderSystem
import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.state.level.CameraRenderState
import org.joml.Matrix4f

internal object LevelProjection {
    private val projection = Matrix4f()
    private var owner: CameraRenderState? = null

    fun capture(state: CameraRenderState, matrix: Matrix4f) {
        projection.set(matrix)
        owner = state
    }

    fun clear() {
        owner = null
    }

    operator fun get(state: CameraRenderState) = if (state === owner) projection else state.projectionMatrix
}

internal val CameraRenderState.renderProjection get() = LevelProjection[this]

object GameCamera {
    private val frame = CameraView(1, 1)
    private var captured = false
    @Volatile
    private var controls: List<Control> = emptyList()
    val current: CameraView? get() = if (captured && Minecraft.getInstance().level != null) frame else null

    @Synchronized
    fun modify(block: CameraControl.() -> Unit): AutoCloseable {
        val control = Control(block)
        controls = controls + control
        return control
    }

    private class Control(val block: CameraControl.() -> Unit) : AutoCloseable {
        override fun close() = synchronized(GameCamera) { controls = controls - this }
    }

    internal fun capture(state: CameraRenderState): Boolean {
        val window = Minecraft.getInstance().window
        val width = window.width
        val height = window.height
        val pos = state.pos
        val projection = state.renderProjection
        captured = state.initialized && width > 0 && height > 0 && pos.x.isFinite() && pos.y.isFinite() && pos.z.isFinite() &&
            state.viewRotationMatrix.isFinite && projection.isFinite &&
            projection.m00() != 0f && projection.m11() != 0f
        if (captured) frame.capture(state, width, height)
        return captured
    }

    internal fun active() = controls.isNotEmpty()

    internal fun update(camera: CameraControl) {
        val snapshot = controls
        for (i in snapshot.indices) snapshot[i].block(camera)
    }
}

fun CameraView.capture(
    state: CameraRenderState, width: Int, height: Int, reverseZ: Boolean = ShaderLoaders.active?.reverseZ ?: true,
): CameraView {
    val pos = state.pos
    return set(pos.x, pos.y, pos.z, state.viewRotationMatrix, state.renderProjection, width, height,
        RenderSystem.getDevice().deviceInfo.isZZeroToOne, reverseZ)
}
