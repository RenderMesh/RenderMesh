package io.github.micheanl.rendermesh.preview.library

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.format.block.BlockDefinition
import io.github.micheanl.rendermesh.format.collada.SceneDocument
import io.github.micheanl.rendermesh.io.ImportIssue
import io.github.micheanl.rendermesh.preview.ui.tr

internal fun Model.documentLines(): List<String> = buildList {
    when (val doc = document) {
        is SceneDocument -> {
            add("COLLADA ${doc.version}")
            listOf(doc.sceneName, doc.sceneAsset?.title, doc.asset?.title, doc.asset?.subject)
                .firstOrNull { !it.isNullOrBlank() }?.let { add(it.take(50)) }
            val kin = doc.kinematics
            if (!kin.isEmpty) {
                add(tr("assetdetails.rigs_joints_scenes", kin.models.size, kin.joints.size, kin.scenes.size))
                if (kin.models.isNotEmpty()) {
                    add(tr("assetdetails.links_axes", kin.models.values.sumOf { it.links.size }, kin.models.values.sumOf { it.axes.size }))
                }
            }
            if (doc.formulas.isNotEmpty()) add(tr("assetdetails.formulas", doc.formulas.size))
            if (doc.nodes.isNotEmpty()) add(tr("assetdetails.nodes", doc.nodes.size))
            if (doc.cameras.isNotEmpty() || doc.lights.isNotEmpty()) add(tr("assetdetails.cameras_lights", doc.cameras.size, doc.lights.size))
            if (doc.materials.isNotEmpty() || doc.effects.isNotEmpty()) add(tr("assetdetails.materials_effects", doc.materials.size, doc.effects.size))
        }
        is BlockDefinition -> {
            add(when (doc.kind) {
                BlockDefinition.Kind.ELEMENTS -> tr("assetdetails.block_template")
                BlockDefinition.Kind.GENERATED -> tr("assetdetails.item_layers")
                BlockDefinition.Kind.PARTICLE -> tr("assetdetails.particle_material")
                BlockDefinition.Kind.DISPLAY -> tr("assetdetails.display_transform")
                BlockDefinition.Kind.BUILTIN -> tr("assetdetails.built_in_model")
            })
            if (doc.openSlots.isNotEmpty()) add(tr("assetdetails.unbound_textures") + doc.openSlots.joinToString(limit = 4))
            if (doc.specialRenderers.isNotEmpty()) add(tr("assetdetails.special_renderers", doc.specialRenderers.size))
            if (display.isNotEmpty()) add(tr("assetdetails.displays", display.size))
        }
        else -> add(if (skeleton != null) tr("assetdetails.skeleton") else tr("assetdetails.resource_definition"))
    }
    skeleton?.let { add(tr("assetdetails.bones", it.size)) }
    if (animations.isNotEmpty()) add(tr("assetdetails.animations", animations.size))
    add(tr("assetdetails.no_drawable_geometry"))
}

internal fun Model.issueSummary(): String? = issues.takeIf { it.isNotEmpty() }
    ?.groupingBy { it.kind }?.eachCount()?.entries?.joinToString("   ") { (kind, count) ->
        val label = when (kind) {
            ImportIssue.Kind.REPAIRED -> tr("assetdetails.repaired")
            ImportIssue.Kind.INCOMPLETE -> tr("assetdetails.incomplete")
            ImportIssue.Kind.MISSING_RESOURCE -> tr("assetdetails.missing_resources")
            ImportIssue.Kind.INVALID_PRIMITIVE -> tr("assetdetails.invalid_primitives")
        }
        "$label $count"
    }
