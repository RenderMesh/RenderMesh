package io.github.micheanl.rendermesh.mixins.shader;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.micheanl.rendermesh.compat.InstanceBinding;
import io.github.micheanl.rendermesh.compat.LayerBinding;
import io.github.micheanl.rendermesh.compat.IrisVariants;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.WorldRenderPass", remap = false)
abstract class IrisWorldPassMixin {
    @ModifyExpressionValue(method = "overridePipeline", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pipeline/programs/ShaderMap;getShader("
                    + "Lnet/irisshaders/iris/pipeline/programs/ShaderKey;)"
                    + "Lnet/irisshaders/iris/pipeline/programs/ExtendedShader;"))
    private ExtendedShader selectEntityShader(ExtendedShader shader) {
        if (!(shader instanceof IrisVariants variants)) return shader;
        if (LayerBinding.active() && variants.layerShader() != null) return variants.layerShader();
        if (InstanceBinding.usesPose() && variants.poseShader() != null) return variants.poseShader();
        return shader;
    }
}
