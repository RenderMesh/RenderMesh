package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.commands.applyGesture
import io.github.micheanl.rendermesh.preview.commands.keyAxes
import io.github.micheanl.rendermesh.preview.commands.setField
import io.github.micheanl.rendermesh.preview.scene.Placement

internal class NumberEdit(
    val index: Int,
    val initial: String,
    private val frame: Int,
    private val offsets: SelectionOffsets,
) {
    private val field = if (index == 9) "range" else keyAxes[index]
    var changed = false
        private set

    fun next(backwards: Boolean): Int {
        val at = order.indexOf(index)
        return order[Math.floorMod(at + if (backwards) -1 else 1, order.size)]
    }

    private companion object {
        val order = intArrayOf(0, 1, 2, 6, 7, 8, 3, 4, 5, 9)
    }

    fun preview(scene: ScenePreview, text: String): Boolean {
        if (text == initial) {
            scene.finishPreview(false)
            return true
        }
        val raw = if (index == 9) text.trim().removeSuffix("m").trim() else text.trim()
        val value = raw.toDoubleOrNull()
        val valid = value != null && value.isFinite() && try {
            scene.previewEdit { setField(field, value, frame, relative = true, offsets = offsets) }
        } catch (_: IllegalArgumentException) {
            false
        }
        if (!valid) scene.finishPreview(false)
        return valid
    }

    fun finish(scene: ScenePreview, text: String, commit: Boolean): Boolean {
        changed = false
        if (!commit || text == initial) {
            scene.finishPreview(false)
            return true
        }
        if (!preview(scene, text)) return false
        changed = scene.finishPreview(true, "set $field ${text.trim()}")
        return true
    }
}

internal data class DragPointer(
    val x: Double, val y: Double, val fine: Boolean = false, val snap: Boolean = false, val fast: Boolean = false,
)

internal class HandleDrag(
    private val base: Placement,
    private val pose: Placement,
    private val handle: GizmoDrag,
    private val frame: Int,
) {
    private var last: DragPointer? = null
    private var pending = false
    val axis get() = handle.axis
    var rotationDegrees: Double? = null
        private set

    fun move(pointer: DragPointer?) {
        if (pointer == null || !pointer.x.isFinite() || !pointer.y.isFinite()) return
        val previous = last
        if (previous == null) {
            if (pointer.x == handle.x && pointer.y == handle.y) return
        } else if (pointer.x == previous.x && pointer.y == previous.y && pointer.snap == previous.snap) return
        handle.apply(pose, pointer.x, pointer.y, pointer.fine, pointer.snap, pointer.fast)
        last = pointer
        pending = true
    }

    fun tick(scene: ScenePreview, pointer: DragPointer?): Boolean {
        move(pointer)
        if (!pending) return false
        pending = false
        val updated = scene.previewEdit {
            updateSelected { applyGesture(base, pose, handle.tool, frame, handle.local) }
        }
        if (updated) rotationDegrees = handle.rotationDegrees
        return updated
    }

    fun finish(scene: ScenePreview, commit: Boolean, pointer: DragPointer?): Boolean {
        if (commit) tick(scene, pointer)
        pending = false
        return scene.finishPreview(commit, handle.tool.title)
    }
}
