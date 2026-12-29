package io.github.micheanl.rendermesh.mixins.frontend;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanRenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import com.mojang.renderpearl.frontend.FrontendRenderPipeline;
import com.mojang.renderpearl.util.TextureViewAndSampler;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.HashMap;

@Mixin(value = FrontendRenderPass.class, remap = false)
abstract class FrontendRenderPassMixin {
    @Shadow @Final private RenderPassBackend backend;
    @Shadow @Final private GpuBufferSlice[] vertexBuffers;
    @Shadow @Final protected HashMap<String, Object> uniforms;
    @Shadow protected GpuBuffer indexBuffer;
    @Shadow private FrontendRenderPipeline boundPipeline;
    @Shadow private boolean constantsPushed;
    @Unique private IndexType lastIndexType;
    @Unique private boolean reuseModelBindings;

    @Inject(method = "setPipeline", cancellable = true, at = @At(value = "FIELD", opcode = Opcodes.PUTFIELD,
            target = "Lcom/mojang/renderpearl/frontend/FrontendRenderPass;boundPipeline:Lcom/mojang/renderpearl/frontend/FrontendRenderPipeline;"))
    private void reusePipeline(CompiledRenderPipeline pipeline, CallbackInfo callback) {
        reuseModelBindings = backend instanceof VulkanRenderPass && pipeline instanceof FrontendRenderPipeline frontend
                && frontend.name().startsWith("rendermesh:");
        if (reuseModelBindings && boundPipeline == pipeline && !constantsPushed && !pipeline.isClosed()) {
            callback.cancel();
        }
    }

    @Inject(method = "setVertexBuffer", cancellable = true, at = @At(value = "FIELD", opcode = Opcodes.GETFIELD,
            target = "Lcom/mojang/renderpearl/frontend/FrontendRenderPass;vertexBuffers:[Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private void reuseVertices(int slot, GpuBufferSlice vertexBuffer, CallbackInfo callback) {
        if (reuseModelBindings && boundPipeline != null && vertexBuffer != null && vertexBuffer.equals(vertexBuffers[slot])) {
            callback.cancel();
        }
    }

    @Inject(method = "setIndexBuffer", at = @At("HEAD"), cancellable = true)
    private void reuseIndices(GpuBuffer indexBuffer, IndexType indexType, CallbackInfo callback) {
        if (!reuseModelBindings || boundPipeline == null) {
            lastIndexType = null;
            return;
        }
        if (indexBuffer != null && indexBuffer == this.indexBuffer && indexType == lastIndexType && !indexBuffer.isClosed()) {
            callback.cancel();
        } else {
            lastIndexType = indexType;
        }
    }

    @Inject(method = "setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;)V",
            at = @At(value = "NEW", target = "com/mojang/renderpearl/util/TextureViewAndSampler"), cancellable = true)
    private void reuseTexture(String name, GpuTextureView textureView, GpuSampler sampler, CallbackInfo callback) {
        if (reuseModelBindings && boundPipeline != null && uniforms.get(name) instanceof TextureViewAndSampler(var boundView, var boundSampler)
                && textureView == boundView && sampler == boundSampler) {
            callback.cancel();
        }
    }

    @Inject(method = "setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V",
            at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/frontend/FrontendRenderPass;setUniform(Ljava/lang/String;Ljava/lang/Object;)V"),
            cancellable = true)
    private void reuseUniform(String name, GpuBufferSlice value, CallbackInfo callback) {
        if (reuseModelBindings && boundPipeline != null && value.equals(uniforms.get(name))) {
            callback.cancel();
        }
    }
}
