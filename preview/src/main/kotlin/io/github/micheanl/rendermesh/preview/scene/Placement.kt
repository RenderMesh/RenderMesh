package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.material.Rgba8
import io.github.micheanl.rendermesh.preview.material.MaterialGraphs
import io.github.micheanl.rendermesh.preview.physics.SimulationSettings
import io.github.micheanl.rendermesh.preview.playback.BonePose
import io.github.micheanl.rendermesh.preview.playback.Motion
import io.github.micheanl.rendermesh.preview.ui.tr
import kotlin.math.floor
import kotlinx.serialization.Serializable
import org.joml.Matrix4x3d
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.Vector3f

internal enum class Category(private val textKey: String) {
    WORLD("placement.world"), BLOCK("placement.block"), ITEM("placement.item"), DEBUG("placement.debug");
    val title get() = tr(textKey)
}

internal enum class Tool {
    MOVE, ROTATE, SCALE;
    val title get() = tr("tool." + name.lowercase())
}

internal enum class Channel(private val textKey: String) {
    OCCLUSION("placement.occlusion"), SPECULAR("placement.specular"), CLEARCOAT("placement.clearcoat"), SHEEN("placement.sheen"),
    ANISOTROPY("placement.anisotropy"), IRIDESCENCE("placement.iridescence"), VOLUME("placement.volume"), DISPERSION("placement.dispersion"),
    TOON("placement.toon"), ALBEDO("placement.albedo"), BENT_NORMAL("placement.bent_normal"),
    RETROREFLECTION("placement.retroreflection"), SCATTER("placement.scatter");
    val label get() = tr(textKey)
}

internal enum class Panel(private val textKey: String) {
    BASE("placement.object"), DISPLAY("placement.material"), COLLISION("placement.physics"), RENDER("placement.render"), DATA("placement.model_data");
    val title get() = tr(textKey)
}

@Serializable
internal data class Appearance(
    val model: String = "",
    val texture: String = "",
    val glow: String = "",
    val variant: String? = null,
    val unlit: Boolean = false,
    val pbr: Boolean = true,
    val normals: Boolean = true,
    val emission: Boolean = true,
    val transmission: Boolean = true,
    val diffuseTransmission: Boolean = true,
    val disabled: Int = 0,
) {
    fun variantIndex(names: List<String>) = variant?.let(names::indexOf) ?: -1

    fun sameModel(other: Appearance?) = other != null && model == other.model && variant == other.variant

    operator fun get(channel: Channel) = disabled and (1 shl channel.ordinal) == 0

    fun toggle(channel: Channel) = copy(disabled = disabled xor (1 shl channel.ordinal))
}

@Serializable
internal data class PlacementOrigin(val x: Double, val y: Double, val z: Double) {
    init {
        require(x.isFinite() && y.isFinite() && z.isFinite())
    }

    operator fun get(axis: Int) = when (axis) {
        0 -> x
        1 -> y
        2 -> z
        else -> 0.0
    }
}

@Serializable
internal data class Placement(
    val id: Long = 0,
    var name: String = "object",
    val category: Category = Category.WORLD,
    var look: Appearance = Appearance(),
    var materials: MaterialGraphs = MaterialGraphs(),
    val origin: DoubleArray = DoubleArray(3),
    val values: DoubleArray = defaults(),
    var simulation: SimulationSettings = SimulationSettings(),
    var motion: Motion = Motion(),
    var collision: Boolean = true,
    var shadows: Boolean = true,
    var animation: Int = -1,
    var speed: Double = 1.0,
    var expression: Int = -1,
    var morph: Int = -1,
    var weight: Float = 1f,
    var target: String = "",
    var anchor: Long? = null,
    var enabled: Boolean = true,
    var group: String = "",
    var bones: Map<Int, BonePose> = emptyMap(),
    val placementOrigin: PlacementOrigin? = null,
    var tint: Int = 0xffffff,
    var tintStrength: Int = 100,
) {
    val tintArgb: Int get() {
        if (tintStrength == 0 || tint == 0xffffff) return -1
        if (tintStrength == 100) return tint or 0xff000000.toInt()
        fun channel(shift: Int): Int {
            val target = tint shr shift and 255
            return ((255 * (100 - tintStrength) + target * tintStrength + 50) / 100) shl shift
        }
        return 0xff000000.toInt() or channel(16) or channel(8) or channel(0)
    }

    fun writeTint(target: Vector3f) = Rgba8.fromArgb(tintArgb).write(target)

    val physicsScale get() = maxOf(values[3], values[4], values[5])
    val x get() = origin[0] + values[0]
    val y get() = origin[1] + values[1]
    val z get() = origin[2] + values[2]

    fun withPlacementOrigin() = if (category == Category.ITEM) this else copy(placementOrigin = PlacementOrigin(x, y, z))
    fun offsetBase(axis: Int) = if (category == Category.ITEM) 0.0 else placementOrigin?.get(axis) ?: 0.0

    fun copyForEdit(id: Long = this.id) = copy(id = id, values = values.clone(), origin = origin.clone())

    fun moveTo(x: Double, y: Double, z: Double) {
        origin[0] = x
        origin[1] = y
        origin[2] = z
        values.fill(0.0, 0, 3)
        rebase()
    }

    fun rebase() {
        if (category == Category.ITEM) return
        for (i in 0..2) {
            val world = origin[i] + values[i]
            origin[i] = floor(world)
            values[i] = world - origin[i]
        }
    }

    fun reset() = defaults().copyInto(values)

    fun distance2(eye: Vector3dc) = eye.distanceSquared(x, y, z)

    fun pose(out: Matrix4x3d): Matrix4x3d = out.translation(x, y, z)
        .rotateYXZ(Math.toRadians(values[7]), Math.toRadians(values[6]), Math.toRadians(values[8]))
        .scale(values[3], values[4], values[5])

    fun position(out: Vector3d): Vector3d = out.set(x, y, z)

    fun set(index: Int, value: Double) {
        require(value.isFinite())
        values[index] = when (index) {
            in 0..2 -> value.coerceIn(-30_000_000.0, 30_000_000.0)
            in 3..5 -> value.coerceIn(0.001, 1_000_000.0)
            in 6..8 -> ((value % 360.0) + 360.0) % 360.0
            else -> value.coerceIn(0.0, 1_000_000.0)
        }
    }

    fun validate() {
        simulation.validate()
        motion.validate()
        require(id > 0 && origin.size == 3 && values.size == 10)
        require(tint in 0..0xffffff && tintStrength in 0..100)
        require(origin.all { it.isFinite() } && speed.isFinite() && weight.isFinite())
        weight = weight.coerceIn(0f, 1f)
        speed = speed.coerceIn(-64.0, 64.0)
        for (i in values.indices) set(i, values[i])
        require(name.length <= 512 && look.model.length <= 4096)
        require(group.length <= 512 && group.none { it.isISOControl() })
        require(group.isEmpty() || group.split('/').all { it.isNotBlank() && it != "." && it != ".." })
        require(bones.keys.all { it in 0..65535 })
    }

    companion object {
        private fun defaults() = doubleArrayOf(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0)
    }
}
