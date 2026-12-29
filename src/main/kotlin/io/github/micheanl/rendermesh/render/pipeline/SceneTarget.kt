package io.github.micheanl.rendermesh.render.pipeline

import com.mojang.blaze3d.pipeline.RenderPipeline
import com.mojang.blaze3d.pipeline.RenderTarget
import io.github.micheanl.rendermesh.compat.PackAttachments
import io.github.micheanl.rendermesh.compat.PackTargets
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.pipeline.RenderPassLayout
import com.mojang.renderpearl.api.textures.GpuTextureView
import java.util.Optional
import java.util.OptionalDouble
import net.minecraft.client.renderer.RenderPassLayouts

internal enum class SceneEncoding {
    SRGB, SQUARE, LINEAR, GAMMA;

    fun configure(builder: RenderPipeline.Builder) {
        builder.withShaderDefine("PACK_$name")
        if (this == LINEAR || this == SQUARE) builder.withShaderDefine("BSL_SCENE")
    }

    companion object {
        fun detect(entities: String?): SceneEncoding? {
            if (entities == null) return null
            return when {
                "GetLighting(albedo.rgb, shadow," in entities && "newNormal" in entities ->
                    if ("albedo.rgb = sqrt(max(albedo.rgb" in entities) SQUARE else LINEAR
                "DoLighting(color, shadowMult," in entities && "normalM" in entities -> GAMMA
                else -> null
            }
        }
    }
}

internal class SceneTarget private constructor(
    val color: GpuTextureView, val depth: GpuTextureView, val encoding: SceneEncoding, private val pack: PackTargets?,
) {
    constructor(target: PackTargets, encoding: SceneEncoding) : this(target.color, target.depth, encoding, target)
    val attachments = pack?.attachments ?: PackAttachments.NONE

    constructor(target: RenderTarget) : this(
        requireNotNull(target.colorTextureView), requireNotNull(target.depthTextureView), SceneEncoding.SRGB, null,
    )

    private val format = color.texture().format
    val colorLayout: RenderPassLayout = if (encoding == SceneEncoding.SRGB) RenderPassLayouts.COLOR_ONLY else
        colorLayouts.getOrPut(format) { RenderPassLayout.simple("Pack light", format, 1) }

    fun pass(encoder: CommandEncoder, name: String) =
        if (pack != null) encoder.createRenderPass(pack.descriptor(name))
        else encoder.createRenderPass({ name }, RenderPassLayouts.COLOR_DEPTH, color, Optional.empty(), depth, OptionalDouble.empty())

    companion object {
        private val colorLayouts = mutableMapOf<GpuFormat, RenderPassLayout>()
    }
}
