package io.github.micheanl.rendermesh.geometry

import io.github.micheanl.rendermesh.material.Material

enum class Topology(val arity: Int) { POINTS(1), LINES(2), TRIANGLES(3) }

data class MeshPart @JvmOverloads constructor(
    val firstIndex: Int, val indexCount: Int, val material: Material,
    val name: String = "", val groups: Set<String> = emptySet(),
    val topology: Topology = Topology.TRIANGLES,
) {
    val primitiveCount get() = indexCount / topology.arity
}

internal fun List<MeshPart>.indexNames(): Map<String, List<Int>> {
    val index = LinkedHashMap<String, MutableList<Int>>()
    fun add(name: String, part: Int) {
        if (name.isNotEmpty()) index.getOrPut(name) { mutableListOf() }.add(part)
    }
    for (i in indices) {
        val part = get(i)
        add(part.name, i)
        for (group in part.groups) if (group != part.name) add(group, i)
    }
    return buildMap(index.size) {
        for ((name, parts) in index) put(name, java.util.List.copyOf(parts))
    }
}
