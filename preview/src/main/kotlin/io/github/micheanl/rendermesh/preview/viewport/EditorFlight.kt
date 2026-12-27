package io.github.micheanl.rendermesh.preview.viewport

import net.minecraft.client.CameraType
import net.minecraft.client.KeyMapping
import net.minecraft.client.Minecraft
import net.minecraft.client.input.KeyEvent
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.GameType

internal class EditorFlight(private val client: Minecraft) : AutoCloseable {
    private val keys = with(client.options) { arrayOf(keyUp, keyDown, keyLeft, keyRight, keyJump, keyShift, keySprint) }
    private var perspective: CameraType? = null
    private var session: SpectatorSession<ServerPlayer, GameType>? = null

    fun enter() {
        if (perspective != null) return
        val player = client.player ?: return
        perspective = client.options.cameraType
        client.options.cameraType = CameraType.FIRST_PERSON
        val server = client.singleplayerServer ?: return
        if (server.isPublished) return
        val id = player.uuid
        val dimension = player.level().dimension()
        session = SpectatorSession(
            server, { server.playerList.getPlayer(id) }, GameType.SPECTATOR, ServerPlayer::gameMode,
            change = { owner, mode ->
                val allowed = mode != GameType.SPECTATOR || !server.isPublished && server.isSingleplayerOwner(owner.nameAndId()) &&
                    owner.isAlive && owner.level().dimension() == dimension
                allowed && owner.setGameMode(mode)
            },
            snapshot = ::snapshot,
        )
    }

    private fun snapshot(player: ServerPlayer): () -> Unit {
        val level = player.level()
        val pos = player.position()
        val yaw = player.yRot
        val pitch = player.xRot
        val flying = player.abilities.flying
        val velocity = player.deltaMovement
        val fall = player.fallDistance
        return {
            if (player.isAlive && player.level() === level) {
                player.teleportTo(level, pos.x, pos.y, pos.z, emptySet(), yaw, pitch, true)
                player.deltaMovement = velocity
                player.fallDistance = fall
                player.abilities.flying = player.abilities.mayfly && flying
                player.onUpdateAbilities()
            }
        }
    }

    val moving get() = keys.any { it.isDown }
    val canMove get() = client.player?.let { it.isSpectator || it.isCreative } == true

    fun direction(event: KeyEvent) = (0..3).any { keys[it].matches(event) }

    fun bound(event: KeyEvent) = keys.any { it.matches(event) }

    fun movement(event: KeyEvent, down: Boolean): Boolean {
        if (down && !canMove) return false
        val key = keys.firstOrNull { it.matches(event) } ?: return false
        key.isDown = down
        return true
    }

    fun travel(x: Double, y: Double, z: Double) {
        val server = client.singleplayerServer ?: return
        val dimension = client.level?.dimension() ?: return
        session?.move { owner ->
            if (!server.isPublished && owner.level().dimension() == dimension) owner.teleportTo(x, y, z)
        }
    }

    fun releaseKeys() {
        for (key: KeyMapping in keys) key.isDown = false
    }

    override fun close() {
        releaseKeys()
        perspective?.let { client.options.cameraType = it }
        perspective = null
        session?.close()
        session = null
    }
}
