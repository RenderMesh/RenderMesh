@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.animation.AnimationBuilder
import io.github.micheanl.rendermesh.animation.AnimationClip
import io.github.micheanl.rendermesh.animation.ExpressionBuilder
import io.github.micheanl.rendermesh.animation.MorphExpression
import io.github.micheanl.rendermesh.animation.Skeleton
import io.github.micheanl.rendermesh.animation.SkeletonBuilder
import io.github.micheanl.rendermesh.dynamics.DynamicsBuilder
import io.github.micheanl.rendermesh.dynamics.ModelDynamics
import io.github.micheanl.rendermesh.ffm.Geometry
import io.github.micheanl.rendermesh.ffm.ImportedScene
import io.github.micheanl.rendermesh.geometry.BoundingSphere
import io.github.micheanl.rendermesh.geometry.Mesh
import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.geometry.VertexBounds
import io.github.micheanl.rendermesh.internal.storage.ModelStorage
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MaterialVariants
import io.github.micheanl.rendermesh.material.Rgba8
import io.github.micheanl.rendermesh.material.TextureImage
import java.nio.ByteBuffer
import java.util.EnumMap
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector2fc
import org.joml.Vector3fc
import org.joml.Vector4fc

@ModelDsl
class ModelBuilder : AutoCloseable {
    private val storage = ModelStorage()
    private var finished = false
    private val bounds = VertexBounds()
    private var issues: MutableSet<ImportIssue>? = null
    var document: ModelDocument? = null
        set(value) {
            checkOpen()
            field = value
        }
    var variants = MaterialVariants.EMPTY
        set(value) {
            checkOpen()
            field = value
        }
    var skeleton: Skeleton? = null
        set(value) {
            checkOpen()
            field = value
        }
    var dynamics = ModelDynamics.EMPTY
        set(value) {
            checkOpen()
            field = value
        }
    private val vertices get() = storage.vertices.data
    private val parts = mutableListOf<MeshPart>()
    private val animations = mutableListOf<AnimationClip>()
    private val expressions = mutableListOf<MorphExpression>()
    private val anchors = mutableListOf<ModelAnchor>()
    private var transforms: EnumMap<ModelDisplay, Matrix4fc>? = null
    private var assignedIndices = 0
    private var topology = Topology.TRIANGLES
    private var pending: ArrayDeque<Boundary>? = null
    private class Boundary(val end: Int, val topology: Topology)
    private var missingNormals = 0
    private var hasVertexColors = false
    private var sequentialIndices = true
    private var reservedIndices = 0

    private fun checkOpen() = check(!finished) { "Model builder is closed" }

    fun report(kind: ImportIssue.Kind, message: String) {
        checkOpen()
        val log = issues ?: linkedSetOf<ImportIssue>().also { issues = it }
        log.add(ImportIssue(kind, message))
    }

    val vertexCount get() = vertices.position() / Mesh.VERTEX_STRIDE
    var indexCount = 0
        private set

    inline fun skeleton(configure: SkeletonBuilder.() -> Unit): Skeleton {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return SkeletonBuilder().apply(configure).build().also { skeleton = it }
    }

    inline fun dynamics(configure: DynamicsBuilder.() -> Unit): ModelDynamics {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return DynamicsBuilder(this).apply(configure).build().also { dynamics = it }
    }

    fun animation(name: String, configure: AnimationBuilder.() -> Unit): Int {
        checkOpen()
        animations.add(AnimationBuilder(this).apply(configure).build(name))
        return animations.lastIndex
    }

    val expressionCount get() = expressions.size

    fun expression(name: String, configure: ExpressionBuilder.() -> Unit): Int {
        checkOpen()
        expressions.add(ExpressionBuilder().apply(configure).build(name))
        return expressions.lastIndex
    }

    fun anchor(anchor: ModelAnchor): Int {
        checkOpen()
        anchors.add(anchor)
        return anchors.lastIndex
    }

    inline fun display(slot: ModelDisplay, transform: @ModelDsl Matrix4f.() -> Unit) =
        display(slot, Matrix4f().apply(transform))

    fun display(slot: ModelDisplay, transform: Matrix4fc) {
        checkOpen()
        require(transform.isAffine && transform.isFinite)
        val table = transforms ?: EnumMap<ModelDisplay, Matrix4fc>(ModelDisplay::class.java).also { transforms = it }
        table[slot] = Matrix4f(transform)
    }

    fun reserve(vertexCount: Int, indexCount: Int) {
        checkOpen()
        require(vertexCount >= 0 && indexCount >= 0)
        storage.vertices.reserve(Math.multiplyExact(vertexCount, Mesh.VERTEX_STRIDE))
        if (sequentialIndices) {
            reservedIndices = maxOf(reservedIndices, Math.addExact(this.indexCount, indexCount))
        } else {
            storage.indices.reserve(Math.multiplyExact(indexCount, Int.SIZE_BYTES))
        }
    }

    internal fun importedTextures(scene: ImportedScene) = storage.textures(scene)

    internal fun attach(clip: AnimationClip) {
        checkOpen()
        animations.add(clip)
    }

    fun texture(bytes: ByteBuffer): TextureImage {
        checkOpen()
        return storage.image(bytes)
    }

    fun base64Texture(data: String): TextureImage {
        checkOpen()
        return storage.base64Texture(data)
    }

    fun base64Texture(fragments: List<String>): TextureImage {
        checkOpen()
        return storage.base64Texture(fragments)
    }

    fun vertex(
        x: Float, y: Float, z: Float, color: Rgba8, u: Float = 0f, v: Float = 0f,
        nx: Float = 0f, ny: Float = 0f, nz: Float = 0f,
    ): Int = vertex(x, y, z, u, v, nx, ny, nz, color.abgr)

    fun vertex(
        x: Float, y: Float, z: Float,
        u: Float = 0f, v: Float = 0f,
        nx: Float = 0f, ny: Float = 0f, nz: Float = 0f,
        color: Int = -1,
    ): Int {
        checkOpen()
        require(nx.isFinite() && ny.isFinite() && nz.isFinite())
        require(x.isFinite() && y.isFinite() && z.isFinite() && u.isFinite() && v.isFinite())
        bounds.include(x, y, z)
        val id = vertexCount
        if (color != -1) hasVertexColors = true
        val normalX = snorm(nx)
        val normalY = snorm(ny)
        val normalZ = snorm(nz)
        if (normalX.toInt() or normalY.toInt() or normalZ.toInt() == 0) ++missingNormals
        storage.vertices.reserve(Mesh.VERTEX_STRIDE).putFloat(x).putFloat(y).putFloat(z).putFloat(u).putFloat(v).putInt(color)
            .put(normalX).put(normalY).put(normalZ).put(0)
        return id
    }

    fun secondaryUv(u: Float, v: Float) {
        require(u.isFinite() && v.isFinite())
        checkOpen()
        check(vertexCount > 0)
        storage.secondaryUv.attribute(vertexCount, ModelStorage.UV_STRIDE).putFloat(u).putFloat(v)
    }

    fun tangent(x: Float, y: Float, z: Float, handedness: Float) {
        require(x.isFinite() && y.isFinite() && z.isFinite() && (handedness == 1f || handedness == -1f))
        checkOpen()
        check(vertexCount > 0)
        storage.tangents.attribute(vertexCount, ModelStorage.TANGENT_STRIDE)
            .put(snorm(x)).put(snorm(y)).put(snorm(z)).put(snorm(handedness))
    }

    fun weights(
        a: Int, wa: Float = 1f, b: Int = 0, wb: Float = 0f,
        c: Int = 0, wc: Float = 0f, d: Int = 0, wd: Float = 0f,
        dualQuaternion: Boolean = false,
    ) {
        checkOpen()
        check(vertexCount > 0)
        storage.influences.set(vertexCount - 1, a, wa, b, wb, c, wc, d, wd)
        if (dualQuaternion) storage.deformations.dual(vertexCount - 1)
    }

    internal inline fun weightBlock(
        first: Int, count: Int, maxJoint: Int, extraBytes: Int,
        crossinline decode: (ByteBuffer, ByteBuffer?) -> Long,
    ) {
        checkOpen()
        require(count > 0 && first in 0..vertexCount - count)
        storage.influences.block(first, count, maxJoint, extraBytes, decode)
    }

    internal fun rigidWeights(first: Int, joint: Int) {
        val count = vertexCount - first
        require(joint in 0..65535)
        weightBlock(first, count, joint, 0) { weights, _ ->
            repeat(count) { weights.putInt(joint or (65535 shl 16)).putInt(0).putLong(0) }
            0L
        }
    }

    fun sphericalWeights(a: Int, b: Int, weightA: Float, center: Vector3fc, r0: Vector3fc, r1: Vector3fc) {
        require(center.isFinite && r0.isFinite && r1.isFinite)
        weights(a, weightA, b, 1f - weightA)
        storage.deformations.spherical(vertexCount - 1, center, r0, r1)
    }

    @JvmOverloads
    fun weights(joints: IntArray, weights: FloatArray, count: Int = joints.size) {
        checkOpen()
        check(vertexCount > 0)
        storage.influences.set(vertexCount - 1, joints, weights, count)
    }

    inline fun morph(name: String, defaultWeight: Float = 0f, offsets: ModelBuilder.() -> Unit): Int {
        contract { callsInPlace(offsets, EXACTLY_ONCE) }
        val index = morphCount
        offsets()
        check(index == morphCount) { "Morph targets cannot be nested" }
        endMorph(name, defaultWeight)
        return index
    }

    fun morphOffset(vertex: Int, x: Float, y: Float, z: Float) {
        checkOpen()
        require(vertex in 0 until vertexCount) { "Morph vertex out of range" }
        storage.morphs.offset(vertex, x, y, z)
    }

    fun morphOffset(vertex: Int, position: Vector3fc, normal: Vector3fc? = null, tangent: Vector3fc? = null) =
        morphOffset(vertex, position, normal, tangent, null, null)

    fun morphOffset(
        vertex: Int, position: Vector3fc, normal: Vector3fc? = null, tangent: Vector3fc? = null,
        uv: Vector2fc?, color: Vector4fc?,
    ) {
        checkOpen()
        require(vertex in 0 until vertexCount) { "Morph vertex out of range" }
        storage.morphs.offset(vertex, position, normal, tangent, uv, color)
        if (color != null) hasVertexColors = true
    }

    val morphCount get() = storage.morphs.count

    internal fun morphIndex(name: String): Int {
        checkOpen()
        return storage.morphs.indexOf(name).also { require(it >= 0) { "Unknown morph target: $name" } }
    }

    @JvmOverloads
    fun endMorph(name: String, defaultWeight: Float = 0f) {
        checkOpen()
        storage.morphs.end(name, defaultWeight)
    }

    internal fun endMorph(name: String, defaultWeight: Float, reducedBy: IntRange?) {
        checkOpen()
        storage.morphs.end(name, defaultWeight, reducedBy)
    }

    private fun snorm(value: Float) = (value.coerceIn(-1f, 1f) * 127).toInt().toByte()

    internal fun install(scene: ImportedScene, materials: Array<Material>) {
        checkOpen()
        check(vertexCount == 0 && indexCount == 0)
        storage.attach(scene)
        if (vertexCount == 0) return
        val data = scene.summary
        bounds.include(data.float, data.float, data.float)
        bounds.include(data.float, data.float, data.float)
        missingNormals = data.int
        hasVertexColors = data.int and 1 != 0
        sequentialIndices = scene.sequential
        indexCount = scene.indexCount
        assignedIndices = indexCount
        scene.parts(parts, materials)
    }

    internal inline fun vertexBlock(count: Int, crossinline decode: (ByteBuffer) -> Long): Boolean {
        checkOpen()
        require(count > 0)
        val bytes = Math.multiplyExact(count, Mesh.VERTEX_STRIDE)
        val length = Math.addExact(bytes, 32)
        val dest = storage.vertices.reserve(length)
        val start = dest.position()
        check(decode(dest.slice(start, length).order(dest.order())) == bytes.toLong())
        val info = start + bytes
        bounds.include(dest.getFloat(info), dest.getFloat(info + 4), dest.getFloat(info + 8))
        bounds.include(dest.getFloat(info + 12), dest.getFloat(info + 16), dest.getFloat(info + 20))
        missingNormals += dest.getInt(info + 24)
        val flags = dest.getInt(info + 28)
        hasVertexColors = hasVertexColors || flags and 1 != 0
        dest.position(info)
        return flags and 2 != 0
    }

    internal inline fun generatedGeometry(
        estimate: Int, kind: Topology = Topology.TRIANGLES, indexCapacity: Int? = null,
        crossinline sequential: () -> Boolean = { false }, generate: (vertices: ByteBuffer, indices: ByteBuffer) -> Long,
    ) {
        checkOpen()
        var capacity = if (indexCapacity == null) estimate.coerceIn(64, 1 shl 20) else estimate
        var elements = indexCapacity ?: (capacity * 6)
        require(capacity > 0 && elements > 0)
        while (true) {
            require(capacity.toLong() * Mesh.VERTEX_STRIDE + elements * 4L <= 512L * 1024 * 1024) {
                "Generated geometry exceeds memory limit"
            }
            val size = capacity * Mesh.VERTEX_STRIDE + 32
            val vertices = storage.vertices.reserve(size)
            val offset = Math.multiplyExact(indexCount, Int.SIZE_BYTES)
            val bytes = elements * Int.SIZE_BYTES
            val indices = storage.indices.reserve(Math.addExact(offset, bytes) - storage.indices.data.position())
            val result = generate(vertices.slice(vertices.position(), size), indices.slice(offset, bytes))
            val count = (result ushr 32).toInt()
            val used = result.toInt()
            check(count >= 0 && used >= 0 && used % kind.arity == 0)
            if (used == 0 && indexCapacity == null) return
            if (count <= capacity && used <= elements) {
                if (count > 0) vertexBlock(count) { count.toLong() * Mesh.VERTEX_STRIDE }
                if (used > 0) indexBlock(used, kind) { sequential() }
                return
            }
            capacity = count
            elements = used
        }
    }

    internal inline fun indexBlock(count: Int, kind: Topology = Topology.TRIANGLES, crossinline decode: (ByteBuffer) -> Boolean) {
        checkOpen()
        require(count > 0 && count % kind.arity == 0)
        select(kind)
        val end = Math.addExact(indexCount, count)
        val offset = Math.multiplyExact(indexCount, Int.SIZE_BYTES)
        val bytes = Math.multiplyExact(end, Int.SIZE_BYTES)
        val target = storage.indices.reserve(bytes - storage.indices.data.position())
        val sequential = decode(target.slice(offset, bytes - offset).order(target.order()))
        if (sequentialIndices && !sequential) {
            Geometry.sequence(target, 0, indexCount, Int.SIZE_BYTES)
            sequentialIndices = false
        }
        if (!sequentialIndices) target.position(bytes)
        indexCount = end
    }

    fun points(first: Int, count: Int) = consecutive(first, count, Topology.POINTS)

    internal fun consecutive(first: Int, count: Int, kind: Topology) {
        checkOpen()
        require(count > 0 && count % kind.arity == 0 && first in 0..vertexCount - count)
        select(kind)
        if (!sequentialIndices || first != indexCount) {
            val target = writableIndices(count)
            Geometry.sequence(target, first, count, Int.SIZE_BYTES)
        }
        indexCount = Math.addExact(indexCount, count)
    }

    private fun writableIndices(count: Int): ByteBuffer {
        if (!sequentialIndices) return storage.indices.reserve(Math.multiplyExact(count, Int.SIZE_BYTES))
        val capacity = maxOf(reservedIndices, Math.addExact(indexCount, count))
        val target = storage.indices.reserve(Math.multiplyExact(capacity, Int.SIZE_BYTES))
        Geometry.sequence(target, 0, indexCount, Int.SIZE_BYTES)
        sequentialIndices = false
        return target
    }

    private fun select(kind: Topology) {
        if (topology == kind) return
        if (indexCount > (pending?.lastOrNull()?.end ?: assignedIndices)) {
            val ranges = pending ?: ArrayDeque<Boundary>().also { pending = it }
            ranges.addLast(Boundary(indexCount, topology))
        }
        topology = kind
    }

    fun point(vertex: Int) {
        checkOpen()
        require(vertex in 0 until vertexCount)
        select(Topology.POINTS)
        if (!sequentialIndices || vertex != indexCount) writableIndices(1).putInt(vertex)
        ++indexCount
    }

    fun line(a: Int, b: Int) {
        checkOpen()
        require(a in 0 until vertexCount && b in 0 until vertexCount)
        select(Topology.LINES)
        if (!sequentialIndices || a != indexCount || b != a + 1) writableIndices(2).putInt(a).putInt(b)
        indexCount += 2
    }

    fun polyline(vertices: IntArray, count: Int = vertices.size, closed: Boolean = false) {
        require(count in 2..vertices.size)
        for (i in 1 until count) line(vertices[i - 1], vertices[i])
        if (closed && vertices[0] != vertices[count - 1]) line(vertices[count - 1], vertices[0])
    }

    fun triangle(a: Int, b: Int, c: Int) {
        checkOpen()
        val count = vertexCount
        require(a in 0 until count && b in 0 until count && c in 0 until count) { "Vertex index out of range" }
        if (topology != Topology.TRIANGLES) select(Topology.TRIANGLES)
        if (!sequentialIndices || a != indexCount || b != a + 1 || c != b + 1) {
            writableIndices(3).putInt(a).putInt(b).putInt(c)
        }
        indexCount += 3
    }

    fun polygon(ids: IntArray, count: Int = ids.size) {
        checkOpen()
        require(count in 3..ids.size)
        val size = if (count > 3 && ids[0] == ids[count - 1]) count - 1 else count
        if (size == 3) {
            triangle(ids[0], ids[1], ids[2])
        } else {
            val start = Math.multiplyExact(indexCount, Int.SIZE_BYTES)
            val length = Math.multiplyExact(size - 2, 3 * Int.SIZE_BYTES)
            val buffer = storage.indices.reserve(Math.addExact(start, length) - storage.indices.data.position())
            val written = Geometry.polygon(vertices, ids, size, buffer.slice(start, length))
            if (written != 0) {
                select(Topology.TRIANGLES)
                if (sequentialIndices) {
                    Geometry.sequence(buffer, 0, indexCount, Int.SIZE_BYTES)
                    sequentialIndices = false
                }
                indexCount += written
                buffer.position(indexCount * Int.SIZE_BYTES)
            }
        }
    }

    internal inline fun forEachPartIndex(part: Int, visit: (Int) -> Unit) {
        checkOpen()
        require(part in parts.indices) { "Unknown mesh part: $part" }
        val range = parts[part]
        val end = range.firstIndex + range.indexCount
        if (sequentialIndices) {
            for (i in range.firstIndex until end) visit(i)
        } else {
            val indices = storage.indices.data
            for (i in range.firstIndex until end) visit(indices.getInt(i * Int.SIZE_BYTES))
        }
    }

    inline fun part(material: Material = Material.DEFAULT, geometry: ModelBuilder.() -> Unit): Int {
        contract { callsInPlace(geometry, EXACTLY_ONCE) }
        return part("", material, geometry = geometry)
    }

    inline fun part(
        name: String, material: Material = Material.DEFAULT, groups: Set<String> = emptySet(), geometry: ModelBuilder.() -> Unit,
    ): Int {
        contract { callsInPlace(geometry, EXACTLY_ONCE) }
        val start = beginPart()
        geometry()
        return endPart(material, name, indexCount - start, groups)
    }

    @PublishedApi
    internal fun beginPart(): Int {
        checkOpen()
        check(indexCount == assignedIndices) { "Previous part has unassigned primitives" }
        return indexCount
    }

    fun endPart(material: Material, count: Int = indexCount - assignedIndices) = endPart(material, "", count)

    @JvmOverloads
    fun endPart(
        material: Material, name: String, count: Int = indexCount - assignedIndices, groups: Set<String> = emptySet(),
    ): Int {
        checkOpen()
        require(count in 0..(indexCount - assignedIndices))
        if (count == 0) return -1
        val end = assignedIndices + count
        val labels = java.util.Set.copyOf(groups)
        while (assignedIndices < end) {
            val boundary = pending?.firstOrNull()
            val kind = boundary?.topology ?: topology
            val until = minOf(boundary?.end ?: end, end)
            val length = until - assignedIndices
            require(length % kind.arity == 0) { "Incomplete $kind primitive" }
            parts += MeshPart(assignedIndices, length, material, name, labels, kind)
            assignedIndices = until
            if (until == boundary?.end) pending?.removeFirst()
        }
        return parts.lastIndex
    }

    fun build(): Model {
        checkOpen()
        try {
            require(indexCount > 0 || vertexCount == 0 && (document != null || skeleton != null || anchors.isNotEmpty())) {
                "Model has no drawable geometry or scene data"
            }
            if (parts.isEmpty()) endPart(Material.DEFAULT)
            require(assignedIndices == indexCount) { "Incomplete material ranges" }
            val jointCount = skeleton?.size ?: 0
            for (clip in animations) clip.validate(jointCount, morphCount)
            for (expression in expressions) expression.validate(morphCount, expressions)
            require(anchors.all { it.joint < jointCount }) { "Model anchor joint out of range" }
            val targets = storage.seal(vertexCount, jointCount, parts, if (sequentialIndices) indexCount else 0)
            val volume = if (vertexCount == 0) BoundingSphere(0f, 0f, 0f, 0f) else bounds.sphere()
            val mesh = Mesh(storage, parts, volume, vertexCount > 0 && missingNormals == 0, hasVertexColors, sequentialIndices)
            val model = Model(
                storage, mesh, parts, skeleton, targets, dynamics, animations, anchors, transforms.orEmpty(), expressions, variants,
                document, issues.orEmpty(),
            )
            finished = true
            return model
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun close() {
        if (finished) return
        finished = true
        storage.close()
    }
}
