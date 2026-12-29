package io.github.micheanl.rendermesh.mixins.opengl;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.micheanl.rendermesh.render.backend.opengl.GlTextureArray;
import io.github.micheanl.rendermesh.render.backend.opengl.TexelBufferBinding;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import com.mojang.renderpearl.backend.opengl.GlTextureView;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.opengl.Uniform;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import static org.lwjgl.opengl.GL33C.*;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlCommandEncoder", remap = false)
abstract class GlCommandEncoderMixin {
    @WrapWithCondition(method = "setupDraw", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL33C;glTexBuffer(III)V"))
    private boolean needsAttachment(int target, int format, int handle,
                                    @Local(name = "dirtyUniform") Uniform uniform,
                                    @Local(name = "bufferView") GpuBufferSlice view) {
        return TexelBufferBinding.needsAttachment(uniform, view.buffer());
    }

    @ModifyConstant(method = "setupDraw", constant = @Constant(intValue = GL_TEXTURE_2D, ordinal = 0))
    private int samplerTarget(int target, @Local(name = "textureView") GlTextureView view) {
        int usage = ((GpuTextureView) view).texture().usage();
        return (usage & GlTextureArray.ARRAY_USAGE) != 0 ? GL_TEXTURE_2D_ARRAY : target;
    }

    @WrapWithCondition(method = "setupDraw", at = @At(value = "INVOKE", ordinal = 0,
            target = "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;_bindTexture(I)V"))
    private boolean bindSamplerTexture(GlStateManager state, int id, @Local(name = "target") int target) {
        if (target != GL_TEXTURE_2D_ARRAY) return true;
        glBindTexture(target, id);
        return false;
    }
}
