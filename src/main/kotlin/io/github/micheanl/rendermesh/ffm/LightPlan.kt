package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.render.lighting.SceneLight
import java.nio.ByteBuffer

internal class LightPlan : AutoCloseable {
    private val plan = FramePlan(prepare, 48, 32 + 16 * FACE_BYTES)
    private lateinit var inputs: ByteBuffer

    val faces get() = plan.result.getInt(0)
    val resolution get() = plan.result.getInt(4)
    val columns get() = plan.result.getInt(8)
    val changed get() = plan.result.getInt(12) != 0
    val affectsWorld get() = plan.result.getInt(16) != 0

    fun begin(count: Int, sky: SkyPlan?) {
        inputs = plan.begin(count + (sky?.lights ?: 0), STRIDE)
        sky?.writeLights(inputs)
    }

    fun add(light: SceneLight) {
        if (!light.enabled) return
        val flags = light.type.ordinal or (if (light.castsShadow) 8 else 0)
        val p = light.position
        val d = light.direction
        val c = light.color
        inputs.putDouble(p.x).putDouble(p.y).putDouble(p.z)
            .putFloat(d.x).putFloat(d.y).putFloat(d.z).putFloat(light.range)
            .putFloat(c.x).putFloat(c.y).putFloat(c.z).putFloat(light.intensity)
            .putFloat(light.radius).putFloat(light.innerCone).putFloat(light.outerCone).putInt(flags)
    }

    fun execute(
        x: Double, y: Double, z: Double, distance: Float, zeroToOne: Boolean,
        resolution: Int, textureLimit: Int, texels: Int,
    ): ByteBuffer {
        plan.frame.putDouble(x).putDouble(y).putDouble(z).putFloat(distance).putInt(if (zeroToOne) 1 else 0)
            .putInt(resolution).putInt(textureLimit).putInt(texels).putInt(0)
        return plan.execute()
    }

    fun writeFaces(destination: ByteBuffer) {
        destination.put(16, plan.result, 32, faces * FACE_BYTES)
    }

    override fun close() = plan.close()

    companion object {
        const val STRIDE = 72
        const val FACE_BYTES = 88
        private val prepare = Kernel("plan_lights", true)
    }
}
