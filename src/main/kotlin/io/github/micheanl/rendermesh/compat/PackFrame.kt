package io.github.micheanl.rendermesh.compat

internal class PackFrame<P : Any, T : Any> {
    var owner: P? = null
        private set
    private var target: T? = null

    fun begin(pipeline: P?) {
        owner = pipeline
        target = null
    }

    inline fun acquire(pipeline: P, resolve: () -> T?): T? {
        if (owner !== pipeline || target != null) return null
        return resolve().also {
            if (it == null) begin(null) else target = it
        }
    }

    fun finish(pipeline: P): T? {
        if (owner !== pipeline) return null
        return target.also { begin(null) }
    }
}
