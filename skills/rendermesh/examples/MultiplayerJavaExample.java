package example;

import io.github.micheanl.rendermesh.world.ImpactEffects;
import io.github.micheanl.rendermesh.world.SyncedModel;
import io.github.micheanl.rendermesh.world.WorldModels;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

public final class MultiplayerJavaExample {
    public static SyncedModel spawnCart(ServerLevel level, Vec3 position, String resource, String clip) {
        return WorldModels.spawn(level, resource, position, model -> {
            model.play(clip).solid(0.2).physics(3.0);
            model.onImpact(hit -> {
                if (hit.getProjectile()) ImpactEffects.sparks(hit);
            });
        });
    }
}
