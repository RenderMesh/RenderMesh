package io.github.micheanl.rendermesh.render.resource

import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind.EXACTLY_ONCE
import kotlin.contracts.contract

internal class GpuResources : AutoCloseable {
    private val owned = ArrayList<AutoCloseable>()

    fun <T : AutoCloseable> track(resource: T): T {
        owned.add(resource)
        return resource
    }

    @OptIn(ExperimentalContracts::class)
    inline fun <T> allocate(crossinline create: () -> T): T {
        contract { callsInPlace(create, EXACTLY_ONCE) }
        val mark = owned.size
        try {
            return create()
        } catch (failure: Throwable) {
            release(mark, failure)
            throw failure
        }
    }

    private fun release(mark: Int, cause: Throwable? = null) {
        try {
            closeInReverse(owned, mark, cause)
        } finally {
            owned.subList(mark, owned.size).clear()
        }
    }

    override fun close() = release(0)
}

internal fun AutoCloseable.closeCatching(cause: Throwable?): Throwable? {
    try {
        close()
    } catch (error: Throwable) {
        if (cause == null) return error
        if (error !== cause) cause.addSuppressed(error)
    }
    return cause
}

internal fun closeInReverse(resources: List<AutoCloseable>, from: Int = 0, cause: Throwable? = null) {
    var failure = cause
    for (index in resources.lastIndex downTo from) failure = resources[index].closeCatching(failure)
    if (failure != null && cause == null) throw failure
}
