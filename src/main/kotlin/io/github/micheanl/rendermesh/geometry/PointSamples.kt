package io.github.micheanl.rendermesh.geometry

import io.github.micheanl.rendermesh.ModelDocument
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.util.Objects

class PointSamples internal constructor(
    val rows: Int,
    val columns: Int,
    private val grid: IntBuffer?,
    private val additional: Map<Int, List<Int>>,
    private val radii: FloatBuffer?,
) : ModelDocument {
    val hasGrid get() = grid != null
    val sizes: FloatBuffer? get() = radii?.asReadOnlyBuffer()

    private fun cell(row: Int, column: Int) = Objects.checkIndex(row, rows) * columns + Objects.checkIndex(column, columns)

    fun vertexAt(row: Int, column: Int): Int = checkNotNull(grid)[cell(row, column)] - 1

    fun additionalVertices(row: Int, column: Int): List<Int> = additional[cell(row, column)].orEmpty()
}
