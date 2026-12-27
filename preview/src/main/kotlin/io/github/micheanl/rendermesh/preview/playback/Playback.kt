package io.github.micheanl.rendermesh.preview.playback

import io.github.micheanl.rendermesh.preview.scene.Placement

internal class Playback {
    private var start = 0L
    private var offset = 0.0
    private var speed = 1.0
    private var clip = Int.MIN_VALUE
    private var source = 0f
    private var motion: Motion? = null
    private var loop = true
    var duration = 0.0
        private set
    var paused = false
        private set
    val playing get() = duration > 0.0 && !paused && speed != 0.0

    fun time(now: Long = System.nanoTime()): Double {
        if (!playing) return offset
        val seconds = offset + (now - start) * 1e-9 * speed
        if (!loop) return seconds.coerceIn(0.0, duration)
        val wrapped = seconds % duration
        return if (wrapped < 0.0) wrapped + duration else wrapped
    }

    fun configure(length: Float, rate: Double, preserve: Boolean, now: Long) {
        offset = if (preserve) time(now) else 0.0
        if (!preserve) paused = false
        start = now
        speed = rate
        duration = if (length.isFinite()) length.toDouble().coerceAtLeast(0.0) else 0.0
        offset = offset.coerceIn(0.0, duration)
    }

    fun bind(item: Placement, nativeDuration: Float, now: Long = System.nanoTime()) {
        val next = item.motion
        if (motion === next && speed == item.speed && source == nativeDuration && clip == item.animation) return
        val preserve = clip == item.animation && !(source == 0f && nativeDuration > 0f && !next.animated)
        val end = next.end(nativeDuration.toDouble())
        val seconds = if (nativeDuration > 0f && next.length == 0 && next.last <= nativeDuration * FPS)
            nativeDuration.toDouble() else end.toDouble() / FPS
        if (!preserve || duration != seconds || speed != item.speed || loop != next.loop) {
            offset = if (preserve) time(now).coerceIn(0.0, seconds) else if (item.speed < 0) seconds else 0.0
            if (!preserve) paused = nativeDuration <= 0f && !next.animated
            start = now
            duration = seconds
            speed = item.speed
            loop = next.loop
        }
        clip = item.animation
        source = nativeDuration
        motion = next
    }

    fun advance(now: Long) {
        if (loop || !playing) return
        val seconds = offset + (now - start) * 1e-9 * speed
        if (seconds >= duration && speed > 0 || seconds <= 0 && speed < 0) seek(seconds, now)
    }

    fun seek(seconds: Double, now: Long = System.nanoTime()) {
        offset = seconds.coerceIn(0.0, duration)
        start = now
        paused = true
    }

    fun toggle(now: Long = System.nanoTime()) {
        offset = time(now)
        start = now
        if (paused && !loop && speed >= 0 && offset >= duration) offset = 0.0
        if (paused && speed < 0 && offset <= 0.0) offset = duration
        paused = !paused
    }
}
