package io.github.micheanl.rendermesh.render.geometry.meshlet

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.material.AlphaMode
import java.lang.foreign.Arena
import java.nio.ByteBuffer

internal class MeshletBuffer private constructor(
    val starts: IntArray,
    val buffer: GpuBuffer,
    val faceLighting: Boolean,
    val clusteredIndices: Int,
) {
    companion object {
        private const val MIN_FACE_GROUPS = 1024

        fun upload(
            data: Model, source: ByteBuffer, stride: Int, limit: Int,
            allowSharing: Boolean, forceMesh: Boolean, resources: GpuResources,
        ): MeshletBuffer? = Arena.ofConfined().use { arena ->
            val starts: IntArray
            var shared = false
            var clusteredIndices = 0
            val bytes = if (data.mesh.sequentialIndices) {
                val shareVertices = allowSharing && data.parts.all {
                    it.material.surface == null && it.material.alphaMode == AlphaMode.OPAQUE &&
                        (forceMesh || it.indexCount >= MIN_FACE_GROUPS * SequentialMeshlets.MAX_VERTICES)
                }
                val groups = SequentialMeshlets(data, shareVertices, limit)
                if (groups.texels > limit) return null
                starts = groups.partStarts
                shared = groups.shared
                groups.pack(arena, source, stride)
            } else {
                val groups = IndexedMeshlets(data, arena, limit)
                starts = groups.partStarts
                clusteredIndices = groups.clusteredIndices
                groups.data ?: return null
            }
            val device = RenderSystem.getDevice()
            val buffer = resources.track(device.createBuffer({ "Meshlets" }, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, bytes))
            MeshletBuffer(starts, buffer, shared, clusteredIndices)
        }
    }
}
