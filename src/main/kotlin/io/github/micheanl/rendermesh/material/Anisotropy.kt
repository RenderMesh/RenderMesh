package io.github.micheanl.rendermesh.material

import io.github.micheanl.rendermesh.Angle

class Anisotropy @JvmOverloads constructor(
    val strength: Float, val rotation: Float = 0f, val texture: TextureMap? = null,
) {
    constructor(strength: Float, rotation: Angle, texture: TextureMap? = null) :
        this(strength, rotation.radians.toFloat(), texture)

    init {
        require(strength in 0f..1f && rotation.isFinite())
    }
}
