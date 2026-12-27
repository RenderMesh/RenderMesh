package io.github.micheanl.rendermesh.render.geometry.meshlet

import it.unimi.dsi.fastutil.HashCommon

internal class FaceVertexTable {
    private val slots = IntArray(256)
    private val xy = LongArray(SequentialMeshlets.MAX_VERTICES)
    private val z = IntArray(SequentialMeshlets.MAX_VERTICES)
    val sources = ByteArray(SequentialMeshlets.MAX_VERTICES)
    var size = 0
        private set

    fun clear() {
        slots.fill(-1)
        size = 0
    }

    fun index(xyBits: Long, zBits: Int, source: Int): Byte {
        val mask = slots.lastIndex
        var slot = HashCommon.mix(xyBits.hashCode() * 31 + zBits) and mask
        while (true) {
            val id = slots[slot]
            if (id < 0) {
                slots[slot] = size
                xy[size] = xyBits
                z[size] = zBits
                sources[size] = source.toByte()
                return (size++).toByte()
            }
            if (xy[id] == xyBits && z[id] == zBits) return id.toByte()
            slot = (slot + 1) and mask
        }
    }
}
