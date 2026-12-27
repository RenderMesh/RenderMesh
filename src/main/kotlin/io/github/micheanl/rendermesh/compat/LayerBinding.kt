package io.github.micheanl.rendermesh.compat

import com.mojang.renderpearl.api.textures.GpuSampler
import com.mojang.renderpearl.api.textures.GpuTextureView
import net.minecraft.client.renderer.rendertype.PreparedRenderType

internal object LayerBinding {
    @JvmField val SOURCES = ScopedValue.newInstance<Map<*, String>>()

    private class Binding(val view: GpuTextureView, val sampler: GpuSampler?)
    private val current = ScopedValue.newInstance<Binding>()

    @JvmStatic
    fun active() = current.isBound

    fun view() = current.get().view
    fun sampler() = current.get().sampler

    fun draw(view: GpuTextureView, type: PreparedRenderType, submit: Runnable) {
        val sampler = type.textures().firstOrNull { it.name() == "Sampler0" }?.sampler()
        ScopedValue.where(current, Binding(view, sampler)).run(submit)
    }
}
