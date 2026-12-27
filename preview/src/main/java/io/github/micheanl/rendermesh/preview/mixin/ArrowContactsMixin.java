package io.github.micheanl.rendermesh.preview.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.micheanl.rendermesh.preview.physics.WorldContacts;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AbstractArrow.class)
abstract class ArrowContactsMixin {
    @WrapOperation(
        method = "tick",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;clipIncludingBorder(Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;")
    )
    private BlockHitResult collideWithModels(Level level, ClipContext ray, Operation<BlockHitResult> original) {
        return WorldContacts.trace(level, ray, original.call(level, ray));
    }

    @Inject(method = "shouldFall", at = @At("RETURN"), cancellable = true)
    private void resolveModelSupport(CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && WorldContacts.supports((AbstractArrow)(Object)this)) cir.setReturnValue(false);
    }
}
