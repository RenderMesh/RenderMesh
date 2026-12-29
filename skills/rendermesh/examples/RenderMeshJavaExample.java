package example;

import io.github.micheanl.rendermesh.PlacedModel;
import io.github.micheanl.rendermesh.RenderAPI;
import java.nio.file.Path;
import org.joml.Vector3dc;

public final class RenderMeshJavaExample implements AutoCloseable {
    private final PlacedModel placed;

    public RenderMeshJavaExample(Path path, double x, double y, double z) {
        placed = new RenderAPI().place(path, x, y, z);
    }

    public void play(String clip) {
        placed.play(clip, true);
    }

    public void advance(float seconds) {
        placed.advance(seconds);
    }

    public void moveBy(Vector3dc delta) {
        placed.moveBy(delta);
    }

    @Override
    public void close() {
        placed.close();
    }

    public static int triangleCount(Path path) {
        try (var model = new RenderAPI().load(path)) {
            return model.getMesh().getTriangleCount();
        }
    }

    public static void main(String[] args) {
        if (args.length != 1) throw new IllegalArgumentException("Expected a model path");
        System.out.println(triangleCount(Path.of(args[0])));
    }
}
