package io.github.micheanl.rendermesh.render.backend.opengl;

import com.mojang.renderpearl.api.buffers.GpuBuffer;

public interface TexelBufferBinding {
    static boolean needsAttachment(Object uniform, GpuBuffer buffer) {
        return !(uniform instanceof TexelBufferBinding binding) || binding.replaceTexelBuffer(buffer);
    }

    boolean replaceTexelBuffer(GpuBuffer buffer);
}
