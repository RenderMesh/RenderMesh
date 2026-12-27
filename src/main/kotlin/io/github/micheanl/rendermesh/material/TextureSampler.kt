package io.github.micheanl.rendermesh.material

data class TextureSampler(
    val wrapU: Wrap = Wrap.REPEAT,
    val wrapV: Wrap = Wrap.REPEAT,
    val minFilter: Filter = Filter.LINEAR,
    val magFilter: Filter = Filter.LINEAR,
    val mipFilter: Filter? = Filter.LINEAR,
) {
    enum class Wrap { REPEAT, CLAMP, MIRROR }
    enum class Filter { NEAREST, LINEAR }

    companion object {
        val DEFAULT = TextureSampler()
        val PIXEL = TextureSampler(minFilter = Filter.NEAREST, magFilter = Filter.NEAREST)
        val CLAMP = TextureSampler(Wrap.CLAMP, Wrap.CLAMP)
    }
}
