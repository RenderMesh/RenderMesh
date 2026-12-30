package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.motion.MotionSolver
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import io.github.micheanl.rendermesh.collision.rig.ModelHitboxes
import io.github.micheanl.rendermesh.simulation.CALM
import io.github.micheanl.rendermesh.simulation.GRAVITY
import io.github.micheanl.rendermesh.simulation.ModelSimulation
import io.github.micheanl.rendermesh.simulation.requireRoot
import io.github.micheanl.rendermesh.simulation.requireStep
import io.github.micheanl.rendermesh.world.sync.Terrain
import kotlin.math.floor
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.CollisionGetter
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.shapes.BooleanOp
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import org.joml.Matrix4x3dc
import org.joml.Vector3d
import org.joml.Vector3dc

class WorldCollisions @JvmOverloads constructor(
    private val level: CollisionGetter,
    private val entity: Entity? = null,
    private val includeEntities: Boolean = false,
    var ignored: ModelCollider? = null,
) {
    val solver = MotionSolver()

    @JvmOverloads
    fun move(bounds: Aabb, travel: Vector3dc, rebound: Double = 0.0): Vector3dc =
        Vector3d(solver.move(bounds, travel, obstacles(bounds, travel, rebound), rebound))

    @JvmOverloads
    fun move(local: Aabb, root: Matrix4x3dc, travel: Vector3dc, rebound: Double = 0.0): Vector3dc =
        move(bounds(local, root), travel, rebound)

    @JvmOverloads
    fun move(rig: CollisionRig, travel: Vector3dc, rebound: Double = 0.0): Vector3dc {
        val parts = rig.solids()
        val sweep = parts.reduceOrNull(Aabb::union)
        val obstacles = if (sweep == null) emptyList() else obstacles(sweep, travel, rebound)
        return Vector3d(solver.move(parts, travel, obstacles, rebound))
    }

    @JvmOverloads
    fun update(
        simulation: ModelSimulation,
        root: Matrix4x3dc,
        seconds: Double,
        area: Aabb,
        wind: Vector3dc = CALM,
        gravity: Vector3dc = GRAVITY,
    ) {
        check(!simulation.isClosed) { "Simulation is closed" }
        requireStep(root, seconds, gravity, wind)
        if (isLoaded(area)) simulation.update(root, seconds, boxes(area), wind, gravity)
    }

    private fun obstacles(bounds: Aabb, travel: Vector3dc, rebound: Double): List<Aabb> {
        require(travel.isFinite && rebound in 0.0..1.0) { "Invalid movement or rebound" }
        val forward = bounds.union(bounds.moved(travel))
        val sweep = if (rebound == 0.0) forward else forward.union(bounds.moved(-travel.x(), -travel.y(), -travel.z()))
        return query(sweep, 1e-6)
    }

    fun isLoaded(area: Aabb): Boolean = Terrain(area).loaded(level)

    fun boxes(area: Aabb): List<Aabb> = query(area, 0.0)

    private fun query(area: Aabb, margin: Double): List<Aabb> {
        val region = AABB(area.minX, area.minY, area.minZ, area.maxX, area.maxY, area.maxZ).inflate(margin)
        val cells = span(area.minX, area.maxX, margin) * span(area.minY, area.maxY, margin) * span(area.minZ, area.maxZ, margin)
        require(cells <= MAX_CELLS) { "Collision query exceeds $MAX_CELLS block cells" }
        return buildList {
            var count = 0
            fun collect(shapes: Iterable<VoxelShape>) {
                for (shape in shapes) {
                    require(++count <= MAX_BOXES) { "Too many collision shapes" }
                    appendShape(shape)
                }
            }
            collect(level.getBlockCollisions(entity, region))
            if (includeEntities) collect(level.getEntityCollisions(entity, region))
            collect(ModelCollisions.shapes(level, region, ignored))
        }
    }

    companion object {
        const val MAX_CELLS = 262_144
        const val MAX_BOXES = 16_384
        const val MAX_SHAPE_PARTS = 128

        @JvmStatic
        fun bounds(model: Model): Aabb {
            check(!model.isClosed) { "Model is closed" }
            require(model.mesh.vertexCount > 0) { "Model has no vertices" }
            return ModelHitboxes.measure(model).bounds
        }

        @JvmStatic
        fun bounds(local: Aabb, root: Matrix4x3dc): Aabb {
            requireRoot(root)
            val low = Vector3d()
            val high = Vector3d()
            root.transformAab(local.minX, local.minY, local.minZ, local.maxX, local.maxY, local.maxZ, low, high)
            return Aabb(low.x, low.y, low.z, high.x, high.y, high.z)
        }

        @JvmStatic
        fun shape(rig: CollisionRig): VoxelShape = shape(rig.solids())

        @JvmStatic
        fun shape(local: Aabb, root: Matrix4x3dc): VoxelShape = shape(bounds(local, root))

        @JvmStatic
        fun shape(box: Aabb): VoxelShape =
            Shapes.box(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ)

        private fun span(min: Double, max: Double, margin: Double): Double {
            require(min >= -Level.MAX_LEVEL_SIZE && max <= Level.MAX_LEVEL_SIZE) { "Outside Minecraft coordinates" }
            return floor(max + margin + 1e-7) - floor(min - margin - 1e-7) + 3.0
        }

        @JvmStatic
        fun boxes(shape: VoxelShape): List<Aabb> = buildList { appendShape(shape) }

        private fun MutableList<Aabb>.appendShape(shape: VoxelShape) {
            shape.forAllBoxes { x0, y0, z0, x1, y1, z1 ->
                require(size < MAX_BOXES) { "Too many collision boxes" }
                add(Aabb(x0, y0, z0, x1, y1, z1))
            }
        }

        @JvmStatic
        fun shape(parts: List<Aabb>): VoxelShape {
            require(parts.size <= MAX_SHAPE_PARTS) { "Too many parts for a voxel shape" }
            if (parts.isEmpty()) return Shapes.empty()
            fun merge(start: Int, end: Int): VoxelShape {
                if (end == start + 1) return shape(parts[start])
                val middle = (start + end) / 2
                return Shapes.joinUnoptimized(merge(start, middle), merge(middle, end), BooleanOp.OR)
            }
            return merge(0, parts.size)
        }
    }
}
