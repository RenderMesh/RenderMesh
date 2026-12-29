package io.github.micheanl.rendermesh.hooks.collision;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.micheanl.rendermesh.minecraft.ModelCollisions;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = ServerGamePacketListenerImpl.class, remap = false)
abstract class ServerMovementMixin {
    @WrapOperation(method = "isEntityCollidingWithAnythingNew(Lnet/minecraft/world/level/LevelReader;"
            + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;DDD)Z",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/LevelReader;getPreMoveCollisions("
                    + "Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;"
                    + "Lnet/minecraft/world/phys/Vec3;)Ljava/lang/Iterable;"))
    private Iterable<VoxelShape> rendermesh$validate(LevelReader level, Entity entity, AABB area, Vec3 previous,
                                                    Operation<Iterable<VoxelShape>> original) {
        Iterable<VoxelShape> existing = original.call(level, entity, area, previous);
        if (entity.noPhysics || entity.isSpectator() || entity instanceof Projectile) return existing;
        return ModelCollisions.appendPreMove(level, area, existing);
    }
}
