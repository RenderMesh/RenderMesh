package io.github.micheanl.rendermesh.render.geometry

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.pipeline.IndexType
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.ffm.JointBoxes
import io.github.micheanl.rendermesh.render.EntityGeometry
import io.github.micheanl.rendermesh.render.animation.GpuDynamicSurface
import io.github.micheanl.rendermesh.render.animation.GpuMorphs
import io.github.micheanl.rendermesh.render.animation.GpuPoseCache
import io.github.micheanl.rendermesh.render.animation.GpuSkin
import io.github.micheanl.rendermesh.render.animation.SkinBuffers
import io.github.micheanl.rendermesh.render.geometry.meshlet.IndexedMeshlets
import io.github.micheanl.rendermesh.render.geometry.meshlet.MeshletBuffer
import io.github.micheanl.rendermesh.render.geometry.meshlet.SpatialTriangleOrder
import io.github.micheanl.rendermesh.render.material.GpuModelLights
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.DrawMode
import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrSurface
import io.github.micheanl.rendermesh.material.needsTangents
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import kotlin.math.sqrt
import org.lwjgl.vulkan.EXTMeshShader

internal class MeshBuffers(data: Model, mode: DrawMode, dynamic: Boolean, resources: GpuResources) {
    val meshlets: MeshletBuffer?
    val mode: DrawMode
    val vertices: GpuBufferSlice
    val secondaryUv: GpuBuffer?
    val tangents: GpuBuffer?
    val indices: GpuBuffer?
    val compact = CompactVertexFormat.supports(data)
    val hasNormals = data.mesh.hasNormals
    val hasVertexColors = data.mesh.hasVertexColors
    val indexType = if (data.mesh.indexSize == 2) IndexType.SHORT else IndexType.INT
    private val vertexCount = data.mesh.vertexCount
    val cacheSupported: Boolean
    val skin = data.skeleton?.let { SkinBuffers(data, resources) }
    val entities = if (dynamic) null else EntityGeometry(resources)
    val boxes = data.skeleton?.takeIf {
        !dynamic && !data.mesh.hasMorphDeltas && data.mesh.deformations == null && data.mesh.additionalWeights == null
    }?.let { JointBoxes(data.mesh, it.size) }
    val bounds = data.mesh.bounds
    val lit = data.parts.any { !it.material.unlit }

    init {
        val device = RenderSystem.getDevice()
        val info = device.deviceInfo
        val limit = info.limits().maxTexelBufferElements()
        val candidate = data.mesh.trianglesOnly && (mode == DrawMode.MESH_SHADER ||
            (mode == DrawMode.AUTO && data.parts.any { it.primitiveCount > IndexedMeshlets.MAX_TRIANGLES }))
        val texels = if (compact) data.mesh.vertexCount else data.mesh.vertices.remaining() / 4
        val tangentData = data.mesh.tangents?.takeIf { data.parts.any { part -> part.material.needsTangents } }
        cacheSupported = (data.skeleton != null || data.mesh.hasMorphDeltas) &&
            texels <= limit && GpuPoseCache.supports(vertexCount, info.limits())
        val supported = candidate && texels <= limit &&
            info.underlyingExtensions().any { it.substringBefore(' ') == EXTMeshShader.VK_EXT_MESH_SHADER_EXTENSION_NAME }
        meshlets = Arena.ofConfined().use { arena ->
            val order = if (data.mesh.trianglesOnly && !dynamic && compact && mode != DrawMode.INDEXED) {
                SpatialTriangleOrder.build(data, arena, supported)
            } else null
            val source = if (compact) CompactVertexFormat.pack(data, arena, order) else data.mesh.vertices
            val groups = if (supported) {
                val stride = if (compact) CompactVertexFormat.format.vertexSize else Mesh.VERTEX_STRIDE
                val share = !dynamic && compact && hasNormals && data.skeleton == null && data.morphs.isEmpty()
                MeshletBuffer.upload(data, source, stride, limit, share, mode == DrawMode.MESH_SHADER, resources)
            } else null
            val usage = GpuBuffer.USAGE_VERTEX or
                (if (groups != null || cacheSupported) GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER else 0)
            vertices = resources.track(device.createBuffer({ "Model vertices" }, usage, source)).slice()
            groups
        }
        this.mode = if (meshlets == null) DrawMode.INDEXED else mode
        indices = if (data.mesh.sequentialIndices) null else {
            val source = if (meshlets == null && mode == DrawMode.AUTO) data.mesh.drawIndices else data.mesh.indices
            resources.track(device.createBuffer({ "Model indices" }, GpuBuffer.USAGE_INDEX, source))
        }
        fun attribute(label: String, bytes: ByteBuffer): GpuBuffer {
            require(data.mesh.vertexCount <= limit)
            return resources.track(device.createBuffer({ label }, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, bytes))
        }
        secondaryUv = data.mesh.secondaryUv?.let { attribute("Secondary UVs", it) }
        tangents = tangentData?.let { attribute("Tangents", it) }
    }
}

internal class GpuMesh(
    data: Model, state: ModelState, val resources: GpuResources, geometry: MeshBuffers,
) {
    val entities = geometry.entities ?: EntityGeometry(resources)
    val poseIdentity = Any()
    val meshlets = geometry.meshlets
    val mode = geometry.mode
    val vertices = geometry.vertices
    val secondaryUv = geometry.secondaryUv
    val tangents = geometry.tangents
    val indices = geometry.indices
    val compact = geometry.compact
    val hasNormals = geometry.hasNormals
    val hasVertexColors = geometry.hasVertexColors
    val indexType = geometry.indexType
    val bounds = geometry.bounds
    val lit = geometry.lit
    private val vertexCount = data.mesh.vertexCount
    private val cacheSupported = geometry.cacheSupported
    private val centerDistance = sqrt(bounds.x * bounds.x + bounds.y * bounds.y + bounds.z * bounds.z)
    private var poseCache: GpuPoseCache? = null
    val dynamic = state.surface?.let { GpuDynamicSurface(it, resources) }
    val skin = state.pose?.let { GpuSkin(data, it, resources, geometry.boxes, checkNotNull(geometry.skin)) }
    val morphs = state.morphs?.takeIf { data.mesh.hasMorphDeltas }?.let {
        GpuMorphs(data, it, resources, tangents != null)
    }
    val lights = if (data.lights.isNotEmpty() && data.parts.any {
        it.material.surface is PbrSurface || it.material.surface is PackedPbr || it.material.surface is MToon
    }) GpuModelLights(data.lights, state.pose, resources) else null

    fun visibilityMargin(): Float {
        skin?.updateBounds()
        morphs?.updateBounds()
        val margin = (skin?.margin ?: 0f) + (morphs?.margin ?: 0f) * (skin?.maxScale ?: 1f)
        return if (dynamic == null) margin else maxOf(margin, centerDistance + dynamic.data.visibilityRadius - bounds.radius)
    }

    fun preparePose(instances: Int, force: Boolean = false): GpuPoseCache? {
        skin?.upload()
        morphs?.upload()
        if (!cacheSupported) return null
        if (!force && morphs?.hasAttributes == true && morphs.weights.activeCount > 0) return null
        if (!force && (dynamic != null || !GpuPoseCache.shouldShare(vertexCount, instances, skin, morphs, tangents != null))) return null
        val cache = poseCache ?: resources.allocate { GpuPoseCache(this, vertexCount) }.also { poseCache = it }
        cache.prepare()
        return cache
    }
}
