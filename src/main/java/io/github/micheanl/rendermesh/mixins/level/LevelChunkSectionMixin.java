package io.github.micheanl.rendermesh.mixins.level;

import io.github.micheanl.rendermesh.render.level.SectionVersion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = LevelChunkSection.class, remap = false)
abstract class LevelChunkSectionMixin implements SectionVersion {
    @Unique private int blockRevision;

    @Override
    public int blockRevision() {
        return blockRevision;
    }

    @Inject(method = "setBlockState(IIILnet/minecraft/world/level/block/state/BlockState;Z)Lnet/minecraft/world/level/block/state/BlockState;", at = @At("RETURN"))
    private void recordBlockChange(CallbackInfoReturnable<BlockState> callback) {
        blockRevision++;
    }

    @Inject(method = {"read", "readBiomes"}, at = @At("RETURN"))
    private void recordSectionReplacement(CallbackInfo callback) {
        blockRevision++;
    }
}
