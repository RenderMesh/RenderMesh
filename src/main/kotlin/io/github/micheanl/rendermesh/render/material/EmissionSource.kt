package io.github.micheanl.rendermesh.render.material

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.PbrSurface
import io.github.micheanl.rendermesh.material.RoughnessMetallicChannels
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureTransform
import kotlin.math.cos
import kotlin.math.sin
import org.joml.Vector3f
import org.joml.Vector3fc
import org.lwjgl.system.MemoryStack

internal class EmissionSource private constructor(
    material: Material, textures: GpuTextures, resources: GpuResources, map: TextureMap?, factor: Vector3fc,
    mode: Int, content: Content, animated: AnimatedUniforms?,
) {
    val secondary = map != null && map.uvSet != material.primaryUv
    private val view = textures.view(map, content)
    private val sampler = textures.sampler(map, content)
    private val data = MemoryStack.stackPush().use { stack ->
        val uv = map?.transform ?: TextureTransform.IDENTITY
        val c = cos(uv.rotation)
        val s = sin(uv.rotation)
        val out = stack.malloc(48)
        out.putFloat(c * uv.scaleU).putFloat(-s * uv.scaleV).putFloat(uv.offsetU).putFloat(0f)
        out.putFloat(s * uv.scaleU).putFloat(c * uv.scaleV).putFloat(uv.offsetV).putFloat(0f)
        out.putFloat(factor.x()).putFloat(factor.y()).putFloat(factor.z()).putFloat(mode.toFloat())
        animated?.upload(out.flip()) ?: resources.track(
            RenderSystem.getDevice().createBuffer({ "Surface radiance" }, GpuBuffer.USAGE_UNIFORM, out.flip()),
        ).slice()
    }

    fun bind(pass: RenderPass) {
        pass.setUniform("Emitter", data)
        pass.setUniform("EmitterMap", view, sampler)
    }

    companion object {
        fun create(
            material: Material, textures: GpuTextures, resources: GpuResources, animated: AnimatedUniforms? = null,
        ): EmissionSource? {
            material.emissionMap?.let {
                return EmissionSource(material, textures, resources, it, Vector3f(1f), 1, Content.COLOR, animated)
            }
            val surface = if (material.unlit) null else material.surface
            val properties = when (surface) {
                is PackedPbr -> surface.specular?.takeIf {
                    if (surface.format == PbrFormat.LAB_PBR) it.image.hasPartialAlpha else it.image.hasBlue
                }
                is MetallicRoughness -> when (surface.propertyChannels) {
                    RoughnessMetallicChannels.MER, RoughnessMetallicChannels.MERS ->
                        surface.properties?.takeIf { it.image.hasGreen }
                    else -> null
                }
                else -> null
            }
            if (properties != null) {
                val lab = surface is PackedPbr && surface.format == PbrFormat.LAB_PBR
                val tint = material.writeColor(Vector3f())
                val mode = if (surface is MetallicRoughness) 4 else if (lab) 2 else 3
                return EmissionSource(material, textures, resources, properties, tint, mode,
                    if (lab) Content.LAB_SPECULAR else Content.LINEAR, animated)
            }
            val factor: Vector3fc
            val map: TextureMap?
            when (surface) {
                is PbrSurface -> {
                    factor = surface.emissive
                    map = surface.emission
                }
                is MToon -> {
                    factor = surface.emissive
                    map = surface.emission
                }
                else -> return null
            }
            if (factor.lengthSquared() == 0f) return null
            return EmissionSource(material, textures, resources, map, factor, 0, Content.SRGB, animated)
        }
    }
}
