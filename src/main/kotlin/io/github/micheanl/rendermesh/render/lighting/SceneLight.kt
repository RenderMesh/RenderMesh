@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package io.github.micheanl.rendermesh.render.lighting

import io.github.micheanl.rendermesh.Angle
import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.scene.configureOrClose
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract
import org.joml.Vector3d
import org.joml.Vector3f

@ModelDsl
class SceneLight internal constructor(private val owner: SceneLights, val type: Type) : AutoCloseable {
    enum class Type { DIRECTIONAL, POINT, SPOT }

    val position = Vector3d()
    val direction = Vector3f(0f, -1f, 0f)
    val color = Vector3f(1f)
    var enabled = true
    var castsShadow = true
    var intensity = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var range = 16f
        set(value) {
            require(value.isFinite() && value > 0f)
            field = value
        }
    var radius = if (type == Type.DIRECTIONAL) 0.00465f else 0.04f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var innerCone = 0.35f
        private set
    var outerCone = 0.6f
        private set

    fun cone(inner: Angle, outer: Angle) = cone(inner.radians.toFloat(), outer.radians.toFloat())

    fun cone(innerRadians: Float, outerRadians: Float) {
        require(innerRadians >= 0f && outerRadians > innerRadians && outerRadians < Math.PI * 0.5)
        innerCone = innerRadians
        outerCone = outerRadians
    }

    fun aimAt(x: Double, y: Double, z: Double) {
        direction.set((x - position.x).toFloat(), (y - position.y).toFloat(), (z - position.z).toFloat())
        require(direction.isFinite && direction.lengthSquared() > 0f)
        direction.normalize()
    }

    override fun close() {
        owner.entries.remove(this)
    }
}

@ModelDsl
class SceneLights internal constructor() {
    internal val entries = ArrayList<SceneLight>()
    val size get() = entries.size
    var viewDistance = 192f
        set(value) {
            require(value > 0f)
            field = value
        }
    var shadowResolution = 1024
        set(value) {
            require(value in 128..4096 && value.countOneBits() == 1)
            field = value
        }

    fun add(type: SceneLight.Type): SceneLight = SceneLight(this, type).also(entries::add)

    inline fun directional(configure: @ModelDsl SceneLight.() -> Unit): SceneLight {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return add(SceneLight.Type.DIRECTIONAL).configureOrClose(configure)
    }

    inline fun point(configure: @ModelDsl SceneLight.() -> Unit): SceneLight {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return add(SceneLight.Type.POINT).configureOrClose(configure)
    }

    inline fun spot(configure: @ModelDsl SceneLight.() -> Unit): SceneLight {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return add(SceneLight.Type.SPOT).configureOrClose(configure)
    }

    fun clear() = entries.clear()
}
