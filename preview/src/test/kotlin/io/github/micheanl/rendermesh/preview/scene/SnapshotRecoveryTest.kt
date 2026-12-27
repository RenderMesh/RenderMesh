package io.github.micheanl.rendermesh.preview.scene

import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlinx.serialization.builtins.serializer

@OptIn(ExperimentalPathApi::class)
internal fun recoveryChecks() {
    val directory = Files.createTempDirectory("rendermesh-recovery")
    try {
        val legacy = directory.resolve("old.editor.json")
        Files.writeString(legacy, """{"workspace":{"showIcons":false,"scale":125,"workspace":"MATERIAL","plan":{"floating":[]},"layouts":{"bad":false},"handles":false,"folder":"test"},"project":"map","bindings":{"add":"ctrl+b"},"macros":{"a":["add cube"]}}""")
        val loaded = checkNotNull(SnapshotFile(legacy, EditorSettings.serializer()).read())
        loaded.validate()
        check(loaded.bindings["add"] == "ctrl+b" && loaded.macros["a"] == listOf("add cube"))
        val saved = directory.resolve("new.editor.json")
        SnapshotFile(saved, EditorSettings.serializer()).create(loaded)
        val contents = Files.readString(saved)
        check(listOf("workspace", "recent", "project", "folder", "showIcons").none { it in contents })
        check(checkNotNull(SnapshotFile(saved, EditorSettings.serializer()).read()) == loaded)
        snapshotRecovery(directory)
        missingSnapshotReload(directory.resolve("missing.json"))
        rejectInvalidReload(directory)
        preserveUnsavedCopy(directory)
        snapshotRetry(directory.resolve("retry.json"))
        check(Files.walk(directory).use { files -> files.noneMatch { it.toString().endsWith(".tmp") } })
    } finally {
        directory.deleteRecursively()
    }
}

private fun snapshotRecovery(directory: Path) {
    val file = directory.resolve("scene.json")
    val backup = directory.resolve("scene.json.bak")
    val destination = directory.resolve("projects/recovered.json")
    val previous = """[{"id":1,"name":"A","unknown":true}]"""
    Files.writeString(file, previous)
    val scene = SceneDocument(file)
    scene.load()
    scene.put(Placement(1, name = "B"), 1)
    scene.save(true)
    check(Files.readString(backup) == previous)
    check(runCatching { scene.recoverTo(destination) }.exceptionOrNull() is IllegalArgumentException)
    check(Files.notExists(destination))
    Files.writeString(file, "[")
    val broken = SceneDocument(file)
    check(runCatching { broken.load() }.exceptionOrNull() is IllegalArgumentException)
    broken.recoverTo(destination)
    check(Files.readString(destination) == previous && Files.readString(backup) == previous)
    val restored = SceneDocument(destination)
    restored.load()
    check(restored.entries.getValue(1).name == "A")
    check(runCatching { broken.recoverTo(file) }.exceptionOrNull() is IllegalArgumentException)
    Files.writeString(destination, "existing project")
    check(runCatching { broken.recoverTo(destination) }.exceptionOrNull() is IllegalArgumentException)
    check(Files.readString(destination) == "existing project" && Files.readString(file) == "[")
    Files.delete(destination)
    Files.writeString(backup, "")
    check(runCatching { broken.recoverTo(destination) }.exceptionOrNull() is IllegalArgumentException)
    check(Files.notExists(destination) && Files.size(backup) == 0L)
}

private fun missingSnapshotReload(file: Path) {
    val snapshot = SnapshotFile(file, Int.serializer())
    snapshot.create(1)
    Files.delete(file)
    check(snapshot.read() == null)
    snapshot.changed()
    snapshot.save(true) { 2 }
    check(snapshot.read() == 2)
}

private fun rejectInvalidReload(directory: Path) {
    val path = directory.resolve("reload.json")
    val backup = directory.resolve("reload.json.bak")
    val first = """[{"id":1,"name":"first"}]"""
    Files.writeString(path, first)
    val scene = SceneDocument(path)
    scene.load()
    scene.put(Placement(1, "second"), 1)
    scene.save(true)
    val external = """[{"id":2},{"id":2}]"""
    Files.writeString(path, external)
    check(runCatching { scene.load() }.exceptionOrNull() is IllegalArgumentException)
    check(scene.entries.getValue(1).name == "second")
    scene.put(Placement(1, "third"), 1)
    check(runCatching { scene.save(true) }.exceptionOrNull() is IllegalArgumentException)
    check(scene.busy && Files.readString(path) == external && Files.readString(backup) == first)
}

private fun snapshotRetry(file: Path) {
    val snapshot = SnapshotFile(file, Int.serializer())
    check(snapshot.read() == null)
    snapshot.create(1)
    check(runCatching { snapshot.create(2) }.exceptionOrNull() is FileAlreadyExistsException)
    val original = Files.readString(file)
    check(snapshot.read() == 1)
    Files.createDirectory(snapshot.backup)
    snapshot.changed()
    snapshot.save(false) { 2 }
    check(runCatching { snapshot.save(true) { 3 } }.exceptionOrNull() is IllegalArgumentException)
    check(snapshot.busy && Files.readString(file) == original)
    Files.delete(snapshot.backup)
    snapshot.save(true) { 4 }
    check(!snapshot.busy && snapshot.read() == 4)
    val saved = Files.readString(file)
    snapshot.changed()
    for (external in listOf("[", saved.replace('4', '9'))) {
        Files.writeString(file, external)
        check(runCatching { snapshot.save(true) { 5 } }.exceptionOrNull() is IllegalArgumentException)
        check(snapshot.busy && Files.readString(file) == external && Files.readString(snapshot.backup) == original)
    }
    Files.writeString(file, saved)
    snapshot.save(false) { 6 }
    snapshot.changed()
    snapshot.save(true) { 7 }
    check(!snapshot.busy && snapshot.read() == 7)
    check(SnapshotFile(snapshot.backup, Int.serializer()).read() == 6)
    val blocked = Files.createFile(file.resolveSibling("blocked"))
    val retry = SnapshotFile(blocked.resolve("file.json"), Int.serializer())
    retry.changed()
    check(runCatching { retry.save(true) { 8 } }.exceptionOrNull() is IOException)
    check(retry.busy && Files.size(blocked) == 0L)
    Files.delete(blocked)
    retry.save(true) { 9 }
    check(!retry.busy && retry.read() == 9)
}

private fun preserveUnsavedCopy(directory: Path) {
    val original = directory.resolve("working.json")
    val target = directory.resolve("salvage.json")
    Files.writeString(original, """[{"id":1,"name":"initial"}]""")
    val doc = SceneDocument(original)
    doc.load()
    doc.put(Placement(1, "unsaved"), 1)
    val external = """[{"id":1,"name":"changed"}]"""
    Files.writeString(original, external)
    check(runCatching { doc.save(true) }.isFailure)
    check(doc.busy)
    doc.createProject(target, copy = true)
    val saved = SceneDocument(target)
    saved.load()
    check(saved.entries.getValue(1L).name == "unsaved")
    check(Files.readString(original) == external)
    check(runCatching { doc.createProject(target, copy = false) }.isFailure)
}
