package org.moci.filmshield.render;

import com.fs.starfarer.api.Global;
import java.awt.Color;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import org.apache.log4j.Logger;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.*;
import static org.lwjgl.opengl.GL11.*;
import static org.lwjgl.opengl.GL15.*;
import static org.lwjgl.opengl.GL20.*;
import static org.lwjgl.opengl.GL30.*;

/**
 * Optional GL 3.3 path. Adjacent ships share a stencil reference only when the world bounds of
 * their masks (including glow) are disjoint. An overlap ends the batch, never changes draw order.
 * Atlas tiles keep the original 512 x 512 UV grid. GPU objects belong to the GL context, not a ship.
 */
final class FilmShieldBatch {
    private static final Logger LOG = Global.getLogger(FilmShieldBatch.class);
    private static final int SLOTS = 16, WIDTH = 2048, HEIGHT = 1024;
    private static final int PART_ATTRS = 6, EFFECT_ATTRS = 7;
    private static final int STENCIL = 0, MASK = 1, NORMAL = 2;
    private static final float INV_255 = 1f / 255f;

    static final class Hull {
        final FilmShieldParts shapes = new FilmShieldParts();
        final FilmShieldParts normals = new FilmShieldParts();
        private float[] hits = new float[5 * 4];
        private int hitCount;
        float x, y, c, s, size, invSize, spread, progress, alpha, flux, glowHalf, glowWidth;
        float centerRelX, centerRelY, shipX, shipY;
        Color low, high;
        private float midX, midY, halfX, halfY, invHalfX, invHalfY, waveHalf;
        private float tileX, tileY;
        int tileSize;

        void reset(float x, float y, float facing, float size) {
            shapes.clear();
            normals.clear();
            hitCount = 0;
            this.x = x; this.y = y;
            double angle = Math.toRadians(facing);
            c = (float)Math.cos(angle);
            s = (float)Math.sin(angle);
            this.size = size;
            invSize = 1f / size;
        }

        void hit(float relX, float relY, float radius, float level, float flux) {
            int i = hitCount++ * 5;
            if (i == hits.length) hits = Arrays.copyOf(hits, i * 2);
            hits[i] = relX; hits[i+1] = relY; hits[i+2] = radius;
            hits[i+3] = level; hits[i+4] = flux;
        }

        void bounds(float pixelSize) {
            // Include the full rotated sprite rectangles, bilinear filter support and a screen-pixel guard.
            float padding = glowWidth * FilmShieldRenderer.EDGE_GLOW_QUAD_MARGIN + size * (2f / 512f) + 2f * pixelSize + 1f;
            midX = (shapes.minX + shapes.maxX) * .5f;
            midY = (shapes.minY + shapes.maxY) * .5f;
            halfX = (shapes.maxX - shapes.minX) * .5f + padding;
            halfY = (shapes.maxY - shapes.minY) * .5f + padding;
            invHalfX = 1f / halfX;
            invHalfY = 1f / halfY;
            // Trim empty corners of the 563-unit minimum wave quad. UV still uses the original size.
            float dx = Math.abs(midX - x) + halfX, dy = Math.abs(midY - y) + halfY;
            float ac = Math.abs(c), as = Math.abs(s);
            waveHalf = Math.min(size * .5f, Math.max(ac * dx + as * dy, as * dx + ac * dy));
            // Crop only unused, transparent texels. Even tile sizes align the original pixel centers;
            // keep a filter guard around every tap of the outer rim and every visible normal sample.
            float reach = Math.max(waveHalf, glowHalf + glowWidth);
            int pixels = (int)Math.ceil(Math.min(1f, reach * invSize * 2f) * 512f) + 4;
            tileSize = Math.min(512, Math.max(64, (pixels + 15) & ~15));
        }

        boolean overlaps(Hull other) {
            return Math.abs(midX - other.midX) <= halfX + other.halfX
                    && Math.abs(midY - other.midY) <= halfY + other.halfY;
        }
    }

    private final ArrayList<Hull> pool = new ArrayList<>();
    private int count;
    private float tileHalfUV, tileScale;
    private int clearWidth, clearHeight, partDraws, lastPartCount;
    private boolean hasNormals, glow;
    private final float[] staging = new float[768 * PART_ATTRS * 4];
    private final FloatBuffer stream = BufferUtils.createFloatBuffer(staging.length);
    private int cursor;
    private final int[] slots = new int[SLOTS], bound = new int[SLOTS];
    private int slotCount, blendSrc, blendDst;
    private long[] metrics;
    private boolean failed, reported;
    private static Resources shared;
    private Resources gpu;
    private float nextValidation;

    void begin(boolean glow) {
        count = 0;
        hasNormals = false;
        this.glow = glow;
    }

    Hull next() {
        if (pool.size() == count) pool.add(new Hull());
        return pool.get(count);
    }

    void accept(Hull hull, float pixelSize) {
        if (hull.shapes.count == 0) return;
        hull.bounds(pixelSize);
        hasNormals |= hull.normals.count > 0;
        count++;
    }

    int groupEnd(int start) {
        int tile = 0, end = start;
        next: while (end < count) {
            Hull candidate = pool.get(end);
            int needed = Math.max(tile, candidate.tileSize);
            if (end - start >= (WIDTH / needed) * (HEIGHT / needed)) break;
            for (int k = start; k < end; k++) if (candidate.overlaps(pool.get(k))) break next;
            tile = needed;
            end++;
        }
        int columns = WIDTH / tile;
        tileHalfUV = tile * (1f / 1024f);
        tileScale = 512f / tile;
        clearWidth = Math.min(columns, end - start) * tile;
        clearHeight = ((end - start + columns - 1) / columns) * tile;
        for (int j = start; j < end; j++) {
            Hull hull = pool.get(j);
            int index = j - start;
            hull.tileX = ((index % columns) * tile + (tile - 512) * .5f) * (1f / WIDTH);
            hull.tileY = ((index / columns) * tile + (tile - 512) * .5f) * (1f / HEIGHT);
        }
        return end;
    }

    /** Single shared destination per channel, never one texture per combatant. */
    private static final class Target {
        int texture, fbo;
        boolean ensure(boolean normal) {
            if (fbo != 0) return true;
            texture = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexImage2D(GL_TEXTURE_2D, 0, normal ? GL_RGB8 : GL_R8, WIDTH, HEIGHT, 0,
                    normal ? GL_RGB : GL_RED, GL_UNSIGNED_BYTE, (ByteBuffer)null);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            fbo = glGenFramebuffers();
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
            int status = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER);
            if (status == GL_FRAMEBUFFER_COMPLETE) return true;
            LOG.warn("[FILMSHIELD_RENDER] atlas incomplete normal=" + normal + " status=" + status);
            release();
            return false;
        }
        void release() {
            if (fbo != 0) glDeleteFramebuffers(fbo);
            if (texture != 0) glDeleteTextures(texture);
            fbo = texture = 0;
        }
    }

    private static final class Resources {
        final ContextCapabilities context = GLContext.getCapabilities();
        final Target mask = new Target(), normal = new Target();
        int parts, effects, passKind, corners, instances, partArray, effectArray;

        boolean init(FilmShieldShaderManager manager) {
            parts = manager.createShader("data/shaders/filmshield_parts.vert", "data/shaders/filmshield_parts.frag",
                    "moci_filmshield.parts", PART_ATTRS);
            effects = manager.createShader("data/shaders/filmshield.vert", "data/shaders/filmshield.frag",
                    "moci_filmshield.effects", EFFECT_ATTRS);
            if (parts == 0 || effects == 0) return false;
            passKind = glGetUniformLocation(parts, "passKind");
            int images = glGetUniformLocation(parts, "images[0]");
            int fx = glGetUniformLocation(effects, "fxTex");
            int rim = glGetUniformLocation(effects, "rimTex");
            int relief = glGetUniformLocation(effects, "normalTex");
            int light = glGetUniformLocation(effects, "normalLightDir");
            if (passKind < 0 || images < 0 || fx < 0 || rim < 0 || relief < 0 || light < 0) return false;
            glUseProgram(parts);
            var units = BufferUtils.createIntBuffer(SLOTS);
            for (int i = 0; i < SLOTS; i++) units.put(i);
            glUniform1(images, units.flip());
            glUseProgram(effects);
            glUniform1i(fx, 0);
            glUniform1i(rim, 1);
            glUniform1i(relief, 2);
            glUniform3f(light, FilmShieldRenderer.NORMAL_LIGHT_DIR_X, FilmShieldRenderer.NORMAL_LIGHT_DIR_Y,
                    FilmShieldRenderer.NORMAL_LIGHT_DIR_Z);
            corners = glGenBuffers();
            instances = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER, corners);
            var vertices = BufferUtils.createFloatBuffer(8);
            vertices.put(new float[]{0,0, 0,1, 1,1, 1,0}).flip();
            glBufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
            partArray = array(PART_ATTRS);
            effectArray = array(EFFECT_ATTRS);
            return true;
        }

        private int array(int attributes) {
            int vao = glGenVertexArrays();
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, corners);
            glEnableVertexAttribArray(0);
            glVertexAttribPointer(0, 2, GL_FLOAT, false, 8, 0L);
            glBindBuffer(GL_ARRAY_BUFFER, instances);
            for (int i = 0; i < attributes; i++) {
                glEnableVertexAttribArray(i + 1);
                glVertexAttribPointer(i + 1, 4, GL_FLOAT, false, attributes * 16, i * 16L);
                GL33.glVertexAttribDivisor(i + 1, 1);
            }
            return vao;
        }

        boolean valid() {
            return glIsProgram(parts) && glIsProgram(effects) && glIsBuffer(corners) && glIsBuffer(instances)
                    && glIsVertexArray(partArray) && glIsVertexArray(effectArray)
                    && (mask.fbo == 0 || glIsFramebuffer(mask.fbo) && glIsTexture(mask.texture))
                    && (normal.fbo == 0 || glIsFramebuffer(normal.fbo) && glIsTexture(normal.texture));
        }

        void release() {
            mask.release(); normal.release();
            glDeleteVertexArrays(partArray); glDeleteVertexArrays(effectArray);
            glDeleteBuffers(corners); glDeleteBuffers(instances);
        }
    }

    static void releaseNormals() {
        if (shared != null && shared.context == GLContext.getCapabilities()) shared.normal.release();
    }

    boolean available() { return !failed; }

    int effectProgram() { return gpu.effects; }
    int normalFramebuffer() { return gpu.normal.fbo; }

    void checkResources(float now) {
        if (gpu == null || now < nextValidation) return;
        nextValidation = now + 1f;
        if (gpu.context != GLContext.getCapabilities() || !gpu.valid()) {
            LOG.warn("[FILMSHIELD_RENDER] rebuilding invalid instancing resources");
            gpu = null;
        }
    }

    // Preparation completes before writing the game's stencil. A failed program or FBO uses the legacy path.
    private boolean prepare(FilmShieldShaderManager manager) {
        ContextCapabilities context = GLContext.getCapabilities();
        if (gpu == null || gpu.context != context) {
            if (shared != null && shared.context != context) shared = null;
            if (shared != null && !shared.valid()) {
                shared.release();
                shared = null;
            }
            if (shared == null) {
                var resources = new Resources();
                if (!resources.init(manager)) return false;
                shared = resources;
            }
            gpu = shared;
        }
        if (glow && !gpu.mask.ensure(false)) return false;
        if (hasNormals && !gpu.normal.ensure(true)) return false;
        if (!reported) {
            reported = true;
            LOG.info("[FILMSHIELD_RENDER] instancing ready parts=" + gpu.parts + " effects=" + gpu.effects
                    + " textureSlots=" + SLOTS + " atlas=" + WIDTH + "x" + HEIGHT);
        }
        return true;
    }

    boolean draw(FilmShieldShaderManager manager, int framebuffer, int fog, long[] metrics) {
        if (count == 0) return true;
        long started = metrics == null ? 0L : System.nanoTime();
        this.metrics = metrics;
        int previousVAO = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            if (!prepare(manager)) {
                failed = true;
                LOG.warn("[FILMSHIELD_RENDER] instancing unavailable; retaining per-ship rendering");
                return false;
            }
            Arrays.fill(bound, -1);
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_ALPHA_TEST);
            glEnable(GL_STENCIL_TEST);
            glBindBuffer(GL_ARRAY_BUFFER, gpu.instances);
            int ref = 0;
            for (int first = 0; first < count;) {
                int end = groupEnd(first);
                boolean normal = false;
                for (int j = first; j < end; j++) normal |= pool.get(j).normals.count > 0;
                if (metrics != null) {
                    metrics[8]++;
                    if (normal) metrics[9]++;
                }
                glUseProgram(gpu.parts);
                glBindVertexArray(gpu.partArray);
                if (glow || normal) {
                    glPushAttrib(GL_VIEWPORT_BIT | GL_SCISSOR_BIT);
                    try {
                        glEnable(GL_SCISSOR_TEST);
                        glScissor(0, 0, clearWidth, clearHeight);
                        glViewport(0, 0, WIDTH, HEIGHT);
                        glDisable(GL_STENCIL_TEST);
                        glColorMask(true, true, true, true);
                        glEnable(GL_BLEND);
                        // Never let an unused sampler refer to the current color attachment.
                        if (bound[1] == gpu.mask.texture) bind(1, 0);
                        if (bound[2] == gpu.normal.texture) bind(2, 0);
                        if (normal) {
                            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, gpu.normal.fbo);
                            glClearColor(.5f, .5f, 1f, 1f);
                            glClear(GL_COLOR_BUFFER_BIT);
                            drawParts(first, end, NORMAL);
                        }
                        if (glow) {
                            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, gpu.mask.fbo);
                            glClearColor(0, 0, 0, 0);
                            glClear(GL_COLOR_BUFFER_BIT);
                            glEnable(GL_ALPHA_TEST);
                            glAlphaFunc(GL_GREATER, FilmShieldRenderer.STENCIL_ALPHA_THRESHOLD);
                            drawParts(first, end, MASK);
                            glDisable(GL_ALPHA_TEST);
                        }
                    } finally {
                        glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                        glPopAttrib();
                    }
                }

                glEnable(GL_STENCIL_TEST);
                glDisable(GL_BLEND);
                glEnable(GL_ALPHA_TEST);
                glAlphaFunc(GL_GREATER, FilmShieldRenderer.STENCIL_ALPHA_THRESHOLD);
                glColorMask(false, false, false, false);
                if (ref == 255) ref = 0;
                if (ref == 0) glClear(GL_STENCIL_BUFFER_BIT);
                glStencilFunc(GL_ALWAYS, ++ref, 255);
                glStencilOp(GL_KEEP, GL_KEEP, GL_REPLACE);
                if (glow && partDraws == 1) {
                    // Identical instance data and texture bindings. Only the projection and alpha test change.
                    glUniform1f(gpu.passKind, STENCIL);
                    issue(lastPartCount);
                } else {
                    drawParts(first, end, STENCIL);
                }

                glDisable(GL_ALPHA_TEST);
                glColorMask(true, true, true, true);
                glEnable(GL_BLEND);
                glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
                glStencilOp(GL_KEEP, GL_KEEP, GL_KEEP);
                glStencilFunc(GL_EQUAL, ref, 255);
                glUseProgram(gpu.effects);
                glBindVertexArray(gpu.effectArray);
                bind(0, fog);
                bind(1, glow ? gpu.mask.texture : 0);
                bind(2, normal ? gpu.normal.texture : 0);
                for (int j = first; j < end; j++) inside(pool.get(j));
                submit(EFFECT_ATTRS);
                if (glow) {
                    glStencilFunc(GL_NOTEQUAL, ref, 255);
                    for (int j = first; j < end; j++) edge(pool.get(j), 5f);
                    submit(EFFECT_ATTRS);
                }
                first = end;
            }
            return true;
        } finally {
            glBindVertexArray(previousVAO);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            cursor = 0;
            this.metrics = null;
            if (metrics != null && metrics.length >= 14) metrics[11] += System.nanoTime() - started;
        }
    }

    private void bind(int unit, int texture) {
        if (bound[unit] == texture) return;
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, texture);
        bound[unit] = texture;
    }

    private void drawParts(int first, int end, int pass) {
        glUniform1f(gpu.passKind, pass);
        partDraws = 0;
        slotCount = 0;
        blendSrc = blendDst = -1;
        for (int j = first; j < end; j++) {
            Hull hull = pool.get(j);
            FilmShieldParts parts = pass == NORMAL ? hull.normals : hull.shapes;
            float c = hull.c * hull.invSize, s = hull.s * hull.invSize;
            for (int i = 0; i < parts.count; i++) {
                if (pass != STENCIL && (blendSrc != parts.src[i] || blendDst != parts.dst[i])) {
                    submit(PART_ATTRS);
                    blendSrc = parts.src[i]; blendDst = parts.dst[i];
                    glBlendFunc(blendSrc, blendDst);
                }
                int texture = parts.textures[i];
                int slot = 0;
                while (slot < slotCount && slots[slot] != texture) slot++;
                if (slot == SLOTS) {
                    submit(PART_ATTRS);
                    slot = slotCount = 0;
                }
                if (slot == slotCount) {
                    slots[slotCount++] = texture;
                    bind(slot, texture);
                }
                if (cursor + PART_ATTRS * 4 > staging.length) submit(PART_ATTRS);
                System.arraycopy(parts.data, i * FilmShieldParts.STRIDE, staging, cursor, FilmShieldParts.STRIDE);
                int o = cursor + FilmShieldParts.STRIDE;
                staging[o] = hull.x; staging[o+1] = hull.y; staging[o+2] = c; staging[o+3] = s;
                staging[o+4] = hull.tileX; staging[o+5] = hull.tileY; staging[o+6] = slot; staging[o+7] = tileScale;
                cursor += PART_ATTRS * 4;
            }
        }
        submit(PART_ATTRS);
    }

    private void submit(int attributes) {
        if (cursor == 0) return;
        int n = cursor / (attributes * 4);
        stream.clear().put(staging, 0, cursor).flip();
        glBufferData(GL_ARRAY_BUFFER, stream, GL_STREAM_DRAW);
        cursor = 0;
        if (attributes == PART_ATTRS) {
            partDraws++;
            lastPartCount = n;
        }
        issue(n);
    }

    private void issue(int n) {
        GL31.glDrawArraysInstanced(GL_QUADS, 0, 4, n);
        if (metrics != null) { metrics[3]++; metrics[7]++; }
    }

    private void inside(Hull h) {
        if (metrics != null) {
            metrics[2]++;
            metrics[4] += h.shapes.count;
            metrics[5] += h.normals.count;
            metrics[6] += h.hitCount;
        }
        float waveStrength = h.normals.count > 0 ? FilmShieldRenderer.NORMAL_RELIEF_STRENGTH : 0f;
        effect(h, h.x, h.y, h.waveHalf, h.waveHalf * h.invSize, 0, h.flux, waveStrength,
                h.progress, h.spread, h.size * .5f, h.alpha, .2f, .4f, 1f);
        float hitStrength = h.normals.count > 0 ? FilmShieldRenderer.HIT_NORMAL_RELIEF_STRENGTH : 0f;
        for (int i = 0; i < h.hitCount * 5; i += 5) {
            float dx = h.hits[i], dy = h.hits[i+1], radius = h.hits[i+2];
            effect(h, h.shipX + h.c * dx - h.s * dy, h.shipY + h.s * dx + h.c * dy,
                    radius, .5f, 1f + h.alpha, h.hits[i+4], hitStrength,
                    h.hits[i+3], radius, dx * FilmShieldRenderer.INV_HIT_UV_SCALE, dy * FilmShieldRenderer.INV_HIT_UV_SCALE,
                    h.centerRelX, h.centerRelY, h.invSize);
        }
        if (glow) edge(h, 4f);
    }

    private void edge(Hull h, float type) {
        float flux = h.hitCount == 0 ? h.flux : h.hits[h.hitCount * 5 - 1];
        effect(h, h.x, h.y, h.glowHalf, h.glowHalf * h.invSize, type, flux, 0f,
                h.progress, h.spread, h.size * .5f, h.alpha,
                h.invSize, h.glowWidth, FilmShieldRenderer.EDGE_GLOW_STRENGTH);
    }

    private void effect(Hull h, float x, float y, float half, float uvHalf,
                        float type, float flux, float normalStrength,
                        float sx, float sy, float sz, float sw, float gx, float gy, float gz) {
        if (cursor + EFFECT_ATTRS * 4 > staging.length) submit(EFFECT_ATTRS);
        int o = cursor;
        staging[o] = x; staging[o+1] = y; staging[o+2] = h.c * half; staging[o+3] = h.s * half;
        staging[o+4] = h.midX; staging[o+5] = h.midY; staging[o+6] = h.invHalfX; staging[o+7] = h.invHalfY;
        staging[o+8] = sx; staging[o+9] = sy; staging[o+10] = sz; staging[o+11] = sw;
        staging[o+12] = gx; staging[o+13] = gy; staging[o+14] = gz; staging[o+15] = type;
        staging[o+16] = h.low.getRed() * INV_255; staging[o+17] = h.low.getGreen() * INV_255;
        staging[o+18] = h.low.getBlue() * INV_255; staging[o+19] = flux;
        staging[o+20] = h.high.getRed() * INV_255; staging[o+21] = h.high.getGreen() * INV_255;
        staging[o+22] = h.high.getBlue() * INV_255; staging[o+23] = normalStrength;
        staging[o+24] = h.tileX; staging[o+25] = h.tileY; staging[o+26] = uvHalf; staging[o+27] = tileHalfUV;
        cursor += EFFECT_ATTRS * 4;
    }
}
