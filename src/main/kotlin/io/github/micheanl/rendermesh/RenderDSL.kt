@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package io.github.micheanl.rendermesh

import io.github.micheanl.rendermesh.material.Material
import io.github.micheanl.rendermesh.material.MaterialBuilder
import io.github.micheanl.rendermesh.scene.RenderScene
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract

fun interface ModelRecipe {
    fun ModelBuilder.configure()
}

object RenderDSL {
    @JvmStatic
    @JvmOverloads
    fun place(
        x: Double, y: Double, z: Double, scene: RenderScene? = null, recipe: ModelRecipe,
    ): PlacedModel = placeModel(x, y, z, scene) {
        with(recipe) { model { configure() } }
    }

    @JvmStatic
    inline fun model(configure: ModelBuilder.() -> Unit): Model {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return ModelBuilder().use { it.apply(configure).build() }
    }

    @JvmStatic
    @JvmOverloads
    inline fun material(name: String = "", configure: MaterialBuilder.() -> Unit): Material {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return MaterialBuilder(name, null).apply(configure).build()
    }

    @JvmStatic
    @JvmOverloads
    inline fun modelLoader(includeBuiltIns: Boolean = true, configure: DecoderRegistry.() -> Unit): RenderAPI {
        contract { callsInPlace(configure, EXACTLY_ONCE) }
        return DecoderRegistry(includeBuiltIns).apply(configure).build()
    }
}
