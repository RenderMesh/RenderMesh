package io.github.micheanl.rendermesh.render.backend.vulkan;

public interface TexelBufferViews {
    long findTexelView(int format);

    boolean retainTexelView(int format, long view);
}
