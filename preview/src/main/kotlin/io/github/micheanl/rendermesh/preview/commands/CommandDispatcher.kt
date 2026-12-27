package io.github.micheanl.rendermesh.preview.commands

import com.mojang.blaze3d.platform.InputConstants.*
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.viewport.DirectTransform
import net.minecraft.util.ARGB

private const val STEP_TIME = 800_000_000L

internal fun Box.overlayRow(width: Int, height: Int, bottom: Int): Box {
    val span = minOf(width, (w - 28).coerceAtLeast(0))
    return Box(cx - span / 2, bottom - height, span, height)
}

internal fun EditorLayout.transportBar(review: Boolean) =
    viewport.overlayRow(if (review) 186 else 100, MenuStyle.INSETS + 28, feedbackBottom)

internal class EditorFeedback {
    var latest = ""
        private set
    private var started = 0L
    private var duration = 0L

    fun append(text: String, now: Long) {
        if (text.isBlank()) return
        if (latest.startsWith('!') && !text.startsWith('!') && now - started < duration) return
        latest = text
        started = now
        duration = if (text.startsWith('!')) 5_000_000_000L else 1_600_000_000L
    }

    fun display(now: Long, draw: (String, Int) -> Unit) {
        if (latest.isEmpty()) return
        val remaining = duration - (now - started)
        if (remaining <= 0) latest = ""
        else draw(latest, minOf(255L, remaining / 1_000_000L).toInt())
    }
}

internal class CommandDispatcher(private val editor: EditorScreen) {
    private val commandsUi = EditorCommands(editor)
    private val scene get() = editor.scene
    private val messages = EditorFeedback()
    private var nextStep = 0L
    private var paused = false
    val locked get() = commandsUi.importing || scene.review != null
    val recording get() = commandsUi.recordingName

    fun cancel() {
        scene.closeReview()
        editor.viewCamera.syncControl()
        commandsUi.cancelImport()
        discardPreview()
    }

    private fun discardPreview() {
        if (!scene.previewing) return
        scene.finishPreview(false)
        editor.syncSelection()
    }

    fun reviewKey(key: Int) {
        val player = scene.review ?: return
        when (key) {
            KEY_ESCAPE -> cancel()
            KEY_SPACE -> {
                if (player.finished) {
                    seekReview(0)
                    paused = false
                } else paused = !paused
                nextStep = System.nanoTime() + STEP_TIME
            }
            KEY_LEFT, KEY_RIGHT, KEY_HOME, KEY_END -> {
                paused = true
                seekReview(when (key) {
                    KEY_LEFT -> player.index - 1
                    KEY_RIGHT -> player.index + 1
                    KEY_HOME -> 0
                    else -> player.total
                })
            }
        }
    }

    private fun seekReview(target: Int) {
        try {
            scene.seekReview(target)
        } catch (failure: Exception) {
            scene.closeReview()
            editor.viewCamera.syncControl()
            tell("!  " + (failure.message ?: tr("replay.mismatch")))
        }
    }

    fun poll() {
        scene.review?.let {
            val now = System.nanoTime()
            if (!paused && !it.finished && now >= nextStep) {
                seekReview(it.index + 1)
                nextStep = now + STEP_TIME
            }
            return
        }
        commandsUi.pollImport()?.let(::tell)
    }

    fun confirm(operation: DirectTransform): Boolean {
        check(scene.previewing && operation.error.isEmpty())
        return submit(operation.label, true)
    }

    fun submit(text: String) = submit(text, false)

    private fun submit(text: String, accept: Boolean): Boolean {
        if (locked) return false
        if (!accept) discardPreview()
        return try {
            val result = commandsUi.run(text, accept)
            if (text.startsWith("replay ") || text == "reopen") tell(result)
            else if (text == "save") tell(tr("previewscreen.scene_saved"))
            if (scene.review != null) {
                nextStep = System.nanoTime() + STEP_TIME
                paused = false
            }
            true
        } catch (failure: Exception) {
            discardPreview()
            val message = when (failure) {
                is CommandSyntax -> tr("console.syntax", failure.offset + 1)
                else -> failure.message?.lineSequence()?.firstOrNull()?.takeUnless {
                    it.startsWith("No enum constant") || it == "Failed requirement."
                } ?: tr("console.arguments", text.substringBefore(' '))
            }
            tell("!  $message")
            false
        }
    }

    fun tell(text: String) = messages.append(text, System.nanoTime())

    fun transport(c: EditorCanvas): Box = with(c) {
        val player = scene.review
        val area = editor.layout.transportBar(player != null)
        val controls = area.panelInset()
        block(area)
        panelSurface(area)
        if (player == null) {
            button("import.cancel", controls, tr("nav.cancel")) { cancel() }
            return@with area
        }
        fun jump(i: Int, key: Int, shortcut: String, label: String, icon: Glyph) {
            iconButton("review.$i", controls.cell(i, 6), icon, tr(label), shortcut = shortcut) { reviewKey(key) }
        }
        jump(0, KEY_HOME, "Home", "nav.first", Glyph.FIRST)
        jump(1, KEY_LEFT, "Left", "nav.previous", Glyph.PREVIOUS)
        if (paused || player.finished) jump(2, KEY_SPACE, "Space", "nav.resume", Glyph.PLAY)
        else jump(2, KEY_SPACE, "Space", "nav.pause", Glyph.PAUSE)
        jump(3, KEY_RIGHT, "Right", "nav.next", Glyph.NEXT)
        jump(4, KEY_END, "End", "nav.last", Glyph.LAST)
        jump(5, KEY_ESCAPE, "Esc", "nav.stop", Glyph.STOP)
        val line = area.row(-3, 3)
        fill(line, theme.field)
        fill(line.left(line.w * player.index / player.total.coerceAtLeast(1)), theme.focusLine)
        area.row(-line.h, line.h + area.h)
    }

    fun feedback(c: EditorCanvas, occupied: Box?) = with(c) {
        if (g == null || messages.latest.isEmpty() && !scene.saveFailed && !locked && recording.isEmpty()) return@with
        val room = if (locked) view.screen else editor.layout.cameraArea
        var bottom = if (occupied == null) editor.layout.feedbackBottom else occupied.y - 6
        fun show(text: String, alpha: Int = 255) {
            val row = room.overlayRow(widthOf(text) + 16, 24, bottom)
            val opacity = alpha / 255f
            fill(row, ARGB.multiplyAlpha(theme.overlay, opacity))
            caption(text, row.inset(8, 0), ARGB.multiplyAlpha(theme.text, opacity), fit = true)
            bottom = row.y
        }
        if (scene.saveFailed) show("!  " + tr("console.saveFailed"))
        if (commandsUi.importing) show(tr("import.wait"))
        scene.review?.let { player ->
            val state = when {
                player.finished -> tr("replay.end")
                paused -> tr("replay.paused")
                else -> tr("replay.playing")
            }
            show("$state   ${player.index} / ${player.total}")
        }
        if (recording.isNotEmpty()) show("REC  $recording")
        messages.display(System.nanoTime(), ::show)
    }
}
