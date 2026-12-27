package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.ui.Page
import io.github.micheanl.rendermesh.preview.ui.tr
import io.github.micheanl.rendermesh.preview.viewport.SavedView
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@Serializable
internal data class ReplayView(
    @SerialName("page") private val recordedPage: String = Page.SCENE.name,
    @SerialName("panel") private val recordedPanel: String = Panel.BASE.name,
    val tool: Tool = Tool.MOVE,
    val local: Boolean = true,
    val clean: Boolean = false,
    val handles: Boolean = true,
    val camera: SavedView? = null,
    val category: Category = Category.WORLD,
    val global: Boolean = true,
    val hierarchy: Boolean = true,
) {
    @Transient
    val page = when (recordedPage) {
        "GRAPH", "TIMELINE", "ASSETS" -> Page.SCENE
        else -> Page.valueOf(recordedPage)
    }

    @Transient
    val panel = if (recordedPanel == "BEHAVIOR") Panel.BASE else Panel.valueOf(recordedPanel)

    init {
        require(camera == null || camera.valid()) { tr("previewworld.camera_unavailable") }
    }
}
