package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.preview.commands.setField
import io.github.micheanl.rendermesh.preview.commands.scaleProportionally
import io.github.micheanl.rendermesh.preview.playback.FramePoint
import io.github.micheanl.rendermesh.preview.playback.Motion
import io.github.micheanl.rendermesh.preview.playback.Track
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.scene.SceneDocument
import java.nio.file.Files

internal fun inspectorTransformTest() {
    scaleSelection()
    val directory = Files.createTempDirectory("rendermesh-transform")
    val file = directory.resolve("scene.json")
    try {
        val scene = SceneDocument(file)
        scene.transaction("add") {
            add(Placement().apply { moveTo(-3.5, 1.0, 8.0) })
            add(Placement(category = Category.ITEM).apply { moveTo(64.0, 3.0, 1.0) })
            select(listOf(2L, 1L))
        }
        scene.save(true)
        for (x in listOf(-4.25, 2.125)) {
            scene.previewEdit { setField("x", x, 12) }
            check(scene.entries.values.none { it.motion.animated })
            check(scene.entries.getValue(1).x == x)
            check(scene.entries.getValue(2).x == 64.0 + x)
        }
        scene.save(true)
        check(SceneDocument(file).apply { load() }.entries.getValue(1).x == -3.5)
        scene.finishPreview(false)
        check(scene.entries.getValue(1).x == -3.5 && scene.entries.getValue(2).x == 64.0)
        check(scene.history.cursor == 1 && !scene.busy)
        scene.transaction("Load existing motion") {
            updateSelected {
                val start = if (category == Category.ITEM) values[0] else x
                motion = Motion(mapOf(0 to listOf(FramePoint(0, start))))
            }
        }
        for (value in listOf(1.0, 3.5, 4.75)) {
            scene.previewEdit { setField("x", value, 12) }
        }
        check(scene.finishPreview(true, "set x 4.75"))
        check(scene.history.cursor == 3 && scene.primary == 1L)
        for ((id, item) in scene.entries) {
            val start = if (id == 1L) -3.5 else 0.0
            check(item.motion.channels[0]?.singleOrNull { it.frame == 0 }?.value == start)
            check(item.motion.channels[0]?.singleOrNull { it.frame == 12 }?.value == 4.75)
            check(item.motion.channels.getValue(0).size == 2)
        }
        check(scene.seek(1) && scene.entries.values.none { it.motion.animated })
        for ((field, value) in listOf("sx" to -1.0, "ry" to Double.NaN, "range" to 1_000_001.0)) {
            check(runCatching {
                scene.transaction("reject") { setField(field, value, 0) }
            }.exceptionOrNull() is IllegalArgumentException)
        }
        check(scene.history.canRedo)
        scene.transaction("lock") { update(1L) { motion = motion.copy(locked = setOf(Track.POSITION)) } }
        check(runCatching {
            scene.previewEdit { setField("x", 42.0, 0) }
        }.exceptionOrNull() is IllegalArgumentException)
        check(!scene.previewing && scene.entries.getValue(2).x == 64.0)
        scene.transaction("set range 18") { setField("range", 18.0, 12) }
        check(scene.entries.values.all { it.values[9] == 18.0 && it.enabled && !it.motion.animated })
    } finally {
        directory.toFile().deleteRecursively()
    }
}

private fun scaleSelection() {
    val directory = Files.createTempDirectory("rendermesh-scale")
    try {
        val scene = SceneDocument(directory.resolve("scene.json"))
        scene.transaction("add") {
            add(Placement().apply { set(3, 2.0); set(4, 3.0) })
            add(Placement())
            select(listOf(2L, 1L))
        }
        for (percent in listOf(150.0, 375.0, 225.0)) {
            check(scene.previewEdit { scaleProportionally(percent, 0) })
            val pose = scene.entries.getValue(1L)
            check(pose.physicsScale == percent / 100.0)
            check(pose.values[3] == pose.values[5] * 2 && pose.values[4] == pose.values[5] * 3)
            check(scene.entries.getValue(2L).physicsScale == pose.values[5])
        }
        check(scene.finishPreview(true, "scale"))
        check(scene.history.cursor == 2 && scene.seek(1))
        check(scene.entries.getValue(1L).physicsScale == 3.0)
        for (amount in listOf(0.0, -2.0, Double.NaN, Double.POSITIVE_INFINITY)) {
            check(runCatching { scene.transaction("invalid") { scaleProportionally(amount, 0) } }.isFailure)
        }
        check(scene.history.canRedo)
    } finally {
        directory.toFile().deleteRecursively()
    }
}
