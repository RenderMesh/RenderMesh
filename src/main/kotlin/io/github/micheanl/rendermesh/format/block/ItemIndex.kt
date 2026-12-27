package io.github.micheanl.rendermesh.format.block

import io.github.micheanl.rendermesh.ffm.ResourceTable
import io.github.micheanl.rendermesh.ffm.text
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import org.joml.Matrix4f

internal class ItemIndex {
    private val cache = ConcurrentHashMap<Path, Map<String, List<SpecialRenderer>>>()

    fun clear() = cache.clear()

    fun lookup(root: Path, model: String): List<SpecialRenderer> {
        val owner = model.substringBefore(':')
        val id = model.substringAfter(':').removePrefix("models/").removeSuffix(".json")
        return cache.computeIfAbsent(root) { index(it, owner) }["$owner:$id"].orEmpty()
    }

    private fun index(root: Path, owner: String): Map<String, List<SpecialRenderer>> {
        val items = root.resolve("items")
        if (!Files.isDirectory(items, NOFOLLOW_LINKS)) return emptyMap()
        val index = linkedMapOf<String, MutableList<SpecialRenderer>>()
        Files.walk(items).use { paths ->
            paths.filter { it.fileName.toString().endsWith(".json") && Files.isRegularFile(it, NOFOLLOW_LINKS) }
                .sorted().forEach { path ->
                    val item = "$owner:${items.relativize(path).joinToString("/").removeSuffix(".json")}"
                    val records = read(path, item)
                    for ((base, renderer) in records) index.getOrPut(base) { mutableListOf() }.add(renderer)
                }
        }
        return index.mapValues { java.util.List.copyOf(it.value) }
    }

    private fun read(path: Path, item: String): List<Pair<String, SpecialRenderer>> {
        try {
            if (Files.size(path) !in 1..8L * 1024 * 1024) return emptyList()
            return ResourceTable.items(ByteBuffer.wrap(Files.readAllBytes(path))) { data ->
                buildList {
                    while (data.hasRemaining()) {
                        val base = data.text()
                        val type = data.text()
                        val parameters = data.parameters()
                        val transform = Matrix4f(data)
                        data.position(data.position() + 64)
                        val conditions = List(data.int) {
                            val property = data.text()
                            val options = data.parameters()
                            val inverted = data.int != 0
                            val values = buildSet { repeat(data.int) { add(data.text()) } }
                            ItemCondition(property, options, values, inverted)
                        }
                        add(base to SpecialRenderer(item, type, parameters, conditions, transform))
                    }
                }
            }
        } catch (_: IOException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
    }

    private fun ByteBuffer.parameters(): Map<String, String> = buildMap {
        repeat(int) { put(text(), text()) }
    }
}
