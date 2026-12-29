package io.github.micheanl.rendermesh.mixins.vulkan;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.backend.vulkan.DescriptorPool;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import static org.lwjgl.vulkan.VK12.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT;

@Mixin(value = DescriptorPool.class, remap = false)
abstract class DescriptorPoolMixin {
    @ModifyExpressionValue(method = "<init>", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkDescriptorPoolCreateInfo;pPoolSizes(Lorg/lwjgl/vulkan/VkDescriptorPoolSize$Buffer;)Lorg/lwjgl/vulkan/VkDescriptorPoolCreateInfo;"))
    private VkDescriptorPoolCreateInfo includeInputAttachments(VkDescriptorPoolCreateInfo info) {
        var sizes = info.pPoolSizes();
        if (sizes == null) return info;
        int count = sizes.remaining();
        for (int i = 0; i < count; ++i) {
            if (sizes.get(i).type() == VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT) return info;
        }
        var expanded = VkDescriptorPoolSize.calloc(count + 1, MemoryStack.stackGet());
        MemoryUtil.memCopy(sizes, expanded);
        long input = expanded.address(count);
        VkDescriptorPoolSize.ntype(input, VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT);
        VkDescriptorPoolSize.ndescriptorCount(input, info.maxSets() * RenderPassLayout.MAX_INPUT_ATTACHMENTS);
        return info.pPoolSizes(expanded);
    }
}
