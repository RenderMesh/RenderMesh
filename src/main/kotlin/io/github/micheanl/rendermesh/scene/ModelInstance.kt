package io.github.micheanl.rendermesh.scene

import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.util.LightCoordsUtil
import org.joml.Matrix4x3d
import org.joml.Vector3f

class ModelInstance internal constructor(
    internal val model: ModelBatch, x: Double, y: Double, z: Double, internal val group: InstanceGroup? = null,
) : AutoCloseable {
    val transform = Matrix4x3d().translation(x, y, z)
    val tint = Vector3f(1f)
    var visible = true
    var castsShadow = true
    var light = LightCoordsUtil.FULL_BRIGHT
    var useLevelLighting = true
    internal var firstInstance = 0

    fun fixedLight(packed: Int = LightCoordsUtil.FULL_BRIGHT) {
        light = packed
        useLevelLighting = false
    }

    override fun close() {
        RenderSystem.assertOnRenderThread()
        if (group == null) model.instances.remove(this) else group.detach(this)
    }
}
