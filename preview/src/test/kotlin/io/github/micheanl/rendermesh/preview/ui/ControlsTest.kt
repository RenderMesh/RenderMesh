package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.commands.*
import io.github.micheanl.rendermesh.preview.playback.FramePoint
import io.github.micheanl.rendermesh.preview.playback.Motion
import io.github.micheanl.rendermesh.preview.scene.Category
import io.github.micheanl.rendermesh.preview.scene.Placement
import io.github.micheanl.rendermesh.preview.scene.SceneEdit

internal fun controlChecks() {
    checkStrip()
    checkBindings()
    pointerChecks()
    resetPoseChecks()
    val layout = EditorLayout(Viewport(1280, 720))
    layout.open(Page.TREE)
    layout.open(Page.INSPECTOR)
    layout.open(Page.INSPECTOR)
    layout.open(Page.RENDER)
    layout.toggleClean()
    check(layout.dismiss() && layout.page == Page.RENDER)
    check(layout.dismiss() && layout.page == Page.INSPECTOR)
    check(layout.dismiss() && layout.page == Page.TREE)
    check(layout.dismiss() && layout.page == Page.SCENE && !layout.dismiss())
    layout.open(Page.HISTORY)
    layout.open(Page.PHYSICS)
    layout.open(Page.HISTORY)
    check(layout.dismiss() && layout.page == Page.SCENE)
    layout.open(Page.RENDER)
    layout.open(Page.PHYSICS)
    layout.show(Page.SCENE)
    check(!layout.dismiss())
}

private fun EditorLayout.selectionButtons() = listOf(selectionModel, selectionFocus, selectionGround, selectionReset)

private fun checkStrip() {
    for (width in listOf(320, 800, 1200, 1920, 3440)) for (height in listOf(240, 720, 1080, 1600)) {
        for (view in gameViews(width, height)) {
            val scene = EditorLayout(view)
            for (selected in listOf(false, true)) {
                scene.show(Page.SCENE)
                scene.measureObjects(4, selected)
                check(!scene.objectsVisible && scene.tree.empty && scene.selection.empty)
                check(scene.at(view.width / 2.0, view.height / 2.0) == Page.SCENE)
                for ((i, target) in scene.strip.targets.withIndex()) {
                    val action = io.github.micheanl.rendermesh.preview.ui.combine.ToolAction.entries[i]
                    check(scene.onTool(target.cx.toDouble(), target.cy.toDouble()) == action.visible(selected))
                    check(!scene.onTool(target.cx.toDouble(), target.bottom.toDouble()))
                }
                scene.toggleObjects()
                check(scene.objectsVisible && scene.listRows == 4)
                val occupied = buildList {
                    add(scene.tree)
                    if (selected) {
                        add(scene.selection)
                    }
                }
                check(scene.selection.empty == !selected)
                for (box in occupied) {
                    check(box.intersect(view.screen) == box && box.h >= 24)
                    check(occupied.count { !it.intersect(box).empty } == 1)
                    check(box.intersect(scene.cameraArea).empty)
                }
                check(scene.tree.w * 2 < view.width && scene.tree.x == scene.strip.right + EditorLayout.MARGIN)
                check(scene.tree.y == EditorLayout.MARGIN)
                check(scene.list.y == scene.tree.y + EditorLayout.TREE_HEADER)
                check(scene.scrollWhileEditing("filter", scene.list.cx.toDouble(), scene.list.cy.toDouble()))
                check(!scene.scrollWhileEditing("rename.1", scene.list.cx.toDouble(), scene.list.cy.toDouble()))
                check(!scene.scrollWhileEditing("filter", scene.tree.x - 1.0, scene.tree.cy.toDouble()))
                val top = listOf(scene.search, scene.scope, scene.options)
                check(top.first().x == scene.tree.x && top.last().right == scene.tree.right)
                check(top.all { it.y == scene.tree.y && it.bottom == scene.filterBar.bottom })
                check(top.zipWithNext().all { (a, b) -> a.right + 3 == b.x })
                check(scene.filterBar.bottom < scene.treeBody.y && scene.treeBody.bottom == scene.tree.bottom)
                check(scene.list == scene.treeBody.panelInset())
                check(scene.search.w >= 166)
                if (scene.filterBar.w >= 397) check(scene.search.w >= 220)
                val title = scene.scope.inset(7, 5).after(if (scene.scopeIcon) 24 else 0).trim(20)
                val category = LabelLayout(view, title, 18, view.textPixels(theme.size), fit = true, shadow = false)
                check(category.overflow == 0 && category.capacity >= 18)
                for (filled in listOf(false, true)) {
                    val bar = SearchField(scene.search, filled)
                    check(bar.clear.empty != filled && bar.clear.intersect(bar.target).empty)
                    check(bar.target.intersect(bar.text) == bar.text && bar.text.w > 100)
                    check(bar.clear.right == scene.search.right && bar.target.right == bar.clear.x)
                }
                check(scene.at(scene.list.cx.toDouble(), scene.list.cy.toDouble()) == Page.TREE)
                if (selected) {
                    check(scene.tree.bottom + EditorLayout.GAP == scene.selection.y)
                    val row = scene.selectionButtons()
                    check(row.first().x == scene.search.x && row.last().x == scene.options.x)
                    check(row.all { it.w == it.h } && scene.options.w == scene.options.h)
                    check(scene.selectionModel.right + 3 == scene.selectionFocus.x)
                    check(scene.selectionGround.right + 3 == scene.selectionReset.x)
                    check(scene.selectionFocus.right + 12 <= scene.selectionGround.x)
                    check(row.all { it.y == scene.selection.y && it.h == scene.filterBar.h })
                    check(row.zipWithNext().all { (a, b) -> a.right + 3 <= b.x })
                    check(row.all { scene.at(it.cx.toDouble(), it.cy.toDouble()) == Page.INSPECTOR })
                    check(scene.selectionBody.bottom == scene.selection.bottom)
                    check(scene.at(scene.selection.cx.toDouble(), scene.selection.cy.toDouble()) == Page.INSPECTOR)
                    for ((line, first) in listOf(0, 6, 3, 9).withIndex()) {
                        val label = scene.fieldLabel(line)
                        val field = scene.field(first)
                        check(label.h == label.w && label.y == field.y && label.h == field.h)
                        check(label.right + EditorLayout.GAP == field.x)
                        check(scene.blocksGizmo(label.cx.toDouble(), label.cy.toDouble()))
                        check(!scene.onTool(label.cx.toDouble(), label.cy.toDouble()))
                    }
                } else {
                    check(scene.selectionButtons().all { it.empty })
                }
                scene.toggleObjects()
                check(scene.tree.empty && scene.selection.empty)
                check(scene.search.empty && scene.scope.empty && scene.options.empty)
                check(scene.selectionButtons().all { it.empty })
                check((0..3).all { scene.fieldLabel(it).empty } && (0..9).all { scene.field(it).empty })
                scene.toggleObjects()
                check(scene.objectsVisible)
                scene.open(Page.TREE)
                check(scene.dismiss())
            }
        }
    }
}

private fun checkBindings() {
    val custom = mapOf("move" to "g")
    check(Keymap.lookup("g", custom) == Command.MOVE)
    check(Keymap.label(Command.GRAB, custom).isEmpty())
    check(Keymap.lookup("s", emptyMap()) == null)
    check(Keymap.label(Command.FOCUS, mapOf("timeline" to "f")) == "F")
    check(Keymap.lookup("f", emptyMap()) == Command.FOCUS)
    check(Keymap.lookup("g", emptyMap(), flightKey = true) == null)
    check(Keymap.lookup("g", custom, flightKey = true) == Command.MOVE)
    check(Keymap.lookup("alt+s", emptyMap()) == Command.RESIZE)
    check(Keymap.lookup("ctrl+s", emptyMap()) == Command.SAVE)
    check(Keymap.lookup("ctrl+alt+s", emptyMap()) == Command.SETTINGS)
    check(Keymap.lookup("1", emptyMap()) == Command.MOVE)
    check(Keymap.lookup("2", emptyMap()) == Command.ROTATE)
    check(Keymap.lookup("3", emptyMap()) == Command.SCALE)
    for (command in Command.entries) {
        val label = Keymap.label(command, emptyMap())
        check(Keymap.lookup(label.lowercase(), emptyMap()) == command)
        check(!command.label.startsWith("rendermesh_preview."))
    }
}

private fun pointerChecks() {
    val gesture = ViewportPress(100.0, 200.0)
    check(!gesture.drag(101.0, 199.0) && gesture.canOpenMenu)
    check(gesture.drag(106.0, 200.0) && !gesture.canOpenMenu)
    check(gesture.drag(100.0, 200.0) && !gesture.canOpenMenu)
    val camera = ViewportPress(40.0, 40.0)
    camera.navigate()
    check(!camera.canOpenMenu)
    val axis = DragDistance(10.0)
    check(axis.update(34.0, false) == 24.0)
    check(axis.update(54.0, true) == 26.0)
    check(axis.update(54.0, false) == 26.0)
    check(axis.update(28.0, false) == 0.0)
    val rotation = DragDistance(Math.toRadians(179.0))
    val change = rotation.update(Math.toRadians(-171.0), true, angular = true)
    check(kotlin.math.abs(Math.toDegrees(change) - 1.0) < 1e-9)
    val next = rotation.update(Math.toRadians(179.0), false, angular = true)
    check(kotlin.math.abs(Math.toDegrees(next) + 9.0) < 1e-9)
}

private fun resetPoseChecks() {
    val world = Placement(1).apply { moveTo(-4.25, 8.5, 1.25); set(7, 45.0); set(4, 2.0); set(9, 54.0) }
    val hand = Placement(2, category = Category.ITEM).apply { moveTo(10.0, 12.0, 6.0); set(0, .5) }
    val edit = SceneEdit(listOf(world, hand), listOf(1L, 2L))
    edit.resetPose(0)
    val a = checkNotNull(edit[1L])
    val b = checkNotNull(edit[2L])
    check(a.x == -5.0 && a.y == 8.0 && a.z == 1.0 && a.values[7] == 0.0 && a.values[4] == 1.0)
    check(b.x == 10.0 && b.values[0] == 0.0 && b.values[4] == 1.0)
    check(world.x == -4.25 && hand.x == 10.5 && edit.primary == 2L)
    check(!a.motion.animated && !b.motion.animated)
    val motion = Motion(mapOf(7 to listOf(FramePoint(0, 45.0))))
    val keyed = SceneEdit(listOf(world.copy(motion = motion)), listOf(1L))
    keyed.resetPose(15)
    check(keyed[1L]?.motion?.channels?.keys == setOf(7))
    check(keyed[1L]?.axisValue(7, 15) == 0.0 && keyed[1L]?.axisValue(7, 0) == 45.0)
}
