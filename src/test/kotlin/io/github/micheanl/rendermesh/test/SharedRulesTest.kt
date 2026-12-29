package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.material.DiffuseTransmission
import io.github.micheanl.rendermesh.material.Scatter
import io.github.micheanl.rendermesh.material.Sheen
import io.github.micheanl.rendermesh.material.Specular
import io.github.micheanl.rendermesh.material.SpecularGlossiness
import io.github.micheanl.rendermesh.material.Volume
import io.github.micheanl.rendermesh.render.texture.TextureUploader
import org.joml.Vector3f

fun sharedRulesChecks() {
    imageDimensions()
    normalizedMaterialColors()
}

private fun normalizedMaterialColors() {
    val samples = listOf(-Float.MIN_VALUE, -0f, 0f, 0.5f, 1f, Math.nextUp(1f),
        Float.NEGATIVE_INFINITY, Float.POSITIVE_INFINITY, Float.NaN)
    for (channel in 0..2) for (value in samples) {
        val color = Vector3f(0.5f).setComponent(channel, value)
        val allowed = value.isFinite() && value >= 0f && value <= 1f
        expectAllowed(allowed) { DiffuseTransmission(0.5f, color) }
        expectAllowed(allowed) { Scatter(0.5f, color) }
        expectAllowed(allowed) { Sheen(color) }
        expectAllowed(allowed) { SpecularGlossiness(specular = color) }
        expectAllowed(allowed) { Volume(1f, attenuationColor = color) }
        expectAllowed(value.isFinite() && value >= 0f) { Specular(color = color) }
        expectAllowed(value.isFinite()) { SpecularGlossiness(emissive = color) }
    }
    expectAllowed(false) { DiffuseTransmission(-1f, Vector3f()) }
    expectAllowed(false) { Sheen(Vector3f(), roughness = 2f) }
}

private inline fun expectAllowed(allowed: Boolean, operation: () -> Unit) {
    val error = runCatching(operation).exceptionOrNull()
    check(if (allowed) error == null else error is IllegalArgumentException) { "Expected allowed=$allowed, got $error" }
}

private fun imageDimensions() {
    val pixels = 67_108_864
    val sizes = listOf(Int.MIN_VALUE, -1, 0, 1, 2, 4096, 8191, 8192, 8193, 16384, 65536,
        pixels, pixels + 1, Int.MAX_VALUE)
    for (limit in listOf(0, 1, 4096, 8192, 16384, Int.MAX_VALUE)) {
        for (width in sizes) for (height in sizes) {
            val allowed = width in 1..limit && height in 1..limit && width <= pixels / height
            expectAllowed(allowed) { TextureUploader.requireImageSize(width, height, limit) }
        }
    }
}
