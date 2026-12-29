package io.github.micheanl.rendermesh.bootstrap

import io.github.micheanl.rendermesh.world.WorldModels
import io.github.micheanl.rendermesh.world.sync.ModelFrame
import net.fabricmc.api.ModInitializer
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents

object WorldEntrypoint : ModInitializer {
    override fun onInitialize() {
        PayloadTypeRegistry.clientboundPlay().register(ModelFrame.TYPE, ModelFrame.CODEC)
        ServerTickEvents.END_LEVEL_TICK.register(WorldModels::tick)
        ServerPlayConnectionEvents.DISCONNECT.register { connection, _ -> WorldModels.leave(connection.player) }
        ServerPlayerEvents.AFTER_RESPAWN.register { old, _, _ -> WorldModels.leave(old) }
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register { player, from, _ -> WorldModels.leave(player, from) }
        ServerLevelEvents.UNLOAD.register { _, level -> WorldModels.unload(level) }
        ServerLifecycleEvents.SERVER_STOPPED.register(WorldModels::stop)
    }
}
