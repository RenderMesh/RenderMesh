package io.github.micheanl.rendermesh.hooks.collision;

import com.llamalad7.mixinextras.sugar.Local;
import io.github.micheanl.rendermesh.minecraft.ModelCollisions;
import net.minecraft.world.entity.projectile.LlamaSpit;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = LlamaSpit.class, remap = false)
abstract class LlamaSpitMixin {
    @Inject(method = "tick()V", cancellable = true, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/projectile/LlamaSpit;hitTargetOrDeflectSelf("
                    + "Lnet/minecraft/world/phys/HitResult;)Lnet/minecraft/world/entity/projectile/ProjectileDeflection;"))
    private void rendermesh$impact(CallbackInfo callback, @Local HitResult result) {
        if (ModelCollisions.impact((LlamaSpit) (Object) this, result) != null) callback.cancel();
    }
}
