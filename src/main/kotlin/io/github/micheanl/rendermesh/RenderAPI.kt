package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.bootstrap.PackModels
import io.github.micheanl.rendermesh.format.bedrock.BedrockDirectory
import io.github.micheanl.rendermesh.format.block.BlockModelDecoder
import io.github.micheanl.rendermesh.format.block.ItemIndex
import io.github.micheanl.rendermesh.format.block.TextureBindings
import io.github.micheanl.rendermesh.format.builtInFormats
import io.github.micheanl.rendermesh.io.ModelDecodeException
import io.github.micheanl.rendermesh.io.ModelDecoder
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.io.ModelStreams
import io.github.micheanl.rendermesh.io.StreamResolver
import io.github.micheanl.rendermesh.io.readModelFile
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.scene.RenderScene
import java.nio.ByteBuffer
import java.nio.file.Path
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier

class RenderAPI(decoders: Iterable<ModelDecoder> = builtInFormats) {
    private val directories = BedrockDirectory.Cache()
    private val items = ItemIndex()
    private val formats = buildMap {
        for (decoder in decoders) {
            require(decoder.extensions.isNotEmpty()) { "Decoder has no extensions" }
            for (extension in decoder.extensions) {
                require(EXTENSION.matches(extension)) { "Invalid model extension: $extension" }
                require(put(extension, decoder) == null) { "Duplicate model extension: $extension" }
            }
        }
    }
    private val suffixes = formats.keys.sortedByDescending(String::length)
    val extensions: Set<String> get() = formats.keys

    fun extensionOf(name: String): String? = suffixes.firstOrNull { extension ->
        val dot = name.length - extension.length - 1
        dot >= 0 && name[dot] == '.' && name.endsWith(extension, ignoreCase = true)
    }

    @JvmOverloads
    fun load(path: Path, pbrFormat: PbrFormat? = null, materialVariant: String? = null): Model =
        readModelFile(path, pbrFormat, materialVariant, directories, items, ::decode)

    fun loadResource(id: String): Model =
        PackModels(Minecraft.getInstance().resourceManager, this).load(Identifier.parse(id))

    @JvmOverloads
    fun place(path: Path, x: Double, y: Double, z: Double, scene: RenderScene? = null): PlacedModel =
        placeModel(x, y, z, scene) { load(path) }

    @JvmOverloads
    fun placeResource(id: String, x: Double, y: Double, z: Double, scene: RenderScene? = null): PlacedModel =
        placeModel(x, y, z, scene) { loadResource(id) }

    fun invalidateResources() {
        directories.clear()
        items.clear()
    }

    @JvmOverloads
    fun loadBlock(path: Path, pbrFormat: PbrFormat? = null, bind: TextureBindings.() -> Unit): Model =
        readModelFile(path, pbrFormat, null, directories, items) { decodeBlock(it, bind) }

    fun decodeBlock(source: ModelInput, bind: TextureBindings.() -> Unit): Model {
        require(extensionOf(source.name) == "json") { "Expected a block or item model" }
        val bindings = TextureBindings().apply(bind)
        return decode(source, "json", BlockModelDecoder(bindings.values))
    }

    @JvmOverloads
    fun load(
        name: String, pbrFormat: PbrFormat? = null, materialVariant: String? = null, resources: StreamResolver,
    ): Model = ModelStreams(resources).use { streams ->
        val data = requireNotNull(streams.read(name)) { "Missing model: $name" }
        decode(ModelInput(name, data, pbrFormat, materialVariant, streams::read))
    }

    fun decode(name: String, bytes: ByteBuffer): Model = decode(ModelInput(name, bytes))

    fun decode(source: ModelInput): Model {
        val extension = extensionOf(source.name) ?: throw IllegalArgumentException("Unsupported model: ${source.name}")
        return decode(source, extension, formats.getValue(extension))
    }

    private fun decode(source: ModelInput, extension: String, decoder: ModelDecoder): Model {
        val input = source.fork()
        return try {
            RenderDSL.model {
                decoder.decode(input, this)
                require(input.materialVariant == null || variants.selected == input.materialVariant) {
                    "Unsupported material variant: ${input.materialVariant}"
                }
            }
        } catch (cause: Exception) {
            throw ModelDecodeException(input.name, extension, input.data.position(), cause)
        }
    }

    companion object {
        private val EXTENSION = Regex("[a-z0-9_+-]+(?:[.][a-z0-9_+-]+)*")

        @JvmStatic
        fun withDecoders(vararg additional: ModelDecoder) = RenderAPI(builtInFormats + additional)
    }
}
