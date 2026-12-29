package org.moci.filmshield.render;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import java.awt.Color;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.Pbuffer;
import org.lwjgl.opengl.PixelFormat;
import org.lwjgl.util.vector.Vector2f;
import static org.lwjgl.opengl.GL11.*;

/** Optional off-screen driver checks. Run from the library root with tests/check-render.ps1. */
public final class FilmShieldBatchGLTest {
    private static int checks;
    private static void check(boolean ok, String why) {
        checks++;
        if (!ok) throw new AssertionError(why);
    }

    private static int texture(int rgba) {
        int id = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, id);
        var pixels = BufferUtils.createByteBuffer(4);
        pixels.putInt(rgba).flip();
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, 1, 1, 0, GL_RGBA, GL_UNSIGNED_BYTE, pixels);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        return id;
    }

    private static SpriteAPI sprite(int id) {
        return (SpriteAPI)Proxy.newProxyInstance(SpriteAPI.class.getClassLoader(), new Class[]{SpriteAPI.class},
            (o,m,a) -> switch (m.getName()) {
                case "getTextureId" -> id;
                case "getWidth", "getHeight" -> 8f;
                case "getTexWidth", "getTexHeight" -> 1f;
                case "getCenterX","getCenterY" -> 4f;
                case "getAngle","getTexX","getTexY" -> 0f;
                case "getColor" -> Color.WHITE;
                case "getBlendSrc" -> GL_SRC_ALPHA;
                case "getBlendDest" -> GL_ONE_MINUS_SRC_ALPHA;
                default -> throw new AssertionError(m);
            });
    }

    private static FilmShieldBatch.Hull add(FilmShieldBatch batch, float x, float y, Color tint) {
        var h = batch.next();
        h.reset(x, y, 0, 512);
        h.low = h.high = tint;
        h.shipX = x; h.shipY = y;
        h.glowWidth = 2; h.glowHalf = 10;
        h.alpha = 1;
        h.progress = .01f;
        h.spread = 80;
        return h;
    }

    private static int channel(int x, int y, int c) {
        var result = BufferUtils.createByteBuffer(4);
        glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, result);
        return result.get(c) & 255;
    }

    private static long[] draw(FilmShieldBatch b, FilmShieldShaderManager manager, int white) {
        long[] metrics = new long[14];
        glClearColor(0,0,0,1);
        glClear(GL_COLOR_BUFFER_BIT);
        int previousVAO = glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int oldBuffer = glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING);
        glPushAttrib(GL_ALL_ATTRIB_BITS);
        glPushClientAttrib(GL_CLIENT_VERTEX_ARRAY_BIT | GL_CLIENT_PIXEL_STORE_BIT);
        try {
            glStencilMask(0xff);
            glClearStencil(0);
            check(b.draw(manager,0,white,metrics),"Expected real instanced draws");
        } finally {
            GL20.glUseProgram(0);
            GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,oldBuffer);
            glPopClientAttrib();
            glPopAttrib();
        }
        check(glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING) == previousVAO, "VAO restored");
        check(glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING) == oldBuffer, "array buffer restored");
        check(glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING) == 0, "draw framebuffer restored");
        check(glGetInteger(GL13.GL_ACTIVE_TEXTURE) == GL13.GL_TEXTURE0, "active unit restored");
        for (int i=0;i<16;i++) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0+i);
            check(glGetInteger(GL_TEXTURE_BINDING_2D)==white, "texture binding restored for unit " + i);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int err = glGetError();
        check(err == 0, "GL error " + err);
        return metrics;
    }

    private static void test() {
        var manager = new FilmShieldShaderManager();
        var batch = new FilmShieldBatch();
        int white = texture(-1);
        SpriteAPI[] sprites = new SpriteAPI[24];
        for (int i=0;i<sprites.length;i++) sprites[i] = sprite(texture(-1));
        var transparent = sprite(texture(0));
        var normal = sprite(texture(0xffff8080));
        for (int i = 15; i >= 0; i--) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0+i);
            glBindTexture(GL_TEXTURE_2D, white);
        }
        GL30.glBindVertexArray(GL30.glGenVertexArrays());
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,GL15.glGenBuffers());
        glViewport(0,0,256,128);
        glMatrixMode(GL_PROJECTION);
        glLoadIdentity();
        glOrtho(0,256,0,128,-1,1);
        glMatrixMode(GL_MODELVIEW);
        glLoadIdentity();
        glDisable(GL_DITHER);
        check(glGetInteger(GL_STENCIL_BITS) >= 8, "Stencil required");
        batch.begin(true);
        for (int i=0; i<sprites.length; i++) {
            int x = 16 + i%8*32, y = 16 + i/8*32;
            var h = add(batch,x,y,i%2==0 ? Color.RED : Color.BLUE);
            h.shapes.add(sprites[i],sprites[i],new Vector2f(x,y),1f);
            h.shapes.add(transparent,transparent,new Vector2f(x+8,y),1f);
            if (i%2==0) h.normals.add(normal,normal,new Vector2f(x,y),1f);
            batch.accept(h,1f);
        }
        var m = draw(batch,manager,white);
        check(m[2]==24 && m[4]==48 && m[5]==12 && m[8]==1,"multiple textures in one disjoint group");
        check(m[3]==7 && m[3]==m[7],"two chunks for mask and stencil, one each for normals, inner and outer");
        for (int i=0;i<24;i++) {
            int x = 16 + i%8*32, y = 16 + i/8*32;
            check(channel(x,y,i%2==0?0:2) > channel(x,y,i%2==0?2:0), "independent tint at tile " + i);
            check(channel(x+8,y,0)+channel(x+8,y,1)+channel(x+8,y,2)==0, "transparent region " + i);
        }
        FilmShieldBatch.releaseNormals();
        check(batch.normalFramebuffer()==0,"normal FBO released");
        batch.begin(false);
        var h = add(batch,64,64,Color.GREEN);
        for (int i=0; i<900; i++) h.shapes.add(sprites[0],sprites[0],new Vector2f(64,64),1);
        for (int i=0; i<700; i++) h.hit(0,0,4,.5f,0);
        batch.accept(h,1f);
        m = draw(batch,manager,white);
        check(m[3]==4 && m[4]==900 && m[6]==700 && m[9]==0,"instance and hit buffer spill");
        check(channel(64,64,1)>0 && channel(69,64,1)==0,"no edge glow when disabled");

        batch.begin(true);
        for (int i=0;i<257;i++) {
            var ship = add(batch,64,64,Color.GREEN);
            ship.shapes.add(sprites[0],sprites[0],new Vector2f(64,64),1);
            if (i==256) ship.normals.add(normal,normal,new Vector2f(64,64),1);
            batch.accept(ship,1);
        }
        m = draw(batch,manager,white);
        check(m[8]==257 && m[9]==1 && batch.normalFramebuffer()>0,"stencil wrap and normal recreation");
        check(channel(64,64,1)>0 && channel(74,64,1)==0,"no quad outside mask");
        check(glGetError()==0,"GL readback");
        manager.cleanup();
    }

    public static void main(String[] args) throws Exception {
        var buffer = new Pbuffer(256,128,new PixelFormat().withStencilBits(8).withAlphaBits(8),null);
        var old = Global.getSettings();
        try {
            buffer.makeCurrent();
            System.out.println(glGetString(GL_RENDERER)+" | GL "+glGetString(GL_VERSION));
            Global.setSettings((SettingsAPI)Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),
                    new Class[]{SettingsAPI.class},(o,m,a)-> {
                        if (m.getName().equals("loadText")) return Files.readString(Path.of((String)a[0]));
                        throw new AssertionError(m);
                    }));
            test();
            System.out.println("FilmShield driver checks passed: " + checks);
        } finally {
            Global.setSettings(old);
            buffer.destroy();
        }
    }
}
