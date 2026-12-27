package io.github.micheanl.rendermesh.camera

import io.github.micheanl.rendermesh.Angle
import org.joml.Matrix4f

sealed interface CameraLens {
    val near: Float
    val far: Float

    fun projection(aspect: Float, zeroToOne: Boolean, reverseZ: Boolean, out: Matrix4f): Matrix4f

    data class Perspective(
        val verticalFov: Float,
        override val near: Float = 0.05f,
        override val far: Float = 1024f,
        val aspectRatio: Float? = null,
    ) : CameraLens {
        constructor(
            verticalFov: Angle, near: Float = 0.05f, far: Float = 1024f, aspectRatio: Float? = null,
        ) : this(verticalFov.degrees.toFloat(), near, far, aspectRatio)

        init {
            require(verticalFov > 0f && verticalFov < 180f && near > 0f && far > near)
            require(aspectRatio == null || aspectRatio > 0f && aspectRatio.isFinite())
        }

        override fun projection(aspect: Float, zeroToOne: Boolean, reverseZ: Boolean, out: Matrix4f): Matrix4f {
            val ratio = aspectRatio ?: aspect
            require(ratio > 0f && ratio.isFinite())
            return out.setPerspective(Math.toRadians(verticalFov.toDouble()).toFloat(), ratio,
                if (reverseZ) far else near, if (reverseZ) near else far, zeroToOne)
        }
    }

    data class Orthographic(
        val width: Float,
        val height: Float,
        override val near: Float = 0f,
        override val far: Float = 1024f,
    ) : CameraLens {
        init {
            require(width > 0f && width.isFinite() && height > 0f && height.isFinite())
            require(near.isFinite() && far.isFinite() && far > near)
        }

        override fun projection(aspect: Float, zeroToOne: Boolean, reverseZ: Boolean, out: Matrix4f): Matrix4f =
            out.setOrtho(-width / 2f, width / 2f, -height / 2f, height / 2f,
                if (reverseZ) far else near, if (reverseZ) near else far, zeroToOne)
    }
}
