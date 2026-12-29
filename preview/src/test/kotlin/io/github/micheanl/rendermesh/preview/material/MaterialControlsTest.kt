package io.github.micheanl.rendermesh.preview.material

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.material.Retroreflection
import io.github.micheanl.rendermesh.material.RoughnessMetallicChannels
import io.github.micheanl.rendermesh.material.Scatter
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.TextureMap
import io.github.micheanl.rendermesh.material.Transmission
import io.github.micheanl.rendermesh.preview.scene.Appearance
import io.github.micheanl.rendermesh.preview.scene.Channel
import java.nio.ByteBuffer

internal fun materialControls() {
    for (surface in listOf(MetallicRoughness(), SpecularGlossiness())) {
        val original = Material(color = 0x44992233, surface = surface)
        val flat = original.applyControls(Appearance(unlit = true), null, null)
        check(flat.unlit && flat.surface == null && flat.color == original.color && flat.alphaMode == AlphaMode.BLEND)
        check(original.surface === surface && !original.unlit)
    }
    RenderDSL.model { point(vertex(0f, 0f, 0f)) }.use { model ->
        val bytes = byteArrayOf(0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 32, 40, 86, 44, 20, 127)
        val map = TextureMap(model.texture(ByteBuffer.wrap(bytes)))
        val layers = MetallicRoughness(
            normal = map, bentNormal = map, retroreflection = Retroreflection(0.6f),
            transmission = Transmission(1f), scatter = Scatter(0.8f),
        )
        fun surface(look: Appearance) = Material(surface = layers).applyControls(look, null, null).surface as MetallicRoughness
        val legacy = Appearance(disabled = 1023)
        check(Channel.entries.filterNot { legacy[it] } == listOf(
            Channel.OCCLUSION, Channel.SPECULAR, Channel.CLEARCOAT, Channel.SHEEN, Channel.ANISOTROPY,
            Channel.IRIDESCENCE, Channel.VOLUME, Channel.DISPERSION, Channel.TOON, Channel.ALBEDO,
        ))
        for (mask in 0..7) {
            val look = Appearance(disabled = mask shl 10)
            val result = surface(look)
            check((result.bentNormal === map) == look[Channel.BENT_NORMAL])
            check((result.retroreflection === layers.retroreflection) == look[Channel.RETROREFLECTION])
            check((result.scatter === layers.scatter) == look[Channel.SCATTER])
            check(result.normal === map && result.transmission === layers.transmission)
        }
        check(surface(Appearance(normals = false)).bentNormal == null)
        check(surface(Appearance(transmission = false)).scatter == null)
        for (format in PbrFormat.entries) {
            val original = Material(surface = PackedPbr(format, map, map))
            fun adjusted(look: Appearance) = original.applyControls(look, null, null).surface as PackedPbr
            val dark = adjusted(Appearance(emission = false))
            check(dark.specular != null && dark.specular != map && dark.normal === map)
            val matte = adjusted(Appearance().toggle(Channel.SPECULAR))
            check(matte.specular != null && matte.specular != map && matte.normal === map)
            val noAo = adjusted(Appearance().toggle(Channel.OCCLUSION))
            check((noAo.normal != map) == (format == PbrFormat.LAB_PBR))
            check(noAo.specular === map)
        }
        for (layout in RoughnessMetallicChannels.entries) {
            val original = Material(surface = MetallicRoughness(properties = map, propertyChannels = layout))
            val dark = original.applyControls(Appearance(emission = false), null, null).surface as MetallicRoughness
            val embedded = layout == RoughnessMetallicChannels.MER || layout == RoughnessMetallicChannels.MERS
            check((dark.properties != map) == embedded)
        }
    }
}
