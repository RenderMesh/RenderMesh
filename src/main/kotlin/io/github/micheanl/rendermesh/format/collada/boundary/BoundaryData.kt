package io.github.micheanl.rendermesh.format.collada.boundary

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.collada.ColladaInputs
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.io.ImportIssue
import java.lang.foreign.Arena
import java.util.StringTokenizer
import org.joml.Vector3d
import org.w3c.dom.Element

internal class BoundaryData(brep: Element, private val arena: Arena, private val mesh: ModelBuilder) {
    private val sources = brep.children("source").associateBy { it.id() }
    private val numbers = HashMap<String, ColladaInputs.Values>()
    private val symbols = HashMap<String, List<String>>()
    private val links = buildMap {
        for ((tag, semantic) in hierarchy) {
            val id = brep.child(tag)?.id()
            if (!id.isNullOrEmpty()) put(id, semantic)
        }
    }

    private fun source(id: String): Element {
        sources[id]?.let { return it }
        val key = id.filter(Char::isLetterOrDigit)
        val match = requireNotNull(sources.values.singleOrNull { it.id().filter(Char::isLetterOrDigit) == key }) {
            "Unresolved boundary source $id"
        }
        mesh.report(ImportIssue.Kind.REPAIRED, "Resolved boundary source $id to ${match.id()}")
        return match
    }

    private fun numbers(id: String) = numbers.getOrPut(id) { ColladaInputs.Values(source(id), arena, mesh) }

    private fun symbols(id: String) = symbols.getOrPut(id) {
        val source = source(id)
        val array = source.children().first { it.localName.endsWith("_array") }
        val tokens = StringTokenizer(array.textContent)
        val size = tokens.countTokens()
        if (array.int("count", size) != size) {
            mesh.report(ImportIssue.Kind.REPAIRED, "Used $size available boundary references in $id")
        }
        val accessor = source.child("technique_common")?.child("accessor")
        val offset = accessor?.int("offset", 0) ?: 0
        val stride = accessor?.int("stride", 1) ?: 1
        val count = accessor?.int("count", size) ?: size
        require(offset in 0..size && stride > 0 && count >= 0)
        buildList {
            repeat(size) {
                val token = tokens.nextToken()
                if (it >= offset && (it - offset) % stride == 0 && this.size < count) add(token)
            }
        }
    }

    private val points = brep.child("vertices")?.children("input")?.firstOrNull {
        it.getAttribute("semantic") == "POSITION"
    }?.let { numbers(it.ref("source")) }

    fun point(index: Int): Vector3d {
        val data = requireNotNull(points)
        return Vector3d(data[index, 0].toDouble(), data[index, 1].toDouble(), data[index, 2].toDouble())
            .also { require(it.isFinite) }
    }

    val pointCount get() = points?.count ?: 0

    private class Column(val semantic: String, val source: String, val offset: Int)

    inner class Table(element: Element) {
        private val columns = element.children("input").map {
            val id = it.ref("source")
            val declared = it.getAttribute("semantic")
            val semantic = links[id] ?: declared
            if (semantic != declared) {
                mesh.report(ImportIssue.Kind.REPAIRED, "Resolved $declared as $semantic from boundary reference $id")
            }
            Column(semantic, id, it.int("offset", 0).also { offset -> require(offset >= 0) })
        }.sortedBy { it.offset }.toList()
        private val stride = Math.incrementExact(columns.maxOf { it.offset })
        private val indices = element.child("p")?.textContent?.ints() ?: IntArray(0)
        val size = indices.size / stride
        val groups: List<IntRange>

        init {
            require(indices.size % stride == 0)
            val counts = element.child("vcount")?.textContent?.ints()
            groups = if (counts == null) emptyList() else {
                var cursor = 0
                counts.map { length ->
                    require(length in 0..size - cursor)
                    (cursor until cursor + length).also { cursor += length }
                }.also { require(cursor == size) }
            }
        }

        private fun Column.index(row: Int): Int {
            require(row in 0 until size)
            return indices[row * stride + offset].also { require(it >= 0) }
        }

        fun index(row: Int, semantic: String, last: Boolean = false): Int {
            val column = if (last) columns.last { it.semantic == semantic } else columns.first { it.semantic == semantic }
            return column.index(row)
        }

        fun symbol(row: Int, semantic: String): String? {
            val column = columns.firstOrNull { it.semantic == semantic } ?: return null
            return symbols(column.source)[column.index(row)]
        }

        fun reversed(row: Int) = when (symbol(row, "ORIENTATION")) {
            "REVERSED" -> true
            null, "FORWARD" -> false
            else -> error("Invalid boundary orientation")
        }

        fun parameter(row: Int, component: Int): Double? {
            val column = columns.firstOrNull { it.semantic == "PARAM" } ?: return null
            return numbers(column.source)[column.index(row), component].toDouble().also { require(it.isFinite()) }
        }
    }

    private companion object {
        val hierarchy = mapOf("vertices" to "VERTEX", "edges" to "EDGE", "wires" to "WIRE", "faces" to "FACE", "shells" to "SHELL")
    }
}
