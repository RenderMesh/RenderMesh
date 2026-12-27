package io.github.micheanl.rendermesh.scene

import com.mojang.blaze3d.vertex.PoseStack
import io.github.micheanl.rendermesh.compat.ShaderLoaders
import io.github.micheanl.rendermesh.ffm.InstancePlan
import io.github.micheanl.rendermesh.material.Rgba8
import net.fabricmc.fabric.api.client.rendering.v1.FabricOrderedSubmitNodeCollector
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.SubmitNodeCollector
import org.joml.Matrix4f
import org.joml.Matrix4fc

internal class ShaderSubmissions(private val batches: List<ModelBatch>, private val plan: InstancePlan) {
    private val transform = Matrix4f()
    private val entityTransform = Matrix4f()
    var indexed = 0
        private set
    var streamed = 0
        private set

    fun submit(
        collector: SubmitNodeCollector, poses: PoseStack, view: Matrix4fc, projection: Matrix4fc,
        x: Double, y: Double, z: Double, shadow: Boolean, indexedEntities: Boolean, shadowDistance: Double = 0.0,
    ) {
        if (!shadow) {
            indexed = 0
            streamed = 0
        }
        val target = if (indexedEntities) collector as? FabricOrderedSubmitNodeCollector else null
        var total = 0
        for (i in batches.indices) total = Math.addExact(total, batches[i].instances.size)
        if (total == 0) return
        plan.begin(total, batches.size, view, projection, x, y, z, Double.POSITIVE_INFINITY, shadowDistance, true, false)
        if (plan.pixelError > 0f) {
            if (shadow) {
                plan.viewportWidth = ShaderLoaders.active?.shadowResolution ?: 0
                plan.viewportHeight = plan.viewportWidth
            } else {
                val window = Minecraft.getInstance().window
                plan.viewportWidth = window.width
                plan.viewportHeight = window.height
            }
        }
        plan.collect(batches, entities = true, shadow = shadow)
        plan.execute()
        if (plan.visible == 0) return
        var consumed = 0
        for (i in batches.indices) {
            val batch = batches[i]
            val renderer = batch.renderer ?: continue
            val count = plan.count(i)
            if (count == 0) continue
            val first = plan.first(i)
            var orderedOnly = first < consumed
            if (orderedOnly && batch.entities?.hasOrderedParts != true) continue
            val posesInGroup = plan.compatible(first)
            val independent = count == 1 && posesInGroup > 1
            val size = if (independent) posesInGroup else count
            val owner = if (independent) batches[plan.poseOwner(first)] else batch
            val shared = if (target == null) null else owner.entities?.takeIf { it.begin() }
            if (!orderedOnly && target != null && shared != null && size > 1) {
                val instance = batch.instances[plan.source(first)]
                val color = instance.tint
                val tint = Rgba8.normalized(color.x, color.y, color.z)
                if (shared.submitInstances(target, plan, first, size, poses.last().pose(), instance.light, tint.abgr,
                        shadow, if (independent) batches else null)) {
                    consumed = first + size
                    if (!shared.hasOrderedParts) {
                        if (!shadow) indexed += size
                        continue
                    }
                    orderedOnly = true
                }
            }
            val entities = if (owner === batch || target == null) shared else batch.entities?.takeIf { it.begin() }
            val probe = if (independent && !orderedOnly) shared?.probe(shadow) else null
            for (draw in first until first + count) {
                val instance = batch.instances[plan.source(draw)]
                plan.transform(draw, transform)
                val color = instance.tint
                val tint = Rgba8.normalized(color.x, color.y, color.z)
                if (target != null && entities != null &&
                    entities.submit(target, poses.last().pose().mul(transform, entityTransform), plan.distance(draw).toFloat(),
                        instance.light, tint.abgr, probe, orderedOnly, shadow)
                ) {
                    if (!shadow) ++indexed
                    continue
                }
                if (!shadow) ++streamed
                poses.pushPose()
                try {
                    poses.mulPose(transform)
                    if (orderedOnly) {
                        val parts = checkNotNull(batch.entities)
                        for (part in renderer.parts.indices) {
                            if (!parts.solidPart(part)) renderer.submitPart(part, collector, poses, instance.light, tint = tint.argb)
                        }
                    } else renderer.submit(collector, poses, instance.light, tint = tint.argb)
                } finally {
                    poses.popPose()
                }
            }
        }
    }
}
