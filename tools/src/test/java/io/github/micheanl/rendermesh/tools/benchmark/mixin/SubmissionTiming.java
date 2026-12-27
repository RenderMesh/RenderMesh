package io.github.micheanl.rendermesh.tools.benchmark.mixin;

import io.github.micheanl.rendermesh.render.EntityFeature;
import io.github.micheanl.rendermesh.tools.benchmark.FrameTiming;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = EntityFeature.class, remap = false)
abstract class SubmissionTiming {
    @Inject(method = "prepareGroup", at = @At("HEAD"))
    private void prepare(CallbackInfo callback) {
        FrameTiming.begin(false);
    }

    @Inject(method = "executeGroup", at = @At("HEAD"))
    private void execute(CallbackInfo callback) {
        FrameTiming.begin(true);
    }

    @Inject(method = {"prepareGroup", "executeGroup"}, at = @At("RETURN"))
    private void finish(CallbackInfo callback) {
        FrameTiming.end();
    }
}
