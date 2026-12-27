package io.github.micheanl.rendermesh.ffm;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

import static java.lang.foreign.ValueLayout.ADDRESS;

final class SceneOwner implements Runnable {
    private static final MethodHandle RELEASE = NativeLibrary.bind("release_scene", FunctionDescriptor.ofVoid(ADDRESS));
    private final MemorySegment handle;

    SceneOwner(long address) {
        handle = MemorySegment.ofAddress(address);
    }

    @Override
    public void run() {
        try {
            RELEASE.invokeExact(handle);
        } catch (Throwable error) {
            throw new IllegalStateException("Cannot release scene", error);
        }
    }
}
