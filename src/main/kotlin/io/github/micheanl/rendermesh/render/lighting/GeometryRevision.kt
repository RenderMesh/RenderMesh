package io.github.micheanl.rendermesh.render.lighting

import io.github.micheanl.rendermesh.scene.ModelBatch

internal class GeometryRevision {
    private var owner: ModelBatch? = null
    private var pose = 0L
    private var morph = 0L
    private var surface = 0L
    private var material = 0L

    fun release(batch: ModelBatch) {
        if (owner === batch) owner = null
    }

    inline fun refresh(batch: ModelBatch, bake: () -> Unit) {
        val mesh = batch.mesh
        val joints = mesh.skin?.pose?.revision ?: 0L
        val weights = mesh.morphs?.weights?.revision ?: 0L
        val dynamic = mesh.dynamic?.data?.revision ?: 0L
        val animation = batch.state.materials?.revision ?: 0L
        if (batch === owner && pose == joints && morph == weights && surface == dynamic && material == animation) return
        bake()
        owner = batch
        pose = joints
        morph = weights
        surface = dynamic
        material = animation
    }
}
