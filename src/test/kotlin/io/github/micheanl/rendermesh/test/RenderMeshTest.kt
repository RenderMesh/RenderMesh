package io.github.micheanl.rendermesh.test

import io.github.micheanl.rendermesh.RenderAPI
import io.github.micheanl.rendermesh.RenderDSL
import io.github.micheanl.rendermesh.ffm.nativeLibraryDiagnostics
import io.github.micheanl.rendermesh.io.ModelDecodeException
import java.nio.ByteBuffer

fun main() {
    motionChecks()
    facadeChecks()
    sharedRulesChecks()
    buildModel()
    decodeModel()
    nativeLibraryDiagnostics()
    registerFormats()
    decodeCollada()
    lookupTextures()
    materialTransforms()
    pbrMaterials()
    materialAnimations()
    mipCopies()
    layerPlans()
    entityLayers()
    entityCodes()
    layerShaders()
    checkPackMaterials()
    packFrames()
}

private fun buildModel() {
    val triangle = RenderDSL.model {
        skeleton { joint("root") }
        part("face", RenderDSL.material { unlit = true }) {
            val a = vertex(0f, 0f, 0f)
            val b = vertex(1f, 0f, 0f)
            val c = vertex(0f, 1f, 0f)
            triangle(a, b, c)
        }
        morph("raise") { morphOffset(2, 0f, 1f, 0f) }
    }
    triangle.use {
        check(it.mesh.vertexCount == 3 && it.mesh.triangleCount == 1)
        check(it.skeleton?.indexOf("root") == 0)
        check(it.morphs.single().name == "raise" && it.mesh.hasMorphDeltas)
        val face = it.parts.single()
        check(face.name == "face" && face.material.unlit)
    }
    check(triangle.isClosed)
}

private fun decodeModel() {
    val off = "OFF\n3 1 0\n0 0 0\n1 0 0\n0 1 0\n3 0 1 2\n"
    RenderAPI().decode("triangle.off", ByteBuffer.wrap(off.toByteArray())).use {
        check(it.mesh.vertexCount == 3 && it.mesh.triangleCount == 1)
    }
}

private fun registerFormats() {
    val loader = RenderDSL.modelLoader(includeBuiltIns = false) {
        format("mesh") { input ->
            input.data.get()
            error("Invalid header")
        }
        format("point.mesh") { point(vertex(0f, 0f, 0f)) }
    }
    check(loader.extensionOf("triangle.off") == null)
    loader.decode("origin.POINT.MESH", ByteBuffer.allocate(0)).use {
        check(it.mesh.pointCount == 1)
    }
    val data = ByteBuffer.allocate(1)
    val failure = runCatching { loader.decode("invalid.mesh", data).close() }.exceptionOrNull()
    check(failure is ModelDecodeException && failure.extension == "mesh")
    check(failure.byteOffset == 1 && data.position() == 0)
}
