package io.github.micheanl.rendermesh.material

import io.github.micheanl.rendermesh.ModelDsl
import org.joml.Vector3f
import org.joml.Vector3fc

class SpecularGlossiness @JvmOverloads constructor(
    specular: Vector3fc = Vector3f(1f),
    val glossiness: Float = 1f,
    val properties: TextureMap? = null,
    override val normal: TextureMap? = null,
    override val normalScale: Float = 1f,
    override val occlusion: TextureMap? = null,
    override val occlusionStrength: Float = 1f,
    emissive: Vector3fc = Vector3f(),
    override val emission: TextureMap? = null,
    override val shaderFormat: PbrFormat = PbrFormat.LAB_PBR,
) : PbrSurface {
    val specular: Vector3fc = Vector3f(specular)
    override val emissive: Vector3fc = Vector3f(emissive)

    init {
        require(specular.x() in 0f..1f && specular.y() in 0f..1f && specular.z() in 0f..1f)
        require(glossiness in 0f..1f && occlusionStrength in 0f..1f)
        require(normalScale.isFinite() && emissive.isFinite)
    }
}

@ModelDsl
class SpecularGlossinessBuilder @PublishedApi internal constructor(source: SpecularGlossiness?) {
    val specular = source?.specular?.let(::Vector3f) ?: Vector3f(1f)
    var glossiness = source?.glossiness ?: 1f
    var properties = source?.properties
    var normal = source?.normal
    var normalScale = source?.normalScale ?: 1f
    var occlusion = source?.occlusion
    var occlusionStrength = source?.occlusionStrength ?: 1f
    val emissive = source?.emissive?.let(::Vector3f) ?: Vector3f()
    var emission = source?.emission
    var shaderFormat = source?.shaderFormat ?: PbrFormat.LAB_PBR

    fun build() = SpecularGlossiness(
        specular, glossiness, properties, normal, normalScale, occlusion, occlusionStrength, emissive, emission, shaderFormat,
    )
}
