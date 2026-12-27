package io.github.micheanl.rendermesh.preview.commands

import io.github.micheanl.rendermesh.preview.editor.EditorDialogLayout
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.panels.debugStatsBox

internal fun feedbackChecks() {
    overlayChecks()
    for (start in listOf(0L, Long.MAX_VALUE - 1_000_000_000L)) checkMessageTimes(start)
}

private fun checkMessageTimes(start: Long) {
    val messages = EditorFeedback()
    fun visible(now: Long) = buildList<Pair<String, Int>> { messages.display(now) { text, alpha -> add(text to alpha) } }
    for (i in 1..6) messages.append("$i", start)
    messages.append("  ", start)
    check(visible(start) == listOf("6" to 255))
    messages.append("last", start + 100_000_000L)
    check(visible(start + 1_600_000_000L) == listOf("last" to 100))
    check(visible(start + 1_700_000_000L).isEmpty() && messages.latest.isEmpty())
    messages.append("! failed", start)
    messages.append("success", start + 1_000_000_000L)
    check(visible(start + 4_000_000_000L) == listOf("! failed" to 255))
    check(visible(start + 5_000_000_000L).isEmpty())
    messages.append("saved", start + 5_000_000_000L)
    check(messages.latest == "saved")
}

private fun overlayChecks() {
    for (height in listOf(360, 480, 720, 900, 1080, 1600, 2160)) for (view in gameViews(height * 16 / 9, height)) {
        val layout = EditorLayout(view)
        for (page in Page.entries) {
            layout.show(page)
            layout.measureObjects(10000, true)
            layout.fitProperties(2000, ScrollState())
            val room = layout.cameraArea
            val stats = debugStatsBox(room, 480)
            val hint = room.overlayRow(2000, 30, layout.feedbackBottom)
            val feedback = room.overlayRow(2000, 24, hint.y - 6)
            val prompt = EditorDialogLayout(layout, input = true)
            val rebind = EditorDialogLayout(layout, input = false)
            val overlays = listOf(stats, hint, feedback, rebind.frame)
            for (box in overlays + prompt.frame) {
                check(box.intersect(room) == box)
                check(layout.strip.targets.all { box.intersect(it).empty })
                check(box.intersect(layout.content).empty && box.intersect(layout.selection).empty)
            }
            check(overlays.all { box -> overlays.count { !box.intersect(it).empty } == 1 })
            for (dialog in listOf(prompt, rebind)) {
                check(dialog.frame.panelInset() == dialog.line && dialog.line.h == 30)
                check(dialog.line.y == dialog.frame.y + 6 && dialog.line.bottom == dialog.frame.bottom - 11)
                check(dialog.buttons.right == dialog.line.right && dialog.field.right < dialog.buttons.x)
                check(view.pixel(dialog.field.right) < view.pixel(dialog.buttons.x))
            }
        }
        for (review in listOf(false, true)) {
            val bar = layout.transportBar(review)
            val controls = bar.panelInset()
            check(controls.h == 28 && controls.bottom == bar.bottom - 11)
            check(bar.intersect(view.screen) == bar && bar.bottom == layout.feedbackBottom)
            if (review) for (i in 0..5) {
                val button = controls.cell(i, 6)
                check(button.w == 28 && button.intersect(controls) == button)
            }
        }
    }
}
