package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.ui.panels.fieldNumber
import java.nio.file.Files

internal fun placementReplayChecks() {
    val root = Files.createTempDirectory("rendermesh-offsets")
    try {
        val scene = SceneDocument(root.resolve("scene.json"))
        val file = root.resolve("offsets.json")
        val context = ReplayView(category = Category.BLOCK, global = false, hierarchy = true)
        scene.startRecording(file)
        scene.recordView(context)
        scene.transaction("Add") {
            val model = Placement(category = Category.BLOCK).apply { moveTo(-270.0, 62.0, 39.0) }
            add(model.withPlacementOrigin())
        }
        scene.transaction("Adjust") {
            setField("x", 2.77, 0, relative = true)
            setField("z", -7.2, 0, relative = true)
            setField("ry", 96.14, 0, relative = true)
        }
        val changed = scene.entries.getValue(1L)
        check(fieldNumber(changed.x - changed.offsetBase(0)) == "2.77")
        check(fieldNumber(changed.z) == "31.80" && fieldNumber(changed.values[7]) == "96.14")
        scene.transaction("Copy") { duplicate() }
        scene.transaction("Reset") { resetPose(0) }
        scene.recordView(context.copy(hierarchy = false))
        scene.save(true)
        scene.load()
        val count = scene.stopRecording()
        SceneReplay.read(file).watch().use { player ->
            check(player.seek(count) && player.view?.hierarchy == false)
            val restored = player.scene.entries.getValue(2L)
            check(restored.x == -270.0 && restored.z == 39.0)
            check(player.scene.entries.getValue(1L).sameAs(changed))
            check(player.seek(3) && player.view == context)
        }
    } finally {
        root.toFile().deleteRecursively()
    }
}
