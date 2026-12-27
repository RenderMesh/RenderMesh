package io.github.micheanl.rendermesh.preview.material

import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Clearcoat
import io.github.micheanl.rendermesh.material.MToon
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.Specular
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.ToonSurface
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.material.edit
import io.github.micheanl.rendermesh.preview.scene.Appearance
import io.github.micheanl.rendermesh.preview.scene.Channel

internal val Appearance.modified get() = texture.isNotEmpty() || glow.isNotEmpty() || unlit || disabled != 0 ||
    !pbr || !normals || !emission || !transmission || !diffuseTransmission

internal fun Material.applyControls(look: Appearance, base: TextureMap?, glow: TextureMap?): Material = edit {
    if (!look[Channel.ALBEDO]) baseColorMap = null
    else if (base != null) {
        baseColorMap = baseColorMap?.copy(image = base.image) ?: base
        color = -1
        if (alphaMode == AlphaMode.OPAQUE) alphaMode = AlphaMode.MASK
    }
    if (glow != null) emissionMap = glow
    if (!look.emission) emissionMap = null
    val toon = surface is MToon || surface is ToonSurface
    val enabled = if (toon) look[Channel.TOON] else look.pbr
    if (!enabled) surface = null
    when (val original = surface) {
        is MetallicRoughness -> pbr {
            if (!look.normals) {
                normal = null
                clearcoat = clearcoat?.let { Clearcoat(it.strength, it.roughness, it.strengthMap, it.roughnessMap) }
            }
            if (!look.emission) {
                emission = null
                emissive.zero()
            }
            if (!look.transmission) transmission = null
            if (!look.diffuseTransmission) diffuseTransmission = null
            if (!look[Channel.OCCLUSION]) occlusion = null
            if (!look[Channel.SPECULAR]) specular = Specular(specular.ior, 0f)
            if (!look[Channel.CLEARCOAT]) clearcoat = null
            if (!look[Channel.SHEEN]) sheen = null
            if (!look[Channel.ANISOTROPY]) anisotropy = null
            if (!look[Channel.IRIDESCENCE]) iridescence = null
            if (!look[Channel.VOLUME]) volume = null
            if (!look[Channel.DISPERSION]) transmission = transmission?.let { Transmission(it.strength, it.texture) }
        }
        is SpecularGlossiness -> specularGlossiness {
            if (!look.normals) normal = null
            if (!look[Channel.OCCLUSION]) occlusion = null
            if (!look[Channel.SPECULAR]) specular.zero()
            if (!look.emission) {
                emission = null
                emissive.zero()
            }
        }
        is MToon -> mtoon {
            if (!look.normals) normal = null
            if (!look.emission) {
                emission = null
                emissive.zero()
            }
        }
        is PackedPbr -> {
            val n = original.normal.takeIf { look.normals }
            val s = original.specular.takeIf { look[Channel.SPECULAR] }
            val dt = original.diffuseTransmission.takeIf { look.diffuseTransmission }
            val tr = original.transmission.takeIf { look.transmission }
            if (n == null && dt == null && tr == null && s == null) surface = null
            else packed(original.format) {
                specular = s
                normal = n
                if (n == null) heightScale = 0f
                diffuseTransmission = dt
                transmission = tr
            }
        }
        else -> Unit
    }
    unlit = look.unlit || this@applyControls.unlit
}

internal fun Material.withNodes(patch: SurfacePatch, format: io.github.micheanl.rendermesh.material.PbrFormat?,
    image: (String, String) -> TextureMap?,
): Material = edit {
    fun channel(rgb: Int, shift: Int) = (rgb shr shift and 255) / 255f
    patch.albedo?.let { file ->
        image(file, "map_Kd")?.let { map ->
            baseColorMap = baseColorMap?.copy(image = map.image) ?: map
            color = -1
        }
    }
    patch.baseColor?.let { rgb ->
        baseColorMap = null
        color(channel(rgb, 16), channel(rgb, 8), channel(rgb, 0), baseColor.alpha / 255f)
    }
    if (patch.pbr) {
        val existing = surface as? MetallicRoughness
        val inheritedNormal = (surface as? io.github.micheanl.rendermesh.material.PbrSurface)?.normal
        unlit = false
        pbr {
            if (existing == null) {
                metallic = 0f
                roughness = .5f
                normal = inheritedNormal
            }
            if (format != null) shaderFormat = format
            if (patch.metalMap != null || patch.roughMap != null) properties = null
            patch.metalMap?.let { metallicMap = image(it, "map_Pm"); metallic = 1f }
            patch.roughMap?.let { roughnessMap = image(it, "map_Pr"); roughness = 1f }
            patch.metallic?.let { metallic = it }
            patch.roughness?.let { roughness = it }
            patch.normal?.let {
                normal = image(it, "map_Bump")
                normalScale = patch.normalScale
            }
            if (patch.emission != null || patch.emissionMap != null || patch.emissionOnly || patch.strength != null) {
                val rgb = patch.emission
                if (rgb != null) {
                    emissive.set(channel(rgb, 16), channel(rgb, 8), channel(rgb, 0))
                    emission = null
                } else if (patch.emissionOnly || patch.emissionMap != null || emissive.lengthSquared() == 0f) {
                    emissive.set(1f)
                }
                patch.emissionMap?.let { emission = image(it, "map_Ke") }
                emissive.mul(patch.strength ?: 1f)
            }
        }
        if (patch.emissionOnly) {
            color(0f, 0f, 0f)
            baseColorMap = null
        }
    }
}
