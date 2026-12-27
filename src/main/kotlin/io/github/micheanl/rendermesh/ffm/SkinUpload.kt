package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.geometry.Mesh
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.nio.ByteBuffer

internal class SkinUpload private constructor(
    val stride: Int,
    val shareThreshold: Long,
    val weights: ByteBuffer,
    val anchors: ByteBuffer?,
) {
    companion object {
        private val plan = Kernel("plan_skin")
        private val pack = Kernel("pack_skin", true)

        fun prepare(arena: Arena, source: ByteBuffer, modes: ByteBuffer?, additional: ByteBuffer?): SkinUpload {
            val data = source.segment()
            val controls = modes.segment()
            val layout = arena.allocate(2 * JAVA_LONG.byteSize(), JAVA_LONG.byteAlignment())
            val stride = plan.invoke(data, controls, additional.segment(), layout).toInt()
            val threshold = layout.getAtIndex(JAVA_LONG, 1)
            val size = source.remaining().toLong() / (Mesh.WEIGHT_SLOTS * Int.SIZE_BYTES) * stride
            if (size == data.byteSize() && modes == null) return SkinUpload(stride, threshold, source, null)
            val capacity = layout.getAtIndex(JAVA_LONG, 0)
            val records = if (capacity == 0L) MemorySegment.NULL else arena.allocate(capacity, 16)
            val packed = arena.allocate(size, 16)
            val written = pack.invoke(data, controls, records, packed)
            val anchors = if (written == 0L) null else records.asSlice(0, written).asByteBuffer()
            return SkinUpload(stride, threshold, packed.asByteBuffer(), anchors)
        }
    }
}
