package io.github.micheanl.rendermesh.mixins.vulkan;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import io.github.micheanl.rendermesh.render.backend.vulkan.VulkanTextureArray;
import org.lwjgl.vulkan.VkImageViewCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import static org.lwjgl.vulkan.VK12.VK_IMAGE_VIEW_TYPE_2D_ARRAY;

@Mixin(value = VulkanGpuTextureView.class, remap = false)
abstract class VulkanGpuTextureViewMixin {
    @ModifyArg(method = "<init>", index = 1, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCreateImageView(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkImageViewCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private static VkImageViewCreateInfo materialLayers(VkImageViewCreateInfo info, @Local(argsOnly = true) VulkanGpuTexture texture) {
        if (texture instanceof VulkanTextureArray) {
            info.viewType(VK_IMAGE_VIEW_TYPE_2D_ARRAY);
            info.subresourceRange().layerCount(texture.getDepthOrLayers());
        }
        return info;
    }
}
