package io.github.micheanl.rendermesh.render.lighting

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.commands.CommandEncoder
import com.mojang.renderpearl.api.commands.RenderPass
import com.mojang.renderpearl.api.textures.FilterMode
import io.github.micheanl.rendermesh.ffm.BlockPlan
import io.github.micheanl.rendermesh.ffm.BlockPlan.Companion.BYTES
import io.github.micheanl.rendermesh.ffm.BlockPlan.Companion.COUNT
import io.github.micheanl.rendermesh.ffm.BlockPlan.Companion.HEADER
import io.github.micheanl.rendermesh.ffm.BlockPlan.Companion.SECTION
import io.github.micheanl.rendermesh.ffm.BlockPlan.Companion.TABLE
import io.github.micheanl.rendermesh.render.level.BlockPalette
import io.github.micheanl.rendermesh.render.level.SectionVersion
import io.github.micheanl.rendermesh.render.resource.GpuResources
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.MappableRingBuffer
import net.minecraft.client.renderer.block.BlockStateModelSet
import net.minecraft.client.renderer.state.level.CameraRenderState
import net.minecraft.core.BlockPos
import net.minecraft.data.AtlasIds
import net.minecraft.world.level.chunk.LevelChunkSection

internal class WorldBlocks : AutoCloseable {
    private val resources = GpuResources()
    private val plan = resources.track(BlockPlan())
    private val palette = BlockPalette(plan)
    private val pos = BlockPos.MutableBlockPos()
    private val slots = Array(COUNT) { Section() }
    private var level: ClientLevel? = null
    private var models: BlockStateModelSet? = null
    private var dirty = true
    private var uploaded = 0
    private var cells: GpuBuffer? = null
    private var grid: MappableRingBuffer? = null
    val active get() = plan.active
    var changed = true
        private set

    private class Section {
        var source: LevelChunkSection? = null
        var revision = 0
        var pending = false
    }

    fun extract(world: ClientLevel, eye: BlockPos) {
        val client = Minecraft.getInstance()
        val set = client.modelManager.blockStateModelSet
        var changed = plan.locate(eye.x, eye.y, eye.z)
        if (world !== level || set !== models) {
            for (slot in slots) {
                slot.source = null
                slot.pending = false
            }
            palette.reset(set, client.blockColors)
            level = world
            models = set
            uploaded = 0
            changed = true
            dirty = true
        }
        for (column in 0 until COUNT step 3) {
            val sx = plan.sectionX(column)
            val sz = plan.sectionZ(column)
            val chunk = world.chunkSource.getChunkNow(sx, sz)
            for (i in column until column + 3) {
                val sy = plan.sectionY(i)
                val section = chunk?.let { it.sections.getOrNull(it.getSectionIndexFromSectionY(sy)) }
                val source = section?.takeUnless { it.hasOnlyAir() }
                val slot = plan.slot(i)
                val cell = slots[slot]
                val revision = (source as? SectionVersion)?.blockRevision() ?: 0
                if (source === cell.source && revision == cell.revision) continue
                if (source == null) {
                    plan.clear(slot)
                    cell.pending = false
                } else {
                    fill(world, source, sx shl 4, sy shl 4, sz shl 4)
                    cell.pending = plan.encode(slot)
                }
                cell.source = source
                cell.revision = revision
                changed = true
            }
        }
        if (changed && plan.index()) dirty = true
        this.changed = changed
    }

    private fun fill(world: ClientLevel, source: LevelChunkSection, x0: Int, y0: Int, z0: Int) {
        for (y in 0..15) for (z in 0..15) for (x in 0..15) {
            val state = source.getBlockState(x, y, z)
            if (state.isAir) plan.sample(0, 0)
            else palette.sample(world, pos.set(x0 + x, y0 + y, z0 + z), state)
        }
    }

    fun prepare(camera: CameraRenderState, settings: WorldLighting) {
        val device = RenderSystem.getDevice()
        if (cells == null) {
            val usage = GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER or GpuBuffer.USAGE_COPY_DST
            val blocks: GpuBuffer
            grid = resources.allocate {
                blocks = resources.track(device.createBuffer({ "World blocks" }, usage, BYTES.toLong()))
                val uniform = GpuBuffer.USAGE_UNIFORM or GpuBuffer.USAGE_MAP_WRITE
                resources.track(MappableRingBuffer({ "Block grid" }, uniform, 16))
            }
            cells = blocks
        }
        val encoder = device.createCommandEncoder()
        if (dirty) {
            upload(encoder, 0, HEADER)
            dirty = false
        }
        for (i in slots.indices) {
            val cell = slots[i]
            if (cell.pending) {
                upload(encoder, HEADER + i * SECTION, SECTION)
                cell.pending = false
            }
        }
        if (plan.paletteBytes > uploaded) {
            upload(encoder, TABLE + uploaded, plan.paletteBytes - uploaded)
            uploaded = plan.paletteBytes
        }
        val eye = camera.pos
        val frame = requireNotNull(grid)
        frame.rotate()
        frame.currentBuffer().map(false, true).use {
            val flags = (if (settings.shadows) 1 else 0) or (if (settings.reflections) 2 else 0)
            plan.camera(eye.x, eye.y, eye.z, flags, it.data())
        }
    }

    private fun upload(encoder: CommandEncoder, start: Int, size: Int) {
        val buffer = requireNotNull(cells)
        encoder.writeToBuffer(buffer.slice(start.toLong(), size.toLong()), plan.data.slice(start, size))
    }

    fun bind(pass: RenderPass, reflect: Boolean) {
        pass.setUniform("BlockField", requireNotNull(cells))
        pass.setUniform("BlockGrid", requireNotNull(grid).currentBuffer().slice())
        if (reflect) {
            val atlas = Minecraft.getInstance().atlasManager.getAtlasOrThrow(AtlasIds.BLOCKS).texture
            val view = atlas.textureView()
            pass.setUniform("BlockAtlas", view, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR, view.mipLevels() > 1))
        }
    }

    override fun close() = resources.close()
}
