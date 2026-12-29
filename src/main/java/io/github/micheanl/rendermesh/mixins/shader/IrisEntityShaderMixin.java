package io.github.micheanl.rendermesh.mixins.shader;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.github.micheanl.rendermesh.compat.InstanceBinding;
import io.github.micheanl.rendermesh.compat.IrisLoader;
import io.github.micheanl.rendermesh.compat.IrisVariants;
import io.github.micheanl.rendermesh.compat.LayerBinding;
import net.irisshaders.iris.gl.blending.AlphaTest;
import net.irisshaders.iris.gl.blending.BlendModeOverride;
import net.irisshaders.iris.gl.state.ShaderAttributeInputs;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.pipeline.programs.ExtendedShader;
import net.irisshaders.iris.pipeline.programs.ShaderKey;
import net.irisshaders.iris.pipeline.transform.PatchShaderType;
import net.irisshaders.iris.shaderpack.properties.ProgramDirectives;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.pipeline.programs.ExtendedShader", remap = false)
abstract class IrisEntityShaderMixin implements IrisVariants {
    @Shadow @Final private VertexFormat vertexFormat;
    @Shadow @Final private String name;

    @Unique private static final String POSE_SUFFIX = "_rendermesh_pose";
    @Unique private static final String LAYER_SUFFIX = "_rendermesh_layers";
    @Unique private ExtendedShader layered;
    @Unique private Map<?, String> layerSources;
    @Unique private ExtendedShader posed;
    @Unique private boolean instanced;

    @Inject(method = "<init>", at = @At("RETURN"), require = 0)
    private void createEntityVariants(IrisRenderingPipeline parent, String program, Map<PatchShaderType, String> sources,
                                  ProgramDirectives directives, int[] buffers, BlendModeOverride blend, AlphaTest alpha,
                                  ShaderAttributeInputs inputs, VertexFormat format, ShaderKey key, CallbackInfo callback) {
        if (layerSources != null) {
            ScopedValue.where(LayerBinding.SOURCES, layerSources).run(() ->
                layered = new ExtendedShader(parent, program + LAYER_SUFFIX, sources, directives, buffers, blend, alpha, inputs, format, key));
            layerSources = null;
        }
        if (instanced && !program.endsWith(POSE_SUFFIX)) {
            posed = new ExtendedShader(parent, program + POSE_SUFFIX, sources, directives, buffers, blend, alpha, inputs, format, key);
        }
    }

    @Override
    public ExtendedShader layerShader() {
        return layered;
    }

    @Override
    public ExtendedShader poseShader() {
        return posed;
    }

    @Inject(method = "close", at = @At("HEAD"), require = 0)
    private void releaseInstanceBindings(CallbackInfo callback) {
        InstanceBinding.invalidate();
        if (layered != null) {
            layered.close();
            layered = null;
        }
        if (posed != null) {
            posed.close();
            posed = null;
        }
    }

    @ModifyExpressionValue(method = "<init>", require = 0, at = @At(value = "INVOKE",
            target = "Lnet/irisshaders/iris/pipeline/transform/WorldShaderTransformer;patchMatrices(Ljava/util/Map;Z)Ljava/util/Map;"))
    private Map<?, String> instanceTransforms(Map<?, String> sources) {
        if (vertexFormat == null || vertexFormat.getElement("iris_Entity") == null) return sources;
        if (name.endsWith(LAYER_SUFFIX) && LayerBinding.SOURCES.isBound()) return LayerBinding.SOURCES.get();
        if (name.equals("entities_solid") || name.equals("entities_cutout") || name.equals("entities_cutout_diffuse")
                || name.equals("entities_solid_diffuse") || name.equals("shadow_entities_cutout")) {
            layerSources = IrisLoader.layerSources(sources);
        }
        var result = IrisLoader.instanceSources(name, sources, name.endsWith(POSE_SUFFIX));
        instanced = result != sources;
        return result;
    }
}
