package io.github.micheanl.rendermesh.collision.rig

import io.github.micheanl.rendermesh.animation.Pose
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.Collider
import io.github.micheanl.rendermesh.collision.CollisionQuery
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind.AT_MOST_ONCE
import kotlin.contracts.contract
import org.joml.Matrix4d
import org.joml.Matrix4f
import org.joml.Matrix4x3d
import org.joml.Matrix4x3dc
import org.joml.Vector3dc

class CollisionRig(hitboxes: List<Hitbox>) {
    val boxes: List<Hitbox> = java.util.List.copyOf(hitboxes)
    private val volumes = boxes.map { Collider(it.shape) }
    private val matrix = Matrix4d()
    private val frame = Matrix4x3d()
    private val bone = Matrix4f()
    private var envelope: Aabb? = null
    val bounds get() = checkNotNull(envelope) { "Place the rig before querying it" }

    init {
        require(boxes.isNotEmpty())
    }

    fun place(root: Matrix4x3dc, pose: Pose? = null) {
        var next: Aabb? = null
        for (i in boxes.indices) {
            val part = boxes[i]
            matrix.set(root)
            if (part.joint >= 0) matrix.mul(requireNotNull(pose).jointTransform(part.joint, bone))
            frame.set(matrix.translate(part.center).rotate(part.rotation))
            val volume = volumes[i]
            volume.place(frame)
            next = next?.union(volume.bounds) ?: volume.bounds
        }
        envelope = next
    }

    operator fun get(index: Int) = volumes[index]

    fun pick(query: CollisionQuery, origin: Vector3dc, direction: Vector3dc, limit: Double, attack: Boolean): Hit? =
        pick(query, origin, direction, limit, attack, ::Hit)

    @OptIn(ExperimentalContracts::class)
    inline fun <R : Any> pick(
        query: CollisionQuery, origin: Vector3dc, direction: Vector3dc, limit: Double, attack: Boolean,
        hit: (box: Hitbox, distance: Double) -> R,
    ): R? {
        contract { callsInPlace(hit, AT_MOST_ONCE) }
        query.validateRay(origin, direction, limit)
        if (bounds.ray(origin, direction, limit) > limit) {
            query.publishNormal(false)
            return null
        }
        var closest = limit
        var index = -1
        for (i in boxes.indices) {
            val box = boxes[i]
            if (if (attack) box.damageScale == 0.0 else !box.clickable) continue
            val t = query.rayCandidate(origin, direction, closest, get(i))
            if (t <= closest) {
                index = i
                closest = t
            }
        }
        query.publishNormal(index >= 0)
        return if (index < 0) null else hit(boxes[index], closest)
    }

    data class Hit(val box: Hitbox, val distance: Double)
}
