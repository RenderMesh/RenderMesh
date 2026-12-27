package io.github.micheanl.rendermesh.dynamics

import io.github.micheanl.rendermesh.ModelBuilder
import it.unimi.dsi.fastutil.ints.IntArrayList
import it.unimi.dsi.fastutil.ints.IntOpenHashSet

class ClothBuilder internal constructor(private val bodies: List<RigidBody>) : ColliderBuilder() {
    var rope = false
    var margin = 0f
    var drag = 0f
    var lift = 0f
    var iterations = 6
    var stretch = 1f
    var bend = 0.5f
    private val vertices = IntOpenHashSet()
    private val pins = IntArrayList()
    private val anchors = ArrayList<ClothPatch.Anchor>()

    fun pin(vararg vertices: Int) {
        for (vertex in vertices) {
            claim(vertex)
            pins.add(vertex)
        }
    }

    fun anchor(body: BodyRef, vararg vertices: Int) {
        val index = body.resolve(bodies)
        for (vertex in vertices) {
            claim(vertex)
            anchors.add(ClothPatch.Anchor(index, vertex, false))
        }
    }

    private fun claim(vertex: Int) {
        require(vertex >= 0 && vertices.add(vertex)) { "Invalid or duplicate cloth vertex: $vertex" }
    }

    private fun validateVertices(model: ModelBuilder, part: Int) {
        model.forEachPartIndex(part) { vertex ->
            if (vertices.isEmpty()) return
            vertices.remove(vertex)
        }
        require(vertices.isEmpty()) { "Cloth vertex outside part $part: ${vertices.iterator().nextInt()}" }
    }

    internal fun build(model: ModelBuilder, name: String, part: Int): ClothPatch {
        validate()
        require(iterations in 1..16 && stretch in 0f..1f && bend in 0f..1f)
        require(drag in 0f..1f && lift in 0f..1f)
        validateVertices(model, part)
        return ClothPatch(
            name, part, rope, group, excluded, mass, margin, damping, drag, lift, friction, iterations, stretch, bend,
            java.util.List.copyOf(anchors), pins.toIntArray(),
        )
    }
}
