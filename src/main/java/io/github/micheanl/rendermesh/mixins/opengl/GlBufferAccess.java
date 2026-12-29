package io.github.micheanl.rendermesh.mixins.opengl;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "com.mojang.renderpearl.backend.opengl.GlBuffer", remap = false)
public interface GlBufferAccess {
    @Accessor("handle")
    int bufferName();
}
