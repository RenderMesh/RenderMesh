package io.github.micheanl.rendermesh.preview.render

import io.github.micheanl.rendermesh.preview.ui.tr
import net.fabricmc.loader.api.FabricLoader
import net.irisshaders.iris.Iris
import net.irisshaders.iris.api.v0.IrisApi
import net.minecraft.client.gui.screens.Screen

internal object IrisControl {
    val available = FabricLoader.getInstance().isModLoaded("iris")
    val version = FabricLoader.getInstance().getModContainer("iris").map { it.metadata.version.friendlyString }.orElse("—")
    val enabled get() = available && IrisApi.getInstance().config.areShadersEnabled()
    val active get() = available && IrisApi.getInstance().isShaderPackInUse
    val selected get() = if (available) Iris.getIrisConfig().shaderPackName.orElse("—") else "—"
    val current get() = if (active) Iris.getCurrentPackName() else "OFF"

    fun toggle() {
        if (!available) return
        val config = IrisApi.getInstance().config
        config.setShadersEnabledAndApply(!config.areShadersEnabled())
    }

    fun packs(): List<String> = if (available) Iris.getShaderpacksDirectoryManager().enumerate() else emptyList()

    fun select(name: String) {
        require(name in packs()) { tr("iriscontrol.preset_not_found", name) }
        apply(name)
    }

    fun next() {
        if (!available) return
        val names = packs()
        require(names.isNotEmpty()) { tr("iriscontrol.no_shader_packs") }
        apply(names[(names.indexOf(selected) + 1) % names.size])
    }

    fun reflections(world: Boolean) {
        check(available) { tr("iriscontrol.iris_is_unavailable") }
        val option = if (world) "World" else "Sky"
        val name = "RenderMesh-${option}_Unbound_r5.10.1.zip"
        require(name in Iris.getShaderpacksDirectoryManager().enumerate()) { tr("iriscontrol.preset_not_found", name) }
        apply(name)
    }

    private fun apply(name: String) {
        val config = Iris.getIrisConfig()
        val previous = selected
        val previousState = enabled
        config.setShaderPackName(name)
        try {
            if (previousState) {
                config.save()
                Iris.reload()
            } else IrisApi.getInstance().config.setShadersEnabledAndApply(true)
            if (!active) throw Iris.getStoredError().orElseGet { IllegalStateException(tr("iriscontrol.shader_pack_failed", name)) }
        } catch (failure: Exception) {
            config.setShaderPackName(previous.takeUnless { it == "—" })
            runCatching {
                if (previousState) {
                    config.save()
                    Iris.reload()
                } else IrisApi.getInstance().config.setShadersEnabledAndApply(false)
            }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    fun screen(parent: Screen): Screen? =
        if (available) IrisApi.getInstance().openMainIrisScreenObj(parent) as? Screen else null
}
