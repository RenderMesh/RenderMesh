package io.github.micheanl.rendermesh.geometry

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.ffm.VertexDeformation
import io.github.micheanl.rendermesh.ffm.VertexDeformation.Companion.ATTRIBUTE_STRIDE
import io.github.micheanl.rendermesh.ffm.VertexDeformation.Companion.STRIDE
import io.github.micheanl.rendermesh.internal.storage.NativeBuffer
import io.github.micheanl.rendermesh.internal.storage.storageCleaner
import io.github.micheanl.rendermesh.material.Rgba8
import java.nio.ByteBuffer
import java.util.Objects
import org.joml.Vector2f
import org.joml.Vector3f

class PosedMesh @JvmOverloads constructor(model: Model, val state: ModelState = model.newState()) : AutoCloseable {
    init {
        require(state.belongsTo(model)) { "Animation state belongs to a different model" }
    }

    val mesh = model.mesh
    private val storage = Storage(model.retainGeometry())
    private val cleanup = storageCleaner.register(this, storage)
    private val vertices = mesh.vertices
    private val deformation by lazy(LazyThreadSafetyMode.NONE) { VertexDeformation(mesh, state, storage.vertices) }
    private var poseRevision = -1L
    private var morphRevision = -1L
    private var surfaceRevision = -1L
    private var result: ByteBuffer? = null
    private var attributes: ByteBuffer? = null
    val isClosed get() = storage.closed
    var radius = mesh.bounds.radius
        private set

    fun prepare(): Boolean {
        check(!isClosed) { "Posed mesh is closed" }
        val surface = state.surface
        val poseId = state.pose?.revision ?: 0L
        val morphId = state.morphs?.revision ?: 0L
        val surfaceId = surface?.revision ?: 0L
        if (poseId == poseRevision && morphId == morphRevision && surfaceId == surfaceRevision) return false
        val joints = state.pose?.skin()
        val morphs = state.morphs
        val active = morphs != null && morphs.activeCount > 0
        if (joints == null && !active && surface == null) {
            result = null
            radius = mesh.bounds.radius
        } else {
            radius = deformation.apply(joints)
            result = deformation.vertices
        }
        attributes = if (active) deformation.surface else null
        poseRevision = poseId
        morphRevision = morphId
        surfaceRevision = surfaceId
        return true
    }

    fun position(vertex: Int, out: Vector3f): Vector3f {
        check(!isClosed && poseRevision >= 0) { "Call prepare() on an open posed mesh first" }
        val buffer = result ?: return mesh.position(vertex, out)
        return buffer.readPosition(Objects.checkIndex(vertex, mesh.vertexCount) * STRIDE, out)
    }

    fun normal(vertex: Int, out: Vector3f): Vector3f {
        check(!isClosed && poseRevision >= 0) { "Call prepare() on an open posed mesh first" }
        Objects.checkIndex(vertex, mesh.vertexCount)
        val value = result?.getInt(vertex * STRIDE + 12) ?: vertices.getInt(vertex * Mesh.VERTEX_STRIDE + Mesh.NORMAL_OFFSET)
        return unpack(value, out)
    }

    fun uv(vertex: Int, out: Vector2f): Vector2f {
        check(!isClosed && poseRevision >= 0) { "Call prepare() on an open posed mesh first" }
        Objects.checkIndex(vertex, mesh.vertexCount)
        val data = attributes
        val offset = if (data == null) vertex * Mesh.VERTEX_STRIDE + 12 else vertex * ATTRIBUTE_STRIDE
        val buffer = data ?: vertices
        return out.set(buffer.getFloat(offset), buffer.getFloat(offset + 4))
    }

    fun color(vertex: Int): Rgba8 {
        check(!isClosed && poseRevision >= 0) { "Call prepare() on an open posed mesh first" }
        Objects.checkIndex(vertex, mesh.vertexCount)
        val value = attributes?.getInt(vertex * ATTRIBUTE_STRIDE + 8) ?: vertices.getInt(vertex * Mesh.VERTEX_STRIDE + 20)
        return Rgba8.fromAbgr(value)
    }

    override fun close() = cleanup.clean()

    private class Storage(private val lease: AutoCloseable) : Runnable {
        val vertices = NativeBuffer()
        var closed = false
            private set

        override fun run() {
            closed = true
            vertices.use { lease.close() }
        }
    }

    private companion object {
        fun unpack(bits: Int, out: Vector3f): Vector3f =
            out.set(bits.toByte() / 127f, (bits shr 8).toByte() / 127f, (bits shr 16).toByte() / 127f)
    }
}
