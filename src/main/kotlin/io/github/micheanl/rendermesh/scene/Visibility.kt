package io.github.micheanl.rendermesh.scene

import io.github.micheanl.rendermesh.ffm.InstancePlan

internal fun InstancePlan.collect(
    batches: List<ModelBatch>, sort: Boolean = false, glass: Boolean = false, entities: Boolean = false, shadow: Boolean = false,
) {
    var group = 0
    for (i in batches.indices) {
        val model = batches[i]
        if (entities && (i == 0 || model.renderer?.model !== batches[i - 1].renderer?.model ||
                model.renderer?.parts !== batches[i - 1].renderer?.parts ||
                (model.mesh.skin?.pose?.devicePose == null) != (batches[i - 1].mesh.skin?.pose?.devicePose == null) ||
                (model.mesh.dynamic == null) != (batches[i - 1].mesh.dynamic == null))) group = i + 1
        val start = if (entities && model.renderer == null) -1 else model.firstVisible(shadow)
        if (start < 0) {
            batch(model.mesh.bounds, 0f, false)
            continue
        }
        for (j in start until model.instances.size) {
            val item = model.instances[j]
            if (!item.visible || shadow && !item.castsShadow) continue
            add(item.transform, item.tint, item.light, j, item.castsShadow)
        }
        val sorted = !entities && (model.draws.hasBlendedGlass ||
            sort && (model.draws.hasTranslucency || glass && model.draws.refractionLod >= 0f))
        val margin = model.mesh.visibilityMargin()
        batch(
            model.mesh.bounds, margin, sorted,
            !entities && model.draws.emits, !entities && model.draws.ranges(false, false, false).isNotEmpty(),
            if (entities && model.entities?.canSharePoseMesh == true) group else 0,
            if (entities) model.mesh.skin?.currentBounds else null,
        )
    }
}
