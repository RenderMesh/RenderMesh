package io.github.micheanl.rendermesh.mixins.shader;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.opengl.GlTextureView;
import io.github.micheanl.rendermesh.render.backend.opengl.GlTextureArray;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import static org.lwjgl.opengl.GL33C.GL_TEXTURE_2D;
import static org.lwjgl.opengl.GL33C.GL_TEXTURE_2D_ARRAY;

@Pseudo
@Mixin(targets = "net.irisshaders.iris.opengl.GlShaderBindings", remap = false)
abstract class IrisGlBindingsMixin {
    @ModifyConstant(method = "bind", constant = @Constant(intValue = GL_TEXTURE_2D), require = 0)
    private int samplerTarget(int target, @Local(name = "view") GlTextureView view) {
        int usage = ((GpuTextureView) view).texture().usage();
        return (usage & GlTextureArray.ARRAY_USAGE) != 0 ? GL_TEXTURE_2D_ARRAY : target;
    }
}
