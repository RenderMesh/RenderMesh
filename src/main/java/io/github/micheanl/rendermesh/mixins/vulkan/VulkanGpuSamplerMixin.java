package io.github.micheanl.rendermesh.mixins.vulkan;

import io.github.micheanl.rendermesh.material.TextureSampler;
import io.github.micheanl.rendermesh.render.texture.MaterialSamplers;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSampler;
import org.lwjgl.vulkan.VkSamplerCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import static org.lwjgl.vulkan.VK10.VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT;
import static org.lwjgl.vulkan.VK10.VK_SAMPLER_MIPMAP_MODE_NEAREST;

@Mixin(value = VulkanGpuSampler.class, remap = false)
abstract class VulkanGpuSamplerMixin {
    @ModifyArg(method = "<init>", index = 1, at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VK12;vkCreateSampler(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkSamplerCreateInfo;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private VkSamplerCreateInfo applyMaterialSampler(VkSamplerCreateInfo info) {
        if (!MaterialSamplers.OVERRIDE.isBound()) return info;
        var state = MaterialSamplers.OVERRIDE.get();
        if (state.getWrapU() == TextureSampler.Wrap.MIRROR) {
            VkSamplerCreateInfo.naddressModeU(info.address(), VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT);
        }
        if (state.getWrapV() == TextureSampler.Wrap.MIRROR) {
            VkSamplerCreateInfo.naddressModeV(info.address(), VK_SAMPLER_ADDRESS_MODE_MIRRORED_REPEAT);
        }
        if (state.getMipFilter() == TextureSampler.Filter.NEAREST) {
            VkSamplerCreateInfo.nmipmapMode(info.address(), VK_SAMPLER_MIPMAP_MODE_NEAREST);
        }
        return info;
    }
}
