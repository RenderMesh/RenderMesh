package io.github.micheanl.rendermesh.mixins.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = VulkanGpuTexture.class, remap = false)
public interface VulkanTextureAccess {
    @Accessor("device")
    VulkanDevice renderDevice();
}
