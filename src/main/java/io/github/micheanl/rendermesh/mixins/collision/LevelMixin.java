package io.github.micheanl.rendermesh.mixins.collision;

import io.github.micheanl.rendermesh.world.CollisionAccess;
import io.github.micheanl.rendermesh.world.ModelCollisions;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(value = Level.class, remap = false)
abstract class LevelMixin implements CollisionAccess {
    @Unique private ModelCollisions rendermesh$collisions;

    @Override
    public ModelCollisions rendermeshCollisions(boolean create) {
        if (create && rendermesh$collisions == null) rendermesh$collisions = new ModelCollisions();
        return rendermesh$collisions;
    }
}
