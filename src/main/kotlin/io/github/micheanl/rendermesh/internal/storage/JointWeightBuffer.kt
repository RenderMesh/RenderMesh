package io.github.micheanl.rendermesh.internal.storage

import io.github.micheanl.rendermesh.geometry.Mesh
import java.nio.ByteBuffer

internal class JointWeightBuffer(private val buffer: NativeBuffer) : AutoCloseable {
    private var largest = -1
    private var extra: NativeBuffer? = null
    private var extraVertices = 0
    private var imported: ByteBuffer? = null
    val additional get() = imported?.let { it.asReadOnlyBuffer().order(it.order()) } ?: extra?.optionalView()

    fun attach(data: ByteBuffer) {
        check(extra == null && imported == null)
        imported = data
    }

    fun include(maxJoint: Int) {
        require(maxJoint in 0..65535)
        largest = maxOf(largest, maxJoint)
    }

    inline fun block(
        first: Int, count: Int, maxJoint: Int, extraBytes: Int,
        crossinline decode: (ByteBuffer, ByteBuffer?) -> Long,
    ) {
        val base = buffer.block(first, count, STRIDE)
        val records = if (extraBytes == 0) null else (extra ?: NativeBuffer().also { extra = it }).reserve(extraBytes)
        val result = decode(base, records?.slice(records.position(), extraBytes))
        val bytes = result.toInt()
        val vertices = (result ushr 32).toInt()
        check(bytes in 0..extraBytes && vertices in 0..count)
        records?.position(records.position() + bytes)
        extraVertices += vertices
        include(maxJoint)
    }

    fun set(vertex: Int, a: Int, wa: Float, b: Int, wb: Float, c: Int, wc: Float, d: Int, wd: Float) {
        val total = wa + wb + wc + wd
        require(total > 0f && total.isFinite())
        val first = pack(a, wa, total)
        val second = pack(b, wb, total)
        val third = pack(c, wc, total)
        val fourth = pack(d, wd, total)
        begin(vertex).putInt(first).putInt(second).putInt(third).putInt(fourth)
        largest = maxOf(largest, maxOf(first and 0xffff, second and 0xffff), maxOf(third and 0xffff, fourth and 0xffff))
    }

    fun set(vertex: Int, joints: IntArray, weights: FloatArray, count: Int) {
        require(count in 1..minOf(joints.size, weights.size))
        var used = 0
        var total = 0.0
        for (i in 0 until count) {
            val weight = weights[i]
            if (weight == 0f) continue
            require(weight.isFinite() && weight > 0f && joints[i] in 0..65535)
            total += weight
            ++used
        }
        require(used in 1..65536)
        val base = begin(vertex)
        val end = base.position() + STRIDE
        val remaining = used - Mesh.WEIGHT_SLOTS
        var out = base
        var sum = 0.0
        var previous = 0
        for (i in 0 until count) {
            val weight = weights[i]
            if (weight == 0f) continue
            if (out === base && base.position() == end) {
                val records = extra ?: NativeBuffer().also { extra = it }
                out = records.reserve((remaining + 2) * Int.SIZE_BYTES)
                out.putInt(vertex).putInt(((65535 - previous) shl 16) or remaining)
                ++extraVertices
            }
            sum += weight
            val cumulative = (sum / total * 65535.0 + 0.5).toInt()
            out.putInt(joints[i] or ((cumulative - previous) shl 16))
            largest = maxOf(largest, joints[i])
            previous = cumulative
        }
        base.position(end)
    }

    private fun begin(vertex: Int): ByteBuffer {
        val offset = Math.multiplyExact(vertex, STRIDE)
        val gap = offset - buffer.data.position()
        require(gap >= 0) { "Duplicate vertex weights" }
        return buffer.reserve(Math.addExact(gap, STRIDE)).position(offset)
    }

    private fun pack(index: Int, weight: Float, total: Float): Int {
        if (weight == 0f) return 0
        require(weight > 0 && index in 0..65535)
        return index or (((weight / total * 65535f) + 0.5f).toInt() shl 16)
    }

    fun finish(vertices: Int, joints: Int) {
        require(largest < joints) { "Joint index $largest out of range" }
        val size = Math.multiplyExact(vertices, STRIDE)
        buffer.reserve(size - buffer.data.position()).position(size)
        val records = extra ?: return
        val source = records.readOnly()
        val header = Math.multiplyExact(vertices, Int.SIZE_BYTES)
        val payload = source.remaining() - extraVertices * Int.SIZE_BYTES
        records.replace(Math.addExact(header, payload)) { out ->
            out.position(header)
            while (source.hasRemaining()) {
                val vertex = source.int
                val info = source.int
                val bytes = (info and 65535) * Int.SIZE_BYTES
                out.putInt(vertex * Int.SIZE_BYTES, out.position() / Int.SIZE_BYTES)
                out.putInt(info)
                out.put(out.position(), source, source.position(), bytes)
                source.position(source.position() + bytes)
                out.position(out.position() + bytes)
            }
        }
    }

    override fun close() {
        extra?.close()
    }

    companion object {
        const val STRIDE = Mesh.WEIGHT_SLOTS * Int.SIZE_BYTES
    }
}
