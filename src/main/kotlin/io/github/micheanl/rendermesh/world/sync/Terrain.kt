package io.github.micheanl.rendermesh.world.sync

import io.github.micheanl.rendermesh.collision.Aabb
import kotlin.math.floor
import kotlin.math.nextDown
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.CollisionGetter

internal data class Terrain(val x0: Int, val z0: Int, val x1: Int, val z1: Int) {
    constructor(area: Aabb) : this(
        chunk(area.minX), chunk(area.minZ), last(area.minX, area.maxX), last(area.minZ, area.maxZ),
    )

    init {
        require((x1.toLong() - x0 + 1) * (z1.toLong() - z0 + 1) in 1..MAX_CHUNKS) { "Model spans too many chunks" }
    }

    inline fun forEach(visit: (Int, Int) -> Unit) {
        for (x in x0..x1) for (z in z0..z1) visit(x, z)
    }

    fun loaded(level: CollisionGetter): Boolean {
        forEach { x, z ->
            if (level is ServerLevel) {
                if (level.chunkSource.getChunkNow(x, z) == null) return false
            } else if (level.getChunkForCollisions(x, z) == null) return false
        }
        return true
    }

    companion object {
        private const val MAX_CHUNKS = 16_384L
        private fun last(low: Double, high: Double) = chunk(if (low < high) high.nextDown() else high)
        private fun chunk(value: Double) = floor(value).toInt() shr 4
    }
}
