package io.github.micheanl.rendermesh.ffm

import io.github.micheanl.rendermesh.geometry.MeshPart
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.internal.storage.storageCleaner
import io.github.micheanl.rendermesh.material.Material
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout.JAVA_INT
import java.lang.foreign.ValueLayout.JAVA_LONG
import java.lang.ref.Cleaner
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN

internal class ImportedScene private constructor(
    private val arena: Arena,
    private val table: MemorySegment,
    private val cleanup: Cleaner.Cleanable,
) : AutoCloseable {
    val indexCount get() = table.get(JAVA_INT, 8)
    val sequential get() = table.get(JAVA_INT, 12) != 0
    val summary get() = table.asSlice(16, 32).asByteBuffer().order(LITTLE_ENDIAN)
    private enum class Field {
        VERTICES, INDICES, DRAW_INDICES, PARTS, MATERIALS, TEXT, DOCUMENT, SAMPLES, ISSUES, TEXTURES,
        SURFACES, TOON, BONES, SKIN_BOUNDS, WEIGHTS, MODES, SECONDARY_UV, TARGETS, RANGES, DELTAS,
        DIRECTIONS, ATTRIBUTES, EXPRESSIONS, BODIES, CONSTRAINTS, CLOTH, ADDITIONAL, TANGENTS, IMAGES,
        LAYERS, VARIANTS, ANCHORS, ANIMATIONS,
    }

    val vertices get() = buffer(Field.VERTICES)
    val indices get() = buffer(Field.INDICES)
    val drawIndices get() = buffer(Field.DRAW_INDICES)
    val materials get() = buffer(Field.MATERIALS)
    private val text = buffer(Field.TEXT)
    val document get() = buffer(Field.DOCUMENT)
    val samples get() = buffer(Field.SAMPLES)
    val issues get() = buffer(Field.ISSUES)
    val textures get() = buffer(Field.TEXTURES)
    val surfaces get() = buffer(Field.SURFACES)
    val toon get() = buffer(Field.TOON)
    val bones get() = optional(Field.BONES)
    val skinBounds get() = buffer(Field.SKIN_BOUNDS)
    val weights get() = optional(Field.WEIGHTS)
    val modes get() = optional(Field.MODES)
    val secondaryUv get() = optional(Field.SECONDARY_UV)
    val targets get() = optional(Field.TARGETS)
    val ranges get() = optional(Field.RANGES)
    val deltas get() = optional(Field.DELTAS)
    val directions get() = optional(Field.DIRECTIONS)
    val attributes get() = optional(Field.ATTRIBUTES)
    val expressions get() = optional(Field.EXPRESSIONS)
    val bodies get() = optional(Field.BODIES)
    val constraints get() = optional(Field.CONSTRAINTS)
    val cloth get() = optional(Field.CLOTH)
    val additional get() = optional(Field.ADDITIONAL)
    val tangents get() = optional(Field.TANGENTS)
    val images get() = optional(Field.IMAGES)
    val layers get() = optional(Field.LAYERS)
    val variants get() = optional(Field.VARIANTS)
    val anchors get() = optional(Field.ANCHORS)
    val animations get() = optional(Field.ANIMATIONS)

    private fun optional(field: Field) =
        if (table.get(JAVA_LONG, 56L + field.ordinal * 16L) == 0L) null else buffer(field)

    private fun buffer(field: Field): ByteBuffer {
        val offset = 48L + field.ordinal * 16L
        val address = table.get(JAVA_LONG, offset)
        val bytes = table.get(JAVA_LONG, offset + 8)
        return MemorySegment.ofAddress(address).reinterpret(bytes, arena, null).asByteBuffer().order(LITTLE_ENDIAN)
    }

    fun string(entry: ByteBuffer): String = string(entry.int, entry.int)

    fun string(start: Int, size: Int): String {
        if (size == 0) return ""
        return String(ByteArray(size).also { text.get(start, it) }, Charsets.UTF_8)
    }

    fun materialParts(): Map<Int, IntArray> {
        val ranges = buffer(Field.PARTS)
        val parts = HashMap<Int, MutableList<Int>>()
        for (i in 0 until ranges.remaining() / 32) {
            parts.getOrPut(ranges.getInt(32 * i + 12)) { ArrayList() }.add(i)
        }
        return parts.mapValues { it.value.toIntArray() }
    }

    fun parts(destination: MutableList<MeshPart>, materials: Array<Material>) {
        val ranges = buffer(Field.PARTS)
        while (ranges.hasRemaining()) {
            val first = ranges.int
            val count = ranges.int
            val topology = Topology.entries[ranges.int]
            val material = materials[ranges.int]
            val name = string(ranges)
            val groups = string(ranges)
            val labels = if (groups.isEmpty()) emptySet() else java.util.Set.copyOf(groups.split('\u0000'))
            destination.add(MeshPart(first, count, material, name, labels, topology))
        }
    }

    @Synchronized
    override fun close() {
        if (!arena.scope().isAlive) return
        arena.close()
        cleanup.clean()
    }

    companion object {
        private val import = Kernel("import_scene")

        fun open(format: Int, input: ByteBuffer, resources: ByteBuffer? = null, variant: String? = null): ImportedScene {
            val arena = Arena.ofShared()
            try {
                val table = arena.allocate(48 + Field.entries.size * 16L, 8)
                Arena.ofConfined().use { scratch ->
                    val source = scratch.input(input)
                    try {
                        val options = if (variant == null) scratch.allocateFrom(JAVA_INT, format) else {
                            val name = variant.toByteArray()
                            scratch.allocate(5L + name.size, 4).also {
                                it.asByteBuffer().order(LITTLE_ENDIAN).putInt(format).put(1).put(name)
                            }
                        }
                        import.invoke(source, resources.segment(), options, table)
                    } catch (error: IllegalArgumentException) {
                        input.position(input.position() + Math.toIntExact(table.get(JAVA_LONG, 0)).coerceIn(0, input.remaining()))
                        throw error
                    }
                }
                val owner = SceneOwner(table.get(JAVA_LONG, 0))
                val cleanup = try {
                    storageCleaner.register(arena.scope(), owner)
                } catch (error: Throwable) {
                    owner.run()
                    throw error
                }
                return ImportedScene(arena, table, cleanup)
            } catch (error: Throwable) {
                arena.close()
                throw error
            }
        }
    }
}
