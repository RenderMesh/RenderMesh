package io.github.micheanl.rendermesh.material

class Iridescence @JvmOverloads constructor(
    val strength: Float,
    val ior: Float = 1.3f,
    val minimumNanometers: Float = 100f,
    val maximumNanometers: Float = 400f,
    val strengthMap: TextureMap? = null,
    val thicknessMap: TextureMap? = null,
) {
    init {
        require(strength in 0f..1f && ior.isFinite() && ior >= 1f)
        require(minimumNanometers.isFinite() && minimumNanometers >= 0f)
        require(maximumNanometers.isFinite() && maximumNanometers >= 0f)
    }
}
