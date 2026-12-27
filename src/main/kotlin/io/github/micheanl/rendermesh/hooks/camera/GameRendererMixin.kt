package io.github.micheanl.rendermesh.hooks.camera

import io.github.micheanl.rendermesh.camera.LevelProjection
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.state.GameRenderState
import org.joml.Matrix4f
import org.spongepowered.asm.mixin.Mixin
import org.spongepowered.asm.mixin.Shadow
import org.spongepowered.asm.mixin.injection.At
import org.spongepowered.asm.mixin.injection.Inject
import org.spongepowered.asm.mixin.injection.ModifyArg
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo

@Mixin(GameRenderer::class, remap = false)
internal abstract class GameRendererMixin {
    @Shadow
    abstract fun gameRenderState(): GameRenderState

    @ModifyArg(method = ["renderLevel"], index = 0, at = [At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)" +
            "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;")])
    private fun captureLevelProjection(projection: Matrix4f): Matrix4f {
        LevelProjection.capture(gameRenderState().levelRenderState.cameraRenderState, projection)
        return projection
    }

    @Inject(method = ["renderLevel"], at = [At("RETURN")])
    private fun releaseLevelProjection(callback: CallbackInfo) {
        LevelProjection.clear()
    }
}
