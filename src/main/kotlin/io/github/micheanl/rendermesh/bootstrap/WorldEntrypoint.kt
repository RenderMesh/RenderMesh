package io.github.micheanl.rendermesh.bootstrap

import io.github.micheanl.rendermesh.world.WorldModels
import io.github.micheanl.rendermesh.world.interaction.ModelRequest
import io.github.micheanl.rendermesh.world.sync.ModelFrame
import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking

object WorldEntrypoint : ModInitializer {
    override fun onInitialize() {
        PayloadTypeRegistry.clientboundPlay().register(ModelFrame.TYPE, ModelFrame.CODEC)
        PayloadTypeRegistry.serverboundPlay().register(ModelRequest.TYPE, ModelRequest.CODEC)
        ServerPlayNetworking.registerGlobalReceiver(ModelRequest.TYPE) { request, context ->
            WorldModels.interact(context.player(), request)
        }
        ServerTickEvents.END_LEVEL_TICK.register(WorldModels::tick)
        ServerPlayConnectionEvents.DISCONNECT.register { connection, _ -> WorldModels.leave(connection.player) }
        ServerPlayerEvents.AFTER_RESPAWN.register { old, _, _ -> WorldModels.leave(old) }
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register { player, from, _ -> WorldModels.leave(player, from) }
        ServerChunkEvents.CHUNK_LOAD.register { level, chunk, _ ->
            WorldModels.chunkChanged(level, chunk.pos.x(), chunk.pos.z(), true)
        }
        ServerChunkEvents.CHUNK_UNLOAD.register { level, chunk ->
            WorldModels.chunkChanged(level, chunk.pos.x(), chunk.pos.z(), false)
        }
        ServerLevelEvents.LOAD.register { _, level -> WorldModels.load(level) }
        ServerLifecycleEvents.BEFORE_SAVE.register { server, _, _ -> WorldModels.save(server) }
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register { server, _, success -> if (success) WorldModels.reload(server) }
        ServerLevelEvents.UNLOAD.register { _, level -> WorldModels.unload(level) }
        ServerLifecycleEvents.SERVER_STOPPED.register(WorldModels::stop)
    }
}
