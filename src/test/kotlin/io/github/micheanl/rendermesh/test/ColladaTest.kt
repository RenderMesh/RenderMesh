package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.format.collada.SceneDocument
import io.github.micheanl.rendermesh.io.ImportIssue
import java.nio.ByteBuffer

internal fun decodeCollada() {
    val api = RenderAPI()
    for (decimal in listOf(',', '.')) {
        val xml = buildString {
            append("""<COLLADA><asset><title>North,West</title><unit meter="0${decimal}5"/></asset>""")
            append("<library_visual_scenes><visual_scene>")
            repeat(512) { index ->
                append("""<node id="node$index"><translate>$index${decimal}5 2 -1${decimal}5</translate>""")
                append("<scale>0${decimal}25 1 1</scale></node>")
            }
            append("</visual_scene></library_visual_scenes></COLLADA>")
        }
        api.decode("scene.dae", ByteBuffer.wrap(xml.toByteArray())).use { model ->
            if (decimal == ',') check(model.issues.single().kind == ImportIssue.Kind.REPAIRED)
            else check(model.issues.isEmpty())
            val scene = model.document as SceneDocument
            check(scene.asset?.title == "North,West")
            check(scene.nodes.size == 512)
            scene.nodes.forEachIndexed { index, node ->
                check(node.local.m30() == index + 0.5f)
                check(node.world.m30() == (index + 0.5f) / 2)
                check(node.world.m31() == 1f && node.world.m32() == -0.75f)
                check(node.world.m00() == 0.125f)
            }
        }
    }
}
