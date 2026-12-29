package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.motion.CollisionField
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Vector3d
import org.joml.Vector3dc

internal class MotionKernel {
    private val region = Arena.ofAuto()
    private val request = region.allocate(4 * Double.SIZE_BYTES.toLong(), 8)
    private val params = request.asByteBuffer().order(LITTLE_ENDIAN)
    private val response = region.allocate(11 * Double.SIZE_BYTES.toLong(), 8)
    private val result = response.asByteBuffer().order(LITTLE_ENDIAN)
    private val parts = Boxes()
    private val obstacles = Boxes()

    internal class Boxes {
        private var bytes = ByteBuffer.allocateDirect(BLOCK_BYTES).order(LITTLE_ENDIAN)
        private var view = bytes.segment()

        fun set(single: Aabb?, many: List<Aabb>?): MemorySegment {
            val length = Math.multiplyExact(many?.size ?: 1, BLOCK_BYTES)
            if (length > bytes.capacity()) {
                bytes = ByteBuffer.allocateDirect(length).order(LITTLE_ENDIAN)
                view = bytes.segment()
            }
            bytes.clear()
            if (single != null) bytes.block(single) else bytes.blocks(checkNotNull(many))
            return if (length == bytes.capacity()) view else view.asSlice(0, length.toLong())
        }
    }

    fun solve(
        single: Aabb?, group: List<Aabb>?, travel: Vector3dc, walls: List<Aabb>, rebound: Double,
        displacement: Vector3d, velocity: Vector3d, normal: Vector3d,
    ) {
        params.clear().vector(travel).putDouble(rebound)
        val moving = parts.set(single, group)
        if (walls is CollisionField) {
            indexed.invoke(moving, walls.data, request, response)
        } else {
            direct.invoke(moving, obstacles.set(null, walls), request, response)
        }
        displacement.set(0, result)
        velocity.set(24, result)
        normal.set(48, result)
    }

    val firstImpact get() = result.getDouble(72)
    val grounded get() = result.getDouble(80) != 0.0

    companion object {
        private val build = Kernel("build_collision_field")
        private val indexed = Kernel("move_in_field")
        private val direct = Kernel("solve_motion")

        fun prepare(boxes: List<Aabb>): MemorySegment = Arena.ofConfined().use { scratch ->
            val bytes = Math.multiplyExact(boxes.size, BLOCK_BYTES)
            val source = scratch.allocate(bytes.toLong(), 8)
            source.asByteBuffer().order(LITTLE_ENDIAN).blocks(boxes)
            val output = Arena.ofAuto().allocate(68L * boxes.size + 64, 8)
            val count = build.invoke(source, MemorySegment.NULL, MemorySegment.NULL, output)
            output.asSlice(0, count).asReadOnly()
        }
    }
}
