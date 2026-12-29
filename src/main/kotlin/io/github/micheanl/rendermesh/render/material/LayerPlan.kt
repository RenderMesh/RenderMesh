package io.github.micheanl.rendermesh.render.material

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.render.texture.TextureArray
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.IntBuffer
import java.util.BitSet
import java.util.IdentityHashMap

internal class LayerPlan private constructor(
    val maps: List<TextureMap>, val factors: ByteBuffer, val ranges: LayerRanges,
) {
    fun entityCodes(parts: List<MeshPart>, bake: (FloatArray) -> ByteArray?): ShortArray? {
        val metallic = (parts.first().material.surface as MetallicRoughness).metallic
        val smoothness = FloatArray(parts.size) { i ->
            val pbr = parts[i].material.surface as MetallicRoughness
            if (pbr.metallic != metallic) return null
            1f - pbr.roughness
        }
        val baked = bake(smoothness) ?: return null
        val layers = IdentityHashMap<TextureImage, Int>()
        for (i in maps.indices) layers[maps[i].image] = i
        return ShortArray(parts.size) { i ->
            val value = baked[i].toInt() and 255
            if (kotlin.math.abs(smoothness[i] * 255f - value) > 1f) return null
            val layer = layers.getValue(checkNotNull(parts[i].material.baseColorMap).image)
            (layer or (value shl 8)).toShort()
        }
    }

    companion object {
        private const val STRIDE = 3 * Float.SIZE_BYTES
        private const val MAX_BYTES = 64L * 1024 * 1024

        fun create(model: Model, arena: Arena, minDraws: Int = 1): LayerPlan? {
            val mesh = model.mesh
            if (!mesh.trianglesOnly) return null
            val parts = model.parts
            if (parts.size < minDraws) return null
            val first = parts.firstOrNull()?.material ?: return null
            val reference = first.surface as? MetallicRoughness ?: return null
            val base = first.baseColorMap ?: return null
            if (base.image.width <= 0 || base.image.height <= 0) return null
            val bytes = mesh.vertexCount.toLong() * STRIDE
            val rangeWidth = if (mesh.sequentialIndices) 2 else 3
            var draws = 0
            var previous: Material? = null
            val layerBytes = base.image.pixelBytes * if (base.sampler.mipFilter == null) 1L else 2L
            val maps = ArrayList<TextureMap>()
            val layers = IdentityHashMap<TextureImage, Int>()
            for (part in parts) {
                val material = part.material
                val map = material.baseColorMap ?: return null
                val surface = material.surface as? MetallicRoughness ?: return null
                if (material.alphaMode != AlphaMode.OPAQUE || material.unlit || material.emissionMap != null ||
                    material.color != first.color || material.linearColor != first.linearColor ||
                    material.doubleSided != first.doubleSided || material.cutoff != first.cutoff ||
                    map.uvSet != base.uvSet || map.sampler != base.sampler || map.transform != base.transform ||
                    map.image.width != base.image.width || map.image.height != base.image.height ||
                    !surface.compatible(reference)) return null
                if (material !== previous) {
                    previous = material
                    draws++
                }
                if (layers.putIfAbsent(map.image, maps.size) == null) {
                    if (maps.size >= TextureArray.MAX_LAYERS || bytes + (maps.size + 1) * layerBytes > MAX_BYTES) return null
                    maps.add(map)
                }
            }
            val rangeBytes = draws.toLong() * rangeWidth * Int.SIZE_BYTES
            if (draws < minDraws || bytes + maps.size * layerBytes + rangeBytes > MAX_BYTES) return null
            val ranges = ByteBuffer.allocateDirect(rangeBytes.toInt()).order(LITTLE_ENDIAN).asIntBuffer()
            val data = arena.allocate(bytes, 4).asByteBuffer().order(LITTLE_ENDIAN)
            val assigned = BitSet(mesh.vertexCount)
            previous = null
            for (part in parts) {
                if (part.material === previous) {
                    val count = ranges.position() - rangeWidth + 1
                    ranges.put(count, ranges[count] + part.indexCount)
                } else {
                    ranges.put(part.firstIndex).put(part.indexCount)
                    if (!mesh.sequentialIndices) ranges.put(0)
                    previous = part.material
                }
                val surface = part.material.surface as MetallicRoughness
                val layer = layers.getValue(checkNotNull(part.material.baseColorMap).image).toFloat()
                for (i in part.firstIndex until part.firstIndex + part.indexCount) {
                    val vertex = mesh.indexAt(i)
                    val offset = vertex * STRIDE
                    if (assigned[vertex]) {
                        if (data.getInt(offset) != surface.metallic.toRawBits() ||
                            data.getInt(offset + 4) != surface.roughness.toRawBits() || data.getFloat(offset + 8) != layer) return null
                    } else {
                        assigned.set(vertex)
                        data.putFloat(offset, surface.metallic).putFloat(offset + 4, surface.roughness).putFloat(offset + 8, layer)
                    }
                }
            }
            return LayerPlan(maps, data, LayerRanges(ranges.flip(), !mesh.sequentialIndices))
        }

        private fun MetallicRoughness.compatible(other: MetallicRoughness) =
            properties == null && metallicMap == null && roughnessMap == null && normal == null && occlusion == null &&
                emission == null && emissive.x() == 0f && emissive.y() == 0f && emissive.z() == 0f &&
                clearcoat == null && anisotropy == null && sheen == null && iridescence == null &&
                retroreflection == null && scatter == null && bentNormal == null &&
                diffuseTransmission == null && transmission == null && volume == null &&
                normalScale == other.normalScale && occlusionStrength == other.occlusionStrength &&
                shaderFormat == other.shaderFormat && propertyChannels == other.propertyChannels &&
                specular.strengthMap == null && specular.colorMap == null && specular.ior == other.specular.ior &&
                specular.color == other.specular.color && specular.strength == other.specular.strength
    }
}

internal class LayerRanges(val data: IntBuffer, val indexed: Boolean) {
    val stride = if (indexed) 3 else 2
    val indirectBytes = (stride + 2) * Int.SIZE_BYTES
    val count = data.limit() / stride

    inline fun chunks(limit: Int, submit: (Int, Int) -> Unit) {
        require(limit > 0)
        var start = 0
        while (start < count) {
            val size = minOf(limit, count - start)
            submit(start, size)
            start += size
        }
    }

    fun indirect(arena: Arena, instances: Int, base: Int): ByteBuffer {
        val result = arena.allocate(count.toLong() * indirectBytes, 4).asByteBuffer().order(LITTLE_ENDIAN)
        for (offset in 0 until data.limit() step stride) {
            result.putInt(data[offset + 1]).putInt(instances).putInt(data[offset])
            if (indexed) result.putInt(0)
            result.putInt(base)
        }
        return result.flip()
    }
}
