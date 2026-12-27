package io.github.micheanl.rendermesh.preview.physics

import io.github.micheanl.rendermesh.preview.viewport.SurfaceInstance
import io.github.micheanl.rendermesh.preview.viewport.SurfaceQuery
import io.github.micheanl.rendermesh.preview.viewport.TriangleConsumer
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import org.joml.Matrix4x3d
import org.joml.Vector3d

object WorldContacts {
    private class Snapshot(
        val level: Level, val server: MinecraftServer, val player: UUID, val bodies: List<SurfaceInstance>,
    ) {
        fun applies(world: Level) = !server.isPublished &&
            (world === level || world.server === server && level.dimension() == world.dimension())
    }

    private val queries = ThreadLocal.withInitial(::SurfaceQuery)
    private val cutters = ThreadLocal.withInitial(::ShapeCutter)
    @Volatile private var current: Snapshot? = null

    internal fun publish(level: Level, server: MinecraftServer?, player: UUID?, bodies: List<SurfaceInstance>) {
        current = if (server == null || player == null || bodies.isEmpty()) null else Snapshot(level, server, player, bodies)
    }

    internal fun clear() {
        current = null
    }

    @JvmStatic
    fun append(entity: Entity?, level: Level, area: AABB, vanilla: List<VoxelShape>): List<VoxelShape> {
        val active = current ?: return vanilla
        if (entity !is Player || entity.noPhysics || entity.uuid != active.player || !active.applies(level)) return vanilla
        return collect(active, area, vanilla)
    }

    private fun collect(active: Snapshot, area: AABB, vanilla: List<VoxelShape>): List<VoxelShape> {
        val cutter = cutters.get()
        val query = queries.get()
        cutter.begin(area)
        for (body in active.bodies) {
            if (!body.near(area.minX, area.minY, area.minZ, area.maxX, area.maxY, area.maxZ)) continue
            body.inverse.transformAab(area.minX, area.minY, area.minZ, area.maxX, area.maxY, area.maxZ, query.min, query.max)
            cutter.transform.set(body.pose)
            body.tree.visit(query, cutter)
        }
        return cutter.finish(vanilla)
    }

    @JvmStatic
    fun trace(level: Level, ray: ClipContext, vanilla: BlockHitResult): BlockHitResult {
        val active = current ?: return vanilla
        if (!active.applies(level)) return vanilla
        val origin = ray.from
        val direction = ray.to.subtract(origin)
        val start = Vector3d(origin.x, origin.y, origin.z)
        val step = Vector3d(direction.x, direction.y, direction.z)
        val length = step.lengthSquared()
        if (length < 1e-15) return vanilla
        var limit = min(1.0, kotlin.math.sqrt(origin.distanceToSqr(vanilla.location) / length))
        val query = queries.get()
        var result = vanilla
        for (body in active.bodies) {
            val t = body.ray(start, step, limit, query)
            if (t >= limit) continue
            limit = t
            val normal = query.normal
            val face = Direction.getApproximateNearest(normal.x, normal.y, normal.z)
            val point = Vec3(start.x + step.x * t, start.y + step.y * t, start.z + step.z * t)
            result = BlockHitResult(point, face, BlockPos.containing(point), false)
        }
        return result
    }

    @JvmStatic
    fun supports(arrow: AbstractArrow): Boolean {
        val active = current ?: return false
        if (!active.applies(arrow.level())) return false
        val p = arrow.position()
        return collect(active, AABB(p, p).inflate(0.068), emptyList()).isNotEmpty()
    }
}

private class ShapeCutter : TriangleConsumer {
    val transform = Matrix4x3d()
    private val start = DoubleArray(3)
    private val end = DoubleArray(3)
    private val low = DoubleArray(3)
    private val high = DoubleArray(3)
    private val first = DoubleArray(36)
    private val second = DoubleArray(36)
    private val clipped = DoubleArray(36)
    private val normal = Vector3d()
    private val edge = Vector3d()
    private var output: ArrayList<VoxelShape>? = null

    fun begin(area: AABB) {
        output = null
        start[0] = area.minX - PAD
        start[1] = area.minY - PAD
        start[2] = area.minZ - PAD
        end[0] = area.maxX + PAD
        end[1] = area.maxY + PAD
        end[2] = area.maxZ + PAD
    }

    fun finish(vanilla: List<VoxelShape>): List<VoxelShape> {
        val extras = output ?: return vanilla
        output = null
        if (vanilla.isNotEmpty()) extras.addAll(0, vanilla)
        return extras
    }

    override fun accept(a: Vector3d, b: Vector3d, c: Vector3d) {
        transform.transformPosition(a)
        transform.transformPosition(b)
        transform.transformPosition(c)
        b.sub(a, edge).cross(c.sub(a, normal), normal)
        if (normal.lengthSquared() < 1e-24) return
        for (axis in 0..2) {
            val p0 = a[axis]
            val p1 = b[axis]
            val p2 = c[axis]
            if (max(p0, max(p1, p2)) < start[axis] || min(p0, min(p1, p2)) > end[axis]) return
            first[axis] = p0
            first[3 + axis] = p1
            first[6 + axis] = p2
        }
        var size = 9
        for (axis in 0..2) {
            size = clip(first, second, size, axis, start[axis], true)
            if (size == 0) return
            size = clip(second, first, size, axis, end[axis], false)
            if (size == 0) return
        }
        bounds(first, size)
        val face = normal.maxComponent()
        val u = (face + 1) % 3
        val v = (face + 2) % 3
        val wide = if (high[u] - low[u] >= high[v] - low[v]) u else v
        val span = high[wide] - low[wide]
        val divisions = if (high[face] - low[face] < 0.02) 1 else ceil(span * 5.0).toInt().coerceIn(1, 24)
        if (divisions == 1) {
            emit()
            return
        }
        val from = low[wide]
        val width = span / divisions
        for (n in 0 until divisions) {
            val cut = clip(first, second, size, wide, from + width * n, true)
            if (cut == 0) continue
            val count = clip(second, clipped, cut, wide, from + width * (n + 1), false)
            if (count > 0) {
                bounds(clipped, count)
                emit()
            }
        }
    }

    private fun bounds(points: DoubleArray, size: Int) {
        for (axis in 0..2) {
            var lo = points[axis]
            var hi = lo
            var i = axis + 3
            while (i < size) {
                lo = min(lo, points[i])
                hi = max(hi, points[i])
                i += 3
            }
            low[axis] = lo
            high[axis] = hi
        }
    }

    private fun emit() {
        for (axis in 0..2) {
            if (high[axis] - low[axis] < 0.0002) {
                if (axis != 1) high[axis] += 0.0001
                low[axis] -= 0.0002
            }
        }
        val list = output ?: ArrayList<VoxelShape>().also { output = it }
        list.add(Shapes.box(low[0], low[1], low[2], high[0], high[1], high[2]))
    }

    private fun clip(from: DoubleArray, to: DoubleArray, size: Int, axis: Int, bound: Double, keepAbove: Boolean): Int {
        var previous = size - 3
        var inside = if (keepAbove) from[previous + axis] >= bound else from[previous + axis] <= bound
        var written = 0
        for (i in 0 until size step 3) {
            val next = if (keepAbove) from[i + axis] >= bound else from[i + axis] <= bound
            if (inside != next) {
                val f = (bound - from[previous + axis]) / (from[i + axis] - from[previous + axis])
                for (j in 0..2) to[written++] = from[previous + j] + (from[i + j] - from[previous + j]) * f
            }
            if (next) {
                for (j in 0..2) to[written++] = from[i + j]
            }
            previous = i
            inside = next
        }
        return written
    }

    private companion object {
        const val PAD = 0.00001
    }
}
