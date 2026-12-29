package example

import io.github.micheanl.rendermesh.world.ImpactEffects
import io.github.micheanl.rendermesh.world.SyncedModel
import io.github.micheanl.rendermesh.world.spawnModel
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3

fun spawnCart(level: ServerLevel, position: Vec3, resource: String, clip: String): SyncedModel =
    level.spawnModel(resource, position) {
        play(clip)
        solid()
        physics(mass = 3.0, rebound = 0.2, projectileMass = 0.1)
        onImpact { hit -> if (hit.projectile) ImpactEffects.sparks(hit) }
    }
