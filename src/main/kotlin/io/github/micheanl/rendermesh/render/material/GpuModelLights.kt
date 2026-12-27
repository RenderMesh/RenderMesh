package io.github.micheanl.rendermesh.render.material

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.ModelLight
import io.github.micheanl.rendermesh.ModelLight.Type
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.cos
import net.minecraft.client.renderer.MappableRingBuffer
import org.joml.Matrix4f

internal class GpuModelLights(lights: List<ModelLight>, pose: Pose?, resources: GpuResources) {
    private val pose = pose?.takeIf { lights.any { light -> light.joint >= 0 } }
    private val animated: LightTable?
    private val ring: MappableRingBuffer?
    private val fixed: GpuBuffer?
    private var revision = -1L

    init {
        val device = RenderSystem.getDevice()
        val table = LightTable(lights)
        require(table.bytes / 16 <= device.deviceInfo.limits().maxTexelBufferElements())
        val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
        if (this.pose == null) {
            animated = null
            ring = null
            fixed = Arena.ofConfined().use { arena ->
                val data = arena.allocate(table.bytes.toLong(), 16).asByteBuffer().order(ByteOrder.nativeOrder())
                table.write(null, data)
                resources.track(device.createBuffer({ "Model lights" }, usage, data.flip()))
            }
        } else {
            animated = table
            ring = resources.track(MappableRingBuffer({ "Model lights" }, usage or GpuBuffer.USAGE_MAP_WRITE, table.bytes))
            fixed = null
        }
    }

    fun prepare() {
        if (pose == null || animated == null || ring == null) return
        val current = pose.revision
        if (current == revision) return
        ring.rotate()
        ring.currentBuffer().map(false, true).use { animated.write(pose, it.data().order(ByteOrder.nativeOrder())) }
        revision = current
    }

    fun bind(pass: RenderPass) = pass.setUniform("ModelLights", fixed ?: checkNotNull(ring).currentBuffer())
}

internal class LightTable(private val lights: List<ModelLight>) {
    val bytes = Math.addExact(Math.multiplyExact(lights.size, 48), Math.multiplyExact(lights.count { it.attenuation != null }, 16))
    private val transform = Matrix4f()

    fun write(pose: Pose?, out: ByteBuffer) {
        for (i in lights.indices) {
            val light = lights[i]
            val m = light.transform(pose, transform)
            val attenuation = light.attenuation
            val range = 1f / (light.range * light.range)
            val tag = when {
                light.type == Type.DIRECTIONAL -> -1f
                light.type == Type.AMBIENT -> -2f
                attenuation != null -> -3f
                else -> range
            }
            val spot = light.type == Type.SPOT
            val outer = if (spot) cos(light.outerCone) else 0f
            val cone = when {
                !spot -> 0f
                attenuation?.exponent != null -> -1f - attenuation.exponent
                else -> 1f / maxOf(1e-6f, cos(light.innerCone) - outer)
            }
            val radiance = if (light.type == Type.AMBIENT) light.intensity else light.intensity / Math.PI.toFloat()
            val color = light.color
            out.putFloat(m.m30()).putFloat(m.m31()).putFloat(m.m32()).putFloat(tag)
            out.putFloat(m.m20()).putFloat(m.m21()).putFloat(m.m22()).putFloat(outer)
            out.putFloat(color.x() * radiance).putFloat(color.y() * radiance).putFloat(color.z() * radiance).putFloat(cone)
            if (attenuation != null) {
                out.putFloat(attenuation.constant).putFloat(attenuation.linear).putFloat(attenuation.quadratic).putFloat(range)
            }
        }
    }
}
