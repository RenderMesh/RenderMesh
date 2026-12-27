package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.commands.axisValue
import io.github.micheanl.rendermesh.preview.playback.FramePoint
import io.github.micheanl.rendermesh.preview.playback.Motion
import io.github.micheanl.rendermesh.preview.playback.Track
import io.github.micheanl.rendermesh.preview.scene.*
import java.nio.file.Files
import kotlin.math.abs

internal fun directTransformTest() {
    val move = DirectTransform(Tool.MOVE, 0, false)
    check(move.axis == 0 && move.value == 0.0)
    move.drag(64.0, false, false)
    move.drag(40.0, true, false)
    check(move.value == 1.0625)
    move.drag(0.0, false, true)
    check(move.value == 1.0)
    move.drag(0.0, false, false)
    check(move.value == 1.0625)
    check(move.type('-') && move.value == null)
    check(move.type('.') && move.value == null)
    check(!move.type('.') && !move.type('+') && !move.type('e'))
    check(move.type('5') && move.value == -.5)
    move.constrain(2)
    check(move.label == "move z -.5 world")
    move.drag(512.0, false, false)
    repeat(3) { move.backspace() }
    check(move.input.isEmpty() && move.value == 1.0625)
    move.constrain(2)
    check(move.axis == 0)
    rotationAndScale()
    transformSession()
}

private fun rotationAndScale() {
    val edit = SceneEdit(listOf(Placement(1L)), listOf(1L))
    val rotate = DirectTransform(Tool.ROTATE, 0, false)
    rotate.drag(36.0, false, true)
    check(rotate.axis == 1 && rotate.value == 15.0)
    rotate.apply(edit)
    check(abs(edit.entries.single().values[7] - 15.0) < 1e-9)
    val scale = DirectTransform(Tool.SCALE, 0, true)
    scale.drag(23.0, false, true)
    check(scale.axis == -1 && scale.value == 1.2)
    scale.apply(edit)
    scale.constrain(1)
    check(scale.type('0') && scale.value == null)
    check(runCatching { scale.apply(edit) }.exceptionOrNull() is IllegalArgumentException)
    check(scale.type('.') && scale.type('5'))
    scale.apply(edit)
    check(!edit.entries.single().motion.animated)
    check(edit.entries.single().values.slice(3..5) == listOf(1.2, .6, 1.2))
    scale.constrain(1)
    check(scale.axis == -1)
}

private fun transformSession() {
    val root = Files.createTempDirectory("rendermesh-direct")
    try {
        val scene = SceneDocument(root.resolve("scene.json"))
        val animatedX = Motion(mapOf(0 to listOf(FramePoint(0, 0.0))))
        scene.transaction("Seed") {
            add(Placement().apply { set(7, 90.0) })
            add(Placement(motion = animatedX))
            select(listOf(1L, 2L))
        }
        val tape = root.resolve("moves.json")
        scene.startRecording(tape)
        incompleteInput(scene)
        val world = DirectTransform(Tool.MOVE, 0, false)
        check(world.type('+') && world.type('2'))
        scene.previewEdit { world.apply(this) }
        check(scene.entries.values.all { it.axisValue(0, 0) == 2.0 && it.z == 0.0 })
        scene.finishPreview(false)
        check(scene.entries.values.all { it.x == 0.0 })
        val local = DirectTransform(Tool.MOVE, 12, true)
        repeat(32) {
            local.drag(2.0, false, false)
            scene.previewEdit { local.apply(this) }
        }
        check(scene.finishPreview(true, local.label) && scene.history.cursor == 2)
        check(scene.stopRecording() == 1)
        val result = SceneReplay.read(tape).play()
        check(result.selection == listOf(1L, 2L))
        check(abs(result.items[0].axisValue(2, 12) + 1.0) < 1e-9)
        check(result.items[1].axisValue(0, 12) == 1.0 && result.items[1].axisValue(0, 0) == 0.0)
        check(!result.items[0].motion.animated && result.items[1].motion.channels.keys == setOf(0))
        check(scene.seek(1) && scene.entries.getValue(2L).motion == animatedX)
        scene.transaction("Lock") { update(2L) { motion = motion.copy(locked = setOf(Track.POSITION)) } }
        for (move in listOf(world, local)) {
            check(runCatching { scene.previewEdit { move.apply(this) } }.exceptionOrNull() is IllegalArgumentException)
            check(!scene.previewing && scene.entries.getValue(1L).x == 0.0 && !scene.entries.getValue(1L).motion.animated)
        }
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun incompleteInput(scene: SceneDocument) {
    val edit = DirectTransform(Tool.MOVE, 0, false)
    edit.drag(128.0, false, false)
    edit.preview(scene)
    check(edit.error.isEmpty() && scene.previewing && scene.entries.getValue(1L).x == 2.0)
    check(edit.type('-'))
    edit.preview(scene)
    check(edit.error.isNotEmpty() && !scene.previewing && scene.entries.getValue(1L).x == 0.0)
    check(!scene.finishPreview(true, edit.label) && scene.history.cursor == 1)
    check(edit.type('4'))
    edit.preview(scene)
    check(edit.error.isEmpty() && scene.entries.getValue(1L).x == -4.0)
    check(!scene.finishPreview(false) && scene.history.cursor == 1)
}
