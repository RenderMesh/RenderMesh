package io.github.micheanl.rendermesh.world.client

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.render.resource.GpuResources
import io.github.micheanl.rendermesh.scene.ModelBatch
import io.github.micheanl.rendermesh.scene.ModelInstance
import io.github.micheanl.rendermesh.scene.RenderScene
import io.github.micheanl.rendermesh.world.sync.ModelRecord
import io.github.micheanl.rendermesh.world.sync.proxyBoxes

internal class CollisionMarkers(private val scene: RenderScene) {
    private class Entry(var state: ModelRecord, val pieces: MutableList<ModelInstance> = ArrayList())
    private val resources = GpuResources()
    private val entries = mutableMapOf<Long, Entry>()
    private var batch: ModelBatch? = null

    fun visible(id: Long) = id in entries

    fun show(state: ModelRecord) {
        val prior = entries[state.id]
        if (prior?.state === state) return
        val boxes = state.proxyBoxes()
        if (boxes.isEmpty()) {
            remove(state.id)
            return
        }
        val mesh = batch ?: resources.allocate {
            val model = resources.track(markerMesh())
            resources.track(scene.upload(model)).also { batch = it }
        }
        val entry = entries.getOrPut(state.id) { Entry(state) }
        entry.state = state
        val pieces = entry.pieces
        while (pieces.size > boxes.size) pieces.removeLast().close()
        for ((index, box) in boxes.withIndex()) {
            if (index == pieces.size) {
                pieces.add(mesh.instance(0.0, 0.0, 0.0).apply {
                    castsShadow = false
                    fixedLight()
                })
            }
            pieces[index].transform.translation(box.minX, box.minY, box.minZ).scale(box.width, box.height, box.depth)
        }
    }

    fun remove(id: Long) {
        val entry = entries.remove(id) ?: return
        for (piece in entry.pieces) piece.close()
        if (entries.isEmpty()) clear()
    }

    fun clear() {
        entries.clear()
        batch = null
        resources.close()
    }
}

internal fun markerMesh() = RenderDSL.model {
    for (tone in 0..1) {
        val material = RenderDSL.material {
            unlit = true
            alphaMode = AlphaMode.BLEND
            if (tone == 0) color(1f, .62f, .06f, .75f) else color(.13f, .10f, .09f, .60f)
        }
        part(material) {
            for (axis in 0..2) for (side in 0..1) for (row in 0..1) for (column in 0..1) {
                if (row xor column != tone) continue
                val xyz = FloatArray(3)
                xyz[axis] = side.toFloat()
                fun corner(u: Int, v: Int): Int {
                    xyz[(axis + 1) % 3] = (column + u) * .5f
                    xyz[(axis + 2) % 3] = (row + v) * .5f
                    return vertex(xyz[0], xyz[1], xyz[2])
                }
                val a = corner(0, 0)
                val b = corner(1, 0)
                val c = corner(1, 1)
                val d = corner(0, 1)
                triangle(a, b, c)
                triangle(a, c, d)
            }
        }
    }
}
