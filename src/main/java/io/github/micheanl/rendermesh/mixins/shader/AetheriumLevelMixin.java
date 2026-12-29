package io.github.micheanl.rendermesh.mixins.shader;

import dev.spacebod.aetherium.shaders.engine.ShaderPackEngine;
import io.github.micheanl.rendermesh.compat.AetheriumPass;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class AetheriumLevelMixin {
    @Inject(method = "render", at = @At("RETURN"))
    private void lightTransparentModels(CallbackInfo callback) {
        if ((Object) ShaderPackEngine.get() instanceof AetheriumPass pipeline) pipeline.finishMeshTranslucents();
    }
}
