package io.github.micheanl.rendermesh.hooks;

import net.fabricmc.loader.api.FabricLoader;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;

public final class ClientMixinPlugin implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (targetClassName.startsWith("dev.spacebod.aetherium.")) return FabricLoader.getInstance().isModLoaded("aetherium");
        if (targetClassName.startsWith("net.irisshaders.iris.")) return FabricLoader.getInstance().isModLoaded("iris");
        return true;
    }
}
