package example

import io.github.micheanl.rendermesh.world.SyncedModel
import io.github.micheanl.rendermesh.world.WorldModels
import io.github.micheanl.rendermesh.world.persistentModel
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3

object GateExample {
    private const val TOGGLE = "demo:toggle_gate"

    fun initialize(): AutoCloseable = WorldModels.registerBehavior(TOGGLE) { gate ->
        gate.onInteract("panel") { event ->
            val model = event.model
            if (model.snapshot().clip == "Open") model.stop()
            else model.play("Open", loop = false)
        }
    }

    fun ensure(level: ServerLevel, key: String, at: Vec3): SyncedModel =
        level.persistentModel(key, "demo:models/gate.glb", at) {
            animatedHitboxes()
            behavior(TOGGLE)
        }
}
