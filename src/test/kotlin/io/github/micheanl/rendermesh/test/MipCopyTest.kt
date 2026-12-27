package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.render.texture.MipCopy

internal fun mipCopies() {
    fun expect(width: Int, height: Int, base: Int, levels: Int, total: Int, sizes: List<Pair<Int, Int>>) {
        for (gl in listOf(false, true)) for (direct in listOf(false, true)) {
            val plan = MipCopy(base, levels, total, gl, direct)
            val actual = mutableListOf<Pair<Int, Int>>()
            plan.forEach(width, height) { from, to, w, h ->
                check(from == base + actual.size && to == actual.size)
                actual.add(w to h)
            }
            check(actual == sizes)
            when {
                base != 0 || levels != total -> check(plan.draw && !plan.direct)
                !gl || levels == 1 -> check(!plan.direct && !plan.draw)
                else -> check(plan.direct == direct && plan.draw != direct)
            }
        }
    }
    val chain = listOf(100, 50, 25, 12, 6, 3, 1)
    expect(100, 100, 0, 7, 7, chain.map { it to it })
    expect(3, 100, 0, 7, 7, listOf(3, 1, 1, 1, 1, 1, 1).zip(chain))
    expect(100, 1, 0, 7, 7, chain.map { it to 1 })
    expect(1, 1, 0, 1, 1, listOf(1 to 1))
    expect(25, 1, 2, 1, 7, listOf(25 to 1))
    expect(12, 1, 3, 3, 7, listOf(12 to 1, 6 to 1, 3 to 1))
    expect(100, 100, 0, 2, 7, listOf(100 to 100, 50 to 50))
}
