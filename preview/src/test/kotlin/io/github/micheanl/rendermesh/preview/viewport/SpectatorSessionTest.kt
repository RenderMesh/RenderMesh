package io.github.micheanl.rendermesh.preview.viewport

import java.util.concurrent.Executor

private enum class Mode { SURVIVAL, ADVENTURE, CREATIVE, SPECTATOR }

private class Player(var mode: Mode, var position: Int = 12, var flying: Boolean = false)

private class World(mode: Mode) : Executor {
    val original = Player(mode)
    var player: Player? = original
    var shared = false
    val changes = mutableListOf<Mode>()
    private val pending = ArrayDeque<Runnable>()

    override fun execute(command: Runnable) { pending.addLast(command) }

    fun drain() {
        while (pending.isNotEmpty()) pending.removeFirst().run()
    }

    fun open() = SpectatorSession(this, { player }, Mode.SPECTATOR, Player::mode,
        change = { target, next ->
            if (shared && next == Mode.SPECTATOR) false else {
                changes += next
                target.mode = next
                target.flying = next == Mode.SPECTATOR
                true
            }
        },
        snapshot = { target ->
            val start = target.position
            val flying = target.flying
            val restore = {
                target.position = start
                target.flying = flying
            }
            restore
        },
    )
}

internal fun spectatorSessionChecks() {
    for (mode in Mode.entries) for (flying in listOf(false, true)) {
        val world = World(mode)
        val player = world.original
        player.flying = flying
        val session = world.open()
        world.drain()
        check(player.mode == Mode.SPECTATOR)
        session.move { it.position = 32 }
        world.drain()
        check(player.position == 32)
        session.move { error("Move survived editor close") }
        session.close()
        session.close()
        world.drain()
        check(player.mode == mode && player.flying == flying)
        if (mode == Mode.SPECTATOR) {
            check(world.changes.isEmpty() && player.position == 32)
        } else {
            check(world.changes == listOf(Mode.SPECTATOR, mode) && player.position == 12)
        }
    }

    val fast = World(Mode.SURVIVAL)
    fast.open().close()
    fast.drain()
    check(fast.changes.isEmpty())
    val first = fast.open()
    fast.drain()
    first.close()
    val second = fast.open()
    fast.drain()
    check(fast.original.mode == Mode.SPECTATOR)
    second.close()
    fast.drain()
    check(fast.changes == listOf(Mode.SPECTATOR, Mode.SURVIVAL, Mode.SPECTATOR, Mode.SURVIVAL))

    val shared = World(Mode.CREATIVE)
    val denied = shared.open()
    shared.shared = true
    shared.drain()
    denied.move { error("No spectator access") }
    shared.drain()
    denied.close()
    shared.drain()
    check(shared.changes.isEmpty())

    for (replacement in listOf(null, Player(Mode.SPECTATOR))) {
        val world = World(Mode.ADVENTURE)
        val session = world.open()
        world.drain()
        world.player = replacement
        session.move { error("Stale player") }
        world.drain()
        session.close()
        world.drain()
        check(world.changes == listOf(Mode.SPECTATOR))
    }

    val world = World(Mode.CREATIVE)
    val session = world.open()
    world.drain()
    world.original.mode = Mode.ADVENTURE
    world.original.position = 88
    session.close()
    world.drain()
    check(world.original.mode == Mode.ADVENTURE && world.original.position == 88)
}
