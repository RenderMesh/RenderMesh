package io.github.micheanl.rendermesh.format.off

import io.github.micheanl.rendermesh.ModelDocument
import java.nio.FloatBuffer
import java.util.Objects

class OffDocument internal constructor(
    val vertexCount: Int,
    val dimensions: Int,
    val homogeneous: Boolean,
    val projection: Projection,
    val texture: String?,
    palette: Map<Int, Int>,
    private val coordinates: FloatBuffer,
) : ModelDocument {
    enum class Projection { CARTESIAN, HOMOGENEOUS, PERSPECTIVE }

    val paletteIndices: Map<Int, Int> = java.util.Map.copyOf(palette)

    fun coordinate(vertex: Int, axis: Int): Float =
        coordinates[Objects.checkIndex(vertex, vertexCount) * dimensions + Objects.checkIndex(axis, dimensions)]
}
