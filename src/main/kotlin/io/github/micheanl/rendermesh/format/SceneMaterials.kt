package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.ImportedScene
import io.github.micheanl.rendermesh.ffm.TextureBatch
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Clearcoat
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.Specular
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureSampler
import io.github.micheanl.rendermesh.material.TextureTransform
import io.github.micheanl.rendermesh.material.ToonSurface
import java.nio.ByteBuffer
import org.joml.Vector3f

internal class SceneMaterials(
    private val scene: ImportedScene, private val library: TextureLibrary, private val format: PbrFormat?, mesh: ModelBuilder,
) {
    private class Binding(val path: String, val map: TextureMap?, val fallback: Boolean)
    private val textures = scene.textures.let { data ->
        val images = mesh.importedTextures(scene)
        Array(data.remaining() / TextureBatch.MAP_STRIDE) {
            val path = scene.string(data)
            val source = data.int
            val sampler = sampler(data.int)
            val uv = data.int
            val transform = TextureTransform(data.float, data.float, data.float, data.float, data.float)
            val start = data.int
            data.position(data.position() + Int.SIZE_BYTES)
            val sprite = if (source == 3) library.sprite(path) else null
            val image = when (source) {
                0 -> library[path]
                1 -> library.external(path)?.second
                2 -> images.getValue(start)
                3 -> sprite?.second
                else -> error("Invalid texture source")
            }
            Binding(sprite?.first ?: path, image?.let { TextureMap(it, sampler, transform, uv) }, source != 3)
        }
    }

    private fun sampler(packed: Int): TextureSampler {
        if (packed == 0) return TextureSampler.DEFAULT
        if (packed == 1) return TextureSampler.CLAMP
        val wrap = TextureSampler.Wrap.entries
        val filter = TextureSampler.Filter.entries
        return TextureSampler(wrap[packed and 3], wrap[packed ushr 2 and 3], filter[packed ushr 4 and 1],
            filter[packed ushr 5 and 1], filter.getOrNull((packed ushr 6 and 3) - 1))
    }

    private val layers = scene.layers?.let { LayerTable(it, format ?: PbrFormat.LAB_PBR) { id -> textures.getOrNull(id - 1)?.map } }
    private val surfaces = scene.surfaces
    private val toon = scene.toon

    fun read(): Array<Material> {
        val data = scene.materials
        return Array(data.remaining() / 32) {
            val color = data.int
            val requested = AlphaMode.entries[data.int]
            val name = scene.string(data)
            val binding = textures.getOrNull(data.int - 1)
            val flags = data.int
            val surface = data.int
            val cutoff = data.float
            val unlit = flags and 1 != 0
            val toonShading = flags and 4 != 0
            val doubleSided = flags and 8 == 0
            val alpha = if (toonShading && requested == AlphaMode.MASK && binding?.map == null) AlphaMode.OPAQUE else requested
            val packed = if (flags and 2 != 0 && binding != null && (binding.map != null || binding.fallback)) {
                val map = binding.map
                library.packed(binding.path, map?.sampler ?: TextureSampler.DEFAULT, map?.transform ?: TextureTransform.IDENTITY)
            } else null
            if (name.isEmpty() && color == -1 && alpha == AlphaMode.OPAQUE && binding == null && surface == 0 && flags == 0) {
                Material.DEFAULT
            } else {
                val linear = if (flags and 256 != 0) checkNotNull(layers).color(surface) else null
                val finish = when {
                    toonShading -> toon(surface)
                    flags and 112 != 0 -> checkNotNull(layers).read(flags, surface + if (linear == null) 0 else 4)
                    linear != null -> null
                    else -> packed ?: surface(surface)
                }
                Material(name, color, binding?.map, alpha, cutoff, unlit, doubleSided, finish, linearColor = linear)
            }
        }
    }

    private fun ByteBuffer.vector() = Vector3f(float, float, float)
    private fun ByteBuffer.map() = textures.getOrNull(int - 1)?.map

    private fun toon(index: Int): ToonSurface {
        val data = toon.position((index - 1) * 40)
        return ToonSurface(data.vector(), data.float, data.vector(), data.map(), data.map(), ToonSurface.SphereMode.entries[data.int])
    }

    private fun surface(index: Int): MetallicRoughness? {
        if (index == 0) return null
        val data = surfaces.position((index - 1) * 68)
        val metallic = data.float
        val roughness = data.float
        val normalScale = data.float
        val emission = data.vector()
        val ior = data.float
        val specular = data.vector()
        val coat = data.float
        val finish = data.float
        val normalMap = data.map()
        val metallicMap = data.map()
        val roughnessMap = data.map()
        val specularMap = data.map()
        val emissionMap = data.map()
        return MetallicRoughness(
            metallic, roughness, normal = normalMap, normalScale = normalScale, emissive = emission, emission = emissionMap,
            specular = Specular(ior, color = specular, colorMap = specularMap),
            clearcoat = if (coat > 0f) Clearcoat(coat, finish) else null, shaderFormat = format ?: PbrFormat.LAB_PBR,
            metallicMap = metallicMap, roughnessMap = roughnessMap,
        )
    }
}
