package io.github.micheanl.rendermesh.preview.mixin;

import io.github.micheanl.rendermesh.preview.physics.WorldContacts;
import java.util.List;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Entity.class)
abstract class PlayerContactsMixin {
    @Inject(
        method = "collectCollidersIgnoringWorldBorder(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/level/Level;Ljava/util/List;Lnet/minecraft/world/phys/AABB;)Ljava/util/List;",
        at = @At("RETURN"),
        cancellable = true
    )
    private static void resolveModelContact(
        Entity entity, Level level, List<VoxelShape> entities, AABB bounds, CallbackInfoReturnable<List<VoxelShape>> cir
    ) {
        var before = cir.getReturnValue();
        var result = WorldContacts.append(entity, level, bounds, before);
        if (result != before) cir.setReturnValue(result);
    }
}
