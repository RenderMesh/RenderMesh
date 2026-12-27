@file:OptIn(kotlin.contracts.ExperimentalContracts::class)

package io.github.micheanl.rendermesh.scene

import io.github.micheanl.rendermesh.Model
import io.github.micheanl.rendermesh.ModelDsl
import io.github.micheanl.rendermesh.ModelState
import io.github.micheanl.rendermesh.render.lighting.EnvironmentMap
import io.github.micheanl.rendermesh.render.resource.closeCatching
import java.nio.ByteBuffer
import java.nio.file.Path
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract

inline fun environmentMap(path: Path, configure: @ModelDsl EnvironmentMap.() -> Unit): EnvironmentMap {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    return EnvironmentMap.load(path).configureOrClose(configure)
}

inline fun environmentMap(hdr: ByteBuffer, configure: @ModelDsl EnvironmentMap.() -> Unit): EnvironmentMap {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    return EnvironmentMap.upload(hdr).configureOrClose(configure)
}

inline fun RenderScene.upload(
    model: Model,
    state: ModelState = model.newState(),
    mode: DrawMode = DrawMode.AUTO,
    configure: @ModelDsl ModelBatch.() -> Unit,
): ModelBatch {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    return upload(model, state, mode).configureOrClose(configure)
}

inline fun ModelBatch.instance(
    x: Double = 0.0,
    y: Double = 0.0,
    z: Double = 0.0,
    configure: @ModelDsl ModelInstance.() -> Unit,
): ModelInstance {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    return instance(x, y, z).configureOrClose(configure)
}

inline fun ModelBatch.instances(
    count: Int, configure: @ModelDsl ModelInstance.(Int) -> Unit,
): InstanceGroup = group(count).configureOrClose {
    repeat(count) { index -> create().configure(index) }
    attach()
}

inline fun <T> ModelBatch.instances(
    source: Iterable<T>, configure: @ModelDsl ModelInstance.(T) -> Unit,
): InstanceGroup = group((source as? Collection<*>)?.size ?: 0).configureOrClose {
    for (item in source) create().configure(item)
    attach()
}

@PublishedApi
internal inline fun <T : AutoCloseable> T.configureOrClose(configure: T.() -> Unit): T {
    contract { callsInPlace(configure, EXACTLY_ONCE) }
    var configured = false
    var failure: Throwable? = null
    try {
        configure()
        configured = true
        return this
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        finishConfiguration(configured, failure)
    }
}

@PublishedApi
@JvmSynthetic
internal fun AutoCloseable.finishConfiguration(configured: Boolean, failure: Throwable?) {
    if (configured) return
    if (failure == null) close() else closeCatching(failure)
}
