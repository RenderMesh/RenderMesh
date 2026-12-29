package io.github.micheanl.rendermesh.mixins.shader;

import io.github.micheanl.rendermesh.compat.InstanceBinding;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.backend.ForwardingRenderPass", remap = false)
abstract class IrisDrawMixin {
    @ModifyArg(method = "drawIndexed(IIIII)V", index = 1, require = 0, at = @At(value = "INVOKE",
            target = "Lcom/mojang/renderpearl/backend/api/RenderPassBackend;drawIndexed(IIIII)V"))
    private int drawInstances(int instances) {
        return InstanceBinding.count(instances);
    }
}
