package org.moci.filmshield.render;

import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import java.awt.Color;
import java.util.Arrays;
import org.lwjgl.util.vector.Vector2f;

/**
 * One reusable snapshot of all sprite quads in a ship's mask or normal layer.
 * A second pass can use exactly the same geometry without calling back into the game.
 * Contains only numbers between frames, never engine objects or references to shared sprites.
 */
final class FilmShieldParts {
    static final int STRIDE = 16;
    private static final float INV_255 = 1f / 255f;
    int count;
    int[] textures = new int[16], src = new int[16], dst = new int[16];
    float[] data = new float[16 * STRIDE];
    float minX, minY, maxX, maxY;
    private final Barrel barrel = new Barrel();
    private float[] angles = new float[16];

    FilmShieldParts() { clear(); }

    void clear() {
        count = 0;
        minX = minY = Float.POSITIVE_INFINITY;
        maxX = maxY = Float.NEGATIVE_INFINITY;
    }

    void add(SpriteAPI texture, SpriteAPI geometry, Vector2f location, float alpha) {
        if (texture == null || geometry == null) return;
        put(texture, location.x, location.y, geometry.getWidth(), geometry.getHeight(),
                geometry.getCenterX(), geometry.getCenterY(), geometry.getAngle(), alpha,
                0f, 0f, 1f, 1f, false);
    }

    void barrel(WeaponAPI weapon, SpriteAPI texture, SpriteAPI geometry, Vector2f location, float alpha) {
        if (texture == null || geometry == null) return;
        barrel.texture = texture;
        barrel.setSize(geometry.getWidth(), geometry.getHeight());
        barrel.setCenter(geometry.getCenterX(), geometry.getCenterY());
        barrel.setAngle(geometry.getAngle());
        barrel.setAlphaMult(alpha);
        try {
            // Keep recoil, individual barrels and mount offsets in the engine's WeaponAPI implementation.
            weapon.renderBarrel(barrel, location, alpha);
        } finally {
            barrel.texture = null;
        }
    }

    private void put(SpriteAPI sprite, float x, float y, float w, float h, float cx, float cy, float angle,
                     float alpha, float tx, float ty, float tw, float th, boolean region) {
        int texture = sprite.getTextureId();
        if (texture <= 0 || w == 0f || h == 0f || tw == 0f || th == 0f) return;
        if (count == textures.length) {
            int capacity = count * 2;
            textures = Arrays.copyOf(textures, capacity);
            angles = Arrays.copyOf(angles, capacity);
            src = Arrays.copyOf(src, capacity);
            dst = Arrays.copyOf(dst, capacity);
            data = Arrays.copyOf(data, capacity * STRIDE);
        }
        // The -1 sentinel on either axis means rotate about the middle of the image.
        if (cx == -1f || cy == -1f) { cx = w * 0.5f; cy = h * 0.5f; }
        int i = count * STRIDE;
        float c, s;
        if (textures[count] != 0 && angles[count] == angle) {
            c = data[i+2]; s = data[i+3];
        } else {
            double r = Math.toRadians(angle);
            c = (float)Math.cos(r); s = (float)Math.sin(r);
            angles[count] = angle;
        }
        float left = tx * w - cx, bottom = ty * h - cy;
        float width = tw * w, height = th * h;
        float ox = x + c * left - s * bottom, oy = y + s * left + c * bottom;
        float ax = c * width, ay = s * width, bx = -s * height, by = c * height;
        float mx = ox + 0.5f * (ax + bx), my = oy + 0.5f * (ay + by);
        float rx = 0.5f * (Math.abs(ax) + Math.abs(bx)), ry = 0.5f * (Math.abs(ay) + Math.abs(by));
        minX = Math.min(minX, mx - rx); maxX = Math.max(maxX, mx + rx);
        minY = Math.min(minY, my - ry); maxY = Math.max(maxY, my + ry);

        textures[count] = texture;
        src[count] = sprite.getBlendSrc();
        dst[count] = sprite.getBlendDest();
        count++;
        data[i] = x; data[i+1] = y; data[i+2] = c; data[i+3] = s;
        data[i+4] = left; data[i+5] = bottom; data[i+6] = width; data[i+7] = height;
        // RC8 Sprite.renderRegion uses fractional image UV, inset by .001 on each side.
        // Full sprites instead use the current (possibly animated or flipped) texture rectangle.
        float u = sprite.getTexWidth(), v = sprite.getTexHeight();
        data[i+8] = region ? tx * u + .001f : sprite.getTexX();
        data[i+9] = region ? ty * v + .001f : sprite.getTexY();
        data[i+10] = region ? tw * u - .002f : u;
        data[i+11] = region ? th * v - .002f : v;
        Color color = sprite.getColor();
        data[i+12] = color.getRed() * INV_255;
        data[i+13] = color.getGreen() * INV_255;
        data[i+14] = color.getBlue() * INV_255;
        data[i+15] = ((int)(color.getAlpha() * alpha) & 255) * INV_255;
    }

    static final class UnsupportedBarrel extends UnsupportedOperationException {
        private static final long serialVersionUID = 1L;
    }

    /** SpriteAPI adapter for RC8's MultiBarrelRecoilTracker. It never mutates the ship or normal sprite. */
    private final class Barrel implements SpriteAPI {
        private SpriteAPI texture;
        private float w, h, cx, cy, angle, alpha;
        @Override public void setAngle(float value) { angle = value; }
        @Override public void setCenter(float x, float y) { cx = x; cy = y; }
        @Override public void setCenterX(float value) { cx = value; }
        @Override public void setCenterY(float value) { cy = value; }
        @Override public void setSize(float width, float height) { w = width; h = height; }
        @Override public void setWidth(float value) { w = value; }
        @Override public void setHeight(float value) { h = value; }
        @Override public void setAlphaMult(float value) { alpha = value; }
        @Override public float getAngle() { return angle; }
        @Override public float getCenterX() { return cx; }
        @Override public float getCenterY() { return cy; }
        @Override public float getWidth() { return w; }
        @Override public float getHeight() { return h; }
        @Override public float getAlphaMult() { return alpha; }
        @Override public void renderRegionAtCenter(float x, float y, float tx, float ty, float tw, float th) {
            put(texture, x, y, w, h, cx, cy, angle, alpha, tx, ty, tw, th, true);
        }
        @Override public void renderAtCenter(float x, float y) {
            put(texture, x, y, w, h, cx, cy, angle, alpha, 0f, 0f, 1f, 1f, false);
        }
        @Override public void renderRegion(float x, float y, float tx, float ty, float tw, float th) {
            renderRegionAtCenter(x + w * .5f, y + h * .5f, tx, ty, tw, th);
        }
        @Override public void render(float x, float y) { renderAtCenter(x + w * .5f, y + h * .5f); }
        @Override public void renderNoBind(float x, float y) { render(x, y); }
        @Override public void renderAtCenterNoBind(float x, float y) { renderAtCenter(x, y); }
        @Override public int getTextureId() { return texture.getTextureId(); }
        @Override public int getBlendSrc() { return texture.getBlendSrc(); }
        @Override public int getBlendDest() { return texture.getBlendDest(); }
        @Override public float getTexX() { return texture.getTexX(); }
        @Override public float getTexY() { return texture.getTexY(); }
        @Override public float getTexWidth() { return texture.getTexWidth(); }
        @Override public float getTexHeight() { return texture.getTexHeight(); }
        @Override public float getTextureWidth() { return texture.getTextureWidth(); }
        @Override public float getTextureHeight() { return texture.getTextureHeight(); }
        @Override public Color getColor() { return texture.getColor(); }
        @Override public Color getAverageColor() { return texture.getAverageColor(); }
        @Override public Color getAverageBrightColor() { return texture.getAverageBrightColor(); }
        // Unexpected non-quad or stateful renderers must not draw into the host framebuffer.
        @Override public void renderWithCorners(float a,float b,float c,float d,float e,float f,float g,float h) { throw unsupported(); }
        @Override public void bindTexture() { throw unsupported(); }
        @Override public void setBlendFunc(int a, int b) { throw unsupported(); }
        @Override public void setAdditiveBlend() { throw unsupported(); }
        @Override public void setNormalBlend() { throw unsupported(); }
        @Override public void setColor(Color value) { throw unsupported(); }
        @Override public void setTexX(float value) { throw unsupported(); }
        @Override public void setTexY(float value) { throw unsupported(); }
        @Override public void setTexWidth(float value) { throw unsupported(); }
        @Override public void setTexHeight(float value) { throw unsupported(); }
        private UnsupportedOperationException unsupported() {
            return new UnsupportedBarrel();
        }
    }
}
