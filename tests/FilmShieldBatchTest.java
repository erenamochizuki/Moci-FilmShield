package org.moci.filmshield.render;

import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import java.awt.Color;
import java.lang.reflect.Proxy;
import org.lwjgl.opengl.GL11;
import org.lwjgl.util.vector.Vector2f;
import org.moci.filmshield.core.FilmShieldSettings;

/** Geometry fed to the real GL path. No GL calls or LunaLib required. */
public final class FilmShieldBatchTest {
    private static int checks;

    private static void check(boolean ok, String name) {
        checks++;
        if (!ok) throw new AssertionError(name);
    }

    private static void near(float actual, float expected) {
        check(Math.abs(actual - expected) < 0.0001f, actual + " != " + expected);
    }

    private static SpriteAPI sprite(float cx, float cy, float facing) {
        return (SpriteAPI) Proxy.newProxyInstance(SpriteAPI.class.getClassLoader(), new Class[]{SpriteAPI.class},
            (o, m, a) -> switch (m.getName()) {
                case "getWidth" -> 30f;
                case "getHeight" -> 10f;
                case "getCenterX" -> cx;
                case "getCenterY" -> cy;
                case "getAngle" -> facing;
                case "getTexX" -> 0.125f;
                case "getTexY" -> 0.25f;
                case "getTexWidth" -> 0.75f;
                case "getTexHeight" -> 0.5f;
                case "getAlphaMult" -> 0.25f;
                case "getColor" -> Color.WHITE;
                case "getBlendSrc" -> GL11.GL_SRC_ALPHA;
                case "getBlendDest" -> GL11.GL_ONE_MINUS_SRC_ALPHA;
                case "getTextureId" -> 36;
                default -> throw new AssertionError("Unexpected read or sprite mutation: " + m);
            });
    }

    public static void main(String[] args) {
        check(FilmShieldSettings.useNormalRelief(), "LunaLib must be optional");
        FilmShieldSettings.enableNormalRelief = false;
        check(!FilmShieldSettings.useNormalRelief(), "JSON disables normal maps");
        FilmShieldSettings.enableNormalRelief = true;

        var parts = new FilmShieldParts();
        var loc = new Vector2f(12, 9);
        var sprite = sprite(10, 2, 90);
        parts.add(sprite, sprite, loc, 1);
        near(parts.minX, 4); near(parts.maxX, 14);
        near(parts.minY, -1); near(parts.maxY, 29);
        near(parts.data[8], 0.125f); near(parts.data[9], 0.25f);
        near(parts.data[10], 0.75f); near(parts.data[11], 0.5f);
        near(parts.data[15], 1f); // weapon selection flash must not punch holes
        parts.clear();
        var centered = sprite(-1, -1, 0);
        parts.add(centered, centered, loc, 1);
        near(parts.minX, -3); near(parts.maxX, 27);
        near(parts.minY, 4); near(parts.maxY, 14);

        parts.clear();
        WeaponAPI weapon = (WeaponAPI) Proxy.newProxyInstance(WeaponAPI.class.getClassLoader(),
                new Class[]{WeaponAPI.class}, (o,m,a) -> {
            if (!m.getName().equals("renderBarrel")) throw new AssertionError(m);
            SpriteAPI barrel = (SpriteAPI)a[0];
            barrel.setAngle(0);
            barrel.setAlphaMult((float)a[2]);
            barrel.setCenterY(3);
            barrel.renderRegionAtCenter(12, 9, 0, 0, 0.5f, 1);
            barrel.setCenterY(5);
            barrel.renderRegionAtCenter(12, 9, 0.5f, 0, 0.5f, 1);
            return null;
        });
        parts.barrel(weapon, sprite, sprite, loc, 1);
        check(parts.count == 2, "both native barrel regions");
        near(parts.minX, 2); near(parts.maxX, 32);
        near(parts.minY, 4); near(parts.maxY, 16);
        near(parts.data[8], .001f); near(parts.data[10], .373f);
        near(parts.data[FilmShieldParts.STRIDE + 8], .376f);
        for (int i = 0; i < 200; i++) parts.add(centered, sprite, loc, 0.5f);
        check(parts.count == 202 && parts.textures[201] == 36, "growth preserves all instances");
        near(parts.data[201 * FilmShieldParts.STRIDE + 15], 127f / 255f);
        var batch = new FilmShieldBatch();
        batch.begin(true);
        for (int i = 0; i < 40; i++) {
            var h = batch.next();
            h.reset(120*i, 0, 90, 563.2f);
            h.shapes.add(centered, centered, new Vector2f(h.x, 0), 1);
            h.glowHalf = 60;
            h.glowWidth = 2;
            batch.accept(h, 1f);
            check(h.tileSize >= 116 && h.tileSize < 160 && h.tileSize % 2 == 0, "guarded, texel-aligned tile");
        }
        check(batch.groupEnd(0) == 40, "small disjoint ships can share a batch");
        var overlapping = batch.next();
        overlapping.reset(120, 0, 0, 563.2f);
        overlapping.shapes.add(centered, centered, new Vector2f(120, 0), 1);
        batch.accept(overlapping, 1f);
        check(batch.groupEnd(0) == 40, "overlap with an earlier hull splits the batch");
        batch.begin(true);
        for (int i = 0; i < 9; i++) {
            var h = batch.next();
            h.reset(120*i, 0, 0, 1000);
            h.shapes.add(centered, centered, new Vector2f(h.x, 0), 1);
            h.glowHalf = 500;
            batch.accept(h, 1f);
        }
        check(batch.groupEnd(0) == 8 && batch.groupEnd(8) == 9, "full-size atlas spills safely");
        System.out.println("FilmShield batch checks passed: " + checks);
    }
}
