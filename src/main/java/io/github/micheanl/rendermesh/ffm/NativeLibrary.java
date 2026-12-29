package io.github.micheanl.rendermesh.ffm;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

final class NativeLibrary {
    private static final int ABI = 6;
    private static final Linker LINKER = Linker.nativeLinker();
    private static final SymbolLookup LIBRARY = load();

    private NativeLibrary() {}

    static MethodHandle bind(String name, FunctionDescriptor descriptor) {
        return LINKER.downcallHandle(LIBRARY.find(name).orElseThrow(), descriptor);
    }

    private static SymbolLookup load() {
        if (ADDRESS.byteSize() != Long.BYTES || ByteOrder.nativeOrder() != ByteOrder.LITTLE_ENDIAN) {
            throw new UnsupportedOperationException("RenderMesh requires a little-endian 64-bit platform");
        }
        Platform platform = Platform.host();
        try {
            Path library = extract(platform.getResource(), platform.getLibrary());
            SymbolLookup lookup = openLibrary(library);
            MethodHandle abi = LINKER.downcallHandle(lookup.find("abi_version").orElseThrow(), FunctionDescriptor.of(JAVA_INT));
            int version = (int) abi.invokeExact();
            if (version != ABI) throw new LinkageError("RenderMesh ABI mismatch: " + version + " vs " + ABI);
            return lookup;
        } catch (Throwable error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    static SymbolLookup openLibrary(Path library) {
        Path absolute = library.toAbsolutePath();
        try {
            return SymbolLookup.libraryLookup(absolute, Arena.global());
        } catch (IllegalArgumentException error) {
            try {
                System.load(absolute.toString());
            } catch (UnsatisfiedLinkError cause) {
                cause.addSuppressed(error);
                throw cause;
            }
            return SymbolLookup.libraryLookup(absolute, Arena.global());
        }
    }

    private static Path extract(String resource, String name) throws Exception {
        byte[] expected;
        try (InputStream input = open(resource + ".sha256")) {
            expected = HexFormat.of().parseHex(new String(input.readAllBytes(), StandardCharsets.US_ASCII).trim());
        }
        Path root = Files.createTempDirectory("rendermesh-");
        root.toFile().deleteOnExit();
        Path target = root.resolve(name);
        target.toFile().deleteOnExit();
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new DigestInputStream(open(resource), digest)) {
            Files.copy(input, target);
        }
        if (!MessageDigest.isEqual(expected, digest.digest())) throw new IOException("Invalid native artifact: " + resource);
        return target.toAbsolutePath();
    }

    private static InputStream open(String resource) throws IOException {
        InputStream input = NativeLibrary.class.getResourceAsStream(resource);
        if (input == null) throw new IOException("Missing RenderMesh platform library: " + resource);
        return input;
    }
}
