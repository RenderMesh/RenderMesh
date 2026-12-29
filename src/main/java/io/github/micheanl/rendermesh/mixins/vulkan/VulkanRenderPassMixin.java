package io.github.micheanl.rendermesh.mixins.vulkan;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.micheanl.rendermesh.render.backend.vulkan.TexelBufferViews;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.backend.vulkan.Destroyable;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import org.jspecify.annotations.Nullable;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkBufferViewCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.LongBuffer;

import static org.lwjgl.vulkan.VK12.VK_NULL_HANDLE;
import static org.lwjgl.vulkan.VK12.VK_SUCCESS;

@Mixin(value = VulkanRenderPass.class, remap = false)
abstract class VulkanRenderPassMixin {
    @Unique
    private static @Nullable TexelBufferViews viewCache(GpuBufferSlice slice, VkBufferViewCreateInfo info) {
        if (slice instanceof GpuBufferSlice(var buffer, long offset, long length) && buffer instanceof TexelBufferViews views
                && offset == 0 && length == buffer.size() && info.flags() == 0 && info.pNext() == VK_NULL_HANDLE) {
            return views;
        }
        return null;
    }

    @WrapOperation(method = "pushDescriptors", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCreateBufferView(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkBufferViewCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private int reuseBufferView(VkDevice device, VkBufferViewCreateInfo info, VkAllocationCallbacks allocator, LongBuffer result,
                                Operation<Integer> original, @Local(name = "value") GpuBufferSlice slice) {
        var views = viewCache(slice, info);
        if (views != null) {
            long view = views.findTexelView(info.format());
            if (view != VK_NULL_HANDLE) {
                result.put(0, view);
                return VK_SUCCESS;
            }
        }
        return original.call(device, info, allocator, result);
    }

    @WrapWithCondition(method = "pushDescriptors", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/vulkan/VulkanCommandEncoder;queueForDestroy(Lcom/mojang/renderpearl/backend/vulkan/Destroyable;)V"))
    private boolean deferUncachedViews(VulkanCommandEncoder encoder, Destroyable destroyable,
                                        @Local(name = "value") GpuBufferSlice slice,
                                        @Local(name = "viewCreateInfo") VkBufferViewCreateInfo info,
                                        @Local(name = "bufferViewHandle") long view) {
        var views = viewCache(slice, info);
        return views == null || !views.retainTexelView(info.format(), view);
    }
}
