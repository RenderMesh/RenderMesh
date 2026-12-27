package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.ImportedScene
import io.github.micheanl.rendermesh.ffm.ResourceTable
import io.github.micheanl.rendermesh.format.off.OffDocument
import io.github.micheanl.rendermesh.geometry.PointSamples
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.io.ModelDecoder
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.material.MaterialVariants

internal enum class SceneDecoder(private val code: Int, vararg suffixes: String) : ModelDecoder {
    FBX(16, "fbx"),
    THREE_MF(15, "3mf"),
    STL(1, "stl"),
    OFF(2, "off"),
    PLY(3, "ply"),
    THREE_DS(4, "3ds"),
    OBJ(5, "obj"),
    PMD(6, "pmd"),
    PMX(7, "pmx"),
    GLTF(8, "gltf"),
    GLB(9, "glb"),
    VRM(10, "vrm"),
    BLOCKBENCH(11, "bbmodel");

    override val extensions = suffixes.toSet()

    override fun decode(source: ModelInput, mesh: ModelBuilder) {
        val images = TextureLibrary(source, mesh)
        val scene = when (this) {
            OBJ, GLTF, GLB, VRM -> resolve(source, images)
            else -> ImportedScene.open(code, source.data)
        }
        try {
            mesh.install(scene, SceneMaterials(scene, images, source.pbrFormat, mesh).read())
            scene.attachRig(mesh)
            scene.attachChannels(mesh)
            if (this == BLOCKBENCH) scene.attachDisplay(mesh)
            scene.variants?.let { data ->
                mesh.variants = MaterialVariants(List(data.remaining() / 8) { scene.string(data) }, source.materialVariant)
            }
            val issues = scene.issues
            while (issues.hasRemaining()) mesh.report(ImportIssue.Kind.entries[issues.int], scene.string(issues))
            if (this == OFF) mesh.document = scene.off(mesh.vertexCount)
            if (this == PLY && scene.document.hasRemaining()) mesh.document = scene.points()
        } catch (failure: Throwable) {
            scene.close()
            throw failure
        }
    }
    private fun resolve(source: ModelInput, images: TextureLibrary): ImportedScene = ResourceTable(code).use { table ->
        val files = hashMapOf<String, Boolean>()
        val maps = hashMapOf<String, Boolean>()
        table.request(source.data) { kind, name ->
            files.getOrPut(name) {
                val resource = source.resource(name) ?: return@getOrPut false
                table.include(name, resource)
                if (kind == 0) table.request(resource, name, 1) { _, path ->
                    maps.getOrPut(path) {
                        val present = images[path] != null
                        if (present) table.include(path, null)
                        present
                    }
                }
                true
            }
        }
        ImportedScene.open(code, source.data, table.data, source.materialVariant)
    }
}

private fun ImportedScene.off(vertices: Int): OffDocument {
    val data = document
    val width = data.int
    val homogeneous = data.int != 0
    val projection = OffDocument.Projection.entries[data.int]
    val texture = string(data).ifEmpty { null }
    val palette = buildMap { while (data.hasRemaining()) put(data.int, data.int) }
    return OffDocument(vertices, width, homogeneous, projection, texture, palette, samples.asFloatBuffer())
}

private fun ImportedScene.points(): PointSamples {
    val data = document
    val rows = data.int
    val columns = data.int
    val length = data.int
    val grid = if (length == 0) null else data.asIntBuffer().slice(0, length)
    data.position(data.position() + length * Int.SIZE_BYTES)
    val additional = mutableMapOf<Int, MutableList<Int>>()
    while (data.hasRemaining()) additional.getOrPut(data.int) { mutableListOf() }.add(data.int)
    val sizes = samples.takeIf { it.hasRemaining() }?.asFloatBuffer()
    return PointSamples(rows, columns, grid, additional.mapValues { java.util.List.copyOf(it.value) }, sizes)
}
