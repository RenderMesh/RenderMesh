package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ModelDsl
import org.joml.Matrix4f

@ModelDsl
class SkeletonBuilder @PublishedApi internal constructor() {
    private val joints = ArrayList<Joint>()
    private val names = HashSet<String>()
    private val roles = HashSet<String>()
    private var parent = -1

    fun joint(
        name: String, role: String? = null, rest: @ModelDsl Matrix4f.() -> Unit = {},
        children: SkeletonBuilder.() -> Unit = {},
    ): Int {
        require(name.isNotBlank() && name !in names) { "Invalid or duplicate joint: $name" }
        require(role == null || role.isNotBlank() && role !in roles) { "Invalid or duplicate bone role: $role" }
        val local = Matrix4f().apply(rest)
        val world = if (parent < 0) local else joints[parent].rest.mulAffine(local, local)
        val index = joints.size
        val previous = parent
        joints.add(Joint(name, previous, world, role = role))
        names.add(name)
        if (role != null) roles.add(role)
        parent = index
        try {
            children()
        } finally {
            parent = previous
        }
        return index
    }

    @PublishedApi
    internal fun build() = Skeleton(joints)
}
