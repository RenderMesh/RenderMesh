package io.github.micheanl.rendermesh.tools.benchmark;

import java.util.Arrays;
import net.irisshaders.iris.api.v0.IrisApi;

public final class FrameTiming {
    static final long[] main = new long[4];
    static final long[] shadow = new long[4];
    private static long[] active;
    private static int phase;
    private static long start;

    private FrameTiming() {}

    public static void begin(boolean execute) {
        active = IrisApi.getInstance().isRenderingShadowPass() ? shadow : main;
        phase = execute ? 1 : 0;
        start = System.nanoTime();
    }

    public static void end() {
        active[phase] += System.nanoTime() - start;
        active = null;
    }

    public static void draw(int count, int instances) {
        if (active == null) return;
        active[2]++;
        active[3] += (long) count * instances;
    }

    static void reset() {
        Arrays.fill(main, 0);
        Arrays.fill(shadow, 0);
    }
}
