package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.motion.CollisionField
import java.nio.ByteBuffer
import org.joml.Vector3dc

internal const val BLOCK_BYTES = 48

internal fun ByteBuffer.vector(value: Vector3dc): ByteBuffer =
    putDouble(value.x()).putDouble(value.y()).putDouble(value.z())

internal fun ByteBuffer.block(box: Aabb): ByteBuffer =
    putDouble(box.minX).putDouble(box.minY).putDouble(box.minZ)
        .putDouble(box.maxX).putDouble(box.maxY).putDouble(box.maxZ)

internal fun ByteBuffer.blocks(values: List<Aabb>) {
    if (values is CollisionField) {
        val length = Math.multiplyExact(values.size, BLOCK_BYTES)
        put(values.data.asSlice(8, length.toLong()).asByteBuffer())
    } else if (values is RandomAccess) {
        for (i in values.indices) block(values[i])
    } else for (box in values) block(box)
}
