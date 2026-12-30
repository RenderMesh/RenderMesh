package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.Shape
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import io.github.micheanl.rendermesh.collision.rig.Hitbox
import io.github.micheanl.rendermesh.simulation.ModelSimulation
import kotlin.math.abs
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.CollisionGetter
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.border.WorldBorder
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import org.joml.Matrix4x3d
import org.joml.Vector3d

private val stairs = Shapes.or(
    Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0),
    Shapes.box(0.0, 0.5, 0.5, 1.0, 1.0, 1.0),
)

fun main() {
    mixinLayoutChecks()
    serverClasspathChecks()
    replicationChecks()
    constantPoseAnimation()
    protocolChecks()
    deltaChecks()
    syncBudgetChecks()
    idleRevisionChecks()
    unavailableChunks()
    chunkLifecycleChecks()
    chunkEdgeChecks()
    secondarySweepChecks()
    persistenceChecks()
    secondaryMotionRestartChecks()
    savedDataChecks()
    behaviorRestartChecks()
    faultRetentionChecks()
    interactionChecks()
    authorityChecks()
    assetChecks()
    changedRigChecks()
    serverModelChecks()
    pausedReplicationChecks()
    compoundBodyChecks()
    deformationChecks()
    check(stairs.toAabbs().size == 2)
    val overLowStep = AABB(-0.75, 0.625, 0.125, -0.25, 0.875, 0.375)
    check(stairs.collide(Direction.Axis.X, overLowStep, 2.0) == 2.0)
    check(stairs.collide(Direction.Axis.X, overLowStep.move(0.0, 0.0, 0.5), 2.0) == 0.25)
    shapeChecks()
    levelChecks()
    movementChecks()
    sceneChecks()
    simulationChecks()
    movementHookChecks()
    physicsBodyChecks()
    impactEffectsChecks()
    modelCollisionChecks()
    projectileHookChecks()
    llamaSpitHookChecks()
    println("World collision checks passed")
}

private fun shapeChecks() {
    check(WorldCollisions.boxes(Shapes.empty()).isEmpty())
    check(WorldCollisions.shape(emptyList()).isEmpty)
    for (offset in listOf(-29_999_999.0, -16.75, -0.375, 0.0, 1.0, 29_999_998.5)) {
        val shape = stairs.move(offset, -60.5, -offset)
        val expected = shape.toAabbs().map { Aabb(it.minX, it.minY, it.minZ, it.maxX, it.maxY, it.maxZ) }
        val actual = WorldCollisions.boxes(shape)
        check(actual == expected)
        check(Shapes.equal(WorldCollisions.shape(actual), shape))
    }
    val flat = Aabb(1.0, 2.0, 3.0, 1.0, 4.0, 5.0)
    check(WorldCollisions.shape(listOf(flat)).isEmpty)
    check(runCatching { WorldCollisions.boxes(Shapes.INFINITY) }.exceptionOrNull() is IllegalArgumentException)
}

internal class Fixture(
    private val blocks: List<VoxelShape>? = emptyList(),
    private val entities: List<VoxelShape> = emptyList(),
) : CollisionGetter, CollisionAccess {
    val space = ModelCollisions()
    override fun rendermeshCollisions(create: Boolean) = space

    val chunks = mutableSetOf<Pair<Int, Int>>()
    val unloaded = mutableSetOf<Pair<Int, Int>>()
    var blockRequests = 0
    var entityRequests = 0

    override fun getBlockCollisions(entity: Entity?, area: AABB): Iterable<VoxelShape> {
        blockRequests++
        return blocks?.filter { !it.isEmpty && it.bounds().intersects(area) } ?: super.getBlockCollisions(entity, area)
    }

    override fun getEntityCollisions(entity: Entity?, area: AABB): List<VoxelShape> {
        entityRequests++
        return entities.filter { !it.isEmpty && it.bounds().intersects(area) }
    }

    override fun getChunkForCollisions(x: Int, z: Int): BlockGetter? {
        chunks.add(x to z)
        return if (blocks == null || x to z in unloaded) null else this
    }

    override fun getWorldBorder(): WorldBorder = error("Unexpected world border lookup")
    override fun getBlockState(pos: BlockPos): BlockState = error("Unexpected block lookup")
    override fun getBlockEntity(pos: BlockPos): BlockEntity? = error("Unexpected block entity lookup")
    override fun getFluidState(pos: BlockPos): FluidState = error("Unexpected fluid lookup")
    override fun getHeight() = 384
    override fun getMinY() = -64
}

private fun levelChecks() {
    val fixture = Fixture(listOf(stairs), listOf(Shapes.block().move(1.0, 0.0, 0.0)))
    val area = Aabb(-1.0, -1.0, -1.0, 3.0, 2.0, 2.0)
    check(WorldCollisions(fixture).boxes(area) == WorldCollisions.boxes(stairs))
    check(fixture.entityRequests == 0)
    val solids = WorldCollisions(fixture, includeEntities = true).boxes(area)
    check(solids.size == 3 && solids.last() == Aabb(1.0, 0.0, 0.0, 2.0, 1.0, 1.0))
    check(fixture.entityRequests == 1)
    val unavailable = Fixture(blocks = null)
    check(WorldCollisions(unavailable).boxes(Aabb(-16.25, -55.0, 15.5, -15.5, -54.0, 16.75)).isEmpty())
    check(unavailable.chunks == setOf(-2 to 0, -2 to 1, -1 to 0, -1 to 1))
    val clean = Fixture()
    val world = WorldCollisions(clean)
    invalid { world.boxes(Aabb(-1e10, 0.0, 0.0, -1e10 + 1.0, 2.0, 1.0)) }
    invalid { world.boxes(Aabb(-1000.0, 0.0, -1000.0, 1000.0, 80.0, 1000.0)) }
    check(clean.blockRequests == 0 && clean.entityRequests == 0)
    invalid { WorldCollisions.shape(List(WorldCollisions.MAX_SHAPE_PARTS + 1) { area }) }
    invalid { WorldCollisions(Fixture(List(WorldCollisions.MAX_BOXES + 1) { stairs })).boxes(area) }
}

internal fun invalid(checkInput: () -> Unit) {
    check(runCatching(checkInput).exceptionOrNull() is IllegalArgumentException)
}

private fun movementChecks() {
    val offsets = listOf(-17.25, 0.0, 15.875, 20_000_000.0)
    for (x in offsets) {
        val shapes = listOf(stairs.move(x, -62.0, 3.0))
        val world = WorldCollisions(Fixture(shapes))
        for (axis in Direction.Axis.entries) for (direction in listOf(-1.0, 1.0)) {
            for (u in listOf(0.125, 0.625)) for (v in listOf(0.125, 0.625)) {
                val start = if (direction > 0) -1.0 else 1.75
                val position = when (axis) {
                    Direction.Axis.X -> Vector3d(start, u, v)
                    Direction.Axis.Y -> Vector3d(u, start, v)
                    Direction.Axis.Z -> Vector3d(u, v, start)
                }.add(x, -62.0, 3.0)
                val body = Aabb(position.x, position.y, position.z, position.x + 0.25, position.y + 0.25, position.z + 0.25)
                val box = AABB(body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ)
                val travel = Vector3d().setComponent(axis.ordinal, direction * 3.0)
                val expected = Shapes.collide(axis, box, shapes, travel[axis.ordinal])
                val actual = world.move(body, travel)
                check(abs(actual[axis.ordinal] - expected) < 1e-8) { "$body $travel: $actual vs $expected" }
                check(world.solver.grounded == (axis == Direction.Axis.Y && direction < 0 && expected > -3.0))
            }
        }
    }
    val unit = Aabb(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)
    val wall = Shapes.block().move(2.0, 0.0, 0.0)
    val second = Shapes.block().move(-2.0, 0.0, 0.0)
    val moving = WorldCollisions(Fixture(listOf(wall, second)))
    val bounced = moving.move(unit, Vector3d(3.5, 0.0, 0.0), 1.0)
    check(abs(bounced.x() + 0.5) < 1e-9) { "Rebound missed the second wall: $bounced" }
    check(moving.solver.velocity.x() > 0.0)
    val contact = moving.move(unit, Vector3d(1.0, 0.0, 0.0))
    check(contact.x() == 1.0 && moving.solver.firstImpact == 1.0)
    val actors = Fixture(entities = listOf(wall))
    check(WorldCollisions(actors).move(unit, Vector3d(3.0, 0.0, 0.0)).x() == 3.0)
    check(WorldCollisions(actors, includeEntities = true).move(unit, Vector3d(3.0, 0.0, 0.0)).x() == 1.0)
    val clean = Fixture()
    val world = WorldCollisions(clean)
    invalid { world.move(unit, Vector3d(Double.NaN)) }
    invalid { world.move(unit, Vector3d(Double.POSITIVE_INFINITY)) }
    invalid { world.move(unit, Vector3d(), Double.NaN) }
    invalid { world.move(unit, Vector3d(), 1.1) }
    invalid { world.move(unit, Vector3d(1e6, 0.0, 0.0)) }
    check(clean.blockRequests == 0)
}

private fun sceneChecks() {
    val local = Aabb(-1.0, 0.0, 0.0, 2.0, 0.5, 1.0)
    val root = Matrix4x3d().translation(-20.0, 17.0, 3.0).rotateY(0.51).scale(-2.0, 3.0, 2.5)
    val corners = (0..7).map { mask ->
        root.transformPosition(Vector3d(
            if (mask and 1 == 0) local.minX else local.maxX,
            if (mask and 2 == 0) local.minY else local.maxY,
            if (mask and 4 == 0) local.minZ else local.maxZ,
        ))
    }
    val transformed = WorldCollisions.bounds(local, root)
    val expected = Aabb(corners.minOf { it.x }, corners.minOf { it.y }, corners.minOf { it.z },
        corners.maxOf { it.x }, corners.maxOf { it.y }, corners.maxOf { it.z })
    check(transformed == expected)
    check(WorldCollisions.boxes(WorldCollisions.shape(local, root)).single() == expected)
    invalid { WorldCollisions.bounds(local, Matrix4x3d().zero()) }
    invalid { WorldCollisions.bounds(local, Matrix4x3d().translation(Double.NaN, 0.0, 0.0)) }

    fun part(z: Double, solid: Boolean = true) = Hitbox("part-$z", Shape.Cuboid(0.25, 0.25, 0.25),
        Vector3d(0.0, 0.0, z), solid = solid)
    val rig = CollisionRig(listOf(part(-1.0), part(0.0, false), part(1.0)))
    check(runCatching { WorldCollisions.shape(rig) }.exceptionOrNull() is IllegalStateException)
    rig.place(Matrix4x3d().translation(-2.0, 0.0, 0.0))
    val shape = WorldCollisions.shape(rig)
    check(shape.toAabbs().size == 2)
    val travel = Vector3d(3.0, 0.0, 0.0)
    val post = Shapes.box(0.0, -0.375, -0.375, 1.0, 0.375, 0.375)
    val world = WorldCollisions(Fixture(listOf(post)))
    check(world.move(rig, travel).x() == 3.0)
    check(world.move(rig.bounds, travel).x() == 1.75)
    val shifted = Matrix4x3d().translation(-2.0, 0.0, -1.0)
    rig.place(shifted)
    check(world.move(rig, travel).x() == 1.75)
    val cube = Aabb(-0.25, -0.25, 0.75, 0.25, 0.25, 1.25)
    check(world.move(cube, shifted, travel).x() == 1.75)
    check(shifted.m30() == -2.0)
}

private fun simulationChecks() {
    val model = RenderDSL.model {
        val panel = part {
            val a = vertex(0.125f, 1.5f, 0.125f)
            val b = vertex(0.375f, 1.5f, 0.125f)
            val c = vertex(0.125f, 1.5f, 0.375f)
            triangle(a, b, c)
        }
        dynamics {
            body("ball") {
                position(0.75f, 1.5f, 0.75f)
                sphere(0.125f)
            }
            cloth("sheet", panel) { margin = 0.025f }
        }
    }
    model.use {
        check(WorldCollisions.bounds(it) == Aabb(0.125, 1.5, 0.125, 0.375, 1.5, 0.375))
        val root = Matrix4x3d().translation(15.0, -62.0, -16.0)
        val area = Aabb(14.0, -63.0, -17.0, 17.0, -59.0, -14.0)
        val fixture = Fixture(listOf(stairs.move(15.0, -62.0, -16.0)))
        val world = WorldCollisions(fixture)
        ModelSimulation(it).use { simulation ->
            invalid { world.update(simulation, root, Double.NaN, area) }
            check(fixture.blockRequests == 0)
            repeat(90) { world.update(simulation, root, 1.0 / 60.0, area) }
            val ball = checkNotNull(simulation.rigidBodies).position(0, Vector3d()).y + 62.0
            val sheet = checkNotNull(simulation.cloth).position(0, Vector3d()).y + 62.0
            check(abs(ball - 1.125) < 0.04) { "Ball at $ball" }
            check(abs(sheet - 0.525) < 0.04) { "Sheet at $sheet" }
            check(fixture.blockRequests == 90)
        }
    }
    check(runCatching { WorldCollisions.bounds(model) }.exceptionOrNull() is IllegalStateException)
}
