package io.github.micheanl.rendermesh.preview.ui.combine

import io.github.micheanl.rendermesh.preview.ui.EditorCanvas
import io.github.micheanl.rendermesh.preview.ui.tinted
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.GuiGraphicsExtractor
import top.fifthlight.combine.backend.minecraft.dispatcher.v26_4.GameDispatcher
import top.fifthlight.combine.backend.minecraft.render.v26_4.CanvasImpl
import top.fifthlight.combine.backend.minecraft.sound.v26_4.SoundManagerImpl
import top.fifthlight.combine.backend.minecraft.util.stack.MatrixStack
import top.fifthlight.combine.core.paint.Canvas
import top.fifthlight.combine.theme.blackstone.BlackstoneTheme

internal class CombineHost(private val client: Minecraft) : AutoCloseable {
    private val stack = MatrixStack()
    private var strip: ToolRail? = null
    val pressed get() = strip?.pressed == true

    fun frame(graphics: GuiGraphicsExtractor, draw: (Canvas) -> Unit) {
        stack.withFrame(graphics.pose()) { draw(CanvasImpl(graphics, stack)) }
    }

    private fun createStrip(): ToolRail {
        fun icons(enabled: Boolean) = ToolAction.entries.associateWith { action ->
            val icon = action.glyph
            val tint = icon.tint(icon.buttonTone().ink(enabled))
            if (tint == -1) icon.image else icon.image.tinted(tint)
        }
        return ToolRail(GameDispatcher, BlackstoneTheme, icons(true), SoundManagerImpl(client.soundManager), icons(false))
    }

    fun draw(c: EditorCanvas, state: ToolRailState) {
        val graphics = c.g ?: return
        val toolbar = strip ?: createStrip().also { strip = it }
        val pose = graphics.pose()
        pose.pushMatrix()
        try {
            pose.scale(state.layout.scale.toFloat())
            pose.translate(ToolRailLayout.EDGE.toFloat(), 0f)
            toolbar.render(state, checkNotNull(c.combine), c.mx, c.my)
        } finally {
            pose.popMatrix()
        }
    }

    fun press(x: Double, y: Double) = strip?.press(x, y)
    fun release(x: Double, y: Double) = strip?.release(x, y)
    fun cancel() = strip?.cancel()

    override fun close() {
        strip?.close()
        strip = null
    }
}
