package io.github.micheanl.rendermesh.compat

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.RenderPassDescriptor
import com.mojang.renderpearl.api.pipeline.ColorTargetState
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.GpuTexture
import com.mojang.renderpearl.api.textures.GpuTextureView

internal enum class PackAttachments(private vararg val outputs: String) {
    NONE,
    BSL_MASK("RM_BSL_MASK"),
    BSL_DISTORTION("RM_BSL_DISTORTION"),
    BSL("RM_BSL_MASK", "RM_BSL_DISTORTION"),
    COMPLEMENTARY_MASK("RM_COMP_MASK"),
    COMPLEMENTARY_REFLECTION("RM_COMP_REFLECTION"),
    COMPLEMENTARY("RM_COMP_MASK", "RM_COMP_REFLECTION");

    val count get() = outputs.size

    fun define(builder: RenderPipeline.Builder) {
        for (i in outputs.indices) {
            builder.withShaderDefine(outputs[i], i + 1)
            builder.withColorTargetState(i + 1, ColorTargetState.DEFAULT)
        }
    }

    companion object {
        fun resolve(
            bsl: Boolean, color: GpuTextureView, depth: GpuTextureView, view: (Int) -> GpuTextureView?,
        ): PackTargets {
            fun usable(candidate: GpuTextureView): Boolean {
                if (candidate.isClosed || candidate.baseMipLevel() != 0 || candidate.mipLevels() != 1) return false
                val texture = candidate.texture()
                return !texture.isClosed && texture !== color.texture() && texture !== depth.texture() &&
                    texture.usage() and GpuTexture.USAGE_RENDER_ATTACHMENT != 0 &&
                    candidate.getWidth(0) == color.getWidth(0) && candidate.getHeight(0) == color.getHeight(0)
            }
            val maskIndex = if (bsl) 3 else 6
            val detailIndex = if (bsl) 6 else 4
            val mask = view(maskIndex)?.takeIf {
                usable(it) && it.texture().format in maskFormats
            }
            val detail = view(detailIndex)?.takeIf {
                usable(it) && it.texture() !== mask?.texture() &&
                    (if (bsl) it.texture().format in distortionFormats else it.texture().format in reflectionFormats)
            }
            val slots = when {
                mask == null && detail == null -> NONE
                mask == null -> if (bsl) BSL_DISTORTION else COMPLEMENTARY_REFLECTION
                detail == null -> if (bsl) BSL_MASK else COMPLEMENTARY_MASK
                bsl -> BSL
                else -> COMPLEMENTARY
            }
            var written = 1
            if (mask != null) written = written or (1 shl maskIndex)
            if (detail != null) written = written or (1 shl detailIndex)
            return PackTargets(slots, color, depth, listOfNotNull(mask, detail), written)
        }

        private val maskFormats = setOf(GpuFormat.RGB8_UNORM, GpuFormat.RGBA8_UNORM)
        private val distortionFormats = setOf(GpuFormat.RGBA16_UNORM, GpuFormat.RGBA16_FLOAT)
        private val reflectionFormats = setOf(GpuFormat.RGBA8_SNORM, GpuFormat.RGBA16_FLOAT)
    }
}

internal class PackTargets(
    val attachments: PackAttachments,
    val color: GpuTextureView,
    val depth: GpuTextureView,
    private val auxiliary: List<GpuTextureView>,
    val writtenTargets: Int,
) {
    private val layout: RenderPassLayout

    init {
        require(attachments.count == auxiliary.size)
        val formats = buildList {
            add(color.texture().format)
            for (view in auxiliary) add(view.texture().format)
            add(depth.texture().format)
        }
        layout = layouts.getOrPut(formats) {
            RenderPassLayout.simple("Shader pack models", formats.first(), *formats.drop(1).toTypedArray())
        }
    }

    fun descriptor(label: String): RenderPassDescriptor = RenderPassDescriptor.builder({ label }, layout).apply {
        withAttachment(color)
        for (view in auxiliary) withAttachment(view)
        withAttachment(depth)
    }.build()

    private companion object {
        val layouts = mutableMapOf<List<GpuFormat>, RenderPassLayout>()
    }
}
