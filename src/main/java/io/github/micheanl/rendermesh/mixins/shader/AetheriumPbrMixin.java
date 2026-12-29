package io.github.micheanl.rendermesh.mixins.shader;

import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.micheanl.rendermesh.compat.AetheriumLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "dev.spacebod.aetherium.shaders.pbr.PbrTextures", remap = false)
abstract class AetheriumPbrMixin {
    @Inject(method = "view(Ldev/spacebod/aetherium/shaders/pbr/PbrKind;Lcom/mojang/renderpearl/api/textures/GpuTexture;)Lcom/mojang/renderpearl/api/textures/GpuTextureView;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void resolveMaterialMap(@Coerce Object kind, GpuTexture texture, CallbackInfoReturnable<GpuTextureView> callback) {
        if (kind instanceof Enum<?> channel) {
            var map = AetheriumLoader.view(texture, channel.name());
            if (map != null) callback.setReturnValue(map);
        }
    }
}
