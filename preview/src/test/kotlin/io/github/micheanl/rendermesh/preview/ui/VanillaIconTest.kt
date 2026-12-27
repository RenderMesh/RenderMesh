package io.github.micheanl.rendermesh.preview.ui

internal fun spriteBoxChecks() {
    val unit = gameView(1024, 432, 2)
    check(unit.spriteBox(Box(0, 0, 28, 28), 16) == Box(6, 6, 16, 16))
    check(unit.spriteBox(Box(2, 4, 9, 18), 16) == Box(2, 8, 9, 9))
    check(unit.spriteBox(Box(4, 5, 0, 18), 16).empty)
    check(runCatching { unit.spriteBox(Box(4, 5, 6, 7), 0) }.isFailure)
    for (h in listOf(360, 480, 720, 900, 1080, 1600, 2160)) for (view in gameViews(h * 16 / 9, h)) {
        for (size in listOf(14, 16)) for (side in 1..36) {
            val box = Box(31 - side, side * 3 - 41, side, 37 - side)
            val icon = view.spriteBox(box, size)
            val left = icon.x - view.pixel(box.x)
            val top = icon.y - view.pixel(box.y)
            val right = view.pixel(box.right) - icon.right
            val bottom = view.pixel(box.bottom) - icon.bottom
            check(icon.w == icon.h && icon.w >= 0)
            check(left >= 0 && top >= 0 && right - left in 0..1 && bottom - top in 0..1)
            val limit = minOf(left + right, top + bottom) + icon.w
            if (limit < size) check(icon.w == limit)
            else {
                check(icon.w % size == 0)
                check(icon.w / size == minOf(limit / size, view.guiUnit))
            }
        }
    }
}
