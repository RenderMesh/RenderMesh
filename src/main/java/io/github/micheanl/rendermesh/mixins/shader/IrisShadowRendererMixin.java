package io.github.micheanl.rendermesh.mixins.shader;

import io.github.micheanl.rendermesh.compat.IrisShadows;
import net.minecraft.client.renderer.SubmitNodeStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.shadows.ShadowRenderer", remap = false)
abstract class IrisShadowRendererMixin {
    @Inject(method = "extractVisibleEntities(Lnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/culling/Frustum;"
            + "Lnet/minecraft/client/DeltaTracker;Lnet/minecraft/client/renderer/state/level/LevelRenderState;)V",
            at = @At("HEAD"), require = 0)
    private void includeModelEntities(CallbackInfo callback) {
        IrisShadows.includeEntities();
    }

    @ModifyArg(method = "renderShadowPass(Lnet/irisshaders/iris/mixin/LevelRendererAccessor;Lnet/minecraft/client/Camera;"
            + "Lnet/minecraft/client/renderer/state/level/CameraRenderState;Z)V", index = 0, require = 0, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"))
    private SubmitNodeStorage submitModelShadows(SubmitNodeStorage collector) {
        IrisShadows.submit(collector);
        return collector;
    }
}
