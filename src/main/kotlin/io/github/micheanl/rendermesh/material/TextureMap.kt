package io.github.micheanl.rendermesh.material

data class TextureMap(
    val image: TextureImage,
    val sampler: TextureSampler = TextureSampler.DEFAULT,
    val transform: TextureTransform = TextureTransform.IDENTITY,
    val uvSet: Int = 0,
) {
    init {
        require(uvSet >= 0)
    }
}
