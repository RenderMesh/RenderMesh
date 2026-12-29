package io.github.micheanl.rendermesh.mixins;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.SemanticVersion;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;

public final class ClientMixinPlugin implements IMixinConfigPlugin {
    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (targetClassName.startsWith("dev.spacebod.aetherium.") || mixinClassName.endsWith(".AetheriumLevelMixin")) {
            return matches("aetherium", 0, 1, 6);
        }
        if (mixinClassName.endsWith(".IrisSceneMixin")) return matches("iris", 1, 12, 5);
        if (targetClassName.startsWith("net.irisshaders.iris.")) return FabricLoader.getInstance().isModLoaded("iris");
        return true;
    }

    private static boolean matches(String id, int major, int minor, int patch) {
        return FabricLoader.getInstance().getModContainer(id)
                .map(mod -> mod.getMetadata().getVersion())
                .filter(version -> version instanceof SemanticVersion v && v.getVersionComponentCount() == 3
                        && v.getVersionComponent(0) == major && v.getVersionComponent(1) == minor
                        && v.getVersionComponent(2) == patch && v.getPrereleaseKey().isEmpty())
                .isPresent();
    }
}
