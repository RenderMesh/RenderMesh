package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.world.ModelInteraction
import io.github.micheanl.rendermesh.world.SyncPolicy
import io.github.micheanl.rendermesh.world.interaction.ModelRequest
import io.github.micheanl.rendermesh.world.storage.WorldData
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer

internal class WorldSession(private val level: ServerLevel, private var storage: WorldData?) : AutoCloseable {
    private val resources = ModelResources(RenderAPI(), ::open)
    private val viewers = mutableMapOf<ServerPlayer, Audience>()
    private val markers = mutableMapOf<ServerPlayer, VanillaMarkers>()
    var policy = SyncPolicy.FULL
    val models = LevelModels(level, resources) { resources.load(it) }
    val idle get() = models.size == 0 && !models.hasStoredModels && !models.readOnly && !policy.limited

    init {
        storage?.let {
            try {
                models.restore(it.bytes)
            } catch (failure: Exception) {
                models.readOnly = true
                logger.log(System.Logger.Level.ERROR,
                    "Cannot restore models in ${level.dimension()}. Preserving the existing save", failure)
            }
        }
    }

    fun save() {
        if (models.readOnly || storage == null && !models.hasStoredModels) return
        try {
            val next = models.save()
            val previous = storage
            if (previous == null) {
                val data = WorldData(next)
                level.dataStorage.set(WorldData.TYPE, data)
                storage = data
            } else previous.replace(next)
        } catch (failure: Exception) {
            logger.log(System.Logger.Level.ERROR, "Could not save world models in ${level.dimension()}", failure)
        }
    }

    private fun open(resource: Identifier): InputStream? =
        level.server.resourceManager.getResource(resource).orElse(null)?.open() ?: run {
            val path = "assets/${resource.namespace}/${resource.path}"
            FabricLoader.getInstance().allMods.firstNotNullOfOrNull { mod ->
                mod.findPath(path).orElse(null)?.takeIf { Files.isRegularFile(it) }?.let { Files.newInputStream(it) }
            }
        }

    fun tick() {
        if (level.tickRateManager().runsNormally()) {
            models.tick { model, cause ->
                logger.log(System.Logger.Level.ERROR, "Suspending world model ${model.persistentId ?: model.id} after simulation failed", cause)
            }
        }
        if (models.size == 0 && viewers.isEmpty() && markers.isEmpty()) {
            models.finishDelivery()
            return
        }
        for (player in level.players()) {
            if (!canSync(player)) {
                viewers.remove(player)
                markers.getOrPut(player) { VanillaMarkers(player) }.update(models)
                continue
            }
            markers.remove(player)?.close()
            val viewer = viewers.getOrPut(player) { Audience(level.dimension().identifier(), nextEpoch.incrementAndGet()) }
            for (frame in viewer.frames(models, player.chunkTrackingView, player.position(), policy)) {
                ServerPlayNetworking.send(player, frame)
            }
        }
        models.finishDelivery()
    }

    fun interact(player: ServerPlayer, request: ModelRequest) {
        if (player.level() !== level || player.isUsingItem || !level.tickRateManager().runsNormally()) return
        val viewer = viewers[player] ?: return
        val hit = viewer.authorize(request, models.clock) { models.targets.pick(player, request.action) } ?: return
        val model = models[hit.id] ?: return
        if (model.isClosed || model.isSleeping || !model.record.trackedBy(player.chunkTrackingView)) return
        if (!player.mayInteract(level, BlockPos.containing(hit.point))) return
        val listener = model.handler(hit.part, request.action) ?: return
        listener.interact(ModelInteraction(model, player, request.action, hit))
    }

    fun leave(player: ServerPlayer) {
        viewers.remove(player)
        val fallback = markers.remove(player)
        if (player.connection.isAcceptingMessages) fallback?.close()
    }

    override fun close() {
        save()
        viewers.clear()
        for ((player, fallback) in markers) if (player.connection.isAcceptingMessages) fallback.close()
        markers.clear()
        models.close()
    }

    companion object {
        fun canSync(player: ServerPlayer) = ServerPlayNetworking.canSend(player, ModelFrame.TYPE)
        private val nextEpoch = AtomicLong()
        private val logger = System.getLogger("rendermesh")
    }
}
