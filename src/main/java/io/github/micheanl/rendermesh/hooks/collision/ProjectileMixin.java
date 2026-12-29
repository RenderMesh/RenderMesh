package io.github.micheanl.rendermesh.hooks.collision;

import io.github.micheanl.rendermesh.minecraft.ModelCollisions;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileDeflection;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Projectile.class, remap = false)
abstract class ProjectileMixin {
    @Inject(method = "hitTargetOrDeflectSelf(Lnet/minecraft/world/phys/HitResult;)"
            + "Lnet/minecraft/world/entity/projectile/ProjectileDeflection;", at = @At("HEAD"), cancellable = true)
    private void rendermesh$impact(HitResult hit, CallbackInfoReturnable<ProjectileDeflection> callback) {
        ProjectileDeflection response = ModelCollisions.impact((Projectile) (Object) this, hit);
        if (response != null) callback.setReturnValue(response);
    }
}
