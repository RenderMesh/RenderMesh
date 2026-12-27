package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.panels.fieldNumber
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.round

private const val TICK_US = 50_000
private const val CONTROL_MEDIAN_PHASE_US = 39_324

private class Capture(row: String) {
    private val cells = row.split('\t')
    val frame = cells[0].toInt()
    val time = cells[1].toInt()
    val pointer = DragPointer(cells[2].toDouble(), cells[3].toDouble())
    val modelChanged = cells[4].toInt() >= 500
    val tool = when (cells[5]) {
        "RotY" -> Tool.ROTATE
        "PosX" -> Tool.MOVE
        else -> error(cells[5])
    }
    val model = cells[6].toDouble()
    val display = cells[7]

    val tickTime get() = time - Math.floorMod(time - CONTROL_MEDIAN_PHASE_US, TICK_US)
}

private class SampleWindow(private val before: DragPointer, private val after: DragPointer) {
    fun inferPointer(start: Capture, now: Capture): DragPointer {
        val rotate = now.tool == Tool.ROTATE
        fun distance(p: DragPointer) = p.x - start.pointer.x - if (rotate) 0.0 else p.y - start.pointer.y
        val pixels = round((now.model - start.model) * if (rotate) 1.0 else 100.0)
        val span = distance(after) - distance(before)
        val fraction = if (span == 0.0) 0.0 else (pixels - distance(before)) / span
        check(fraction in 0.0..1.0)
        val y = round(before.y + (after.y - before.y) * fraction)
        val x = start.pointer.x + pixels + if (rotate) 0.0 else y - start.pointer.y
        check(x in before.x..after.x && y in after.y..before.y)
        return DragPointer(x, y)
    }

    fun adjacentSamples(center: DragPointer, tool: Tool) = (-1..1).map { offset ->
        if (tool == Tool.ROTATE) center.copy(y = center.y + offset) else center.copy(x = center.x + offset)
    }.filter { it.x in before.x..after.x && it.y in after.y..before.y }
}

internal fun gizmoReplayChecks() {
    val file = checkNotNull(Capture::class.java.getResourceAsStream("/gizmo-drag.tsv"))
    val frames = file.bufferedReader().useLines { lines -> lines.drop(1).map(::Capture).toList() }
    check(frames.map { it.frame } == (1086..1122).toList() + (1230..1245).toList())
    val root = Files.createTempDirectory("rendermesh-gizmo-replay")
    try {
        for ((tool, trace) in frames.groupBy { it.tool }) replayDrag(root, tool, trace)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun replayDrag(root: Path, tool: Tool, trace: List<Capture>) {
    val scene = SceneDocument(root.resolve("scene.json"))
    val session = SelectionOffsets()
    scene.transaction("Insert") { add(Placement()) }
    session.bind(scene.selection, scene.entries::get)
    val rotate = tool == Tool.ROTATE
    if (!rotate) scene.transaction("Offset") { move(4.97, 0.0, 0.0) }
    val field = if (rotate) 7 else 0
    val axis = if (rotate) 1 else 0
    val first = trace.first()
    val start = first.pointer
    fun item() = scene.entries.getValue(1)
    val base = item()
    fun input() = WorldAxisDrag(tool, axis, base.values[field], start.x, start.y, 1.0)
    val drag = HandleDrag(base, base.copyForEdit(), input(), 0)
    val probe = base.copyForEdit()
    val nearby = input()
    fun displayed(): String {
        val model = fieldNumber(session.value(item(), field))
        val label = drag.rotationDegrees?.let(::fieldNumber) ?: model
        check(model == label)
        return label
    }
    val tape = root.resolve("$tool.json")
    scene.startRecording(tape)
    scene.history.gesture(true)
    val history = scene.history.cursor
    var interval = SampleWindow(start, start)
    check(displayed() == first.display)
    var candidates = listOf(displayed())
    var expected = first.display
    for ((prev, now) in trace.zipWithNext()) {
        if (prev.time < now.tickTime) interval = SampleWindow(prev.pointer, now.pointer)
        val previous = displayed()
        if (now.modelChanged) {
            val sample = interval.inferPointer(first, now)
            expected = if (rotate) fieldNumber(round(now.model) - .01 * (sample.y - start.y))
                else fieldNumber(round(now.model * 100) / 100)
            check(drag.tick(scene, sample)) { "Missed model update at ${now.frame}" }
            candidates = interval.adjacentSamples(sample, tool).map { point ->
                nearby.apply(probe, point.x, point.y)
                fieldNumber(session.value(probe, field))
            }
        }
        val published = displayed()
        drag.move(now.pointer)
        check(displayed() == published && scene.history.cursor == history)
        check((previous != published) == now.modelChanged) { "Panel out of sync at ${now.frame}" }
        check((prev.display != now.display) == now.modelChanged)
        check(now.display in candidates) { "Frame ${now.frame} recorded ${now.display}, reachable $candidates" }
        check(published == expected) { "Frame ${now.frame} expected $expected from sampled pointer, got $published" }
    }
    check(drag.finish(scene, true, trace.last().pointer))
    scene.history.gesture(false)
    check(scene.history.cursor == history + 1 && scene.stopRecording() == 1)
    val result = SceneReplay.read(tape).play().items.single()
    check(fieldNumber(session.value(result, field)) == trace.last().display)
    check(scene.seek(history) && item().sameAs(base))
    check(scene.seek(history + 1) && item().sameAs(result))
}
