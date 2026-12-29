package org.moci.filmshield.render;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GLContext;

/**
 * Opt-in combat-local diagnostics. The first ten counters are frames, CPU ns, visible ships, draw
 * submissions, shape/normal/hit quads, instanced submissions, groups and normal passes.
 * A longer array also records collection/submission CPU ns and asynchronous GPU timestamp intervals.
 * Timestamp intervals include pipeline bubbles. Never block for results or call glFinish.
 */
final class FilmShieldRenderProbe {
    private static final int PAIRS = 8;
    private static final int[] queries = new int[PAIRS * 2];
    private static Object context;
    private int read, pending;
    private int stopId;

    void begin(long[] counters) {
        if (counters.length < 14 || !GLContext.getCapabilities().OpenGL33) return;
        if (context != GLContext.getCapabilities()) {
            context = GLContext.getCapabilities();
            for (int i = 0; i < queries.length; i++) queries[i] = GL15.glGenQueries();
        }
        if (counters[0] == 0) pending = read = 0;
        while (pending > 0) {
            int endId = queries[2 * read + 1];
            if (GL15.glGetQueryObjecti(endId, GL15.GL_QUERY_RESULT_AVAILABLE) == 0) break;
            long end = GL33.glGetQueryObjectu(endId, GL15.GL_QUERY_RESULT);
            long start = GL33.glGetQueryObjectu(queries[2 * read], GL15.GL_QUERY_RESULT);
            counters[12]++;
            counters[13] += end - start;
            read = (read + 1) % PAIRS;
            pending--;
        }
        if (pending == PAIRS) return;
        int slot = 2 * ((read + pending) % PAIRS);
        GL33.glQueryCounter(queries[slot], GL33.GL_TIMESTAMP);
        stopId = queries[slot + 1];
    }

    void end() {
        if (stopId == 0) return;
        GL33.glQueryCounter(stopId, GL33.GL_TIMESTAMP);
        stopId = 0;
        pending++;
    }
}
