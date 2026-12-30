package io.github.micheanl.rendermesh.world.interaction

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import io.github.micheanl.rendermesh.collision.rig.ModelHitboxes
import io.github.micheanl.rendermesh.world.InteractionListener
import io.github.micheanl.rendermesh.world.ModelAction
import io.github.micheanl.rendermesh.world.WorldCollisions
import io.github.micheanl.rendermesh.world.sync.Placement
import net.minecraft.world.phys.Vec3
import org.joml.Vector3f

internal const val MAX_ZONES = 128
internal const val MAX_PART_NAME = 128

internal data class Zone(val name: String, val mask: Int, val box: Aabb) {
    init {
        require(name.length <= MAX_PART_NAME && mask in 1..7)
        require(box.width > 0 && box.height > 0 && box.depth > 0)
    }
}

internal data class Targets(val mask: Int, val zones: List<Zone>) {
    init {
        require(mask in 0..7 && zones.size <= MAX_ZONES)
    }

    val sizeBound get() = zones.sumOf { 52 + 3 * it.name.length }

    companion object {
        val EMPTY = Targets(0, emptyList())
    }
}

internal class ModelParts {
    private val actions = linkedMapOf<String, MutableMap<ModelAction, InteractionListener>>()
    private val local = linkedMapOf<String, Aabb>()
    private val custom = mutableMapOf<String, Aabb>()
    val definitions get() = custom.toMap()
    private val bones = mutableMapOf<String, CollisionRig>()
    val animated get() = bones.isNotEmpty()

    fun define(name: String, box: Aabb) {
        require(name.isNotBlank() && name.length <= MAX_PART_NAME)
        require(box.width > 0 && box.height > 0 && box.depth > 0)
        require(name in local || local.size < MAX_ZONES)
        custom[name] = box
        local[name] = box
        bones.remove(name)
    }

    fun bind(
        name: String, action: ModelAction, listener: InteractionListener, useBody: Boolean,
        model: () -> Model, measured: () -> ModelHitboxes,
    ) {
        require(name.isEmpty() || name.isNotBlank() && name.length <= MAX_PART_NAME)
        require(name in actions || actions.size < MAX_ZONES)
        if (name !in local && name !in bones && !(name.isEmpty() && useBody)) {
            if (name.isEmpty()) local[name] = measured().bounds.thickened()
            else {
                val joints = measured().boxes.filter { it.id == name && it.joint >= 0 }
                if (joints.isEmpty()) local[name] = model().boundsOf(name)
                else bones[name] = CollisionRig(joints)
            }
        }
        actions.getOrPut(name) { mutableMapOf() }[action] = listener
    }

    fun handler(part: String?, action: ModelAction) = actions[part.orEmpty()]?.get(action)

    fun targets(placement: Placement, state: ModelState?, useBody: Boolean): Targets {
        if (actions.isEmpty()) return Targets.EMPTY
        val root = placement.copy(position = Vec3.ZERO).matrix()
        val zones = ArrayList<Zone>()
        var body = 0
        for ((name, listeners) in actions) {
            val mask = listeners.keys.fold(0) { flags, action -> flags or action.mask }
            if (name.isEmpty() && useBody) {
                body = mask
                continue
            }
            val rig = bones[name]
            val box = if (rig != null) {
                rig.place(root, state?.pose)
                rig.bounds
            } else WorldCollisions.bounds(local[name] ?: continue, root)
            zones.add(Zone(name, mask, box))
        }
        return Targets(body, zones)
    }

    private fun Model.boundsOf(name: String): Aabb {
        val indices = requireNotNull(namedParts[name]) { "Unknown joint or mesh part: $name" }
        val low = Vector3f(Float.POSITIVE_INFINITY)
        val high = Vector3f(Float.NEGATIVE_INFINITY)
        val point = Vector3f()
        for (index in indices) {
            val section = parts[index]
            for (i in 0 until section.indexCount) {
                mesh.position(mesh.indexAt(section.firstIndex + i), point)
                low.min(point)
                high.max(point)
            }
        }
        return Aabb(low.x.toDouble(), low.y.toDouble(), low.z.toDouble(),
            high.x.toDouble(), high.y.toDouble(), high.z.toDouble()).thickened()
    }

    private fun Aabb.thickened() = if (minOf(width, height, depth) < 1e-4) inflate(1e-4) else this
}
