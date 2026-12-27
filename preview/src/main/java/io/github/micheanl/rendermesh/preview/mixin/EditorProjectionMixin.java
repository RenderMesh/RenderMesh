package io.github.micheanl.rendermesh.preview.mixin;

import com.mojang.blaze3d.ProjectionType;
import io.github.micheanl.rendermesh.preview.editor.EditorScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(value = GameRenderer.class, remap = false)
abstract class EditorProjectionMixin {
    @ModifyArg(method = "renderLevel", index = 1, at = @At(value = "INVOKE",
            target = "Lcom/mojang/blaze3d/systems/RenderSystem;setProjectionMatrix(Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;Lcom/mojang/blaze3d/ProjectionType;)V"))
    private ProjectionType editorProjection(ProjectionType type) {
        var client = Minecraft.getInstance();
        return client.gui.screen() instanceof EditorScreen editor && editor.getScene().getLevel() == client.level
            && !client.gameRenderer.mainCamera().isPanoramicMode() && editor.getViewCamera().getOrthographic()
            ? ProjectionType.ORTHOGRAPHIC : type;
    }
}
