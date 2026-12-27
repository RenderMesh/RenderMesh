package io.github.micheanl.rendermesh.render.animation

import com.mojang.renderpearl.api.GpuFormat

internal enum class SkinWeightLayout(val format: GpuFormat, val influences: Int) {
    RIGID_BYTE(GpuFormat.R8_UINT, 1),
    RIGID_SHORT(GpuFormat.R16_UINT, 1),
    PACKED_PAIR(GpuFormat.R32_UINT, 2),
    PAIR(GpuFormat.RG32_UINT, 2),
    FULL(GpuFormat.RGBA32_UINT, 4);

    companion object {
        fun ofStride(bytes: Int) = entries.single { it.format.blockSize() == bytes }
    }
}
