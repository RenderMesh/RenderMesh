package io.github.micheanl.rendermesh.render

import com.mojang.blaze3d.vertex.PoseStack
import io.github.micheanl.rendermesh.ModelDsl
import net.minecraft.client.renderer.OrderedSubmitNodeCollector
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.LightCoordsUtil

inline fun OrderedSubmitNodeCollector.model(
    renderer: ModelRenderer, poses: PoseStack,
    light: Int = LightCoordsUtil.FULL_BRIGHT, overlay: Int = OverlayTexture.NO_OVERLAY, tint: Int = -1,
    transform: @ModelDsl PoseStack.() -> Unit = {},
) {
    if (tint ushr 24 == 0) return
    poses.pushPose()
    try {
        poses.transform()
        renderer.submit(this, poses, light, overlay, tint)
    } finally {
        poses.popPose()
    }
}
