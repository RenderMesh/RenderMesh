package io.github.micheanl.rendermesh.preview.ui.combine

import io.github.micheanl.rendermesh.preview.ui.Glyph
import io.github.micheanl.rendermesh.preview.ui.theme
import java.util.zip.ZipInputStream
import javax.imageio.ImageIO
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal fun combineResources() {
    fun open(path: String) = checkNotNull(ToolAction::class.java.getResourceAsStream("/$path")) { path }
    val localeKeys = listOf("zh_cn", "en_us").map { language ->
        open("assets/rendermesh_preview/lang/$language.json").bufferedReader().use {
            Json.parseToJsonElement(it.readText()).jsonObject.keys
        }
    }
    check(localeKeys.first() == localeKeys.last())
    check("rendermesh_preview.assetbrowser.grid" in localeKeys.first())
    check(localeKeys.first().none { it.startsWith("rendermesh_preview.timeline.") || it.startsWith("rendermesh_preview.graph.") })
    open("assets/rendermesh_preview/textures/gui/checker.png").use { check(ImageIO.read(it) != null) }
    val colored = setOf(Glyph.WORLD, Glyph.CAMERA, Glyph.PROJECT, Glyph.FOLDER, Glyph.PALETTE, Glyph.PHYSICS, Glyph.RENDER)
    check(Glyph.entries.filter(Glyph::colored).toSet() == colored)
    val shapes = mutableSetOf<List<Int>>()
    check(Glyph.entries.filter { it.sprite == null } == listOf(Glyph.BLOCK, Glyph.ITEM))
    for (action in Glyph.entries) {
        if (action.sprite == null) continue
        val tile = open("assets/rendermesh_preview/textures/gui/sprites/${action.sprite}.png").use(ImageIO::read)
        check(tile.width == action.size && tile.height == action.size)
        val pixels = tile.getRGB(0, 0, tile.width, tile.height, null, 0, tile.width)
        check(pixels.any { it ushr 24 == 0 } && pixels.any { it ushr 24 == 255 })
        if (action.colored) {
            check(action.tint(theme.ink) == -1 && action.tint(theme.text) == -1)
            check(action.tint(theme.disabled) == theme.disabledIcon && theme.disabledIcon != -1)
            check(tile.width == 16 && pixels.filter { it ushr 24 == 255 }.toSet().size >= 5)
            check(pixels.all { it ushr 24 == 0 || it ushr 24 == 255 })
        } else check(tile.width == 14 && pixels.all { it ushr 24 == 0 || it == -1 })
        check(shapes.add(pixels.toList()))
    }
    for (action in ToolAction.entries) {
        check(action.glyph.sprite != null && action.glyph.size <= ToolRailLayout.SIDE - 6)
        if (action == ToolAction.HIERARCHY) check(action.glyph == Glyph.WORLD)
        check(!action.label.startsWith("rendermesh_preview."))
    }

    val metadata = ToolAction::class.java.classLoader.getResources("fabric.mod.json").asSequence()
        .map { file -> file.openStream().bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject } }
        .single { it.getValue("id").jsonPrimitive.content == "rendermesh_preview" }
    val entrypoint = metadata.getValue("entrypoints").jsonObject.getValue("client").jsonArray.single()
        .jsonObject.getValue("value").jsonPrimitive.content
    open(entrypoint.replace('.', '/') + ".class").close()
    for (file in metadata.getValue("mixins").jsonArray) {
        val mixins = open(file.jsonPrimitive.content).bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val base = mixins.getValue("package").jsonPrimitive.content.replace('.', '/')
        for (name in mixins.getValue("client").jsonArray) open("$base/${name.jsonPrimitive.content}.class").close()
    }
    val jars = metadata.getValue("jars").jsonArray.map { it.jsonObject.getValue("file").jsonPrimitive.content }
    val required = setOf("combine", "combine-26-4", "combine-theme-blackstone", "combine-theme-blackstone-vanilla")
    val ids = mutableSetOf<String>()
    val services = mutableSetOf<String>()
    val classes = mutableSetOf<String>()
    val providers = mutableSetOf<String>()
    for (path in jars) {
        ZipInputStream(open(path)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                when {
                    entry.name == "fabric.mod.json" -> {
                        val id = Json.parseToJsonElement(zip.readBytes().decodeToString()).jsonObject.getValue("id").jsonPrimitive.content
                        check(ids.add(id) && !id.startsWith("touchcontroller")) { id }
                    }
                    entry.name.startsWith("META-INF/services/top.fifthlight.combine.") -> {
                        check(services.add(entry.name))
                        providers.add(zip.readBytes().decodeToString().trim().replace('.', '/') + ".class")
                    }
                    entry.name.endsWith(".class") -> classes.add(entry.name)
                }
            }
        }
    }
    check(ids.containsAll(required))
    check(metadata.getValue("depends").jsonObject.keys.containsAll(required))
    check(services.size == 2 && providers.size == 2 && classes.containsAll(providers))
}
