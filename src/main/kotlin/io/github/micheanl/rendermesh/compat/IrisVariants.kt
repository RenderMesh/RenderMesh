package io.github.micheanl.rendermesh.compat

import net.irisshaders.iris.pipeline.programs.ExtendedShader

internal interface IrisVariants {
    fun poseShader(): ExtendedShader?
    fun layerShader(): ExtendedShader?
}
