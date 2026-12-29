package io.github.micheanl.rendermesh.hooks.collision;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.micheanl.rendermesh.minecraft.ModelCollisions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.HitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = ProjectileUtil.class, remap = false)
abstract class ProjectileUtilMixin {
    @ModifyReturnValue(method = {
            "getHitResultOnMoveVector(Lnet/minecraft/world/entity/Entity;Ljava/util/function/Predicate;)"
                    + "Lnet/minecraft/world/phys/HitResult;",
            "getHitResultOnMoveVector(Lnet/minecraft/world/entity/Entity;Ljava/util/function/Predicate;"
                    + "Lnet/minecraft/world/level/ClipContext$Block;)Lnet/minecraft/world/phys/HitResult;"
    }, at = @At("RETURN"), require = 2)
    private static HitResult rendermesh$trace(HitResult vanilla, Entity entity) {
        return entity instanceof Projectile projectile ? ModelCollisions.trace(projectile, vanilla) : vanilla;
    }
}
