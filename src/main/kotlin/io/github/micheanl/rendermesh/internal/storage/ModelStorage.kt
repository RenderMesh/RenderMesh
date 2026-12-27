package io.github.micheanl.rendermesh.internal.storage

import io.github.micheanl.rendermesh.animation.MorphTarget
import io.github.micheanl.rendermesh.ffm.Geometry
import io.github.micheanl.rendermesh.ffm.TextureBatch
import io.github.micheanl.rendermesh.ffm.ImportedScene
import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.TextureImage
import java.lang.foreign.Arena
import java.nio.ByteBuffer

internal class ModelStorage : AutoCloseable {
    val vertices = NativeBuffer()
    val indices = NativeBuffer()
    val drawIndices = NativeBuffer()
    val weights = NativeBuffer()
    val influences = JointWeightBuffer(weights)
    val deformations = SkinningModeBuffer()
    val morphs = MorphDeltaBuffer()
    val secondaryUv = NativeBuffer()
    val tangents = NativeBuffer()
    private var scene: ImportedScene? = null
    private val images = Arena.ofShared()
    private val staged = ArrayList<TextureImage>()
    private var remaining = STAGING_LIMIT
    private var owners = 1
    val isClosed get() = !images.scope().isAlive

    fun attach(imported: ImportedScene) {
        check(scene == null)
        scene = imported
        vertices.attach(imported.vertices)
        indices.attach(imported.indices)
        drawIndices.attach(imported.drawIndices)
        imported.secondaryUv?.let(secondaryUv::attach)
        imported.tangents?.let(tangents::attach)
        imported.additional?.let(influences::attach)
        imported.weights?.let {
            weights.attach(it)
            val bounds = imported.skinBounds
            influences.include(bounds.int)
            deformations.include(bounds.float)
        }
        imported.modes?.let(deformations::attach)
        morphs.attach(imported)
    }

    fun image(bytes: ByteBuffer): TextureImage {
        require(bytes.hasRemaining()) { "Empty texture" }
        val encoded = images.allocate(bytes.remaining().toLong(), 16).asByteBuffer()
        return texture(encoded.put(bytes.slice()).flip())
    }

    fun base64Texture(data: String) = texture(images.decodeBase64(data))
    fun base64Texture(fragments: List<String>) = texture(images.decodeFragments(fragments))

    @Synchronized
    fun textures(imported: ImportedScene): Map<Int, TextureImage> {
        check(!isClosed) { "Model is closed" }
        val source = imported.images ?: return emptyMap()
        val maps = imported.textures
        if (maps.remaining() == TextureBatch.MAP_STRIDE) return mapOf(0 to texture(source))
        val (images, bytes) = TextureBatch.prepare(source, maps, remaining, staged)
        remaining -= bytes
        return images
    }

    @Synchronized
    fun texture(encoded: ByteBuffer): TextureImage {
        check(!isClosed) { "Model is closed" }
        val image = TextureImage(encoded.asReadOnlyBuffer())
        if (image.pixelBytes in 1..remaining) {
            image.prepare()
            staged.add(image)
            remaining -= image.pixelBytes
        }
        return image
    }

    fun seal(vertexCount: Int, joints: Int, parts: List<MeshPart>, sequentialCount: Int): List<MorphTarget> {
        if (joints == 0) require(weights.data.position() == 0) { "Missing skeleton" }
        else {
            influences.finish(vertexCount, joints)
            deformations.finish(vertexCount)
        }
        secondaryUv.pad(vertexCount, UV_STRIDE)
        tangents.pad(vertexCount, TANGENT_STRIDE)
        val targets = morphs.finish(vertexCount)
        if (vertexCount == 0 || scene != null) return targets
        val width = Mesh.indexWidth(vertexCount)
        if (sequentialCount > 0) {
            indices.replace(Math.multiplyExact(sequentialCount, width)) { Geometry.sequence(it, 0, sequentialCount, width) }
            return targets
        }
        if (parts.all { it.topology == Topology.TRIANGLES } &&
            parts.any { it.indexCount >= 96 && it.material.alphaMode == AlphaMode.OPAQUE }) {
            val source = indices.readOnly()
            val bytes = source.remaining() / Int.SIZE_BYTES * width
            drawIndices.replace(bytes) { output ->
                Geometry.indices(source, output, vertexCount, parts)
                output.position(bytes)
            }
        }
        if (width == Short.SIZE_BYTES) {
            val source = indices.readOnly()
            indices.replace(source.remaining() / 2) { Geometry.narrowIndices(source, it) }
        }
        return targets
    }

    @Synchronized
    override fun close() {
        if (isClosed) return
        images.close()
        for (image in staged) image.discard()
        staged.clear()
        releaseGeometry()
    }

    @Synchronized
    fun retainGeometry(): AutoCloseable {
        check(!isClosed) { "Model is closed" }
        owners = Math.incrementExact(owners)
        return AutoCloseable { releaseGeometry() }
    }

    @Synchronized
    private fun releaseGeometry() {
        if (--owners != 0) return
        vertices.close()
        indices.close()
        drawIndices.close()
        weights.close()
        influences.close()
        deformations.close()
        morphs.close()
        secondaryUv.close()
        tangents.close()
        scene?.close()
        scene = null
    }

    companion object {
        private const val STAGING_LIMIT = 64 * 1024 * 1024
        const val UV_STRIDE = 2 * Float.SIZE_BYTES
        const val TANGENT_STRIDE = 4
    }
}
