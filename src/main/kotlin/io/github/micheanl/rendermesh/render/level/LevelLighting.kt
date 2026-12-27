package io.github.micheanl.rendermesh.render.level

import io.github.micheanl.rendermesh.scene.ModelBatch
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.util.LightCoordsUtil
import org.joml.Vector3d

internal class LevelLighting {
    private val center = Vector3d()
    private val pos = BlockPos.MutableBlockPos()

    fun extract(level: ClientLevel, batches: List<ModelBatch>) {
        var previous = Long.MIN_VALUE
        var light = 0
        for (i in batches.indices) {
            val model = batches[i]
            if (!model.mesh.lit) continue
            val bounds = model.mesh.bounds
            for (j in model.instances.indices) {
                val instance = model.instances[j]
                if (!instance.visible || !instance.useLevelLighting) continue
                instance.transform.transformPosition(center.set(bounds.x.toDouble(), bounds.y.toDouble(), bounds.z.toDouble()))
                pos.set(center.x, center.y, center.z)
                val key = pos.asLong()
                if (key != previous) {
                    val chunk = level.chunkSource.getChunkNow(SectionPos.blockToSectionCoord(pos.x), SectionPos.blockToSectionCoord(pos.z))
                    light = if (chunk == null) 0 else LightCoordsUtil.getLightCoords(
                        LightCoordsUtil.BrightnessGetter.DEFAULT, level, chunk.getBlockState(pos), pos)
                    previous = key
                }
                instance.light = light
            }
        }
    }
}
