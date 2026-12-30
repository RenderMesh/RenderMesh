package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.world.ModelAction
import io.github.micheanl.rendermesh.world.ModelTarget
import io.github.micheanl.rendermesh.world.SyncPolicy
import io.github.micheanl.rendermesh.world.SyncedModel
import io.github.micheanl.rendermesh.world.WorldModelSnapshot
import io.github.micheanl.rendermesh.world.interaction.ModelRequest
import io.github.micheanl.rendermesh.world.interaction.TargetIndex
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.CollisionGetter
import net.minecraft.world.phys.Vec3

internal class Audience(private val dimension: Identifier, private val epoch: Long) {
    private var known = Long2ObjectOpenHashMap<ModelRecord>()
    private var sequence = 0L
    private var lastTick = -1L
    private var window: ChunkTrackingView? = null
    private var nextRound = 0L
    private var playing = 0
    private var budget: SecondaryBudget? = null
    private var lastRequest = 0L
    private var lastQuery = -1L
    private var nextUse = 0L

    fun record(id: Long) = known[id]

    fun authorize(request: ModelRequest, tick: Long, ray: () -> ModelTarget?): ModelTarget? {
        if (request.epoch != epoch || request.sequence <= lastRequest) return null
        lastRequest = request.sequence
        if (tick <= lastQuery || !known.containsKey(request.id)) return null
        if (request.action == ModelAction.USE && tick < nextUse) return null
        lastQuery = tick
        val actual = ray() ?: return null
        if (actual.id != request.id || actual.part.orEmpty() != request.part) return null
        if (request.action == ModelAction.USE) nextUse = tick + 4
        return actual
    }

    fun frames(
        models: LevelModels, view: ChunkTrackingView, position: Vec3 = Vec3.ZERO, policy: SyncPolicy = SyncPolicy.FULL,
    ): List<ModelFrame> {
        val reset = window != view || nextRound != models.round
        val idle = models.changes.isEmpty()
        if (!reset && idle && playing == 0 && budget?.pending != true) return emptyList()
        window = view
        nextRound = if (idle) models.round else models.round + 1
        if (reset) {
            budget = null
            return frames(models.clock, models.records.filter { it.trackedBy(view) }.asIterable())
        }
        val output = Delivery(models.clock)
        if (policy.limited || budget != null) {
            deliverBudgeted(models, view, position, policy, output)
        } else {
            for (i in models.changes.indices) {
                val model = models.changes[i]
                output.consider(model.id, model, view, null)
            }
        }
        return output.finish()
    }

    private fun deliverBudgeted(
        models: LevelModels, view: ChunkTrackingView, position: Vec3, policy: SyncPolicy, output: Delivery,
    ) {
        val limiter = budget ?: SecondaryBudget().also { budget = it }
        val deferred = limiter.begin(models.clock, position, policy)
        for (id in deferred) output.consider(id, models[id], view, limiter)
        for (model in models.changes) {
            if (model.id !in deferred) output.consider(model.id, model, view, limiter)
        }
        if (!policy.limited) budget = null
    }

    fun frames(tick: Long, visible: Iterable<ModelRecord>): List<ModelFrame> {
        val output = Delivery(tick)
        val previous = known
        known = Long2ObjectOpenHashMap(previous.size)
        for (record in visible) {
            check(known.put(record.id, record) == null) { "Repeated model ID" }
            output.update(previous.remove(record.id), record)
        }
        for (removed in previous.values) output.remove(removed)
        return output.finish()
    }

    private inner class Delivery(private val tick: Long) {
        private val output = ArrayList<ModelFrame>()
        private var changes = ArrayList<Change>()
        private var size = ModelFrame.HEADER_BOUND

        init {
            require(tick >= lastTick)
        }

        private fun flush() {
            output.add(ModelFrame(dimension, epoch, sequence++, tick, changes))
            changes = ArrayList()
            size = ModelFrame.HEADER_BOUND
        }

        private fun add(change: Change) {
            val bytes = change.sizeBound
            if (size + bytes > ModelFrame.MAX_BYTES || changes.size >= ModelFrame.MAX_CHANGES) flush()
            size += bytes
            changes.add(change)
        }

        fun consider(id: Long, model: SyncedModel?, view: ChunkTrackingView, limit: SecondaryBudget?) {
            if (model == null || model.isClosed || model.isSleeping || !model.record.trackedBy(view)) {
                known.remove(id)?.let(::remove)
                return
            }
            val next = limit?.select(model, known[id]) ?: model.record
            update(known.put(id, next), next, model.takeIf { next === it.record })
        }

        fun update(prior: ModelRecord?, record: ModelRecord, model: SyncedModel? = null) {
            if (prior === record) return
            if (prior?.playback?.paused == false) --playing
            if (record.playback?.paused == false) ++playing
            val patch = if (model != null) model.patchSince(prior) else Change.between(prior, record)
            patch?.let(::add)
        }

        fun remove(record: ModelRecord) {
            if (record.playback?.paused == false) --playing
            add(Change.remove(record.id))
        }

        fun finish(): List<ModelFrame> {
            if (changes.isNotEmpty() || sequence == 0L || output.isEmpty() && playing > 0 && tick != lastTick) flush()
            lastTick = tick
            return output
        }
    }
}

internal class Replica(
    private val dimension: Identifier, private val level: CollisionGetter? = null, private val previousEpoch: Long = 0L,
) : AutoCloseable {
    private class Entry(var state: ModelRecord) {
        var solids: ModelSolids? = null
        var previous = state.placement
        var changedAt = -1L
    }

    private val models = mutableMapOf<Long, Entry>()
    private var closed = false
    var epoch = previousEpoch
        private set
    private var last = -1L
    var tick = 0L
        private set
    val targets = TargetIndex()
    val ids: Set<Long> get() = models.keys
    fun snapshot(id: Long): WorldModelSnapshot? = models[id]?.state?.snapshot(tick)
    fun record(id: Long) = models[id]?.state

    fun renderTransform(id: Long, partialTick: Float): Placement? {
        val entry = models[id] ?: return null
        return if (entry.changedAt == tick) entry.previous.blend(entry.state.placement, partialTick)
        else entry.state.placement
    }

    fun accept(frame: ModelFrame, changed: (Long, ModelRecord?) -> Unit = { _, _ -> }): Boolean {
        if (closed || frame.dimension != dimension || frame.epoch <= previousEpoch || frame.epoch < epoch) return false
        val reset = frame.epoch > epoch
        if (reset && frame.sequence != 0L) return false
        if (!reset && (frame.sequence != last + 1 || frame.tick < tick)) return false
        val patches = frame.changes
        val updates = patches.map { change -> change.apply(if (reset) null else models[change.id]?.state) }
        if (reset) {
            for ((id, old) in models) {
                old.solids?.close()
                changed(id, null)
            }
            models.clear()
            targets.clear()
        }
        epoch = frame.epoch
        last = frame.sequence
        tick = frame.tick
        for (i in patches.indices) {
            val id = patches[i].id
            val state = updates[i]
            targets.update(id, state)
            val entry = models[id]
            if (state == null) {
                models.remove(id)?.solids?.close()
                changed(id, null)
                continue
            }
            val target = if (entry == null || entry.state.asset != state.asset || entry.state.discontinuity != state.discontinuity) {
                entry?.solids?.close()
                Entry(state).also { models[id] = it }
            } else {
                if (entry.state.placement != state.placement) {
                    entry.previous = entry.state.placement
                    entry.changedAt = tick
                }
                entry.state = state
                entry
            }
            if (level != null && (target.solids != null || state.collision.boxes.isNotEmpty())) {
                val mirror = target.solids ?: ModelSolids(level).also { target.solids = it }
                mirror.apply(state.collision, state.placement.position)
            }
            changed(id, state)
        }
        return true
    }

    override fun close() {
        closed = true
        for (entry in models.values) entry.solids?.close()
        models.clear()
        targets.clear()
    }
}
