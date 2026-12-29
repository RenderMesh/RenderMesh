package io.github.micheanl.rendermesh.mixins.shader;

import io.github.micheanl.rendermesh.compat.IrisLoader;
import net.minecraft.client.renderer.texture.TextureHandle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.samplers.IrisSamplers", remap = false)
abstract class IrisSamplersMixin {
    @Inject(method = "addLevelSamplers(Lnet/irisshaders/iris/gl/sampler/SamplerHolder;"
            + "Lnet/irisshaders/iris/pipeline/WorldRenderingPipeline;Lnet/minecraft/client/renderer/texture/TextureHandle;ZZZ)V",
            at = @At("RETURN"), require = 0)
    private static void materialChannels(@Coerce Object target, @Coerce Object pipeline, TextureHandle white,
                                          boolean texture, boolean light, boolean overlay, CallbackInfo callback) {
        IrisLoader.bindChannels(target);
    }
}
