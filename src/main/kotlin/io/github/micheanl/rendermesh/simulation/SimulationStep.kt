package io.github.micheanl.rendermesh.simulation

import org.joml.Matrix4x3dc
import org.joml.Vector3d
import org.joml.Vector3dc

internal val CALM: Vector3dc = Vector3d()
internal val GRAVITY: Vector3dc = Vector3d(0.0, -9.81, 0.0)

internal fun requireRoot(root: Matrix4x3dc) {
    val determinant = root.determinant()
    require(root.isFinite && determinant.isFinite() && determinant != 0.0) { "Invalid root transform" }
}

internal fun requireStep(root: Matrix4x3dc, seconds: Double, gravity: Vector3dc, wind: Vector3dc = CALM) {
    requireRoot(root)
    require(seconds in 0.0..1.0) { "Simulation step must be between 0 and 1 second" }
    require(gravity.isFinite && wind.isFinite) { "Invalid gravity or wind" }
}
