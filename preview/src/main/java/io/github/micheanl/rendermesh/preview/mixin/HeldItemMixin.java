package io.github.micheanl.rendermesh.preview.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.micheanl.rendermesh.preview.HeldItemState;
import io.github.micheanl.rendermesh.preview.PreviewClient;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemStackRenderState.class)
abstract class HeldItemMixin implements HeldItemState {
    @Shadow ItemDisplayContext displayContext;
    @Unique private Item heldModelItem;

    @Override
    public void rememberItem(Item item) {
        heldModelItem = item;
    }

    @Inject(method = "clear", at = @At("HEAD"))
    private void clearHeldItem(CallbackInfo ci) {
        heldModelItem = null;
    }

    @Inject(method = "submit", at = @At("HEAD"), cancellable = true)
    private void renderHeldModel(
        PoseStack poses, SubmitNodeCollector collector, int light, int overlay, int outline, CallbackInfo ci
    ) {
        if (heldModelItem != null && PreviewClient.submitHeld(heldModelItem, displayContext, poses, collector, light, overlay)) {
            ci.cancel();
        }
    }
}
