package io.github.micheanl.rendermesh.preview.playback

import io.github.micheanl.rendermesh.preview.commands.writeAxis
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.scene.Placement

internal class PoseController(private val screen: EditorScreen) {
    private val scene get() = screen.scene
    private var sampled: Placement? = null

    val frame get() = scene.playback?.frame() ?: 0

    fun seek(at: Int) = scene.seek(at.toDouble() / FPS)

    fun display(base: Placement): Placement {
        if (!base.motion.animated) return base
        val pose = sampled?.takeIf {
            it.id == base.id && it.category == base.category && it.placementOrigin == base.placementOrigin && it.motion === base.motion
        } ?: base.copyForEdit().also { sampled = it }
        base.motion.apply(base, pose, (scene.playback?.time() ?: 0.0) * FPS)
        return pose
    }

    fun beginHandle(base: Placement): Placement {
        if (base.motion.animated) seek(frame)
        return display(base).copyForEdit()
    }

    fun write(axis: Int, value: Double) {
        val item = screen.draft ?: return
        if (!scene.canEdit || Track.of(axis) in item.motion.locked) return
        val at = frame
        val keyed = item.writeAxis(axis, value, at)
        scene.changed()
        if (keyed) seek(at)
    }
}
