package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.block.AtlasPalettes
import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import io.github.micheanl.rendermesh.io.ByteBufferInputStream
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.io.matchLocalFilename
import io.github.micheanl.rendermesh.io.readFrom
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.TextureImage
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.TextureSampler
import io.github.micheanl.rendermesh.material.TextureTransform
import java.nio.ByteBuffer
import java.util.zip.GZIPInputStream

internal class TextureLibrary(private val input: ModelInput, private val builder: ModelBuilder) {
    private val images = HashMap<String, TextureImage?>()
    private val palettes by lazy(LazyThreadSafetyMode.NONE) { AtlasPalettes(input, builder) }
    private var alternatives: HashMap<String, String?>? = null

    operator fun get(path: String): TextureImage? {
        val key = path.replace('\\', '/')
        if (key !in images) images[key] = input.resource(key)?.let(::decode)
        return images[key]
    }

    fun sprite(paths: String): Pair<String, TextureImage>? {
        for (path in paths.splitToSequence('\u0000')) {
            val image = this[path] ?: palettes.resolve(path)?.also { images[path] = it }
            if (image != null) return path to image
        }
        return null
    }

    private fun decode(bytes: ByteBuffer): TextureImage {
        if (bytes.remaining() < 2 || bytes.getShort(bytes.position()).toInt() and 65535 != 0x8b1f) return builder.texture(bytes)
        return NativeBuffer().use { expanded ->
            GZIPInputStream(ByteBufferInputStream(bytes)).use { expanded.readFrom(it, ByteArray(8192), 256 shl 20) }
            builder.texture(expanded.readOnly())
        }
    }

    private fun alternative(key: String): String? {
        val names = alternatives ?: HashMap<String, String?>().also { alternatives = it }
        if (key !in names) names[key] = input.matchLocalFilename(key)
        return names[key]
    }

    fun external(path: String): Pair<String, TextureImage>? {
        val parts = ArrayDeque<String>()
        val reference = path.replace('\\', '/')
        var local = !reference.startsWith('/') && ':' !in reference
        for (part in reference.split('/')) {
            when (part) {
                "", "." -> continue
                ".." -> if (parts.removeLastOrNull() == null) local = false
                else -> parts.addLast(part)
            }
        }
        val key = if (local) parts.joinToString("/") else parts.lastOrNull().orEmpty()
        if (key.isNotEmpty() && ':' !in key && '\u0000' !in key) {
            val exact = this[key]
            val resolved = if (exact == null) alternative(key) else key
            if (resolved != null) {
                val image = exact ?: this[resolved]
                if (image != null) {
                    if (!local || resolved != key) builder.report(ImportIssue.Kind.REPAIRED, "Resolved external texture $path as $resolved")
                    return resolved to image
                }
            }
        }
        builder.report(ImportIssue.Kind.MISSING_RESOURCE, "Missing texture $path")
        return null
    }

    fun packed(
        path: String, sampler: TextureSampler = TextureSampler.DEFAULT, transform: TextureTransform = TextureTransform.IDENTITY,
    ): PackedPbr? {
        val format = input.pbrFormat ?: return null
        val dot = path.lastIndexOf('.')
        if (dot <= path.lastIndexOf('/')) return null
        val stem = path.substring(0, dot)
        val extension = path.substring(dot)
        fun sidecar(suffix: String) = this["$stem$suffix$extension"]?.let { TextureMap(it, sampler, transform) }
        val normal = sidecar("_n")
        val specular = sidecar("_s")
        val diffuse = sidecar("_dt")
        val transmission = sidecar("_tr")
        if (normal == null && specular == null && diffuse == null && transmission == null) return null
        return PackedPbr(format, normal, specular, diffuseTransmission = diffuse, transmission = transmission)
    }
}
