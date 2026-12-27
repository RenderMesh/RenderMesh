package io.github.micheanl.rendermesh.animation

class MorphTarget internal constructor(
    val name: String, val radius: Float, val defaultWeight: Float, internal val reducedBy: IntRange?,
)
