package io.github.micheanl.rendermesh.preview.ui.panels

import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.preview.ui.Box
import io.github.micheanl.rendermesh.preview.ui.panelInset
import io.github.micheanl.rendermesh.preview.viewport.SurfaceTree
import org.joml.Vector3d
import org.joml.Vector4f

internal fun debugChecks() {
    for (width in listOf(120, 1024)) {
        val view = Box(110, 74, width, 361)
        val stats = debugStatsBox(view, 245)
        check(stats.y == view.y + 10 && stats.x >= view.x + 10 && stats.right == view.right - 10)
        check(stats.panelInset().h == 24 && stats.panelInset().bottom == stats.bottom - 11)
        check(stats.intersect(view) == stats)
    }
    val layers = mutableSetOf<String>()
    for (name in listOf("bounds", "bones", "wire", "normals", "stats")) {
        debugLayers(layers, listOf(name))
        debugLayers(layers, listOf(name, "on"))
        check(name in layers)
    }
    for (args in listOf(emptyList(), listOf("bad"), listOf("bounds", "maybe"), listOf("off", "on"))) {
        check(runCatching { debugLayers(layers, args) }.exceptionOrNull() is IllegalArgumentException)
        check(layers.size == 5)
    }
    debugLayers(layers, listOf("wire", "off"))
    check("wire" !in layers && layers.size == 4)
    debugLayers(layers, listOf("off"))
    check(layers.isEmpty())
    for (count in listOf(0, 1, 127, 128, 129, 10000, Int.MAX_VALUE)) {
        val samples = mutableSetOf<Int>()
        debugSample(count) { check(it in 0 until count && samples.add(it)) }
        check(samples.size == minOf(count, 128))
    }
    val a = Vector4f(-2f, 0f, .5f, 1f)
    val b = Vector4f(2f, 0f, .5f, 1f)
    check(clipDebugLine(a, b, true) && a.x == -1f && b.x == 1f)
    a.z = -.5f
    b.z = -.5f
    check(!clipDebugLine(a, b, true) && clipDebugLine(a, b, false))
    a.x = Float.NaN
    check(!clipDebugLine(a, b, false))
    RenderDSL.model {
        point(vertex(7f, 8f, 9f))
        line(vertex(-5f, 0f, 0f), vertex(5f, 0f, 0f))
        triangle(vertex(1f, 0f, 0f), vertex(0f, 2f, 0f), vertex(0f, 0f, 3f))
    }.use { model ->
        val tree = SurfaceTree(model)
        val x = Vector3d()
        val y = Vector3d()
        val z = Vector3d()
        tree.triangle(0, x, y, z)
        check(x.x == 1.0 && y.y == 2.0 && z.z == 3.0)
        check(runCatching { tree.triangle(1, x, y, z) }.exceptionOrNull() is IllegalArgumentException)
    }
}
