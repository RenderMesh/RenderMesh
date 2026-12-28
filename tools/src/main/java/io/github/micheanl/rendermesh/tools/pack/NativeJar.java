package io.github.micheanl.rendermesh.tools.pack;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

public final class NativeJar {
    public static void main(String[] args) throws Exception {
        var sha256 = MessageDigest.getInstance("SHA-256");
        try (var jar = new JarOutputStream(Files.newOutputStream(Path.of(args[0])))) {
            for (int i = 1; i < args.length; i += 2) {
                String name = "META-INF/natives/" + args[i];
                byte[] bytes = Files.readAllBytes(Path.of(args[i + 1]));
                write(jar, name, bytes);
                String checksum = HexFormat.of().formatHex(sha256.digest(bytes)) + "\n";
                write(jar, name + ".sha256", checksum.getBytes(StandardCharsets.US_ASCII));
            }
        }
    }

    private static void write(JarOutputStream jar, String name, byte[] bytes) throws IOException {
        var entry = new JarEntry(name);
        entry.setTime(0);
        jar.putNextEntry(entry);
        jar.write(bytes);
        jar.closeEntry();
    }
}
