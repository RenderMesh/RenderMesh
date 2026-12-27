package io.github.micheanl.rendermesh.render.level

import io.github.micheanl.rendermesh.ffm.BlockPlan
import java.util.IdentityHashMap
import net.minecraft.client.color.block.BlockColors
import net.minecraft.client.color.block.BlockTintSource
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.block.BlockStateModelSet
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.util.RandomSource
import net.minecraft.world.level.block.state.BlockState

internal class BlockPalette(private val plan: BlockPlan) {
    private class Entry(val id: Int, val tint: BlockTintSource? = null)

    private val entries = IdentityHashMap<BlockState, Entry>()
    private val parts = ArrayList<BlockStateModelPart>()
    private val random = RandomSource.create(0L)
    private val empty = Entry(0)
    private val fallback = Entry(1)
    private lateinit var models: BlockStateModelSet
    private lateinit var colors: BlockColors

    fun reset(set: BlockStateModelSet, tints: BlockColors) {
        entries.clear()
        models = set
        colors = tints
        plan.reset()
    }

    fun sample(level: ClientLevel, pos: BlockPos, state: BlockState) {
        val entry = entries.getOrPut(state) { describe(level, pos, state) }
        plan.sample(entry.id, entry.tint?.colorInWorld(state, level, pos) ?: 0)
    }

    private fun describe(level: ClientLevel, pos: BlockPos, state: BlockState): Entry {
        val full = state.isSolidRender || state.lightDampening >= 15
        if (!full && (!state.canOcclude() || state.occlusionShape.isEmpty)) return empty
        val data = plan.material() ?: return fallback
        val id = plan.materialCount
        val model = models.get(state)
        parts.clear()
        random.setSeed(0L)
        model.collectParts(random, parts)
        val bounds = if (full) null else state.occlusionShape.bounds()
        val color = state.getMapColor(level, pos).col
        if (bounds == null) {
            repeat(6) { data.putDouble(0.0) }
        } else {
            data.putDouble(bounds.minX).putDouble(bounds.minY).putDouble(bounds.minZ)
            data.putDouble(bounds.maxX).putDouble(bounds.maxY).putDouble(bounds.maxZ)
        }
        var flags = if (bounds != null) 64 else 0
        var tint: BlockTintSource? = null
        val atlas = models.missingModel().particleMaterial().sprite().atlasLocation()
        for (face in faces.indices) {
            val quad = parts.firstNotNullOfOrNull { it.getQuads(faces[face]).firstOrNull() }
            val material = quad?.materialInfo()
            val sprite = material?.sprite() ?: model.particleMaterial().sprite()
            if (sprite.atlasLocation() == atlas) {
                data.putFloat(sprite.u0).putFloat(sprite.v0).putFloat(sprite.u1).putFloat(sprite.v1)
            } else data.putLong(0L).putLong(0L)
            if (material != null && material.isTinted) {
                if (tint == null) tint = colors.getTintSource(state, material.tintIndex())
                if (tint != null) flags = flags or (1 shl face)
            }
        }
        data.putInt(flags).putInt(color).putInt(state.lightEmission).putInt(0)
        return Entry(id, tint)
    }

    private companion object {
        val faces = arrayOf(Direction.EAST, Direction.WEST, Direction.UP, Direction.DOWN, Direction.SOUTH, Direction.NORTH)
    }
}
