package io.github.micheanl.rendermesh.material

import org.joml.Vector3fc

class ToonSurface(
    val specular: Vector3fc,
    val shininess: Float,
    val ambient: Vector3fc,
    val ramp: TextureMap? = null,
    val sphere: TextureMap? = null,
    val sphereMode: SphereMode = SphereMode.DISABLED,
) : Surface {
    enum class SphereMode { DISABLED, MULTIPLY, ADD, SUB_TEXTURE }

    init {
        require(shininess.isFinite() && specular.isFinite && ambient.isFinite)
    }
}
