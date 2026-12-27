package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.commands.setField
import io.github.micheanl.rendermesh.preview.playback.FramePoint
import io.github.micheanl.rendermesh.preview.playback.Motion
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random

internal fun replayInvariants() {
    val root = Files.createTempDirectory("rendermesh-replay-invariants")
    try {
        replayBranch(root)
        for (seed in listOf(7, 91)) replayLongSequence(root, seed)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun replayBranch(root: Path) {
    val scene = SceneDocument(root.resolve("branch.json"))
    scene.transaction("Seed") {
        repeat(4) { add(Placement(name = "M$it")) }
        select(listOf(3L, 1L))
    }
    scene.transaction("Delete") { delete() }
    scene.history.configure(EditorSettings(), EditorSettings(bright = true))
    scene.save(true)
    val tape = root.resolve("branch-tape.json")
    scene.startRecording(tape)
    check(scene.seek(1))
    scene.select(listOf(1L, 3L))
    check(scene.seek(3) && scene.seek(1))
    scene.select(listOf(2L))
    scene.history.gesture(true)
    repeat(16) { scene.transaction("") { move(.125, 0.0, 0.0) } }
    check(scene.stopRecording() == 6 && !scene.history.canRedo)
    val replay = SceneReplay.read(tape)
    val restored = replay.play(through = 1)
    check(restored.items.map { it.name } == listOf("M0", "M1", "M2", "M3"))
    check(restored.selection == listOf(3L, 1L))
    check(replay.play(through = 2).selection == listOf(1L, 3L))
    check(replay.play(through = 3).items.map { it.id } == listOf(2L, 4L))
    val final = replay.play()
    check(final.selection == listOf(2L) && final.items.map { it.x } == listOf(0.0, 2.0, 0.0, 0.0))
}

private fun replayLongSequence(root: Path, seed: Int) {
    val random = Random(seed)
    val scene = SceneDocument(root.resolve("scene-$seed.json"))
    val tape = root.resolve("tape-$seed.json")
    scene.transaction("Seed") {
        val animated = Motion(mapOf(7 to listOf(FramePoint(0, 0.0))))
        repeat(5) {
            val item = Placement(name = "model $it", motion = if (it % 2 == 0) animated else Motion())
            item.moveTo(random.nextDouble(), 64.0, -it.toDouble())
            add(item)
        }
    }
    scene.startRecording(tape)
    repeat(156) { step ->
        val ids = scene.entries.keys.shuffled(random)
        scene.select(ids.take(random.nextInt(1, minOf(3, ids.size) + 1)))
        scene.transaction("Edit $step") {
            when (random.nextInt(5)) {
                0 if ids.size > selection.size -> delete()
                1 if ids.size < 6 -> duplicate(.5)
                2 -> updateSelected { enabled = !enabled }
                3 -> setField("ry", step + .25, 12)
                else -> move(-.125, .25, 0.0)
            }
        }
        if (step % 13 == 9) {
            val cursor = scene.history.cursor
            check(scene.seek(cursor - 2))
            if (random.nextBoolean()) check(scene.seek(cursor))
        }
    }
    check(scene.history.size == 128)
    scene.stopRecording()
    val actual = SceneReplay.read(tape).play()
    check(actual.selection == scene.selection.toList()) { "Selection mismatch, seed $seed" }
    check(actual.items.map { it.id } == scene.entries.keys.toList()) { "Order mismatch, seed $seed" }
    for (item in actual.items) check(item.sameAs(scene.entries[item.id])) { "Mismatch for #${item.id}, seed $seed" }
}
