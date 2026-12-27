package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.ModelBuilder
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import org.joml.Matrix4fc

internal object SurfaceWriter {
    private val kernel = StreamKernel("tessellate_surface", 3, 2)

    fun emit(
        mesh: ModelBuilder, world: Matrix4fc, estimate: Int, data: ByteBuffer, domain: ByteBuffer?, vararg settings: Int,
    ) = Arena.ofConfined().use { arena ->
        val layout = arena.allocate(68L + settings.size * 4L, 4)
        val fields = layout.asByteBuffer().order(LITTLE_ENDIAN)
        world.get(0, fields)
        fields.position(64).putInt(mesh.vertexCount)
        settings.forEach(fields::putInt)
        val source = MemorySegment.ofBuffer(data)
        val bounds = domain?.let(MemorySegment::ofBuffer) ?: MemorySegment.NULL
        mesh.generatedGeometry(estimate) { vertices, indices ->
            kernel.invoke(arrayOf(source, bounds, layout, MemorySegment.ofBuffer(vertices), MemorySegment.ofBuffer(indices)))
        }
    }
}
