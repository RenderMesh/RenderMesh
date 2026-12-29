package io.github.micheanl.rendermesh.hooks.collision;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.micheanl.rendermesh.minecraft.ArrowAccess;
import io.github.micheanl.rendermesh.minecraft.ModelCollisions;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = AbstractArrow.class, remap = false)
abstract class AbstractArrowMixin implements ArrowAccess {
    @Unique private static final String RENDERMESH_SUPPORT = "rendermesh:model_support";
    @Unique private boolean rendermesh$supported;
    @Shadow private BlockState lastState;
    @Shadow protected abstract boolean isInGround();
    @Shadow protected abstract void setInGround(boolean value);
    @Shadow private void setPierceLevel(byte level) { throw new AssertionError(); }
    @Shadow private void resetPiercedEntities() { throw new AssertionError(); }

    @ModifyExpressionValue(method = "tick()V", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/Level;clipIncludingBorder("
                    + "Lnet/minecraft/world/level/ClipContext;)Lnet/minecraft/world/phys/BlockHitResult;"))
    private BlockHitResult rendermesh$trace(BlockHitResult vanilla) {
        return (BlockHitResult) ModelCollisions.trace((AbstractArrow) (Object) this, vanilla);
    }

    @Inject(method = "tick()V", at = @At("HEAD"))
    private void rendermesh$checkSupport(CallbackInfo callback) {
        if (!rendermesh$supported) return;
        AbstractArrow arrow = (AbstractArrow) (Object) this;
        if (!isInGround() || arrow.isNoPhysics()) {
            rendermesh$supported = false;
        } else if (!arrow.level().isClientSide()
                && ModelCollisions.shapes(arrow.level(), arrow.getBoundingBox().inflate(1e-5), null).isEmpty()) {
            rendermesh$supported = false;
            lastState = null;
        }
    }

    @Inject(method = "addAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueOutput;)V", at = @At("TAIL"))
    private void rendermesh$saveSupport(ValueOutput output, CallbackInfo callback) {
        if (rendermesh$supported && isInGround()) output.putBoolean(RENDERMESH_SUPPORT, true);
    }

    @Inject(method = "readAdditionalSaveData(Lnet/minecraft/world/level/storage/ValueInput;)V", at = @At("TAIL"))
    private void rendermesh$loadSupport(ValueInput input, CallbackInfo callback) {
        rendermesh$supported = isInGround() && input.getBooleanOr(RENDERMESH_SUPPORT, false);
    }

    @Override
    public void rendermeshLand() {
        AbstractArrow arrow = (AbstractArrow) (Object) this;
        var pos = arrow.blockPosition();
        lastState = arrow.level().isLoaded(pos) ? arrow.level().getBlockState(pos) : null;
        arrow.setDeltaMovement(Vec3.ZERO);
        setInGround(true);
        rendermesh$supported = true;
        arrow.shakeTime = 7;
        arrow.setCritArrow(false);
        setPierceLevel((byte) 0);
        resetPiercedEntities();
    }
}
