package io.github.micheanl.rendermesh.tools.access;

import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweaker;
import net.fabricmc.loader.impl.lib.classtweaker.api.ClassTweakerReader;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

public final class AccessCompiler {
    private AccessCompiler() {}

    public static void main(String[] args) throws IOException {
        var tweaker = rules(args[1]);
        var targets = new HashSet<>(tweaker.getTargets());
        try (var input = new ZipFile(args[0]);
             var output = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(args[2]))))) {
            output.setLevel(Deflater.BEST_SPEED);
            var entries = input.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".class")) continue;
                String type = name.substring(0, name.length() - ".class".length());
                var compiled = new ZipEntry(name);
                compiled.setTime(0L);
                output.putNextEntry(compiled);
                try (var data = input.getInputStream(entry)) {
                    if (targets.remove(type)) {
                        var reader = new ClassReader(data);
                        var writer = new ClassWriter(reader, 0);
                        reader.accept(tweaker.createClassVisitor(Opcodes.ASM9, writer, null), 0);
                        output.write(writer.toByteArray());
                    } else {
                        data.transferTo(output);
                    }
                }
                output.closeEntry();
            }
        }
        if (!targets.isEmpty()) throw new IOException("Missing access targets " + targets);
    }

    private static ClassTweaker rules(String path) throws IOException {
        try (var module = new ZipFile(path)) {
            var rule = module.stream().filter(entry -> entry.getName().endsWith(".classtweaker"))
                .findFirst().orElseThrow(() -> new IOException("No Fabric access rules in " + path));
            var tweaker = ClassTweaker.newInstance();
            try (var input = module.getInputStream(rule)) {
                ClassTweakerReader.create(tweaker).read(input.readAllBytes(), "official");
            }
            return tweaker;
        }
    }
}
