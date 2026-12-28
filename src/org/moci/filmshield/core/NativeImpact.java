package org.moci.filmshield.core;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.ApplyDamageResultAPI;
import java.lang.invoke.*;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.util.vector.Vector2f;

/**
 * RC8 adapter. Only the native projectile callback owns damageTarget, didDamage, penetration,
 * missile detonation and ray truncation. Resolve all three methods BEFORE consuming a hit.
 * If the ABI changes, let normal collision + FilmShieldController handle the entire hit.
 */
final class NativeImpact {
    private static final String COMBAT="com.fs.starfarer.combat.";
    private static final Map<Class<?>,NativeImpact> adapters=new HashMap<>();
    private final MethodHandle damageAt,apply,notify;
    private final Class<?> shipType;

    private NativeImpact(Class<?> type) throws ReflectiveOperationException {
        MethodHandles.Lookup lookup=MethodHandles.publicLookup();
        Class<?> entity=Class.forName(COMBAT+"E.B");
        Class<?> damage=Class.forName(COMBAT+"E.F");
        Class<?> result=Class.forName(COMBAT+"entities.ship.G");
        shipType=Class.forName(COMBAT+"entities.Ship");
        Class<?> response=type.getSimpleName().equals("MovingRay")?void.class:Class.forName(COMBAT+"entities.F$o");
        damageAt=lookup.findVirtual(type,"getDamage",MethodType.methodType(damage,Vector2f.class,entity));
        apply=lookup.findVirtual(shipType,"applyDamage",MethodType.methodType(result,Vector2f.class,
                damage,boolean.class,float.class,Object.class));
        notify=lookup.findVirtual(type,"notifyDealtDamage",MethodType.methodType(response,Vector2f.class,result,entity));
    }

    static NativeImpact forShot(DamagingProjectileAPI shot) {
        Class<?> type=shot.getClass();
        if(!adapters.containsKey(type)) {
            NativeImpact adapter=null;
            try {
                adapter=new NativeImpact(type);
            } catch(ReflectiveOperationException | SecurityException | LinkageError e) {
                Global.getLogger(NativeImpact.class).warn("[FILMSHIELD] Native collision fallback for "+type.getName(),e);
            }
            adapters.put(type,adapter);
        }
        return adapters.get(type);
    }

    boolean hit(DamagingProjectileAPI shot,ShipAPI piece,ShipAPI owner,Vector2f point) {
        if(!shipType.isInstance(owner)||!shipType.isInstance(piece)) return false;
        Object previous=owner.getParamAboutToApplyDamage();
        try {
            DamageAPI damage=(DamageAPI)damageAt.invoke(shot,point,piece);
            if(damage==null||damage.getBaseDamage()<=0f||damage.getMultiplier()<=0f) return false;
            ApplyDamageResultAPI result;
            owner.setParamAboutToApplyDamage(shot);
            try {
                // Explicit classification also works while the 360 degree control shield is unfolding.
                result=(ApplyDamageResultAPI)apply.invoke(owner,point,damage,true,1f,shot.getSource());
            } finally {
                owner.setParamAboutToApplyDamage(previous);
            }
            if(result.getDamageToShields()<=0f) result.setDamageToShields(0.001f);
            notify.invoke(shot,point,result,piece);
            return true;
        } catch(RuntimeException | Error e) {
            throw e;
        } catch(Throwable e) {
            throw new IllegalStateException("FilmShield impact failed for "+shot.getProjectileSpecId(),e);
        }
    }
}
