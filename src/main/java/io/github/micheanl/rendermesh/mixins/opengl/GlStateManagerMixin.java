package io.github.micheanl.rendermesh.mixins.opengl;

import com.mojang.renderpearl.backend.opengl.GlStateManager;
import org.lwjgl.opengl.GL33C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(value = GlStateManager.class, remap = false)
abstract class GlStateManagerMixin {
    @ModifyArg(method = "<init>", index = 1, at = @At(value = "INVOKE",
            target = "Ljava/util/stream/IntStream;range(II)Ljava/util/stream/IntStream;"))
    private static int textureUnits(int minimum) {
        return Math.max(minimum, GL33C.glGetInteger(GL33C.GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS));
    }
}
