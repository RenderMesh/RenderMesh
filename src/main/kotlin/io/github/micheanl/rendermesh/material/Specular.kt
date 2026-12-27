package io.github.micheanl.rendermesh.material

import org.joml.Vector3f
import org.joml.Vector3fc

class Specular(
    val ior: Float = 1.5f,
    val strength: Float = 1f,
    color: Vector3fc = Vector3f(1f),
    val strengthMap: TextureMap? = null,
    val colorMap: TextureMap? = null,
) {
    val color: Vector3fc = Vector3f(color)
    val reflectance: Float

    init {
        require(ior.isFinite() && (ior == 0f || ior >= 1f))
        require(strength in 0f..1f)
        require(color.isFinite && color.x() >= 0f && color.y() >= 0f && color.z() >= 0f)
        val ratio = (ior - 1f) / (ior + 1f)
        reflectance = ratio * ratio
    }

    companion object {
        val DEFAULT = Specular()
    }
}
