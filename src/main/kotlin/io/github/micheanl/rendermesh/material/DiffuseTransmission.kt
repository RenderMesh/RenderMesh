package io.github.micheanl.rendermesh.material

import org.joml.Vector3f
import org.joml.Vector3fc

class DiffuseTransmission @JvmOverloads constructor(
    val strength: Float, color: Vector3fc = Vector3f(1f),
    val strengthMap: TextureMap? = null, val colorMap: TextureMap? = null,
) {
    val color: Vector3fc = Vector3f(color)

    init {
        require(strength in 0f..1f && color.x() in 0f..1f && color.y() in 0f..1f && color.z() in 0f..1f)
    }
}
