package io.github.micheanl.rendermesh.world

import io.github.micheanl.rendermesh.PlacedModel
import io.github.micheanl.rendermesh.collision.Aabb
import io.github.micheanl.rendermesh.collision.SpatialIndex
import io.github.micheanl.rendermesh.collision.motion.MotionSolver
import io.github.micheanl.rendermesh.collision.rig.CollisionRig
import java.util.WeakHashMap
import kotlin.math.abs
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.ProjectileDeflection
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.level.CollisionGetter
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.BooleanOp
import net.minecraft.world.phys.shapes.Shapes
import net.minecraft.world.phys.shapes.VoxelShape
import org.joml.Vector3d

interface CollisionAccess {
    fun rendermeshCollisions(create: Boolean): ModelCollisions?
}

internal fun CollisionGetter.modelCollisions() =
    checkNotNull((this as? CollisionAccess)?.rendermeshCollisions(true)) { "RenderMesh collision mixins are unavailable" }

data class ModelImpact(
    val entity: Entity, val position: Vec3, val normal: Vec3, val incoming: Vec3, val projectile: Boolean,
)

fun interface ImpactListener {
    fun onImpact(impact: ModelImpact)
}

class ModelCollider internal constructor(
    private val owner: ModelCollisions,
    parts: List<Aabb>,
) : AutoCloseable {
    private var geometry = Geometry(parts)
    private val contacts = WeakHashMap<Entity, Int>()
    val bounds get() = geometry.bounds
    internal val pieces get() = geometry.pieces
    var isClosed = false
        private set
    var onImpact: ImpactListener? = null
    var restitution = 0.0
        set(value) {
            require(value in 0.0..1.0) { "Restitution must be between zero and one" }
            field = value
        }

    private class Geometry(parts: List<Aabb>) {
        val pieces = parts.map {
            require(it.width > 0 && it.height > 0 && it.depth > 0) { "Collision boxes require positive volume" }
            val shape = WorldCollisions.shape(it)
            require(!shape.isEmpty) { "Collision box is too thin for Minecraft" }
            Piece(it, shape)
        }
        val bounds = parts.reduceOrNull(Aabb::union) ?: throw IllegalArgumentException("At least one solid box is required")
    }

    internal class Piece(val box: Aabb, val shape: VoxelShape) {
        val wall = listOf(box)
    }

    fun update(bounds: Aabb) = update(listOf(bounds))

    fun update(rig: CollisionRig) = update(rig.solids())

    fun update(parts: List<Aabb>) {
        check(!isClosed) { "Collider is closed" }
        if (parts.size == pieces.size && parts.indices.all { parts[it] == pieces[it].box }) return
        val next = Geometry(parts)
        owner.update(this, next.bounds)
        geometry = next
    }

    internal fun notify(impact: ModelImpact) {
        val listener = onImpact ?: return
        val entity = impact.entity
        if (isClosed || entity.level().isClientSide) return
        if (!impact.projectile) {
            val previous = contacts.put(entity, entity.tickCount)
            if (previous != null && entity.tickCount - previous in 0..1) return
        }
        listener.onImpact(impact)
    }

    override fun close() {
        if (isClosed) return
        owner.remove(this)
        contacts.clear()
        onImpact = null
        isClosed = true
    }
}

internal fun CollisionRig.solids(): List<Aabb> {
    bounds
    return boxes.mapIndexedNotNull { i, box -> if (box.solid) this[i].bounds else null }
}

internal class Contact(val collider: ModelCollider, val face: Direction, val time: Double, val point: Vec3)

private class ProjectileContact(
    val contact: Contact, val incoming: Vec3, base: Vec3,
) : BlockHitResult(base, contact.face, BlockPos.containing(contact.point), false)

class ModelCollisions {
    private val index = SpatialIndex<ModelCollider>()
    private val solver by lazy(LazyThreadSafetyMode.NONE) { MotionSolver() }
    private val travel = Vector3d()

    fun add(parts: List<Aabb>): ModelCollider =
        ModelCollider(this, parts).also { update(it, it.bounds) }

    internal fun update(collider: ModelCollider, bounds: Aabb) = index.update(collider, bounds)
    internal fun remove(collider: ModelCollider) = index.remove(collider)

    private fun candidates(region: AABB): List<ModelCollider> {
        if (index.size == 0) return emptyList()
        val hits = ArrayList<ModelCollider>()
        index.collect(region.box().inflate(CONTACT_EPSILON), hits)
        return hits
    }

    internal fun shapes(region: AABB, ignored: ModelCollider? = null): List<VoxelShape> {
        val hits = candidates(region)
        if (hits.isEmpty()) return emptyList()
        val area = region.box().inflate(CONTACT_EPSILON)
        return buildList {
            for (collider in hits) if (collider !== ignored) {
                for (piece in collider.pieces) if (piece.box.overlaps(area)) add(piece.shape)
            }
        }
    }

    internal fun sweep(start: AABB, delta: Vec3, limit: Double = Double.POSITIVE_INFINITY): Contact? {
        if (!delta.isFinite || delta.lengthSqr() == 0.0 || limit <= 0.0) return null
        val walls = candidates(start.expandTowards(delta))
        if (walls.isEmpty()) return null
        val moving = start.box()
        travel.set(delta.x, delta.y, delta.z)
        var best = limit
        var result: Contact? = null
        for (wall in walls) for (piece in wall.pieces) {
            solver.move(moving, travel, piece.wall)
            val time = solver.firstImpact
            if (time >= best) continue
            val n = solver.normal
            val face = Direction.getApproximateNearest(n.x(), n.y(), n.z())
            val box = start.move(delta.scale(time))
            result = Contact(wall, face, time, piece.box.contactPoint(box, face))
            best = time
        }
        return result
    }

    internal fun contacts(start: AABB, requested: Vec3, resolved: Vec3): Collection<Contact> {
        if (requested == resolved) return emptyList()
        val hits = candidates(start.expandTowards(resolved))
        if (hits.isEmpty()) return emptyList()
        val contacts = linkedMapOf<ModelCollider, Contact>()
        var box = start
        for (axis in Direction.axisStepOrder(requested)) {
            val distance = resolved.get(axis)
            val intended = requested.get(axis)
            val moved = box.move(Vec3.ZERO.with(axis, distance))
            if (abs(distance) + CONTACT_EPSILON < abs(intended)) {
                val side = if (intended > 0) Direction.AxisDirection.NEGATIVE else Direction.AxisDirection.POSITIVE
                val face = Direction.fromAxisAndDirection(axis, side)
                for (wall in hits) {
                    if (wall in contacts) continue
                    val piece = wall.pieces.firstOrNull {
                        abs(it.shape.collide(axis, box, intended) - distance) <= CONTACT_EPSILON
                    } ?: continue
                    contacts[wall] = Contact(wall, face, distance / intended, piece.box.contactPoint(moved, face))
                }
            }
            box = moved
        }
        return contacts.values
    }

    companion object {
        private const val CONTACT_EPSILON = 1e-7

        private fun AABB.box() = Aabb(minX, minY, minZ, maxX, maxY, maxZ)

        private fun Aabb.contactPoint(body: AABB, face: Direction): Vec3 {
            val center = body.center
            val point = Vec3(center.x.coerceIn(minX, maxX), center.y.coerceIn(minY, maxY), center.z.coerceIn(minZ, maxZ))
            val axis = face.axis
            return point.with(axis, if (face.axisDirection == Direction.AxisDirection.POSITIVE) max(axis.ordinal) else min(axis.ordinal))
        }

        private fun find(level: CollisionGetter) = (level as? CollisionAccess)?.rendermeshCollisions(false)

        @JvmStatic
        fun attach(level: Level, placed: PlacedModel): ModelCollider {
            require(level.isClientSide) { "Register gameplay solids on the server thread separately" }
            return placed.bindCollision(register(level, placed.worldBounds()))
        }

        @JvmStatic
        fun register(level: Level, bounds: Aabb): ModelCollider = register(level, listOf(bounds))

        @JvmStatic
        fun register(level: Level, rig: CollisionRig): ModelCollider = register(level, rig.solids())

        @JvmStatic
        fun register(level: Level, parts: List<Aabb>): ModelCollider =
            level.modelCollisions().add(parts)

        @JvmStatic
        fun shapes(level: CollisionGetter, area: AABB, ignored: ModelCollider?): List<VoxelShape> =
            find(level)?.shapes(area, ignored).orEmpty()

        @JvmStatic
        fun append(entity: Entity, area: AABB, existing: List<VoxelShape>): List<VoxelShape> {
            val models = find(entity.level()) ?: return existing
            val extra = models.shapes(area)
            return if (extra.isEmpty()) existing else existing + extra
        }

        @JvmStatic
        @JvmName("appendPreMove")
        internal fun appendPreMove(level: CollisionGetter, area: AABB, existing: Iterable<VoxelShape>): Iterable<VoxelShape> {
            val extra = shapes(level, area, null)
            if (extra.isEmpty()) return existing
            val target = Shapes.create(area)
            val intersecting = extra.asSequence().filter { Shapes.joinIsNotEmpty(it, target, BooleanOp.AND) }
            return (existing.asSequence() + intersecting).asIterable()
        }

        @JvmStatic
        fun contact(entity: Entity, requested: Vec3, resolved: Vec3) {
            val models = find(entity.level()) ?: return
            for (hit in models.contacts(entity.boundingBox, requested, resolved)) {
                hit.collider.notify(ModelImpact(entity, hit.point, hit.face.unitVec3, requested, false))
            }
        }

        @JvmStatic
        fun trace(projectile: Projectile, vanilla: HitResult): HitResult {
            val models = find(projectile.level()) ?: return vanilla
            if (projectile.noPhysics || projectile.isRemoved) return vanilla
            val origin = projectile.position()
            val velocity = projectile.deltaMovement
            val limit = if (vanilla.type == HitResult.Type.MISS) Double.POSITIVE_INFINITY
                else vanilla.location.distanceTo(origin) / velocity.length()
            val hit = models.sweep(projectile.boundingBox, velocity, limit) ?: return vanilla
            return ProjectileContact(hit, velocity, origin.add(velocity.scale(hit.time)))
        }

        @JvmStatic
        fun impact(projectile: Projectile, result: HitResult): ProjectileDeflection? {
            if (result !is ProjectileContact) return null
            val hit = result.contact
            val normal = hit.face.unitVec3
            val speed = -result.incoming.dot(normal)
            val bounce = hit.collider.restitution
            hit.collider.notify(ModelImpact(projectile, hit.point, normal, result.incoming, true))
            if (projectile.isRemoved) return ProjectileDeflection.NONE
            projectile.setPos(result.location.add(normal.scale(CONTACT_EPSILON * 2)))
            if (speed * bounce > 0.01) {
                projectile.deltaMovement = ImpactEffects.reflectedVelocity(result.incoming, normal, bounce)
                projectile.needsSync = true
                projectile.syncVelocity = true
                return ProjectileDeflection.REVERSE
            }
            if (projectile is AbstractArrow) (projectile as ArrowAccess).rendermeshLand()
            else if (!projectile.level().isClientSide) projectile.discard()
            return ProjectileDeflection.NONE
        }
    }
}

fun PlacedModel.collideIn(level: Level): ModelCollider = ModelCollisions.attach(level, this)
