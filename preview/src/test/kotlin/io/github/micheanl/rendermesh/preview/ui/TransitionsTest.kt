package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.scene.Panel

internal fun transitionChecks() {
    for (origin in listOf(0L, Long.MAX_VALUE - 50_000_000L)) {
        val motion = DockMotion()
        for (interrupt in listOf(0, 20, 100, 200)) {
            motion.enter(origin, switch = false)
            var previous = -430
            for (ms in 0..interrupt) {
                val x = motion.offset(430, origin + ms * 1_000_000L)
                check(x in previous..0)
                previous = x
            }
            val time = origin + interrupt * 1_000_000L
            motion.dismiss(time)
            check(motion.offset(430, time) == previous)
            for (ms in 0..130) {
                val now = time + ms * 1_000_000L
                motion.dismiss(now)
                val x = motion.offset(430, now)
                check(x in -430..previous)
                previous = x
            }
            check(motion.dismissed(time + 130_000_000L) && previous == -430)
        }
        motion.enter(origin, switch = false)
        val change = origin + 200_000_000L
        motion.enter(change, switch = true)
        check(motion.offset(430, change) == 0)
        check(motion.pageOffset(change) == 12)
        check(motion.pageOffset(change + 130_000_000L) == 0)
        val interaction = Interaction()
        interaction.pointer("a", origin)
        check(interaction.hoverAlpha("a", origin) == 0)
        check(interaction.hoverAlpha("a", change) == 30)
        interaction.pointer("b", change)
        check(interaction.hoverAlpha("a", change + 110_000_000L) == 0)
        check(interaction.hoverAlpha("b", change + 110_000_000L) == 30)
    }
    val frame = Box(160, 160, 210, 180)
    for (anchor in listOf(Box(22, 160, 24, 24), Box(500, 160, 24, 24), Box(174, 100, 30, 24), Box(174, 370, 30, 24))) {
        var last = frame.revealFrom(anchor, 0L)
        check(last.empty)
        for (ms in 0..140) {
            val clip = frame.revealFrom(anchor, ms * 1_000_000L)
            check(clip.intersect(frame) == clip && clip.intersect(last) == last)
            last = clip
        }
        check(last == frame)
    }
    val layout = EditorLayout(Viewport(640, 360, 1080, 3))
    layout.show(Page.TREE)
    layout.open(Page.INSPECTOR)
    for (page in listOf(Page.PHYSICS, Page.RENDER, Page.INSPECTOR)) {
        layout.switchDock(page)
        check(InspectorTab.entries.count { it.selected(page, Panel.DISPLAY) } == 1)
        check(layout.content == layout.inspector.bounds)
    }
    check(layout.dismiss() && layout.page == Page.TREE)
}
