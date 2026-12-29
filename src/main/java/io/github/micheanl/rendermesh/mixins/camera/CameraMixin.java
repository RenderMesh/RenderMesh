package io.github.micheanl.rendermesh.mixins.camera;

import io.github.micheanl.rendermesh.camera.CameraControl;
import io.github.micheanl.rendermesh.camera.CameraHooks;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.Projection;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Camera.class, remap = false)
abstract class CameraMixin {
    @Shadow @Final private Projection projection;
    @Shadow private float fov;
    @Shadow private float hudFov;
    @Shadow private boolean detached;
    @Shadow protected abstract void setPosition(double x, double y, double z);
    @Shadow protected abstract void setRotation(float yaw, float pitch);
    @Unique private CameraControl cameraControl;
    @Unique private float cameraRoll;

    @ModifyArg(method = "setRotation", index = 2, at = @At(value = "INVOKE",
            target = "Lorg/joml/Quaternionf;rotationYXZ(FFF)Lorg/joml/Quaternionf;"))
    private float applyCameraRoll(float original) {
        return original + cameraRoll;
    }

    @Inject(method = "update", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;prepareCullFrustum()V"))
    private void updateCameraPose(DeltaTracker tracker, CallbackInfo callback) {
        if (!CameraHooks.active()) return;
        Camera camera = (Camera) (Object) this;
        if (camera.isPanoramicMode()) return;
        if (cameraControl == null) cameraControl = new CameraControl(camera);
        CameraControl control = cameraControl;
        CameraHooks.update(control, camera.getCameraEntityPartialTicks(tracker), hudFov);
        var position = camera.position();
        if (position.x != control.getX() || position.y != control.getY() || position.z != control.getZ()) {
            setPosition(control.getX(), control.getY(), control.getZ());
        }
        if (camera.yRot() != control.getYaw() || camera.xRot() != control.getPitch() || control.getRoll() != 0) {
            cameraRoll = (float) Math.toRadians(control.getRoll());
            try {
                setRotation(control.getYaw(), control.getPitch());
            } finally {
                cameraRoll = 0;
            }
        }
        if (fov != control.getFov()) {
            fov = Math.clamp(control.getFov(), 1f, 135f);
            projection.setupPerspective(projection.zNear(), projection.zFar(), fov, projection.width(), projection.height());
        }
        if (hudFov != control.getHudFov()) hudFov = Math.clamp(control.getHudFov(), 1f, 135f);
        detached = control.getDetached();
    }
}
