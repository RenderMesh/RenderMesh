package io.github.micheanl.rendermesh.preview.ui

import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items

internal fun Viewport.spriteBox(box: Box, nativeSize: Int): Box {
    require(nativeSize > 0)
    val left = pixel(box.x)
    val top = pixel(box.y)
    val width = pixel(box.right) - left
    val height = pixel(box.bottom) - top
    val limit = minOf(width, height).coerceAtLeast(0)
    val scale = minOf(limit / nativeSize, guiUnit)
    val side = if (scale == 0) limit else scale * nativeSize
    return Box(left + (width - side) / 2, top + (height - side) / 2, side, side)
}

private object VanillaItems {
    const val SIZE = 16
    val stone = ItemStack(Items.STONE)
    val stick = ItemStack(Items.STICK)
}

internal fun EditorCanvas.vanillaIcon(icon: Glyph, box: Box) {
    val graphics = g ?: return
    if (!visible(box)) return
    val pixels = view.spriteBox(box, VanillaItems.SIZE)
    if (pixels.empty) return
    val stack = when (icon) {
        Glyph.BLOCK -> VanillaItems.stone
        Glyph.ITEM -> VanillaItems.stick
        else -> return
    }
    clipped(box) {
        val pose = graphics.pose()
        pose.pushMatrix()
        try {
            pose.scale((1.0 / view.density).toFloat())
            pose.translate(pixels.x.toFloat(), pixels.y.toFloat())
            pose.scale(pixels.w.toFloat() / VanillaItems.SIZE)
            graphics.item(stack, 0, 0)
        } finally {
            pose.popMatrix()
        }
    }
}
