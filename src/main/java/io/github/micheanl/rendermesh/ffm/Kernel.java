package io.github.micheanl.rendermesh.ffm;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;

final class Kernel {
    private static final FunctionDescriptor SIGNATURE = new BufferLayout(3, 1).descriptor();
    private final String name;
    private final MethodHandle handle;
    private final boolean writesMetadata;

    Kernel(String name) {
        this(name, false);
    }

    Kernel(String name, boolean writesMetadata) {
        this.name = name;
        this.handle = NativeLibrary.bind(name, SIGNATURE);
        this.writesMetadata = writesMetadata;
    }

    long invoke(MemorySegment data, MemorySegment second, MemorySegment metadata, MemorySegment output) {
        if (output.isReadOnly() || (writesMetadata && metadata.isReadOnly())) {
            throw new IllegalArgumentException("Read-only output for " + name);
        }
        long result;
        try {
            result = (long) handle.invokeExact(
                data, data.byteSize(), second, second.byteSize(), metadata, metadata.byteSize(), output, output.byteSize()
            );
        } catch (Throwable error) {
            throw new IllegalStateException("Cannot execute " + name, error);
        }
        return checked(name, result);
    }

    static long checked(String name, long result) {
        if (result >= 0) return result;
        throw switch (Math.toIntExact(result)) {
            case -1 -> new IllegalArgumentException("Malformed input for " + name);
            case -2 -> new IllegalArgumentException("Invalid buffer layout for " + name);
            case -3 -> new IllegalArgumentException("Output too small for " + name);
            case -4 -> new UnsupportedOperationException(name);
            default -> new IllegalStateException("Native failure in " + name + " (" + result + ")");
        };
    }
}
