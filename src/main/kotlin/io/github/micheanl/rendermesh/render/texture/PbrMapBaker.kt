package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.material.GpuSurface
import io.github.micheanl.rendermesh.render.material.Optics
import io.github.micheanl.rendermesh.render.pipeline.ModelLayouts
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.PbrSurface
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.TextureTransform
import kotlin.math.cos
import kotlin.math.sin
import org.lwjgl.system.MemoryStack

internal object PbrMapBaker {
    class Maps(
        val normal: GpuTextureView?, val specular: GpuTextureView?,
        val diffuseTransmission: GpuTextureView?, val transmission: GpuTextureView?,
        val specularGlossiness: GpuTextureView?, val emission: GpuTextureView?,
    )
    private data class Key(
        val slots: List<GpuSurface.Slot>, val format: PbrFormat, val coat: Boolean, val anisotropy: Boolean,
        val sheen: Boolean, val iridescence: Boolean, val diffuseTransmission: Boolean, val optics: Optics, val secondary: Boolean = false,
        val transmissionOnly: Boolean, val specularGlossiness: Boolean, val emission: Boolean,
    ) {
        val targets = when {
            transmissionOnly -> 1
            specularGlossiness -> 3
            else -> 2 + (if (diffuseTransmission) 1 else 0) + (if (optics.refractive) 1 else 0)
        } + if (emission) 1 else 0
    }
    private val pipelines = HashMap<Key, RenderPipeline>()
    private val layouts = (1..5).associateWith { RenderPassLayout.simple("Shader pack materials $it", GpuFormat.RGBA8_UNORM, it) }
    private const val TRANSFORM_BYTES = 32

    fun bake(
        material: Material, source: PbrSurface, textures: GpuTextures, resources: GpuResources, uvMesh: PbrUvMesh?,
    ) = bake(material, source, textures, resources, uvMesh, false)

    fun transmission(
        material: Material, source: MetallicRoughness, textures: GpuTextures, resources: GpuResources, uvMesh: PbrUvMesh?,
    ): GpuTextureView {
        val optical = MetallicRoughness(
            metallic = source.metallic, properties = source.properties, metallicMap = source.metallicMap,
            propertyChannels = source.propertyChannels, transmission = requireNotNull(source.transmission), volume = source.volume,
        )
        return checkNotNull(bake(material, optical, textures, resources, uvMesh, true).transmission)
    }

    private fun bake(
        material: Material, source: PbrSurface, textures: GpuTextures, resources: GpuResources, uvMesh: PbrUvMesh?,
        transmissionOnly: Boolean,
    ): Maps {
        val surface = if (source === material.surface) textures.surface(material)
            else GpuSurface(material, textures, resources, source)
        val pbr = source as? MetallicRoughness
        val key = Key(surface.slots, source.shaderFormat, pbr?.clearcoat != null, pbr?.anisotropy != null,
            pbr?.sheen != null, pbr?.iridescence != null, pbr?.diffuseTransmission != null, surface.optics,
            transmissionOnly = transmissionOnly, specularGlossiness = source is SpecularGlossiness,
            emission = !transmissionOnly && source.emissive.lengthSquared() > 0f)
        val pipeline = pipelines.getOrPut(key) { pipeline(key) }
        val overlay = if (material.secondaryUv == null) null else {
            val mapped = key.copy(secondary = true)
            pipelines.getOrPut(mapped) { pipeline(mapped) }
        }
        val largest = surface.largestMap
        val width = largest?.getWidth(0) ?: 1
        val height = largest?.getHeight(0) ?: 1
        val levels = if (transmissionOnly) 1 else Mipmaps.count(width, height)
        val device = RenderSystem.getDevice()
        val usage = GpuTexture.USAGE_TEXTURE_BINDING or GpuTexture.USAGE_RENDER_ATTACHMENT
        fun target(label: String) = resources.track(
            device.createTexture(label, usage, GpuFormat.RGBA8_UNORM, width, height, 1, levels),
        )
        val normal = if (transmissionOnly) null else target("Shader pack normal")
        val specular = if (transmissionOnly) null else target("Shader pack specular")
        val diffuse = if (key.diffuseTransmission) target("Diffuse transmission") else null
        val transmission = if (key.optics.refractive) target("Transmission") else null
        val gloss = if (key.specularGlossiness) target("Specular glossiness") else null
        val emission = if (key.emission) target("Model emission") else null
        val encoder = device.createCommandEncoder()
        fun draw(pass: RenderPass) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()))
            surface.bind(pass)
            val uv = material.baseColorMap?.transform ?: TextureTransform.IDENTITY
            val c = cos(uv.rotation)
            val sin = sin(uv.rotation)
            val u = if (uv.scaleU == 0f) 0f else 1f / uv.scaleU
            val v = if (uv.scaleV == 0f) 0f else 1f / uv.scaleV
            MemoryStack.stackPush().use { stack ->
                val rows = stack.malloc(TRANSFORM_BYTES)
                rows.putFloat(c * u / width).putFloat(sin * u / height)
                    .putFloat(-(c * uv.offsetU + sin * uv.offsetV) * u).putFloat(0f)
                rows.putFloat(-sin * v / width).putFloat(c * v / height)
                    .putFloat((sin * uv.offsetU - c * uv.offsetV) * v).putFloat(0f)
                pass.pushConstants(rows.flip())
            }
            pass.draw(3, 1, 0, 0)
            if (overlay != null) {
                pass.setPipeline(RenderSystem.getCompiledPipeline(overlay, pass.activeSubpass()))
                surface.bind(pass)
                MemoryStack.stackPush().use { stack ->
                    val rows = stack.malloc(TRANSFORM_BYTES)
                    rows.putFloat(c * uv.scaleU).putFloat(-sin * uv.scaleV).putFloat(uv.offsetU).putFloat(0f)
                    rows.putFloat(sin * uv.scaleU).putFloat(c * uv.scaleV).putFloat(uv.offsetV).putFloat(0f)
                    pass.pushConstants(rows.flip())
                }
                checkNotNull(uvMesh).draw(pass, material)
            }
        }
        GpuResources().use { temporary ->
            val descriptor = RenderPassDescriptor.builder({ "Pack model PBR maps" }, layouts.getValue(key.targets))
            fun attach(texture: GpuTexture) {
                descriptor.withAttachment(temporary.track(device.createTextureView(texture, 0, 1)))
            }
            if (normal != null) attach(normal)
            if (specular != null) attach(specular)
            if (diffuse != null) attach(diffuse)
            if (transmission != null) attach(transmission)
            if (gloss != null) attach(gloss)
            if (emission != null) attach(emission)
            encoder.createRenderPass(descriptor.build()).use { draw(it) }
        }
        val lab = source.shaderFormat == PbrFormat.LAB_PBR
        if (normal != null) Mipmaps.generate(encoder, normal, if (lab) Content.LAB_NORMAL else Content.NORMAL)
        if (specular != null) Mipmaps.generate(encoder, specular, if (lab) Content.LAB_SPECULAR else Content.LINEAR)
        if (diffuse != null) Mipmaps.generate(encoder, diffuse, Content.COLOR)
        if (transmission != null) Mipmaps.generate(encoder, transmission, Content.COLOR)
        if (gloss != null) Mipmaps.generate(encoder, gloss, Content.SRGB)
        if (emission != null) Mipmaps.generate(encoder, emission, Content.SRGB)
        fun view(texture: GpuTexture) = resources.track(device.createTextureView(texture))
        return Maps(normal?.let(::view), specular?.let(::view), diffuse?.let(::view), transmission?.let(::view),
            gloss?.let(::view), emission?.let(::view))
    }

    private fun pipeline(key: Key): RenderPipeline = RenderPipeline.builder().apply {
        val path = buildString {
            append("pbr/").append(key.format.name.lowercase())
            if (key.transmissionOnly) append("/transmission_only")
            if (key.specularGlossiness) append("/specular_glossiness")
            if (key.emission) append("/emissive")
            if (key.coat) append("/coat_layer")
            if (key.anisotropy) append("/anisotropic")
            if (key.sheen) append("/sheen_layer")
            if (key.iridescence) append("/iridescence")
            if (key.diffuseTransmission) append("/diffuse_transmission")
            if (key.optics != Optics.NONE) append("/optics/").append(key.optics.name.lowercase())
            if (key.secondary) append("/secondary")
            for (slot in key.slots) append('/').append(slot.name.lowercase())
        }
        withLocation(ShaderAssets.id(path))
        if (key.secondary) {
            withVertexShader(ShaderAssets.id("core/pack_uv"))
            withVertexBinding(0, DefaultVertexFormat.POSITION_TEX_COLOR_NORMAL)
            withBindGroupLayout(ModelLayouts.secondary)
            withShaderDefine("SECONDARY_UV")
        } else withVertexShader(ShaderAssets.id("core/fullscreen"))
        withFragmentShader(ShaderAssets.id("core/pack_pbr"))
        withShaderDefine(key.format.name)
        if (key.transmissionOnly) withShaderDefine("TRANSMISSION_ONLY")
        if (key.specularGlossiness) withShaderDefine("SPECULAR_GLOSSINESS")
        if (key.emission) withShaderDefine("EMISSION_TARGET", key.targets - 1)
        if (key.coat) withShaderDefine("CLEARCOAT")
        if (key.anisotropy) withShaderDefine("ANISOTROPY")
        if (key.sheen) withShaderDefine("SHEEN")
        if (key.iridescence) withShaderDefine("IRIDESCENCE")
        if (key.diffuseTransmission) withShaderDefine("DIFFUSE_TRANSMISSION")
        key.optics.define(this)
        if (key.slots.isNotEmpty()) withShaderDefine("SURFACE_MAPS", key.slots.size)
        for ((index, slot) in key.slots.withIndex()) withShaderDefine(slot.name + "_MAP", index)
        withBindGroupLayout(GpuSurface.layout(key.slots))
        withPushConstantSize(TRANSFORM_BYTES)
        withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
        withCull(false)
        withColorTargetStates(0, key.targets - 1) { ColorTargetState.DEFAULT }
    }.build()
}
