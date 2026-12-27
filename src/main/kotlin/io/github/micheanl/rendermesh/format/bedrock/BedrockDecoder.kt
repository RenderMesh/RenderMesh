package io.github.micheanl.rendermesh.format.bedrock

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.ImportedScene
import io.github.micheanl.rendermesh.ffm.ResourceTable
import io.github.micheanl.rendermesh.format.attachChannels
import io.github.micheanl.rendermesh.format.attachRig
import io.github.micheanl.rendermesh.io.ModelDecoder
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MaterialVariants
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.IdentityHashMap

internal object BedrockDecoder : ModelDecoder {
    override val extensions = setOf("geo.json", "bedrock.json")
    private const val FORMAT = 14

    override fun decode(source: ModelInput, mesh: ModelBuilder) {
        val materials = ArrayList<Material>()
        val scene = ResourceTable(FORMAT).use { table ->
            val id = source.name.substringAfterLast('/').substringBeforeLast('.').removeSuffix(".geo").removeSuffix(".bedrock")
            table.include("", ByteBuffer.wrap(id.toByteArray()))
            resolve(table, source, mesh, materials)
            ImportedScene.open(FORMAT, source.data, table.data)
        }
        try {
            mesh.install(scene, materials.toTypedArray())
            scene.attachRig(mesh)
            scene.attachChannels(mesh)
        } catch (failure: Throwable) {
            scene.close()
            throw failure
        }
    }

    private fun resolve(table: ResourceTable, source: ModelInput, mesh: ModelBuilder, materials: MutableList<Material>) {
        val directory = source.resources as? BedrockDirectory
        val textures = TextureSets(source, mesh)
        val indices = IdentityHashMap<Material, Int>()
        val sprites = HashSet<Int>()
        var binding: BedrockIndex.Binding? = null
        fun material(name: String): Material {
            val path = directory?.texture(name, source.materialVariant, binding) ?: "$name.png"
            return textures.material(name, path)
        }
        do {
            var pending = false
            table.request(source.data, context = table.data) { kind, name ->
                when (kind) {
                    0 -> {
                        val layer = source.resource(name)
                        table.include(name, layer)
                        pending = true
                        return@request layer != null
                    }
                    1 -> source.resource(name)?.let { table.include(name, it) }
                    3, 4 -> {
                        binding = directory?.binding(kind == 4)
                        binding?.let { mesh.variants = MaterialVariants(it.textures.keys.toList(), source.materialVariant) }
                        val base = material(name)
                        indices[base] = 0
                        materials.add(base)
                    }
                    5 -> {
                        val layer = material(name)
                        val slot = indices.getOrPut(layer) { materials.size.also { materials.add(layer) } }
                        table.include("binding/$name", ByteBuffer.allocate(4).order(LITTLE_ENDIAN).putInt(slot).flip())
                        if (sprites.add(slot)) {
                            val image = requireNotNull(layer.baseColorMap) { "Missing sprite texture: $name" }.image
                            image.readPixels { table.sprite("sprite/$slot", image.width, image.height, it) }
                        }
                    }
                    else -> error("Invalid geometry resource")
                }
                true
            }
        } while (pending)
    }
}
