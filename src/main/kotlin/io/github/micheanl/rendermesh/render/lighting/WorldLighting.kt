package io.github.micheanl.rendermesh.render.lighting

import io.github.micheanl.rendermesh.ModelDsl

@ModelDsl
class WorldLighting internal constructor() {
    var enabled = true
    var shadows = true
    var reflections = true
    var illuminateWorld = true
    var emission = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var bloom = 0.22f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var indirect = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var sunlight = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var moonlight = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var shadowRadius = 16f
        set(value) {
            require(value.isFinite() && value > 0f)
            field = value
        }
}
