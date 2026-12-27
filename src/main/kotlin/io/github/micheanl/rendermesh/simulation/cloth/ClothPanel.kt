package io.github.micheanl.rendermesh.simulation.cloth

import io.github.micheanl.rendermesh.animation.MorphWeights
import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.ffm.ClothState
import io.github.micheanl.rendermesh.ffm.RigidWorld
import io.github.micheanl.rendermesh.geometry.DynamicSurface
import org.joml.Matrix4x3dc
import org.joml.Vector3d

internal class ClothPanel(mesh: ClothTopology, scale: Double, region: DynamicSurface.Region) {
    val particles = mesh.particles
    val pinned = IntArray(particles.count { it.pinned })
    private val source = Vector3d()
    private val target = Vector3d()
    private val temp = Vector3d()
    val state = ClothState(mesh, scale, region)
    val size get() = particles.size

    init {
        var next = 0
        for (i in particles.indices) if (particles[i].pinned) pinned[next++] = i
    }

    fun attach(pose: Pose?, root: Matrix4x3dc, expressions: MorphWeights?, world: RigidWorld?, reset: Boolean) {
        val count = if (reset) particles.size else pinned.size
        for (slot in 0 until count) {
            val i = if (reset) slot else pinned[slot]
            val p = particles[i]
            p.attach(pose, root, expressions, world, source, target, temp)
            state.target(i, target)
        }
    }
}
