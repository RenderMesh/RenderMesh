package io.github.micheanl.rendermesh.material

import kotlin.math.log2
import org.joml.Matrix3f
import org.joml.Matrix3fc
import org.joml.Vector3f
import org.joml.Vector3fc

class Transmission @JvmOverloads constructor(
    val strength: Float, val texture: TextureMap? = null, val dispersion: Float = 0f,
) {
    init {
        require(strength in 0f..1f && dispersion.isFinite() && dispersion >= 0f)
    }
}

class Volume internal constructor(
    val thickness: Float, val thicknessMap: TextureMap?, attenuationColor: Vector3fc,
    val attenuationDistance: Float, internal val meshFromModel: Matrix3fc,
) {
    @JvmOverloads
    constructor(
        thickness: Float,
        thicknessMap: TextureMap? = null,
        attenuationColor: Vector3fc = Vector3f(1f),
        attenuationDistance: Float = Float.POSITIVE_INFINITY,
    ) : this(thickness, thicknessMap, attenuationColor, attenuationDistance, Matrix3f())

    internal val meanScale = meshFromModel.determinant().let {
        if (it == 0f) 0f else Math.cbrt(1.0 / kotlin.math.abs(it)).toFloat()
    }
    val attenuationColor: Vector3fc = Vector3f(attenuationColor)

    init {
        require(meshFromModel.isFinite && meanScale.isFinite())
        require(thickness.isFinite() && thickness >= 0f && attenuationDistance > 0f)
        require(attenuationColor.x() in 0f..1f && attenuationColor.y() in 0f..1f && attenuationColor.z() in 0f..1f)
    }

    internal fun absorption(channel: Float): Float = when {
        attenuationDistance.isInfinite() -> 0f
        channel == 0f -> -Float.MAX_VALUE
        else -> (log2(channel) / attenuationDistance).coerceAtLeast(-Float.MAX_VALUE)
    }
}
