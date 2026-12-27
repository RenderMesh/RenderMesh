package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.commands.Invocation
import io.github.micheanl.rendermesh.preview.commands.SceneCommands
import io.github.micheanl.rendermesh.preview.scene.SceneEdit
import io.github.micheanl.rendermesh.preview.scene.Tool
import io.github.micheanl.rendermesh.preview.ui.tr
import kotlin.math.round

internal interface ScenePreview {
    fun previewEdit(action: SceneEdit.() -> Unit): Boolean
    fun finishPreview(commit: Boolean, label: String = ""): Boolean
}

internal class DirectTransform(val tool: Tool, val frame: Int, val local: Boolean) {
    var error: String = ""
        private set
    private val commands = SceneCommands(frame, local) { _, _ -> error("Unexpected model creation") }
    private val defaultAxis = when (tool) {
        Tool.MOVE -> 0
        Tool.ROTATE -> 1
        Tool.SCALE -> -1
    }
    private val neutral = if (tool == Tool.SCALE) 1.0 else 0.0
    private var raw = neutral
    private var pointer = neutral
    var axis = defaultAxis
        private set
    var input = ""
        private set
    val value: Double? get() = if (input.isEmpty()) pointer else input.toDoubleOrNull()?.takeIf {
        it.isFinite() && (tool != Tool.SCALE || it > 0)
    }
    val unchanged get() = value == neutral
    val label get() = command().text

    fun constrain(axis: Int) {
        require(axis in 0..2)
        this.axis = if (this.axis == axis) defaultAxis else axis
    }

    fun drag(dx: Double, fine: Boolean, snap: Boolean) {
        if (input.isNotEmpty() || !dx.isFinite()) return
        val delta = if (fine) dx / 10 else dx
        raw = when (tool) {
            Tool.MOVE -> raw + delta / 64
            Tool.ROTATE -> raw + delta / 2
            Tool.SCALE -> (raw + delta / 128).coerceAtLeast(.001)
        }
        pointer = if (!snap) round(raw * 1e8) / 1e8 else when (tool) {
            Tool.MOVE -> round(raw * 4) / 4
            Tool.ROTATE -> round(raw / 15) * 15
            Tool.SCALE -> (round(raw * 10) / 10).coerceAtLeast(.1)
        }
    }

    fun type(ch: Char): Boolean {
        if (input.length == 32) return false
        when (ch) {
            '+', '-' -> if (input.isNotEmpty()) return false
            '.' -> if ('.' in input) return false
            !in '0'..'9' -> return false
        }
        input += ch
        return true
    }

    fun backspace() {
        input = input.dropLast(1)
    }

    private fun command() = Invocation(tool.name.lowercase(), buildList {
        if (axis >= 0) add("xyz"[axis].toString())
        add(input.ifEmpty { pointer.toString().removeSuffix(".0") })
        if (tool != Tool.SCALE) add(if (local) "local" else "world")
    })

    fun preview(scene: ScenePreview) {
        error = try {
            if (value == null) tr("control.value")
            else if (scene.previewEdit { apply(this) }) "" else tr("console.readOnly")
        } catch (failure: IllegalArgumentException) {
            failure.message ?: tr("invalid")
        }
        if (error.isNotEmpty()) scene.finishPreview(false)
    }

    fun apply(edit: SceneEdit) {
        if (requireNotNull(value) != neutral) commands.execute(edit, listOf(command()))
    }
}
