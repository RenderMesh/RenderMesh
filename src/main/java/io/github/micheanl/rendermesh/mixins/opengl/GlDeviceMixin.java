package io.github.micheanl.rendermesh.mixins.opengl;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.opengl.GlStateManager;
import io.github.micheanl.rendermesh.render.backend.opengl.GlTextureArray;
import java.nio.ByteBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import static org.lwjgl.opengl.GL43C.*;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlDevice", remap = false)
abstract class GlDeviceMixin {
    @Unique
    private static final String TEX_IMAGE_2D = "Lorg/lwjgl/opengl/GL33C;glTexImage2D(IIIIIIIILjava/nio/ByteBuffer;)V";

    @ModifyArg(method = "createTexture", at = @At(value = "INVOKE", target = TEX_IMAGE_2D), index = 3, require = 2)
    private int clampMipWidth(int width) {
        return Math.max(1, width);
    }

    @ModifyArg(method = "createTexture", at = @At(value = "INVOKE", target = TEX_IMAGE_2D), index = 4, require = 2)
    private int clampMipHeight(int height) {
        return Math.max(1, height);
    }

    @WrapWithCondition(method = "createTexture", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/opengl/GlStateManager;_bindTexture(I)V"))
    private boolean bindArray(GlStateManager state, int id, @Local(argsOnly = true, ordinal = 0) int usage) {
        if ((usage & GlTextureArray.ARRAY_USAGE) == 0 || !GlTextureArray.ALLOCATION.isBound()) return true;
        GlTextureArray.ALLOCATION.get().bind(state, id);
        return false;
    }

    @ModifyConstant(method = "createTexture", constant = @Constant(intValue = GL_TEXTURE_2D))
    private int arrayTarget(int target, @Local(argsOnly = true, ordinal = 0) int usage) {
        return (usage & GlTextureArray.ARRAY_USAGE) != 0 && GlTextureArray.ALLOCATION.isBound() ? GL_TEXTURE_2D_ARRAY : target;
    }

    @WrapWithCondition(method = "createTexture", at = @At(value = "INVOKE", target = TEX_IMAGE_2D, ordinal = 1))
    private boolean allocateArray(int target, int level, int format, int width, int height, int border,
                                  int external, int type, ByteBuffer pixels) {
        if (target != GL_TEXTURE_2D_ARRAY) return true;
        if (level == 0) {
            var allocation = GlTextureArray.ALLOCATION.get();
            glTexStorage3D(target, allocation.getLevels(), format, width, height, allocation.getLayers());
        }
        return false;
    }
}
