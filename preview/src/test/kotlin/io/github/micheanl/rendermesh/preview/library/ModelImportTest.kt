package io.github.micheanl.rendermesh.preview.library

import io.github.micheanl.rendermesh.material.Rgba8
import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.viewport.SurfaceInstance
import io.github.micheanl.rendermesh.preview.viewport.SurfaceQuery
import io.github.micheanl.rendermesh.preview.viewport.SurfaceTree
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import org.joml.Matrix4x3d
import org.joml.Vector3d

@OptIn(ExperimentalPathApi::class)
internal fun modelImportTest() {
    val directory = Files.createTempDirectory("rendermesh-import")
    try {
        libraryLocations(directory)
        val assets = directory.resolve("assets")
        val folder = Files.createDirectories(assets.resolve("道具"))
        Files.writeString(folder.resolve("red.mtl"), "newmtl red\nKd 1 0 0\n")
        Files.writeString(folder.resolve("标牌 1.obj"), """
            mtllib red.mtl
            v 0 0 0
            v 2 0 0
            v 0 1 0
            usemtl red
            f 1 2 3
        """.trimIndent())
        Files.writeString(Files.createDirectories(assets.resolve("other")).resolve("标牌 1.obj"), "v 0 0 0\n")
        val empty = Files.writeString(folder.resolve("empty.obj"), "v 0 0 0\n")
        importRollback(directory, assets)
        val file = directory.resolve("scene.json")
        val tape = directory.resolve("import.json")
        val scene = SceneDocument(file)
        scene.load()
        scene.startRecording(tape)
        AssetLibrary(assets).use { library ->
            check(library.inventory.join().count { it.kind == AssetKind.MODEL } == 3)
            Files.writeString(empty, "")
            val commands = SceneCommands(0, false, modelPath = library::modelPath) { path, kind ->
                Placement(category = requireNotNull(kind), look = Appearance(model = path))
            }
            fun run(line: String) = scene.transaction(line) { commands.execute(this, parseCommands(line)) }
            for (path in listOf("标牌 1.obj", "道具/empty.obj")) {
                check(runCatching { run("add '$path' world") }.exceptionOrNull() is IllegalArgumentException)
            }
            check(scene.entries.isEmpty() && !scene.history.canUndo)
            val command = "add '道具:标牌 1.obj' world"
            scene.previewEdit { commands.execute(this, parseCommands(command)) }
            check(scene.resolveImport(command) { ModelStatus.LOADING } == ModelStatus.LOADING)
            check(scene.resolveImport(command) { item ->
                library.load(item.look, null).use { if (it.isRenderable) ModelStatus.READY else ModelStatus.FAILED }
            } == ModelStatus.READY)
            check(scene.primary == 1L)
            check(run("select none") && run("select #1"))
            val base = scene.entries.getValue(1)
            val handle = base.copyForEdit()
            for (x in listOf(-.25, -1.5, -2.0)) {
                handle.moveTo(x, 4.0, 7.0)
                scene.previewEdit {
                    updateSelected { applyGesture(base, handle, Tool.MOVE, 0, false) }
                }
            }
            check(scene.finishPreview(true, "Move") && scene.entries.getValue(1).x == -2.0)
            check(run("set x -2.125"))
            check(run("duplicate 1 3 0 0"))
            check(scene.primary == 2L && scene.entries.getValue(2).x == .875)
            check(scene.seek(scene.history.cursor - 1) && scene.primary == 1L)
            library.checkSign(scene.entries.values.single())
            scene.save(true)
        }
        scene.load()
        check(scene.primary == 1L && scene.stopRecording() == 9)
        val destination = directory.resolve("replayed.json")
        check(SceneReplay.read(tape).play(destination).selection == listOf(1L))
        val replayed = SceneDocument(destination).apply { load() }
        AssetLibrary(assets).use { library ->
            library.inventory.join()
            library.checkSign(scene.entries.values.single())
            library.checkSign(replayed.entries.values.single())
        }
    } finally {
        directory.deleteRecursively()
    }
}

private fun AssetLibrary.checkSign(item: Placement) {
    check(item.id == 1L && item.look.model == "道具/标牌 1.obj")
    check(item.x == -2.125 && item.y == 4.0 && item.z == 7.0)
    load(item.look, null).use { model ->
        check(model.mesh.triangleCount == 1 && model.mesh.vertexCount == 3)
        check(model.parts.single().material.baseColor == Rgba8.bytes(255, 0, 0))
        val surface = SurfaceInstance(item.id, SurfaceTree(model), item.pose(Matrix4x3d()))
        val hit = surface.ray(Vector3d(-1.625, 4.25, 2.0), Vector3d(0.0, 0.0, 1.0), 10.0, SurfaceQuery(), true)
        check(hit == 5.0)
    }
}

private fun libraryLocations(directory: Path) {
    val project = directory.resolve("项目")
    val game = project.resolve("out/run/client")
    val nested = game.resolve("instances/one/.minecraft")
    val standalone = directory.resolve("standalone/instance/game")
    val current = project.resolve("preview/library/models")
    check(modelDirectory(standalone, null) == standalone.resolve("models"))
    check(modelDirectory(standalone, project) == current && Files.notExists(current))
    val old = Files.createDirectories(project.resolve("preview/models"))
    check(modelDirectory(standalone, project) == old)
    check(modelDirectory(game, null) == old && modelDirectory(nested, null) == old)
    val relative = "道具/旧模型.obj"
    Files.createDirectories(old.resolve("道具"))
    Files.writeString(old.resolve(relative), "v 0 0 0")
    Files.createDirectories(current.parent)
    Files.move(old, current)
    Files.createDirectories(old)
    val hdr = Files.createDirectories(current.resolveSibling("environments")).resolve("studio.hdr")
    Files.writeString(hdr, "studio")
    for (root in listOf(modelDirectory(game, null), modelDirectory(nested, null), modelDirectory(standalone, project))) {
        check(root == current && Files.isRegularFile(root.resolve(relative)))
        check(Files.isRegularFile(root.resolveSibling("environments/studio.hdr")))
    }
}

private fun importRollback(root: Path, assets: Path) {
    val source = root.resolve("before-import.json")
    val scene = SceneDocument(source)
    scene.transaction("Seed") { add(Placement(name = "Keep")) }
    scene.save(true)
    val before = Files.readString(source)
    val tape = root.resolve("imports.json")
    scene.startRecording(tape)
    val bad = Files.writeString(assets.resolve("broken.glb"), "invalid binary")
    AssetLibrary(assets).use { library ->
        library.inventory.join()
        val good = library.modelPath("道具/标牌 1.obj")
        val broken = library.modelPath("broken.glb")
        scene.previewEdit {
            update(1L) { name = "Staged" }
            add(Placement(look = Appearance(model = good)))
            add(Placement(look = Appearance(model = broken)))
        }
        check(scene.resolveImport("batch") { ModelStatus.LOADING } == ModelStatus.LOADING)
        scene.save(true)
        check(scene.previewing && Files.readString(source) == before)
        val failed = scene.resolveImport("batch") { item ->
            runCatching {
                library.load(item.look, null).use { if (it.isRenderable) ModelStatus.READY else ModelStatus.FAILED }
            }.getOrDefault(ModelStatus.FAILED)
        }
        check(failed == ModelStatus.FAILED && !scene.previewing)
        check(scene.entries.values.single().name == "Keep" && scene.primary == 1L && !scene.busy)
        check(scene.history.cursor == 1 && scene.stopRecording() == 0)
        check(Files.readString(source) == before)
        val commands = SceneCommands(0, false, modelPath = library::modelPath) { _, _ -> error("unexpected add") }
        scene.previewEdit { commands.execute(this, parseCommands("replace '$good'")) }
        check(scene.resolveImport("replace") { ModelStatus.READY } == ModelStatus.READY)
        check(scene.entries.getValue(1).look.model == good && scene.history.cursor == 2)
        check(scene.seek(1) && scene.entries.getValue(1).look.model.isEmpty())
    }
    Files.delete(bad)
}
