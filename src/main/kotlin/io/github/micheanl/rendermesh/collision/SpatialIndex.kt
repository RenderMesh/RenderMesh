package io.github.micheanl.rendermesh.collision

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import kotlin.math.floor

class SpatialIndex<T : Any> {
    private class Entry<T>(val value: T, var bounds: Aabb) {
        var stamp = 0L
    }

    private val entries = HashMap<T, Entry<T>>()
    private val cells = Long2ObjectOpenHashMap<MutableList<Entry<T>>>()
    private val large = ArrayList<Entry<T>>()
    private var generation = 0L

    val size get() = entries.size

    fun update(value: T, bounds: Aabb) {
        val existing = entries[value]
        if (existing != null) {
            val old = existing.bounds
            if (old == bounds) return
            existing.bounds = bounds
            if (sameCells(old, bounds)) return
            erase(existing, old)
        }
        val entry = existing ?: Entry(value, bounds).also { entries[value] = it }
        if (large(bounds)) large.add(entry) else visit(bounds) { key ->
            val bucket = cells[key] ?: ArrayList<Entry<T>>().also { cells.put(key, it) }
            bucket.add(entry)
        }
    }

    fun remove(value: T) {
        val entry = entries.remove(value) ?: return
        erase(entry, entry.bounds)
    }

    private fun erase(entry: Entry<T>, box: Aabb) {
        if (large(box)) large.remove(entry) else visit(box) { key ->
            val bucket = checkNotNull(cells[key])
            bucket.remove(entry)
            if (bucket.isEmpty()) cells.remove(key)
        }
    }

    fun collect(region: Aabb, results: MutableList<T>) {
        if (entries.isEmpty()) return
        if (large(region)) {
            for (entry in entries.values) if (region.overlaps(entry.bounds)) results.add(entry.value)
            return
        }
        val stamp = ++generation
        visit(region) { key ->
            val bucket = cells[key] ?: return@visit
            for (i in bucket.indices) {
                val entry = bucket[i]
                if (entry.stamp == stamp) continue
                entry.stamp = stamp
                if (region.overlaps(entry.bounds)) results.add(entry.value)
            }
        }
        for (i in large.indices) if (region.overlaps(large[i].bounds)) results.add(large[i].value)
    }

    private inline fun visit(box: Aabb, visit: (Long) -> Unit) {
        for (x in cell(box.minX)..cell(box.maxX)) {
            val column = (x.toLong() and 0x3ffffff) shl 38
            for (z in cell(box.minZ)..cell(box.maxZ)) {
                val base = column or ((z.toLong() and 0x3ffffff) shl 12)
                for (y in cell(box.minY)..cell(box.maxY)) visit(base or (y.toLong() and 4095))
            }
        }
    }

    private fun sameCells(a: Aabb, b: Aabb) = cell(a.minX) == cell(b.minX) && cell(a.maxX) == cell(b.maxX) &&
        cell(a.minZ) == cell(b.minZ) && cell(a.maxZ) == cell(b.maxZ) &&
        cell(a.minY) == cell(b.minY) && cell(a.maxY) == cell(b.maxY)

    private fun large(box: Aabb) = (cell(box.maxX).toDouble() - cell(box.minX) + 1) *
        (cell(box.maxY).toDouble() - cell(box.minY) + 1) * (cell(box.maxZ).toDouble() - cell(box.minZ) + 1) > 512

    private fun cell(position: Double) = floor(position / 16.0).toInt()
}
