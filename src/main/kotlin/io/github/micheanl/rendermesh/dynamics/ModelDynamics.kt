package io.github.micheanl.rendermesh.dynamics

class ModelDynamics(
    bodies: List<RigidBody> = emptyList(),
    joints: List<RigidBodyJoint> = emptyList(),
    cloth: List<ClothPatch> = emptyList(),
) {
    val bodies: List<RigidBody> = java.util.List.copyOf(bodies)
    val joints: List<RigidBodyJoint> = java.util.List.copyOf(joints)
    val cloth: List<ClothPatch> = java.util.List.copyOf(cloth)

    companion object {
        val EMPTY = ModelDynamics()
    }
}
