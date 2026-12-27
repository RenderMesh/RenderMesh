package io.github.micheanl.rendermesh.ffm;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

final class StreamKernel {
    private final String name;
    private final MethodHandle handle;
    private final int inputs;
    private final ThreadLocal<long[]> lengths;

    StreamKernel(String name, int inputs) {
        this(name, inputs, 1);
    }

    StreamKernel(String name, int inputs, int outputs) {
        BufferLayout layout = new BufferLayout(inputs, outputs);
        this.name = name;
        this.inputs = inputs;
        int count = layout.getSize();
        lengths = ThreadLocal.withInitial(() -> new long[count]);
        handle = layout.spread(NativeLibrary.bind(name, layout.descriptor()));
    }

    long invoke(MemorySegment[] buffers) {
        long[] sizes = lengths.get();
        if (buffers.length != sizes.length) throw new IllegalArgumentException("Wrong stream count for " + name);
        for (int i = 0; i < buffers.length; i++) {
            MemorySegment buffer = buffers[i];
            if (i >= inputs && buffer.isReadOnly()) throw new IllegalArgumentException("Read-only output for " + name);
            sizes[i] = buffer.byteSize();
        }
        long result;
        try {
            result = (long) handle.invokeExact(buffers, sizes);
        } catch (Throwable error) {
            throw new IllegalStateException("Cannot execute " + name, error);
        }
        return Kernel.checked(name, result);
    }
}
