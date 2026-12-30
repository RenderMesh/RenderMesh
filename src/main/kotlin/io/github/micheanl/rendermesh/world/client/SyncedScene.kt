package io.github.micheanl.rendermesh.world.client

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.bootstrap.PackModels
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.ModelBatch
import io.github.micheanl.rendermesh.scene.ModelInstance
import io.github.micheanl.rendermesh.scene.RenderScene
import io.github.micheanl.rendermesh.world.sync.Deformation
import io.github.micheanl.rendermesh.world.sync.MissingModelResource
import io.github.micheanl.rendermesh.world.sync.ModelAssets
import io.github.micheanl.rendermesh.world.sync.ModelRecord
import io.github.micheanl.rendermesh.world.sync.ModelResourceMismatch
import io.github.micheanl.rendermesh.world.sync.ModelResources
import io.github.micheanl.rendermesh.world.sync.Placement
import io.github.micheanl.rendermesh.world.sync.Playback
import io.github.micheanl.rendermesh.world.sync.Replica
import io.github.micheanl.rendermesh.world.sync.applyTo
import io.github.micheanl.rendermesh.world.sync.createSurface
import io.github.micheanl.rendermesh.world.sync.requireResource
import net.minecraft.client.Minecraft
import net.minecraft.resources.Identifier

internal class SyncedScene(private val scene: RenderScene) {
    private val loader = RenderAPI()
    private val files = ModelResources(loader) { Minecraft.getInstance().resourceManager.getResource(it).orElse(null)?.open() }
    private val assets = ModelAssets { files.load(it, PackModels(Minecraft.getInstance().resourceManager, loader).textureFormat()) }
    private val markers = CollisionMarkers(scene)
    private val groups = mutableMapOf<Key, Group>()
    private val instances = mutableMapOf<Long, Visual>()
    private val failures = mutableMapOf<Long, Failure>()

    private class Failure(state: ModelRecord, val reason: ModelStatus) {
        private val fingerprint = state.identity.fingerprint
        private val asset = state.asset
        private val clip = state.playback?.name
        private val simulated = state.deformation != null

        fun matches(state: ModelRecord) = fingerprint == state.identity.fingerprint && asset == state.asset && clip == state.playback?.name &&
            simulated == (state.deformation != null)
    }

    private data class Key(val asset: Identifier, val independent: Long, val simulated: Boolean, val hash: String?) {
        constructor(state: ModelRecord) : this(
            state.asset, if (state.playback == null && state.deformation == null) 0L else state.id, state.deformation != null, state.identity.fingerprint,
        )
    }

    private class Group(val batch: ModelBatch, val animation: Playback, val resources: GpuResources) {
        var users = 0
    }

    private class Visual(val key: Key, val group: Group, val instance: ModelInstance) {
        var record: ModelRecord? = null
        var transform: Placement? = null
    }

    fun loaded(id: Long) = id in instances

    fun status(id: Long) = failures[id]?.reason ?: if (id in instances) ModelStatus.READY else ModelStatus.PENDING

    fun fallback(id: Long) = markers.visible(id)

    private fun upload(key: Key, record: ModelRecord): Group {
        val frame = record.deformation
        val resources = GpuResources()
        return resources.allocate {
            val model = assets.acquire(key.asset)
            resources.track(AutoCloseable { assets.release(key.asset) })
            record.requireResource(files.fingerprint(key.asset))
            val surface = frame?.createSurface(model)?.let(resources::track)
            val state = model.newState(surface)
            frame?.applyTo(state)
            val batch = resources.track(scene.upload(model, state))
            Group(batch, Playback(model, state), resources)
        }
    }

    private fun attach(key: Key, state: ModelRecord): Visual {
        remove(state.id)
        val group = groups.getOrPut(key) { upload(key, state) }
        val instance = group.batch.instance(0.0, 0.0, 0.0)
        ++group.users
        return Visual(key, group, instance).also { instances[state.id] = it }
    }

    fun remove(id: Long) {
        failures.remove(id)
        markers.remove(id)
        val visual = instances.remove(id) ?: return
        visual.instance.close()
        if (--visual.group.users == 0) {
            groups.remove(visual.key)
            visual.group.resources.close()
        }
    }

    fun extract(view: Replica, fraction: Float) {
        for (id in view.ids) {
            val state = view.record(id) ?: continue
            val existing = instances[id]
            if (existing == null && failures[id]?.matches(state) == true) {
                markers.show(state)
                continue
            }
            try {
                val visual = if (existing?.record === state) existing else {
                    val key = Key(state)
                    val next = existing?.takeIf { it.key == key } ?: attach(key, state)
                    val appearance = state.appearance
                    next.instance.visible = appearance.visible
                    next.instance.castsShadow = appearance.shadow
                    val rgb = appearance.tint
                    next.instance.tint.set((rgb shr 16) / 255f, (rgb shr 8 and 255) / 255f, (rgb and 255) / 255f)
                    next.record = state
                    next
                }
                val transform = view.renderTransform(id, fraction) ?: continue
                if (visual.transform !== transform) {
                    transform.matrix(visual.instance.transform)
                    visual.transform = transform
                }
                if (visual.key.independent != 0L) {
                    visual.group.animation.present(state.playback, state.deformation, view.tick, fraction)
                }
            } catch (failure: Exception) {
                remove(id)
                val status = when (failure) {
                    is MissingModelResource -> ModelStatus.MISSING
                    is ModelResourceMismatch -> ModelStatus.MISMATCH
                    else -> ModelStatus.INVALID
                }
                failures[id] = Failure(state, status)
                markers.show(state)
                System.getLogger("rendermesh").log(System.Logger.Level.WARNING,
                    "Could not render synchronized model ${state.asset}. Reload resources to retry", failure)
            }
        }
    }

    fun clear() {
        instances.clear()
        failures.clear()
        for (group in groups.values) group.resources.close()
        groups.clear()
        markers.clear()
        files.reload()
    }
}
