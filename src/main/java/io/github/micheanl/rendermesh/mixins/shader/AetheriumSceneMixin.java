package io.github.micheanl.rendermesh.mixins.shader;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import dev.spacebod.aetherium.shaders.engine.DepthTargets;
import dev.spacebod.aetherium.shaders.engine.PackTargets;
import dev.spacebod.aetherium.shaders.engine.ShaderPackEngine;
import dev.spacebod.aetherium.shaders.engine.SamplerUsage;
import dev.spacebod.aetherium.shaders.shaderpack.loading.ProgramId;
import dev.spacebod.aetherium.shaders.shaderpack.programs.ProgramSet;
import dev.spacebod.aetherium.shaders.shaderpack.programs.ProgramSource;
import io.github.micheanl.rendermesh.compat.AetheriumLoader;
import io.github.micheanl.rendermesh.compat.AetheriumPass;
import io.github.micheanl.rendermesh.compat.PackAttachments;
import io.github.micheanl.rendermesh.compat.PackPipeline;
import io.github.micheanl.rendermesh.render.pipeline.SceneEncoding;
import io.github.micheanl.rendermesh.render.pipeline.SceneTarget;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(value = ShaderPackEngine.class, remap = false)
abstract class AetheriumSceneMixin implements AetheriumPass {
    @Shadow private ProgramSet programs;
    @Shadow private SamplerUsage usage;
    @Shadow private PackTargets targets;
    @Shadow private RenderTarget main;
    @Shadow @Final private DepthTargets depth;
    @Shadow private GpuBuffer quad;
    @Shadow @Final private boolean[] snapshotStale;
    @Shadow private boolean depthStale;
    @Shadow private boolean lean;
    @Shadow private boolean preparedThisFrame;
    @Shadow public abstract boolean worldActive();
    @Shadow public abstract boolean solidHandDrawn();
    @Unique private SceneEncoding meshSpace;
    @Unique private int meshOutputs;

    @Inject(method = "finishLoad", at = @At("RETURN"))
    private void inspectMaterialProgram(CallbackInfo callback) {
        var source = programs.get(ProgramId.Entities).flatMap(ProgramSource::getFragmentSource);
        meshSpace = SceneEncoding.Companion.detect(source.orElse(null));
        System.getLogger("rendermesh").log(System.Logger.Level.INFO,
            "RenderMesh world lighting: {0}", meshSpace == null ? "entity shader" : meshSpace);
    }

    @Override
    public float getSunPathRotation() {
        return programs.getPackDirectives().getSunPathRotation();
    }

    @Override
    public SceneEncoding meshEncoding() {
        return meshSpace;
    }

    @Override
    public SceneTarget meshTarget() {
        if (!worldActive() || meshSpace == null || !targets.used(0)) return null;
        targets.flushClears();
        var color = targets.attachmentView(0);
        var sceneDepth = main.getDepthTextureView();
        if (color == null || sceneDepth == null || color.getWidth(0) != sceneDepth.getWidth(0)
                || color.getHeight(0) != sceneDepth.getHeight(0)) return null;
        var outputs = PackAttachments.Companion.resolve(meshSpace != SceneEncoding.GAMMA, color, sceneDepth,
                index -> targets.used(index) ? targets.attachmentView(index) : null);
        meshOutputs = outputs.getWrittenTargets();
        return new SceneTarget(outputs, meshSpace);
    }

    @WrapMethod(method = "renderShadows")
    private void includeMeshShadows(LevelRenderer level, FeatureRenderDispatcher.PreparedFrame frame,
                                    Operation<Void> render) {
        if (worldActive() && !preparedThisFrame && meshSpace != null) {
            AetheriumLoader.withShadows(this, () -> render.call(level, frame));
        } else {
            render.call(level, frame);
        }
    }

    @Inject(method = "drawSolidHand", at = @At("HEAD"), cancellable = true)
    private void deferHandForWorldDepth(RenderTarget target, CallbackInfoReturnable<Boolean> callback) {
        if (meshSpace != null && usage != null && usage.samplesDepth(DepthTargets.NO_HAND)
                && PackPipeline.awaiting(this)) callback.setReturnValue(false);
    }

    @Inject(method = "afterOpaque", at = @At("RETURN"))
    private void lightOpaqueModels(RenderTarget target, CallbackInfo callback) {
        meshOutputs = 0;
        if (!worldActive() || meshSpace == null || !PackPipeline.opaque(this)) return;
        markMeshOutputs();
        depth.capture(DepthTargets.NO_TRANSLUCENTS, target.getDepthTextureView(), quad);
        if (!lean) {
            depth.copy(DepthTargets.NO_TRANSLUCENTS, DepthTargets.ALL);
            if (!solidHandDrawn()) depth.copy(DepthTargets.NO_TRANSLUCENTS, DepthTargets.NO_HAND);
        }
        depthStale = false;
    }

    @Override
    public void finishMeshTranslucents() {
        if (!worldActive() || meshSpace == null) return;
        PackPipeline.translucent(this);
        if (meshOutputs != 0) {
            markMeshOutputs();
            depthStale = true;
            meshOutputs = 0;
        }
    }

    @Unique
    private void markMeshOutputs() {
        for (int bits = meshOutputs; bits != 0; bits &= bits - 1) {
            int index = Integer.numberOfTrailingZeros(bits);
            targets.markWritten(index);
            snapshotStale[index] = true;
        }
    }
}
