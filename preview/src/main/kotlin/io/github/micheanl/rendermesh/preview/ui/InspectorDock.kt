package io.github.micheanl.rendermesh.preview.ui

import io.github.micheanl.rendermesh.preview.scene.Panel

internal class InspectorDock(view: Viewport, private val space: Box) {
    val control = (view.span(10) + 10).coerceIn(30, 56)
    private val gap = 3
    private val navigationCount = 1 + InspectorTab.header.size
    private val actionCount = 4
    private val count = navigationCount + actionCount
    private val maxSide = (space.w - 12 - (count - 2) * gap) / count
    private val side = minOf(control + 4, maxSide)
    private val bar = space.row(0, side)
    private val navigation = bar.left(navigationCount * (side + gap) - gap)
    private val actions = bar.right(actionCount * (side + gap) - gap)
    val back = navigation.left(side)
    val focus = actions.cell(0, actionCount, gap)
    val handles = actions.cell(1, actionCount, gap)
    val more = actions.cell(2, actionCount, gap)
    val delete = actions.cell(3, actionCount, gap)
    private val edge = side + 4
    val capacity = space.h - edge - MenuStyle.INSETS
    var bounds = space
        private set
    val body get() = bounds.row(edge, bounds.h - edge)
    val inner get() = body.panelInset().inset(2, 0)

    fun fit(height: Int) {
        val total = height.coerceIn(1, capacity) + space.h - capacity
        if (bounds.h != total) bounds = space.row(0, total)
    }

    fun tab(i: Int) = navigation.cell(i + 1, navigationCount, gap)
}

internal val Page.docked get() = this == Page.INSPECTOR || this == Page.RENDER || this == Page.PHYSICS

internal enum class InspectorTab(val panel: Panel, val icon: Glyph) {
    OBJECT(Panel.BASE, Glyph.MODEL),
    MATERIAL(Panel.DISPLAY, Glyph.PALETTE),
    DATA(Panel.DATA, Glyph.INSPECTOR),
    PHYSICS(Panel.COLLISION, Glyph.PHYSICS),
    RENDER(Panel.RENDER, Glyph.RENDER);

    companion object {
        val header = listOf(DATA)
    }

    fun selected(page: Page, current: Panel) = when (page) {
        Page.RENDER -> this == RENDER
        Page.PHYSICS -> this == PHYSICS
        Page.INSPECTOR -> current == panel
        else -> false
    }
}
