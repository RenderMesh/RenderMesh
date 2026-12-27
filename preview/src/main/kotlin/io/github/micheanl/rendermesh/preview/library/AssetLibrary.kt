package io.github.micheanl.rendermesh.preview.library

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.RenderDSL.material
import io.github.micheanl.rendermesh.RenderDSL.model
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureSampler
import io.github.micheanl.rendermesh.preview.material.*
import io.github.micheanl.rendermesh.preview.scene.Appearance
import io.github.micheanl.rendermesh.preview.ui.tr
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import kotlin.io.path.invariantSeparatorsPathString

internal enum class AssetKind { MODEL, IMAGE, FILE }

internal data class AssetFile(val path: String, val kind: AssetKind, val size: Long, val modified: Long) {
    val name = path.substringAfterLast('/')
}

internal fun String.reference() = replaceFirst('/', ':')

internal fun modelDirectory(gameDirectory: Path, workspace: Path?): Path {
    val game = gameDirectory.toAbsolutePath().normalize()
    val run = generateSequence(game) { it.parent }.firstOrNull { it.endsWith("out/run") }
    val local = run?.parent?.parent ?: game.parent?.parent?.parent
    val projects = listOfNotNull(workspace, local).distinct()
    val current = "preview/library/models"
    for (location in listOf(current, "preview/models")) for (project in projects) {
        val path = project.resolve(location)
        if (Files.isDirectory(path)) return path
    }
    return workspace?.resolve(current) ?: game.resolve("models")
}

internal class AssetLibrary(directory: Path) : AutoCloseable {
    private val loader = RenderAPI()
    val root: Path = Files.createDirectories(directory).toRealPath()
    private val pool = Executors.newFixedThreadPool(2, Thread.ofPlatform().daemon().name("rendermesh-preview-", 1).factory())
    private val images = setOf("png", "jpg", "jpeg", "bmp", "tga", "mtl", "sph", "spa", "gif", "webp", "ktx2", "dds")
    private val ignored = setOf("model-index.json", "metadata.json", "manifest.json", "texture_set.json")
    var inventory = scan()
        private set

    val available get() = if (inventory.isCompletedExceptionally) emptyList() else inventory.getNow(emptyList())

    fun modelPath(text: String): String {
        require(inventory.isDone) { tr("assetbrowser.reading") }
        require(!inventory.isCompletedExceptionally) { tr("assetbrowser.cannot_read_folder") }
        val paths = inventory.getNow(emptyList()).filter { it.kind == AssetKind.MODEL }
        val path = text.replace('\\', '/')
        val match = paths.firstOrNull { it.path == path } ?: run {
            val choices = paths.filter { it.name.equals(path, true) || it.path.reference().equals(path, true) }
            require(choices.size <= 1) { tr("console.ambiguous", text) }
            requireNotNull(choices.singleOrNull()) { tr("console.missing", text) }
        }
        require(Files.size(file(match.path)) > 0) { tr("assetlibrary.invalid_file_size", match.path) }
        return match.path
    }

    fun refresh(reload: Boolean = false) {
        if (reload) loader.invalidateResources()
        if (inventory.isDone) inventory = scan()
    }

    fun <T> background(action: () -> T): CompletableFuture<T> = CompletableFuture.supplyAsync(action, pool)

    private fun scan() = background {
        Files.walk(root).use { walk ->
            walk.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && !it.fileName.toString().startsWith('.') }
                .map { path ->
                    val name = root.relativize(path).invariantSeparatorsPathString
                    val info = Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    AssetFile(name, type(name), info.size(), info.lastModifiedTime().toMillis())
                }
                .sorted(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path })
                .toList()
        }
    }

    fun type(path: String): AssetKind {
        val name = path.substringAfterLast('/').lowercase()
        if (name.substringAfterLast('.') in images) return AssetKind.IMAGE
        val extension = loader.extensionOf(name) ?: return AssetKind.FILE
        if (extension == "json") {
            if (name in ignored || name.endsWith(".animation.json") || name.endsWith(".entity.json")) return AssetKind.FILE
            if (path.startsWith("Bedrock/") && !path.startsWith("Bedrock/models/")) return AssetKind.FILE
            if (path.startsWith("Khronos/") || path.startsWith("minecraft/atlases/") || path.startsWith("minecraft/items/")) return AssetKind.FILE
        }
        return AssetKind.MODEL
    }

    private fun local(path: Path): Path? {
        val candidate = path.normalize()
        if (!candidate.startsWith(root) || !Files.isRegularFile(candidate)) return null
        return candidate.toRealPath().takeIf { it.startsWith(root) }
    }

    fun file(name: String): Path = requireNotNull(local(root.resolve(name))) { tr("assetlibrary.file_not_found", name) }

    private fun Arena.map(path: Path): ByteBuffer = FileChannel.open(path).use {
        val length = it.size()
        require(length in 1..Int.MAX_VALUE.toLong()) { tr("assetlibrary.invalid_file_size", path) }
        it.map(FileChannel.MapMode.READ_ONLY, 0, length, this).asByteBuffer()
    }

    private fun dependency(source: Path, path: String): Path? {
        if (path.startsWith("minecraft:")) return local(root.resolve("minecraft").resolve(path.substringAfter(':')))
        val relative = Path.of(path)
        if (relative.isAbsolute) return null
        local(source.parent.resolve(relative))?.let { return it }
        if (path.startsWith("models/") || path.startsWith("textures/")) {
            local(root.resolve(root.relativize(source).first()).resolve(path))?.let { return it }
        }
        val name = relative.fileName ?: return null
        local(source.parent.resolve(name))?.let { return it }
        return local(source.parent.resolve("textures").resolve(name))
    }

    fun load(
        look: Appearance, format: PbrFormat?, patches: Map<String, SurfacePatch> = emptyMap(),
    ): Model = Arena.ofConfined().use { arena ->
        val result = if (look.model.isEmpty()) cube() else {
            val path = file(look.model)
            val bedrock = look.model.startsWith("Bedrock/models/") || look.model.endsWith(".geo.json", true)
            if (bedrock || look.model.startsWith("minecraft/models/") ||
                look.model.endsWith(".dae", true) || look.model.endsWith(".fbx", true)
            ) {
                loader.load(path, format, look.variant)
            } else {
                val name = path.fileName.toString()
                val mapped = HashMap<Path, ByteBuffer>()
                loader.decode(ModelInput(name, arena.map(path), format, look.variant) { resource ->
                    dependency(path, resource)?.let { mapped.getOrPut(it) { arena.map(it) } }
                })
            }
        }
        try {
            if ((look.modified || patches.isNotEmpty()) && result.isRenderable) {
                val diffuse = overrideMaps(look.texture, result, arena, "map_Kd")
                val glowMaps = overrideMaps(look.glow, result, arena, "map_Ke")
                val textures = HashMap<Pair<String, String>, Map<String, TextureMap>>()
                result.replaceMaterials { old ->
                    val patch = patches[":" + old.name] ?: patches[""]
                    val modified = patch?.let {
                        old.withNodes(it, format) { path, role ->
                            val maps = textures.getOrPut(path to role) { overrideMaps(path, result, arena, role) }
                            maps[old.name] ?: maps[""]
                        }
                    } ?: old
                    val base = if (patch?.albedo != null || patch?.baseColor != null || patch?.emissionOnly == true) null
                        else diffuse[old.name] ?: diffuse[""]
                    val glow = if (patch?.emission != null || patch?.emissionMap != null || patch?.emissionOnly == true) null
                        else glowMaps[old.name] ?: glowMaps[""]
                    modified.applyControls(look, base, glow)
                }
            }
            result
        } catch (problem: Throwable) {
            result.close()
            throw problem
        }
    }

    private fun overrideMaps(path: String, model: Model, arena: Arena, role: String): Map<String, TextureMap> {
        if (path.isEmpty()) return emptyMap()
        val source = file(path)
        fun image(file: Path) = TextureMap(model.texture(arena.map(file)))
        if (!path.endsWith(".mtl", true)) return mapOf("" to image(source))
        val result = LinkedHashMap<String, TextureMap>()
        var current = ""
        Files.newBufferedReader(source).useLines { lines ->
            for (raw in lines) {
                val line = raw.substringBefore('#').trim()
                val key = line.takeWhile { !it.isWhitespace() }
                val value = line.substring(key.length).trim()
                if (key == "newmtl") current = value
                if (key == role || key == "map_Kd" && current !in result) {
                    val relative = value.replace('\\', '/').trim('"')
                    val texture = local(source.parent.resolve(relative))
                        ?: local(source.parent.resolve(relative.substringAfterLast(' ')))
                    if (texture != null) result[current] = image(texture)
                }
            }
        }
        if (result.size == 1) result[""] = result.values.first()
        require(result.isNotEmpty()) { tr("assetlibrary.material_has_no_usable_texture") }
        return result
    }

    private fun cube() = model {
        val bytes = checkNotNull(javaClass.getResourceAsStream("/assets/rendermesh_preview/textures/gui/checker.png")).use {
            ByteBuffer.wrap(it.readBytes())
        }
        val pattern = TextureMap(texture(bytes), TextureSampler.PIXEL)
        part("standard_cube", material { baseColorMap = pattern }) {
            for (axis in 0..2) for (side in 0..1) {
                val p = FloatArray(3)
                val first = vertexCount
                p[axis] = side.toFloat()
                for (i in 0..3) {
                    val u = if (i == 1 || i == 2) 1f else 0f
                    val v = if (i >= 2) 1f else 0f
                    p[(axis + 1) % 3] = u
                    p[(axis + 2) % 3] = v
                    vertex(p[0], p[1], p[2], u, v)
                }
                val a = first + if (side == 1) 1 else 3
                val b = first + if (side == 1) 3 else 1
                triangle(first, a, first + 2)
                triangle(first, first + 2, b)
            }
        }
    }

    override fun close() {
        pool.shutdown()
    }
}
