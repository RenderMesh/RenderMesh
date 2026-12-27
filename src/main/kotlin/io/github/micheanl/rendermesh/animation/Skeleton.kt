package io.github.micheanl.rendermesh.animation

import io.github.micheanl.rendermesh.ffm.JointLayout
import io.github.micheanl.rendermesh.internal.NameIndex

class Skeleton(joints: List<Joint>) {
    private val names = NameIndex.of(joints, Joint::name)
    private val roles = NameIndex.of(names.items, Joint::role)
    val joints = names.items
    val size = this.joints.size
    private val order = parentFirst()
    internal val layout by lazy { JointLayout(this, order) }

    private fun parentFirst(): IntArray {
        require(size in 1..65536)
        val order = IntArray(size)
        val state = ByteArray(size)
        val chain = IntArray(size)
        var count = 0
        for (start in joints.indices) {
            var i = start
            var n = 0
            while (i != -1) {
                require(i in joints.indices && state[i].toInt() != 1) { "Invalid joint parent: $i" }
                if (state[i].toInt() == 2) break
                state[i] = 1
                chain[n++] = i
                i = joints[i].parent
            }
            while (n > 0) {
                i = chain[--n]
                state[i] = 2
                order[count++] = i
            }
        }
        return order
    }

    fun indexOf(name: String) = names[name]

    fun indexOfRole(role: String) = roles[role]
}
