package io.github.micheanl.rendermesh.render.backend.compute

import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.backend.vulkan.VulkanDevice
import io.github.micheanl.rendermesh.mixins.vulkan.ComputeAccess
import io.github.micheanl.rendermesh.render.pipeline.ShaderAssets
import java.nio.ByteBuffer
import org.lwjgl.system.MemoryStack
import org.lwjgl.util.shaderc.Shaderc.*
import org.lwjgl.vulkan.VK12.*
import org.lwjgl.vulkan.VkComputePipelineCreateInfo
import org.lwjgl.vulkan.VkDescriptorBufferInfo
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo
import org.lwjgl.vulkan.VkDescriptorPoolSize
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo
import org.lwjgl.vulkan.VkMemoryBarrier
import org.lwjgl.vulkan.VkPhysicalDeviceProperties
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo
import org.lwjgl.vulkan.VkPushConstantRange
import org.lwjgl.vulkan.VkQueueFamilyProperties
import org.lwjgl.vulkan.VkShaderModuleCreateInfo
import org.lwjgl.vulkan.VkWriteDescriptorSet

internal class VulkanCompute private constructor(private val device: VulkanDevice, override val limit: Long, private val file: String) : ComputeProgram {
    private val vk = device.vkDevice()
    private val encoder = device.createCommandEncoder()
    private var setLayout = VK_NULL_HANDLE
    private var pipelineLayout = VK_NULL_HANDLE
    private var pipeline = VK_NULL_HANDLE

    private fun createPipeline(stack: MemoryStack) {
        val result = stack.mallocLong(1)
        val binding = VkDescriptorSetLayoutBinding.calloc(1, stack)
        binding[0].binding(0).descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)
            .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
        val descriptor = VkDescriptorSetLayoutCreateInfo.calloc(stack).`sType$Default`().pBindings(binding)
        success(vkCreateDescriptorSetLayout(vk, descriptor, null, result))
        setLayout = result[0]
        val range = VkPushConstantRange.calloc(1, stack)
        range[0].stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).size(12)
        val layout = VkPipelineLayoutCreateInfo.calloc(stack).`sType$Default`()
            .pSetLayouts(stack.longs(setLayout)).pPushConstantRanges(range)
        success(vkCreatePipelineLayout(vk, layout, null, result))
        pipelineLayout = result[0]
        val shader = compile(stack)
        try {
            val info = VkComputePipelineCreateInfo.calloc(1, stack)
            info[0].`sType$Default`().layout(pipelineLayout).stage().`sType$Default`()
                .stage(VK_SHADER_STAGE_COMPUTE_BIT).module(shader).pName(stack.UTF8("main"))
            success(vkCreateComputePipelines(vk, VK_NULL_HANDLE, info, null, result))
            pipeline = result[0]
        } finally {
            vkDestroyShaderModule(vk, shader, null)
        }
    }

    private fun compile(stack: MemoryStack): Long {
        val compiler = shaderc_compiler_initialize()
        check(compiler != 0L)
        try {
            val source = ShaderAssets.source("core/$file")
            val code = shaderc_compile_into_spv(compiler, source, shaderc_compute_shader, file, "main", 0L)
            check(code != 0L)
            try {
                check(shaderc_result_get_compilation_status(code) == shaderc_compilation_status_success) {
                    shaderc_result_get_error_message(code).orEmpty()
                }
                val shader = VkShaderModuleCreateInfo.calloc(stack).`sType$Default`()
                    .pCode(checkNotNull(shaderc_result_get_bytes(code)))
                val output = stack.mallocLong(1)
                success(vkCreateShaderModule(vk, shader, null, output))
                return output[0]
            } finally {
                shaderc_result_release(code)
            }
        } finally {
            shaderc_compiler_release(compiler)
        }
    }

    override fun allocate(size: Long): ComputeBuffer = Storage(size)

    override fun begin() {
        val cmd = (encoder as ComputeAccess).computeCommands()
        MemoryStack.stackPush().use { stack ->
            val barrier = VkMemoryBarrier.calloc(1, stack)
            barrier[0].`sType$Default`().srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT or VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_SHADER_READ_BIT or VK_ACCESS_SHADER_WRITE_BIT)
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT or VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, barrier, null, null)
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline)
        }
    }

    override fun end() {
        val cmd = (encoder as ComputeAccess).computeCommands()
        MemoryStack.stackPush().use { stack ->
            val barrier = VkMemoryBarrier.calloc(1, stack)
            barrier[0].`sType$Default`().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_TRANSFER_READ_BIT or VK_ACCESS_SHADER_READ_BIT)
            vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                VK_PIPELINE_STAGE_TRANSFER_BIT or VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0, barrier, null, null)
        }
    }

    private inner class Storage(size: Long) : ComputeBuffer {
        override val buffer = device.createBuffer(PhysicsStorage, GpuBuffer.USAGE_COPY_DST or GpuBuffer.USAGE_COPY_SRC, size)
        private var pool = VK_NULL_HANDLE
        private var set = VK_NULL_HANDLE

        init {
            try {
                MemoryStack.stackPush().use { stack ->
                    val p = stack.mallocLong(1)
                    val sizes = VkDescriptorPoolSize.calloc(1, stack)
                    sizes[0].type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(1)
                    val info = VkDescriptorPoolCreateInfo.calloc(stack).`sType$Default`().maxSets(1).pPoolSizes(sizes)
                    success(vkCreateDescriptorPool(vk, info, null, p))
                    pool = p[0]
                    val alloc = VkDescriptorSetAllocateInfo.calloc(stack).`sType$Default`()
                        .descriptorPool(pool).pSetLayouts(stack.longs(setLayout))
                    success(vkAllocateDescriptorSets(vk, alloc, p))
                    set = p[0]
                    val region = VkDescriptorBufferInfo.calloc(1, stack)
                    region[0].buffer(buffer.vkBuffer()).range(size)
                    val writes = VkWriteDescriptorSet.calloc(1, stack)
                    writes[0].`sType$Default`().dstSet(set).dstBinding(0).descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).pBufferInfo(region)
                    vkUpdateDescriptorSets(vk, writes, null)
                }
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        override fun execute(commands: ByteBuffer, instances: Int) {
            val cmd = (encoder as ComputeAccess).computeCommands()
            MemoryStack.stackPush().use { stack ->
                val barrier = VkMemoryBarrier.calloc(1, stack)
                barrier[0].`sType$Default`().srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                    .dstAccessMask(VK_ACCESS_SHADER_READ_BIT or VK_ACCESS_SHADER_WRITE_BIT)
                vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipelineLayout, 0, stack.longs(set), null)
                var offset = 0
                while (offset < commands.limit()) {
                    vkCmdPushConstants(cmd, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT, 0, commands.slice(offset + 4, 12))
                    vkCmdDispatch(cmd, commands.getInt(offset), instances, 1)
                    offset += 16
                    if (offset < commands.limit()) {
                        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                            0, barrier, null, null)
                    }
                }
            }
        }

        override fun close() {
            encoder.queueForDestroy { vkDestroyDescriptorPool(vk, pool, null) }
            buffer.close()
        }
    }

    override fun close() {
        encoder.queueForDestroy {
            vkDestroyPipeline(vk, pipeline, null)
            vkDestroyPipelineLayout(vk, pipelineLayout, null)
            vkDestroyDescriptorSetLayout(vk, setLayout, null)
        }
    }

    companion object {
        private fun success(status: Int) = check(status == VK_SUCCESS) { "Physics compute failed ($status)" }

        fun create(device: VulkanDevice, file: String): VulkanCompute? = MemoryStack.stackPush().use { stack ->
            val physical = device.vkDevice().physicalDevice
            val count = stack.mallocInt(1)
            vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null)
            val families = VkQueueFamilyProperties.malloc(count[0], stack)
            vkGetPhysicalDeviceQueueFamilyProperties(physical, count, families)
            val flags = families[device.graphicsQueue().queueFamilyIndex()].queueFlags()
            if (flags and VK_QUEUE_COMPUTE_BIT == 0) return null
            val properties = VkPhysicalDeviceProperties.malloc(stack)
            vkGetPhysicalDeviceProperties(physical, properties)
            val result = VulkanCompute(device, Integer.toUnsignedLong(properties.limits().maxStorageBufferRange()), file)
            try {
                result.createPipeline(stack)
                result
            } catch (failure: Throwable) {
                result.close()
                throw failure
            }
        }
    }
}
