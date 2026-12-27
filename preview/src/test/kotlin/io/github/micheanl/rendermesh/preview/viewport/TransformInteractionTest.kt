package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.playback.FramePoint
import io.github.micheanl.rendermesh.preview.playback.Motion
import io.github.micheanl.rendermesh.preview.playback.Track
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.panels.fieldNumber
import java.nio.file.Files
import org.joml.Vector3d

internal fun transformInteractionChecks() {
    panelPointerAreas()
    listEditSequence()
    numericEditing()
    dragSampling()
    dragClock()
    snapAndReturn()
}

private fun panelPointerAreas() {
    check(!EditorPreferences().local)
    for (width in 800..3820 step 41) for (height in listOf(360, 680, 1057, 1600, 2160)) {
        val view = Viewport(width, height)
        val layout = EditorLayout(view)
        val bar = layout.strip.targets
        check(bar.zipWithNext().all { (a, b) -> a.bottom < b.y })
        layout.measureObjects(1, true)
        check(layout.tree.empty && layout.selection.empty)
        layout.toggleObjects()
        for (box in bar) {
            check(layout.viewport.intersect(box) == box)
            check(layout.blocksGizmo(box.cx.toDouble(), box.cy.toDouble()))
        }
        layout.measureObjects(0, false)
        val collapsed = layout.tree.h
        check(layout.selection.empty && layout.rowAt(layout.list.cx.toDouble(), layout.list.cy.toDouble()) == null)
        layout.measureObjects(4, true)
        check(layout.tree.h == collapsed + 3 * EditorLayout.ROW_HEIGHT)
        val fields = List(10, layout::field)
        for (box in fields) {
            check(layout.selection.intersect(box) == box)
            check(fields.count { !it.intersect(box).empty } == 1)
            check(layout.blocksGizmo(box.cx.toDouble(), box.cy.toDouble()))
        }
        layout.measureObjects(10000, true)
        check(layout.selection.bottom <= view.height)
        check(!layout.blocksGizmo(view.width / 2.0, view.height / 2.0))
        check(layout.rowAt(layout.list.cx.toDouble(), layout.row(0).bottom.toDouble()) == null)
        layout.toggleClean()
        check(layout.cameraArea == view.screen && bar.none { layout.blocksGizmo(it.cx.toDouble(), it.cy.toDouble()) })
        layout.toggleClean()
        layout.measureObjects(1, false)
        check(layout.tree.h == collapsed)
    }
}

private fun listEditSequence() {
    val root = Files.createTempDirectory("rendermesh-offsets-actions")
    try {
        val scene = SceneDocument(root.resolve("scene.json"))
        val session = SelectionOffsets()
        val eye = Vector3d(0.0, 64.0, -35.0)
        val commands = SceneCommands(0, false) { _, kind ->
            Placement(category = checkNotNull(kind)).apply { moveTo(0.0, 64.0, 3.0) }.withPlacementOrigin()
        }
        fun bind() = session.bind(scene.selection, scene.entries::get)
        fun run(line: String) {
            check(scene.transaction(line) { commands.execute(this, parseCommands(line)) })
            bind()
        }
        fun grab(id: Long) {
            scene.select(listOf(id))
            bind()
        }
        val recording = root.resolve("trace.json")
        scene.startRecording(recording)
        run("add cube world")
        check(scene.entries.size == 1 && scene.primary == 1L)
        grab(1)
        run("replace test1.glb")
        run("move 8.36 0 3.62 world")
        val moved = scene.entries.getValue(1)
        check(fieldNumber(session.value(moved, 0)) == "8.36")
        check(session.distance(moved, eye) == 38)
        scene.select(emptyList())
        bind()
        check(session.distance(moved, eye) == 42)
        run("select #1; duplicate")
        check(scene.primary == 2L && scene.entries.size == 2)
        grab(2)
        val copy = scene.entries.getValue(2)
        check(fieldNumber(session.value(copy, 0)) == "0.36")
        check(fieldNumber(session.value(copy, 2)) == "0.62")
        run(renameAction(2, "B; delete"))
        check(scene.primary == 2L && scene.entries.getValue(2).name == "B; delete" && scene.entries.size == 2)
        check(scene.seek(scene.history.cursor - 1) && scene.primary == 2L)
        check(scene.seek(scene.history.cursor + 1) && scene.primary == 2L)
        scene.stopRecording()
        val result = SceneReplay.read(recording).play()
        check(result.items.size == 2 && result.items.last().name == "B; delete" && result.selection.single() == 2L)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun numericEditing() {
    val root = Files.createTempDirectory("rendermesh-offsets-numbers")
    try {
        val file = root.resolve("scene.json")
        val tape = root.resolve("edit.json")
        val scene = SceneDocument(file)
        scene.transaction("Insert") {
            add(Placement().apply { moveTo(18.125, 3.0, 0.0) })
            add(Placement().apply { moveTo(-5.75, 1.0, 0.0) })
            select(listOf(1L, 2L))
        }
        val offsets = SelectionOffsets()
        offsets.bind(scene.selection, scene.entries::get)
        scene.save(true)
        scene.startRecording(tape)
        val pos = NumberEdit(0, "0.25", 0, offsets)
        check(pos.preview(scene, "-2.5"))
        check(scene.entries.getValue(1L).x == 15.5 && scene.entries.getValue(2L).x == -8.5)
        scene.save(true)
        check(SceneDocument(file).apply { load() }.entries.getValue(1L).x == 18.125)
        for (partial in listOf("-", ".", "2..", "NaN", "Infinity", "6m", "1e999", "31000000")) {
            check(!pos.preview(scene, partial))
            check(!scene.previewing && !scene.busy)
            check(!pos.finish(scene, partial, true))
            check(scene.entries.getValue(2L).x == -5.75)
        }
        check(pos.preview(scene, "4.5"))
        check(pos.finish(scene, "0.25", true) && !pos.changed)
        check(scene.entries.getValue(1L).x == 18.125 && !scene.history.canRedo)
        check(pos.preview(scene, "3"))
        check(pos.finish(scene, "3", false) && !scene.previewing && scene.history.cursor == 1)
        for (step in listOf("1", "10", "10.", "10.3", "10.36")) check(pos.preview(scene, step))
        check(pos.finish(scene, "10.36", true) && pos.changed)
        check(!scene.previewing && scene.history.cursor == 2 && scene.entries.getValue(1L).x == 28.36)
        check(scene.stopRecording() == 1)
        check(SceneReplay.read(tape).play().items.map { fieldNumber(it.x) } == listOf("28.36", "4.36"))
        check(scene.seek(1) && scene.primary == 2L)
        val distance = NumberEdit(9, "0", 12, offsets)
        check(distance.finish(scene, " 18 m ", true))
        check(scene.entries.values.all { it.values[9] == 18.0 && it.motion.channels.isEmpty() })
        scene.transaction("Load scale") {
            updateSelected { motion = Motion(mapOf(4 to listOf(FramePoint(0, 1.0)))) }
        }
        val keyed = NumberEdit(4, "1.00", 12, offsets)
        check(!keyed.finish(scene, "0", true))
        check(keyed.finish(scene, "2.5", true))
        check(scene.entries.values.all { it.axisValue(4, 12) == 2.5 && it.axisValue(4, 0) == 1.0 })
        check(keyed.next(false) == 5 && keyed.next(true) == 3)
        check(distance.next(false) == 0 && distance.next(true) == 5)
        val order = listOf(0, 1, 2, 6, 7, 8, 3, 4, 5, 9)
        for ((i, axis) in order.withIndex()) {
            val field = NumberEdit(axis, "0", 0, offsets)
            check(field.next(false) == order[(i + 1) % order.size])
            check(field.next(true) == order[(i + 9) % order.size])
        }
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun dragSampling() {
    val root = Files.createTempDirectory("rendermesh-offsets-drag")
    try {
        val scene = SceneDocument(root.resolve("scene.json"))
        scene.transaction("Create") { add(Placement()) }
        fun start(tool: Tool, axis: Int, x: Double, y: Double): HandleDrag {
            val item = scene.entries.getValue(1)
            val initial = item.values[if (tool == Tool.ROTATE) axis + 6 else axis]
            return HandleDrag(item, item.copyForEdit(), WorldAxisDrag(tool, axis, initial, x, y, 1.0), 0)
        }
        val click = start(Tool.MOVE, 2, 776.0, 671.0)
        check(!click.tick(scene, DragPointer(776.0, 671.0, snap = true)))
        check(!click.finish(scene, true, DragPointer(776.0, 671.0)) && scene.history.cursor == 1)

        val move = start(Tool.MOVE, 2, 776.0, 671.0)
        move.move(DragPointer(777.0, 671.0))
        check(!scene.previewing && scene.entries.getValue(1).z == 0.0)
        val current = DragPointer(985.0, 568.0)
        check(move.tick(scene, current))
        move.move(current)
        check(!move.tick(scene, current))
        check(fieldNumber(scene.entries.getValue(1).z) == "-3.12")
        check(move.finish(scene, true, DragPointer(486.0, 743.0)))
        check(fieldNumber(scene.entries.getValue(1).z) == "3.62" && scene.history.cursor == 2)

        val turn = start(Tool.ROTATE, 1, 906.0, 657.0)
        check(turn.tick(scene, DragPointer(1002.0, 643.0)))
        check(fieldNumber(checkNotNull(turn.rotationDegrees)) == "96.14")
        turn.move(DragPointer(800.0, 650.0, fast = true))
        check(fieldNumber(checkNotNull(turn.rotationDegrees)) == "96.14")
        check(!turn.finish(scene, false, null) && !scene.previewing && scene.history.cursor == 2)
        check(scene.entries.getValue(1).values[7] == 0.0)
        val last = start(Tool.ROTATE, 1, 906.0, 657.0)
        check(last.finish(scene, true, DragPointer(758.0, 713.0)))
        check(fieldNumber(scene.entries.getValue(1).values[7]) == "211.44")
        check(scene.seek(1) && scene.entries.getValue(1).z == 0.0)
        check(!scene.previewing)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun dragClock() {
    val root = Files.createTempDirectory("rendermesh-drag-clock")
    try {
        val scene = SceneDocument(root.resolve("clock.json"))
        scene.transaction("Create") { add(Placement()) }
        val item = scene.entries.getValue(1)
        fun begin() = HandleDrag(item, item.copyForEdit(), WorldAxisDrag(Tool.MOVE, 0, 0.0, 0.0, 0.0, 1.0), 0)
        fun position() = scene.entries.getValue(1).x
        for (hz in listOf(24, 30, 60, 144, 240)) {
            val drag = begin()
            var lastTick = 0
            var expected = 0.0
            for (frame in 1..hz) {
                val ms = frame * 1000 / hz
                val pointer = DragPointer(ms.toDouble(), (ms / 3).toDouble())
                if (ms / 50 > lastTick) {
                    check(drag.tick(scene, pointer))
                    lastTick = ms / 50
                    expected = (ms - ms / 3) * .01
                }
                drag.move(pointer)
                check(position() == expected) { "Unexpected sample at $ms ms, $hz Hz" }
            }
            check(!drag.finish(scene, false, null) && position() == 0.0 && scene.history.cursor == 1)
        }
        val drag = begin()
        drag.move(DragPointer(4.0, 0.0))
        val fast = DragPointer(110.0, 1.0, fast = true)
        check(drag.tick(scene, fast) && fieldNumber(position()) == "10.54")
        check(!drag.tick(scene, fast.copy(fast = false)))
        check(drag.tick(scene, fast.copy(snap = true)) && fieldNumber(position()) == "10.50")
        check(drag.tick(scene, fast) && fieldNumber(position()) == "10.54")
        check(!drag.tick(scene, DragPointer(Double.NaN, 0.0)))
        drag.move(DragPointer(120.0, 1.0, fine = true))
        check(drag.tick(scene, null) && fieldNumber(position()) == "10.55")
        check(!drag.tick(scene, null))
        check(drag.finish(scene, true, null) && fieldNumber(position()) == "10.55")
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun snapAndReturn() {
    val root = Files.createTempDirectory("rendermesh-snap")
    try {
        val scene = SceneDocument(root.resolve("snap.json"))
        val item = Placement().apply { moveTo(0.0, 101.0, 3.0) }.withPlacementOrigin()
        val eye = Vector3d(0.0, 101.0, 0.0)
        val session = SelectionOffsets()
        scene.transaction("Place") { add(item) }
        session.bind(scene.selection, scene.entries::get)
        scene.transaction("Snap") { snapTo(1L, 63.25, 0) }
        val snapped = scene.entries.getValue(1)
        check(snapped.y == 63.25 && session.value(snapped, 1) == 0.0 && session.distance(snapped, eye) == 3)
        scene.transaction("Lift") { setField("y", .75, 0, relative = true, offsets = session) }
        check(scene.entries.getValue(1).y == 64.0)
        check(scene.seek(1) && session.value(scene.entries.getValue(1), 1) == 0.0)
        check(scene.seek(3) && session.value(scene.entries.getValue(1), 1) == .75)
        scene.transaction("Reset") { resetPose(0, session) }
        check(scene.entries.getValue(1).y == 63.25)
        check(!scene.entries.getValue(1).motion.animated)
        scene.transaction("Load height") {
            update(1L) { motion = Motion(mapOf(1 to listOf(FramePoint(0, y)))) }
        }
        scene.transaction("Keyed snap") { snapTo(1L, 60.0, 20) }
        val animated = scene.entries.getValue(1)
        check(animated.axisValue(1, 0) == 63.25 && animated.axisValue(1, 20) == 60.0)
        check(animated.placementOrigin == snapped.placementOrigin)
        scene.transaction("Lock") { update(1) { motion = motion.copy(locked = setOf(Track.POSITION)) } }
        check(runCatching { scene.transaction("Blocked") { snapTo(1, 5.0, 0) } }.isFailure)
        check(scene.entries.getValue(1).axisValue(1, 20) == 60.0)
    } finally {
        root.toFile().deleteRecursively()
    }
}
