package io.github.micheanl.rendermesh.mixins.opengl;

import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.opengl.GlTextureView;
import io.github.micheanl.rendermesh.render.backend.opengl.GlTextureArray;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = GlTextureView.class, remap = false)
abstract class GlTextureViewMixin implements GlTextureArray.OwnedView {
    @Unique private GpuDeviceBackend renderMeshOwner;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void rememberDevice(@Coerce GpuDeviceBackend device, @Coerce Object texture, int base, int levels,
                                @Coerce Object cache, CallbackInfo callback) {
        renderMeshOwner = device;
    }

    @Override
    public boolean belongsTo(GpuDeviceBackend device) {
        return renderMeshOwner == device;
    }
}
