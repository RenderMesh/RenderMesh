package io.github.micheanl.rendermesh.preview.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.micheanl.rendermesh.preview.viewport.EditorCamera;
import io.github.micheanl.rendermesh.preview.editor.EditorScreen;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = Camera.class, remap = false)
abstract class EditorCameraMixin {
    @Shadow @Final private Minecraft minecraft;
    @Shadow private float depthFar;
    @Shadow public abstract Matrix4f getViewRotationMatrix(Matrix4f out);

    @Unique
    private EditorCamera editorCamera() {
        if (minecraft.gui == null || !(minecraft.gui.screen() instanceof EditorScreen editor)) return null;
        Camera camera = (Camera) (Object) this;
        return camera == minecraft.gameRenderer.mainCamera() && !camera.isPanoramicMode()
            && editor.getScene().getLevel() == minecraft.level ? editor.getViewCamera() : null;
    }

    @Inject(method = "extractRenderState", at = @At("RETURN"))
    private void projectEditorView(CameraRenderState state, DeltaTracker tracker, CallbackInfo ci) {
        var view = editorCamera();
        if (view != null) view.projection(state.projectionMatrix, depthFar, false);
    }

    @ModifyExpressionValue(method = "createCullFrustum", at = @At(value = "INVOKE",
            target = "Lorg/joml/Matrix4f;perspective(FFFFZ)Lorg/joml/Matrix4f;"))
    private Matrix4f projectCullingVolume(Matrix4f matrix) {
        var view = editorCamera();
        if (view != null) view.projection(matrix, depthFar, true);
        return matrix;
    }

    @Inject(method = "getViewRotationProjectionMatrix", at = @At("HEAD"), cancellable = true)
    private void projectEditorPoint(Matrix4f out, CallbackInfoReturnable<Matrix4f> ci) {
        var view = editorCamera();
        if (view != null && view.projection(out, depthFar, false)) {
            ci.setReturnValue(out.mul(getViewRotationMatrix(new Matrix4f())));
        }
    }
}
