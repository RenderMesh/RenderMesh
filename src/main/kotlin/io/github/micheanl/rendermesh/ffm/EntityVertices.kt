package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrSurface
import io.github.micheanl.rendermesh.material.TextureTransform
import io.github.micheanl.rendermesh.material.entityColor
import io.github.micheanl.rendermesh.material.entityOpaque
import io.github.micheanl.rendermesh.material.needsTangents
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.concurrent.CompletableFuture
import kotlin.math.cos
import kotlin.math.sin

internal class EntityVertices private constructor(
    private val source: MemorySegment, private val layout: MemorySegment, val count: Int,
    val rebuildTangents: Boolean, private val transformCount: Int,
) {
    val shorts get() = count <= 65536
    val mappingSize = count + 7L * transformCount

    fun weights(source: ByteBuffer, width: Int, joints: Int, rigid: Boolean, destination: ByteBuffer) {
        Arena.ofConfined().use { arena ->
            val settings = arena.allocateFrom(JAVA_INT, width, joints, if (rigid) 1 else 0)
            val height = weights.invoke(source.segment(), layout, settings, destination.segment())
            check(height * width * 16L == destination.remaining().toLong())
        }
    }

    class Detail(val indices: ByteBuffer, val counts: IntArray, val error: Float)

    fun reduce(weights: ByteBuffer, indices: ByteBuffer, width: Int, ranges: IntArray): CompletableFuture<Detail?> {
        val arena = Arena.ofShared()
        try {
            val inputs = arrayOf(arena.copySegment(source), arena.copySegment(layout),
                arena.copySegment(weights.segment()), indices.segment(), arena.allocateFrom(JAVA_INT, width, *ranges),
                MemorySegment.NULL)
            return CompletableFuture.supplyAsync {
                arena.use {
                    val prefix = ranges.size * 4L
                    val output = arena.allocate(prefix + inputs[3].byteSize(), 16)
                    inputs[5] = output
                    val result = reduce.invoke(inputs)
                    if (result == 0L) return@supplyAsync null
                    val data = output.asSlice(prefix, result.toInt() * width.toLong())
                    val reduced = Arena.ofAuto().copySegment(data).asByteBuffer().order(LITTLE_ENDIAN)
                    Detail(reduced, output.asSlice(0, prefix).toArray(JAVA_INT), Float.fromBits((result ushr 32).toInt()))
                }
            }
        } catch (failure: Throwable) {
            arena.close()
            throw failure
        }
    }

    fun orderedRows(parts: List<MeshPart>, width: Int, solid: (Int) -> Boolean): IntArray? {
        Arena.ofConfined().use { arena ->
            val mask = arena.allocate(parts.size.toLong())
            val input = mask.asByteBuffer()
            for (i in parts.indices) {
                val material = parts[i].material
                val visible = material.alphaMode != AlphaMode.BLEND || !material.transparent
                input.put(if (visible && !solid(i)) 1 else 0)
            }
            val output = arena.allocate(parts.size * 8L, 4)
            val size = ordered.invoke(layout, mask, arena.allocateFrom(JAVA_INT, width), output)
            val rows = output.asSlice(0, size * 8L).toArray(JAVA_INT)
            if (rows.size == 2 && rows[0] == 0 && rows[1] == Math.ceilDiv(count, width)) return null
            return rows
        }
    }

    fun faces(width: Int, destination: ByteBuffer) {
        Arena.ofConfined().use { arena ->
            val height = faces.invoke(source, layout, arena.allocateFrom(JAVA_INT, width), destination.segment())
            check(height * width * 16L == destination.remaining().toLong())
        }
    }

    class Packed(val vertices: ByteBuffer, val mapping: ByteBuffer?)

    fun pack(arena: Arena, light: Int, tint: Int, overlay: Int, fullBright: Int, template: Boolean): Packed {
        val mode = when {
            !template -> 0
            transformCount == 0 -> 1
            else -> 2
        }
        val settings = arena.allocateFrom(JAVA_INT, tint, light, overlay, fullBright, mode)
        val bytes = Math.multiplyExact(count, STRIDE).toLong()
        val mapping = if (template) Math.toIntExact(mappingSize * Int.SIZE_BYTES).toLong() else 0L
        val output = arena.allocate(bytes + mapping, 16)
        check(write.invoke(source, layout, settings, output) == output.byteSize())
        val vertices = output.asSlice(0, bytes).asByteBuffer().order(LITTLE_ENDIAN)
        val indices = if (template) output.asSlice(bytes).asByteBuffer().order(LITTLE_ENDIAN) else null
        return Packed(vertices, indices)
    }

    companion object {
        const val STRIDE = 56
        private const val HEADER = 8L
        private const val PART = 52L
        private const val CORNER = 12L
        private const val NORMALS = 1
        private const val COLORS = 2
        private const val TANGENTS = 4
        private const val SURFACE = 8
        private const val SPLIT = 1
        private const val REBUILD = 2
        private const val LINEAR = 4
        private const val UNLIT = 8
        private const val LINEAR_FACTOR = 16
        private const val OPAQUE = 32
        private val weights = Kernel("entity_weights")
        private val faces = Kernel("entity_faces")
        private val reduce = StreamKernel("reduce_detail", 5)
        private val ordered = Kernel("ordered_entity_rows")
        private val build = Kernel("build_entity", true)
        private val write = Kernel("pack_entity")

        fun prepare(
            mesh: Mesh, parts: List<MeshPart>, owner: Arena, surface: DynamicSurface?, layerCodes: ShortArray? = null,
            upload: (EntityVertices, ByteBuffer, Int) -> Unit,
        ): EntityVertices {
            require(layerCodes == null || layerCodes.size == parts.size)
            val source = MemorySegment.ofBuffer(mesh.vertices)
            val base = HEADER + parts.size * PART
            val tangents = mesh.tangents
            val tangentBytes = tangents?.remaining()?.toLong() ?: 0L
            val mapping = surface?.mappingView()
            val mapBytes = mapping?.remaining()?.toLong() ?: 0L
            val indexOffset = tangentBytes + mapBytes + mesh.vertexCount * Int.SIZE_BYTES.toLong()
            val scratchBytes = indexOffset + mesh.indexCount * Int.SIZE_BYTES.toLong()
            return Arena.ofConfined().use { arena ->
                val scratch = arena.allocate(scratchBytes, 16)
                if (tangents != null) scratch.asSlice(0, tangentBytes).copyFrom(MemorySegment.ofBuffer(tangents))
                if (mapping != null) scratch.asSlice(tangentBytes, mapBytes).copyFrom(MemorySegment.ofBuffer(mapping))
                val layout = arena.allocate(base + mesh.indexCount * CORNER, 16)
                val header = layout.asSlice(0, base).asByteBuffer().order(LITTLE_ENDIAN)
                var flags = if (mesh.hasNormals) NORMALS else 0
                if (mesh.hasVertexColors) flags = flags or COLORS
                if (tangents != null) flags = flags or TANGENTS
                if (mapping != null) flags = flags or SURFACE
                header.putInt(parts.size).putInt(flags)
                for (i in parts.indices) {
                    header.part(parts[i], mesh.hasNormals, mesh.hasMorphAttributes || mapping != null, layerCodes?.get(i) ?: 0)
                }
                val result = build.invoke(source, MemorySegment.ofBuffer(mesh.drawIndices), layout, scratch)
                val count = result.toInt()
                val saved = owner.allocate(base + count * CORNER, 16)
                saved.copyFrom(layout.asSlice(0, saved.byteSize()))
                val vertices = EntityVertices(source, saved, count, result ushr 32 != 0L,
                    if (mesh.hasMorphAttributes) parts.size else 0)
                val width = if (vertices.shorts) Short.SIZE_BYTES else Int.SIZE_BYTES
                val data = scratch.asSlice(indexOffset, mesh.indexCount * width.toLong())
                upload(vertices, data.asByteBuffer().order(LITTLE_ENDIAN), width)
                vertices
            }
        }

        private fun ByteBuffer.part(part: MeshPart, normals: Boolean, morphAttributes: Boolean, layer: Short) {
            val material = part.material
            val uv = material.baseColorMap?.transform ?: (material.surface as? PackedPbr)?.primaryMap?.transform
                ?: TextureTransform.IDENTITY
            val c = cos(uv.rotation)
            val s = sin(uv.rotation)
            val factor = material.linearColor
            val color = material.entityColor().abgr
            var flags = if (!normals || material.needsTangents) SPLIT else 0
            if (morphAttributes || uv.rotation != 0f || uv.scaleU < 0f || uv.scaleV < 0f) flags = flags or REBUILD
            if (factor != null) flags = flags or LINEAR_FACTOR
            else if (material.surface is PbrSurface) flags = flags or LINEAR
            if (material.entityOpaque) flags = flags or OPAQUE
            if (material.unlit) flags = flags or UNLIT
            putInt(part.indexCount).putInt(color).putInt(flags or (layer.toInt() shl 16)).putInt(0)
            putFloat(c * uv.scaleU).putFloat(-s * uv.scaleV).putFloat(s * uv.scaleU).putFloat(c * uv.scaleV)
            putFloat(uv.offsetU).putFloat(uv.offsetV)
            putFloat(factor?.x() ?: 1f).putFloat(factor?.y() ?: 1f).putFloat(factor?.z() ?: 1f)
        }
    }
}
