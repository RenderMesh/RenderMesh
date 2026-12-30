package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.storage.ModelArchive
import io.github.micheanl.rendermesh.world.storage.WorldData
import io.github.micheanl.rendermesh.world.sync.Audience
import io.github.micheanl.rendermesh.world.sync.LevelModels
import io.github.micheanl.rendermesh.world.sync.Replica
import net.minecraft.nbt.NbtOps
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes

internal fun persistenceChecks() {
    val key = "demo:station/gate"
    val resource = "demo:models/gate.glb"
    val original = LevelModels(Fixture()) { gateModel() }
    val actor = original.spawn(resource, Vec3(-100.5, 63.0, 5.0)) {
        persistent(key)
        play("Open", speed = 1.25f)
        scale(1.5)
        rotate(33f, 5f, -4f)
        solid(listOf(Aabb(-1.0, 0.0, 0.0, -.75, 2.0, 1.0), Aabb(.75, 0.0, 0.0, 1.0, 2.0, 1.0)))
        physics(2.2, 2.0, .4, .35, .125, .5)
        impulse(0.0, 3.0, 0.0)
        tint(0xaabbcc)
        castsShadow(false)
    }
    val temp = original.spawn(resource, Vec3.ZERO)
    check(temp.persistentId == null)
    check(runCatching { temp.persistent(key) }.isFailure)
    repeat(14) { original.tick() }
    val bytes = original.save()
    for (i in bytes.indices) {
        val damaged = bytes.clone()
        damaged[i] = (damaged[i].toInt() xor 42).toByte()
        check(runCatching { ModelArchive.decode(damaged) }.isFailure) { "Corrupted byte $i accepted" }
    }
    check(runCatching { ModelArchive.decode(bytes.copyOf(bytes.size - 1)) }.isFailure)
    LevelModels(Fixture()) { gateModel() }.use { next ->
        next.restore(bytes)
        val copy = checkNotNull(next.find(key))
        check(copy.id != actor.id && copy.persistentId == key && next.size == 1)
        check(copy.snapshot() == actor.snapshot().copy(id = copy.id, serverTick = 0))
        repeat(48) {
            original.tick()
            next.tick()
            val now = copy.snapshot()
            check(now == actor.snapshot().copy(id = copy.id, serverTick = now.serverTick))
        }
        copy.close()
        check(ModelArchive.decode(next.save()).isEmpty())
    }
    LevelModels(Fixture()) { error("Missing server model") }.use { parked ->
        parked.restore(bytes)
        check(parked.find(key) == null && key in parked.unresolved)
        check(parked.save().contentEquals(bytes))
        check(runCatching { parked.spawn(resource, Vec3.ZERO) { persistent(key) } }.isFailure)
    }
    original.close()
}

internal fun secondaryMotionRestartChecks() {
    val key = "demo:curtain"
    val wind = Vec3(2.0, 0.0, 1.0)
    val floor = Shapes.box(-5.0, -1.0, -5.0, 5.0, 0.0, 5.0)
    fun level() = LevelModels(Fixture(listOf(floor))) { curtain() }
    level().use { source ->
        val actor = source.spawn("demo:models/curtain.pmx", Vec3.ZERO) {
            persistent(key)
            play("Slide")
            animatedHitboxes()
            simulate(wind)
        }
        repeat(3) { source.tick() }
        actor.rigidImpulse(0, Vec3(.1, 1.0, .1), Vec3(.2, 1.2, .1))
        repeat(3) { source.tick() }
        level().use { restarted ->
            restarted.restore(source.save())
            val loaded = checkNotNull(restarted.find(key))
            repeat(26) {
                check(actor.record.deformation == loaded.record.deformation) { "Secondary motion diverged at step $it" }
                check(actor.snapshot().boxes == loaded.snapshot().boxes)
                source.tick()
                restarted.tick()
            }
        }
    }
}

internal fun savedDataChecks() {
    val bytes = ModelArchive.encode(emptyList())
    val saved = WorldData(bytes)
    val ops = NbtOps.INSTANCE
    val codec = WorldData.TYPE.codec()
    val nbt = codec.encodeStart(ops, saved).getOrThrow()
    val decoded = codec.parse(ops, nbt).getOrThrow()
    check(decoded.bytes.contentEquals(bytes))
    check(!decoded.isDirty)
    decoded.replace(bytes.clone())
    check(!decoded.isDirty)
    val level = LevelModels(Fixture()) { gateModel() }
    level.use {
        val gate = it.spawn("demo:model.glb", Vec3.ZERO).persistent()
        val id = checkNotNull(gate.persistentId)
        gate.persistent()
        check(it.find(id) === gate)
        decoded.replace(it.save())
        check(decoded.isDirty)
        gate.temporary()
        check(it.find(id) == null && gate.persistentId == null)
        check(it.save().contentEquals(bytes))
    }
}

internal fun behaviorRestartChecks() {
    val resource = "demo:models/gate.glb"
    val key = "demo:west_gate"
    val type = "demo:toggle"
    var installs = 0
    val data = WorldModels.registerBehavior(type) { door ->
        ++installs
        door.onInteract("latch") { it.model.play("Open", false) }
    }.use {
        LevelModels(Fixture()) { gateModel() }.use { source ->
            val handle = source.spawn(resource, Vec3(4.0, 5.0, 6.0)) {
                persistent(key)
                part("latch", Aabb(0.0, 0.0, 0.0, .25, .25, .25))
                behavior(type)
            }
            check(handle.snapshot().persistentId == key && installs == 1)
            source.save()
        }
    }
    LevelModels(Fixture()) { gateModel() }.use { loaded ->
        loaded.restore(data)
        check(loaded.unresolved == setOf(key) && loaded.size == 0)
        WorldModels.registerBehavior(type) { door ->
            ++installs
            door.onInteract("latch") { it.model.play("Open", false) }
        }.use {
            loaded.retry()
            loaded.retry()
            val actor = checkNotNull(loaded.find(key))
            check(installs == 2 && actor.handler("latch", ModelAction.USE) != null)
            check(actor.record.targets.zones.single().name == "latch")
            val dim = Identifier.parse("demo:world")
            val observer = Audience(dim, 1)
            val client = Replica(dim)
            check(client.accept(decode(encode(observer.frames(0, listOf(actor.record)).single()))))
            check(client.snapshot(actor.id)?.persistentId == key)
            actor.temporary()
            check(client.accept(decode(encode(observer.frames(1, listOf(actor.record)).single()))))
            check(client.snapshot(actor.id)?.persistentId == null)
        }
    }
}

internal fun faultRetentionChecks() {
    val shape = Shapes.block()
    val resource = "demo:models/box.glb"
    val key = "demo:broken_tick"
    val world = LevelModels(Fixture(List(WorldCollisions.MAX_BOXES + 1) { shape })) { gateModel() }
    val model = world.spawn(resource, Vec3.ZERO) {
        persistent(key)
        solid()
        physics()
    }
    var failed = 0
    world.tick { actor, _ ->
        check(actor === model)
        ++failed
    }
    check(failed == 1 && world.size == 0)
    check(key in world.unresolved) { "Removing a failed physical model would erase its save" }
    val bytes = world.save()
    world.close()
    LevelModels(Fixture()) { gateModel() }.use {
        it.restore(bytes)
        check(it.find(key)?.snapshot()?.physical == true)
    }
}
