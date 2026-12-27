package io.github.micheanl.rendermesh.material

import kotlin.math.log2
import org.joml.Vector3f
import org.joml.Vector3fc

class Transmission @JvmOverloads constructor(
    val strength: Float, val texture: TextureMap? = null, val dispersion: Float = 0f,
) {
    init {
        require(strength in 0f..1f && dispersion.isFinite() && dispersion >= 0f)
    }
}

class Volume @JvmOverloads constructor(
    val thickness: Float,
    val thicknessMap: TextureMap? = null,
    attenuationColor: Vector3fc = Vector3f(1f),
    val attenuationDistance: Float = Float.POSITIVE_INFINITY,
) {
    val attenuationColor: Vector3fc = Vector3f(attenuationColor)

    init {
        require(thickness.isFinite() && thickness >= 0f && attenuationDistance > 0f)
        require(attenuationColor.x() in 0f..1f && attenuationColor.y() in 0f..1f && attenuationColor.z() in 0f..1f)
    }

    internal fun absorption(channel: Float): Float = when {
        attenuationDistance.isInfinite() -> 0f
        channel == 0f -> -Float.MAX_VALUE
        else -> (log2(channel) / attenuationDistance).coerceAtLeast(-Float.MAX_VALUE)
    }
}
