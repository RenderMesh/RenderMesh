package io.github.micheanl.rendermesh.material

import io.github.micheanl.rendermesh.ModelDsl
import org.joml.Vector3f
import org.joml.Vector3fc

class MToon(
    val shadeColor: Vector3fc = Vector3f(),
    val shade: TextureMap? = null,
    val shift: Float = 0f,
    val shiftMap: TextureMap? = null,
    val shiftScale: Float = 1f,
    val toony: Float = 0.9f,
    val giEqualization: Float = 0.9f,
    val normal: TextureMap? = null,
    val normalScale: Float = 1f,
    val emissive: Vector3fc = Vector3f(),
    val emission: TextureMap? = null,
    val rim: Rim? = null,
    val shaderFormat: PbrFormat = PbrFormat.LAB_PBR,
) : Surface {
    init {
        require(shadeColor.isFinite && emissive.isFinite && normalScale.isFinite())
        require(shift.isFinite() && shiftScale.isFinite() && toony in 0f..1f && giEqualization in 0f..1f)
    }

    val shaderSurface: MetallicRoughness? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val glow = emissive.lengthSquared() > 0f
        if (normal == null && !glow) null else MetallicRoughness(
            metallic = 0f, normal = normal, normalScale = normalScale,
            emissive = emissive, emission = emission.takeIf { glow }, shaderFormat = shaderFormat,
        )
    }

    class Rim(
        val color: Vector3fc = Vector3f(),
        val fresnelPower: Float = 5f,
        val lift: Float = 0f,
        val mask: TextureMap? = null,
        val lightingMix: Float = 1f,
        val matcap: TextureMap? = null,
        val matcapColor: Vector3fc = Vector3f(1f),
    ) {
        init {
            require(color.isFinite && matcapColor.isFinite && lightingMix in 0f..1f)
            require(fresnelPower.isFinite() && fresnelPower >= 0f && lift.isFinite())
        }
    }
}

@ModelDsl
class MToonBuilder @PublishedApi internal constructor(source: MToon?) {
    val shadeColor = source?.shadeColor?.let(::Vector3f) ?: Vector3f()
    var shade = source?.shade
    var shift = source?.shift ?: 0f
    var shiftMap = source?.shiftMap
    var shiftScale = source?.shiftScale ?: 1f
    var toony = source?.toony ?: 0.9f
    var giEqualization = source?.giEqualization ?: 0.9f
    var normal = source?.normal
    var normalScale = source?.normalScale ?: 1f
    val emissive = source?.emissive?.let(::Vector3f) ?: Vector3f()
    var emission = source?.emission
    var rim = source?.rim
    var shaderFormat = source?.shaderFormat ?: PbrFormat.LAB_PBR

    inline fun rim(configure: RimBuilder.() -> Unit) {
        rim = RimBuilder(rim).apply(configure).build()
    }

    fun build() = MToon(Vector3f(shadeColor), shade, shift, shiftMap, shiftScale, toony, giEqualization,
        normal, normalScale, Vector3f(emissive), emission, rim, shaderFormat)
}

@ModelDsl
class RimBuilder @PublishedApi internal constructor(source: MToon.Rim?) {
    val color = source?.color?.let(::Vector3f) ?: Vector3f()
    var fresnelPower = source?.fresnelPower ?: 5f
    var lift = source?.lift ?: 0f
    var mask = source?.mask
    var lightingMix = source?.lightingMix ?: 1f
    var matcap = source?.matcap
    val matcapColor = source?.matcapColor?.let(::Vector3f) ?: Vector3f(1f)

    fun build() = MToon.Rim(Vector3f(color), fresnelPower, lift, mask, lightingMix, matcap, Vector3f(matcapColor))
}
