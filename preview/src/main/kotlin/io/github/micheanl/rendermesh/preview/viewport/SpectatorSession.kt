package io.github.micheanl.rendermesh.preview.viewport

import java.util.concurrent.Executor

internal class SpectatorSession<P : Any, M : Any>(
    private val server: Executor,
    private val player: () -> P?,
    private val spectator: M,
    private val mode: (P) -> M,
    change: (P, M) -> Boolean,
    snapshot: (P) -> () -> Unit,
) : AutoCloseable {
    @Volatile private var closed = false
    private var owner: P? = null
    private var restore: (() -> Unit)? = null

    init {
        server.execute {
            if (closed) return@execute
            val target = player() ?: return@execute
            owner = target
            val original = mode(target)
            if (original == spectator) return@execute
            val returnToStart = snapshot(target)
            if (change(target, spectator)) {
                restore = {
                    if (change(target, original)) returnToStart()
                }
            }
        }
    }

    private fun current(): P? = owner?.takeIf { it === player() && mode(it) == spectator }

    fun move(action: (P) -> Unit) {
        server.execute {
            if (!closed) current()?.let(action)
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        server.execute {
            if (current() != null) restore?.invoke()
            restore = null
            owner = null
        }
    }
}
