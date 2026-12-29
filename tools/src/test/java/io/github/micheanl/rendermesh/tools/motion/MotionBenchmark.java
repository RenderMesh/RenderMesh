package io.github.micheanl.rendermesh.tools.motion;

import io.github.micheanl.rendermesh.collision.Aabb;
import io.github.micheanl.rendermesh.collision.motion.CollisionField;
import io.github.micheanl.rendermesh.collision.motion.MotionSolver;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import org.joml.Vector3d;

public final class MotionBenchmark {
    private static volatile double sink;
    private final MotionSolver solver = new MotionSolver();
    private final Aabb[] movers = new Aabb[128];
    private final Vector3d[] deltas = new Vector3d[movers.length];
    private final List<Aabb> obstacles;
    private final int chunk;

    private MotionBenchmark(int count, boolean shuffled) {
        int width = (int) Math.ceil(Math.sqrt(count));
        obstacles = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int x = i % width;
            int z = i / width;
            obstacles.add(new Aabb(x, -1, z, x + 1, 0, z + 1));
        }
        if (shuffled) Collections.shuffle(obstacles, new Random(481));
        for (int i = 0; i < movers.length; i++) {
            int tile = i * 83 % count;
            int x = tile % width;
            int z = tile / width;
            movers[i] = new Aabb(x + .1, .45, z + .1, x + .7, 2.25, z + .7);
            deltas[i] = new Vector3d((i % 3 - 1) * .22, -.5 - (i % 5) * .05, .15);
        }
        chunk = Math.max(movers.length, 65536 / count);
    }

    private double query(List<Aabb> walls, int count) {
        double sum = 0;
        for (int i = 0; i < count; i++) {
            int sample = i % movers.length;
            var move = solver.move(movers[sample], deltas[sample], walls, 0);
            sum += move.y() + move.x() + solver.getFirstImpact() + solver.getNormal().y();
        }
        return sum;
    }

    private double sample(List<Aabb> walls) {
        long start = System.nanoTime();
        int calls = 0;
        do {
            sink = query(walls, chunk);
            calls += chunk;
        } while (System.nanoTime() - start < 65_000_000L);
        return (System.nanoTime() - start) / (double) calls;
    }

    private void run(boolean shuffled) {
        var field = new CollisionField(obstacles);
        if (query(obstacles, movers.length) != query(field, movers.length)) {
            throw new AssertionError("Indexed and linear results differ");
        }
        double[] scan = new double[9];
        double[] indexed = new double[scan.length];
        long[] build = new long[scan.length];
        for (int i = -5; i < scan.length; i++) {
            long start = System.nanoTime();
            field = new CollisionField(obstacles);
            long elapsed = System.nanoTime() - start;
            if (i >= 0) build[i] = elapsed;
            if ((i & 1) == 0) {
                scan[Math.max(0, i)] = sample(obstacles);
                indexed[Math.max(0, i)] = sample(field);
            } else {
                indexed[Math.max(0, i)] = sample(field);
                scan[Math.max(0, i)] = sample(obstacles);
            }
        }
        Arrays.sort(scan);
        Arrays.sort(indexed);
        Arrays.sort(build);
        System.out.printf(Locale.ROOT, "%d,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%d,%.2f%n",
                obstacles.size(), shuffled ? "shuffled" : "ordered", scan[4], scan[0], scan[8],
                indexed[4], indexed[0], indexed[8], build[4], scan[4] / indexed[4]);
    }

    public static void main(String[] args) {
        System.out.println("boxes,order,list_ns,min,max,field_ns,min,max,build_ns,speedup");
        for (int count : new int[]{1, 16, 256, 10000}) new MotionBenchmark(count, false).run(false);
        new MotionBenchmark(10000, true).run(true);
    }
}
