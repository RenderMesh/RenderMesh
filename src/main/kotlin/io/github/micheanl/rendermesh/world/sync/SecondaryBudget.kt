package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.world.SyncPolicy
import io.github.micheanl.rendermesh.world.SyncedModel
import io.github.micheanl.rendermesh.world.interaction.Targets
import net.minecraft.world.phys.Vec3

internal class SecondaryBudget {
    private var available = 0L
    private var tick = -1L
    private var policy = SyncPolicy.FULL
    private var eye = Vec3.ZERO
    private var waiting = linkedSetOf<Long>()
    private var sending = linkedSetOf<Long>()

    fun begin(clock: Long, position: Vec3, limits: SyncPolicy): Set<Long> {
        if (policy != limits) available = 0
        if (clock != tick || policy != limits) {
            val allowance = limits.deformationBytesPerTick.toLong()
            val elapsed = (clock - tick).coerceIn(1, ModelFrame.MAX_BYTES.toLong())
            available = (minOf(available, 0L) + elapsed * allowance).coerceAtMost(allowance)
        }
        policy = limits
        eye = position
        tick = clock
        sending.clear()
        val spare = sending
        sending = waiting
        waiting = spare
        return sending
    }

    fun select(model: SyncedModel, previous: ModelRecord?): ModelRecord {
        val state = model.record
        if (!policy.limited || previous == null || state.deformation == null || previous.deformation == null ||
            state.deformation === previous.deformation || state.discontinuity != previous.discontinuity ||
            state.collision.boxes.isNotEmpty() || state.targets != Targets.EMPTY ||
            state.playback != previous.playback || state.identity != previous.identity) return state
        val range = policy.fullRateDistance
        val distant = eye.distanceToSqr(state.placement.position) > range * range
        val due = !distant || tick % policy.distantInterval == state.id % policy.distantInterval
        if (due && available > 0) {
            val patch = model.patchSince(previous)
            available -= (patch?.delta?.bytesOnWire ?: patch?.deformation?.length ?: 0)
            return state
        }
        waiting.add(model.id)
        return state.copy(deformation = previous.deformation)
    }

    val pending get() = waiting.isNotEmpty()
}
