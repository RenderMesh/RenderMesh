package io.github.micheanl.rendermesh.render

import com.mojang.renderpearl.api.textures.GpuSampler
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.compat.ShaderMaterial
import io.github.micheanl.rendermesh.render.texture.EmissiveBase
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.render.texture.PbrMapBaker
import io.github.micheanl.rendermesh.render.texture.PbrUvMesh
import io.github.micheanl.rendermesh.render.texture.TextureUploader
import io.github.micheanl.rendermesh.render.texture.TranslucentTexture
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
    get() = when (val source = surface) {
        is PbrSurface -> source
        is MToon -> source.shaderSurface
        else -> null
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
    private val entityCodes: ShortArray?,
) {
    private class Handle(private val view: GpuTextureView, private val state: GpuSampler) : TextureHandle {
        override fun textureView() = view
        override fun sampler() = state
    }

    private data class Key(
        val base: TextureMap?, val format: PbrFormat?, val normal: TextureMap?, val specular: TextureMap?,
        val diffuse: TextureMap?, val transmission: TextureMap?, val source: PbrSurface?, val mapped: Material?,
    )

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
            surface.transmission != null || surface.diffuseTransmission != null || surface.volume != null) return surface
        val spec = surface.specular
        if (spec.strengthMap != null || spec.colorMap != null) return surface
        val key = Factors(surface.metallic, surface.roughness, surface.normalScale, surface.occlusionStrength,
            surface.shaderFormat, spec.ior, spec.strength, spec.color.x(), spec.color.y(), spec.color.z())
        return factors.getOrPut(key) { surface }
    }

    private val entries = HashMap<Key, ModelTexture>()
    private val assigned = IdentityHashMap<GpuTextureView, Key>()
    private val loaders = ShaderLoaders.materialLoaders

    private val baked = entityCodes?.let { arrayOfNulls<PbrMapBaker.Maps>(256) }

    private fun maps(index: Int, material: Material, source: PbrSurface): PbrMapBaker.Maps {
        fun bake() = PbrMapBaker.bake(material, source, gpu, resources, uvMesh)
        val cache = baked ?: return bake()
        val smoothness = checkNotNull(entityCodes)[index].toUShort().toInt() ushr 8
        return cache[smoothness] ?: bake().also { cache[smoothness] = it }
    }

    operator fun get(index: Int, material: Material): ModelTexture {
        val surface = if (loaders.isEmpty() && !material.hasTransmission) null else material.surface
        val pbr = surface as? PackedPbr
        val source = if (surface == null) null else material.shaderSurface
        val mapped = material.takeIf { it.hasTransmission || source != null && it.secondaryUv != null }
        val key = Key(material.baseColorMap, pbr?.format ?: source?.shaderFormat, pbr?.normal, pbr?.specular,
            pbr?.diffuseTransmission, pbr?.transmission, canonical(source), mapped)
        return entries.getOrPut(key) {
            if (loaders.isEmpty() && material.hasTransmission) {
                val base = GpuResources().use { temporary ->
                    val inputs = GpuTextures(temporary)
                    val filter = if (source is MetallicRoughness) PbrMapBaker.transmission(material, source, inputs, temporary, uvMesh)
                        else inputs.view(checkNotNull(key.transmission))
                    TranslucentTexture.bake(material, filter, inputs, resources)
                }
                return@getOrPut resources.track(ModelTexture(Handle(base, gpu.sampler(key.base ?: pbr?.primaryMap))))
            }
            val lab = key.format == PbrFormat.LAB_PBR
            val maps = source?.let { maps(index, material, it) }
            val normalType = if (lab) Content.LAB_NORMAL else Content.NORMAL
            val specularType = if (lab) Content.LAB_SPECULAR else Content.LINEAR
            val normal = maps?.normal?.let { Handle(it, gpu.sampler(key.base, normalType)) }
                ?: key.normal?.let { handle(it, normalType) }
            val specular = maps?.specular?.let { Handle(it, gpu.sampler(key.base, specularType)) }
                ?: key.specular?.let { handle(it, specularType) }
            val diffuse = maps?.diffuseTransmission?.let { Handle(it, gpu.sampler(key.base)) }
                ?: key.diffuse?.let { handle(it, Content.COLOR) }
            val transmission = maps?.transmission?.let { Handle(it, gpu.sampler(key.base)) }
                ?: key.transmission?.let { handle(it, Content.COLOR) }
            val gloss = maps?.specularGlossiness?.let { Handle(it, gpu.sampler(key.base, Content.SRGB)) }
            val emission = maps?.emission?.let { Handle(it, gpu.sampler(key.base, Content.SRGB)) }
            val base = if (transmission != null) {
                TranslucentTexture.bake(material, transmission.textureView(), gpu, resources)
            } else if (emission != null) gpu.view(key.base) else {
                val view = gpu.view(key.base)
                val previous = assigned.putIfAbsent(view, key)
                if (previous == null || previous.format == null && key.format == null) view
                    else TextureUploader.duplicate(view, resources)
            }
            val original = Handle(base, gpu.sampler(key.base ?: pbr?.primaryMap))
            val albedo = if (emission == null) original else Handle(EmissiveBase.bake(original, emission, resources), original.sampler())
            val texture = resources.track(ModelTexture(albedo))
            if (normal != null || specular != null || diffuse != null || transmission != null || gloss != null || emission != null) {
                val binding = ShaderMaterial(texture, normal, specular, checkNotNull(key.format), diffuse, transmission, gloss,
                    emission, original.takeIf { emission != null })
                for (loader in loaders) loader.registerMaterial(binding)?.let(resources::track)
            }
            texture
        }
    }

    private fun handle(map: TextureMap, content: Content) = Handle(gpu.view(map, content), gpu.sampler(map, content))
}
