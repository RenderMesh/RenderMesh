package io.github.micheanl.rendermesh.mixins.shader;

import io.github.micheanl.rendermesh.compat.PackLighting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.shaderpack.programs.ProgramSet", remap = false)
abstract class IrisProgramSetMixin {
    @ModifyArgs(method = "readProgramSource*", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/shaderpack/programs/ProgramSource;<init>("
                    + "Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;"
                    + "Lnet/irisshaders/iris/shaderpack/programs/ProgramSet;"
                    + "Lnet/irisshaders/iris/shaderpack/properties/ShaderProperties;"
                    + "Lnet/irisshaders/iris/gl/blending/BlendModeOverride;)V"))
    private static void extendMaterialLighting(Args args) {
        args.set(5, PackLighting.iris(args.get(0), args.get(5)));
    }
}
