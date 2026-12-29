package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.bootstrap.resolveModelResource
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer

internal class WorldSession(private val level: ServerLevel) : AutoCloseable {
    private val loader by lazy(LazyThreadSafetyMode.NONE) { RenderAPI() }
    private val viewers = mutableMapOf<ServerPlayer, Audience>()
    val models = LevelModels(level, ::load)

    private fun load(id: Identifier) = loader.load(id.toString()) { name ->
        val resource = resolveModelResource(id, name)
        level.server.resourceManager.getResource(resource).orElse(null)?.open() ?: run {
            val path = "assets/${resource.namespace}/${resource.path}"
            FabricLoader.getInstance().allMods.firstNotNullOfOrNull { mod ->
                mod.findPath(path).orElse(null)?.takeIf { Files.isRegularFile(it) }?.let { Files.newInputStream(it) }
            }
        }
    }

    fun tick() {
        if (level.tickRateManager().runsNormally()) {
            models.tick { model, cause ->
                logger.log(System.Logger.Level.ERROR, "Removing world model ${model.id} after simulation failed", cause)
            }
        }
        for (player in level.players()) {
            if (!canSync(player)) {
                leave(player)
                continue
            }
            val viewer = viewers.getOrPut(player) { Audience(level.dimension().identifier(), nextEpoch.incrementAndGet()) }
            for (frame in viewer.frames(models, player.chunkTrackingView)) {
                ServerPlayNetworking.send(player, frame)
            }
        }
        models.finishDelivery()
    }

    fun leave(player: ServerPlayer) {
        viewers.remove(player)
    }

    override fun close() {
        viewers.clear()
        models.close()
    }

    companion object {
        fun canSync(player: ServerPlayer) = ServerPlayNetworking.canSend(player, ModelFrame.TYPE)
        private val nextEpoch = AtomicLong()
        private val logger = System.getLogger("rendermesh")
    }
}
