package io.github.micheanl.rendermesh.preview.viewport

import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.Page
import java.nio.file.Files
import java.nio.file.Path

internal fun cameraReplayTest() {
    val root = Files.createTempDirectory("rendermesh-camera-replay")
    try {
        legacyControlView(root)
        retiredControlViews(root)
        cameraNavigation(root)
        rejectInvalidCameras(root)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun legacyControlView(root: Path) {
    val tape = root.resolve("legacy.json")
    val scene = SceneDocument(root.resolve("legacy-scene.json"))
    val inspector = ReplayView(Page.INSPECTOR.name, Panel.DISPLAY.name, Tool.ROTATE, local = false)
    scene.startRecording(tape)
    scene.recordView(inspector)
    scene.recordView(ReplayView())
    check(scene.stopRecording() == 2)
    val original = Files.readString(tape)
    val legacy = """{"version":1,"initial":{"items":[],"selection":[]},"steps":[""" +
        """{"kind":"VIEW","selection":[],"view":{"page":"INSPECTOR","panel":"DISPLAY","tool":"ROTATE","local":false}},""" +
        """{"kind":"VIEW","selection":[],"view":{}}],"checksum":"09ced85c5ed797b8985e2a3d4963722640671806a5a444e56c9e80315b79cee5"}"""
    check(original == legacy) { original }
    SceneReplay.read(tape).watch().use { player ->
        check(player.advance() && player.view == inspector)
        check(player.advance() && player.view == ReplayView() && player.finished)
    }
}

private fun retiredControlViews(root: Path) {
    val tape = root.resolve("retired-views.json")
    val legacy = """{"version":1,"initial":{"items":[],"selection":[]},"steps":[""" +
        """{"kind":"VIEW","selection":[],"view":{"page":"GRAPH","panel":"DISPLAY"}},""" +
        """{"kind":"VIEW","selection":[],"view":{"page":"TIMELINE","panel":"BEHAVIOR","tool":"SCALE"}},""" +
        """{"kind":"VIEW","selection":[],"view":{"page":"INSPECTOR","panel":"BEHAVIOR","local":false}}""" +
        """],"checksum":"2f506ceb0dfbd009aefa84962e6e3dc77b0f4c597afb63fc187fdcfa7d6c3550"}"""
    Files.writeString(tape, legacy)
    SceneReplay.read(tape).watch().use { player ->
        check(player.advance() && player.view?.page == Page.SCENE && player.view?.panel == Panel.DISPLAY)
        check(player.advance() && player.view?.page == Page.SCENE && player.view?.panel == Panel.BASE)
        check(player.view?.tool == Tool.SCALE)
        check(player.advance() && player.finished && player.view?.page == Page.INSPECTOR)
        check(player.view?.panel == Panel.BASE && player.view?.local == false)
        check(player.seek(1) && player.seek(3) && player.finished)
    }
    check(Files.readString(tape) == legacy)
    for (code in listOf("GRAPH", "BEHAVIOR")) {
        Files.writeString(tape, legacy.replaceFirst(code, "UNKNOWN"))
        check(runCatching { SceneReplay.read(tape) }.isFailure)
    }
    Files.writeString(tape, legacy.replaceFirst("GRAPH", "TIMELINE"))
    val changed = SceneReplay.read(tape)
    check(runCatching { changed.play() }.isFailure)
}

private fun cameraNavigation(root: Path) {
    val path = root.resolve("camera.json")
    val tape = root.resolve("views.json")
    val scene = SceneDocument(path)
    val free = SavedView(-3.25, 63.5, 24.0, -8.5f, 18f, roll = -3f, fov = 90f, distance = 3.0)
    val ortho = free.copy(height = 6.0)
    val top = ortho.copy(yaw = 180f, pitch = 90f, roll = 0f)
    fun show(camera: SavedView) = scene.recordView(ReplayView(camera = camera))
    scene.startRecording(tape)
    repeat(10) { show(free.copy()) }
    scene.transaction("Import") { add(Placement(name = "Test")) }
    show(ortho)
    scene.save(true)
    scene.load()
    show(ortho)
    show(top)
    show(free)
    check(scene.stopRecording() == 7)
    val original = Files.readString(path)
    val replay = SceneReplay.read(tape)
    replay.watch().use { first ->
        replay.watch().use { second ->
            check(first.view == null && second.advance() && second.view?.camera == free)
            check(first.seek(7) && first.view?.camera == free && first.finished)
            check(first.seek(6) && first.view?.camera == top)
            check(first.seek(5) && first.view?.camera == ortho && first.scene.primary == 1L)
            check(first.seek(2) && first.view?.camera == free && first.scene.primary == 1L)
            check(first.advance() && first.view?.camera == ortho)
            check(second.view?.camera == free && second.scene.entries.isEmpty())
            check(first.seek(0) && first.view == null)
            check(first.seek(6) && first.view?.camera == top && first.advance() && first.finished)
        }
    }
    check(replay.play().items.single().name == "Test" && Files.readString(path) == original)
}

private fun rejectInvalidCameras(root: Path) {
    val near = SavedView(0.0, 0.0, 0.0, 0f, -90f, fov = 1f, distance = .06, height = .001)
    val far = near.copy(pitch = 90f, fov = 135f, distance = 1e8, height = 1e8)
    val scene = SceneDocument(root.resolve("safety.json"))
    val tape = root.resolve("bounds.json")
    scene.startRecording(tape)
    scene.recordView(ReplayView(camera = near))
    for (invalid in listOf(
        near.copy(x = Double.NaN), near.copy(y = Double.POSITIVE_INFINITY), near.copy(z = Double.NEGATIVE_INFINITY),
        near.copy(yaw = Float.NaN), near.copy(pitch = -91f), near.copy(roll = Float.POSITIVE_INFINITY),
        near.copy(fov = 136f), near.copy(distance = 0.0), near.copy(height = Double.NaN),
        near.copy(height = -1.0), near.copy(height = .0001), near.copy(height = 1e9),
    )) {
        check(runCatching { scene.recordView(ReplayView(camera = invalid)) }.exceptionOrNull() is IllegalArgumentException)
    }
    scene.recordView(ReplayView(camera = far))
    check(scene.stopRecording() == 2)
    SceneReplay.read(tape).watch().use { player ->
        check(player.advance() && player.view?.camera == near)
        check(player.advance() && player.view?.camera == far)
    }
    val original = Files.readString(tape)
    val corrupt = root.resolve("bad-camera.json")
    fun changeHeight(value: String) {
        val modified = original.replaceFirst("\"height\":0.001", "\"height\":$value")
        check(modified != original)
        Files.writeString(corrupt, modified)
    }
    for (value in listOf("-1.0", "0.0001", "1e9", "1e999", "NaN")) {
        changeHeight(value)
        check(runCatching { SceneReplay.read(corrupt) }.isFailure)
    }
    changeHeight("2.0")
    val output = root.resolve("invalid-export.json")
    check(runCatching { SceneReplay.read(corrupt).play(output, through = 0) }.isFailure && Files.notExists(output))
}
