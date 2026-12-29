package io.github.micheanl.rendermesh.render.material

import com.mojang.blaze3d.pipeline.RenderPipeline
import io.github.micheanl.rendermesh.material.MetallicRoughness
import io.github.micheanl.rendermesh.material.PackedPbr
import io.github.micheanl.rendermesh.material.Surface

internal enum class Optics(val refractive: Boolean, val volume: Boolean) {
    NONE(false, false),
    SCATTER(false, true),
    THIN(true, false),
    VOLUME(true, true),
    DISPERSIVE(true, true);

    fun define(builder: RenderPipeline.Builder) {
        if (refractive) builder.withShaderDefine("TRANSMISSION")
        if (volume) builder.withShaderDefine("VOLUME")
        if (this == DISPERSIVE) builder.withShaderDefine("DISPERSION")
    }

    companion object {
        fun of(surface: Surface): Optics = when {
            surface is PackedPbr && surface.transmission != null -> THIN
            surface !is MetallicRoughness -> NONE
            surface.transmission == null || surface.transmission.strength == 0f -> if (surface.volume == null) NONE else SCATTER
            surface.volume == null -> THIN
            surface.transmission.dispersion > 0f -> DISPERSIVE
            else -> VOLUME
        }
    }
}
