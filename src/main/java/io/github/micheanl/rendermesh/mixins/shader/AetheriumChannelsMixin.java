package io.github.micheanl.rendermesh.mixins.shader;

import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.micheanl.rendermesh.compat.AetheriumLoader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.LocalCapture;

@Pseudo
@Mixin(targets = "dev.spacebod.aetherium.shaders.engine.ShaderPackEngine", remap = false)
abstract class AetheriumChannelsMixin {
    @Unique private GpuTexture boundAlbedo;
    @Unique private int materialChannels;

    @Inject(method = "bindProgramInputs(Lcom/mojang/renderpearl/api/commands/RenderPass;"
            + "Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline;)V", at = @At("RETURN"),
            locals = LocalCapture.CAPTURE_FAILSOFT, require = 0)
    private void bindMaterialProgram(RenderPass pass, CompiledRenderPipeline pipeline, CallbackInfo callback,
                                  @Coerce Object program) {
        materialChannels = AetheriumLoader.channels(program);
        if (materialChannels != 0) AetheriumLoader.bindChannels(pass, boundAlbedo, materialChannels);
    }

    @Inject(method = "onAlbedo(Lcom/mojang/renderpearl/api/commands/RenderPass;"
            + "Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;)V",
            at = @At(value = "FIELD", target = "Ldev/spacebod/aetherium/shaders/engine/ShaderPackEngine;"
                    + "passProgram:Ldev/spacebod/aetherium/shaders/engine/WorldProgram;"), require = 0)
    private void bindMaterialTextures(RenderPass pass, GpuTextureView view, GpuSampler sampler, CallbackInfo callback) {
        boundAlbedo = view.texture();
        if (materialChannels != 0) AetheriumLoader.bindChannels(pass, boundAlbedo, materialChannels);
    }

    @Inject(method = "forgetPassBindings()V", at = @At("HEAD"), require = 0)
    private void resetMaterialBindings(CallbackInfo callback) {
        boundAlbedo = null;
        materialChannels = 0;
    }
}
