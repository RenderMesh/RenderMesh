package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.world.WorldModelSnapshot
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.CollisionGetter

internal class Audience(private val dimension: Identifier, private val epoch: Long) {
    private var known = Long2ObjectOpenHashMap<ModelRecord>()
    private var sequence = 0L
    private var lastTick = -1L
    private var window: ChunkTrackingView? = null
    private var nextRound = 0L
    private var playing = 0

    fun frames(models: LevelModels, view: ChunkTrackingView): List<ModelFrame> {
        val reset = window != view || nextRound != models.round
        window = view
        nextRound = models.round + 1
        if (reset) return frames(models.clock, models.records.filter { it.trackedBy(view) }.asIterable())
        if (models.changes.isEmpty() && playing == 0) return emptyList()
        val output = Delivery(models.clock)
        for (model in models.changes) {
            val state = model.record
            if (!model.isClosed && state.trackedBy(view)) {
                output.update(known.put(model.id, state), state)
            } else known.remove(model.id)?.let(output::remove)
        }
        return output.finish()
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

        fun update(prior: ModelRecord?, record: ModelRecord) {
            if (prior === record) return
            if (prior?.playback?.paused == false) --playing
            if (record.playback?.paused == false) ++playing
            Change.between(prior, record)?.let(::add)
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
        }
        epoch = frame.epoch
        last = frame.sequence
        tick = frame.tick
        for (i in patches.indices) {
            val id = patches[i].id
            val state = updates[i]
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
    }
}
