package org.moci.filmshield.core;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.ShipAPI;
import org.json.JSONObject;
/** Library defaults; optional providers may further restrict effects. No defense depends on these switches. */
public final class FilmShieldSettings {
    public static boolean skipFighterEffects=true, enableFighterLimit=false, enableNormalRelief=true, enableEdgeGlow=true, enableShaders=true;
    public static boolean enableInstancing=true;
    public static int fighterLimit=150;
    private FilmShieldSettings() {}
    public static void load() throws Exception {
        JSONObject json=Global.getSettings().getMergedJSONForMod("data/config/filmshield.json","moci_filmshield");
        skipFighterEffects=json.optBoolean("skipFighterEffects",true);
        enableFighterLimit=json.optBoolean("enableFighterLimit",false);
        enableNormalRelief=json.optBoolean("enableNormalRelief",true);
        enableEdgeGlow=json.optBoolean("enableEdgeGlow",true);
        enableInstancing=json.optBoolean("enableInstancing",true);
        enableShaders=json.optBoolean("enableShaders",true);
        fighterLimit=Math.max(1,json.optInt("fighterLimit",150));
    }
    /** Read once when a battle starts rendering. JSON remains an opt-out for existing installations. */
    public static boolean useNormalRelief() {
        if (!enableShaders || !enableNormalRelief) return false;
        var settings = Global.getSettings();
        if (settings == null || settings.getModManager() == null || !settings.getModManager().isModEnabled("lunalib"))
            return true;
        return Luna.enabled();
    }

    // Resolve LunaLib only on installations that actually enable it.
    private static final class Luna {
        static boolean enabled() {
            return !Boolean.FALSE.equals(lunalib.lunaSettings.LunaSettings.getBoolean(
                    "moci_filmshield", "moci_filmshield_normalRelief"));
        }
    }
    public static boolean shouldRender(ShipAPI ship,int fighters) {
        return !ship.isFighter()||(!skipFighterEffects&&(!enableFighterLimit||fighters<=fighterLimit));
    }
}
