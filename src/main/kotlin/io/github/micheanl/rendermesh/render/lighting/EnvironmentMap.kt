package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.FilterMode
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.render.resource.GpuResources
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Path
import kotlin.math.cos
import kotlin.math.sin
import net.minecraft.client.renderer.MappableRingBuffer

class EnvironmentMap private constructor(
    private val resources: GpuResources,
    private val radiance: GpuTextureView,
    private val irradiance: GpuTextureView,
    private val sheen: GpuTextureView,
    private val brdf: GpuTextureView,
) : AutoCloseable {
    private val parameters = resources.track(MappableRingBuffer({ "Environment settings" },
        GpuBuffer.USAGE_MAP_WRITE or GpuBuffer.USAGE_UNIFORM, 32))
    private var dirty = true
    var isClosed = false
        private set

    var intensity = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            if (field != value) dirty = true
            field = value
        }
    var rotationRadians = 0f
        set(value) {
            require(value.isFinite())
            if (field != value) dirty = true
            field = value
        }
    var directLight = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            if (field != value) dirty = true
            field = value
        }

    internal fun prepare() {
        check(!isClosed) { "Environment map is closed" }
        if (!dirty) return
        parameters.rotate()
        parameters.currentBuffer().map(false, true).use {
            it.data().order(ByteOrder.nativeOrder())
                .putFloat(cos(rotationRadians)).putFloat(sin(rotationRadians))
                .putFloat(intensity).putFloat((radiance.mipLevels() - 1).toFloat())
                .putFloat(directLight).putFloat(0f).putLong(0L)
        }
        dirty = false
    }

    internal fun bind(pass: RenderPass, cloth: Boolean = false) {
        val sampler = EnvironmentFilter.sampler()
        pass.setUniform("Environment", parameters.currentBuffer().slice())
        if (cloth) pass.setUniform("CharlieMap", sheen, sampler)
        pass.setUniform("RadianceMap", radiance, sampler)
        pass.setUniform("IrradianceMap", irradiance, sampler)
        pass.setUniform("BrdfLookup", brdf, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR))
    }

    override fun close() {
        if (isClosed) return
        RenderSystem.assertOnRenderThread()
        isClosed = true
        resources.close()
    }

    companion object {
        @JvmStatic
        fun load(path: Path): EnvironmentMap = FileChannel.open(path).use { file ->
            require(file.size() in 1..Int.MAX_VALUE.toLong())
            Arena.ofConfined().use { arena ->
                upload(file.map(FileChannel.MapMode.READ_ONLY, 0, file.size(), arena).asByteBuffer())
            }
        }

        @JvmStatic
        fun upload(hdr: ByteBuffer): EnvironmentMap {
            RenderSystem.assertOnRenderThread()
            val resources = GpuResources()
            return resources.allocate {
                val encoder = RenderSystem.getDevice().createCommandEncoder()
                GpuResources().use { temporary ->
                    val source = EnvironmentFilter.source(hdr, encoder, temporary)
                    EnvironmentMap(resources, EnvironmentFilter.radiance(encoder, source, resources),
                        EnvironmentFilter.irradiance(encoder, source, resources), EnvironmentFilter.sheen(encoder, source, resources),
                        EnvironmentFilter.lookup(encoder, resources))
                }
            }
        }
    }
}
