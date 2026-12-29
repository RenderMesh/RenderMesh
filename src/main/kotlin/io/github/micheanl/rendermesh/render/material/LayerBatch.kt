package io.github.micheanl.rendermesh.render.material

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.buffers.GpuBufferSlice
import com.mojang.renderpearl.api.commands.GpuFence
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.device.GpuOutOfMemoryException
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.render.texture.GpuTextures
import io.github.micheanl.rendermesh.render.texture.Mipmaps
import io.github.micheanl.rendermesh.render.texture.TextureArray
import java.lang.foreign.Arena
import java.nio.ByteOrder

internal class LayerBatch private constructor(
    val view: GpuTextureView, val factors: GpuBufferSlice, private val ranges: LayerRanges,
    val entityCodes: ShortArray?,
) {
    private val info = RenderSystem.getDevice().deviceInfo
    private val features = info.features()
    private val direct = if (features.multiDrawDirectInterleaved()) info.limits().maxMultiDrawDirectInterleavedDrawCount() else 0
    private val indirect = if (direct == 0 && features.drawIndirect() && features.multiDrawIndirect()) {
        info.limits().maxDrawIndirectDrawCount()
    } else 0

    inner class Commands : AutoCloseable {
        private var buffer: GpuBuffer? = null
        private var lastCount = 0
        private var lastBase = 0
        private var useIndirect = indirect > 0

        fun prepare(instances: Int, base: Int) {
            if (instances <= 1 || !useIndirect || lastCount == instances && lastBase == base) return
            val next = optionalUpload("indirect commands") {
                Arena.ofConfined().use { arena ->
                    RenderSystem.getDevice().createBuffer({ "Material draws" }, GpuBuffer.USAGE_INDIRECT_PARAMETERS,
                        ranges.indirect(arena, instances, base))
                }
            }
            if (next == null) useIndirect = false
            buffer?.close()
            buffer = next
            lastCount = instances
            lastBase = base
        }

        fun draw(pass: RenderPass, instances: Int, base: Int) {
            val data = ranges.data
            val stride = ranges.stride
            val commands = buffer
            when {
                direct > 0 -> ranges.chunks(direct) { start, count ->
                    val batch = data.slice(start * stride, count * stride)
                    if (ranges.indexed) pass.multiDrawIndexed(batch, instances, base, count)
                    else pass.multiDraw(batch, instances, base, count)
                }
                commands != null -> ranges.chunks(indirect) { start, count ->
                    val width = ranges.indirectBytes.toLong()
                    val batch = commands.slice(start * width, count * width)
                    if (ranges.indexed) pass.drawIndexedIndirect(batch, count) else pass.drawIndirect(batch, count)
                }
                else -> for (offset in 0 until data.limit() step stride) {
                    if (ranges.indexed) pass.drawIndexed(data[offset + 1], instances, data[offset], 0, base)
                    else pass.draw(data[offset + 1], instances, data[offset], base)
                }
            }
        }

        override fun close() {
            buffer?.close()
            buffer = null
        }
    }

    companion object {
        private const val MIN_DRAWS = 128

        private inline fun <T> optionalUpload(label: String, create: () -> T): T? = try {
            create()
        } catch (failure: RuntimeException) {
            if (failure !is GpuOutOfMemoryException && failure !is IllegalStateException) throw failure
            System.getLogger("rendermesh").log(System.Logger.Level.WARNING, "Drawing without $label", failure)
            null
        }

        private fun bakeSmoothness(values: FloatArray, arena: Arena): ByteArray? = GpuResources().use { temporary ->
            val device = RenderSystem.getDevice()
            val width = 256
            val height = Math.ceilDiv(values.size, width)
            val limits = device.deviceInfo.limits()
            val limit = minOf(limits.maxTextureSizeForFormat(GpuFormat.R32_FLOAT), limits.maxTextureSizeForFormat(GpuFormat.RGBA8_UNORM))
            if (maxOf(width, height) > limit) return null
            val bytes = width * height * 4L
            val data = arena.allocate(bytes, 4).asByteBuffer().order(ByteOrder.nativeOrder())
            data.asFloatBuffer().put(values)
            val input = temporary.track(device.createTexture("Smoothness factors",
                GpuTexture.USAGE_COPY_DST or GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.R32_FLOAT, width, height, 1, 1))
            val output = temporary.track(device.createTexture("Packed smoothness",
                GpuTexture.USAGE_RENDER_ATTACHMENT or GpuTexture.USAGE_COPY_SRC, GpuFormat.RGBA8_UNORM, width, height, 1, 1))
            val buffer = temporary.track(device.createBuffer({ "Material codes" },
                GpuBuffer.USAGE_COPY_DST or GpuBuffer.USAGE_MAP_READ, bytes))
            val encoder = device.createCommandEncoder()
            encoder.writeToTexture(input, data, 0, 0, 0, 0, width, height)
            Mipmaps.copy(encoder, temporary.track(device.createTextureView(input)), temporary.track(device.createTextureView(output)))
            encoder.copyTextureToBuffer(output, buffer, 0L, 0)
            encoder.createFence().use { fence ->
                encoder.submit()
                check(fence.awaitCompletion(GpuFence.NO_TIMEOUT))
            }
            buffer.map(true, false).use { mapped ->
                val pixels = mapped.data()
                ByteArray(values.size) { pixels[4 * it] }
            }
        }

        fun create(model: Model, textures: GpuTextures, resources: GpuResources, world: Boolean): LayerBatch? {
            if (model.parts.size < MIN_DRAWS || !TextureArray.isSupported()) return null
            return Arena.ofConfined().use { arena ->
                val plan = LayerPlan.create(model, arena, MIN_DRAWS) ?: return null
                val sources = plan.maps.map { textures.view(it, Mipmaps.Content.OPAQUE) }
                optionalUpload("material layers") {
                    resources.allocate {
                        val layers = TextureArray.copyOf(sources) ?: return@allocate null
                        resources.track(layers)
                        val buffer = RenderSystem.getDevice().createBuffer({ "Material factors" }, GpuBuffer.USAGE_VERTEX, plan.factors)
                        val factors = resources.track(buffer).slice()
                        val codes = if (world && ShaderLoaders.irisLayers) {
                            optionalUpload("entity material codes") {
                                plan.entityCodes(model.parts) { bakeSmoothness(it, arena) }
                            }
                        } else null
                        LayerBatch(layers.view, factors, plan.ranges, codes)
                    }
                }
            }
        }
    }
}
