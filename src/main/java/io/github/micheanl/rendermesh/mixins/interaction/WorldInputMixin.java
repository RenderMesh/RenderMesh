package io.github.micheanl.rendermesh.mixins.interaction;

import io.github.micheanl.rendermesh.world.ModelAction;
import io.github.micheanl.rendermesh.world.client.ClientModels;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.component.SwingAnimation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Minecraft.class, remap = false)
abstract class WorldInputMixin {
    @Shadow private int rightClickDelay;
    @Shadow protected int missTime;
    @Shadow public LocalPlayer player;
    @Shadow public MultiPlayerGameMode gameMode;

    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void rendermesh$use(CallbackInfo callback) {
        if (gameMode == null || gameMode.isDestroying() || !ClientModels.interact(ModelAction.USE)) return;
        rightClickDelay = 4;
        player.swing(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
        callback.cancel();
    }

    @Inject(method = "startAttack()Z", at = @At("HEAD"), cancellable = true)
    private void rendermesh$attack(CallbackInfoReturnable<Boolean> callback) {
        if (missTime > 0 || !ClientModels.interact(ModelAction.ATTACK)) return;
        player.swingAndResetAttackStrength(InteractionHand.MAIN_HAND, SwingAnimation.DEFAULT, false);
        callback.setReturnValue(true);
    }

    @Inject(method = "continueAttack(Z)V", at = @At("HEAD"), cancellable = true)
    private void rendermesh$hold(boolean held, CallbackInfo callback) {
        if (held && gameMode != null && ClientModels.target(ModelAction.ATTACK) != null) {
            gameMode.stopDestroyBlock();
            callback.cancel();
        }
    }

    @Inject(method = "pickBlockOrEntity()V", at = @At("HEAD"), cancellable = true)
    private void rendermesh$pick(CallbackInfo callback) {
        if (ClientModels.interact(ModelAction.PICK)) callback.cancel();
    }
}
