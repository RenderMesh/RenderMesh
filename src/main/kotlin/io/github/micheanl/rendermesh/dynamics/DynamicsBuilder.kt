@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package io.github.micheanl.rendermesh.dynamics

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ModelDsl
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract

class BodyRef internal constructor(val index: Int, private val definition: RigidBody) {
    internal fun resolve(bodies: List<RigidBody>): Int {
        require(bodies.getOrNull(index) === definition) { "Rigid body belongs to another model" }
        return index
    }
}

@ModelDsl
class DynamicsBuilder @PublishedApi internal constructor(private val model: ModelBuilder) {
    private val bodies = ArrayList<RigidBody>()
    private val joints = ArrayList<RigidBodyJoint>()
    private val patches = ArrayList<ClothPatch>()

    fun body(name: String, bone: String, configure: BodyBuilder.() -> Unit): BodyRef {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        val index = model.skeleton?.indexOf(bone) ?: -1
        require(index >= 0) { "Unknown joint: $bone" }
        return body(name, index, configure)
    }

    fun body(name: String, bone: Int = -1, configure: BodyBuilder.() -> Unit): BodyRef {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        val skeleton = model.skeleton
        require(bone in -1 until (skeleton?.size ?: 0)) { "Unknown joint: $bone" }
        val rest = skeleton?.joints?.getOrNull(bone)?.rest
        val body = BodyBuilder(rest).apply(configure).build(name, bone)
        bodies.add(body)
        return BodyRef(bodies.lastIndex, body)
    }

    fun joint(
        name: String, first: BodyRef?, second: BodyRef? = null, type: RigidBodyJoint.Type = RigidBodyJoint.Type.SPRING,
        configure: ConstraintBuilder.() -> Unit = {},
    ): Int {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        val a = first?.resolve(bodies) ?: -1
        val b = second?.resolve(bodies) ?: -1
        require(a != b) { "A joint requires two different endpoints" }
        val pivot = bodies[if (a >= 0) a else b].position
        joints.add(ConstraintBuilder(type, pivot).apply(configure).build(name, a, b))
        return joints.lastIndex
    }

    fun cloth(name: String, part: Int, configure: ClothBuilder.() -> Unit): Int {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        require(patches.none { it.material == part }) { "Duplicate cloth part: $part" }
        patches.add(ClothBuilder(bodies).apply(configure).build(model, name, part))
        return patches.lastIndex
    }

    @PublishedApi
    internal fun build() = ModelDynamics(bodies, joints, patches)
}
