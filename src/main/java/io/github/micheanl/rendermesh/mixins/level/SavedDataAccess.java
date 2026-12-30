package io.github.micheanl.rendermesh.mixins.level;

import java.nio.file.Path;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = SavedDataStorage.class, remap = false)
public interface SavedDataAccess {
    @Invoker("getDataFile")
    Path rendermesh$dataFile(Identifier id);
}
