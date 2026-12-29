package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.pipeline.IndexType
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.material.Material

internal class PbrUvMesh(
    private val model: Model, shared: GpuMesh?, temporary: GpuResources, private val parts: List<MeshPart>,
) {
    private val device = RenderSystem.getDevice()
    private val vertices = shared?.vertices ?: temporary.track(
        device.createBuffer({ "PBR vertex UVs" }, GpuBuffer.USAGE_VERTEX, model.mesh.vertices),
    ).slice()
    private val secondary = shared?.secondaryUv ?: temporary.track(device.createBuffer(
        { "PBR secondary UVs" }, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, requireNotNull(model.mesh.secondaryUv),
    ))
    private val indices = if (model.mesh.sequentialIndices) null else shared?.indices ?: temporary.track(
        device.createBuffer({ "PBR triangles" }, GpuBuffer.USAGE_INDEX, model.mesh.indices),
    )

    fun draw(pass: RenderPass, material: Material) {
        pass.setVertexBuffer(0, vertices)
        pass.setUniform("SecondaryUv", secondary)
        if (indices != null) pass.setIndexBuffer(indices, if (model.mesh.indexSize == 2) IndexType.SHORT else IndexType.INT)
        for (part in parts) {
            if (part.material !== material || part.topology != Topology.TRIANGLES) continue
            if (indices == null) pass.draw(part.indexCount, 1, part.firstIndex, 0)
            else pass.drawIndexed(part.indexCount, 1, part.firstIndex, 0, 0)
        }
    }
}
