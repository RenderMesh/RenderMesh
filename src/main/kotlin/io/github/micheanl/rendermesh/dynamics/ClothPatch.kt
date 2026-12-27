package io.github.micheanl.rendermesh.dynamics

class ClothPatch(
    val name: String,
    val material: Int,
    val rope: Boolean,
    val group: Int,
    val excluded: Int,
    val mass: Float,
    val margin: Float,
    val damping: Float,
    val drag: Float,
    val lift: Float,
    val friction: Float,
    val iterations: Int,
    val stretch: Float,
    val bend: Float,
    val anchors: List<Anchor>,
    val pins: IntArray,
) {
    class Anchor(val body: Int, val vertex: Int, val near: Boolean)

    init {
        require(group in 0..15 && excluded in 0..65535)
        require(mass.isFinite() && mass >= 0f && margin.isFinite() && margin >= 0f)
        require(damping.isFinite() && drag.isFinite() && lift.isFinite() && friction.isFinite())
        require(stretch.isFinite() && bend.isFinite())
    }
}
