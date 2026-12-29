package io.github.micheanl.rendermesh.mixins.vulkan;

import io.github.micheanl.rendermesh.render.backend.vulkan.TexelBufferViews;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.micheanl.rendermesh.render.backend.compute.PhysicsStorage;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static org.lwjgl.vulkan.VK12.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK12.vkDestroyBufferView;

@Mixin(value = VulkanGpuBuffer.Direct.class, remap = false)
abstract class VulkanGpuBufferMixin implements TexelBufferViews {
    @Shadow @Final protected VulkanDevice device;
    @Unique private int texelFormat;
    @Unique private long texelView;

    @ModifyArg(method = "<init>", index = 0, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkBufferCreateInfo;usage(I)Lorg/lwjgl/vulkan/VkBufferCreateInfo;"))
    private static int storageUsage(int usage, @Local(argsOnly = true) Supplier<String> label) {
        return label == PhysicsStorage.INSTANCE ? usage | org.lwjgl.vulkan.VK12.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT : usage;
    }

    @Override
    public long findTexelView(int format) {
        return format == texelFormat ? texelView : VK_NULL_HANDLE;
    }

    @Override
    public boolean retainTexelView(int format, long view) {
        if (texelView == VK_NULL_HANDLE) {
            texelFormat = format;
            texelView = view;
        }
        return format == texelFormat && view == texelView;
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void releaseTexelView(CallbackInfo callback) {
        if (texelView != VK_NULL_HANDLE) {
            vkDestroyBufferView(device.vkDevice(), texelView, null);
            texelView = VK_NULL_HANDLE;
        }
    }
}
