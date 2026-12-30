package io.github.micheanl.rendermesh.bootstrap

import io.github.micheanl.rendermesh.camera.GameCamera
import io.github.micheanl.rendermesh.ffm.RigidWorld
import io.github.micheanl.rendermesh.render.EntityFeature
import io.github.micheanl.rendermesh.render.GuiModelRenderer
import io.github.micheanl.rendermesh.render.backend.compute.GpuCloth
import io.github.micheanl.rendermesh.render.backend.compute.GpuRig
import io.github.micheanl.rendermesh.scene.RenderScene
import io.github.micheanl.rendermesh.simulation.cloth.ClothSimulation
import io.github.micheanl.rendermesh.world.client.ClientModels
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents

object ClientEntrypoint : ClientModInitializer {
    @JvmField
    val scene = RenderScene(world = true)

    override fun onInitializeClient() {
        ClothSimulation.accelerator = GpuCloth::create
        RigidWorld.accelerator = GpuRig::create
        EntityFeature.register()
        PictureInPictureRendererRegistry.register { GuiModelRenderer() }
        ClientModels.register(scene)
        LevelExtractionEvents.END_EXTRACTION.register {
            ClientModels.extract(it.level(), it.levelState())
            scene.extract(it)
        }
        LevelRenderEvents.COLLECT_SUBMITS.register {
            if (GameCamera.capture(it.levelState().cameraRenderState)) scene.collect(it)
        }
        LevelRenderEvents.BEFORE_RENDER_PASS.register {
            if (GameCamera.current == null) return@register
            val renderer = it.gameRenderer()
            scene.prepare(it.levelState(), renderer.gameRenderState().optionsRenderState, !renderer.useImprovedTransparency())
        }
        LevelRenderEvents.AFTER_SOLID_FEATURES.register {
            if (GameCamera.current != null) scene.drawSolid(it.renderPass(), it.gameRenderer().levelLightmap())
        }
        LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register {
            if (GameCamera.current != null) scene.drawTranslucent(it.renderPass(), it.oitStage(), it.gameRenderer().levelLightmap())
        }
        LevelRenderEvents.AFTER_RENDER_PASS.register {
            if (GameCamera.current == null) return@register
            val renderer = it.gameRenderer()
            if (scene.hasTransmission) {
                scene.drawTransmission(renderer.mainRenderTarget(), renderer.levelLightmap())
            }
            scene.capture(it.levelState(), renderer.mainRenderTarget())
        }
        ClientLifecycleEvents.CLIENT_STOPPING.register { scene.close() }
    }
}
