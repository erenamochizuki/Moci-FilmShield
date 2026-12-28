import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.loading.WeaponSlotAPI;
import java.lang.reflect.*;
import java.util.*;
import org.apache.log4j.*;
import org.apache.log4j.spi.LoggingEvent;
import org.lwjgl.util.vector.Vector2f;
import org.moci.filmshield.api.*;
import org.moci.filmshield.core.FilmShieldSettings;
import org.moci.filmshield.render.FilmShieldRenderer;

/** Render diagnostics and world-space geometry. No GL context is needed. */
public class FilmShieldRenderDiagnosticsTest {
    static int checks;
    static final List<String> lines=new ArrayList<>();
    static void check(boolean ok,String label) { checks++; if(!ok) throw new AssertionError(label+lines); }
    static long count(String text) { return lines.stream().filter(s->s.contains(text)).count(); }
    static Object delegate(Method method,Object target,Object[] args) {
        try { return method.invoke(target,args); }
        catch(ReflectiveOperationException failure) { throw new AssertionError(failure); }
    }
    static void set(Object target,String name,Object value) throws Exception {
        Field f=FilmShieldRenderer.class.getDeclaredField(name); f.setAccessible(true); f.set(target,value);
    }
    static Object call(Object target,String method,Class<?>[] types,Object... args) throws Exception {
        Method m=FilmShieldRenderer.class.getDeclaredMethod(method,types);m.setAccessible(true);return m.invoke(target,args);
    }
    static void spreadTests(FilmShieldRenderer renderer) throws Exception {
        // Nightingale-sized hull with a barrel-only built-in. The mount alone is 255 units from the center.
        var hull=new FilmShieldContractTest.Hull(true);
        var spec=FilmShieldContractTest.proxy(ShipHullSpecAPI.ShieldSpecAPI.class,(m,a)->
                m.getName().equals("getRadius") ? 197f : delegate(m,hull.hullSpec.getShieldSpec(),a));
        var hullSpec=FilmShieldContractTest.proxy(ShipHullSpecAPI.class,(m,a)->
                m.getName().equals("getShieldSpec") ? spec : delegate(m,hull.hullSpec,a));
        var barrel=FilmShieldContractTest.proxy(SpriteAPI.class,(m,a)->switch(m.getName()) {
            case "getWidth" -> 400f;
            case "getHeight" -> 20f;
            case "getCenterX" -> 200f;
            case "getCenterY" -> 10f;
            default -> FilmShieldContractTest.zero(m.getReturnType());
        });
        var slot=FilmShieldContractTest.proxy(WeaponSlotAPI.class,(m,a)->
                m.getName().equals("isBuiltIn") ? true : FilmShieldContractTest.zero(m.getReturnType()));
        var weapon=FilmShieldContractTest.proxy(WeaponAPI.class,(m,a)->switch(m.getName()) {
            case "getBarrelSpriteAPI" -> barrel;
            case "getSlot" -> slot;
            case "getLocation" -> new Vector2f(255f,0f);
            default -> FilmShieldContractTest.zero(m.getReturnType());
        });
        var ship=FilmShieldContractTest.proxy(ShipAPI.class,(m,a)->switch(m.getName()) {
            case "getAllWeapons" -> List.of(weapon);
            case "getHullSpec" -> hullSpec;
            case "getCollisionRadius" -> 96f;
            default -> delegate(m,hull.ship,a);
        });
        FilmShield.attach(ship,ShieldProfile.builder("spread").build());
        int writes=hull.appearanceWrites;
        float spread=(float)call(renderer,"getSpreadRadius",new Class<?>[]{ShipAPI.class},ship);
        check(spread>455f,"native film must reach the barrel tip, actual "+spread);
        check(hull.radius==10f && hull.arc==360f && hull.appearanceWrites==writes,
                "drawing must not enlarge or rewrite the control shield");
        Class<?>[] geometry={ShipAPI.class,float.class};
        float capped=(float)call(renderer,"computeSpreadRadius",geometry,ship,1_000_000f);
        check(Math.abs(capped-716f)<.01f,"runaway extent still capped relative to design radius");

        var external=new FilmShieldContractTest.Hull(true);
        external.radius=10f;
        FilmShield.attach(external.ship,ShieldProfile.builder("external")
                .control(ShieldProfile.Control.EXTERNAL).preserveNativeShield().nativeShieldArc(360f).build());
        check((float)call(renderer,"computeSpreadRadius",geometry,external.ship,0f)==62f,
                "external control keeps its own radius even with a small 360 degree shield");
        var custom=new FilmShieldContractTest.Hull(true);
        FilmShield.registerVisual(custom.ship,new ShieldVisual() {
            public boolean isActive() { return true; }
            public float getRadius(ShipAPI ignored) { return 25f; }
        });
        check((float)call(renderer,"computeSpreadRadius",geometry,custom.ship,0f)==80f,
                "visual-only provider keeps its custom radius");
    }
    public static void main(String[] args) throws Exception {
        CombatEngineAPI old=Global.getCombatEngine();
        boolean shaders=FilmShieldSettings.enableShaders;
        Logger logger=Logger.getLogger(FilmShieldRenderer.class); Level level=logger.getLevel();
        AppenderSkeleton capture=new AppenderSkeleton() {
            protected void append(LoggingEvent event) { lines.add(event.getRenderedMessage()); }
            public void close() {} public boolean requiresLayout() { return false; }
        };
        logger.addAppender(capture);logger.setLevel(Level.INFO);
        try {
            Map<String,Object> data=new HashMap<>();
            Global.setCombatEngine(FilmShieldContractTest.proxy(CombatEngineAPI.class,(m,a)->{
                if(m.getName().equals("getCustomData"))return data;
                return FilmShieldContractTest.zero(m.getReturnType());
            }));
            FilmShieldRenderer r=FilmShieldRenderer.getInstance();
            check(FilmShieldRenderer.getInstance()==r&&count("renderer_registered ")==1,"renderer registration logs once");
            FilmShieldContractTest.Hull hull=new FilmShieldContractTest.Hull(true);
            SpriteAPI sprite=FilmShieldContractTest.proxy(SpriteAPI.class,(m,a)->{
                if(m.getName().equals("getTextureId"))return 12;
                if(m.getName().equals("getWidth")||m.getName().equals("getHeight"))return 200f;
                return FilmShieldContractTest.zero(m.getReturnType());
            });
            ShipHullSpecAPI spec=FilmShieldContractTest.proxy(ShipHullSpecAPI.class,(m,a)->{
                if(m.getName().equals("getHullId"))return "Moci_Yamato";
                return delegate(m,hull.hullSpec,a);
            });
            ShipAPI ship=FilmShieldContractTest.proxy(ShipAPI.class,(m,a)->{
                if(m.getName().equals("getHullSpec"))return spec;
                if(m.getName().equals("getSpriteAPI"))return sprite;
                if(m.getName().equals("getId"))return "yamato-test";
                return delegate(m,hull.ship,a);
            });
            Class<?>[] renderTypes={ShipAPI.class,SpriteAPI.class,SpriteAPI.class,boolean.class};
            FilmShieldSettings.enableShaders=false;
            call(r,"reportRenderPath",renderTypes,ship,sprite,sprite,false);
            check(count("path=fixed_pipeline")==1&&count("reason=config_disabled")==1,"fallback reason is explicit");
            check(count("hull=Moci_Yamato")==1&&count("ship=yamato-test")==1,"fallback identifies ship");
            for(int i=0;i<100;i++)call(r,"reportRenderPath",renderTypes,ship,sprite,sprite,false);
            check(count("ship_render ")==1,"stable fallback does not flood log");
            FilmShieldSettings.enableShaders=true;
            set(r,"shaderInitialized",true);set(r,"shaderFailure","none");
            set(r,"lastProgramProbe",Float.MAX_VALUE); // GL probing is covered only in game.
            call(r,"reportRenderPath",renderTypes,ship,sprite,sprite,true);
            check(count("path=shader")==1,"recovery to shader logs once");
            for(int i=0;i<100;i++)call(r,"reportRenderPath",renderTypes,ship,sprite,sprite,true);
            check(count("ship_render ")==2,"stable shader path does not repeat");
            set(r,"shaderInitialized",false);set(r,"shaderFailure","required_uniform_missing");
            call(r,"reportRenderPath",renderTypes,ship,sprite,sprite,false);
            check(count("reason=required_uniform_missing")==1,"later fallback carries failure reason");
            Class<?>[] warningTypes={String.class,String.class,Exception.class};
            for(int i=0;i<100;i++)call(r,"diagnosticWarning",warningTypes,"test_error","program mismatch",null);
            check(count("test_error ")==1,"same warning logs once per renderer");
            FilmShieldRenderer second=new FilmShieldRenderer();
            call(second,"diagnosticWarning",warningTypes,"test_error","new combat",null);
            check(count("test_error ")==2,"new combat can report same warning again");
            spreadTests(r);
            System.out.println("FilmShield render diagnostic checks passed: "+checks);
        } finally {
            logger.removeAppender(capture);logger.setLevel(level);
            FilmShieldSettings.enableShaders=shaders;Global.setCombatEngine(old);
        }
    }
}
