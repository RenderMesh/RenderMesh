package io.github.micheanl.rendermesh.compat

import com.mojang.renderpearl.api.textures.GpuTextureView

internal object InstanceBinding {
    const val SAMPLER = "entityInstanceTransforms"
    const val SURFACE_SAMPLER = "entityDeformedVertices"
    const val POSE_SAMPLER = "entityPoseTransforms"
    var generation = 0L
        private set

    @JvmStatic
    fun invalidate() {
        ++generation
    }

    class Probe {
        private var generation = -1L
        private var remaining = 0
        val ready get() = generation == InstanceBinding.generation && remaining == 0

        fun start(count: Int) {
            generation = InstanceBinding.generation
            remaining = count
        }

        fun confirm() {
            --remaining
        }
    }

    private var texture: GpuTextureView? = null
    private var surface: GpuTextureView? = null
    private var surfaceBound = false
    private var requested = 0
    private var bound = false
    private var issued = false

    @JvmStatic
    fun usesPose() = requested > 0 && (texture == null || texture?.getWidth(0) != 4)

    fun vertices(): GpuTextureView? {
        if (requested != 0) surfaceBound = true
        return surface
    }

    fun view(posed: Boolean): GpuTextureView? {
        if (requested == 0 || usesPose() != posed) return null
        bound = true
        return texture
    }

    @JvmStatic
    fun count(original: Int): Int {
        if (!bound || original != 1 || issued || (texture == null || surface != null) && !surfaceBound) return original
        issued = true
        return requested
    }

    inline fun draw(view: GpuTextureView?, size: Int, vertices: GpuTextureView? = null, submit: () -> Unit): Boolean {
        check(requested == 0)
        texture = view
        surface = vertices
        requested = size
        try {
            submit()
            return issued
        } finally {
            requested = 0
            surface = null
            surfaceBound = false
            texture = null
            bound = false
            issued = false
        }
    }
}
