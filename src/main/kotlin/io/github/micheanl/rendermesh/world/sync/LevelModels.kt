package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.world.SyncedModel
import io.github.micheanl.rendermesh.world.interaction.TargetIndex
import io.github.micheanl.rendermesh.world.interaction.Targets
import io.github.micheanl.rendermesh.world.storage.ModelArchive
import io.github.micheanl.rendermesh.world.storage.SavedModel
import java.util.concurrent.atomic.AtomicLong
import net.minecraft.resources.Identifier
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.CollisionGetter
import net.minecraft.world.phys.Vec3

internal class ModelAssets(private val load: (Identifier) -> Model) {
    private class Shared(val model: Model, var owners: Int = 0)
    private val models = mutableMapOf<Identifier, Shared>()

    fun acquire(id: Identifier): Model {
        val asset = models.getOrPut(id) { Shared(load(id)) }
        ++asset.owners
        return asset.model
    }

    fun release(id: Identifier) {
        val asset = models.getValue(id)
        if (--asset.owners != 0) return
        models.remove(id)
        asset.model.close()
    }
}

internal class LevelModels(
    val level: CollisionGetter, private val catalog: ModelResources? = null, load: (Identifier) -> Model,
) : AutoCloseable {
    private val owner = Thread.currentThread()
    private val models = linkedMapOf<Long, SyncedModel>()
    private val named = linkedMapOf<String, SyncedModel>()
    private val parked = linkedMapOf<String, SavedModel>()
    val unresolved: Set<String> get() = parked.keys.toSet()
    val hasStoredModels get() = named.isNotEmpty() || parked.isNotEmpty()
    var readOnly = false
    private var closed = false
    private val byChunk = mutableMapOf<Long, MutableSet<SyncedModel>>()
    private val waking = linkedSetOf<SyncedModel>()
    private val active = linkedSetOf<SyncedModel>()
    private val pending = ArrayList<SyncedModel>()
    val changes: List<SyncedModel> get() = pending
    var round = 0L
        private set
    val assets = ModelAssets(load)
    val targets = TargetIndex()
    val size get() = models.size
    val records get() = models.values.asSequence().filterNot { it.isSleeping }.map { it.record }
    var clock = 0L
        private set

    fun checkThread() {
        check(Thread.currentThread() === owner) { "Modify world models on the server thread" }
    }

    operator fun get(id: Long) = models[id]

    fun find(key: String): SyncedModel? = named[key]

    fun identify(model: SyncedModel, key: String?) {
        if (key != null) {
            check(!readOnly) { "World model storage is unreadable. The original file has been preserved" }
            modelId(key)
            require(key !in named && key !in parked) { "Model key already in use: $key" }
            named[key] = model
        }
        model.persistentId?.let(named::remove)
    }

    fun save(): ByteArray {
        checkThread()
        check(!closed && !readOnly)
        return ModelArchive.encode(named.values.map { it.saved() } + parked.values)
    }

    fun restore(data: ByteArray) {
        checkThread()
        check(!closed && !hasStoredModels)
        for (state in ModelArchive.decode(data)) parked[state.key] = state
        retry()
    }

    fun retry() {
        checkThread()
        catalog?.reload()
        if (catalog != null) models.values.forEach(::verify)
        for (key in parked.keys.toList()) {
            val state = parked.remove(key) ?: continue
            try {
                spawn(state.resource, state.placement.position) { restore(state) }
            } catch (failure: Exception) {
                parked[key] = state
                System.getLogger("rendermesh").log(System.Logger.Level.WARNING,
                    "Retaining unavailable model $key for a later restore", failure)
            }
        }
    }

    fun verify(model: SyncedModel) {
        if (catalog != null && model.record.identity.fingerprint == null) model.verifyResource(catalog)
    }

    fun spawn(resource: String, position: Vec3, configure: SyncedModel.() -> Unit = {}): SyncedModel {
        checkThread()
        check(!closed) { "Level is unloaded" }
        val record = ModelRecord(nextId.incrementAndGet(), modelId(resource), Placement(position))
        val model = SyncedModel(this, record)
        models[record.id] = model
        try {
            changed(model)
            model.configure()
            verify(model)
            check(!model.isClosed) { "Model removed during setup" }
            return model
        } catch (failure: Throwable) {
            model.close()
            throw failure
        }
    }

    fun tick(failure: (SyncedModel, Exception) -> Unit = { _, cause -> throw cause }) {
        checkThread()
        check(!closed)
        if (waking.isNotEmpty()) wakeReady()
        ++clock
        if (active.isEmpty()) return
        for (model in active.toTypedArray()) {
            if (model.isClosed || model.isSleeping) continue
            try {
                model.advance()
            } catch (cause: Exception) {
                model.persistentId?.let { key ->
                    try {
                        parked[key] = model.saved()
                    } catch (snapshotFailure: Exception) {
                        readOnly = true
                        cause.addSuppressed(snapshotFailure)
                    }
                }
                model.close()
                failure(model, cause)
            }
        }
    }

    private fun wakeReady() {
        val candidates = waking.toTypedArray()
        waking.clear()
        for (model in candidates) model.setAwake(model.region?.loaded(level) == true)
    }

    fun chunkChanged(x: Int, z: Int, loaded: Boolean) {
        checkThread()
        val residents = byChunk[ChunkPos.pack(x, z)] ?: return
        if (loaded) waking.addAll(residents)
        else for (model in residents) model.setAwake(false)
    }

    fun track(model: SyncedModel) {
        val area = if (model.isClosed) null else model.footprint()
        if (model.region == area) return
        model.region?.forEach { x, z ->
            val key = ChunkPos.pack(x, z)
            byChunk[key]?.let {
                it.remove(model)
                if (it.isEmpty()) byChunk.remove(key)
            }
        }
        model.region = area
        if (area == null) {
            waking.remove(model)
            return
        }
        area.forEach { x, z -> byChunk.getOrPut(ChunkPos.pack(x, z)) { linkedSetOf() }.add(model) }
        model.setAwake(area.loaded(level))
    }

    fun changed(model: SyncedModel, previous: ModelRecord? = null) {
        val current = model.record
        val p = current.placement.position
        if (previous == null || previous.placement.position.x != p.x || previous.placement.position.z != p.z ||
            previous.collision !== current.collision || previous.targets !== current.targets ||
            previous.motion != current.motion || previous.deformation != null || current.deformation != null) {
            track(model)
        }
        if (previous == null || current.collision !== Solidity.EMPTY || current.targets !== Targets.EMPTY ||
            previous.collision !== Solidity.EMPTY || previous.targets !== Targets.EMPTY) {
            targets.update(model.id, current.takeUnless { model.isClosed || model.isSleeping })
        }
        if (model.lastChange != round) {
            model.lastChange = round
            pending.add(model)
        }
        val state = model.record
        val moving = state.motion != null || state.deformation != null || state.playback?.paused == false
        if (!model.isClosed && !model.isSleeping && moving) active.add(model) else active.remove(model)
    }

    fun finishDelivery() {
        if (pending.isEmpty()) return
        ++round
        for (index in pending.indices) pending[index].forgetPatch()
        pending.clear()
    }

    fun remove(model: SyncedModel) {
        models.remove(model.id)
        identify(model, null)
        changed(model)
    }

    override fun close() {
        checkThread()
        closed = true
        models.values.toList().forEach { it.close() }
        parked.clear()
        pending.clear()
    }

    private companion object {
        val nextId = AtomicLong()
    }
}
