package io.github.micheanl.rendermesh.mixins.opengl;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint;
import net.minecraft.client.renderer.DynamicGpuData;
import net.minecraft.client.renderer.DynamicGpuDataStorage;
import net.minecraft.client.renderer.DynamicGpuDataStorageMapped;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL45C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

@Mixin(value = DynamicGpuDataStorageMapped.class, remap = false)
abstract class TransformUploadMixin {
    @Unique private ByteBuffer staging;
    @Unique private boolean uploading;

    @WrapOperation(method = "writeData(Lnet/minecraft/client/renderer/DynamicGpuDataStorage$DynamicGpuData;)"
            + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;", require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;map(ZZ)"
                    + "Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice$MappedView;"))
    private GpuBufferSlice.MappedView updateTransform(GpuBufferSlice slice, boolean read, boolean write,
            Operation<GpuBufferSlice.MappedView> original, @Local(argsOnly = true) DynamicGpuDataStorage.DynamicGpuData data) {
        if (read || !write || uploading || !(slice.buffer() instanceof GlBufferAccess buffer)
                || !(data instanceof DynamicGpuData.Transform) || slice.buffer().isClosed()
                || (slice.buffer().usage() & GpuBuffer.USAGE_MAP_WRITE) == 0
                || ClientEntrypoint.scene.getIndexedShaderInstances() == 0
                || RenderSystem.getDevice().getDeviceInfo().features().persistentMapping()
                || !GL.getCapabilities().GL_ARB_direct_state_access) {
            return original.call(slice, read, write);
        }
        int length = Math.toIntExact(slice.length());
        if (staging == null || staging.capacity() < length) {
            staging = ByteBuffer.allocateDirect(length).order(ByteOrder.nativeOrder());
        }
        var bytes = staging.clear().limit(length);
        uploading = true;
        return new GpuBufferSlice.MappedView(slice, bytes, () -> {
            try {
                GL45C.glNamedBufferSubData(buffer.bufferName(), slice.offset(), bytes.clear().limit(length));
            } finally {
                uploading = false;
            }
        });
    }
}
