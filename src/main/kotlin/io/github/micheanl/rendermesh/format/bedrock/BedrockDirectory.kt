package io.github.micheanl.rendermesh.format.bedrock

import io.github.micheanl.rendermesh.io.ResourceResolver
import io.github.micheanl.rendermesh.io.local
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

internal class BedrockDirectory private constructor(
    private val index: BedrockIndex, private val file: Path, private val read: (Path) -> ByteBuffer,
) : ResourceResolver {
    private val root = index.root
    private val stem = file.fileName.toString().substringBeforeLast('.').removeSuffix(".geo").removeSuffix(".bedrock")
    private val name = stem.replace(VERSION, "").removePrefix("baby_").removeSuffix("_baby")
    private val names = listOf(stem, name).distinct()

    fun texture(id: String, variant: String?, binding: BedrockIndex.Binding?): String {
        fun image(path: String): String? {
            val base = path.removeSuffix(".png").removeSuffix(".tga")
            return when {
                root.local("$base.png") != null -> "$base.png"
                root.local("$base.tga") != null -> "$base.tga"
                root.local("$base.texture_set.json") != null -> "$base.png"
                else -> null
            }
        }
        require('/' !in id && '\\' !in id && ':' !in id)
        val main = id == stem
        if (variant == null && file.parent.local("$id.png") != null) return "$id.png"
        if (binding != null) {
            val key = if (main) variant ?: binding.primary else id
            binding.textures[key]?.let { image(it) }?.let { return it }
        }
        if (!main) return image("textures/items/$id") ?: "$id.png"
        for (candidate in names) {
            image("textures/entity/$candidate/$candidate")?.let { return it }
            image("textures/entity/$candidate")?.let { return it }
            image("textures/blocks/$candidate")?.let { return it }
            image("textures/items/$candidate")?.let { return it }
        }
        if (file.parent.fileName.toString() == "blocks" && '_' in name) {
            image("textures/blocks/${name.substringBeforeLast('_')}")?.let { return it }
        }
        return "$id.png"
    }

    override fun resolve(path: String): ByteBuffer? {
        if (path.startsWith("textures/")) {
            require(path.split('/').none { it == ".." } && (path.endsWith(".png") || path.endsWith(".tga") ||
                path.endsWith(".texture_set.json")))
            return root.local(path)?.let(read)
        }
        file.parent.local(path)?.let { return read(it) }
        if (path.startsWith("geometry.") && path.endsWith(".geo.json")) {
            val model = index.parent(path.removeSuffix(".geo.json")) ?: return null
            return root.local(model)?.let(read)
        }
        if (path == "$stem.animation.json") {
            return names.firstNotNullOfOrNull { root.local("animations/$it.animation.json") }?.let(read)
        }
        return null
    }

    fun binding(sprite: Boolean): BedrockIndex.Binding? {
        index.binding(file, names)?.let { return it }
        val folder = if (sprite) "items" else "entity"
        variants("textures/$folder/$name", name)?.let { return it }
        val identifier = index.identifier(file) ?: return null
        val keys = identifier.substringAfter("geometry.").split('.')
        if (!keys.all { it.matches(SEGMENT) }) return null
        for (i in 1 until keys.size) {
            variants("textures/models/${keys[i]}", keys[i - 1])?.let { return it }
        }
        return null
    }

    private fun variants(folder: String, qualifier: String): BedrockIndex.Binding? {
        val directory = root.resolve(folder)
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS) || !directory.toRealPath().startsWith(root)) return null
        val variants = sortedMapOf<String, String>()
        Files.list(directory).use { files ->
            files.filter { Files.isRegularFile(it, NOFOLLOW_LINKS) }.forEach { path ->
                val file = path.fileName.toString()
                if (!file.endsWith(".png")) return@forEach
                val base = file.removeSuffix(".png")
                val key = when {
                    base == qualifier -> "default"
                    base.endsWith("_$qualifier") -> base.removeSuffix("_$qualifier")
                    base.startsWith("${qualifier}_") -> base.removePrefix("${qualifier}_")
                    else -> return@forEach
                }
                variants[key] = "$folder/$base"
            }
        }
        if (variants.isEmpty()) return null
        return BedrockIndex.Binding(variants, if ("default" in variants) "default" else variants.firstKey())
    }

    class Cache {
        private var active: BedrockIndex? = null

        @Synchronized
        fun clear() {
            active = null
        }

        @Synchronized
        private fun index(root: Path): BedrockIndex =
            active?.takeIf { it.root == root } ?: BedrockIndex(root).also { active = it }

        fun open(file: Path, read: (Path) -> ByteBuffer): BedrockDirectory? {
            val name = file.fileName.toString()
            if (!name.endsWith(".json", true)) return null
            val models = generateSequence(file.parent) { it.parent }.firstOrNull { it.fileName?.toString() == "models" }
            val root = models?.parent ?: return null
            val geometry = name.endsWith(".geo.json", true) || name.endsWith(".bedrock.json", true)
            if (!geometry && !Files.isDirectory(root.resolve("entity")) && !Files.isDirectory(root.resolve("attachables"))) {
                return null
            }
            return BedrockDirectory(index(root), file, read)
        }
    }

    private companion object {
        val SEGMENT = Regex("[a-zA-Z0-9_-]+")
        val VERSION = Regex("[._]v[0-9].*$")
    }
}
