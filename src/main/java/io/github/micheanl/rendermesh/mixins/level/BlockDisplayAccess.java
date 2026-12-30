package io.github.micheanl.rendermesh.mixins.level;

import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.Display;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = Display.BlockDisplay.class, remap = false)
public interface BlockDisplayAccess {
    @Accessor("DATA_BLOCK_STATE_ID")
    static EntityDataAccessor<BlockState> rendermeshState() {
        throw new AssertionError();
    }
}
