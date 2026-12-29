package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.world.SyncedModel
import java.util.concurrent.atomic.AtomicLong
import net.minecraft.resources.Identifier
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

internal class LevelModels(val level: CollisionGetter, load: (Identifier) -> Model) : AutoCloseable {
    private val owner = Thread.currentThread()
    private val models = linkedMapOf<Long, SyncedModel>()
    private var closed = false
    private val active = linkedSetOf<SyncedModel>()
    private val pending = ArrayList<SyncedModel>()
    val changes: List<SyncedModel> get() = pending
    var round = 0L
        private set
    val assets = ModelAssets(load)
    val size get() = models.size
    val records get() = models.values.asSequence().map { it.record }
    var clock = 0L
        private set

    fun checkThread() {
        check(Thread.currentThread() === owner) { "Modify world models on the server thread" }
    }

    operator fun get(id: Long) = models[id]

    fun spawn(resource: String, position: Vec3, configure: SyncedModel.() -> Unit = {}): SyncedModel {
        checkThread()
        check(!closed) { "Level is unloaded" }
        val record = ModelRecord(nextId.incrementAndGet(), modelId(resource), Placement(position))
        val model = SyncedModel(this, record)
        models[record.id] = model
        changed(model)
        try {
            model.configure()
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
        ++clock
        if (active.isEmpty()) return
        for (model in active.toTypedArray()) {
            if (model.isClosed) continue
            try {
                model.advance()
            } catch (cause: Exception) {
                model.close()
                failure(model, cause)
            }
        }
    }

    fun changed(model: SyncedModel) {
        if (model.lastChange != round) {
            model.lastChange = round
            pending.add(model)
        }
        val state = model.record
        if (!model.isClosed && (state.motion != null || state.deformation != null || state.playback?.paused == false)) {
            active.add(model)
        } else active.remove(model)
    }

    fun finishDelivery() {
        pending.clear()
        ++round
    }

    fun remove(model: SyncedModel) {
        models.remove(model.id)
        changed(model)
    }

    override fun close() {
        checkThread()
        closed = true
        models.values.toList().forEach { it.close() }
        pending.clear()
    }

    private companion object {
        val nextId = AtomicLong()
    }
}
