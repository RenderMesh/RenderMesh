package io.github.micheanl.rendermesh.format

import io.github.micheanl.rendermesh.Angle.Companion.radians
import io.github.micheanl.rendermesh.ModelAnchor
import io.github.micheanl.rendermesh.ModelBuilder
import io.github.micheanl.rendermesh.ModelDisplay
import io.github.micheanl.rendermesh.ModelCamera
import io.github.micheanl.rendermesh.ModelLight
import io.github.micheanl.rendermesh.animation.AnimationClip
import io.github.micheanl.rendermesh.animation.MaterialCurves
import io.github.micheanl.rendermesh.camera.CameraLens
import io.github.micheanl.rendermesh.ffm.AnimationTracks
import io.github.micheanl.rendermesh.ffm.ImportedScene
import java.nio.ByteBuffer
import org.joml.Matrix4f
import org.joml.Vector3f

internal fun ImportedScene.attachDisplay(mesh: ModelBuilder, data: ByteBuffer = document, count: Int = data.remaining() / 68) {
    repeat(count) {
        mesh.display(ModelDisplay.entries[data.int], Matrix4f(data))
        data.position(data.position() + 64)
    }
}

internal fun ImportedScene.attachChannels(mesh: ModelBuilder) {
    anchors?.let { data ->
        while (data.hasRemaining()) {
            val name = string(data)
            val kind = data.int
            val joint = data.int
            val rest = Matrix4f(data)
            data.position(data.position() + 64)
            if (kind == -1) {
                mesh.anchor(ModelAnchor(name, rest, joint))
            } else if (kind >= 2) {
                val color = Vector3f(data.float, data.float, data.float)
                mesh.anchor(ModelLight(name, ModelLight.Type.entries[kind - 2], rest, joint, color, data.float, data.float,
                    data.float, data.float))
            } else {
                val near = data.float
                val far = data.float
                val lens = if (kind == 0) {
                    CameraLens.Perspective(data.double.radians, near, far, data.float.takeUnless(Float::isNaN))
                } else {
                    CameraLens.Orthographic(data.float, data.float, near, far)
                }
                mesh.anchor(ModelCamera(name, lens, rest, joint))
            }
        }
    }
    animations?.let { data ->
        val parts by lazy(LazyThreadSafetyMode.NONE) { materialParts() }
        while (data.hasRemaining()) {
            val name = string(data)
            val duration = data.float
            val flags = data.int
            val joints = data.int
            val morphEnd = data.int
            val tracks = AnimationTracks(data) {
                if (flags and 2 == 0) null else MaterialCurves(data, parts, ::string)
            }
            mesh.attach(AnimationClip(name, duration, flags and 1 != 0, joints, morphEnd, tracks))
        }
    }
}
