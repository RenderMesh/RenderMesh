package io.github.micheanl.rendermesh.mixins.vulkan;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.micheanl.rendermesh.render.backend.vulkan.MeshShaderCompiler;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline.CreateInfo;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.pipeline.SpvModule;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPipeline;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.nio.ByteBuffer;

import static org.lwjgl.vulkan.EXTMeshShader.VK_SHADER_STAGE_MESH_BIT_EXT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

@Mixin(value = VulkanRenderPipeline.class, remap = false)
abstract class VulkanRenderPipelineMixin {
    @ModifyExpressionValue(method = "compile", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkDescriptorSetLayoutCreateInfo;pBindings(Lorg/lwjgl/vulkan/VkDescriptorSetLayoutBinding$Buffer;)Lorg/lwjgl/vulkan/VkDescriptorSetLayoutCreateInfo;"))
    private static VkDescriptorSetLayoutCreateInfo enableMeshBindings(VkDescriptorSetLayoutCreateInfo layout,
                                                                       @Local(name = "pipelineCreateInfo", argsOnly = true) CreateInfo info) {
        if (MeshShaderCompiler.handles(info)) {
            var bindings = layout.pBindings();
            if (bindings == null) return layout;
            for (int i = 0; i < bindings.remaining(); ++i) {
                var binding = bindings.get(i);
                int flags = binding.stageFlags();
                if ((flags & VK_SHADER_STAGE_VERTEX_BIT) != 0) {
                    binding.stageFlags((flags & ~VK_SHADER_STAGE_VERTEX_BIT) | VK_SHADER_STAGE_MESH_BIT_EXT);
                }
            }
        }
        return layout;
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/api/pipeline/SpvModule;spv()Ljava/nio/ByteBuffer;"))
    private static ByteBuffer compileMeshStage(SpvModule module, Operation<ByteBuffer> original,
                                               @Local(name = "pipelineCreateInfo", argsOnly = true) CreateInfo info) {
        if (module.type() == ShaderType.VERTEX && MeshShaderCompiler.handles(info)) {
            return MeshShaderCompiler.compile(info);
        }
        return original.call(module);
    }

    @ModifyExpressionValue(method = "compile", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;subpass(I)Lorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;"))
    private static VkGraphicsPipelineCreateInfo.Buffer selectMeshStage(VkGraphicsPipelineCreateInfo.Buffer pipelines,
                                                                      @Local(name = "pipelineCreateInfo", argsOnly = true) CreateInfo info) {
        if (MeshShaderCompiler.handles(info)) {
            var pipeline = pipelines.get(0);
            var stages = pipeline.pStages();
            if (stages == null) throw new IllegalStateException("Missing mesh pipeline stages");
            for (int i = 0; i < stages.remaining(); ++i) {
                var stage = stages.get(i);
                if (stage.stage() == VK_SHADER_STAGE_VERTEX_BIT) stage.stage(VK_SHADER_STAGE_MESH_BIT_EXT);
            }
            pipeline.pVertexInputState(null).pInputAssemblyState(null);
        }
        return pipelines;
    }
}
