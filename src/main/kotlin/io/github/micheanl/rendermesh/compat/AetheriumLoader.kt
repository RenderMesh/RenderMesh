package io.github.micheanl.rendermesh.compat

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import dev.spacebod.aetherium.shaders.engine.ShaderPackEngine
import dev.spacebod.aetherium.shaders.engine.WorldProgram
import dev.spacebod.aetherium.shaders.pbr.PbrKind
import dev.spacebod.aetherium.shaders.pbr.PbrTextures
import java.util.IdentityHashMap

internal class AetheriumLoader : ShaderLoader {
    private val engine = ShaderPackEngine.get()
    override val id = "aetherium"
    override val active get() = engine.running()
    override val shadowDistance get() = if (engine.shadowsDrawEntities()) engine.shadowCasterEntityDistance() else 0.0

    override fun registerMaterial(material: ShaderMaterial): AutoCloseable {
        val texture = material.base.textureView().texture()
        materials[texture] = material
        return AutoCloseable { materials.remove(texture, material) }
    }

    companion object {
        private val materials = IdentityHashMap<GpuTexture, ShaderMaterial>()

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
