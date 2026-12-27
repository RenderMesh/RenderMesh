package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.ui.Page
import java.nio.file.Files
import java.nio.file.Path

internal fun replayNavigationTest() {
    val root = Files.createTempDirectory("rendermesh-navigation")
    try {
        navigateLongReplay(root)
        navigateLegacyReplay(root)
        navigateEmptyReplay(root)
        navigateViews(root)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun navigateLongReplay(root: Path) {
    val source = root.resolve("scene.json")
    val recording = root.resolve("tape.json")
    val scene = SceneDocument(source)
    scene.transaction("Initial") {
        repeat(3) { add(Placement()) }
        select(listOf(3L, 1L))
    }
    scene.startRecording(recording)
    repeat(256) { scene.transaction("Move") { move(.125, 0.0, 0.0) } }
    scene.transaction("Delete") { delete() }
    check(scene.seek(scene.history.cursor - 1))
    scene.save(true)
    scene.load()
    check(scene.stopRecording() == 260)
    val original = Files.readString(source)
    val tape = Files.readString(recording)
    val replay = SceneReplay.read(recording)
    replay.watch().use { player ->
        replay.watch().use { other ->
            check(!player.seek(-1) && !player.seek(261) && !player.seek(0))
            check(player.seek(player.total) && player.finished && !player.advance())
            check(other.index == 0 && other.scene.entries.getValue(1L).x == 0.0)
            check(other.advance() && other.scene.entries.getValue(1L).x == .125)
        }
        for (target in listOf(259, 258, 257, 0, 128, 129, 63, 256, 257, 258, 1, 260)) {
            check(player.seek(target) && !player.seek(target))
            check(player.index == target && player.current == replay.steps.getOrNull(target - 1))
            val state = player.scene
            check(state.entries.getValue(2L).x == 0.0)
            if (target == 257) {
                check(state.entries.keys.toList() == listOf(2L) && state.primary == null)
            } else {
                check(state.entries.keys.toList() == listOf(1L, 2L, 3L))
                check(state.selection.toList() == listOf(3L, 1L))
                check(state.entries.getValue(1L).x == minOf(target, 256) / 8.0)
            }
        }
    }
    check(Files.readString(source) == original && Files.readString(recording) == tape)
}

private fun navigateLegacyReplay(root: Path) {
    val path = root.resolve("legacy.json")
    Files.writeString(path, """{"version":1,"initial":{"items":[],"selection":[]},"steps":[{"kind":"SAVE","selection":[]}],"checksum":"a96ad1aa78ec7cb643e8c3078562e541fe57d7a2d58edb3cc31ace5ec8a8d02e"}""")
    SceneReplay.read(path).watch().use { player ->
        check(player.advance() && player.finished)
        check(player.seek(0) && player.current == null)
        check(player.seek(1) && player.finished)
    }
}

private fun navigateEmptyReplay(root: Path) {
    val source = root.resolve("untouched.json")
    val project = EditorProjects(source)
    project.replay(listOf("start", "empty"))
    project.replay(listOf("stop"))
    project.recording("empty").watch().use { player ->
        check(player.finished && player.total == 0 && player.view == null)
        check(!player.advance() && !player.seek(-1) && !player.seek(0) && !player.seek(1))
    }
    check(runCatching { project.recording("../empty") }.isFailure)
    check(Files.notExists(source) && project.names().isEmpty())
}

private fun navigateViews(root: Path) {
    val active = ReplayView(Page.INSPECTOR.name, Panel.DISPLAY.name, Tool.ROTATE, local = false)
    val clean = active.copy(recordedPage = Page.SCENE.name, clean = true, handles = false)
    val scene = SceneDocument(root.resolve("view-scene.json"))
    val tape = root.resolve("views.json")
    scene.recordView(active)
    scene.startRecording(tape)
    repeat(4) { scene.recordView(ReplayView()) }
    scene.previewEdit { add(Placement()) }
    scene.recordView(clean)
    scene.finishPreview(false)
    check(!scene.busy && !scene.history.canUndo && scene.entries.isEmpty())
    scene.history.gesture(true)
    scene.transaction("Import") { add(Placement()) }
    scene.recordView(active)
    check(scene.history.dragging && scene.history.cursor == 1)
    scene.history.gesture(false)
    scene.recordView(active)
    check(scene.seek(0))
    scene.recordView(clean)
    check(scene.history.canRedo && scene.seek(1))
    scene.save(true)
    scene.load()
    scene.recordView(clean)
    scene.recordView(ReplayView())
    check(scene.stopRecording() == 9)
    val replay = SceneReplay.read(tape)
    val player = replay.watch()
    player.use {
        check(it.view == null && it.scene.entries.isEmpty())
        check(it.advance() && it.view == ReplayView() && !it.scene.busy && !it.scene.history.canUndo)
        check(it.seek(3) && it.view == active && it.scene.primary == 1L)
        check(it.seek(5) && it.view == clean && it.scene.entries.isEmpty())
        check(it.seek(8) && it.view == clean && it.scene.primary == 1L)
        check(it.seek(4) && it.view == active && it.scene.primary == null)
        check(it.seek(0) && it.view == null)
        check(it.seek(9) && it.view == ReplayView() && it.finished)
    }
    check(!player.seek(0) && !player.advance())
    val original = Files.readString(tape)
    val modified = original.replace("INSPECTOR", "TIMELINE")
    check(original != modified)
    val tampered = Files.writeString(root.resolve("modified.json"), modified)
    val output = root.resolve("forbidden.json")
    check(runCatching { SceneReplay.read(tampered).play(output, through = 1) }.isFailure)
    check(Files.notExists(output))
}
