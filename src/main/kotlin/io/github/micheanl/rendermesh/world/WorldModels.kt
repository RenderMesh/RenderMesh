package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.world.sync.WorldSession
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3

object WorldModels {
    private val worlds = ConcurrentHashMap<ServerLevel, WorldSession>()

    @JvmStatic
    @JvmOverloads
    fun spawn(
        level: ServerLevel, resource: String, x: Double, y: Double, z: Double, setup: Consumer<SyncedModel> = Consumer {},
    ) = spawn(level, resource, Vec3(x, y, z), setup)

    @JvmStatic
    @JvmOverloads
    fun spawn(
        level: ServerLevel, resource: String, position: Vec3, setup: Consumer<SyncedModel> = Consumer {},
    ): SyncedModel {
        check(level.server.isSameThread) { "Spawn world models on the server thread" }
        return worlds.computeIfAbsent(level, ::WorldSession).models.spawn(resource, position) { setup.accept(this) }
    }

    @JvmStatic
    fun canSync(player: ServerPlayer): Boolean = WorldSession.canSync(player)

    @JvmStatic
    fun find(level: ServerLevel, id: Long): SyncedModel? {
        check(level.server.isSameThread) { "Read world models on the server thread" }
        return worlds[level]?.models?.get(id)
    }

    internal fun tick(level: ServerLevel) {
        val session = worlds[level] ?: return
        session.tick()
        if (session.models.size == 0) unload(level)
    }

    internal fun leave(player: ServerPlayer, level: ServerLevel = player.level()) {
        worlds[level]?.leave(player)
    }

    internal fun unload(level: ServerLevel) {
        worlds.remove(level)?.close()
    }

    internal fun stop(server: MinecraftServer) {
        worlds.keys.filter { it.server === server }.forEach(::unload)
    }
}

fun ServerLevel.spawnModel(resource: String, position: Vec3, configure: SyncedModel.() -> Unit = {}) =
    WorldModels.spawn(this, resource, position) { it.configure() }

fun ServerLevel.spawnModel(
    resource: String, x: Double, y: Double, z: Double, configure: SyncedModel.() -> Unit = {},
) = spawnModel(resource, Vec3(x, y, z), configure)
