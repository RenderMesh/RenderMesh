package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.material.PbrFormat
import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.library.Slot
import io.github.micheanl.rendermesh.preview.library.issueSummary
import io.github.micheanl.rendermesh.preview.playback.*
import io.github.micheanl.rendermesh.preview.render.IrisControl
import io.github.micheanl.rendermesh.preview.scene.*
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.render.model
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale
import kotlin.math.roundToInt

private val decimal = DecimalFormat("0.###", DecimalFormatSymbols.getInstance(Locale.ROOT))
internal fun number(value: Double) = decimal.format(value).let { if (it == "-0") "0" else it }

internal fun EditorScreen.inspector(c: EditorCanvas, render: Boolean) {
    val scroll = if (render) renderScroll else properties
    val item = if (scene.previewing) scene.primary?.let(scene::get) else draft
    val pose = if (!render && panel == Panel.BASE && item != null) poses.display(item) else item
    propertyList(c, scroll, !render && item != null && !scene.canEdit) {
        when {
            render -> this.render()
            item == null -> note(tr("control.empty"))
            panel == Panel.DISPLAY -> material(item)
            panel == Panel.DATA -> data(item)
            else -> objectPanel(item, pose ?: item)
        }
    }
}

internal fun EditorScreen.propertyList(
    c: EditorCanvas, scroll: ScrollState, readOnly: Boolean, draw: Inspector.() -> Unit,
) {
    val measure = EditorCanvas(null, c.font, c.view, -1.0, -1.0, c.state).apply { interactive = false }
    val sizing = Column(layout.propertyBounds)
    Inspector(this, measure, sizing).draw()
    layout.fitProperties(sizing.height, scroll)
    val now = System.nanoTime()
    val bounds = layout.content
    c.slide(bounds, dockMotion.offset(bounds.w, now)) {
        inspectorFrame(c)
        val column = Column(layout.propertyBounds, scroll.offset)
        c.clipped(column.bounds) {
            c.slide(column.bounds, 0, dockMotion.pageOffset(now)) {
                val active = c.interactive
                if (readOnly) c.interactive = false
                try {
                    Inspector(this, c, column).draw()
                } finally {
                    c.interactive = active
                }
            }
        }
    }
}

internal class Inspector(val screen: EditorScreen, val c: EditorCanvas, val column: Column) {
    val scene = screen.scene
    private val rowHeight = screen.layout.inspector.control
    fun section(key: String, content: () -> Unit) {
        val title = tr(key)
        val expanded = (key in defaultGroups) xor (key in screen.folded)
        val box = column.next(rowHeight)
        val over = c.hit(key, box, title) {
            if (!screen.folded.add(key)) screen.folded.remove(key)
        }
        c.sectionSurface(box, expanded, over)
        c.glyph(if (expanded) Glyph.REMOVE else Glyph.ADD, box.left(26))
        c.caption(title, box.after(30).trim(8).inset(0, 4), fit = true)
        if (expanded) {
            column.space(4)
            content()
            column.space(5)
        }
    }

    fun row() = column.next(rowHeight, 4).inset(Column.INSET, 0)

    fun labeled(label: String): Box {
        val box = row()
        val field = Column.field(box, 1 + c.widthOf(label))
        c.caption(label, box.left(field.x - box.x - 5).after(1), theme.muted)
        return field
    }

    fun vector(
        label: String, suffix: String = "", range: IntRange = 0..2,
        value: (Int) -> Double, draw: (Int, Double, Box) -> Unit,
    ) {
        if (range.isEmpty()) return
        var field = labeled(label)
        val count = range.last - range.first + 1
        val needed = if (count == 1) 0 else range.maxOf { c.widthOf(number(value(it)) + suffix) } + 26
        val gap = Column.FIELD_GAP
        val stacked = needed > (column.rowWidth + gap) / count - gap
        if (!stacked && needed > field.cell(0, count, gap).w) field = row()
        for (i in range) {
            val part = when {
                !stacked -> field.cell(i - range.first, count, gap)
                i == range.first -> field
                else -> row().right(field.w)
            }
            draw(i, value(i), part)
        }
    }

    fun note(text: String, color: Int = theme.muted) = c.caption(text, row(), color, size = 1.5f)

    fun info(label: String, value: String) {
        c.caption(value, labeled(label), align = Align.RIGHT)
    }

    fun action(title: String, enabled: Boolean = true, click: () -> Unit) =
        c.button("property$title", row(), title, enabled = enabled, flat = true, align = Align.LEFT, click = click)

    fun check(label: String, value: Boolean, enabled: Boolean = true, set: (Boolean) -> Unit) =
        c.check("flag$label", row(), label, value, enabled) { set(!value) }

    fun numeric(
        id: String, label: String, value: Double, step: Double, suffix: String = "",
        box: Box = labeled(label), tint: Int = theme.muted, set: (Double) -> Unit,
    ) = numberInput(id, label, value, step, suffix, box, tint) { next, _ ->
        set(next)
        true
    }

    private fun numberInput(
        id: String, label: String, value: Double, step: Double, suffix: String, box: Box, tint: Int,
        write: (Double, Boolean) -> Boolean,
    ) {
        val input = screen.input.takeIf { screen.inputField == id }
        c.numeric(id, box, label, value, number(value) + suffix, step, input, screen.invalid, tint, {
            screen.edit(id, value.toString(), true) { raw ->
                val next = raw.trim().removeSuffix(suffix).trim().toDoubleOrNull()
                next != null && next.isFinite() && write(next, false)
            }
        }) { if (!write(it, true)) c.state.cancel() }
    }

    fun sliderValue(
        id: String, label: String, amount: Double, min: Double, max: Double, step: Double, suffix: String,
        set: (Double) -> Unit,
    ) {
        val line = row()
        val width = (c.widthOf(number(amount) + suffix) + 16).coerceIn(80, line.w / 2)
        c.caption(label, line.trim(width + 8), fit = true)
        numeric("$id.value", label, amount, step, suffix, line.right(width)) { set(it.coerceIn(min, max)) }
        c.slider(id, column.next(24, 6).inset(Column.INSET + 5, 0), label, amount, min, max, step, change = set)
    }

    private fun materialField(label: String): Box {
        val line = row()
        val field = Column.field(line, 0)
        c.caption(label, line.trim(field.w + 6).after(1), theme.muted, fit = true)
        return field
    }

    private fun texture(label: String, slot: Slot, path: String) {
        val line = materialField(label)
        val box = line.trim(rowHeight + 4)
        val name = path.substringAfterLast('/').ifEmpty { tr("inspector.built_in") }
        c.dropdown("texture.$slot", box, name, path.ifEmpty { label }) {
            screen.menu(box, initial = if (path.isEmpty()) 0 else 1) {
                add(Popup.Entry(tr("inspector.built_in"), icon = Glyph.RESET) {
                    val item = screen.draft ?: return@Entry
                    item.look = if (slot == Slot.DIFFUSE) item.look.copy(texture = "") else item.look.copy(glow = "")
                    scene.changed()
                })
                add(Popup.Entry(tr("inspector.texture_edit"), icon = Glyph.FOLDER) { screen.browse(slot) })
            }
        }
        c.iconButton("texture.open.$slot", line.right(rowHeight), Glyph.FOLDER, tr("inspector.texture_edit")) {
            screen.browse(slot)
        }
    }

    private fun asset(label: String, slot: Slot, path: String) {
        val box = labeled(label)
        val name = path.substringAfterLast('/').ifEmpty { if (slot == Slot.MODEL) tr("inspector.default_cube") else tr("inspector.built_in") }
        c.button("asset$slot", box, name, hint = path.ifEmpty { label }, style = ButtonStyle.ASSET, align = Align.LEFT) { screen.browse(slot) }
    }

    fun objectPanel(item: Placement, sampled: Placement) {
        val line = row()
        val actions = line.right(rowHeight * 2 + 4)
        c.button("rename", line.trim(actions.w + 4), item.name.ifBlank { tr("rename") }, hint = tr("rename"),
            align = Align.LEFT) { screen.rename(item) }
        c.iconButton("copy", actions.cell(0, 2, 4), Glyph.DUPLICATE, tr("inspector.duplicate")) {
            screen.duplicate(item)
        }
        c.iconButton("locate", actions.cell(1, 2, 4), Glyph.FOCUS, tr("inspector.frame_in_spectator_mode"),
            enabled = screen.canTravel()) { screen.travel(item) }
        asset(tr("model"), Slot.MODEL, item.look.model)
        column.space(6)
        section("section.preview") {
            val box = column.row(144)
            if (c.visible(box)) {
                c.previewFrame(box)
                val yaw = screen.previewYaw
                val pitch = screen.previewPitch
                c.hit("preview.rotate", box, tr("tool.rotate"), focusable = false) {
                    c.state.drag = Drag(c.mx, c.my) { x, y, _ ->
                        screen.previewYaw = yaw + (x - c.mx).toFloat() * .018f
                        screen.previewPitch = (pitch + (y - c.my).toFloat() * .018f).coerceIn(-1.57f, 1.57f)
                    }
                }
                val graphics = c.g
                if (graphics != null) scene.preview(item.id)?.let { renderer ->
                    graphics.model(renderer, box.x + 4, box.y + 4, box.w - 8, box.h - 8) {
                        tint = item.tintArgb
                        transform.rotateX(pitch).rotateY(yaw)
                    }
                }
            }
        }
        section("section.transform") {
            val world = item.category != Category.ITEM
            val frame = screen.poses.frame
            for (base in listOf(0, 6, 3)) {
                val title = when (base) {
                    0 -> if (world) tr("inspector.location") else tr("inspector.offset")
                    6 -> tr("inspector.rotation")
                    else -> tr("tool.scale")
                }
                val suffix = if (base == 6) "°" else ""
                vector(title, suffix, value = { axis ->
                    sampled.property(base + axis)
                }) { axis, value, box ->
                    val i = base + axis
                    numberInput("axis$i", "XYZ"[axis].toString(), value, if (base == 6) 0.5 else .01,
                        suffix, box, theme.axisLabel) { next, preview ->
                        screen.editField(keyAxes[i], next, frame, preview)
                    }
                }
            }
            val amount = sampled.physicsScale * 100.0
            val scale = tr("inspector.scale")
            val head = row()
            c.caption(scale, head.trim(108), fit = true)
            numberInput("scale.percent", scale, amount, 1.0, "%", head.right(100), theme.muted) { value, preview ->
                screen.editField("scale", value, frame, preview)
            }
            val limit = maxOf(400.0, item.physicsScale * 100.0)
            c.slider("scale.all", column.next(24, 6).inset(Column.INSET + 5, 0), scale, amount, 1.0, limit, 1.0) {
                if (!screen.editField("scale", it, frame, !c.keyboard)) c.state.cancel()
            }
            val label = tr("inspector.view_distance")
            val range = labeled(label)
            val tools = range.right(2 * range.h + 2)
            numberInput("range", label, item.values[9], 1.0, " m", range.trim(tools.w + 4), theme.muted) { next, preview ->
                screen.editField("range", next, frame, preview)
            }
            c.iconButton("reset", tools.cell(0, 2), Glyph.RESET, tr("inspector.reset")) { screen.resetPose() }
            c.iconButton("floor", tools.cell(1, 2), Glyph.GROUND, tr("floor"), enabled = world) { screen.snap(item) }
        }
        section("section.display") {
            info(tr("sort.type"), item.category.title)
            if (item.target.isNotEmpty()) note(item.target)
            check(tr("inspector.visible"), sampled.enabled) { screen.visible(item) }
            check(tr("inspector.cast_shadows"), item.shadows) { item.shadows = it; scene.changed() }
            if (item.category != Category.ITEM) {
                check(tr("inspector.collisions"), item.collision) { item.collision = it; scene.changed() }
            }
        }
    }

    fun material(item: Placement) {
        val look = item.look
        fun update(next: Appearance) {
            item.look = next
            scene.changed()
        }
        val title = tr("inspector.tint")
        val color = materialField(title)
        c.swatch("material.color", color, title, item.tint) {
            screen.showColorPicker(color, title, item.tint) { rgb ->
                if (screen.draft === item && item.tint != rgb && scene.canEdit) {
                    item.tint = rgb
                    scene.changed()
                }
            }
        }
        fun setStrength(amount: Double) {
            val value = amount.coerceIn(0.0, 100.0).roundToInt()
            if (item.tintStrength != value) {
                item.tintStrength = value
                scene.changed()
            }
        }
        val strength = tr("inspector.strength")
        val line = materialField(strength)
        val percent = line.right(minOf(line.w / 2, maxOf(64, c.widthOf("100%") + 12)))
        val amount = item.tintStrength.toDouble()
        c.slider("material.strength", line.trim(percent.w + 6), strength, amount, 0.0, 100.0, 1.0, change = ::setStrength)
        numeric("material.strength.value", strength, amount, 1.0, "%", percent, set = ::setStrength)
        texture(tr("inspector.base_texture"), Slot.DIFFUSE, look.texture)
        texture(tr("inspector.emission_texture"), Slot.EMISSIVE, look.glow)
        val variants = scene.model(item.id)?.variants?.names.orEmpty()
        val variant = look.variantIndex(variants)
        val selector = materialField(tr("inspector.variant"))
        c.dropdown("material.variant", selector, variants.getOrNull(variant) ?: tr("inspector.none"),
            tr("inspector.variant"), variants.isNotEmpty()) {
            screen.menu(selector, initial = variant + 1, searchable = variants.size > 6) {
                add(Popup.Entry(tr("inspector.none")) { update(look.copy(variant = null)) })
                for (name in variants) add(Popup.Entry(name) { update(look.copy(variant = name)) })
            }
        }
        val lighting = materialField(tr("inspector.lighting"))
        c.radio("material.lit", lighting.cell(0, 2, 0), tr("inspector.lit"), !look.unlit) {
            if (look.unlit) update(look.copy(unlit = false))
        }
        c.radio("material.unlit", lighting.cell(1, 2, 0), tr("inspector.flat"), look.unlit) {
            if (!look.unlit) update(look.copy(unlit = true))
        }
        var second: Box? = null
        fun flag(label: String, value: Boolean, id: String = "flag$label", set: (Boolean) -> Unit) {
            val spare = second
            second = null
            val box = when {
                c.widthOf(label) + 30 > (column.rowWidth - 16) / 2 -> row()
                spare != null -> spare
                else -> {
                    val pair = row()
                    second = pair.cell(1, 2, 16)
                    pair.cell(0, 2, 16)
                }
            }
            c.check(id, box, label, value) { set(!value) }
        }
        flag(tr("inspector.pbr"), look.pbr) { update(look.copy(pbr = it)) }
        flag(tr("inspector.normal_map"), look.normals) { update(look.copy(normals = it)) }
        flag(tr("light.emission"), look.emission) { update(look.copy(emission = it)) }
        flag(tr("inspector.transmission"), look.transmission) { update(look.copy(transmission = it)) }
        flag(tr("inspector.diffuse_transmission"), look.diffuseTransmission) { update(look.copy(diffuseTransmission = it)) }
        section("section.channels") {
            second = null
            for (channel in Channel.entries) {
                flag(channel.label, look[channel], "channel$channel") { update(look.toggle(channel)) }
            }
            action(tr("inspector.reset_channels")) { update(look.copy(disabled = 0)) }
        }
    }

    fun data(item: Placement) {
        section("section.mesh") {
            val model = scene.model(item.id)
            val mesh = model?.mesh
            if (model == null || mesh == null) note(tr("inspector.no_mesh")) else {
                info(tr("inspector.vertices"), mesh.vertexCount.toString())
                info(tr("inspector.triangles"), mesh.triangleCount.toString())
                info(tr("inspector.mesh_memory"), number(mesh.byteSize / 1048576.0) + " MiB")
                info(tr("inspector.parts"), model.parts.size.toString())
                info(tr("inspector.bones"), (model.skeleton?.size ?: 0).toString())
                info(tr("inspector.lights"), model.lights.size.toString())
                info(tr("inspector.bodies"), model.dynamics.bodies.size.toString())
                info(tr("inspector.constraints"), model.dynamics.joints.size.toString())
                info(tr("inspector.cloth"), (model.dynamics.cloth.size + item.simulation.setup.layers.size).toString())
                info(tr("inspector.draw_mode"), scene.actualMode(item.id)?.toString() ?: "—")
                model.issueSummary()?.let { note(it, theme.focus) }
            }
        }
        section("section.resources") {
            note(item.look.model.ifBlank { tr("inspector.default_cube") })
            asset(tr("inspector.replace"), Slot.MODEL, item.look.model)
            action(tr("inspector.reload")) { scene.reload() }
        }
    }

    fun render() {
        val loader = ShaderLoaders.active
        val stats = ClientEntrypoint.scene
        section("section.pipeline") {
            info(tr("inspector.pipeline"), loader?.id ?: "RenderMesh")
            if (loader != null) {
                info(tr("inspector.indexed"), stats.indexedShaderInstances.toString())
                info(tr("inspector.streamed"), stats.streamedShaderInstances.toString())
                info(tr("inspector.pbr2"), if (loader.supportsPbr) tr("inspector.supported") else tr("inspector.unsupported"))
            }
            val format = when (scene.format) {
                PbrFormat.LAB_PBR -> "LabPBR"
                PbrFormat.OLD_PBR -> "OldPBR"
                null -> tr("inspector.off")
            }
            action(tr("inspector.format", format)) { scene.switchFormat() }
            action(tr("inspector.draw_mode2", scene.mode)) { scene.switchMode() }
            check(tr("inspector.full_bright"), scene.bright) { scene.switchLight() }
            sliderValue("detail", tr("inspector.pixel_error"), stats.animationPixelError.toDouble(), 0.0, 8.0, .01, " px") {
                scene.configure(scene.settings.copy(pixelError = it.coerceIn(0.0, 8.0).toFloat()))
            }
        }
        section("section.iris") {
            val available = IrisControl.available
            info(tr("inspector.version"), if (available) IrisControl.version else tr("inspector.unavailable"))
            check(tr("inspector.shaders"), IrisControl.enabled, available) { screen.irisToggle() }
            action(IrisControl.selected.removeSuffix(".zip"), available) { screen.irisToggle(true) }
            action(tr("inspector.shader_settings"), available) { screen.irisSettings() }
            if (available) {
                note(tr("inspector.unbound_reflections"))
                val buttons = row()
                c.button("cloud", buttons.cell(0, 2), tr("inspector.clouds"), flat = true) { screen.reflections(false) }
                c.button("world", buttons.cell(1, 2), tr("inspector.world_space"), flat = true) { screen.reflections(true) }
            }
        }
        val light = scene.lighting
        val options = light.options
        section("section.environment") {
            if (!ShaderLoaders.supportsWorldLighting) note(tr("inspector.requires_native_rendering"), theme.focus)
            val choice = row()
            c.dropdown("light.map", choice, light.label, tr("section.environment")) {
                screen.menu(choice, tr("section.environment"), light.choices.indexOf(options.environment).coerceAtLeast(0)) {
                    for (entry in light.choices) add(Popup.Entry(light.labelFor(entry)) {
                        light.configure(options.copy(environment = entry))
                    })
                }
            }
            fun intensity(name: String, amount: Int, max: Int = 400, update: (Int) -> LightingOptions) {
                val label = tr("light.$name")
                sliderValue("light/$name", label, amount.toDouble(), 0.0, max.toDouble(), 1.0, "%") {
                    light.configure(update(it.roundToInt()))
                }
            }
            intensity("brightness", options.brightness) { options.copy(brightness = it) }
            if (light.followsWorld) {
                intensity("sunlight", options.sunlight) { options.copy(sunlight = it) }
                intensity("moonlight", options.moonlight) { options.copy(moonlight = it) }
                intensity("emission", options.emission) { options.copy(emission = it) }
                intensity("bloom", options.bloom, 150) { options.copy(bloom = it) }
                check(tr("inspector.reflections"), options.reflections) { light.configure(options.copy(reflections = it)) }
                check(tr("inspector.shadows"), options.shadows) { light.configure(options.copy(shadows = it)) }
                check(tr("inspector.world_lighting"), options.surfaces) { light.configure(options.copy(surfaces = it)) }
            } else if (options.environment != LightingOptions.DISABLED) {
                sliderValue("rotation", tr("inspector.rotation2"), options.rotation.toDouble(), 0.0, 359.0, 1.0, "°") {
                    light.configure(options.copy(rotation = Math.floorMod(it.roundToInt(), 360)))
                }
            }
        }
    }

    private companion object {
        val defaultGroups = setOf("physics.motion", "physics.rigid", "physics.cloth", "section.scene", "section.mesh", "section.transform", "section.iris", "section.pipeline", "section.action")
    }
}
