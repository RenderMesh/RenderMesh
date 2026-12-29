package io.github.micheanl.rendermesh.render.material

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.pipeline.ModelPipelines
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.render.pipeline.PipelineKey
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.render.texture.Mipmaps.Content
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import java.nio.ByteBuffer
import kotlin.math.cos
import kotlin.math.sin
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4f

internal val AlphaMode.mipmapContent get() = if (this == AlphaMode.OPAQUE) Content.OPAQUE else Content.COLOR

internal class GpuMaterial(
    material: Material, textures: GpuTextures, owner: GpuMesh, val transform: MaterialTransform, val topology: Topology,
    uniforms: AnimatedUniforms? = null,
) {
    private val diffuse = material.baseColorMap?.let { textures.image(it, material.alphaMode.mipmapContent) }
    val view get() = diffuse?.view
    val uniformAlpha = if (owner.hasVertexColors || diffuse?.opaque == false) null else material.alpha
    val doubleSided = material.doubleSided
    val blended = material.alphaMode == AlphaMode.BLEND
    val lit = !material.unlit
    val emitter = EmissionSource.create(material, textures, owner.resources, uniforms)
    val sampler = textures.sampler(material.baseColorMap)
    private val emission = material.emissionMap?.let { textures.view(it) }
    private val emissionSampler = material.emissionMap?.let { textures.sampler(it) }
    val surface = material.surface?.takeUnless { material.unlit }?.let {
        if (uniforms == null) textures.surface(material) else GpuSurface(material, textures, owner.resources, it, uniforms)
    }
    val rigid = ModelPipelines[PipelineKey.forMaterial(material, owner, surface, uniformAlpha, topology, skinned = false)]
    val animated = if (owner.skin == null) rigid else
        ModelPipelines[PipelineKey.forMaterial(material, owner, surface, uniformAlpha, topology, skinned = true)]

    fun bindSurface(pass: RenderPass) {
        surface?.bind(pass)
        if (emission != null && emissionSampler != null) pass.setUniform("EmissionLayer", emission, emissionSampler)
    }
}

internal class MaterialTransform(private val material: Material, private val firstMeshlet: Int, private val meshletCount: Int) {
    private val tint = material.writeColor(Vector4f())
    private val params = Vector3f(if (material.alphaMode == AlphaMode.MASK) material.cutoff else 0f,
        if (material.unlit) 1f else 0f, firstMeshlet.toFloat())
    lateinit var uniform: GpuBufferSlice
        private set

    private val offsets = Matrix4f().m31(meshletCount.toFloat()).apply {
        material.baseColorMap?.transform?.let { uv ->
            val c = cos(uv.rotation)
            val s = sin(uv.rotation)
            m00(c * uv.scaleU).m01(s * uv.scaleU).m10(-s * uv.scaleV).m11(c * uv.scaleV)
            m20(uv.offsetU).m21(uv.offsetV)
        }
    }

    fun matches(next: Material, start: Int, count: Int) =
        firstMeshlet == start && meshletCount == count && material.color == next.color &&
            material.linearColor == next.linearColor &&
            material.unlit == next.unlit && material.alphaMode == next.alphaMode && material.cutoff == next.cutoff &&
            material.baseColorMap?.transform == next.baseColorMap?.transform

    fun writeMask(out: ByteBuffer, filter: Boolean = false) {
        out.putFloat(offsets.m00()).putFloat(offsets.m10()).putFloat(offsets.m20()).putFloat(tint.w)
        out.putFloat(offsets.m01()).putFloat(offsets.m11()).putFloat(offsets.m21()).putFloat(if (material.alphaMode == AlphaMode.BLEND) 1f / 255f else params.x)
        if (filter) out.putFloat(tint.x).putFloat(tint.y).putFloat(tint.z).putFloat(0f)
    }

    fun prepare(viewRotation: Matrix4f, firstInstance: Int) {
        offsets.m30(firstInstance.toFloat())
        uniform = RenderSystem.getDynamicUniforms().writeTransform(viewRotation, tint, params, offsets)
    }
}
