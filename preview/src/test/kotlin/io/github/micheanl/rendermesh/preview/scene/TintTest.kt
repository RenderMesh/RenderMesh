package io.github.micheanl.rendermesh.preview.scene

import io.github.micheanl.rendermesh.material.AlphaMode
import io.github.micheanl.rendermesh.material.Rgba8
import io.github.micheanl.rendermesh.preview.library.AssetLibrary
import io.github.micheanl.rendermesh.preview.material.MaterialGraph
import io.github.micheanl.rendermesh.preview.material.MaterialGraphs
import io.github.micheanl.rendermesh.preview.material.Port
import io.github.micheanl.rendermesh.preview.ui.tr
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import org.joml.Vector3f

internal fun tintChecks() {
    val legacy = Json.decodeFromString<Placement>("""{"id":1,"look":{"texture":"coat.png"}}""")
    check(legacy.tint == 0xffffff && legacy.tintStrength == 100 && legacy.tintArgb == -1)
    check("tint" !in Json.encodeToString(Placement.serializer(), legacy))
    val instance = Vector3f()
    for (byte in 0..255) {
        val rgb = (byte shl 16) or ((255 - byte) shl 8) or (byte xor 0x53)
        val item = legacy.copy(tint = rgb)
        for (percent in 0..100) {
            item.tintStrength = percent
            check(item.writeTint(instance) === instance)
            val packed = Rgba8.normalized(instance.x, instance.y, instance.z)
            check(packed.argb == item.tintArgb && packed.opaque)
            for (shift in 0..16 step 8) {
                val exact = 25500 + ((rgb shr shift and 255) - 255) * percent
                val rounded = packed.argb shr shift and 255
                check(rounded * 100 - exact in -49..50)
            }
        }
        check(item.look === legacy.look && item.materials === legacy.materials)
    }
    check(legacy.writeTint(instance) == Vector3f(1f))
    check(legacy.copy(tint = 0).writeTint(instance) == Vector3f())
    for (invalid in listOf(-1, 0x1000000)) {
        check(runCatching { legacy.copy(tint = invalid).validate() }.isFailure)
    }

    for (invalid in listOf(-1, 101)) {
        check(runCatching { legacy.copy(tintStrength = invalid).validate() }.isFailure)
    }

    val directory = Files.createTempDirectory("rendermesh-tint")
    try {
        transparentMaterial(Files.createDirectory(directory.resolve("assets")))
        val projects = EditorProjects(directory.resolve("world.json"))
        val graph = checkNotNull(MaterialGraph.initial.withParameter(Port.ROUGHNESS, .75f))
        val initial = legacy.copy(materials = MaterialGraphs(mapOf("" to graph)))
        val scene = projects.document
        scene.transaction("Add") {
            add(initial)
            add(initial.copy(category = Category.ITEM))
            add(initial.copy(category = Category.BLOCK))
        }
        scene.startRecording(directory.resolve("tint.json"))
        check(scene.transaction("") { update(1) { tint = 0x124578 } })
        check(!scene.transaction("") { update(1) { tint = 0x124578 } })
        check(scene.history.label(2).startsWith(tr("editorhistory.edit_material")))
        check(scene.seek(1) && scene.entries.getValue(1).sameAs(initial))
        check(scene.seek(2) && scene.entries.getValue(1).tint == 0x124578)
        scene.history.gesture(true)
        for (value in 99 downTo 37) scene.transaction("") { update(1) { tintStrength = value } }
        scene.history.gesture(false)
        check(scene.history.cursor == 3 && scene.history.label(3).startsWith(tr("editorhistory.edit_material")))
        check(scene.seek(2) && scene.entries.getValue(1).tintStrength == 100)
        check(scene.seek(3) && scene.entries.getValue(1).tintStrength == 37)
        check(scene.transaction("Color") {
            select(listOf(2L, 3L))
            updateSelected { tint = 0x10203 }
        })
        val expected = listOf(0x124578, 0x10203, 0x10203)
        fun verify(rows: Collection<Placement>) {
            check(rows.map { it.tint } == expected)
            check(rows.map { it.tintStrength } == listOf(37, 100, 100))
            check(rows.all { it.look == initial.look && it.materials == initial.materials })
        }
        scene.save(true)
        scene.load()
        verify(scene.entries.values)
        scene.stopRecording()
        verify(SceneReplay.read(directory.resolve("tint.json")).play().items)
        projects.open("Copy", create = true, copy = true)
        verify(projects.document.entries.values)
        projects.document.transaction("Reset") { update(1) { tint = 0xffffff } }
        projects.open("")
        verify(projects.document.entries.values)
    } finally {
        directory.toFile().deleteRecursively()
    }
}

private fun transparentMaterial(root: Path) {
    val pattern = "/assets/rendermesh_preview/textures/gui/checker.png"
    checkNotNull(Placement::class.java.getResourceAsStream(pattern)).use { Files.copy(it, root.resolve("coat.png")) }
    Files.writeString(root.resolve("glass.mtl"), "newmtl glass\nKd 1 0 0\nd 0.4\nmap_Kd coat.png\n")
    Files.writeString(root.resolve("glass.obj"), """
        mtllib glass.mtl
        v 0 0 0
        v 1 0 0
        v 0 1 0
        vt 0 0
        vt 1 0
        vt 0 1
        usemtl glass
        f 1/1 2/2 3/3
    """.trimIndent())
    val item = Placement(1, look = Appearance(model = "glass.obj"))
    AssetLibrary(root).use { library ->
        library.inventory.join()
        library.load(item.look, null).use { model ->
            val source = model.parts.single().material
            val texture = checkNotNull(source.baseColorMap)
            check(source.alphaMode == AlphaMode.BLEND && source.baseColor.alpha == 102)
            val tint = Vector3f()
            for (rgb in listOf(0x134f95, 0, 0xffffff)) {
                item.tint = rgb
                item.writeTint(tint)
                check(item.tintArgb ushr 24 == 255)
                check(model.parts.single().material === source && source.baseColorMap === texture)
                check(source.baseColor == Rgba8.bytes(255, 0, 0, 102))
            }
        }
    }
}
