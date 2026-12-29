package io.github.micheanl.rendermesh.minecraft

import io.github.micheanl.rendermesh.PlacedModel
import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.render.resource.GpuResources
import org.joml.Matrix4x3d
import net.minecraft.core.Direction
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.BooleanOp
import net.minecraft.world.phys.shapes.Shapes
import kotlin.math.abs

internal fun modelCollisionChecks() {
    serverPositionChecks()
    simultaneousContacts()
    placedBoundsChecks()
    val world = ModelCollisions()
    val other = ModelCollisions()
    val box = Aabb(1.0, 0.0, -1.0, 2.0, 2.0, 1.0)
    val body = AABB(-0.1, 0.5, -0.1, 0.1, 0.7, 0.1)
    val wall = world.add(listOf(box))
    val far = world.add(listOf(box.moved(3.0,0.0,0.0)))
    val travel = Vec3(24.0, 0.0, 0.0)
    check(world.shapes(body).isEmpty())
    check(other.shapes(body.expandTowards(travel)).isEmpty())
    val obstacles = world.shapes(body.expandTowards(travel))
    check(Shapes.collide(Direction.Axis.X, body, obstacles, 24.0) == 0.9)
    check(world.shapes(body.expandTowards(travel), wall).size == 1)
    val first = checkNotNull(world.sweep(body, travel))
    check(first.collider === wall && first.face == Direction.WEST)
    check(abs(first.time * travel.x - .9) < 1e-12)
    check(world.sweep(body, travel, first.time) == null)
    check(world.sweep(body, travel, 0.02) == null)
    val touching = body.move(0.9,0.0,0.0)
    check(world.sweep(touching, Vec3(-1.0,0.0,0.0)) == null)
    check(world.sweep(touching, Vec3(0.0,0.0,1.0)) == null)
    check(world.sweep(touching, travel)?.time == 0.0)
    check(world.contacts(body, travel, Vec3(0.9,0.0,0.0)).single().collider === wall)
    check(world.contacts(body, travel, Vec3(0.4,0.0,0.0)).isEmpty())
    check(world.contacts(body, travel, travel).isEmpty())
    wall.update(box.moved(80.0,0.0,0.0))
    check(world.sweep(body, travel)?.collider === far)
    check(runCatching { far.update(emptyList()) }.isFailure)
    check(world.sweep(body, travel)?.collider === far)
    far.close()
    far.close()
    check(world.sweep(body, travel) == null)
    check(runCatching { far.update(box) }.isFailure)
    wall.close()
    val slats = world.add(listOf(box.moved(0.0,2.0,0.0), box.moved(0.0,-2.0,0.0)))
    check(world.sweep(body, travel) == null)
    slats.close()
    for (d in Direction.values()) {
        val v = d.unitVec3
        val center = v.scale(1000.0)
        val obstacle = Aabb(center.x-.5, center.y-.5, center.z-.5, center.x+.5, center.y+.5, center.z+.5)
        world.add(listOf(obstacle)).use {
            val shot = AABB(-.125, -.125, -.125, .125, .125, .125)
            val hit = checkNotNull(world.sweep(shot, v.scale(2500.0)))
            check(hit.face == d.opposite && abs(hit.time * 2500 - 999.375) < 1e-10)
        }
    }
}

private fun placedBoundsChecks() {
    val model = RenderDSL.model {
        point(vertex(0f, 0f, 0f))
        point(vertex(2f, 1f, 1f))
    }
    val world = ModelCollisions()
    val owner = GpuResources()
    val placed = PlacedModel.bind(model, model.newState(), Matrix4x3d(), owner, owner)
    val collider = placed.bindCollision(world.add(listOf(placed.worldBounds())))
    placed.moveTo(7.0, 1.0, -2.0)
    check(collider.bounds == Aabb(7.0, 1.0, -2.0, 9.0, 2.0, -1.0))
    placed.transform.scale(2.0)
    placed.syncBounds()
    check(collider.bounds == placed.worldBounds())
    val extra = world.add(listOf(placed.worldBounds()))
    check(runCatching { placed.bindCollision(extra) }.isFailure && extra.isClosed)
    placed.close()
    check(collider.isClosed && world.shapes(AABB(0.0,0.0,-10.0,15.0,10.0,0.0)).isEmpty())
}

private fun simultaneousContacts() {
    val world = ModelCollisions()
    val floor = world.add(listOf(Aabb(-2.0, -1.0, -2.0, 2.0, 0.0, 2.0)))
    val face = Aabb(1.0, 0.0, 0.0, 2.0, 2.0, 0.5)
    val wall = world.add(listOf(face, face.moved(0.0, 0.0, 0.5)))
    val body = AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
    val wanted = Vec3(0.5, -0.08, 0.0)
    val obstacles = world.shapes(body.expandTowards(wanted))
    var resolved = Vec3.ZERO
    for (axis in Direction.axisStepOrder(wanted)) {
        val distance = Shapes.collide(axis, body.move(resolved), obstacles, wanted.get(axis))
        resolved = resolved.with(axis, distance)
    }
    check(resolved.lengthSqr() == 0.0)
    val hits = world.contacts(body, wanted, resolved)
    check(hits.map { it.collider } == listOf(floor, wall)) { "Standing on a model masked the wall impact" }
    check(hits.map { it.face } == listOf(Direction.UP, Direction.WEST))
}

private fun serverPositionChecks() {
    val level = Fixture()
    val wall = Aabb(1.0, 0.0, 0.0, 2.0, 2.0, 1.0)
    val block = Shapes.box(0.75, 0.1, 0.25, 0.8, 0.2, 0.75)
    val entity = Shapes.box(0.6, 0.3, 0.25, 0.7, 0.4, 0.75)
    val original = listOf(block, entity)
    val target = AABB(0.5, 0.0, 0.0, 1.1, 1.8, 1.0)
    check(ModelCollisions.appendPreMove(level, target, original) === original)
    level.space.add(listOf(wall)).use {
        var reads = 0
        val merged = ModelCollisions.appendPreMove(level, target, Iterable {
            reads++
            original.iterator()
        })
        check(reads == 0)
        val result = merged.toList()
        check(reads == 1 && result.size == 3 && result[0] === block && result[1] === entity)
        check(Shapes.equal(result[2], WorldCollisions.shape(wall)))
        check(original.size == 2)

        fun newlyBlocked(previous: AABB, proposed: AABB): Boolean {
            val old = Shapes.create(previous.deflate(1e-5))
            return ModelCollisions.appendPreMove(level, proposed.deflate(1e-5), emptyList())
                .any { shape -> !Shapes.joinIsNotEmpty(shape, old, BooleanOp.AND) }
        }
        for (width in listOf(0.6, 1.4)) {
            val from = AABB(1.0 - width, 0.0, 0.0, 1.0, 1.8, 1.0)
            val inside = from.move(0.1, 0.0, 0.0)
            check(newlyBlocked(from, inside))
            check(!newlyBlocked(inside, from))
            check(!newlyBlocked(inside, inside.move(-0.05, 0.0, 0.0)))
            check(!newlyBlocked(from, from.move(0.0, 0.0, 0.05)))
            check(ModelCollisions.appendPreMove(level, from, emptyList()).none())
        }
    }
    check(ModelCollisions.appendPreMove(level, target, original) === original)
}
