package io.github.micheanl.rendermesh.render

import com.mojang.renderpearl.api.textures.GpuSampler
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.compat.ShaderMaterial
import io.github.micheanl.rendermesh.render.texture.EmissiveBase
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.render.material.mipmapContent
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.render.texture.PbrMapBaker
import io.github.micheanl.rendermesh.render.texture.PbrUvMesh
import io.github.micheanl.rendermesh.render.texture.TextureUploader
import io.github.micheanl.rendermesh.render.texture.TranslucentTexture
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.PbrSurface
import io.github.micheanl.rendermesh.material.TextureMap
import java.nio.file.Path
import java.util.IdentityHashMap
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.TextureHandle
import net.minecraft.client.renderer.texture.TextureProvider
import net.minecraft.client.renderer.texture.TextureProvider.IntermediaryResources
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.resources.ResourceManager

internal val Material.shaderSurface: PbrSurface?
    get() = if (unlit) null else when (val source = surface) {
        is PbrSurface -> source
        is MToon -> source.shaderSurface
        else -> null
    }

internal data class MaskCoverage(val alpha: Float, val cutoff: Float)

private val Material.maskCoverage get() = if (alphaMode == AlphaMode.MASK) MaskCoverage(alpha, cutoff) else null

internal fun Material.reusesEntityTexture(original: Material, pbr: Boolean): Boolean =
    this === original || !hasTransmission && !original.hasTransmission && alphaMode == original.alphaMode &&
        maskCoverage == original.maskCoverage && (!pbr || surface === original.surface && baseColorMap == original.baseColorMap)

internal data class ShaderTextureKey(
    val base: TextureMap?, val format: PbrFormat?, val normal: TextureMap?, val specular: TextureMap?,
    val diffuse: TextureMap?, val transmission: TextureMap?, val source: PbrSurface?, val mapped: Material?,
    val overlay: TextureMap?, val content: Content, val mask: MaskCoverage?,
)

internal fun Material.shaderKey(source: PbrSurface?, packed: PackedPbr?): ShaderTextureKey {
    val mapped = takeIf { hasTransmission || source != null && secondaryUv != null }
    return ShaderTextureKey(baseColorMap, packed?.format ?: source?.shaderFormat, packed?.normal, packed?.specular,
        packed?.diffuseTransmission, packed?.transmission, source, mapped, emissionMap,
        if (hasTransmission) Content.COLOR else alphaMode.mipmapContent, maskCoverage)
}

internal class ModelTexture(base: TextureHandle) : TextureHandle by base, TextureProvider<IntermediaryResources, ModelTexture>, AutoCloseable {
    private val manager = Minecraft.getInstance().textureManager
    val id = available.removeLastOrNull() ?: ShaderAssets.id("dynamic/model/${next++}")

    init {
        manager.registerProvider(id, this)
    }

    override fun prepareState(resources: ResourceManager, id: Identifier): IntermediaryResources = Empty
    override fun missingState(): IntermediaryResources = Empty
    override fun createTexture(resources: IntermediaryResources, id: Identifier) = this
    override fun dumpContents(id: Identifier, path: Path, texture: ModelTexture) = Unit
    override fun releaseTexture(texture: ModelTexture) = Unit

    override fun close() {
        manager.release(id)
        available.addLast(id)
    }

    private object Empty : IntermediaryResources {
        override fun close() = Unit
    }

    private companion object {
        val available = ArrayDeque<Identifier>()
        var next = 0
    }
}

internal class ModelTextures(
    private val gpu: GpuTextures, private val resources: GpuResources, private val uvMesh: PbrUvMesh?,
    private val entityCodes: ShortArray?, private val animated: Boolean,
) {
    private class Handle(private val view: GpuTextureView, private val state: GpuSampler) : TextureHandle {
        override fun textureView() = view
        override fun sampler() = state
    }

    private data class Factors(
        val metallic: Float, val roughness: Float, val normal: Float, val occlusion: Float, val format: PbrFormat,
        val ior: Float, val strength: Float, val red: Float, val green: Float, val blue: Float,
    )

    private val factors = HashMap<Factors, MetallicRoughness>()

    private fun canonical(surface: PbrSurface?): PbrSurface? {
        if (surface !is MetallicRoughness || surface.normal != null || surface.properties != null ||
            surface.metallicMap != null || surface.roughnessMap != null || surface.occlusion != null ||
            surface.emission != null || surface.emissive.lengthSquared() != 0f || surface.clearcoat != null ||
            surface.anisotropy != null || surface.sheen != null || surface.iridescence != null ||
            surface.transmission != null || surface.diffuseTransmission != null || surface.volume != null ||
            surface.retroreflection != null || surface.scatter != null || surface.bentNormal != null ||
            surface.preserveLayers) return surface
        val spec = surface.specular
        if (spec.strengthMap != null || spec.colorMap != null) return surface
        val key = Factors(surface.metallic, surface.roughness, surface.normalScale, surface.occlusionStrength,
            surface.shaderFormat, spec.ior, spec.strength, spec.color.x(), spec.color.y(), spec.color.z())
        return factors.getOrPut(key) { surface }
    }

    private val entries = HashMap<ShaderTextureKey, ModelTexture>()
    private val assigned = IdentityHashMap<GpuTextureView, ShaderTextureKey>()
    private val loaders = ShaderLoaders.materialLoaders

    private val baked = entityCodes?.let { arrayOfNulls<PbrMapBaker.Maps>(256) }

    private fun maps(index: Int, material: Material, source: PbrSurface): PbrMapBaker.Maps {
        fun bake() = PbrMapBaker.bake(material, source, gpu, resources, uvMesh)
        val cache = baked ?: return bake()
        val smoothness = checkNotNull(entityCodes)[index].toUShort().toInt() ushr 8
        return cache[smoothness] ?: bake().also { cache[smoothness] = it }
    }

    operator fun get(index: Int, material: Material): ModelTexture {
        val supported = loaders.isNotEmpty()
        val pbr = if (!material.unlit && (supported || material.hasTransmission)) material.surface as? PackedPbr else null
        val source = if (supported || material.hasTransmission) material.shaderSurface else null
        val optical = material.surface as? MetallicRoughness
        if (!supported && !animated && !material.unlit && optical?.preserveLayers == true && optical.transmission != null) {
            optical.properties?.let { gpu.image(it, Content.LINEAR) }
            optical.metallicMap?.let { gpu.image(it, Content.LINEAR) }
            optical.transmission.texture?.let { gpu.image(it, Content.LINEAR) }
            optical.volume?.thicknessMap?.let { gpu.image(it, Content.LINEAR) }
        }
        val key = material.shaderKey(canonical(source), pbr)
        return entries.getOrPut(key) {
            val content = key.content
            val fallback = if (supported || !material.hasTransmission) null else {
                GpuResources().use { temporary ->
                    val inputs = if (animated || optical?.preserveLayers == true) gpu else GpuTextures(temporary)
                    val filter = if (source is MetallicRoughness) PbrMapBaker.transmission(material, source, inputs, temporary, uvMesh)
                        else inputs.view(checkNotNull(key.transmission))
                    TranslucentTexture.bake(material, filter, inputs, resources)
                }
            }
            val lab = key.format == PbrFormat.LAB_PBR
            val maps = if (supported) source?.let { maps(index, material, it) } else null
            val normalType = if (lab) Content.LAB_NORMAL else Content.NORMAL
            val specularType = if (lab) Content.LAB_SPECULAR else Content.LINEAR
            val normal = maps?.normal?.let { Handle(it, gpu.sampler(key.base, normalType)) }
                ?: key.normal?.takeIf { supported }?.let { handle(it, normalType) }
            val specular = maps?.specular?.let { Handle(it, gpu.sampler(key.base, specularType)) }
                ?: key.specular?.takeIf { supported }?.let { handle(it, specularType) }
            val diffuse = maps?.diffuseTransmission?.let { Handle(it, gpu.sampler(key.base)) }
                ?: key.diffuse?.takeIf { supported }?.let { handle(it, Content.COLOR) }
            val transmission = maps?.transmission?.let { Handle(it, gpu.sampler(key.base)) }
                ?: key.transmission?.takeIf { supported }?.let { handle(it, Content.COLOR) }
            val gloss = maps?.specularGlossiness?.let { Handle(it, gpu.sampler(key.base, Content.SRGB)) }
            val emission = maps?.emission?.let { Handle(it, gpu.sampler(key.base, Content.SRGB)) }
            val overlay = key.overlay?.let { handle(it, Content.COLOR) }
            val details = maps?.details?.let { Handle(it, gpu.sampler(key.base)) }
            val base = fallback ?: if (transmission != null || key.mask != null) {
                TranslucentTexture.bake(material, transmission?.textureView(), gpu, resources)
            } else if (emission != null || overlay != null) gpu.view(key.base, content) else {
                val view = gpu.view(key.base, content)
                val previous = assigned.putIfAbsent(view, key)
                val duplicate = animated && key.format != null ||
                    previous != null && (previous.format != null || key.format != null)
                if (duplicate) TextureUploader.duplicate(view, resources) else view
            }
            val original = Handle(base, gpu.sampler(key.base ?: pbr?.primaryMap))
            val glow = if (emission == null && overlay == null) null
                else EmissiveBase.bake(original, emission, overlay, content, resources)
            val albedo = if (glow == null) original else Handle(glow.base, original.sampler())
            val texture = resources.track(ModelTexture(albedo))
            if (supported && (maps != null || pbr != null || overlay != null)) {
                val light = glow?.combined?.let { Handle(it, original.sampler()) } ?: emission
                val binding = ShaderMaterial(texture, normal, specular, key.format ?: PbrFormat.LAB_PBR, diffuse,
                    transmission, gloss, light, original.takeIf { light != null }, details)
                for (loader in loaders) loader.registerMaterial(binding)?.let(resources::track)
            }
            texture
        }
    }

    private fun handle(map: TextureMap, content: Content) = Handle(gpu.view(map, content), gpu.sampler(map, content))
}
