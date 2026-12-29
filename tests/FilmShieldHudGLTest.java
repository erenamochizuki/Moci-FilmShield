import com.fs.starfarer.api.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import org.moci.filmshield.api.ShieldVisual;
import org.moci.filmshield.ui.FilmShieldUI;
import org.lwjgl.opengl.*;
import org.lwjgl.BufferUtils;
import org.lwjgl.util.vector.Vector2f;
import java.nio.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import javax.imageio.ImageIO;
import java.util.function.*;
import java.lang.reflect.Proxy;
import static org.lwjgl.opengl.GL11.*;

/** Run twice with tests/check-hud.ps1. Each JVM sees only the JAR it measures. */
public final class FilmShieldHudGLTest {
    private static Path root;
    private static SpriteAPI sprite;
    private static void load(String path) throws Exception {
        var image = ImageIO.read(root.resolve(path).toFile());
        int w = image.getWidth(), h = image.getHeight();
        ByteBuffer bytes = BufferUtils.createByteBuffer(w * h * 4);
        for (int j = h - 1; j >= 0; j--) for (int i = 0; i < w; i++) {
            int argb = image.getRGB(i, j);
            bytes.put((byte)(argb >> 16)).put((byte)(argb >> 8)).put((byte)argb).put((byte)(argb >> 24));
        }
        bytes.flip();
        int texture = glGenTextures();
        glBindTexture(GL_TEXTURE_2D, texture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, bytes);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        sprite = mock(SpriteAPI.class, (n,a) -> switch(n) {
            case "getTextureId" -> texture;
            case "getWidth" -> (float)w;
            case "getHeight" -> (float)h;
            default -> throw new AssertionError(n);
        });
    }

    static final int W=768,H=350;
    static final ArrayList<ShipAPI> ships=new ArrayList<>();
    static boolean map,hud=true;
    static ShipAPI player, target;
    static float zoom=1;
    static class Status implements ShieldVisual{
        boolean active=true;
        String text;
        public String getStatusText(){return text;}
        public boolean isActive(){return active;}
        public boolean showStatus(){return true;}
    }
    static <T> T mock(Class<T> cl, BiFunction<String,Object[],Object> f){
        return cl.cast(Proxy.newProxyInstance(cl.getClassLoader(),new Class[]{cl},(o,m,a)->{
            if(m.getName().equals("equals"))return o==a[0];
            if(m.getName().equals("hashCode"))return System.identityHashCode(o);
            return f.apply(m.getName(),a);
        }));
    }
    static void add(float x,float y, int owner, float radius, float alpha,boolean on,String label){
        var pos=new Vector2f(x,y); var st=new Status();st.active=on;st.text=label;
        var d=Map.of("moci_filmshield.visual.v1",st);
        var ship=mock(ShipAPI.class,(n,a)->switch(n){
            case "isFighter","isHulk","isStationModule","isPhased" -> false;
            case "isAlive" -> true;
            case "getCustomData" -> d;
            case "getLocation" -> pos;
            case "getCollisionRadius" -> radius;
            case "getAlphaMult" -> alpha;
            case "getExtraAlphaMult","getExtraAlphaMult2" -> 1f;
            case "getShipTarget" -> target;
            case "getOwner" -> owner;
            default -> throw new AssertionError(n);
        });
        ships.add(ship);
    }
    public static void main(String[] args)throws Exception {
        root = Path.of(args[0]);
        Path dir = Path.of(args[1]);
        Files.createDirectories(dir);
        var buf = new Pbuffer(W,H,new PixelFormat().withAlphaBits(8),null);buf.makeCurrent();
        try{
            Global.setSettings(mock(SettingsAPI.class,(n,a)->{
                try{
                    return switch(n){
                    case "getCurrentState"->GameState.COMBAT;
                    case "getMouseX"->420;
                    case "getMouseY"->200;
                    case "getScreenHeight"->(float)H;
                    case "getScreenWidth"->(float)W;
                    case "openStream" -> Files.newInputStream(root.resolve((String)a[0]));
                    case "loadTexture" -> {load((String)a[0]); yield null;}
                    case "getSprite" -> sprite;
                    default -> throw new AssertionError(n);
                    };
                }catch(Exception ex){throw new AssertionError(ex);}
            }));
            var vp=mock(ViewportAPI.class,(n,a)->switch(n){
                case "convertScreenXToWorldX","convertScreenYToWorldY","convertWorldXtoScreenX","convertWorldYtoScreenY" -> a[0];
                case "getViewMult" -> zoom;
                case "isNearViewport" -> ((Vector2f)a[0]).x<1000f;
                default -> throw new AssertionError(n);
            });
            var ui=mock(CombatUIAPI.class,(n,a)->switch(n){
                case "isShowingCommandUI" -> map;
                case "isShowingDeploymentDialog" -> false;
                default -> throw new AssertionError(n);
            });
            Global.setCombatEngine(mock(CombatEngineAPI.class,(n,a)->switch(n){
                case "isUIShowingHUD" -> hud;
                case "isUIShowingDialog" -> false;
                case "getCombatUI" -> ui;
                case "getViewport" -> vp;
                case "getShips" -> ships;
                case "getPlayerShip" -> player;
                default -> throw new AssertionError(n);
            }));
            glViewport(0,0,W,H);glDisable(GL_DITHER);
            glMatrixMode(GL_PROJECTION);glLoadIdentity();glOrtho(0,W,0,H,-1,1);
            glMatrixMode(GL_MODELVIEW);glLoadIdentity();
            glClearColor(.17f,.08f,.06f,1f);
            var plugin=new FilmShieldUI();
            int samples=0;
            // Cross the batch limit with separate, overlapping and translucent labels.
            IntBuffer data=BufferUtils.createIntBuffer(W*H);
            for(int j=0;j<3;j++)for(int k=0;k<5;k++){
                zoom=new float[]{.25f,1,6}[j];map=k==3;hud=k!=4;
                ships.clear();
                for(int i=0;i<72;i++){
                    String s=switch (i % 4) {
                        case 0 -> "力场：开启";
                        case 1 -> "FIELD: ON";
                        case 2 -> "力场：关闭";
                        default -> "OFF " + (i + j*100);
                    };
                    add(10+(i%9)*(k==2?17:82),4+(i/9)*(k==2?9:33),0,i%4,(i%3+1)*.3334f,k==0 || (k==2 && i%3!=1),s);
                }
                add(420,200,1,30,1,true,"Hovered");add(355,50,1,10,1,false,"Target");
                add(633,107,1,15,1,true,"Hidden");add(1300,30,0,150,1,true,"Offscreen");
                player=ships.get(0);target=ships.get(73);
                glClear(GL_COLOR_BUFFER_BIT);
                plugin.renderInUICoords(vp);
                if(glGetError()!=0 || glGetInteger(GL_MATRIX_MODE)!=GL_MODELVIEW)throw new AssertionError("GL state");
                data.clear();glReadPixels(0,0,W,H,GL_RGBA,GL_UNSIGNED_BYTE,data);
                int[] rgba=new int[W*H];data.get(rgba);
                long nonempty=Arrays.stream(rgba).filter(v->v!=rgba[0]).count();
                if((k<3&&nonempty<100)||(k>=3&&nonempty!=0))throw new AssertionError("unexpected output "+nonempty);
                var bytes=ByteBuffer.allocate(W*H*4);bytes.asIntBuffer().put(rgba);
                Files.write(dir.resolve("hud"+(samples++)+".rgba"),bytes.array());
            }
            System.out.println("HUD captures = "+samples);
        }finally{buf.destroy();}
    }
}
