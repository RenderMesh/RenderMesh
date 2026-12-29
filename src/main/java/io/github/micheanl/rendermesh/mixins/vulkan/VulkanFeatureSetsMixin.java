package io.github.micheanl.rendermesh.mixins.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanFeatureSets;
import com.mojang.renderpearl.backend.vulkan.init.FeatureSet;
import com.mojang.renderpearl.backend.vulkan.init.VulkanFeature;
import com.mojang.renderpearl.backend.vulkan.init.VulkanPNextStruct;
import org.lwjgl.vulkan.EXTMeshShader;
import org.lwjgl.vulkan.VkPhysicalDeviceMeshShaderFeaturesEXT;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

@Mixin(value = VulkanFeatureSets.class, remap = false)
abstract class VulkanFeatureSetsMixin {
    @Inject(method = "optionalFeatureSets", at = @At("RETURN"))
    private static void addMeshShaderFeature(CallbackInfoReturnable<Set<FeatureSet>> callback) {
        var structure = new VulkanPNextStruct(VkPhysicalDeviceMeshShaderFeaturesEXT.class);
        callback.getReturnValue().add(new FeatureSet("EXT Mesh Shader", Set.of(EXTMeshShader.VK_EXT_MESH_SHADER_EXTENSION_NAME),
                Set.of(new VulkanFeature(structure, "meshShader"))));
    }
}
