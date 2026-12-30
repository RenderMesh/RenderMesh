package io.github.micheanl.rendermesh.mixins.level;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Display;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Display.class, remap = false)
public interface DisplayAccess {
    @Accessor("DATA_SCALE_ID")
    static EntityDataAccessor<Vector3fc> rendermeshScale() {
        throw new AssertionError();
    }

    @Accessor("DATA_VIEW_RANGE_ID")
    static EntityDataAccessor<Float> rendermeshRange() {
        throw new AssertionError();
    }
}
