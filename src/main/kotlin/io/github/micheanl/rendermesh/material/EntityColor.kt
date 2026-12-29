package io.github.micheanl.rendermesh.material

import kotlin.math.pow

private val srgbThresholds = FloatArray(255) {
    val code = (it + 0.5) / 255.0
    (if (code <= 0.04045) code / 12.92 else ((code + 0.055) / 1.055).pow(2.4)).toFloat()
}

private fun encode(value: Float): Int {
    val index = srgbThresholds.binarySearch(value)
    return if (index < 0) index.inv() else index + 1
}

internal val Material.entityOpaque get() = alphaMode == AlphaMode.OPAQUE && (linearColor != null || hasTransmission)

internal fun Material.entityColor(vertex: Rgba8 = Rgba8.fromAbgr(-1)): Rgba8 {
    val base = if (entityOpaque || alphaMode == AlphaMode.MASK) baseColor.withAlpha(255) else baseColor
    val factor = linearColor ?: return base
    val alpha = if (entityOpaque) 255 else (base.alpha * vertex.alpha + 127) / 255
    return Rgba8.bytes(
        encode(factor.x() * (vertex.red / 255f)), encode(factor.y() * (vertex.green / 255f)),
        encode(factor.z() * (vertex.blue / 255f)), alpha,
    )
}
