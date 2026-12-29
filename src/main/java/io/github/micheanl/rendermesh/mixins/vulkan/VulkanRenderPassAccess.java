package io.github.micheanl.rendermesh.mixins.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = VulkanRenderPass.class, remap = false)
public interface VulkanRenderPassAccess {
    @Invoker("commandBuffer")
    VkCommandBuffer invokeCommandBuffer();

    @Invoker("pushDescriptors")
    void invokePushDescriptors();
}
