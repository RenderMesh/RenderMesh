package io.github.micheanl.rendermesh.preview.library

internal class DrawerMotion {
    private var start = 0L
    private var from = 0.0
    var closing = true
        private set

    fun open(now: Long) {
        start = now
        from = 0.0
        closing = false
    }

    fun close(now: Long): Boolean {
        if (closing) return false
        from = progress(now)
        start = now
        closing = true
        return true
    }

    fun progress(now: Long): Double {
        val duration = if (closing) 120_000_000.0 else 170_000_000.0
        val t = ((now - start) / duration).coerceIn(0.0, 1.0)
        if (closing) return from * (1.0 - t * t)
        val rest = 1.0 - t
        return 1.0 - rest * rest * rest
    }

    fun interactive(now: Long) = !closing && progress(now) == 1.0
}
