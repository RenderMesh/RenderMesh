package io.github.micheanl.rendermesh.mixins.shader;

import io.github.micheanl.rendermesh.compat.PackPipeline;
import io.github.micheanl.rendermesh.compat.PackAttachments;
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding;
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.shaderpack.loading.ProgramId;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.shaderpack.programs.ProgramSource;
import net.irisshaders.iris.targets.RenderTargets;
import net.irisshaders.iris.targets.WorldRenderTargets;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(value = IrisRenderingPipeline.class, remap = false)
abstract class IrisSceneMixin implements PackPipeline {
    @Shadow @Final private RenderTargets renderTargets;
    @Shadow public abstract WorldRenderTargets getWorldTargets();
    @Unique private SceneEncoding meshSpace;

    @Inject(method = "<init>", at = @At("RETURN"))
    private void inspectMaterialProgram(ProgramSet programs, CallbackInfo callback) {
        var source = programs.get(ProgramId.Entities).flatMap(ProgramSource::getFragmentSource);
        meshSpace = SceneEncoding.Companion.detect(source.orElse(null));
        System.getLogger("rendermesh").log(System.Logger.Level.INFO,
            "RenderMesh world lighting: {0}", meshSpace == null ? "entity shader" : meshSpace);
    }

    @Override
    public SceneEncoding meshEncoding() {
        return meshSpace;
    }

    @Override
    public SceneTarget meshTarget() {
        if (meshSpace == null || renderTargets.getRenderTargetCount() == 0) return null;
        var target = renderTargets.get(0);
        if (target == null) return null;
        var flipped = getWorldTargets().getFlippedBuffers(WorldRenderTargets.Phase.TRANSLUCENT);
        var color = target.getTextureView(flipped.contains(0), false);
        var depth = renderTargets.getDepthTextureView(0);
        if (color == null || depth == null || color.getWidth(0) != depth.getWidth(0)
                || color.getHeight(0) != depth.getHeight(0)) return null;
        var targets = PackAttachments.Companion.resolve(meshSpace != SceneEncoding.GAMMA, color, depth, index -> {
            if (index >= renderTargets.getRenderTargetCount()) return null;
            var output = renderTargets.get(index);
            return output == null ? null : output.getTextureView(flipped.contains(index), false);
        });
        return new SceneTarget(targets, meshSpace);
    }

    @Inject(method = "beginTranslucents", at = @At("RETURN"))
    private void lightOpaqueModels(CallbackInfo callback) {
        if (meshSpace != null && PackPipeline.opaque(this)) renderTargets.copyPreTranslucentDepth();
    }

    @Inject(method = "finalizeLevelRendering", at = @At("HEAD"))
    private void lightTransparentModels(CallbackInfo callback) {
        if (meshSpace != null) PackPipeline.translucent(this);
    }
}
