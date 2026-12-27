package io.github.micheanl.rendermesh.tools.benchmark.mixin;

import io.github.micheanl.rendermesh.tools.benchmark.FrameTiming;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.irisshaders.iris.backend.ForwardingRenderPass", remap = false)
abstract class DrawCounter {
    @Inject(method = "drawIndexed(IIIII)V", at = @At("HEAD"))
    private void draw(int count, int instances, int first, int offset, int base, CallbackInfo callback) {
        FrameTiming.draw(count, instances);
    }
}
