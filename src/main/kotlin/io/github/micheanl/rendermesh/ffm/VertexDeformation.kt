package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_FLOAT
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class VertexDeformation(mesh: Mesh, state: ModelState, storage: NativeBuffer) {
    private val morphs = state.morphs
    private val extended = mesh.deformations != null
    private val vertexBytes = Math.multiplyExact(mesh.vertexCount, STRIDE)
    private val attributeBytes = if (mesh.hasMorphAttributes) Math.multiplyExact(mesh.vertexCount, ATTRIBUTE_STRIDE) else 0
    private val frameBytes = Math.multiplyExact(Math.addExact(3, morphs?.targets?.size ?: 0), Float.SIZE_BYTES)
    private val arena = MemorySegment.ofBuffer(storage.reserve(Math.addExact(Math.addExact(vertexBytes, attributeBytes), frameBytes)))
    private val output = arena.asSlice(0, vertexBytes.toLong())
    private val attributes = arena.asSlice(vertexBytes.toLong(), attributeBytes.toLong())
    private val frame = arena.asSlice(vertexBytes.toLong() + attributeBytes, frameBytes.toLong())
    private val center = frame.asSlice(0, 3L * Float.SIZE_BYTES)
    private val streams = arrayOf(
        mesh.vertices.segment(), mesh.weights.segment(), mesh.additionalWeights.segment(), mesh.deformations.segment(),
        mesh.morphRanges.segment(), mesh.morphDeltas.segment(), mesh.morphDirections.segment(),
        state.surface?.mappingData ?: MemorySegment.NULL, state.surface?.vertexData ?: MemorySegment.NULL,
        MemorySegment.NULL, MemorySegment.NULL, center, output,
    )
    private val channels = if (mesh.hasMorphAttributes) arrayOf(
        streams[0], streams[4], streams[5], mesh.morphAttributes.segment(),
        frame.asSlice(3L * Float.SIZE_BYTES), attributes,
    ) else null
    private var revision = -1L
    val surface = if (channels == null) null else attributes.asByteBuffer().order(LITTLE_ENDIAN)
    val vertices: ByteBuffer = output.asByteBuffer().order(LITTLE_ENDIAN)

    init {
        val bounds = mesh.bounds
        center.setAtIndex(JAVA_FLOAT, 0, bounds.x)
        center.setAtIndex(JAVA_FLOAT, 1, bounds.y)
        center.setAtIndex(JAVA_FLOAT, 2, bounds.z)
    }

    fun apply(joints: JointPalette?): Float {
        streams[PALETTE] = joints?.palette ?: MemorySegment.NULL
        streams[ROTATIONS] = if (extended && joints != null) joints.rotations() else MemorySegment.NULL
        if (morphs != null && revision != morphs.revision) {
            if (morphs.activeCount > 0) {
                for (i in morphs.targets.indices) frame.setAtIndex(JAVA_FLOAT, i + 3L, morphs.influence(i))
                if (channels != null) deformAttributes.invoke(channels)
                streams[FRAME] = frame
            } else {
                streams[FRAME] = center
            }
            revision = morphs.revision
        }
        return Float.fromBits(deform.invoke(streams).toInt())
    }

    companion object {
        const val STRIDE = 16
        const val ATTRIBUTE_STRIDE = 12
        private val deformAttributes = StreamKernel("deform_attributes", 5)
        private const val PALETTE = 9
        private const val ROTATIONS = 10
        private const val FRAME = 11
        private val deform = StreamKernel("deform_vertices", FRAME + 1)
    }
}
