package io.github.micheanl.rendermesh.tools.benchmark;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.clock.WorldClocks;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;

public final class BenchmarkWorld {
    private volatile MinecraftServer trial;
    private volatile AssertionError failure;
    private volatile int serverMobs = -1;
    private volatile int clientMobs = -1;

    public void install() {
        Path copy = trialCopy();
        ServerLifecycleEvents.SERVER_STARTING.register(server -> {
            if (trial != null || !(server instanceof IntegratedServer) || server.isPublished()
                    || !server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize().equals(copy)
                    || !"Trial".equals(server.getWorldData().getLevelName())
                    || server.getWorldGenSettings().options().seed() != 425062L) {
                throw fail("Expected the offline Trial benchmark copy");
            }
            trial = server;
        });
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (trial != server || !copy.equals(trialCopy()) || server.isPublished()) throw fail("Unexpected benchmark server");
            scanServer(server);
            var rules = server.getGameRules();
            for (var key : List.of(GameRules.ADVANCE_TIME, GameRules.ADVANCE_WEATHER, GameRules.SPAWN_MOBS,
                    GameRules.SPAWN_MONSTERS, GameRules.SPAWN_PATROLS, GameRules.SPAWN_WANDERING_TRADERS,
                    GameRules.SPAWN_PHANTOMS, GameRules.SPAWN_WARDENS, GameRules.SPAWNER_BLOCKS_WORK, GameRules.RAIDS)) {
                rules.set(key, false, server);
            }
            rules.set(GameRules.RANDOM_TICK_SPEED, 0, server);
            server.setWeatherParameters(100000, 0, false, false);
            server.clockManager().setTotalTicks(server.registryAccess().getOrThrow(WorldClocks.OVERWORLD), 4500);
            System.out.println("PROBE mobSpawning=" + rules.get(GameRules.SPAWN_MOBS) + " clock=4500");
        });
        ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
            if (level.getServer() == trial) checkMob(entity, "server");
        });
        ClientEntityEvents.ENTITY_LOAD.register((entity, level) -> checkMob(entity, "client"));
        ServerTickEvents.END_SERVER_TICK.register(this::scanServer);
        ClientTickEvents.END_LEVEL_TICK.register(this::scanClient);
        LevelExtractionEvents.END_EXTRACTION.register(context -> scanClient(context.level()));
    }

    private static Path trialCopy() {
        String workspace = System.getenv("BUILD_WORKSPACE_DIRECTORY");
        if (workspace == null || !Path.of(workspace).isAbsolute()) throw new AssertionError("Missing benchmark workspace");
        try {
            Path root = Path.of(workspace).toRealPath().resolve("out/iris/client");
            Path run = Path.of("").toRealPath();
            Path world = run.resolve("saves/Trial");
            if (!root.equals(run.getParent()) || !world.equals(world.toRealPath())
                    || !Files.isRegularFile(world.resolve("level.dat"), LinkOption.NOFOLLOW_LINKS)) {
                throw new AssertionError("Expected a copied saves/Trial in a benchmark case");
            }
            try (var files = Files.walk(world)) {
                if (files.anyMatch(Files::isSymbolicLink)) throw new AssertionError("Linked benchmark world data");
            }
            return world;
        } catch (IOException error) {
            throw new AssertionError("Cannot verify the benchmark world", error);
        }
    }

    private AssertionError fail(String message) {
        failure = new AssertionError(message);
        return failure;
    }

    private void checkMob(Entity entity, String side) {
        if (entity instanceof Mob) throw fail("Mob loaded on " + side + ": " + entity.getType());
    }

    private void scanServer(MinecraftServer server) {
        if (failure != null) throw failure;
        if (server != trial) throw fail("Unexpected server tick");
        int count = 0;
        for (var level : server.getAllLevels()) {
            for (var entity : level.getAllEntities()) if (entity instanceof Mob) count++;
        }
        serverMobs = count;
        if (count != 0) throw fail("Server mobs detected: " + count);
    }

    private void scanClient(ClientLevel level) {
        if (failure != null) throw failure;
        if (trial == null || Minecraft.getInstance().getSingleplayerServer() != trial) throw fail("Unexpected client level");
        int count = 0;
        for (var entity : level.entitiesForRendering()) if (entity instanceof Mob) count++;
        clientMobs = count;
        if (count != 0) throw fail("Client mobs detected: " + count);
    }

    public int serverMobs() {
        return serverMobs;
    }

    public int clientMobs() {
        return clientMobs;
    }

    public void verify() {
        if (failure != null) throw failure;
        if (serverMobs != 0 || clientMobs != 0) throw fail("Missing benchmark world observations");
    }
}
