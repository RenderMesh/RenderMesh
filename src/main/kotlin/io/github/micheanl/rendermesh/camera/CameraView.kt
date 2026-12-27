package io.github.micheanl.rendermesh.camera

import io.github.micheanl.rendermesh.Angle
import io.github.micheanl.rendermesh.Angle.Companion.degrees
import io.github.micheanl.rendermesh.ModelCamera
import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.animation.Pose
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Matrix4x3dc
import org.joml.Quaternionfc
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.Vector3f
import org.joml.Vector4f

@OptIn(ExperimentalContracts::class)
inline fun camera(
    width: Int, height: Int, zeroToOne: Boolean = true, reverseZ: Boolean = true, configure: CameraView.() -> Unit,
): CameraView {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    return CameraView(width, height, zeroToOne, reverseZ).apply(configure)
}

@ModelDsl
class CameraView @JvmOverloads constructor(
    width: Int, height: Int, zeroToOne: Boolean = true, reverseZ: Boolean = true,
) {
    private var sourceLens: CameraLens? = null
    private val combined = Matrix4f()
    private val inverse = Matrix4f()
    private val point = Vector4f()
    private val eye = Vector3d()
    private val forward = Vector3d()
    private val up = Vector3d()
    private var dirty = true
    private var inverseDirty = true
    var width = width
        private set
    var height = height
        private set
    var zeroToOne = zeroToOne
        private set
    var reverseZ = reverseZ
        private set
    val position: Vector3dc
        field = Vector3d()
    val viewRotation: Matrix4fc
        field = Matrix4f()
    val projection: Matrix4fc
        field = Matrix4f()
    val projectionView: Matrix4fc
        get() {
            if (dirty) {
                combined.set(projection).mul(viewRotation)
                inverseDirty = true
                dirty = false
            }
            return combined
        }

    init {
        require(width > 0 && height > 0)
        projection(DEFAULT)
    }

    fun set(
        x: Double, y: Double, z: Double, rotation: Matrix4fc, projection: Matrix4fc,
        width: Int, height: Int, zeroToOne: Boolean, reverseZ: Boolean,
    ): CameraView {
        require(width > 0 && height > 0 && rotation.isFinite && projection.isFinite)
        position(x, y, z)
        viewRotation.set(rotation)
        this.projection.set(projection)
        sourceLens = null
        this.width = width
        this.height = height
        this.zeroToOne = zeroToOne
        this.reverseZ = reverseZ
        dirty = true
        return this
    }

    fun resize(width: Int, height: Int): CameraView {
        require(width > 0 && height > 0)
        if (this.width == width && this.height == height) return this
        this.width = width
        this.height = height
        sourceLens?.let { projection(it) }
        return this
    }

    fun position(x: Double, y: Double, z: Double) {
        require(x.isFinite() && y.isFinite() && z.isFinite())
        position.set(x, y, z)
    }

    fun orientation(rotation: Quaternionfc) {
        require(rotation.isFinite && kotlin.math.abs(rotation.lengthSquared() - 1f) < 1e-4f)
        viewRotation.rotation(rotation).transpose3x3()
        dirty = true
    }

    fun lookAt(x: Double, y: Double, z: Double) {
        val dx = x - position.x
        val dy = y - position.y
        val dz = z - position.z
        val horizontal = Math.hypot(dx, dz)
        val distance = Math.hypot(horizontal, dy)
        require(distance > 0.0 && distance.isFinite())
        forward.set(dx / distance, dy / distance, dz / distance)
        if (horizontal == 0.0) up.set(0.0, 0.0, 1.0)
        else up.set(-dz / horizontal, 0.0, dx / horizontal).cross(forward)
        align()
    }

    @JvmOverloads
    fun follow(camera: ModelCamera, pose: Pose? = null, instance: Matrix4x3dc? = null): CameraView {
        inverseDirty = true
        val world = camera.transform(pose, inverse)
        eye.set(world.m30().toDouble(), world.m31().toDouble(), world.m32().toDouble())
        forward.set(-world.m20().toDouble(), -world.m21().toDouble(), -world.m22().toDouble())
        up.set(world.m10().toDouble(), world.m11().toDouble(), world.m12().toDouble())
        if (instance != null) {
            instance.transformPosition(eye)
            instance.transformDirection(forward)
            instance.transformDirection(up)
        }
        forward.normalize()
        up.normalize()
        require(eye.isFinite && forward.isFinite && up.isFinite && kotlin.math.abs(forward.dot(up)) < 1.0)
        up.cross(forward).normalize()
        forward.cross(up, up)
        position.set(eye)
        align()
        projection(camera.lens)
        return this
    }

    private fun align() {
        viewRotation.setLookAlong(forward.x.toFloat(), forward.y.toFloat(), forward.z.toFloat(),
            up.x.toFloat(), up.y.toFloat(), up.z.toFloat())
        dirty = true
    }

    fun projection(lens: CameraLens) {
        lens.projection(width.toFloat() / height, zeroToOne, reverseZ, projection)
        sourceLens = lens
        dirty = true
    }

    fun projectionMatrix(out: Matrix4f, zeroToOne: Boolean, reverseZ: Boolean): Matrix4f {
        if (zeroToOne == this.zeroToOne && reverseZ == this.reverseZ) return out.set(projection)
        sourceLens?.let { return it.projection(width.toFloat() / height, zeroToOne, reverseZ, out) }
        val sourceMin = if (this.zeroToOne) 0f else -1f
        val targetMin = if (zeroToOne) 0f else -1f
        val flip = reverseZ != this.reverseZ
        val scale = (if (flip) targetMin - 1f else 1f - targetMin) / (1f - sourceMin)
        val offset = (if (flip) 1f else targetMin) - sourceMin * scale
        return out.set(projection).m02(scale * projection.m02() + offset * projection.m03())
            .m12(scale * projection.m12() + offset * projection.m13())
            .m22(scale * projection.m22() + offset * projection.m23())
            .m32(scale * projection.m32() + offset * projection.m33())
    }

    fun perspective(verticalFov: Float, near: Float = 0.05f, far: Float = 1024f) =
        projection(CameraLens.Perspective(verticalFov, near, far))

    fun perspective(verticalFov: Angle, near: Float = 0.05f, far: Float = 1024f) =
        projection(CameraLens.Perspective(verticalFov, near, far))

    fun orthographic(width: Float, height: Float, near: Float = 0f, far: Float = 1024f) =
        projection(CameraLens.Orthographic(width, height, near, far))

    fun project(world: Vector3dc, out: Vector3f): Boolean = project(world.x(), world.y(), world.z(), out)

    fun project(x: Double, y: Double, z: Double, out: Vector3f): Boolean {
        projectionView.transform(point.set((x - position.x).toFloat(), (y - position.y).toFloat(), (z - position.z).toFloat(), 1f))
        if (point.w <= 0f || !point.isFinite) return false
        val w = 1f / point.w
        val depth = point.z * w
        out.set((1f + point.x * w) * width * 0.5f, (1f - point.y * w) * height * 0.5f,
            if (zeroToOne) depth else depth * 0.5f + 0.5f)
        return out.x in 0f..width.toFloat() && out.y in 0f..height.toFloat() && out.z in 0f..1f
    }

    fun unproject(x: Float, y: Float, depth: Float, out: Vector3d): Vector3d =
        unprojectRelative(x, y, depth, out).add(position)

    private fun unprojectRelative(x: Float, y: Float, depth: Float, out: Vector3d): Vector3d {
        require(depth in 0f..1f)
        if (dirty || inverseDirty) {
            projectionView.invert(inverse)
            inverseDirty = false
        }
        inverse.transform(point.set(x * 2f / width - 1f, 1f - y * 2f / height, if (zeroToOne) depth else depth * 2f - 1f, 1f))
        require(point.w != 0f && point.isFinite) { "Screen point has no finite world position" }
        val scale = 1.0 / point.w
        return out.set(point.x * scale, point.y * scale, point.z * scale)
    }

    fun ray(x: Float, y: Float, start: Vector3d, direction: Vector3d) {
        require(start !== direction)
        unprojectRelative(x, y, 0.5f, direction)
        if (inverse.m23() == 0f) {
            unprojectRelative(x, y, if (reverseZ) 1f else 0f, start)
        } else {
            val scale = 1.0 / inverse.m23()
            start.set(inverse.m20() * scale, inverse.m21() * scale, inverse.m22() * scale)
        }
        direction.sub(start).normalize()
        start.add(position)
    }

    private companion object {
        val DEFAULT = CameraLens.Perspective(70.degrees)
    }
}
