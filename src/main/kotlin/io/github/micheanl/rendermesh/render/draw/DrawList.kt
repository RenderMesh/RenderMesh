package io.github.micheanl.rendermesh.render.draw

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ffm.DrawPlan
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.render.material.AnimatedUniforms
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.geometry.meshlet.IndexedMeshlets
import io.github.micheanl.rendermesh.render.material.GpuMaterial
import io.github.micheanl.rendermesh.render.material.LayerBatch
import io.github.micheanl.rendermesh.render.material.MaterialTransform
import io.github.micheanl.rendermesh.render.material.mipmapContent
import io.github.micheanl.rendermesh.scene.DrawMode
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import java.util.BitSet
import org.joml.Matrix4f

internal enum class DepthMode {
    SHADOW, FILTER, REFRACTION, VISIBILITY, EMISSION;

    fun cull(singleSided: Boolean) = singleSided && (this == FILTER || this == REFRACTION)
}

internal val MeshPart.refractionLayers get() = when {
    !material.hasTransmission || primitiveCount == 0 -> 0
    topology == Topology.TRIANGLES && !material.doubleSided -> 1
    else -> minOf(3, primitiveCount)
}

internal class DrawList(
    model: Model, private val mesh: GpuMesh, textures: GpuTextures, val layers: LayerBatch?,
    parts: List<MeshPart> = model.parts, uniforms: AnimatedUniforms? = null,
) {
    val commands = layers?.let { mesh.resources.track(it.Commands()) }
    private val transforms = ArrayList<MaterialTransform>()
    private val solid = ArrayList<Draw>()
    private val coverage = ArrayList<Draw>()
    private val shadows = ArrayList<Draw>()
    private val visibility = ArrayList<Draw>()
    private val translucent = ArrayList<Draw>()
    private val alphaOnly = ArrayList<Draw>()
    private val glass = ArrayList<Draw>(0)
    private val blendedGlass = ArrayList<Draw>(0)
    private val clustered: Boolean
    private val preferMesh: Boolean
    private var maxGroups = 0

    var refractiveLayers = 0
        private set
    val castsShadow get() = shadows.isNotEmpty() || refractionLod >= 0f
    private val filters by lazy(LazyThreadSafetyMode.NONE) {
        if (blendedGlass.isEmpty()) glass else glass + blendedGlass
    }
    val hasTranslucency get() = translucent.isNotEmpty()
    val hasBlendedGlass get() = blendedGlass.isNotEmpty()
    val emissionGeometry: List<Draw> by lazy(LazyThreadSafetyMode.NONE) {
        if (!hasTranslucency && glass.isEmpty() && !hasBlendedGlass) solid else buildList {
            addAll(solid)
            translucent.filterTo(this) { it.surface.emitter != null }
            glass.filterTo(this) { it.surface.emitter != null }
            blendedGlass.filterTo(this) { it.surface.emitter != null }
        }
    }
    var emits = false
        private set
    var refractionLod = -1f
        private set

    init {
        val starts = mesh.meshlets?.starts
        val groupCount = starts?.last() ?: 0
        val lowReuse = model.mesh.triangleCount <= groupCount.toLong() * IndexedMeshlets.MAX_VERTICES / 2
        val clusteredIndices = mesh.meshlets?.clusteredIndices ?: 0
        val compactNormals = mesh.compact && mesh.hasNormals
        clustered = compactNormals && clusteredIndices > model.mesh.indexCount / 2 &&
            clusteredIndices >= MIN_PARALLEL_GROUPS * IndexedMeshlets.MAX_VERTICES
        preferMesh = compactNormals && (model.mesh.sequentialIndices || lowReuse)

        DrawPlan.forEach(parts, mesh.morphs?.parts, { layers ?: parts[it].material }) { i, end, count, depthCount ->
            val part = parts[i]
            val material = part.material
            val blend = material.alphaMode == AlphaMode.BLEND
            if (blend && material.transparent) {
                if (uniforms == null && model.animations.any { it.materialCount != 0 }) {
                    material.baseColorMap?.let { textures.image(it, material.alphaMode.mipmapContent) }
                    if (!material.unlit && material.surface != null) textures.surface(material)
                }
                return@forEach
            }
            require(material.secondaryUv == null || mesh.secondaryUv != null) { "Missing secondary UVs" }
            val start = starts?.get(i) ?: 0
            val groups = (starts?.get(end) ?: 0) - start
            val transform = transforms.lastOrNull()?.takeIf { it.matches(material, start, groups) }
                ?: MaterialTransform(material, start, groups).also(transforms::add)
            val surface = GpuMaterial(material, textures, mesh, transform, part.topology, uniforms)
            if (surface.emitter != null) emits = true
            val draw = Draw(part.firstIndex, count, groups, surface, mesh.morphs?.parts?.get(i))
            coverage.add(draw)
            if (depthCount != 0) {
                val depth = if (depthCount == count) draw else Draw(draw.first, depthCount, 0, surface, draw.morphs)
                visibility.add(depth)
                if (!blend && !material.hasTransmission) shadows.add(depth)
            }
            maxGroups = maxOf(maxGroups, draw.groupsX * draw.groupsZ)
            if (material.hasTransmission) {
                refractiveLayers = minOf(3, refractiveLayers + part.refractionLayers)
                val blur = when (val pbr = material.surface) {
                    is MetallicRoughness -> {
                        val dispersion = if (pbr.volume != null) pbr.transmission?.dispersion ?: 0f else 0f
                        val refraction = (pbr.specular.ior - 1f) * (2f + 0.05f * dispersion)
                        pbr.roughness * refraction.coerceIn(0f, 1f)
                    }
                    is PackedPbr -> if (pbr.specular != null) 1f else 0f
                    else -> 0f
                }
                refractionLod = maxOf(refractionLod, blur)
                if (blend) blendedGlass.add(draw) else glass.add(draw)
            } else if (blend) {
                translucent.add(draw)
                appendAlpha(draw)
            } else solid.add(draw)
        }
    }

    fun depth(mode: DepthMode): List<Draw> = when (mode) {
        DepthMode.SHADOW -> shadows
        DepthMode.FILTER, DepthMode.REFRACTION -> filters
        DepthMode.EMISSION -> if (emits) coverage else visibility
        DepthMode.VISIBILITY -> visibility
    }

    fun ranges(transparent: Boolean, shaded: Boolean, refractive: Boolean): List<Draw> = when {
        refractive -> if (transparent) blendedGlass else glass
        !transparent -> solid
        shaded -> translucent
        else -> alphaOnly
    }

    fun prepare(viewRotation: Matrix4f, firstInstance: Int) {
        for (i in transforms.indices) transforms[i].prepare(viewRotation, firstInstance)
    }

    fun shouldUseMesh(instances: Int, clipped: Int): Boolean {
        if (maxGroups == 0 || instances !in 1..MAX_AXIS || maxGroups.toLong() * instances > MAX_GROUPS) return false
        if (mesh.mode == DrawMode.MESH_SHADER || clustered) return true
        if (mesh.skin?.active == true || maxGroups * instances < MIN_PARALLEL_GROUPS) return false
        return preferMesh || clipped > instances / 2
    }

    private fun appendAlpha(draw: Draw) {
        val previous = alphaOnly.lastOrNull()
        if (previous == null || !previous.canMergeAlpha(draw)) {
            alphaOnly.add(draw)
            return
        }
        val groups = previous.groups + draw.groups
        alphaOnly[alphaOnly.lastIndex] = Draw(previous.first, previous.size + draw.size, groups, previous.surface, draw.morphs)
        maxGroups = maxOf(maxGroups, groups)
    }

    class Draw(val first: Int, val size: Int, val groups: Int, val surface: GpuMaterial, val morphs: BitSet?) {
        val groupsZ = maxOf(1, Math.ceilDiv(groups, MAX_AXIS))
        val groupsX = Math.ceilDiv(groups, groupsZ)

        fun canMergeAlpha(next: Draw) = first + size == next.first && groups + next.groups <= MAX_AXIS &&
            morphs == next.morphs && surface.topology == next.surface.topology && surface.doubleSided == next.surface.doubleSided &&
            surface.uniformAlpha != null && surface.uniformAlpha == next.surface.uniformAlpha
    }

    private companion object {
        const val MAX_AXIS = 65535
        const val MAX_GROUPS = 1 shl 22
        const val MIN_PARALLEL_GROUPS = 256
    }
}
