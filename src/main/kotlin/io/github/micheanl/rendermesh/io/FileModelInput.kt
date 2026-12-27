package io.github.micheanl.rendermesh.io

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.format.bedrock.BedrockDirectory
import io.github.micheanl.rendermesh.format.block.BlockResources
import io.github.micheanl.rendermesh.format.block.ItemIndex
import io.github.micheanl.rendermesh.material.PbrFormat
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

private class ModelDirectory(
    val directory: Path, private val assets: AssetDirectory?, private val items: ItemIndex, private val files: Arena,
) : BlockResources {
    private val names = HashMap<Path, Lazy<Map<String, String?>>>()

    override fun resolve(path: String): ByteBuffer? {
        val dependency = if (assets != null && ':' in path) assets.resolve(path) else directory.local(path)
        return dependency?.let { files.map(it) }
    }

    override fun specialRenderers(model: String) = assets?.let { items.lookup(it.root, model) }.orEmpty()

    fun match(reference: String): String? {
        val relative = directory.fileSystem.getPath(reference)
        val requested = directory.resolve(relative).normalize()
        if (relative.isAbsolute || requested == directory || !requested.startsWith(directory)) return null
        val parent = requested.parent
        val name = requested.fileName.toString()
        val index = names[parent]
        val found = if (index != null) index.value[name] else {
            if (!Files.isDirectory(parent) || !Files.isReadable(parent) || !parent.toRealPath().startsWith(directory)) return null
            val entries = Files.newDirectoryStream(parent).use { stream -> stream.map { it.fileName.toString() } }
            names[parent] = lazy(LazyThreadSafetyMode.NONE) {
                val byName = sortedMapOf<String, String?>(String.CASE_INSENSITIVE_ORDER)
                for (entry in entries) byName[entry] = if (entry in byName) null else entry
                byName
            }
            entries.singleOrNull { it.equals(name, ignoreCase = true) }
        } ?: return null
        val match = parent.resolve(found)
        if (match == requested || !Files.isRegularFile(match, LinkOption.NOFOLLOW_LINKS)) return null
        return directory.relativize(match).joinToString("/")
    }
}

internal fun ModelInput.relativeResource(path: Path): String {
    val root = (resources as? ModelDirectory)?.directory
    val relative = if (root == null) path.normalize() else root.relativize(root.resolve(path).normalize())
    require(!path.isAbsolute && !relative.startsWith("..") && relative.toString().isNotEmpty()) {
        "Model dependency outside its directory: $path"
    }
    return relative.joinToString("/")
}

internal fun ModelInput.matchLocalFilename(reference: String) = (resources as? ModelDirectory)?.match(reference)

internal fun readModelFile(
    path: Path, pbrFormat: PbrFormat?, materialVariant: String?, directories: BedrockDirectory.Cache,
    items: ItemIndex, decode: (ModelInput) -> Model,
): Model = Arena.ofConfined().use { files ->
    val file = path.toRealPath()
    val root = requireNotNull(file.parent) { "Expected model file: $path" }
    val bedrock = directories.open(file) { files.map(it) }
    if (bedrock != null) {
        return@use decode(ModelInput(path.fileName.toString(), files.map(file), pbrFormat, materialVariant, bedrock))
    }
    val assets = AssetDirectory.find(file)
    val name = assets?.id(file) ?: path.fileName.toString()
    val resources = ModelDirectory(root, assets, items, files)
    decode(ModelInput(name, files.map(file), pbrFormat, materialVariant, resources))
}

private class AssetDirectory(val root: Path, private val namespace: String, private val shared: Boolean) {
    fun id(file: Path) = "$namespace:${root.relativize(file).joinToString("/")}"

    fun resolve(reference: String): Path? {
        val owner = reference.substringBefore(':')
        val path = reference.substringAfter(':')
        require(owner.matches(NAMESPACE) && owner != "." && owner != "..") { "Invalid namespace: $owner" }
        require(path.split('/').all { it.isNotEmpty() && it != "." && it != ".." && ':' !in it })
        val valid = when (path.substringBefore('/')) {
            "models", "atlases" -> path.endsWith(".json")
            "textures" -> path.endsWith(".png")
            else -> false
        }
        require(valid) { "Invalid model asset: $reference" }
        return when {
            shared -> root.parent.local("$owner/$path")
            owner == namespace || owner == "minecraft" -> root.local(path)
            else -> null
        }
    }

    companion object {
        private val NAMESPACE = Regex("[a-z0-9_.-]+")

        fun find(file: Path): AssetDirectory? {
            val name = file.fileName.toString()
            if (!name.endsWith(".json", true) || name.endsWith(".geo.json", true) || name.endsWith(".bedrock.json", true)) {
                return null
            }
            val models = generateSequence(file.parent) { it.parent }.firstOrNull { it.fileName?.toString() == "models" }
            val root = models?.parent ?: return null
            val owner = root.fileName?.toString() ?: return null
            val shared = root.parent?.fileName?.toString() == "assets"
            if (!owner.matches(NAMESPACE) || !shared && !Files.isDirectory(root.resolve("textures"))) return null
            return AssetDirectory(root, owner, shared)
        }
    }
}

internal fun Path.local(reference: String): Path? {
    val relative = fileSystem.getPath(reference)
    val dependency = resolve(relative).normalize()
    require(!relative.isAbsolute && dependency.startsWith(this)) { "Model dependency outside its directory: $reference" }
    if (!Files.isRegularFile(dependency)) return null
    val real = dependency.toRealPath()
    require(real.startsWith(this)) { "External symbolic link: $reference" }
    return real
}

private fun Arena.map(path: Path): ByteBuffer = FileChannel.open(path).use { channel ->
    val size = channel.size()
    require(size in 1..Int.MAX_VALUE.toLong()) { "Invalid file size: $path" }
    channel.map(FileChannel.MapMode.READ_ONLY, 0, size, this).asByteBuffer()
}
