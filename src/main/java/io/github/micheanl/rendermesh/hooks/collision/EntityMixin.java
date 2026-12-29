package io.github.micheanl.rendermesh.hooks.collision;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.micheanl.rendermesh.minecraft.ModelCollisions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

@Mixin(value = Entity.class, remap = false)
abstract class EntityMixin {
    @Unique
    private static boolean rendermesh$collidable(Entity entity) {
        return !entity.noPhysics && !(entity instanceof Projectile) && !entity.isSpectator();
    }

    @WrapOperation(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/Level;getEntityCollisions("
                    + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;"))
    private List<VoxelShape> rendermesh$colliders(Level level, Entity entity, AABB area,
                                                 Operation<List<VoxelShape>> original) {
        List<VoxelShape> existing = original.call(level, entity, area);
        return rendermesh$collidable(entity) ? ModelCollisions.append(entity, area, existing) : existing;
    }

    @ModifyReturnValue(method = "collide(Lnet/minecraft/world/phys/Vec3;)Lnet/minecraft/world/phys/Vec3;",
            at = @At("RETURN"))
    private Vec3 rendermesh$contact(Vec3 resolved, Vec3 requested) {
        Entity entity = (Entity) (Object) this;
        if ((requested.x != resolved.x || requested.y != resolved.y || requested.z != resolved.z)
                && rendermesh$collidable(entity)) {
            ModelCollisions.contact(entity, requested, resolved);
        }
        return resolved;
    }
}
