package io.github.micheanl.rendermesh.animation

import org.joml.Matrix4f
import org.joml.Matrix4fc

class Joint(
    val name: String,
    val parent: Int,
    rest: Matrix4fc,
    inverseBind: Matrix4fc? = null,
    val role: String? = null,
) {
    val rest: Matrix4fc = Matrix4f(rest)
    internal val inverseRest = rest.invertAffine(Matrix4f())
    val inverseBind: Matrix4fc = inverseBind?.let(::Matrix4f) ?: inverseRest
    internal val binding = inverseBind?.let { rest.mulAffine(it, Matrix4f()) }

    init {
        require(rest.isFinite && rest.isAffine && rest.determinant3x3() != 0f)
        require(this.inverseBind.isFinite && this.inverseBind.isAffine)
    }

    constructor(name: String, parent: Int, x: Float, y: Float, z: Float) :
        this(name, parent, Matrix4f().translation(x, y, z))
}
