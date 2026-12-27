package io.github.micheanl.rendermesh.internal.storage

import kotlin.math.sqrt
import org.joml.Vector3fc

internal class SkinningModeBuffer : AutoCloseable {
    private val table = NativeBuffer()
    private val centers = NativeBuffer()
    val data get() = table.takeIf { it.data.position() > 0 }?.readOnly()
    var margin = 0f
        private set

    fun attach(data: java.nio.ByteBuffer) = table.attach(data)

    fun include(extension: Float) {
        require(extension.isFinite() && extension >= 0f)
        margin = maxOf(margin, extension)
    }

    fun dual(vertex: Int) = set(vertex, DUAL_QUATERNION)

    fun spherical(vertex: Int, center: Vector3fc, r0: Vector3fc, r1: Vector3fc) {
        val x = (r0.x() - r1.x()) * 0.5f
        val y = (r0.y() - r1.y()) * 0.5f
        val z = (r0.z() - r1.z()) * 0.5f
        val extension = 2f * center.length() + sqrt(x * x + y * y + z * z)
        include(extension)
        set(vertex, 1 + centers.data.position() / Float.SIZE_BYTES)
        centers.reserve(6 * Float.SIZE_BYTES).putFloat(center.x()).putFloat(center.y()).putFloat(center.z())
            .putFloat(x).putFloat(y).putFloat(z)
    }

    private fun set(vertex: Int, mode: Int) {
        val offset = Math.multiplyExact(vertex + 1, Int.SIZE_BYTES)
        val gap = offset - table.data.position()
        require(gap >= 0)
        table.reserve(gap + Int.SIZE_BYTES).position(offset).putInt(mode)
    }

    fun finish(vertices: Int) {
        if (table.data.position() == 0) return
        val packed = table.data.getInt(0)
        if (packed != 0) {
            check(packed == vertices && centers.data.position() == 0)
            return
        }
        val offset = Math.multiplyExact(vertices + 1, Int.SIZE_BYTES)
        val bytes = Math.addExact(offset - table.data.position(), centers.data.position())
        table.reserve(bytes).putInt(0, vertices).position(offset).put(centers.data.flip())
        centers.close()
    }

    override fun close() {
        table.close()
        centers.close()
    }

    private companion object {
        const val DUAL_QUATERNION = -1
    }
}
