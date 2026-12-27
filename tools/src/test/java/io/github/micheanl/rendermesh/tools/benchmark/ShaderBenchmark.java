package io.github.micheanl.rendermesh.tools.benchmark;

import com.mojang.blaze3d.systems.RenderSystem;
import io.github.micheanl.rendermesh.Model;
import io.github.micheanl.rendermesh.RenderAPI;
import io.github.micheanl.rendermesh.bootstrap.ClientEntrypoint;
import io.github.micheanl.rendermesh.scene.ModelBatch;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.api.v0.IrisApi;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;

public final class ShaderBenchmark implements ClientModInitializer {
    private record Scene(String name, String asset, int indices) {}

    private static final Scene[] SCENES = {
        new Scene("empty", null, 0),
        new Scene("box", "Box", 36),
        new Scene("nodes", "NodePerformanceTest", 804804)
    };
    private final BenchmarkWorld world = new BenchmarkWorld();
    private final int warm = Integer.getInteger("bench.warm", 60);
    private final int count = Integer.getInteger("bench.count", 180);
    private final long[][] rows = new long[count][14];
    private int stage = -1;
    private int frame;
    private long last;
    private Model model;
    private ModelBatch batch;

    @Override
    public void onInitializeClient() {
        if (warm < 1 || count < 1) throw new IllegalArgumentException("Expected warmup and sample frames");
        world.install();
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null) return;
            client.player.setYRot(0);
            client.player.setXRot(0);
        });
        LevelExtractionEvents.END_EXTRACTION.register(context -> {
            var client = Minecraft.getInstance();
            if (client.gui.screen() != null || client.gui.overlay() != null) {
                if (stage >= 0 && stage < SCENES.length) throw new AssertionError("Interrupted benchmark");
                return;
            }
            if (stage < SCENES.length) sample(context.camera());
        });
    }

    private void next(Camera camera) {
        if (batch != null) batch.close();
        if (model != null) model.close();
        if (++stage == SCENES.length) {
            world.verify();
            System.out.println("PROBE COMPLETE client_mobs=0 server_mobs=0");
            Minecraft.getInstance().stop();
            return;
        }
        var pack = Iris.getIrisConfig().getShaderPackName().orElseThrow();
        var backend = RenderSystem.getDevice().getDeviceInfo().backendName();
        if (!IrisApi.getInstance().isShaderPackInUse() || !FabricLoader.getInstance().isModLoaded("sodium")
                || !pack.equals(System.getenv("BENCH_PACK")) || !backend.equalsIgnoreCase(System.getenv("BACKEND"))) {
            throw new AssertionError("Unexpected renderer or shader pack");
        }
        var window = Minecraft.getInstance().getWindow();
        var pos = camera.position();
        var scene = SCENES[stage];
        System.out.printf("PROBE active=true pack=%s sodium=true backend=%s size=%dx%d scene=%s camera=%s yaw=%s pitch=%s%n",
                pack, backend, window.getWidth(), window.getHeight(), scene.name, pos, camera.yRot(), camera.xRot());
        frame = 0;
        if (scene.asset == null) return;
        var path = Path.of(System.getenv("BENCH_MODELS"), "Khronos", scene.asset, "glTF-Binary", scene.asset + ".glb");
        long start = System.nanoTime();
        model = new RenderAPI().load(path);
        long loaded = System.nanoTime();
        if (model.getMesh().getIndexCount() != scene.indices) throw new AssertionError("Unexpected mesh");
        batch = ClientEntrypoint.scene.upload(model, model.newState());
        var sphere = model.getMesh().getBounds();
        var instance = batch.instance(pos.x, pos.y + 1, pos.z + 20);
        instance.getTransform().scale(8.0 / sphere.getRadius()).translate(-sphere.getX(), -sphere.getY(), -sphere.getZ());
        System.out.printf("PROBE %s loadMicros=%d uploadMicros=%d parts=%d indices=%d%n",
                scene.name, (loaded - start) / 1000, (System.nanoTime() - loaded) / 1000, model.getParts().size(), scene.indices);
    }

    private void sample(Camera camera) {
        long now = System.nanoTime();
        world.verify();
        if (stage < 0) {
            if (++frame == 160) next(camera);
        } else {
            if (frame >= warm) {
                int i = frame - warm;
                var row = rows[i];
                row[0] = i;
                row[1] = now - last;
                row[2] = ClientEntrypoint.scene.getStreamedShaderInstances();
                row[3] = ClientEntrypoint.scene.getIndexedShaderInstances();
                System.arraycopy(FrameTiming.main, 0, row, 4, 4);
                row[8] = world.clientMobs();
                System.arraycopy(FrameTiming.shadow, 0, row, 9, 4);
                row[13] = world.serverMobs();
                if (row[2] != 0 || row[3] != (stage == 0 ? 0 : 1) || row[7] != SCENES[stage].indices
                        || row[12] != 0 && row[12] != row[7]) throw new AssertionError("Unexpected submission");
            }
            if (++frame == warm + count) {
                save(SCENES[stage].name);
                next(camera);
            }
        }
        FrameTiming.reset();
        last = now;
    }

    private void save(String name) {
        try (var writer = Files.newBufferedWriter(Path.of(name + ".csv"), StandardOpenOption.CREATE_NEW)) {
            writer.write("frame,elapsed_ns,streamed,indexed,prepare_ns,execute_ns,draws,indices,client_mobs,"
                    + "shadow_prepare_ns,shadow_execute_ns,shadow_draws,shadow_indices,server_mobs\n");
            for (var row : rows) {
                for (int i = 0; i < row.length; i++) {
                    if (i > 0) writer.write(',');
                    writer.write(Long.toString(row[i]));
                }
                writer.newLine();
            }
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
