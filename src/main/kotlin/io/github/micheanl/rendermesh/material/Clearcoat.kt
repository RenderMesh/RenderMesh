package io.github.micheanl.rendermesh.material

class Clearcoat(
    val strength: Float,
    val roughness: Float = 0f,
    val strengthMap: TextureMap? = null,
    val roughnessMap: TextureMap? = null,
    val normal: TextureMap? = null,
    val normalScale: Float = 1f,
) {
    init {
        require(strength in 0f..1f && roughness in 0f..1f && normalScale.isFinite())
    }
}
