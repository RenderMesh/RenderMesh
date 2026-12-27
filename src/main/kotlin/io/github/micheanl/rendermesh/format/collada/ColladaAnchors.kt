package io.github.micheanl.rendermesh.format.collada

import io.github.micheanl.rendermesh.Angle.Companion.degrees
import io.github.micheanl.rendermesh.Angle.Companion.radians
import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ModelCamera
import io.github.micheanl.rendermesh.ModelLight
import io.github.micheanl.rendermesh.ModelLight.Type
import io.github.micheanl.rendermesh.camera.CameraLens
import io.github.micheanl.rendermesh.format.xml.*
import kotlin.math.atan
import kotlin.math.tan
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.w3c.dom.Element

internal class ColladaAnchors(root: Element, private val scale: Float) {
    private val cameras = root.children("library_cameras").flatMap { it.children("camera") }.associateBy { it.id() }
    private val lights = root.children("library_lights").flatMap { it.children("light") }.associateBy { it.id() }

    fun cameras(base: Matrix4fc): Map<String, ModelCamera> = buildMap {
        for ((id, source) in cameras) {
            val info = source.child("optics")?.information() ?: continue
            put(id, ModelCamera(source.getAttribute("name").ifEmpty { id }, lens(info), base))
        }
    }

    fun lights(base: Matrix4fc): Map<String, ModelLight> = buildMap {
        for ((id, source) in lights) {
            val info = source.information() ?: continue
            val name = source.getAttribute("name").ifEmpty { id }
            put(id, light(info, name, base, -1) ?: continue)
        }
    }

    private fun Element.information() = child("technique_common")?.children()?.firstOrNull()

    fun emit(item: Element, node: ColladaNode, mesh: ModelBuilder) {
        val camera = item.localName == "instance_camera"
        val source = (if (camera) cameras else lights)[item.ref()] ?: return
        val name = source.getAttribute("name").ifEmpty { node.name.ifEmpty { source.id() } }
        val definition = if (camera) source.child("optics") ?: return else source
        val info = definition.information() ?: return
        val anchor = if (camera) ModelCamera(name, lens(info), node.world, node.closest())
            else light(info, name, node.world, node.closest()) ?: return
        mesh.anchor(anchor)
    }

    private fun lens(info: Element): CameraLens {
        val aspect = info.value("aspect_ratio")?.takeIf { it > 0f }
        val near = requireNotNull(info.value("znear")) * scale
        val far = requireNotNull(info.value("zfar")) * scale
        if (info.localName == "orthographic") {
            val x = info.value("xmag")
            val y = info.value("ymag")
            val width = x ?: requireNotNull(y) * (aspect ?: 1f)
            val height = y ?: width / (aspect ?: 1f)
            return CameraLens.Orthographic(width * 2f * scale, height * 2f * scale, near, far)
        }
        require(info.localName == "perspective")
        val x = info.value("xfov")
        val y = info.value("yfov")
        fun tangent(fov: Float) = tan(Math.toRadians(fov.toDouble()) * 0.5)
        val vertical = if (y != null) y.degrees else (2.0 * atan(tangent(requireNotNull(x)) / (aspect ?: 1f))).radians
        val ratio = if (x != null && y != null) (tangent(x) / tangent(y)).toFloat() else aspect
        return CameraLens.Perspective(vertical, near, far, ratio)
    }

    private fun light(info: Element, name: String, placement: Matrix4fc, joint: Int): ModelLight? {
        val type = when (info.localName) {
            "point" -> Type.POINT
            "spot" -> Type.SPOT
            "directional" -> Type.DIRECTIONAL
            "ambient" -> Type.AMBIENT
            else -> return null
        }
        val rgb = info.child("color")?.textContent?.floats() ?: return null
        val spot = type == Type.SPOT
        val angle = if (spot) info.value("falloff_angle") ?: 180f else 90f
        val attenuation = if (!spot && type != Type.POINT) null else {
            val linear = (info.value("linear_attenuation") ?: 0f) / scale
            val quadratic = (info.value("quadratic_attenuation") ?: 0f) / (scale * scale)
            val constant = info.value("constant_attenuation") ?: 1f
            ModelLight.Attenuation(
                if (constant == 0f && linear == 0f && quadratic == 0f) 1f else constant, linear, quadratic,
                if (spot) info.value("falloff_exponent") ?: 0f else null,
            )
        }
        return ModelLight(
            name, type, placement, joint, Vector3f(rgb[0], rgb[1], rgb[2]),
            outerCone = Math.toRadians(angle.coerceIn(0.001f, 180f) * 0.5).toFloat(), attenuation = attenuation,
        )
    }

    private fun Element.value(key: String) = child(key)?.textContent?.trim()?.toFloat()
}
