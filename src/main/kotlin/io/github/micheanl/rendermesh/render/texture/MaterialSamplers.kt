package io.github.micheanl.rendermesh.render.texture

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.textures.AddressMode
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuSampler
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.material.TextureSampler
import io.github.micheanl.rendermesh.material.TextureSampler.Filter
import io.github.micheanl.rendermesh.material.TextureSampler.Wrap
import java.util.OptionalDouble

internal class MaterialSamplers(private val resources: GpuResources) {
    private val custom = mutableMapOf<TextureSampler, GpuSampler>()

    operator fun get(state: TextureSampler): GpuSampler {
        val u = state.wrapU.address()
        val v = state.wrapV.address()
        val min = state.minFilter.mode()
        val mag = state.magFilter.mode()
        val mips = state.mipFilter != null
        if (state.wrapU != Wrap.MIRROR && state.wrapV != Wrap.MIRROR && state.mipFilter != Filter.NEAREST) {
            return RenderSystem.getSamplerCache().getSampler(u, v, min, mag, mips)
        }
        return custom.getOrPut(state) {
            val lod = if (mips) OptionalDouble.empty() else OptionalDouble.of(0.0)
            ScopedValue.where(OVERRIDE, state).call<GpuSampler, RuntimeException> {
                resources.track(RenderSystem.getDevice().createSampler(u, v, min, mag, 1, lod))
            }
        }
    }

    private fun Wrap.address() = if (this == Wrap.CLAMP) AddressMode.CLAMP_TO_EDGE else AddressMode.REPEAT
    private fun Filter.mode() = if (this == Filter.NEAREST) FilterMode.NEAREST else FilterMode.LINEAR

    companion object {
        @JvmField
        val OVERRIDE: ScopedValue<TextureSampler> = ScopedValue.newInstance()
    }
}
