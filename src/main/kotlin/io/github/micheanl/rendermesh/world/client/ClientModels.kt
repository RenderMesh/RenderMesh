package io.github.micheanl.rendermesh.world.client

import io.github.micheanl.rendermesh.scene.RenderScene
import io.github.micheanl.rendermesh.world.ModelAction
import io.github.micheanl.rendermesh.world.ModelTarget
import io.github.micheanl.rendermesh.world.WorldCollisions
import io.github.micheanl.rendermesh.world.WorldModelSnapshot
import io.github.micheanl.rendermesh.world.interaction.ModelRequest
import io.github.micheanl.rendermesh.world.sync.ModelFrame
import io.github.micheanl.rendermesh.world.sync.Replica
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking
import net.fabricmc.fabric.api.resource.v1.ResourceLoader
import net.fabricmc.fabric.api.resource.v1.reloader.SimpleReloadListener
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.state.level.BlockOutlineRenderState
import net.minecraft.client.renderer.state.level.LevelRenderState
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.resources.PreparableReloadListener.SharedState

enum class ModelStatus { PENDING, READY, MISSING, MISMATCH, INVALID }

object ClientModels {
    private var level: ClientLevel? = null
    private var replica: Replica? = null
    private var epoch = 0L
    private var received = 0L
    private var sequence = 0L
    private lateinit var visuals: SyncedScene

    private fun current(): Replica? {
        val client = Minecraft.getInstance()
        check(client.isSameThread) { "Read world models on the client thread" }
        return replica?.takeIf { client.level === level }
    }

    @JvmStatic
    fun snapshot(id: Long): WorldModelSnapshot? = current()?.snapshot(id)

    @JvmStatic
    fun snapshot(persistentId: String): WorldModelSnapshot? {
        val view = current() ?: return null
        val id = view.ids.find { view.record(it)?.identity?.persistentId == persistentId } ?: return null
        return view.snapshot(id)
    }

    @JvmStatic
    fun snapshots(): List<WorldModelSnapshot> {
        val view = current() ?: return emptyList()
        return view.ids.mapNotNull(view::snapshot)
    }

    @JvmStatic
    fun status(id: Long): ModelStatus? = if (current()?.record(id) == null) null else visuals.status(id)

    @JvmStatic
    fun hasFallback(id: Long) = current()?.record(id) != null && visuals.fallback(id)

    @JvmStatic
    fun isLoaded(id: Long) = current()?.record(id) != null && visuals.loaded(id)

    @JvmStatic
    @JvmOverloads
    fun target(action: ModelAction = ModelAction.USE): ModelTarget? {
        val view = current() ?: return null
        val player = Minecraft.getInstance().player ?: return null
        return view.targets.pick(player, action)
    }

    @JvmStatic
    fun interact(action: ModelAction): Boolean {
        val client = Minecraft.getInstance()
        val player = client.player ?: return false
        if (client.gui.screen() != null || client.gui.overlay() != null || player.isHandsBusy || player.isUsingItem || client.cameraEntity !== player) return false
        val hit = target(action) ?: return false
        if (!ClientPlayNetworking.canSend(ModelRequest.TYPE)) return false
        ClientPlayNetworking.send(ModelRequest(epoch, ++sequence, hit.id, action, hit.part.orEmpty()))
        return true
    }

    internal fun register(scene: RenderScene) {
        visuals = SyncedScene(scene)
        ClientPlayNetworking.registerGlobalReceiver(ModelFrame.TYPE) { frame, context ->
            val client = context.client()
            val world = client.level ?: return@registerGlobalReceiver
            if (client.player !== context.player() || world.dimension().identifier() != frame.dimension) {
                return@registerGlobalReceiver
            }
            changeWorld(world)
            val view = replica ?: Replica(frame.dimension, world, epoch).also { replica = it }
            val tick = view.tick
            val generation = view.epoch
            if (view.accept(frame) { id, state -> if (state == null) visuals.remove(id) }) {
                if (tick != frame.tick || generation != frame.epoch) received = System.nanoTime()
                epoch = frame.epoch
            }
        }
        ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register { _, world -> changeWorld(world) }
        ClientPlayConnectionEvents.DISCONNECT.register { _, _ -> disconnect() }
        ClientLifecycleEvents.CLIENT_STOPPING.register { disconnect() }
        ResourceLoader.get(PackType.CLIENT_RESOURCES).registerReloadListener(
            Identifier.fromNamespaceAndPath("rendermesh", "world_models"),
            object : SimpleReloadListener<Unit>() {
                override fun prepare(state: SharedState) = Unit
                override fun apply(data: Unit, state: SharedState) = visuals.clear()
            },
        )
    }

    internal fun extract(world: ClientLevel, levelState: LevelRenderState) {
        if (level !== world) return
        val view = replica ?: return
        val span = world.tickRateManager().nanosecondsPerTick().coerceAtLeast(1)
        val fraction = ((System.nanoTime() - received).toDouble() / span).coerceIn(0.0, 1.0)
        visuals.extract(view, fraction.toFloat())
        val client = Minecraft.getInstance()
        val player = client.player ?: return
        if (client.gui.hud.isHidden || client.gui.screen() != null || client.gui.overlay() != null ||
            client.cameraEntity !== player) return
        val hit = ModelAction.entries.firstNotNullOfOrNull { view.targets.pick(player, it) } ?: return
        val anchor = BlockPos.containing(hit.point)
        val local = hit.bounds.moved(-anchor.x.toDouble(), -anchor.y.toDouble(), -anchor.z.toDouble())
        levelState.blockOutlineRenderState = BlockOutlineRenderState(anchor, false,
            client.options.highContrastBlockOutline().get(), WorldCollisions.shape(local))
    }

    private fun changeWorld(next: ClientLevel?) {
        if (level === next) return
        replica?.close()
        replica = null
        visuals.clear()
        level = next
    }

    private fun disconnect() {
        changeWorld(null)
        epoch = 0L
        sequence = 0L
    }
}
