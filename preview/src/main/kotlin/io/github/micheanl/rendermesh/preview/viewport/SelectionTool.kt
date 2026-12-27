package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.camera.CameraView
import io.github.micheanl.rendermesh.camera.GameCamera
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.ui.*
import kotlin.math.abs
import kotlin.math.roundToInt
import org.joml.Vector3dc
import org.joml.Vector3f

internal class SelectionTool(private val editor: EditorScreen) {
    private val projected = Vector3f()
    private val query = SurfaceQuery()
    private var marquee: Box? = null
    val active get() = marquee != null

    fun clear() { marquee = null }

    fun cycle(start: Vector3dc, direction: Vector3dc): Placement? {
        val hits = editor.scene.entries.mapNotNull { row ->
            if (!visible(row)) return@mapNotNull null
            val t = editor.scene.surface(row.id)?.ray(start, direction, 32768.0, query, true) ?: return@mapNotNull null
            if (t.isFinite()) t to row else null
        }.sortedBy { it.first }
        if (hits.isEmpty()) return null
        val index = hits.indexOfFirst { it.second.id == editor.draft?.id }
        return hits[(index + 1) % hits.size].second
    }

    private fun visible(row: Placement) = row.enabled && row.category != Category.ITEM &&
        (editor.global || editor.category == row.category)

    private fun position(camera: CameraView, view: Viewport, item: Placement): Boolean {
        val bounds = editor.scene.surface(item.id)
        val shown = if (bounds == null) camera.project(item.x, item.y, item.z, projected)
            else camera.project((bounds.min.x + bounds.max.x) * .5, (bounds.min.y + bounds.max.y) * .5,
                (bounds.min.z + bounds.max.z) * .5, projected)
        if (shown) {
            projected.x *= view.width.toFloat() / camera.width
            projected.y *= view.height.toFloat() / camera.height
        }
        return shown
    }

    fun begin(c: EditorCanvas, item: Placement?, additive: Boolean) {
        val anchorX = c.mx.toInt()
        val anchorY = c.my.toInt()
        val area = editor.layout.viewport
        c.state.drag = Drag(c.mx, c.my, {
            if (item != null && additive) editor.toggleSelection(item)
            else if (!additive) {
                if (item == null && editor.layout.page != Page.SCENE) editor.show(Page.SCENE)
                editor.select(item)
            }
        }) { x, y, _ ->
            val left = x.roundToInt()
            val top = y.roundToInt()
            marquee = Box(minOf(left, anchorX), minOf(top, anchorY), abs(left - anchorX) + 1, abs(top - anchorY) + 1).intersect(area)
        }.onRelease { _, _ ->
            val box = marquee ?: return@onRelease
            clear()
            val camera = GameCamera.current ?: return@onRelease
            val selected = if (additive) editor.scene.selection.toMutableSet() else linkedSetOf()
            for (row in editor.scene.entries) {
                if (visible(row) && position(camera, c.view, row) && box.contains(projected.x.toDouble(), projected.y.toDouble())) selected.add(row.id)
            }
            editor.selectMany(selected)
        }
    }

    fun paint(c: EditorCanvas, camera: CameraView) {
        marquee?.let {
            c.fill(it, 0x28ffffff)
            c.outline(it, theme.focus)
        }
        if (!editor.preferences.overlays || editor.scene.selection.size <= 1) return
        for (id in editor.scene.selection) {
            val item = editor.scene.item(id) ?: continue
            if (!visible(item) || !position(camera, c.view, item)) continue
            val box = Box(projected.x.roundToInt() - 4, projected.y.roundToInt() - 4, 9, 9)
            c.outline(box.inset(-1), theme.ink)
            c.outline(box, theme.focus)
            if (id == editor.scene.primary) c.fill(box.inset(2), theme.focus)
        }
    }
}
