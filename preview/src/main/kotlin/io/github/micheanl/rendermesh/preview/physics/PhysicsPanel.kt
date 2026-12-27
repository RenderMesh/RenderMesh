package io.github.micheanl.rendermesh.preview.physics

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.dynamics.RigidBody
import io.github.micheanl.rendermesh.geometry.Topology
import io.github.micheanl.rendermesh.preview.editor.EditorScreen
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.ui.*
import io.github.micheanl.rendermesh.preview.ui.panels.*
import kotlin.math.roundToInt

internal fun EditorScreen.physicsPanel(c: EditorCanvas) {
    val item = draft
    val model = item?.let { scene.model(it.id) }
    propertyList(c, simulationScroll, !scene.canEdit) {
        when {
            item == null -> note(tr("control.empty"))
            item.category == Category.ITEM -> note(tr("physics.held"))
            model == null || !scene.ready(item) -> {
                if (scene.failed(item)) note(tr("load.failed"), theme.error) else note(tr("loading"))
            }
            else -> simulationControls(item, model)
        }
    }
}

private fun Inspector.simulationControls(item: Placement, model: Model) {
    val settings = item.simulation
    val setup = settings.setup
    val runtime = scene.physics(item.id)
    val running = setup.available(model)
    val imported = model.dynamics.cloth.size
    val patchCount = imported + setup.layers.size
    val bodies = model.dynamics.bodies

    fun set(next: SimulationSettings) {
        if (next == item.simulation) return
        next.validate()
        item.simulation = next
        scene.changed()
    }
    fun build(next: SimulationSetup) = set(settings.copy(setup = next))

    val title = column.row(24)
    val actions = row().let { it.left(minOf(it.w, it.h * 4 + 9)) }
    val rate = number(settings.speed) + "×"
    c.caption(item.name, title.trim(c.widthOf(rate) + 8), theme.focus)
    c.caption(rate, title, theme.muted, Align.RIGHT)
    val playback = scene.playback?.takeIf { item.motion.animated || item.animation >= 0 }
    val paused = settings.paused || playback?.paused == true
    c.iconButton("motion.toggle", actions.cell(0, 4, 3), if (paused) Glyph.PLAY else Glyph.PAUSE, tr(if (paused) "play" else "physics.pause"), enabled = running) {
        if (playback?.paused == true) playback.toggle()
        set(settings.copy(paused = !paused))
    }
    c.iconButton("motion.step", actions.cell(1, 4, 3), Glyph.NEXT, tr("physics.step"), enabled = runtime != null && paused) {
        runtime?.step()
    }
    c.iconButton("motion.reset", actions.cell(2, 4, 3), Glyph.REFRESH, tr("reset"), enabled = running) {
        scene.resetPhysics(item.id)
    }
    c.iconButton("simulation.restore", actions.cell(3, 4, 3), Glyph.RESET, tr("physics.defaults")) {
        screen.menu(actions, tr("physics.defaults")) {
            add(Popup.Entry(tr("cancel")) {})
            add(Popup.Entry(tr("reset")) {
                item.simulation = SimulationSettings()
                scene.changed()
                scene.resetPhysics(item.id)
            })
        }
    }
    if (scene.physicsFailed(item.id)) note(tr("physics.failed"), theme.error)

    section("physics.motion") {
        check(tr("physics.blocks"), settings.blocks) { set(settings.copy(blocks = it)) }
        if (settings.blocks) value("range", settings.range, 1.0, 16.0, .1) { set(settings.copy(range = it)) }
        value("rate", settings.speed, .05, 4.0, .01) { set(settings.copy(speed = it)) }
        value("gravity", settings.gravity, -100.0, 100.0, .1) { set(settings.copy(gravity = it)) }
        vector(tr("physics.wind"), value = { axis ->
            when (axis) {
                0 -> settings.windX
                1 -> settings.windY
                else -> settings.windZ
            }
        }) { axis, amount, field ->
            numeric("physics.wind$axis", "XYZ"[axis].toString(), amount, .1, "", field, theme.axisLabel) {
                val v = it.coerceIn(-100.0, 100.0)
                set(when (axis) {
                    0 -> settings.copy(windX = v)
                    1 -> settings.copy(windY = v)
                    else -> settings.copy(windZ = v)
                })
            }
        }
    }

    section("physics.rigid") {
        check(tr("physics.enable"), setup.rigid && bodies.isNotEmpty(), bodies.isNotEmpty()) { build(setup.copy(rigid = it)) }
        info(tr("physics.counts"), "${bodies.size} / ${model.dynamics.joints.size}")
        if (runtime?.hasBodies == true) info(tr("physics.solver"), tr(if (runtime.bodiesOnGpu) "physics.gpu" else "physics.cpu"))
        if (bodies.isEmpty()) return@section
        val i = screen.bodyIndex.coerceIn(bodies.indices)
        val body = bodies[i]
        val selected = labeled(tr("physics.body"))
        fun name(index: Int) = bodies[index].name.ifBlank { tr("physics.body_index", index + 1) }
        c.dropdown("rigid.body", selected, name(i), tr("physics.body")) {
            screen.menu(selected, tr("physics.body"), i, searchable = true) {
                for (index in bodies.indices) add(Popup.Entry(name(index)) {
                    screen.bodyIndex = index
                })
            }
        }
        info(tr("physics.shape"), tr("shape." + body.shape.name.lowercase()))
        if (body.mode == RigidBody.Mode.BONE) {
            note(tr("physics.kinematic"))
            return@section
        }
        val source = setup.bodies[i] ?: BodyProperties(body)
        fun apply(next: BodyProperties) = build(setup.copy(bodies = setup.bodies + (i to next)))
        value("mass", source.mass.toDouble(), 0.0, 10000.0, .01) { apply(source.copy(mass = it.toFloat())) }
        value("damping", source.damping.toDouble()) { apply(source.copy(damping = it.toFloat())) }
        value("angular", source.angular.toDouble()) { apply(source.copy(angular = it.toFloat())) }
        value("friction", source.friction.toDouble(), 0.0, 4.0) { apply(source.copy(friction = it.toFloat())) }
        value("bounce", source.bounce.toDouble()) { apply(source.copy(bounce = it.toFloat())) }
        action(tr("physics.restore_body"), i in setup.bodies) { build(setup.copy(bodies = setup.bodies - i)) }
    }

    jointControls(model.dynamics.joints, setup, { index ->
        bodies.getOrNull(index)?.name?.ifBlank { tr("physics.body_index", index + 1) } ?: tr("joint.world")
    }, ::build)

    section("physics.cloth") {
        check(tr("physics.cloth_enable"), setup.cloth && patchCount > 0, patchCount > 0) { build(setup.copy(cloth = it)) }
        if (runtime?.hasCloth == true) info(tr("physics.solver"), tr(if (runtime.clothOnGpu) "physics.gpu" else "physics.cpu"))
        val create = row()
        c.button("fabric.new", create, tr("physics.add"), flat = true, align = Align.LEFT) {
            val used = model.dynamics.cloth.mapTo(HashSet()) { it.material }
            setup.layers.mapTo(used) { it.part }
            val parts = model.parts.indices.filter {
                it !in used && model.parts[it].topology == Topology.TRIANGLES && model.parts[it].indexCount >= 3
            }
            screen.menu(create, tr("physics.part"), searchable = parts.size > 8) {
                if (parts.isEmpty()) add(Popup.Entry(tr("physics.none"), enabled = false) {})
                for (part in parts) add(Popup.Entry(partName(model, part)) {
                    val layer = FabricLayer(part, PinEdge.available(model, part).first())
                    build(setup.copy(cloth = true, layers = setup.layers + layer))
                    screen.fabricIndex = patchCount
                })
            }
        }
        if (patchCount == 0) return@section
        val index = screen.fabricIndex.coerceIn(0, patchCount - 1)
        val original = model.dynamics.cloth.getOrNull(index)
        val layer = setup.layers.getOrNull(index - imported)
        val id = if (layer == null) index else -layer.part - 1
        fun name(i: Int): String {
            val patch = model.dynamics.cloth.getOrNull(i)
            return if (patch == null) partName(model, setup.layers[i - imported].part)
            else patch.name.ifBlank { partName(model, patch.material) }
        }
        val part = name(index)
        val title = tr("physics.part")
        val box = labeled(title)
        c.dropdown("fabric.layer", box, part, title) {
            screen.menu(box, title, index, searchable = patchCount > 8) {
                for (n in 0 until patchCount) add(Popup.Entry(name(n)) { screen.fabricIndex = n })
            }
        }
        if (layer != null) {
            val edge = labeled(tr("physics.pin"))
            fun update(next: FabricLayer) = build(setup.copy(layers = setup.layers.map { if (it.part == layer.part) next else it }))
            c.dropdown("fabric.pin", edge, layer.edge.title, tr("physics.pin")) {
                val edges = PinEdge.available(model, layer.part)
                screen.menu(edge, tr("physics.pin"), edges.indexOf(layer.edge)) {
                    for (value in edges) add(Popup.Entry(value.title) {
                        update(layer.copy(edge = value))
                    })
                }
            }
            if (layer.edge != PinEdge.FREE) value("band", layer.band.toDouble(), 0.0, .5, .001) { update(layer.copy(band = it.toFloat())) }
        } else if (original != null) {
            info(tr("physics.anchors"), "${original.pins.size} / ${original.anchors.size}")
        }
        val params = setup.fabrics[id] ?: original?.let(::FabricProperties) ?: FabricProperties()
        fun apply(next: FabricProperties) = build(setup.copy(fabrics = setup.fabrics + (id to next)))
        value("cloth_mass", params.mass.toDouble(), .001, 10000.0, .01) { apply(params.copy(mass = it.toFloat())) }
        value("iterations", params.iterations.toDouble(), 1.0, 16.0, 1.0) { apply(params.copy(iterations = it.roundToInt())) }
        value("stretch", params.stretch.toDouble()) { apply(params.copy(stretch = it.toFloat())) }
        value("bend", params.bend.toDouble()) { apply(params.copy(bend = it.toFloat())) }
        value("cloth_damping", params.damping.toDouble()) { apply(params.copy(damping = it.toFloat())) }
        value("drag", params.drag.toDouble()) { apply(params.copy(drag = it.toFloat())) }
        value("lift", params.lift.toDouble()) { apply(params.copy(lift = it.toFloat())) }
        value("cloth_friction", params.friction.toDouble(), 0.0, 4.0) { apply(params.copy(friction = it.toFloat())) }
        value("margin", params.margin.toDouble(), 0.0, 1.0, .001) { apply(params.copy(margin = it.toFloat())) }
        check(tr("physics.self"), params.selfCollision) { apply(params.copy(selfCollision = it)) }
        action(tr("physics.restore_patch"), id in setup.fabrics) { build(setup.copy(fabrics = setup.fabrics - id)) }
        if (layer != null) action(tr("physics.remove")) {
            build(setup.copy(layers = setup.layers - layer, fabrics = setup.fabrics - id))
            screen.fabricIndex = (index - 1).coerceAtLeast(0)
        }
    }
}

private fun partName(model: Model, index: Int): String {
    val part = model.parts.getOrNull(index) ?: return tr("physics.missing_part", index + 1)
    return "${index + 1}  " + part.name.ifBlank { part.material.name.ifBlank { tr("slot.unnamed") } }
}

private fun Inspector.value(
    id: String, amount: Double, min: Double = 0.0, max: Double = 1.0, step: Double = .005, set: (Double) -> Unit,
) {
    val label = tr("physics.$id")
    val key = "sim.$id"
    if (max <= 100) sliderValue(key, label, amount, min, max, step, "", set)
    else numeric("$key.value", label, amount, step) { set(it.coerceIn(min, max)) }
}
