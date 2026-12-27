package io.github.micheanl.rendermesh.render.animation

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.RenderPass
import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.animation.MorphWeights
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.geometry.Mesh
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.util.BitSet
import kotlin.math.abs

internal class GpuMorphs(data: Model, val weights: MorphWeights, resources: GpuResources, tangents: Boolean) {
    val parts: Array<BitSet>
    private val ranges: GpuBuffer
    private val deltas: GpuBuffer
    private val directions: GpuBuffer?
    private val attributes: GpuBuffer?
    val hasAttributes get() = attributes != null
    val hasDirections get() = directions != null
    private val values: AnimationBuffer
    private val active = BitSet()
    private var activeCount = 0
    private val searchLimit: Int
    private val shareThreshold: Long
    var activeOnly = false
        private set
    private var revision = -1L
    private var uploaded = -1L
    var margin = 0f
        private set

    init {
        val device = RenderSystem.getDevice()
        val limit = device.deviceInfo.limits().maxTexelBufferElements()
        val starts = requireNotNull(data.mesh.morphRanges)
        val offsets = requireNotNull(data.mesh.morphDeltas)
        val orientation = data.mesh.morphDirections
        val entries = offsets.remaining() / DELTA_BYTES
        require(maxOf(data.mesh.vertexCount + 1, entries, data.morphs.size) <= limit) {
            "Morphs exceed the device texel buffer limit"
        }
        val begin = starts.asIntBuffer()
        searchLimit = if (data.morphs.size < PROBE_COST) 0 else activeLimit(begin, offsets, entries)
        shareThreshold = sharingThreshold(data.mesh.vertexCount, entries, orientation != null, tangents)
        val visited = BitSet()
        parts = Array(data.parts.size) { index ->
            val part = data.parts[index]
            val mask = BitSet()
            visited.clear()
            for (i in part.firstIndex until part.firstIndex + part.indexCount) {
                val vertex = data.mesh.indexAt(i)
                if (visited[vertex]) continue
                visited.set(vertex)
                for (j in begin[vertex] until begin[vertex + 1]) mask.set(offsets.getInt(j * DELTA_BYTES))
            }
            mask
        }
        val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER
        ranges = resources.track(device.createBuffer({ "Morph ranges" }, usage, starts))
        deltas = resources.track(device.createBuffer({ "Morph deltas" }, usage, offsets))
        directions = orientation?.let {
            require(entries <= limit / 2) { "Morph directions exceed the device texel buffer limit" }
            resources.track(device.createBuffer({ "Morph directions" }, usage, it))
        }
        attributes = data.mesh.morphAttributes?.let {
            require(entries <= limit / 2) { "Morph attributes exceed the device texel buffer limit" }
            resources.track(device.createBuffer({ "Morph attributes" }, usage, it))
        }
        values = AnimationBuffer(resources, "Morph weights", data.morphs.size * Float.SIZE_BYTES)
    }

    fun updateBounds() {
        if (revision == weights.revision) return
        active.clear()
        activeCount = 0
        var extent = 0f
        for (i in weights.targets.indices) {
            val value = weights.influence(i)
            if (value == 0f) continue
            active.set(i)
            ++activeCount
            extent += abs(value) * weights.targets[i].radius
        }
        require(extent.isFinite())
        margin = extent
        activeOnly = activeCount in 1..searchLimit
        revision = weights.revision
    }

    fun upload() {
        updateBounds()
        if (active.isEmpty || uploaded == revision) return
        values.upload {
            val buffer = it.order(ByteOrder.nativeOrder())
            if (activeOnly) {
                buffer.putInt(activeCount)
                var i = active.nextSetBit(0)
                while (i >= 0) {
                    buffer.putInt(i).putFloat(weights.influence(i))
                    i = active.nextSetBit(i + 1)
                }
            } else {
                for (i in weights.targets.indices) buffer.putFloat(weights.influence(i))
            }
        }
        uploaded = revision
    }

    fun affects(mask: BitSet?) = mask != null && active.intersects(mask)

    fun shouldShare(instances: Int) = instances >= shareThreshold && !activeOnly && !active.isEmpty &&
        parts.all { it.isEmpty || active.intersects(it) }

    fun bind(pass: RenderPass, shaded: Boolean = true, appearance: Boolean = true) {
        pass.setUniform("MorphRanges", ranges)
        pass.setUniform("MorphDeltas", deltas)
        pass.setUniform("MorphWeights", values.current)
        if (directions != null && shaded) pass.setUniform("MorphDirections", directions)
        if (attributes != null && appearance) pass.setUniform("MorphAttributes", attributes)
    }

    private companion object {
        const val DELTA_BYTES = Mesh.MORPH_WORDS * Int.SIZE_BYTES
        const val PROBE_COST = 4
        const val MIN_INSTANCES = 8L
        const val MIN_OFFSETS = 1_280_000L
        const val OFFSETS_PER_VERTEX = 256L

        fun sharingThreshold(vertices: Int, entries: Int, directions: Boolean, tangents: Boolean): Long {
            val cost = entries.toLong() * if (directions) 2 else 1
            if (tangents && cost < vertices * 8L) return Long.MAX_VALUE
            val work = maxOf(MIN_OFFSETS, vertices * OFFSETS_PER_VERTEX)
            val repeated = minOf(maxOf(4L * vertices, cost), 4L * cost)
            return maxOf(MIN_INSTANCES, Math.ceilDiv(if (tangents) 2L * work else work, repeated))
        }

        fun activeLimit(ranges: IntBuffer, offsets: ByteBuffer, entries: Int): Int {
            var affected = 0
            var contiguous = true
            for (v in 0 until ranges.limit() - 1) {
                val first = ranges[v]
                val last = ranges[v + 1] - 1
                if (first > last) continue
                ++affected
                if (contiguous) {
                    val span = offsets.getInt(last * DELTA_BYTES) - offsets.getInt(first * DELTA_BYTES)
                    contiguous = span == last - first
                }
            }
            val average = entries / affected
            val probes = if (contiguous) 1 else Int.SIZE_BITS - average.countLeadingZeroBits()
            return average / (PROBE_COST * probes)
        }
    }
}
