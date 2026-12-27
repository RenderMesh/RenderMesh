package io.github.micheanl.rendermesh.format.bedrock

import io.github.micheanl.rendermesh.ffm.ResourceTable
import io.github.micheanl.rendermesh.ffm.text
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal class BedrockIndex(val root: Path) {
    class Binding(val textures: Map<String, String>, val primary: String)

    private val files = HashMap<String, String>()
    private val identifiers = HashMap<Path, String>()
    private val geometry = HashMap<String, Binding>()
    private val entities = HashMap<String, Binding>()

    init {
        read("models") { file, data ->
            repeat(data.int) {
                val id = data.text()
                identifiers.putIfAbsent(file, id)
                files.putIfAbsent(id, root.relativize(file).joinToString("/"))
            }
        }
        read("entity", ::register)
        read("attachables", ::register)
    }

    fun parent(id: String): String? = files[id]

    fun identifier(file: Path): String? = identifiers[file]

    fun binding(file: Path, names: List<String>): Binding? =
        geometry[identifiers[file]] ?: names.firstNotNullOfOrNull(entities::get)

    private fun register(file: Path, data: ByteBuffer) {
        repeat(data.int) { data.text() }
        val count = data.int
        if (count == 0) return
        val textures = buildMap(count) { repeat(count) { put(data.text(), data.text()) } }
        val stem = file.fileName.toString().removeSuffix(".json").removeSuffix(".entity")
        entities.putIfAbsent(stem, Binding(textures, data.text()))
        while (data.hasRemaining()) geometry.putIfAbsent(data.text(), Binding(textures, data.text()))
    }

    private fun read(folder: String, visit: (Path, ByteBuffer) -> Unit) {
        val directory = root.resolve(folder)
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return
        Files.walk(directory).use { entries ->
            entries.filter { it.fileName.toString().endsWith(".json") && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .sorted().forEach { file ->
                    try {
                        ResourceTable.geometry(ByteBuffer.wrap(Files.readAllBytes(file))) { visit(file, it) }
                    } catch (_: IllegalArgumentException) {
                        return@forEach
                    } catch (_: IOException) {
                        return@forEach
                    }
                }
        }
    }
}
