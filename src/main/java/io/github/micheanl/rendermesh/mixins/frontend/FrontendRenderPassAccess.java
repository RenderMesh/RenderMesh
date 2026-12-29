package io.github.micheanl.rendermesh.mixins.frontend;

import com.mojang.renderpearl.backend.api.RenderPassBackend;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.Collection;

@Mixin(value = FrontendRenderPass.class, remap = false)
public interface FrontendRenderPassAccess {
    @Accessor("backend")
    RenderPassBackend getBackend();

    @Invoker("validateDraw")
    void invokeValidateDraw(Collection<String> dynamicUniforms, boolean indexed, boolean indirect);
}
