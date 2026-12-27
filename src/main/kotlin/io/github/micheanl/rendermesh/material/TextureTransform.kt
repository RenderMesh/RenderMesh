package io.github.micheanl.rendermesh.material

import io.github.micheanl.rendermesh.Angle

data class TextureTransform(
    val offsetU: Float = 0f,
    val offsetV: Float = 0f,
    val scaleU: Float = 1f,
    val scaleV: Float = 1f,
    val rotation: Float = 0f,
) {
    constructor(
        offsetU: Float = 0f, offsetV: Float = 0f, scaleU: Float = 1f, scaleV: Float = 1f, rotation: Angle,
    ) : this(offsetU, offsetV, scaleU, scaleV, rotation.radians.toFloat())

    init {
        require(offsetU.isFinite() && offsetV.isFinite() && scaleU.isFinite() && scaleV.isFinite() && rotation.isFinite())
    }

    companion object {
        val IDENTITY = TextureTransform()
    }
}
