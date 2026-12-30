package example;

import io.github.micheanl.rendermesh.world.SyncedModel;
import io.github.micheanl.rendermesh.world.WorldModels;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

public final class GateJavaExample {
    private static final String TOGGLE = "demo:toggle_gate";

    public static AutoCloseable initialize() {
        return WorldModels.registerBehavior(TOGGLE, gate -> gate.onInteract("panel", event -> {
            var model = event.getModel();
            if ("Open".equals(model.snapshot().getClip())) model.stop();
            else model.play("Open", false);
        }));
    }

    public static SyncedModel ensure(ServerLevel level, String key, Vec3 at) {
        return WorldModels.getOrSpawn(level, key, "demo:models/gate.glb", at,
            gate -> gate.animatedHitboxes().behavior(TOGGLE));
    }
}
