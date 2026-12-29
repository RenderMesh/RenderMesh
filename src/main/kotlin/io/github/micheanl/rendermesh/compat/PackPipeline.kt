package io.github.micheanl.rendermesh.compat

import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget
import net.minecraft.client.Minecraft

internal interface PackPipeline {
    fun getSunPathRotation(): Float
    fun meshEncoding(): SceneEncoding?
    fun meshTarget(): SceneTarget?

    companion object {
        @JvmStatic
        fun awaiting(pipeline: PackPipeline) = ClientEntrypoint.scene.awaiting(pipeline)

        @JvmStatic
        fun opaque(pipeline: PackPipeline): Boolean {
            val scene = ClientEntrypoint.scene
            if (!scene.awaiting(pipeline)) return false
            val renderer = Minecraft.getInstance().gameRenderer
            val state = renderer.gameRenderState()
            return scene.drawPackSolid(pipeline, state.levelRenderState, state.optionsRenderState, renderer.levelLightmap())
        }

        @JvmStatic
        fun translucent(pipeline: PackPipeline) {
            val scene = ClientEntrypoint.scene
            if (!scene.awaiting(pipeline)) return
            val renderer = Minecraft.getInstance().gameRenderer
            scene.finishPack(pipeline, renderer.gameRenderState().levelRenderState, renderer.levelLightmap())
        }
    }
}
