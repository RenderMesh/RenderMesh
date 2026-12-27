package io.github.micheanl.rendermesh.geometry

import io.github.micheanl.rendermesh.internal.storage.ModelStorage
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.util.Objects
import org.joml.Vector3f

class Mesh internal constructor(
    storage: ModelStorage,
    parts: List<MeshPart>,
    val bounds: BoundingSphere,
    val hasNormals: Boolean,
    val hasVertexColors: Boolean,
    val sequentialIndices: Boolean,
) {
    private val vertexData = storage.vertices.readOnly()
    private val indexData = storage.indices.readOnly()
    private var drawData = storage.drawIndices.optionalView()
    private val jointData = storage.weights.optionalView()
    private val additionalData = storage.influences.additional
    private val uvData = storage.secondaryUv.optionalView()
    private val tangentData = storage.tangents.optionalView()
    private val deformationData = storage.deformations.data
    private val rangeData = storage.morphs.ranges
    private val deltaData = storage.morphs.deltas
    private val directionData = storage.morphs.directions
    private val attributeData = storage.morphs.attributes

    val vertexCount = vertexData.limit() / VERTEX_STRIDE
    val indexSize = indexWidth(vertexCount)
    val indexCount = indexData.limit() / indexSize
    val pointCount = parts.sumOf { if (it.topology == Topology.POINTS) it.primitiveCount else 0 }
    val lineCount = parts.sumOf { if (it.topology == Topology.LINES) it.primitiveCount else 0 }
    val triangleCount = (indexCount - pointCount - lineCount * 2) / 3
    val trianglesOnly get() = pointCount == 0 && lineCount == 0
    val sphericalMargin = storage.deformations.margin
    val hasMorphDeltas = deltaData != null
    val hasMorphAttributes = attributeData != null
    val byteSize = vertexData.bytes + indexData.bytes + drawData.bytes + jointData.bytes + additionalData.bytes +
        uvData.bytes + tangentData.bytes + deformationData.bytes + rangeData.bytes + deltaData.bytes +
        directionData.bytes + attributeData.bytes

    val vertices: ByteBuffer get() = vertexData.view()
    val indices: ByteBuffer get() = indexData.view()
    internal val drawIndices: ByteBuffer get() = (drawData ?: indexData).view()

    internal fun preserveOrder() {
        drawData = null
    }

    val weights: ByteBuffer? get() = jointData?.view()
    val additionalWeights: ByteBuffer? get() = additionalData?.view()
    val secondaryUv: ByteBuffer? get() = uvData?.view()
    val tangents: ByteBuffer? get() = tangentData?.view()
    val deformations: ByteBuffer? get() = deformationData?.view()
    val morphRanges: ByteBuffer? get() = rangeData?.view()
    val morphDeltas: ByteBuffer? get() = deltaData?.view()
    val morphDirections: ByteBuffer? get() = directionData?.view()
    val morphAttributes: ByteBuffer? get() = attributeData?.view()

    fun indexAt(index: Int): Int = readIndex(indexData, Objects.checkIndex(index, indexCount))

    fun position(vertex: Int, out: Vector3f): Vector3f =
        vertexData.readPosition(Objects.checkIndex(vertex, vertexCount) * VERTEX_STRIDE, out)

    fun dominantJoint(vertex: Int): Int {
        Objects.checkIndex(vertex, vertexCount)
        val weights = jointData ?: return -1
        var best = 0
        for (slot in 0 until WEIGHT_SLOTS) {
            val joint = weights.getInt((vertex * WEIGHT_SLOTS + slot) * Int.SIZE_BYTES)
            if ((joint ushr 16) > (best ushr 16)) best = joint
        }
        val offset = additionalData?.getInt(vertex * Int.SIZE_BYTES) ?: 0
        if (offset != 0 && additionalData != null) {
            val count = additionalData.getInt(offset * Int.SIZE_BYTES) and 65535
            for (slot in 1..count) {
                val joint = additionalData.getInt((offset + slot) * Int.SIZE_BYTES)
                if ((joint ushr 16) > (best ushr 16)) best = joint
            }
        }
        return if (best == 0) -1 else best and 0xffff
    }

    internal fun readIndex(buffer: ByteBuffer, index: Int): Int =
        if (indexSize == Short.SIZE_BYTES) buffer.getShort(index * indexSize).toInt() and 0xffff
        else buffer.getInt(index * indexSize)

    internal fun copyWeights(vertex: Int): IntArray? = jointData?.let { weights ->
        val offset = additionalData?.getInt(vertex * Int.SIZE_BYTES) ?: 0
        val count = if (offset == 0) 0 else checkNotNull(additionalData).getInt(offset * Int.SIZE_BYTES) and 65535
        IntArray(WEIGHT_SLOTS + count) {
            if (it < WEIGHT_SLOTS) weights.getInt((vertex * WEIGHT_SLOTS + it) * Int.SIZE_BYTES)
            else checkNotNull(additionalData).getInt((offset + 1 + it - WEIGHT_SLOTS) * Int.SIZE_BYTES)
        }
    }

    internal fun copyMorphs(vertex: Int): IntArray? {
        val ranges = rangeData ?: return null
        val first = ranges.getInt(vertex * Int.SIZE_BYTES)
        val end = ranges.getInt((vertex + 1) * Int.SIZE_BYTES)
        if (first == end) return null
        val deltas = checkNotNull(deltaData)
        return IntArray((end - first) * MORPH_WORDS) { deltas.getInt((first * MORPH_WORDS + it) * Int.SIZE_BYTES) }
    }

    private fun ByteBuffer.view() = duplicate().order(LITTLE_ENDIAN)

    companion object {
        const val VERTEX_STRIDE = 28
        const val NORMAL_OFFSET = 24
        const val WEIGHT_SLOTS = 4
        internal const val MORPH_WORDS = 4

        internal fun indexWidth(vertices: Int) = if (vertices <= 65536) Short.SIZE_BYTES else Int.SIZE_BYTES
    }
}

private val ByteBuffer?.bytes get() = this?.limit()?.toLong() ?: 0L

internal fun ByteBuffer.readPosition(offset: Int, out: Vector3f): Vector3f =
    out.set(getFloat(offset), getFloat(offset + 4), getFloat(offset + 8))
