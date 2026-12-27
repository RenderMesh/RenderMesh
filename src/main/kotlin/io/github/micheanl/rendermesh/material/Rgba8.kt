package io.github.micheanl.rendermesh.material

import org.joml.Vector3f
import org.joml.Vector4f

@JvmInline
value class Rgba8 private constructor(val abgr: Int) {
    val argb get() = swapRedBlue(abgr)
    val red get() = abgr and 255
    val green get() = abgr ushr 8 and 255
    val blue get() = abgr ushr 16 and 255
    val alpha get() = abgr ushr 24
    val opaque get() = alpha == 255

    fun withAlpha(alpha: Int): Rgba8 {
        require(alpha in 0..255)
        return Rgba8((abgr and 0xffffff) or (alpha shl 24))
    }

    fun write(out: Vector3f): Vector3f = out.set(red / 255f, green / 255f, blue / 255f)

    fun write(out: Vector4f): Vector4f = out.set(red / 255f, green / 255f, blue / 255f, alpha / 255f)

    companion object {
        fun fromAbgr(value: Int) = Rgba8(value)
        fun fromArgb(value: Int) = Rgba8(swapRedBlue(value))

        fun bytes(red: Int, green: Int, blue: Int, alpha: Int = 255): Rgba8 {
            require((red or green or blue or alpha) in 0..255) { "Color components must fit in a byte" }
            return Rgba8(red or (green shl 8) or (blue shl 16) or (alpha shl 24))
        }

        fun normalized(red: Float, green: Float, blue: Float, alpha: Float = 1f): Rgba8 =
            Rgba8(unorm(red) or (unorm(green) shl 8) or (unorm(blue) shl 16) or (unorm(alpha) shl 24))

        private fun unorm(value: Float) = (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

        private fun swapRedBlue(value: Int) = Integer.reverseBytes(value).rotateRight(8)
    }
}
