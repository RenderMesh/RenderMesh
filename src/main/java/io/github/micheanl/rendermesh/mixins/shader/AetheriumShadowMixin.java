package io.github.micheanl.rendermesh.mixins.shader;

import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.micheanl.rendermesh.compat.AetheriumLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Pseudo
@Mixin(targets = "dev.spacebod.aetherium.shaders.engine.ShadowFrame", remap = false)
abstract class AetheriumShadowMixin {
    @ModifyArg(method = {"drawTerrain", "drawEntities"}, index = 1, require = 2, at = @At(value = "INVOKE",
            target = "Ldev/spacebod/aetherium/shaders/engine/EntityPhases;drawTranslucentEntities("
                    + "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"
                    + "Lcom/mojang/renderpearl/api/commands/RenderPass;)V"))
    private RenderPass drawMeshShadows(RenderPass pass) {
        AetheriumLoader.drawShadows(pass);
        return pass;
    }
}
