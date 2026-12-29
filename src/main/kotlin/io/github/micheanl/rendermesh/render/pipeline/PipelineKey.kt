package io.github.micheanl.rendermesh.render.pipeline

import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.compat.PackAttachments
import io.github.micheanl.rendermesh.render.animation.GpuSkin
import io.github.micheanl.rendermesh.render.animation.SkinWeightLayout
import io.github.micheanl.rendermesh.render.geometry.GpuMesh
import io.github.micheanl.rendermesh.render.material.GpuSurface
import io.github.micheanl.rendermesh.render.material.Optics
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.PbrSurface
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.ToonSurface

internal enum class Morphing(val active: Boolean, val directions: Boolean) {
    ALL(false, false), ACTIVE(true, false), ORIENTED(false, true), ACTIVE_ORIENTED(true, true)
}
internal enum class Shading { VERTEX, LINEAR_UNLIT, FRAGMENT, PBR, TOON, MTOON }
internal enum class Refraction { SINGLE, BACK, MIDDLE, FRONT }
internal enum class PoseLayout { POSITIONS, ORIENTED }

internal data class PipelineKey(
    val shading: Shading,
    val weights: SkinWeightLayout?,
    val slots: List<GpuSurface.Slot> = emptyList(),
    val extended: Boolean = false,
    val additionalWeights: Boolean = false,
    val spherical: Boolean = false,
    val morphing: Morphing? = null,
    val morphAttributes: Boolean = false,
    val pose: PoseLayout? = null,
    val dynamic: Boolean = false,
    val cull: Boolean = false,
    val secondary: Boolean = false,
    val tangents: Boolean = false,
    val specularGlossiness: Boolean = false,
    val clearcoat: Boolean = false,
    val anisotropy: Boolean = false,
    val sheen: Boolean = false,
    val iridescence: Boolean = false,
    val retroreflection: Boolean = false,
    val scatter: Boolean = false,
    val diffuseTransmission: Boolean = false,
    val optics: Optics = Optics.NONE,
    val background: Refraction? = null,
    val environment: Boolean = false,
    val encoding: SceneEncoding = SceneEncoding.SRGB,
    val attachments: PackAttachments = PackAttachments.NONE,
    val sceneLights: Boolean = false,
    val reflections: Boolean = false,
    val worldBlocks: Boolean = false,
    val rim: Boolean = false,
    val lights: Boolean = false,
    val packing: PbrFormat? = null,
    val parallax: Boolean = false,
    val textured: Boolean = false,
    val layered: Boolean = false,
    val emission: Boolean = false,
    val uniformAlpha: Boolean = false,
    val masked: Boolean = false,
    val compact: Boolean = false,
    val sequential: Boolean = false,
    val faceLighting: Boolean = false,
    val fog: Boolean = true,
    val topology: Topology = Topology.TRIANGLES,
) {
    companion object {
        fun forMaterial(
            material: Material, mesh: GpuMesh, surface: GpuSurface?, uniformAlpha: Float?, topology: Topology, skinned: Boolean,
        ): PipelineKey {
            val source = material.surface.takeUnless { material.unlit }
            val shading = when (source) {
                is PbrSurface, is PackedPbr -> Shading.PBR
                is ToonSurface -> Shading.TOON
                is MToon -> Shading.MTOON
                null -> when {
                    material.unlit && (material.linearColor != null || material.surface is PbrSurface) -> Shading.LINEAR_UNLIT
                    mesh.hasNormals || material.unlit || topology != Topology.TRIANGLES -> Shading.VERTEX
                    else -> Shading.FRAGMENT
                }
            }
            val slots = surface?.slots.orEmpty()
            val packed = source as? PackedPbr
            val pbr = source as? MetallicRoughness
            val anisotropy = pbr?.anisotropy != null
            return PipelineKey(
                shading, if (skinned) mesh.skin?.layout else null, slots,
                extended = skinned && mesh.skin?.extended == true,
                additionalWeights = skinned && mesh.skin?.hasAdditionalWeights == true,
                spherical = skinned && mesh.skin?.spherical == true,
                dynamic = mesh.dynamic != null,
                cull = !material.doubleSided,
                secondary = source != null && material.secondaryUv != null,
                tangents = mesh.tangents != null && (anisotropy || GpuSurface.Slot.NORMAL in slots ||
                    GpuSurface.Slot.BENT_NORMAL in slots || GpuSurface.Slot.COAT_NORMAL in slots),
                clearcoat = pbr?.clearcoat != null,
                specularGlossiness = source is SpecularGlossiness,
                anisotropy = anisotropy,
                sheen = pbr?.sheen != null,
                iridescence = pbr?.iridescence != null,
                retroreflection = pbr?.retroreflection != null,
                scatter = pbr?.scatter != null && material.hasTransmission,
                diffuseTransmission = pbr?.diffuseTransmission != null || packed?.diffuseTransmission != null,
                optics = surface?.optics ?: Optics.NONE,
                rim = (source as? MToon)?.rim != null,
                lights = (shading == Shading.PBR || shading == Shading.MTOON) && mesh.lights != null,
                packing = packed?.format,
                parallax = packed != null && packed.heightScale > 0f && material.baseColorMap != null &&
                    material.alphaMode != AlphaMode.BLEND,
                textured = material.baseColorMap != null,
                emission = material.emissionMap != null,
                uniformAlpha = material.alphaMode == AlphaMode.BLEND && uniformAlpha != null,
                masked = material.alphaMode == AlphaMode.MASK && (uniformAlpha != 1f || material.cutoff >= 1f),
                compact = mesh.compact,
                sequential = mesh.indices == null,
                faceLighting = mesh.meshlets?.faceLighting == true,
                topology = topology,
            )
        }

        fun forPose(skin: GpuSkin?, compact: Boolean, tangents: Boolean) = PipelineKey(
            Shading.VERTEX, skin?.layout, extended = skin?.extended == true, additionalWeights = skin?.hasAdditionalWeights == true,
            spherical = skin?.spherical == true, compact = compact, tangents = tangents,
        )
    }
}
