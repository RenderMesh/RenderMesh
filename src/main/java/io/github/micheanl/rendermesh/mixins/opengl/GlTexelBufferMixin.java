package io.github.micheanl.rendermesh.mixins.opengl;

import io.github.micheanl.rendermesh.render.backend.opengl.TexelBufferBinding;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.opengl.Uniform;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Uniform.Utb.class, remap = false)
abstract class GlTexelBufferMixin implements TexelBufferBinding {
    @Unique private @Nullable GpuBuffer attached;

    @Override
    public boolean replaceTexelBuffer(GpuBuffer buffer) {
        if (attached == buffer) return false;
        attached = buffer;
        return true;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void detach(CallbackInfo callback) {
        attached = null;
    }
}
