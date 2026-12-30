package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.world.interaction.ModelRequest
import io.github.micheanl.rendermesh.world.storage.WorldData
import io.github.micheanl.rendermesh.world.sync.WorldSession
import io.github.micheanl.rendermesh.world.sync.modelId
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Consumer
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3

object WorldModels {
    private val worlds = ConcurrentHashMap<ServerLevel, WorldSession>()
    private val bindings = ConcurrentHashMap<String, Consumer<SyncedModel>>()

    private fun session(level: ServerLevel) =
        worlds.computeIfAbsent(level) { WorldSession(it, WorldData.read(it)) }

    @JvmStatic
    fun registerBehavior(key: String, binding: Consumer<SyncedModel>): AutoCloseable {
        modelId(key)
        require(bindings.putIfAbsent(key, binding) == null) { "Duplicate model behavior: $key" }
        return AutoCloseable { bindings.remove(key, binding) }
    }

    internal fun bind(key: String, model: SyncedModel) {
        requireNotNull(bindings[key]) { "Unregistered model behavior: $key" }.accept(model)
    }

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
        return session(level).models.spawn(resource, position) { setup.accept(this) }
    }

    @JvmStatic
    @JvmOverloads
    fun getOrSpawn(
        level: ServerLevel, key: String, resource: String, position: Vec3, setup: Consumer<SyncedModel> = Consumer {},
    ): SyncedModel {
        find(level, key)?.let {
            require(it.record.asset.toString() == resource) { "Persistent model $key already has a different resource" }
            return it
        }
        return spawn(level, resource, position) {
            it.persistent(key)
            setup.accept(it)
            check(it.persistentId == key) { "Cannot change the persistent ID during setup" }
        }
    }

    @JvmStatic
    fun configureSync(level: ServerLevel, policy: SyncPolicy) {
        check(level.server.isSameThread)
        session(level).policy = policy
    }

    @JvmStatic
    fun canSync(player: ServerPlayer): Boolean = WorldSession.canSync(player)

    @JvmStatic
    fun find(level: ServerLevel, id: Long): SyncedModel? {
        check(level.server.isSameThread) { "Read world models on the server thread" }
        return worlds[level]?.models?.get(id)
    }

    @JvmStatic
    fun find(level: ServerLevel, persistentId: String): SyncedModel? {
        check(level.server.isSameThread) { "Read world models on the server thread" }
        load(level)
        return worlds[level]?.models?.find(persistentId)
    }

    @JvmStatic
    fun unresolved(level: ServerLevel): Set<String> {
        check(level.server.isSameThread)
        return worlds[level]?.models?.unresolved.orEmpty()
    }

    @JvmStatic
    fun retry(level: ServerLevel): Set<String> {
        check(level.server.isSameThread)
        worlds[level]?.models?.retry()
        return unresolved(level)
    }

    internal fun load(level: ServerLevel) {
        if (worlds.containsKey(level)) return
        val storage = WorldData.read(level) ?: return
        worlds.computeIfAbsent(level) { WorldSession(it, storage) }
    }

    internal fun save(server: MinecraftServer) {
        for ((level, session) in worlds) if (level.server === server) session.save()
    }

    internal fun reload(server: MinecraftServer) {
        for ((level, session) in worlds) if (level.server === server) session.models.retry()
    }

    @JvmStatic
    @JvmOverloads
    fun target(player: ServerPlayer, action: ModelAction = ModelAction.USE): ModelTarget? {
        val level = player.level()
        check(level.server.isSameThread)
        return worlds[level]?.models?.targets?.pick(player, action)
    }

    internal fun interact(player: ServerPlayer, request: ModelRequest) {
        worlds[player.level()]?.interact(player, request)
    }

    internal fun chunkChanged(level: ServerLevel, x: Int, z: Int, loaded: Boolean) {
        worlds[level]?.models?.chunkChanged(x, z, loaded)
    }

    internal fun tick(level: ServerLevel) {
        val session = worlds[level] ?: return
        session.tick()
        if (session.idle) unload(level)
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

fun ServerLevel.persistentModel(
    key: String, resource: String, position: Vec3, configure: SyncedModel.() -> Unit = {},
): SyncedModel = WorldModels.getOrSpawn(this, key, resource, position) { it.configure() }
