package io.github.micheanl.rendermesh.simulation.cloth

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.dynamics.ClothPatch
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import io.github.micheanl.rendermesh.geometry.Topology
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap
import org.joml.Vector3d
import org.joml.Vector3f

internal class ClothTopology(model: Model, val patch: ClothPatch) {
    val particles: Array<ClothParticle>
    val triangles: IntArray
    private val lookup = Int2IntOpenHashMap()

    init {
        val mesh = model.mesh
        val position = Vector3f()
        val material = model.parts[patch.material]
        require(material.topology == Topology.TRIANGLES) { "Cloth patches require triangles" }
        val welded = HashMap<Vector3d, Int>()
        val points = ArrayList<ClothParticle>()
        lookup.defaultReturnValue(-1)
        fun point(vertex: Int): Int {
            val existing = lookup.get(vertex)
            if (existing >= 0) return existing
            val rest = Vector3d(mesh.position(vertex, position)).add(0.0, 0.0, 0.0)
            val id = welded.getOrPut(rest) {
                points.add(ClothParticle(rest, mesh.copyWeights(vertex), mesh.copyMorphs(vertex)))
                points.lastIndex
            }
            lookup.put(vertex, id)
            return id
        }
        triangles = IntArray(material.indexCount) {
            point(mesh.indexAt(material.firstIndex + it))
        }
        particles = points.toTypedArray()
        for (vertex in patch.pins) particles.getOrNull(lookup.get(vertex))?.pinned = true
        for (anchor in patch.anchors) particles.getOrNull(lookup.get(anchor.vertex))?.apply {
            pinned = true
            body = anchor.body
        }
    }

    fun bind(surface: DynamicSurface, base: Int) {
        val entries = lookup.int2IntEntrySet().fastIterator()
        while (entries.hasNext()) {
            val entry = entries.next()
            surface.bind(entry.intKey, entry.intValue + base)
        }
    }
}
