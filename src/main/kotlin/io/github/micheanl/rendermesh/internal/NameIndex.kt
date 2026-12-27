package io.github.micheanl.rendermesh.internal

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap

internal class NameIndex<out T : Any>(
    val items: List<T>, lookup: Lazy<Object2IntOpenHashMap<String>>,
) {
    private val indices by lookup

    operator fun get(name: String): Int = indices.getInt(name)

    fun requireIndex(name: String): Int {
        val index = this[name]
        if (index < 0) throw NoSuchElementException("Unknown model entry: $name")
        return index
    }

    companion object {
        private val empty = NameIndex(emptyList<Nothing>(), lazyOf(table(0)))

        private fun table(size: Int) = Object2IntOpenHashMap<String>(size).apply { defaultReturnValue(-1) }

        inline fun <T : Any> of(items: List<T>, crossinline name: (T) -> String?): NameIndex<T> {
            if (items.isEmpty()) return empty
            val values = java.util.List.copyOf(items)
            return NameIndex(values, lazy {
                val indices = table(values.size)
                for (i in values.indices) {
                    val key = name(values[i]) ?: continue
                    indices.putIfAbsent(key, i)
                }
                indices
            })
        }
    }
}
