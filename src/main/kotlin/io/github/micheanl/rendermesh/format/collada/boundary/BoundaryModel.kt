package io.github.micheanl.rendermesh.format.collada.boundary

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.format.collada.ColladaMaterials
import io.github.micheanl.rendermesh.format.xml.*
import io.github.micheanl.rendermesh.material.Material
import java.lang.foreign.Arena
import org.joml.Matrix4d
import org.joml.Matrix4fc
import org.joml.Vector3d
import org.w3c.dom.Element

internal class BoundaryModel(brep: Element, arena: Arena, mesh: ModelBuilder) {
    private val data = BoundaryData(brep, arena, mesh)
    private val curves = brep.definitions("curves")
    private val surfaces = brep.definitions("surfaces")
    private val parameterCurves = brep.definitions("surface_curves")
    private val edges = brep.child("edges")?.let { edge ->
        val table = data.Table(edge)
        List(table.size) { row ->
            val curve = table.symbol(row, "CURVE")?.let { curves.getValue(it.substringAfterLast('/')) }
            BoundaryEdge(data.point(table.index(row, "VERTEX")), data.point(table.index(row, "VERTEX", true)),
                curve, table.parameter(row, 0), table.parameter(row, 1))
        }
    }.orEmpty()
    private val wires = brep.child("wires")?.let { data.Table(it) }
    private val faces = brep.child("faces")?.let { data.Table(it) }
    private val flipped = BooleanArray(faces?.groups?.size ?: 0)
    private val trims = HashMap<Long, MutableList<Element>>()

    init {
        brep.child("pcurves")?.let { element ->
            val table = data.Table(element)
            repeat(table.size) { row ->
                val key = key(table.index(row, "FACE"), table.index(row, "EDGE"))
                val ref = requireNotNull(table.symbol(row, "CURVE2D"))
                trims.getOrPut(key) { ArrayList(1) }.add(parameterCurves.getValue(ref.substringAfterLast('/')))
            }
        }
        brep.child("shells")?.let { element ->
            val shells = data.Table(element)
            val inward = BooleanArray(shells.groups.size)
            brep.child("solids")?.let { solid ->
                val solids = data.Table(solid)
                repeat(solids.size) { row -> inward[solids.index(row, "SHELL")] = solids.reversed(row) }
            }
            shells.groups.forEachIndexed { shell, group ->
                for (row in group) flipped[shells.index(row, "FACE")] = inward[shell] xor shells.reversed(row)
            }
        }
    }

    private fun Element.definitions(library: String) =
        child(library)?.children()?.associateBy { it.getAttribute("sid").ifEmpty { it.id() } }.orEmpty()

    private fun key(face: Int, edge: Int) = (face.toLong() shl 32) or edge.toLong()

    private fun loops(face: Int, rows: IntRange, used: BooleanArray): List<List<Trim>> {
        val table = requireNotNull(wires)
        val occurrences = HashMap<Int, Int>()
        return rows.map { row ->
            val wire = requireNotNull(faces).index(row, "WIRE")
            val reversed = faces.reversed(row)
            val group = table.groups[wire]
            val loop = group.map { index ->
                val edge = table.index(index, "EDGE")
                used[edge] = true
                val choices = trims[key(face, edge)]
                val curve = when (choices?.size) {
                    null -> null
                    1 -> choices.first()
                    else -> {
                        val slot = occurrences.getOrDefault(edge, 0)
                        occurrences[edge] = slot + 1
                        choices[slot]
                    }
                }
                Trim(edges[edge], table.reversed(index) xor reversed, curve)
            }
            if (reversed) loop.asReversed() else loop
        }
    }

    fun emit(
        mesh: ModelBuilder, world: Matrix4fc, bindings: Map<String, String>, materials: ColladaMaterials,
        name: String, joint: Int = -1,
    ) {
        val first = mesh.vertexCount
        val used = BooleanArray(edges.size)
        faces?.groups?.forEachIndexed { face, rows ->
            require(!rows.isEmpty())
            val ref = requireNotNull(faces.symbol(rows.first, "SURFACE"))
            val surface = surfaces.getValue(ref.substringAfterLast('/'))
            val loops = loops(face, rows, used)
            if (surface.child("plane") != null) {
                mesh.plane(surface, world, loops, flipped[face])
            } else {
                mesh.revolution(surface, world, loops, flipped[face])
            }
            val symbol = faces.symbol(rows.first, "MATERIAL").orEmpty()
            mesh.endPart(materials[bindings[symbol] ?: symbol], name)
        }
        val placement = Matrix4d(world)
        val p = Vector3d()
        for ((i, edge) in edges.withIndex()) {
            if (used[i]) continue
            val points = edge.samples(false)
            val ids = IntArray(points.size) { j ->
                placement.transformPosition(points[j], p)
                mesh.vertex(p.x.toFloat(), p.y.toFloat(), p.z.toFloat())
            }
            mesh.polyline(ids)
        }
        if (edges.isEmpty() && faces == null) {
            repeat(data.pointCount) {
                placement.transformPosition(data.point(it), p)
                mesh.point(mesh.vertex(p.x.toFloat(), p.y.toFloat(), p.z.toFloat()))
            }
        }
        mesh.endPart(Material.DEFAULT, name)
        if (joint >= 0 && mesh.vertexCount > first) mesh.rigidWeights(first, joint)
    }
}
