package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.world.interaction.ModelRequest
import io.github.micheanl.rendermesh.world.sync.Audience
import io.github.micheanl.rendermesh.world.sync.LevelModels
import io.github.micheanl.rendermesh.world.sync.Replica
import kotlin.math.abs
import net.minecraft.resources.Identifier
import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3

internal fun interactionChecks() {
    val body = Aabb(-1.0, -1.0, -.15, 1.0, 1.0, .15)
    val latch = Aabb(.2, -.2, -.25, .6, .2, 0.0)
    val direction = Vec3(0.0, 0.0, 1.0)
    val origin = Vec3(.4, 65.0, 0.0)
    val dimension = Identifier.parse("demo:gates")
    val view = ChunkTrackingView.of(ChunkPos(0, 0), 5)
    val observer = Audience(dimension, 1)
    val remote = Replica(dimension)
    val fixture = Fixture()
    LevelModels(fixture) { gateModel() }.use { world ->
        val door = world.spawn("demo:gate.glb", Vec3(0.0, 65.0, 3.0)) {
            solid(body)
            part("latch", latch)
            onInteract("latch") { error("No client callbacks") }
            onAttack { error("No client callbacks") }
        }
        fun pick(action: ModelAction, reach: Double = 4.0, start: Vec3 = origin): ModelTarget? {
            for (frame in observer.frames(world, view)) check(remote.accept(decode(encode(frame))))
            world.finishDelivery()
            val local = world.targets.cast(start, direction, reach, action)
            check(local == remote.targets.cast(start, direction, reach, action))
            return local
        }
        val hit = checkNotNull(pick(ModelAction.USE))
        check(hit.id == door.id && hit.part == "latch" && hit.normal.z == -1.0)
        check(hit.point == Vec3(.4, 65.0, 2.75))
        check(hit.bounds == latch.moved(0.0, 65.0, 3.0))
        check(pick(ModelAction.ATTACK)?.bounds == body.moved(0.0, 65.0, 3.0))
        check(pick(ModelAction.USE, 2.749) == null)
        check(pick(ModelAction.USE, 2.75) == hit)
        check(pick(ModelAction.USE, start = origin.add(.25, 0.0, 0.0)) == null)
        check(pick(ModelAction.ATTACK)?.part == null && pick(ModelAction.ATTACK)?.id == door.id)
        check(pick(ModelAction.PICK) == null)
        val wall = world.spawn("demo:wall.glb", Vec3(0.0, 65.0, 1.0)).solid(body)
        check(pick(ModelAction.USE) == null)
        wall.close()
        door.visible(false)
        check(pick(ModelAction.USE) == null)
        door.visible(true).rotate(180f)
        check(pick(ModelAction.USE) == null)
        door.close()
        val animated = world.spawn("demo:gate.glb", Vec3(0.0, 65.0, 3.0)) {
            play("Open")
            onPick("panel") { error("No client callbacks") }
        }
        val eye = Vec3(0.0, 65.5, 0.0)
        check(pick(ModelAction.PICK, start = eye)?.part == "panel")
        repeat(20) { world.tick() }
        check(pick(ModelAction.PICK, start = eye) == null)
        val moved = checkNotNull(pick(ModelAction.PICK, start = eye.add(1.0, 0.0, 0.0)))
        check(moved.id == animated.id && abs(moved.distance - 2.75) < 1e-7)
        animated.close()
        check(pick(ModelAction.PICK, start = eye) == null)
        fixture.unloaded.add(16 to 0)
        val remoteRoot = world.spawn("demo:bridge.glb", Vec3(256.0, 65.0, 3.0)) {
            part("button", latch.moved(-256.0, 0.0, 0.0))
            onInteract("button") { }
        }
        check(pick(ModelAction.USE)?.id == remoteRoot.id) { "Client missed the nearby button of a distant model" }
        remoteRoot.close()
        check(pick(ModelAction.USE) == null)
    }
}

internal fun authorityChecks() {
    val level = LevelModels(Fixture()) { error("No mesh") }
    val viewer = Audience(Identifier.parse("demo:requests"), 18L)
    val view = ChunkTrackingView.of(ChunkPos(0, 0), 4)
    val shape = Aabb(-.25, -.25, -.25, .25, .25, .25)
    val actor = level.spawn("demo:wall.glb", Vec3(0.0, 1.0, 1.0)).solid(shape).onInteract { }
    val request = ModelRequest(18, 1, actor.id, ModelAction.USE, "")
    val target = checkNotNull(level.targets.cast(Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0), 2.0, ModelAction.USE))
    var checks = 0
    fun verify(seq: Long, tick: Long, hit: ModelTarget? = target, part: String = "", epoch: Long = 18L) =
        viewer.authorize(request.copy(sequence = seq, part = part, epoch = epoch), tick) {
            ++checks
            hit
        }
    check(verify(1, 1) == null && checks == 0)
    viewer.frames(level, view)
    check(verify(2, 2, epoch = 17) == null && checks == 0)
    check(verify(3, 3, hit = null) == null && checks == 1)
    check(verify(3, 6) == null && checks == 1)
    check(verify(4, 8, part = "unrelated") == null)
    check(verify(5, 14, target.copy(id = actor.id + 1)) == null)
    check(verify(6, 24) == target)
    val count = checks
    repeat(90) { check(verify(7L + it, 24) == null) }
    check(checks == count)
    check(verify(97, 25) == null)
    check(verify(98, 28) == target)
    level.finishDelivery()
    actor.close()
    viewer.frames(level, view)
    check(verify(99, 35) == null)
    level.close()
}
