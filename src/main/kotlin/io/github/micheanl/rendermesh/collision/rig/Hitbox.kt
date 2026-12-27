package io.github.micheanl.rendermesh.collision.rig

import io.github.micheanl.rendermesh.collision.Shape
import org.joml.Quaterniond
import org.joml.Quaterniondc
import org.joml.Vector3d
import org.joml.Vector3dc

class Hitbox(
    val id: String,
    val shape: Shape,
    center: Vector3dc,
    val joint: Int = -1,
    rotation: Quaterniondc = Quaterniond(),
    val solid: Boolean = true,
    val clickable: Boolean = true,
    val damageScale: Double = 1.0,
) {
    val center: Vector3dc = Vector3d(center)
    val rotation: Quaterniondc = Quaterniond(rotation).normalize()

    init {
        require(id.isNotBlank() && joint >= -1 && center.isFinite && this.rotation.isFinite)
        require(damageScale.isFinite() && damageScale >= 0.0)
    }
}
