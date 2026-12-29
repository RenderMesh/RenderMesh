package io.github.micheanl.rendermesh.compat

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import dev.spacebod.aetherium.shaders.engine.EntityPhases
import dev.spacebod.aetherium.shaders.engine.ShaderPackEngine
import dev.spacebod.aetherium.shaders.engine.WorldProgram
import dev.spacebod.aetherium.shaders.pbr.PbrKind
import dev.spacebod.aetherium.shaders.pbr.PbrTextures
import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import java.util.IdentityHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeStorage
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher
import org.joml.Vector3d

internal object AetheriumShadows {
    var submitted = false
        private set

    fun beginFrame() {
        submitted = false
    }

    fun markSubmitted() {
        submitted = true
    }
}

internal interface AetheriumPass : PackPipeline {
    fun finishMeshTranslucents()
}

internal class AetheriumLoader : ShaderLoader {
    private val engine = ShaderPackEngine.get()
    private val pipeline = AetheriumPass::class.java.run { if (isInstance(engine)) cast(engine) else null }
    val worldPass: PackPipeline?
        get() = pipeline?.takeIf { ShaderLoaders.aetheriumPbr && active && it.meshEncoding() != null }

    override val id = "aetherium"
    override val active get() = engine.running()
    override val shadowResolution get() = engine.activeDirectives()?.shadowDirectives?.resolution ?: 0
    override val shadowDistance get() = if (engine.shadowsDrawEntities()) engine.shadowCasterEntityDistance() else 0.0

    override fun registerMaterial(material: ShaderMaterial): AutoCloseable {
        val texture = material.base.textureView().texture()
        materials[texture] = material
        return AutoCloseable { materials.remove(texture, material) }
    }

    companion object {
        private val materials = IdentityHashMap<GpuTexture, ShaderMaterial>()
        private val shadows = ScopedValue.newInstance<FeatureRenderDispatcher.PreparedFrame>()

        @JvmStatic
        fun withShadows(pipeline: PackPipeline, render: Runnable) {
            val engine = ShaderPackEngine.get()
            val scene = ClientEntrypoint.scene
            if (!engine.shadowsDrawEntities() || !scene.awaiting(pipeline)) return render.run()
            val camera = Minecraft.getInstance().gameRenderer.gameRenderState().levelRenderState.cameraRenderState
            val collector = SubmitNodeStorage()
            val poses = PoseStack()
            poses.mulPose(camera.viewRotationMatrix)
            val eye = camera.pos
            scene.submitShadows(collector, poses, engine.shadowModelView(), engine.shadowProjection(), Vector3d(eye.x, eye.y, eye.z))
            if (collector.getSubmitsPerOrder().isEmpty()) return render.run()
            engine.handDispatcher().prepareFrame(collector).use { frame ->
                if (frame.isEmpty) render.run() else ScopedValue.where(shadows, frame).run(render)
            }
        }

        @JvmStatic
        fun drawShadows(pass: RenderPass) {
            if (!shadows.isBound) return
            val frame = shadows.get()
            frame.executeSolid(pass)
            EntityPhases.drawTranslucentEntities(frame, pass)
            AetheriumShadows.markSubmitted()
        }

        @JvmStatic
        fun channels(program: Any?): Int {
            if (!ShaderLoaders.aetheriumPbr || program !is WorldProgram) return 0
            val samplers = program.samplers()
            var mask = 0
            for (i in ShaderChannel.entries.indices) {
                val channel = ShaderChannel.entries[i]
                if (channel.uniform in samplers) mask = mask or channel.bit
            }
            return mask
        }

        @JvmStatic
        fun bindChannels(pass: RenderPass, albedo: GpuTexture?, mask: Int) {
            val material = materials[albedo]
            var remaining = mask
            while (remaining != 0) {
                val channel = ShaderChannel.entries[remaining.countTrailingZeroBits()]
                val map = material?.get(channel)
                val view = map?.textureView() ?: PbrTextures.defaultView(PbrKind.SPECULAR)
                val sampler = map?.sampler() ?: RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST)
                pass.setUniform(channel.uniform, view, sampler)
                remaining = remaining and (remaining - 1)
            }
        }

        @JvmStatic
        fun view(texture: GpuTexture?, kind: String): GpuTextureView? {
            if (texture == null || materials.isEmpty()) return null
            val material = materials[texture] ?: return null
            return when (kind) {
                "NORMAL" -> material.normal?.textureView()
                "SPECULAR" -> material.specular?.textureView()
                else -> null
            }
        }
    }
}
