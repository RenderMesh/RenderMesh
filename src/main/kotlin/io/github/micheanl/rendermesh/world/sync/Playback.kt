package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState

internal class Playback(private val model: Model, val state: ModelState = model.newState()) {
    private var last: String? = null
    private var presented: Deformation? = null
    private var seconds = Float.NaN

    fun present(clip: Clip?, frame: Deformation?, tick: Long, fraction: Float) {
        val time = if (frame == null) tick - 1.0 + fraction else tick.toDouble()
        val changed = sample(clip, time, reset = frame == null && presented != null)
        if (frame != null && (frame !== presented || changed)) frame.applyTo(state)
        presented = frame
    }

    fun sample(clip: Clip?, tick: Double, reset: Boolean = false): Boolean {
        if (clip == null) {
            if (!reset && last == null) return false
            state.reset()
            last = null
            seconds = Float.NaN
            return true
        }
        val index = model.clipNames.requireIndex(clip.name)
        val elapsed = clip.time(tick)
        val duration = model.animations[index].duration.toDouble()
        val time = (if (clip.loop && duration > 0) elapsed.mod(duration) else minOf(duration, elapsed)).toFloat()
        if (reset || last != clip.name) state.reset()
        else if (seconds == time) return false
        state.animate(index, time, false)
        last = clip.name
        seconds = time
        return true
    }
}
