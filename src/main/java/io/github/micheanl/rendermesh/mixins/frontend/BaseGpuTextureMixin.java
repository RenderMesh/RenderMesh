package io.github.micheanl.rendermesh.mixins.frontend;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.common.BaseGpuTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = BaseGpuTexture.class, remap = false)
abstract class BaseGpuTextureMixin {
    @ModifyReturnValue(method = {"getWidth", "getHeight"}, at = @At("RETURN"))
    private int clampMipDimension(int size) {
        return Math.max(1, size);
    }
}
