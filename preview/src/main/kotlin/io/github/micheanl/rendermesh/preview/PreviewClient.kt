package io.github.micheanl.rendermesh.preview

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.vertex.PoseStack
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.editor.EditorSession
import io.github.micheanl.rendermesh.preview.library.AssetLibrary
import io.github.micheanl.rendermesh.preview.library.modelDirectory
import io.github.micheanl.rendermesh.preview.ui.Text
import io.github.micheanl.rendermesh.preview.viewport.GizmoRenderer
import java.nio.file.Path
import net.fabricmc.api.ClientModInitializer
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemDisplayContext

object PreviewClient : ClientModInitializer {
    private var world: EditorSession? = null
    private var library: AssetLibrary? = null

    @JvmStatic
    fun submitHeld(
        item: Item, context: ItemDisplayContext, poses: PoseStack, collector: SubmitNodeCollector, light: Int, overlay: Int,
    ): Boolean = world?.submitHeld(item, context, poses, collector, light, overlay) == true

    override fun onInitializeClient() {
        Text.resolve = { net.minecraft.locale.Language.getInstance().getOrDefault(it) }
        GizmoRenderer.register()
        val open = binding("open", InputConstants.KEY_F8)
        ClientTickEvents.END_CLIENT_TICK.register { client ->
            val level = client.level
            if (world?.level !== level) {
                world?.close()
                world = null
            }
            if (level != null && client.player != null) {
                val scene = world ?: EditorSession(client, level, assets(client)).also { world = it }
                scene.tick()
                if (client.gui.screen() == null && open.consumeClick()) client.gui.setScreen(EditorScreen(scene))
            }
        }
        LevelExtractionEvents.END_EXTRACTION.register { context ->
            val scene = world
            if (scene != null && scene.level === context.level()) scene.frame()
        }
        ClientLifecycleEvents.CLIENT_STOPPING.register {
            world?.close()
            world = null
            library?.close()
            library = null
        }
    }

    private fun assets(client: Minecraft): AssetLibrary {
        library?.let { return it }
        val workspace = System.getenv("BUILD_WORKSPACE_DIRECTORY")?.takeIf { it.isNotBlank() }?.let(Path::of)
        return AssetLibrary(modelDirectory(client.gameDirectory.toPath(), workspace)).also { library = it }
    }

    private fun binding(name: String, key: Int) = KeyMappingHelper.registerKeyMapping(
        KeyMapping("key.rendermesh_preview.$name", key, KeyMapping.Category.MISC),
    )
}
