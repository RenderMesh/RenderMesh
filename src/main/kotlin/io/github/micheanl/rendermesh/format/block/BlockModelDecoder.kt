package io.github.micheanl.rendermesh.format.block

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.ImportedScene
import io.github.micheanl.rendermesh.ffm.ResourceTable
import io.github.micheanl.rendermesh.format.SceneMaterials
import io.github.micheanl.rendermesh.format.TextureLibrary
import io.github.micheanl.rendermesh.format.attachDisplay
import io.github.micheanl.rendermesh.format.bedrock.BedrockDecoder
import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.io.ModelDecoder
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.material.Material
import java.nio.ByteBuffer

internal class BlockModelDecoder(private val bindings: Map<String, SpriteReference> = emptyMap()) : ModelDecoder {
    override val extensions = setOf("json")

    override fun decode(source: ModelInput, mesh: ModelBuilder) {
        val images = TextureLibrary(source, mesh)
        val scene = resolve(source, images) ?: run {
            require(bindings.isEmpty()) { "Block texture bindings require a block or item model" }
            return BedrockDecoder.decode(source, mesh)
        }
        try {
            val materials = SceneMaterials(scene, images, source.pbrFormat, mesh).read()
            mesh.install(scene, materials)
            val data = scene.document
            val displays = data.int
            scene.attachDisplay(mesh, data, displays)
            mesh.document = scene.definition(source, materials, data)
            val issues = scene.issues
            while (issues.hasRemaining()) mesh.report(ImportIssue.Kind.entries[issues.int], scene.string(issues))
        } catch (failure: Throwable) {
            scene.close()
            throw failure
        }
    }

    private fun resolve(source: ModelInput, images: TextureLibrary): ImportedScene? = ResourceTable(FORMAT).use { table ->
        val visited = hashSetOf<String>()
        var generated = false
        var bedrock = false
        var file = source.data
        while (true) {
            var next: ByteBuffer? = null
            table.request(file, source.name) { kind, name ->
                when (kind) {
                    0 -> {
                        val parent = source.resource(name) ?: return@request false
                        require(visited.add(name) && visited.size < 128) { "Invalid model hierarchy" }
                        table.include(name, parent)
                        next = parent
                    }
                    3 -> bedrock = true
                    4 -> generated = true
                    else -> error("Invalid block resource")
                }
                true
            }
            if (bedrock) return null
            file = next ?: break
        }
        NativeBuffer().use { config ->
            fun write(value: String) {
                val bytes = value.toByteArray()
                config.reserve(4 + bytes.size).putInt(bytes.size).put(bytes)
            }
            config.reserve(4).putInt(if (':' in source.name) 1 else 0)
            for ((slot, texture) in bindings) {
                write(slot)
                write(texture.sprite)
                config.reserve(4).putInt(if (texture.forceTranslucent) 1 else 0)
            }
            table.include("", config.readOnly())
        }
        if (generated) table.request(source.data, stage = 1, context = table.data) { _, key ->
            if (!visited.add(key)) return@request true
            val image = images.sprite(key)?.second ?: return@request false
            image.readPixels { table.sprite(key, image.width, image.height, it) }
            true
        }
        ImportedScene.open(FORMAT, source.data, table.data)
    }

    private companion object {
        const val FORMAT = 12
    }
}

private fun ImportedScene.definition(
    source: ModelInput, materials: Array<Material>, data: ByteBuffer,
): BlockDefinition {
    val kind = BlockDefinition.Kind.entries[data.int]
    val ambient = data.int != 0
    val light = BlockDefinition.GuiLight.entries[data.int]
    val particle = materials.getOrNull(data.int - 1)
    val builtin = string(data).ifEmpty { null }
    val parents = List(data.int) { string(data) }
    fun references(): Map<String, SpriteReference> {
        val count = data.int
        return buildMap(count) { repeat(count) { put(string(data), SpriteReference(string(data), data.int != 0)) } }
    }
    val textures = references()
    val resolved = references()
    val slots = buildSet { repeat(data.int) { add(string(data)) } }
    val special = (source.resources as? BlockResources)?.specialRenderers(source.name).orEmpty()
    return BlockDefinition(kind, java.util.List.copyOf(parents), textures, resolved, slots, particle, ambient, light,
        builtin, java.util.List.copyOf(special))
}
