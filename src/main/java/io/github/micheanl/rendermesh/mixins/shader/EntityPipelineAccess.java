package io.github.micheanl.rendermesh.mixins.shader;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(value = RenderType.class, remap = false)
public interface EntityPipelineAccess {
    @Accessor("nonOitPipeline")
    RenderPipeline renderPipeline();
}
