package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.playback.BonePose
import io.github.micheanl.rendermesh.preview.viewport.SavedView
import io.github.micheanl.rendermesh.preview.viewport.orthoProjection
import io.github.micheanl.rendermesh.scene.DrawMode
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Vector3d

internal fun editorHistoryTests() {
    val directory = Files.createTempDirectory("rendermesh-history")
    val file = directory.resolve("scene.json")
    try {
        editingTransactions(file)
        reloadReplacesScene(file)
        previewAndSave(file)
        mergingGestures(file)
        renderHistory(file)
        mixedHistory(file)
        sceneRecovery(file)
        cameraViews()
    } finally {
        Files.deleteIfExists(file)
        Files.deleteIfExists(directory.resolve("scene.json.bak"))
        Files.deleteIfExists(directory.resolve("recovered.json"))
        Files.deleteIfExists(directory)
    }
}

private fun editingTransactions(file: Path) {
    val scene = SceneDocument(file)
    val source = Placement(name = "A")
    check(scene.transaction("Create") {
        add(source)
        add(Placement(name = "B"))
        add(Placement(name = "C"))
        select(listOf(3L, 1L, 3L))
    })
    source.name = "changed"
    check(scene.entries.getValue(1).name == "A")
    check(scene.primary == 1L && scene.history.cursor == 1)
    check(scene.transaction("Array") {
        move(-1.5, 2.0, 3.0)
        updateSelected { group = "Set/A" }
        duplicate(1.0)
        updateSelected { name += " copy" }
    })
    check(scene.history.cursor == 2 && scene.history.label(2) == "Array")
    check(scene.selection.toList() == listOf(4L, 5L))
    check(scene.entries.getValue(4).name == "C copy" && scene.entries.getValue(5).x == -0.5)
    check(scene.entries.getValue(3).x == -1.5 && scene.entries.getValue(2).x == 0.0)
    check(scene.seek(1))
    check(scene.entries.keys.toList() == listOf(1L, 2L, 3L) && scene.entries.getValue(3).group.isEmpty())
    check(scene.selection.toList() == listOf(3L, 1L))
    check(runCatching {
        scene.transaction("Reject") {
            delete()
            add(Placement(name = "Temp"))
            update(2) { group = "A//B" }
        }
    }.exceptionOrNull() is IllegalArgumentException)
    check(scene.primary == 1L && scene.history.canRedo && scene.entries.keys.toList() == listOf(1L, 2L, 3L))
    check(scene.seek(2))
    scene.select(listOf(4L, 2L))
    check(scene.transaction("Delete") { delete() })
    check(scene.selection.isEmpty() && scene.entries.keys.toList() == listOf(1L, 3L, 5L))
    check(scene.seek(2))
    check(scene.selection.toList() == listOf(4L, 2L))
    check(scene.entries.keys.toList() == (1L..5L).toList())
    check(scene.seek(0) && scene.entries.isEmpty())
    check(scene.seek(3) && scene.entries.keys.toList() == listOf(1L, 3L, 5L))
    check(scene.seek(2))
    check(!scene.transaction("No change") { updateSelected { } })
    check(scene.history.canRedo)
    check(scene.transaction("Branch") { duplicate() })
    check(!scene.history.canRedo && scene.selection.toList() == listOf(6L, 7L))
}

private fun previewAndSave(file: Path) {
    Files.writeString(file, """[{"id":1,"name":"A"},{"id":2,"name":"B","category":"ITEM","origin":[8,9,10]}]""")
    fun read() = SceneDocument(file).also { it.load() }
    val scene = read()
    scene.select(listOf(1L, 2L))
    scene.previewEdit { move(2.0, 0.0, 0.0) }
    scene.previewEdit { move(5.25, 0.0, 0.0) }
    check(scene.previewing && !scene.history.canUndo && !scene.busy)
    check(scene.entries.getValue(1).x == 5.25 && scene.entries.getValue(2).values[0] == 5.25)
    scene.save(true)
    check(read().entries.getValue(1).x == 0.0)
    scene.finishPreview(false)
    check(!scene.previewing && !scene.history.canUndo && scene.entries.getValue(1).x == 0.0)
    scene.previewEdit { duplicate() }
    check(scene.primary == 4L)
    scene.finishPreview(false)
    check(scene.primary == 2L)
    scene.previewEdit {
        duplicate()
        updateSelected {
            bones = mapOf(5 to BonePose())
            group = "Group/Child"
        }
    }
    check(scene.finishPreview(true, "Duplicate"))
    check(scene.primary == 4L && scene.history.size == 1)
    scene.save(true)
    val copy = read()
    check(copy.entries.getValue(4).bones == mapOf(5 to BonePose()))
    check(copy.entries.getValue(4).group == "Group/Child")
    check(scene.seek(0) && scene.entries.size == 2)
    check(scene.primary == 2L && scene.seek(1) && scene.primary == 4L)
}

private fun mergingGestures(file: Path) {
    val scene = SceneDocument(file)
    scene.put(Placement(1), 1)
    scene.history.gesture(true)
    for (i in 1..6) scene.put(Placement(1, name = i.toString()), 1)
    scene.history.gesture(false)
    check(scene.history.size == 2 && scene.seek(1))
    check(scene.entries.getValue(1).name == "object")
    scene.history.gesture(true)
    scene.put(Placement(1, name = "moved"), 1)
    scene.put(Placement(1), 1)
    scene.history.gesture(false)
    check(scene.history.cursor == 1 && scene.history.canRedo)
    check(scene.seek(2) && scene.entries.getValue(1).name == "6")
    repeat(130) { scene.put(Placement(1, name = "new $it"), 1) }
    scene.history.gesture(true)
    scene.put(Placement(1, name = "pending"), 1)
    check(scene.history.cursor == 128 && scene.history.label(128).endsWith("pending"))
    scene.put(Placement(1, name = "new 129"), 1)
    scene.history.gesture(false)
    check(scene.history.cursor == 128 && scene.seek(0))
    check(scene.entries.getValue(1).name == "new 1")
}

private fun renderHistory(file: Path) {
    val scene = SceneDocument(file)
    var settings = EditorSettings()
    fun configure(next: EditorSettings) {
        scene.history.configure(settings, next)
        settings = next
    }
    fun seek(target: Int) = scene.seek(target) { settings = it.applyTo(settings) }
    configure(settings.copy(mode = DrawMode.MESH_SHADER))
    check(settings.mode == DrawMode.MESH_SHADER && scene.history.size == 1)
    check(seek(0) && settings == EditorSettings())
    check(seek(1) && settings.mode == DrawMode.MESH_SHADER && !scene.busy)
    configure(settings.copy(format = null))
    configure(settings.copy(bright = true))
    configure(settings.copy(pixelError = .25f))
    configure(settings.copy(bright = true))
    check(scene.history.size == 4 && settings.format == null && settings.bright && settings.pixelError == .25f)
    val preferences = EditorSettings(
        bindings = mapOf("copy" to "C"), macros = mapOf("sample" to listOf("select all")),
        bookmarks = mapOf("camera" to SavedView(0.0, 1.0, 0.0, 0f, 0f)),
    )
    configure(settings.rendering.applyTo(preferences))
    val pipeline = settings
    scene.history.gesture(true)
    for (value in 101..300) configure(settings.copy(lighting = settings.lighting.copy(brightness = value)))
    scene.history.gesture(false)
    check(scene.history.size == 5 && settings.lighting.brightness == 300)
    val light = settings.lighting.copy(shadows = false)
    configure(settings.copy(lighting = light))
    check(scene.history.size == 6 && !settings.lighting.shadows)
    check(scene.history.label(5) != scene.history.label(4))
    val final = settings
    check(seek(5) && settings.lighting == LightingOptions(brightness = 300))
    check(seek(4) && settings == pipeline)
    check(seek(0) && settings == preferences && !scene.busy)
    scene.history.gesture(true)
    configure(settings.copy(pixelError = 3f))
    configure(settings.copy(pixelError = .5f))
    scene.history.gesture(false)
    check(runCatching { configure(settings.copy(pixelError = Float.NaN)) }.isFailure)
    check(runCatching { configure(settings.copy(pixelError = 9f)) }.isFailure)
    check(scene.history.canRedo && seek(6) && settings == final)
    val json = Json.encodeToString(EditorSettings.serializer(), settings)
    check("\"rendering\"" !in json && Json.decodeFromString(EditorSettings.serializer(), json) == final)
    check(seek(2) && settings.format == null && !settings.bright && settings.pixelError == .5f)
    configure(settings.copy(mode = DrawMode.INDEXED))
    check(!scene.history.canRedo && scene.history.size == 3 && settings.mode == DrawMode.INDEXED)
}

private fun mixedHistory(file: Path) {
    val scene = SceneDocument(file)
    scene.transaction("Create") {
        add(Placement(name = "A"))
        add(Placement(name = "B"))
    }
    var settings = EditorSettings()
    val bright = settings.copy(bright = true)
    scene.history.gesture(true)
    scene.history.configure(settings, bright) { scene.put(Placement(2, name = "B2"), 2) }
    settings = bright
    scene.history.gesture(false)
    scene.select(listOf(2L, 1L))
    fun seek(target: Int) = scene.seek(target) { settings = it.applyTo(settings) }
    check(scene.history.size == 3 && seek(2) && !settings.bright)
    check(scene.selection.toList() == listOf(2L, 1L) && scene.entries.getValue(2).name == "B2")
    check(seek(1) && scene.primary == 2L && scene.entries.getValue(2).name == "B")
    check(seek(3) && settings == bright && scene.entries.getValue(2).name == "B2")
    check(seek(0) && scene.entries.isEmpty() && !settings.bright)
}

private fun sceneRecovery(file: Path) {
    val backup = file.resolveSibling("scene.json.bak")
    val destination = file.resolveSibling("recovered.json")
    val duplicate = """[{"id":4},{"id":4}]"""
    Files.writeString(file, duplicate)
    val scene = SceneDocument(file)
    check(runCatching(scene::load).isFailure)
    check(scene.entries.isEmpty())
    for (invalid in listOf(duplicate, """[{"id":1,"group":"../bad"}]""", """[{"id":0}]""")) {
        Files.writeString(backup, invalid)
        check(runCatching { scene.recoverTo(destination) }.isFailure)
        check(Files.notExists(destination))
    }
    Files.writeString(backup, """[{"id":2}]""")
    scene.recoverTo(destination)
    check(Files.readString(file) == duplicate)
    check(SceneDocument(destination).apply { load() }.entries.keys == setOf(2L))
}

private fun cameraViews() {
    val original = SavedView(1.0, 2.0, 3.0, 180f, 0f)
    check(original.valid() && !original.copy(y = Double.NaN).valid())
    check(!original.copy(height = -1.0).valid() && !original.copy(pitch = 91f).valid())
    val center = Vector3d(14.0, -2.0, 100.0)
    for (aspect in listOf(0.5, 1.0, 2.0)) for (pitch in listOf(-90f, 0f, 90f)) {
        val view = original.copy(pitch = pitch).fit(center, 2.0, aspect)
        for (camera in listOf(view, view.orthographic(), view.zoom(1.0), view.orthographic().zoom(-1.0).perspective())) {
            check(camera.valid() && camera.pivot().distance(center) < 1e-8)
        }
    }
    for (reverse in listOf(true, false)) for (zeroToOne in listOf(true, false)) {
        val projection = Matrix4f()
        orthoProjection(projection, 8f, 4f, 512f, reverse, zeroToOne, false)
        check(projection.m33() == 1f && projection.m00() == .25f && projection.m11() == .5f)
        val near = projection.m32() - .05f * projection.m22()
        check(kotlin.math.abs(near - if (reverse) 1f else if (zeroToOne) 0f else -1f) < 1e-6f)
    }
    val culling = Matrix4f()
    orthoProjection(culling, .01f, .01f, 512f, false, false, true)
    val frustum = FrustumIntersection(culling.rotateYXZ(.9f, .7f, .4f))
    check(frustum.intersectAab(-8f, -8f, -8f, 8f, 8f, 8f) == FrustumIntersection.INSIDE)
}

private fun reloadReplacesScene(file: Path) {
    Files.writeString(file, """[{"id":1},{"id":2},{"id":4}]""")
    val scene = SceneDocument(file)
    scene.load()
    scene.select(listOf(2L, 4L, 1L))
    scene.transaction("Move") { move(.5, 0.0, 0.0) }
    check(runCatching(scene::load).isFailure)
    check(scene.busy && scene.primary == 1L && scene.entries.getValue(1L).x == .5)
    scene.save(true)
    scene.previewEdit { delete() }
    check(runCatching(scene::load).isFailure && scene.previewing)
    scene.finishPreview(false)
    Files.writeString(file, """[{"id":2},{"id":1,"name":"changed"}]""")
    scene.load()
    check(scene.entries.keys.toList() == listOf(2L, 1L))
    check(scene.entries.getValue(1L).name == "changed")
    check(scene.selection.toList() == listOf(2L, 1L))
    check(!scene.busy && scene.history.size == 0)
    scene.transaction("Add") { check(add(Placement()) == 3L) }
}
