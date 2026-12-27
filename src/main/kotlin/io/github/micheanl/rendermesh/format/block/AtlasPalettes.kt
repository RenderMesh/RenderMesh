package io.github.micheanl.rendermesh.format.block

import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ffm.Decoding
import io.github.micheanl.rendermesh.ffm.ResourceTable
import io.github.micheanl.rendermesh.ffm.text
import io.github.micheanl.rendermesh.io.ModelInput
import io.github.micheanl.rendermesh.material.TextureImage
import java.lang.foreign.Arena

internal class AtlasPalettes(private val source: ModelInput, private val mesh: ModelBuilder) {
    private class Layer(val base: String, val key: String, val colors: String)

    private val definitions = HashMap<String, Layer>()
    private val loaded = HashSet<String>()

    fun resolve(path: String): TextureImage? {
        if (!path.substringAfter(':').startsWith("textures/")) return null
        val namespace = path.substringBefore(':', "minecraft")
        read(namespace)
        if (namespace != "minecraft") read("minecraft")
        val layer = definitions[path] ?: return null
        val image = source.resource(layer.base) ?: return null
        val key = palette(layer.key) ?: return null
        val colors = palette(layer.colors) ?: return null
        return Arena.ofConfined().use { mesh.texture(Decoding.palette(it, image, key, colors)) }
    }

    private fun palette(id: String) =
        source.resource(texture(id, "palettes/")) ?: source.resource(texture(id))

    private fun texture(id: String, prefix: String = ""): String {
        val namespace = id.substringBefore(':', "minecraft")
        val path = "textures/$prefix${id.substringAfter(':')}.png"
        return if (':' in source.name) "$namespace:$path" else path
    }

    private fun read(namespace: String) {
        if (!loaded.add(namespace)) return
        for (atlas in listOf("items", "blocks")) {
            val path = "atlases/$atlas.json"
            val data = source.resource(if (':' in source.name) "$namespace:$path" else path) ?: continue
            ResourceTable.palettes(data) { table ->
                while (table.hasRemaining()) {
                    val target = texture(table.text())
                    definitions[target] = Layer(texture(table.text()), table.text(), table.text())
                }
            }
        }
    }
}
