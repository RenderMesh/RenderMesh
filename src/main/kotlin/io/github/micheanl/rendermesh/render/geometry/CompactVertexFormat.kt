package io.github.micheanl.rendermesh.render.geometry

import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.renderpearl.api.GpuFormat
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ffm.Geometry
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.nio.IntBuffer

internal object CompactVertexFormat {
    val format: VertexFormat = VertexFormat.builder(0)
        .addAttribute("Position", GpuFormat.RGB32_FLOAT)
        .addAttribute("Normal", GpuFormat.RGBA8_SNORM)
        .build()

    fun supports(model: Model) = !model.mesh.hasVertexColors && model.parts.none { it.material.usesPrimaryUv }

    fun pack(model: Model, arena: Arena, order: IntBuffer?): ByteBuffer {
        val result = arena.allocate(model.mesh.vertexCount.toLong() * format.vertexSize, 16)
        Geometry.compact(model.mesh.vertices, order, result)
        return result.asByteBuffer().order(LITTLE_ENDIAN)
    }
}
