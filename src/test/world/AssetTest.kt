package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.sync.*
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3

internal fun assetChecks() {
    val id = modelId("demo:models/panel.obj")
    val material = modelId("demo:models/surface.mtl")
    val source = "mtllib surface.mtl\nv 0 0 0\nv 1 0 0\nv 0 1 0\nusemtl red\nf 1 2 3\n"
    val files = mutableMapOf(id to source, material to "newmtl red\nKd 1 0 0\n")
    fun catalog() = ModelResources(RenderAPI()) { name -> files[name]?.byteInputStream() }
    fun fingerprint(): String {
        val assets = catalog()
        assets.load(id).close()
        return checkNotNull(assets.fingerprint(id))
    }
    val expected = fingerprint()
    check(expected.length == 64 && expected == fingerprint())
    files[material] = "newmtl red\nKd 0 1 0\n"
    val changed = fingerprint()
    check(changed != expected) { "Sibling resource change went unnoticed" }
    val actor = ModelRecord(1L, id, Placement(Vec3.ZERO), identity = Identity("demo:test", expected))
    val dim = Identifier.parse("test:stage")
    val observer = Audience(dim, 1L)
    val client = Replica(dim)
    check(client.accept(decode(encode(observer.frames(1L, listOf(actor)).single()))))
    check(client.snapshot(1L)!!.resourceHash == expected)
    check(runCatching { actor.requireResource(changed) }.exceptionOrNull() is ModelResourceMismatch)
    actor.requireResource(expected)
    files.remove(id)
    check(runCatching { catalog().load(id) }.exceptionOrNull() is MissingModelResource)
    files[id] = source.replace("v 1", "v 2")
    check(fingerprint() != changed)
    val fallback = actor.copy(collision = Solidity(listOf(
        Aabb(1.0, 0.0, 0.0, 2.0, 1.0, 1.0)), 0.0),
        placement = Placement(Vec3(5.0, 7.0, 3.0)))
    check(fallback.proxyBoxes() == fallback.snapshot(1).boxes)
    io.github.micheanl.rendermesh.world.client.markerMesh().use { proxy ->
        check(WorldCollisions.bounds(proxy) == Aabb(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
        check(proxy.mesh.triangleCount == 48 && proxy.parts.all { it.material.unlit })
    }
}

internal fun changedRigChecks() {
    val id = modelId("demo:curtain.obj")
    val key = "demo:stage_left"
    var width = 1
    val catalog = ModelResources(RenderAPI()) {
        "v 0 0 0\nv $width 0 0\nv 0 1 0\nf 1 2 3\n".byteInputStream()
    }
    fun world() = LevelModels(Fixture(), catalog) {
        catalog.load(id).close()
        curtain()
    }
    val archive = world().use { source ->
        source.spawn(id.toString(), Vec3.ZERO).persistent(key).simulate()
        repeat(3) { source.tick() }
        source.save()
    }
    width = 2
    world().use { changed ->
        changed.restore(archive)
        check(changed.find(key) == null && key in changed.unresolved) { "Restored motion against a different asset" }
        check(changed.save().contentEquals(archive))
        width = 1
        changed.retry()
        check(changed.find(key)?.snapshot()?.simulated == true)
        check(changed.unresolved.isEmpty())
    }
}
