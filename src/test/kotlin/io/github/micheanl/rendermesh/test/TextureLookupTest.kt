package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.format.collada.SceneDocument
import io.github.micheanl.rendermesh.io.ImportIssue
import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

@OptIn(ExperimentalPathApi::class)
internal fun lookupTextures() {
    val workspace = Files.createTempDirectory("rendermesh-textures")
    try {
        val root = Files.createDirectory(workspace.resolve("scene"))
        val images = Files.createDirectory(root.resolve("images"))
        val pixel = byteArrayOf(0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 24, 0, 0, 0, -1)
        Files.write(images.resolve("Red.tga"), pixel)
        Files.write(workspace.resolve("outside.tga"), pixel)
        val names = listOf("images/Red.tga", "images/RED.tga", "images/rED.tga", "images/missing.tga", "../outside.tga")
        val xml = buildString {
            append("<COLLADA><library_images>")
            names.forEachIndexed { i, name -> append("""<image id="i$i"><init_from>$name</init_from></image>""") }
            append("</library_images><library_effects>")
            for (i in names.indices) {
                append("""<effect id="e$i"><profile_COMMON><technique><lambert><diffuse><texture texture="i$i"/>""")
                append("</diffuse></lambert></technique></profile_COMMON></effect>")
            }
            append("</library_effects></COLLADA>")
        }
        val file = Files.writeString(root.resolve("textures.dae"), xml)
        val api = RenderAPI()
        fun verify(expected: List<Boolean>) = api.load(file).use { model ->
            val effects = (model.document as SceneDocument).effects
            val present = names.indices.map { effects.getValue("e$it").material?.baseColorMap != null }
            check(present == expected)
            check(model.issues.count { it.kind == ImportIssue.Kind.MISSING_RESOURCE } == expected.count { !it })
        }
        verify(listOf(true, true, true, false, false))
        Files.write(images.resolve("missing.tga"), pixel)
        if (Files.notExists(images.resolve("red.tga"))) {
            Files.write(images.resolve("red.tga"), pixel)
            verify(listOf(true, false, false, true, false))
        } else verify(listOf(true, true, true, true, false))
    } finally {
        workspace.deleteRecursively()
    }
}
