package io.github.micheanl.rendermesh.material

import org.joml.Vector3f
import org.joml.Vector3fc

class Sheen @JvmOverloads constructor(
    color: Vector3fc, val roughness: Float = 0f, val colorMap: TextureMap? = null, val roughnessMap: TextureMap? = null,
) {
    val color: Vector3fc = Vector3f(color)

    init {
        require(color.isUnitRgb() && roughness in 0f..1f)
    }
}
