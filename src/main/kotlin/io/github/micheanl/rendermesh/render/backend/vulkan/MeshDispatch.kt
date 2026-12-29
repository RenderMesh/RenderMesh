package io.github.micheanl.rendermesh.render.backend.vulkan

import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.mixins.frontend.FrontendRenderPassAccess
import io.github.micheanl.rendermesh.mixins.vulkan.VulkanRenderPassAccess
import org.lwjgl.vulkan.EXTMeshShader

internal fun RenderPass.drawMeshTasks(groupsX: Int, instances: Int, groupsZ: Int) {
    val frontend = this as FrontendRenderPassAccess
    frontend.invokeValidateDraw(emptyList(), false, false)
    val backend = frontend.backend as VulkanRenderPassAccess
    backend.invokePushDescriptors()
    EXTMeshShader.vkCmdDrawMeshTasksEXT(backend.invokeCommandBuffer(), groupsX, instances, groupsZ)
}
