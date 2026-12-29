package io.github.micheanl.rendermesh.mixins.opengl;

import io.github.micheanl.rendermesh.material.TextureSampler;
import io.github.micheanl.rendermesh.render.texture.MaterialSamplers;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static org.lwjgl.opengl.GL33C.*;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlSampler", remap = false)
abstract class GlSamplerMixin {
    @Shadow @Final private int id;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void applyMaterialSampler(CallbackInfo callback) {
        if (!MaterialSamplers.OVERRIDE.isBound()) return;
        var state = MaterialSamplers.OVERRIDE.get();
        if (state.getWrapU() == TextureSampler.Wrap.MIRROR) glSamplerParameteri(id, GL_TEXTURE_WRAP_S, GL_MIRRORED_REPEAT);
        if (state.getWrapV() == TextureSampler.Wrap.MIRROR) glSamplerParameteri(id, GL_TEXTURE_WRAP_T, GL_MIRRORED_REPEAT);
        if (state.getMipFilter() == TextureSampler.Filter.NEAREST) {
            int filter = state.getMinFilter() == TextureSampler.Filter.NEAREST ? GL_NEAREST_MIPMAP_NEAREST : GL_LINEAR_MIPMAP_NEAREST;
            glSamplerParameteri(id, GL_TEXTURE_MIN_FILTER, filter);
        }
    }
}
