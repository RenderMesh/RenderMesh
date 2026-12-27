package io.github.micheanl.rendermesh.format.bedrock

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.Decoding
import io.github.micheanl.rendermesh.ffm.ResourceTable
import io.github.micheanl.rendermesh.ffm.text
import io.github.micheanl.rendermesh.format.TextureLibrary
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.RoughnessMetallicChannels
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureSampler
import java.lang.foreign.Arena
import java.nio.ByteBuffer

internal class TextureSets(private val source: ModelInput, private val mesh: ModelBuilder) {
    private val images = TextureLibrary(source, mesh)
    private val materials = HashMap<String, Material>()

    fun material(name: String, path: String): Material = materials.getOrPut(path) {
        val stem = path.substringBeforeLast('.')
        val data = source.resource("$stem.texture_set.json")
        val directory = path.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        var color: TextureImage? = null
        var properties: TextureImage? = null
        var normals: TextureImage? = null
        var mers = false
        if (data != null) ResourceTable.textureSet(data) { layers ->
            if (!layers.hasRemaining()) return@textureSet
            val flags = layers.int
            mers = flags and 1 != 0
            color = image(directory, layers)
            properties = image(directory, layers)
            normals = image(directory, layers)?.let { if (flags and 2 != 0) fromHeight(it) else it }
        }
        val base = color ?: images[path]
        val surface = if (properties == null && normals == null) {
            base?.let { images.packed(path, TextureSampler.PIXEL) }
        } else {
            val subsurface = mers && properties?.let { Decoding.channels(it.bytes) == 4 } == true
            MetallicRoughness(
                metallic = if (properties == null) 0f else 1f, properties = properties.map(), normal = normals.map(),
                shaderFormat = source.pbrFormat ?: PbrFormat.LAB_PBR,
                propertyChannels = if (subsurface) RoughnessMetallicChannels.MERS else RoughnessMetallicChannels.MER,
            )
        }
        Material(name, baseColorMap = base.map(), surface = surface, cutoff = 0.1f,
            alphaMode = if (base == null) AlphaMode.OPAQUE else AlphaMode.MASK)
    }

    private fun TextureImage?.map() = this?.let { TextureMap(it, TextureSampler.PIXEL) }

    private fun image(directory: String, layers: ByteBuffer): TextureImage? = when (layers.int) {
        0 -> null
        1 -> {
            val text = layers.text()
            val path = if (text.startsWith("textures/")) text else directory + text
            if (path.endsWith(".png") || path.endsWith(".tga")) images[path] else images["$path.png"] ?: images["$path.tga"]
        }
        2 -> Arena.ofConfined().use { arena ->
            val rgba = layers.slice(layers.position(), 4)
            layers.position(layers.position() + 4)
            mesh.texture(Decoding.layer(arena, rgba, 1, 1, false))
        }
        else -> error("Invalid texture layer")
    }

    private fun fromHeight(height: TextureImage): TextureImage = Arena.ofConfined().use { arena ->
        height.readPixels { pixels ->
            mesh.texture(Decoding.layer(arena, pixels, height.width, height.height, true))
        }
    }
}
