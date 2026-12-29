package io.github.micheanl.rendermesh.mixins.camera;

import io.github.micheanl.rendermesh.camera.LevelProjection;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.state.GameRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GameRenderer.class, remap = false)
abstract class GameRendererMixin {
    @Shadow public abstract GameRenderState gameRenderState();

    @ModifyArg(method = "renderLevel()V", index = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)"
                    + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f rendermesh$captureProjection(Matrix4f projection) {
        LevelProjection.INSTANCE.capture(gameRenderState().levelRenderState.cameraRenderState, projection);
        return projection;
    }

    @Inject(method = "renderLevel()V", at = @At("RETURN"))
    private void rendermesh$releaseProjection(CallbackInfo callback) {
        LevelProjection.INSTANCE.clear();
    }
}
