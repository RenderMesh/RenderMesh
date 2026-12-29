package example

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.minecraft.ImpactEffects
import io.github.micheanl.rendermesh.minecraft.ImpactListener
import io.github.micheanl.rendermesh.minecraft.ModelCollisions
import io.github.micheanl.rendermesh.minecraft.PhysicsBody
import io.github.micheanl.rendermesh.minecraft.WorldCollisions
import net.minecraft.server.level.ServerLevel
import org.joml.Vector3d

class CollisionExample(level: ServerLevel, x: Double, y: Double, z: Double) : AutoCloseable {
    private val local = Aabb(-0.5, 0.0, -0.5, 0.5, 1.0, 0.5)
    private val collider = ModelCollisions.register(level, local.moved(x, y, z))
    val body = PhysicsBody(WorldCollisions(level), local, mass = 3.0, handle = collider)

    init {
        body.position.set(x, y, z)
        body.friction = 0.6
        body.rebound = 0.2
        collider.onImpact = ImpactListener { impact ->
            if (impact.projectile) {
                body.impact(impact, projectileMass = 0.1)
                ImpactEffects.sparks(impact)
            }
        }
    }

    fun tick() {
        body.step(1.0 / 20.0)
    }

    fun push(x: Double, y: Double, z: Double) = body.impulse(Vector3d(x, y, z))

    override fun close() = collider.close()
}
