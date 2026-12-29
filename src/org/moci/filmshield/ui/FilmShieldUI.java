package org.moci.filmshield.ui;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BaseEveryFrameCombatPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatUIAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import org.lazywizard.lazylib.ui.FontException;
import org.lazywizard.lazylib.ui.LazyFont;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.moci.filmshield.api.FilmShield;
import org.moci.filmshield.api.ShieldVisual;

/** 战斗 HUD 上的贴膜状态。用原字体图集画标签，保持原有 0.8 倍字距与每舰透明度。 */
public class FilmShieldUI extends BaseEveryFrameCombatPlugin {
    private static final String UI_KEY = "moci_filmshield.ui.v1";
    private static final float SIZE = 8f;
    private static final int MAX_LABELS = 64;
    private static final int BATCH_LIMIT = 64; // 限制局部遮挡检查的比较次数
    private LazyFont font;
    private boolean fontInitialized;
    private final ArrayList<Badge> badges = new ArrayList<>();
    // 第三方可以返回动态文本。按战斗缓存常用排版，避免为任意字符串持有 GPU 资源。
    private final Map<String, Label> labels = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Label> eldest) {
            return size() > MAX_LABELS;
        }
    };

    public static void register() {
        CombatEngineAPI engine = Global.getCombatEngine();
        if (engine != null && !engine.getCustomData().containsKey(UI_KEY)) {
            FilmShieldUI ui = new FilmShieldUI();
            engine.addPlugin(ui);
            engine.getCustomData().put(UI_KEY, ui);
        }
    }

    @Override
    public void renderInUICoords(ViewportAPI ignored) {
        if (Global.getCurrentState() == GameState.TITLE) return;
        CombatEngineAPI engine = Global.getCombatEngine();
        if (engine == null || !engine.isUIShowingHUD() || engine.isUIShowingDialog()) return;
        CombatUIAPI ui = engine.getCombatUI();
        if (ui != null && (ui.isShowingCommandUI() || ui.isShowingDeploymentDialog())) return;
        ViewportAPI view = engine.getViewport();
        ShipAPI player = engine.getPlayerShip();
        if (view == null || player == null) return;
        ShipAPI target = player.getShipTarget();
        var settings = Global.getSettings();
        float mouseX = view.convertScreenXToWorldX(settings.getMouseX());
        float mouseY = view.convertScreenYToWorldY(settings.getMouseY());
        float zoom = view.getViewMult();
        int count = 0;
        for (ShipAPI ship : engine.getShips()) {
            if (ship.isFighter() || !ship.isAlive() || ship.isHulk() || ship.isStationModule()) continue;
            ShieldVisual visual = FilmShield.visual(ship);
            if (visual == null || !visual.showStatus() || ship.isPhased()) continue;
            var pos = ship.getLocation();
            float radius = ship.getCollisionRadius();
            if (!view.isNearViewport(pos, radius + 500f)) continue;
            if (ship != target && ship != player) {
                float dx = mouseX - pos.x, dy = mouseY - pos.y, hover = 50f + radius;
                if (dx*dx + dy*dy >= hover*hover &&
                        (ship.getOwner() != player.getOwner() || !view.isNearViewport(pos, -radius * 1.25f))) continue;
            }
            float r = Math.min(150f, radius / zoom);
            r = ship == target ? Math.max(50f, r) : r * .66f;
            float offset = r * .6f * 1.6666f;
            if (count == badges.size()) badges.add(new Badge());
            Badge badge = badges.get(count++);
            // 先在原始基准点取整，再设置方块左下角。文字与方块沿用同一基准线。
            badge.x = (int)(view.convertWorldXtoScreenX(pos.x) + offset + 5f) - 1f;
            badge.y = (int)(view.convertWorldYtoScreenY(pos.y) + offset + 3f + 11f + 7f) + 2f;
            badge.on = visual.isActive();
            float alpha = ship.getAlphaMult() * ship.getExtraAlphaMult() * ship.getExtraAlphaMult2();
            badge.alpha = (byte)(int)(255f * Math.max(0f, Math.min(1f, alpha)));
            badge.label = label(visual.getStatusText());
        }
        if (count > 0) draw(count, settings.getScreenWidth(), settings.getScreenHeight());
    }

    private Label label(String text) {
        if (!fontInitialized) {
            fontInitialized = true;
            try {
                font = LazyFont.loadFont("graphics/fonts/victor10.fnt");
            } catch (FontException e) {
                Global.getLogger(FilmShieldUI.class).warn("[FILMSHIELD_UI] HUD font failed to load; status text disabled", e);
            }
        }
        if (font == null || text == null || text.isEmpty()) return null;
        Label result = labels.get(text);
        if (result == null) {
            result = new Label(font, text);
            labels.put(text, result);
        }
        return result;
    }

    private void draw(int count, float width, float height) {
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_CURRENT_BIT
                | GL11.GL_TEXTURE_BIT | GL11.GL_TRANSFORM_BIT | GL11.GL_LINE_BIT);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        GL11.glOrtho(0, width, 0, height, -1, 1);
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        GL11.glLoadIdentity();
        try {
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glLineWidth(1.5f);
            if (font != null) GL11.glBindTexture(GL11.GL_TEXTURE_2D, font.getTextureId());
            for (int first = 0; first < count;) {
                int end = groupEnd(first, count);
                GL11.glDisable(GL11.GL_TEXTURE_2D);
                // 实心指示块可连续提交。空心框仍用 GL_LINE_LOOP，逐个闭合。
                for (int i = first; i < end;) {
                    boolean filled = badges.get(i).on;
                    GL11.glBegin(filled ? GL11.GL_QUADS : GL11.GL_LINE_LOOP);
                    do {
                        Badge b = badges.get(i++);
                        b.color();
                        GL11.glVertex2f(b.x, b.y);
                        GL11.glVertex2f(b.x, b.y + SIZE);
                        GL11.glVertex2f(b.x + SIZE, b.y + SIZE);
                        GL11.glVertex2f(b.x + SIZE, b.y);
                    } while (filled && i < end && badges.get(i).on);
                    GL11.glEnd();
                }
                if (font != null) {
                    GL11.glEnable(GL11.GL_TEXTURE_2D);
                    GL11.glBegin(GL11.GL_QUADS);
                    for (int i = first; i < end; i++) {
                        Badge b = badges.get(i);
                        if (b.label == null) continue;
                        b.color();
                        b.label.emit(b.x + SIZE + 3f, b.y + font.getBaseHeight());
                    }
                    GL11.glEnd();
                }
                first = end;
            }
        } finally {
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glPopAttrib();
        }
    }

    // 分批只会把后舰的方块提前到前舰的文字之前。两者相交时截断，保留遮挡顺序。
    private int groupEnd(int first, int count) {
        int end = Math.min(count, first + BATCH_LIMIT);
        for (int i = first + 1; i < end; i++) {
            Badge next = badges.get(i);
            for (int j = first; j < i; j++) {
                Badge prior = badges.get(j);
                Label label = prior.label;
                if (label == null) continue;
                float dx = next.x - (prior.x + SIZE + 3f);
                float dy = next.y - prior.y;
                if (dx + SIZE + 2f >= label.left && dx - 2f <= label.right
                        && dy + SIZE + 2f >= label.bottom && dy - 2f <= label.top) return i;
            }
        }
        return end;
    }

    private static final class Badge {
        float x, y;
        boolean on;
        byte alpha;
        Label label;

        void color() {
            if (on) GL11.glColor4ub((byte)100, (byte)200, (byte)255, alpha);
            else GL11.glColor4ub((byte)255, (byte)50, (byte)50, alpha);
        }
    }

    private static final class Label {
        final float[] data;
        final int used;
        float left, right, bottom, top;

        Label(LazyFont font, String text) {
            data = new float[text.length() * 8];
            float height = font.getBaseHeight(), pen = 0;
            int cursor = 0;
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (!Character.isWhitespace(ch) && !Character.isSpaceChar(ch)) {
                    LazyFont.LazyChar glyph = font.getChar(ch);
                    float x = pen + glyph.getXOffset(), y = -glyph.getYOffset();
                    data[cursor++] = x;
                    data[cursor++] = y;
                    data[cursor++] = x + glyph.getWidth();
                    data[cursor++] = y - glyph.getHeight();
                    data[cursor++] = glyph.getTx1();
                    data[cursor++] = glyph.getTy1();
                    data[cursor++] = glyph.getTx2();
                    data[cursor++] = glyph.getTy2();
                    left = Math.min(left, x);
                    right = Math.max(right, x + glyph.getWidth());
                    bottom = Math.min(bottom, height + y - glyph.getHeight());
                    top = Math.max(top, height + y);
                }
                pen += font.calcWidth(String.valueOf(ch), height) * .8f;
            }
            used = cursor;
        }

        void emit(float x, float y) {
            // LazyFont.TOP_LEFT 在三个坐标轴上都有 0.01 的偏移。
            x += .01f;
            y += .01f;
            for (int i = 0; i < used; i += 8) {
                float x0 = x + data[i], y0 = y + data[i+1], x1 = x + data[i+2], y1 = y + data[i+3];
                float u0 = data[i+4], v0 = data[i+5], u1 = data[i+6], v1 = data[i+7];
                GL11.glTexCoord2f(u0, v0); GL11.glVertex3f(x0, y0, .01f);
                GL11.glTexCoord2f(u0, v1); GL11.glVertex3f(x0, y1, .01f);
                GL11.glTexCoord2f(u1, v1); GL11.glVertex3f(x1, y1, .01f);
                GL11.glTexCoord2f(u1, v0); GL11.glVertex3f(x1, y0, .01f);
            }
        }
    }
}
