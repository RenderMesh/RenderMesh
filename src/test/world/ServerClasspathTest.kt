package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.bootstrap.WorldEntrypoint
import io.github.micheanl.rendermesh.bootstrap.resolveModelResource
import io.github.micheanl.rendermesh.world.sync.LevelModels
import io.github.micheanl.rendermesh.world.sync.modelId
import net.minecraft.world.phys.Vec3

internal fun serverClasspathChecks() {
    val loader = WorldEntrypoint::class.java.classLoader
    check(loader.getResource("net/minecraft/client/Minecraft.class") == null) { "Client classes would hide server linkage failures" }
    check(loader.getResource("net/minecraft/server/dedicated/DedicatedServer.class") != null)
    check(WorldEntrypoint::class.java.declaredMethods.any { it.name == "onInitialize" })
    check(WorldModels::class.java.declaredMethods.any { it.name == "spawn" })
    val id = modelId("test:models/world/table.off")
    check(resolveModelResource(id, "parts/../top.png").toString() == "test:models/world/top.png")
    check(resolveModelResource(id, "shared:models/leg.png").toString() == "shared:models/leg.png")
    check(runCatching { resolveModelResource(id, "../../../test.png") }.isFailure)
    check(runCatching { resolveModelResource(id, "..:outside.png") }.isFailure)
    val reader = RenderAPI()
    val models = LevelModels(Fixture()) { resource ->
        reader.load(resource.toString()) { name ->
            check(resolveModelResource(resource, name) == id)
            "OFF\n3 1 0\n0 0 0\n1 0 0\n0 1 0\n3 0 1 2\n".byteInputStream()
        }
    }
    models.use {
        val table = it.spawn(id.toString(), Vec3.ZERO).solid().physics()
        it.tick()
        check(table.snapshot().position.y < 0.0 && table.snapshot().boxes.single().depth > 0.0)
    }
}
