package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.commands.parseCommands
import io.github.micheanl.rendermesh.preview.commands.setField
import java.nio.file.Files
import java.nio.file.Path

internal fun replayChecks() {
    val root = Files.createTempDirectory("rendermesh-replay")
    try {
        replayWorkflow(root)
        projectCommands(root)
        legacyUndo(root)
        reloadPendingGesture(root)
        invalidReplay(root)
        saveEmptyProject(root)
        watchReplay(root)
        switchingWithPendingWrites(root)
        recordingConflicts(root)
    } finally {
        root.toFile().deleteRecursively()
    }
}

private fun replayWorkflow(root: Path) {
    val source = root.resolve("scene.json")
    val tape = root.resolve("moves.json")
    val scene = SceneDocument(source)
    scene.load()
    scene.startRecording(tape)
    scene.transaction("Import") { add(Placement(name = "Sign").apply { moveTo(-4.0, 64.0, 3.0) }) }
    scene.select(emptyList())
    scene.select(listOf(1L))
    scene.previewEdit { move(2.0, .5, 0.0) }
    scene.finishPreview(false)
    repeat(24) { scene.previewEdit { move(it / 8.0, .5, 0.0) } }
    check(scene.finishPreview(true, "Move"))
    scene.transaction("Precision") { setField("x", -.125, 0) }
    scene.transaction("Duplicate") { duplicate(1.0) }
    check(scene.seek(scene.history.cursor - 1))
    scene.save(true)
    scene.load()
    check(scene.stopRecording() == 9)
    val before = Files.readString(source)
    val replay = SceneReplay.read(tape)
    check(replay.steps.map { it.kind.name } == listOf("EDIT", "SELECT", "SELECT", "EDIT", "EDIT", "EDIT", "UNDO", "SAVE", "REOPEN"))
    val middle = root.resolve("duplicate.json")
    check(replay.play(middle, 6).selection == listOf(2L))
    val copy = SceneDocument(middle).apply { load() }
    check(copy.entries.getValue(2L).x == .875 && copy.entries.getValue(1L).y == 64.5)
    val target = root.resolve("final.json")
    check(replay.play(target).selection == listOf(1L))
    check(Files.readString(target) == before && Files.readString(source) == before)
}

private fun projectCommands(root: Path) {
    val projects = EditorProjects(root.resolve("world.json"))
    projects.document.load()
    fun run(line: String) = projects.replay(parseCommands(line).single().args)
    check(runCatching { run("replay start ../escape") }.isFailure)
    run("replay start '第一段 演示'")
    check(projects.recordingName == "第一段 演示")
    projects.document.transaction("add") { add(Placement(name = "Block")) }
    projects.document.save(true)
    projects.open("存档", create = true, copy = true)
    check(projects.document.primary == 1L)
    check(runCatching { projects.open("", create = false, copy = false) }.isFailure)
    projects.document.transaction("fine") { move(-.25, 0.0, 0.0) }
    projects.document.save(false)
    projects.reopen()
    check(projects.document.primary == 1L && projects.document.entries.getValue(1L).x == -.25)
    run("replay stop")
    check(projects.recordingName.isEmpty() && run("replay list") == "第一段 演示")
    check(runCatching { run("replay start '第一段 演示'") }.isFailure)
    check(runCatching { run("replay play '第一段 演示' 存档") }.isFailure)
    check(runCatching { run("replay play '第一段 演示' ../escape") }.isFailure)
    check(runCatching { run("replay play '第一段 演示' invalid 999") }.isFailure)
    run("replay verify '第一段 演示'")
    check(projects.name == "存档" && projects.names() == listOf("存档"))
    run("replay play '第一段 演示' '副本 A' 1")
    check(projects.name == "副本 A" && projects.document.entries.getValue(1L).x == 0.0)
    run("replay play '第一段 演示' '副本 B'")
    check(projects.name == "副本 B" && projects.document.entries.getValue(1L).x == -.25)
    check(projects.document.primary == 1L && !projects.document.busy)
    run("replay start canceled")
    run("replay cancel")
    check(run("replay list") == "第一段 演示")
}

private fun legacyUndo(root: Path) {
    val source = Files.writeString(root.resolve("old.json"), """[{"id":1,"origin":[-1.625,64,3]}]""")
    val tape = root.resolve("legacy.json")
    val scene = SceneDocument(source)
    scene.load()
    scene.select(listOf(1L))
    scene.startRecording(tape)
    scene.transaction("move") { move(.25, 0.0, 0.0) }
    check(scene.seek(0))
    check(scene.stopRecording() == 2)
    val item = SceneReplay.read(tape).play().items.single()
    check(item.x == -1.625 && item.sameAs(scene.entries.getValue(1L)))
}

private fun reloadPendingGesture(root: Path) {
    val tape = root.resolve("gesture.json")
    val scene = SceneDocument(root.resolve("pending.json"))
    scene.transaction("Add") { add(Placement()) }
    scene.startRecording(tape)
    scene.history.gesture(true)
    repeat(5) { scene.transaction("") { move(.25, 0.0, 0.0) } }
    val limit = System.nanoTime() + 5_000_000_000L
    while (scene.busy) {
        check(System.nanoTime() < limit)
        scene.save(false)
        Thread.yield()
    }
    scene.load()
    check(scene.stopRecording() == 2)
    check(SceneReplay.read(tape).play().items.single().x == 1.25)
}

private fun invalidReplay(root: Path) {
    val original = Files.readString(root.resolve("moves.json"))
    val corrupt = root.resolve("invalid.json")
    val destination = root.resolve("untouched.json")
    for (change in listOf(original.replace("Sign", "Edited"), original.replace("\"version\":1", "\"version\":2"), "[")) {
        check(change != original)
        Files.writeString(corrupt, change)
        check(runCatching { SceneReplay.read(corrupt).play(destination, 0) }.isFailure)
        check(Files.notExists(destination))
    }
}

private fun saveEmptyProject(root: Path) {
    val file = root.resolve("empty.json")
    val projects = EditorProjects(file)
    projects.document.load()
    projects.document.save(true)
    check(Files.isRegularFile(file))
    projects.reopen()
    Files.writeString(file, """[{"id":2}]""")
    check(runCatching { projects.document.save(true) }.isFailure)
    projects.reopen()
    check(projects.document.entries.keys.toList() == listOf(2L))
    Files.delete(file)
    check(runCatching { projects.document.save(true) }.isFailure)
    check(runCatching { projects.reopen() }.isFailure && projects.document.entries.size == 1)
}

private fun watchReplay(root: Path) {
    val source = root.resolve("scene.json")
    val original = Files.readString(source)
    val replay = SceneReplay.read(root.resolve("moves.json"))
    replay.watch().use { player ->
        check(player.index == 0 && player.scene.entries.isEmpty())
        check(player.advance() && player.scene.primary == 1L)
        check(player.advance() && player.scene.primary == null)
        check(player.advance() && player.scene.primary == 1L)
        repeat(3) { check(player.advance()) }
        check(player.index == 6 && player.scene.entries.size == 2)
        check(player.advance() && player.scene.entries.size == 1)
        check(player.advance() && player.advance() && !player.advance())
        check(player.scene.entries.getValue(1L).x == -.125 && player.finished)
    }
    replay.watch().use { player -> check(player.advance()) }
    check(Files.readString(source) == original)
}

private fun switchingWithPendingWrites(root: Path) {
    val source = root.resolve("switch.json")
    val projects = EditorProjects(source)
    projects.document.load()
    projects.document.transaction("Create") { add(Placement()) }
    projects.document.save(false)
    projects.document.transaction("Latest") { move(3.5, 0.0, 0.0) }
    projects.open("next", create = true)
    projects.open("")
    check(projects.document.entries.getValue(1L).x == 3.5)
    projects.document.select(listOf(1L))
    check(projects.document.transaction("Pending") { move(2.0, 0.0, 0.0) })
    Files.writeString(source, "[]")
    check(runCatching { projects.open("next") }.isFailure)
    check(projects.name.isEmpty() && projects.document.entries.getValue(1L).x == 5.5)
    check(Files.readString(source) == "[]")
    projects.open("rescued", create = true, copy = true)
    check(projects.document.entries.getValue(1L).x == 5.5)
}

private fun recordingConflicts(root: Path) {
    val tape = root.resolve("existing.json")
    val source = root.resolve("recording.json")
    val scene = SceneDocument(source)
    scene.startRecording(tape)
    scene.transaction("Create") { add(Placement()) }
    scene.save(true)
    val original = Files.readString(source)
    Files.writeString(source, "[]")
    check(runCatching(scene::load).isFailure && scene.primary == 1L)
    check(runCatching { scene.save(true) }.isFailure)
    Files.writeString(source, original)
    Files.writeString(tape, "existing")
    check(runCatching(scene::stopRecording).isFailure)
    check(Files.readString(tape) == "existing" && scene.recordingPath == tape)
    Files.delete(tape)
    check(scene.stopRecording() == 2)
    check(SceneReplay.read(tape).play().selection == listOf(1L))
}
