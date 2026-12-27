package io.github.micheanl.rendermesh.preview.mixin;

import io.github.micheanl.rendermesh.preview.HeldItemState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemModelResolver.class)
abstract class ItemResolveMixin {
    @Inject(method = "updateForTopItem", at = @At("RETURN"))
    private void rememberHeldModel(
        ItemStackRenderState state, ItemStack stack, ItemDisplayContext context,
        Level level, ItemOwner owner, int seed, CallbackInfo ci
    ) {
        if (stack.isEmpty()) return;
        if (!context.firstPerson() && context != ItemDisplayContext.THIRD_PERSON_LEFT_HAND
            && context != ItemDisplayContext.THIRD_PERSON_RIGHT_HAND) return;
        if (!context.firstPerson() && (owner == null || owner != Minecraft.getInstance().player)) return;
        ((HeldItemState) state).rememberItem(stack.getItem());
    }
}
