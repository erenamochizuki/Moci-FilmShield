package org.moci.filmshield.core;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import com.fs.starfarer.api.util.Misc;
import java.util.*;
import org.lwjgl.util.vector.Vector2f;
import org.moci.filmshield.api.FilmShield;
import org.moci.filmshield.api.ShieldHooks;

/** One settings plugin per combat. No global projectile list and no plugin reordering. */
public final class FilmShieldCombat extends BaseEveryFrameCombatPlugin {
    private CombatEngineAPI engine;
    private final Map<DamagingProjectileAPI,Contact> candidates=new IdentityHashMap<>();
    private final ArrayList<Contact> contacts=new ArrayList<>();
    private final Vector2f start=new Vector2f(),end=new Vector2f(),center=new Vector2f();
    private float shieldMargin;
    private int count;
    // Optional combat-local telemetry: steps, nanoseconds, peak ns, nearby shots, native hits.
    private long[] metrics;

    private static final class Contact {
        DamagingProjectileAPI shot;
        FilmShieldController film;
        Vector2f point;
        float distance2;
    }

    @Override public void init(CombatEngineAPI engine) { this.engine=engine; }

    @Override public void advance(float amount,List<InputEventAPI> events) {
        if(engine==null||engine.isPaused()||amount<=0f) return;
        Object probe=engine.getCustomData().get("moci_filmshield_metrics");
        metrics=probe instanceof long[] stats&&stats.length>=5?stats:null;
        long t=metrics==null?0L:System.nanoTime();
        shieldMargin=0f;
        List<ShipAPI> ships=engine.getShips();
        for(int i=0;i<ships.size();i++) {
            ShipAPI piece=ships.get(i);
            ShieldAPI shield=piece.getShield();
            if(shield!=null&&shield.isOn()) {
                Vector2f at=shield.getLocation(),pos=piece.getLocation();
                shieldMargin=Math.max(shieldMargin,shield.getRadius()-piece.getCollisionRadius()
                        +Math.abs(at.x-pos.x)+Math.abs(at.y-pos.y));
            }
            FilmShieldController film=FilmShield.find(piece);
            if(film!=null&&piece.getCollisionClass()!=CollisionClass.NONE&&eligible(film)) collect(film);
        }
        // Do not call weapon scripts while a grid iterator is live. Earlier hits may overload the owner.
        for(int i=0;i<count;i++) {
            Contact hit=contacts.get(i);
            if(eligible(hit.film)&&engine.isEntityInPlay(hit.shot)&&!hit.shot.didDamage()
                    &&!hit.shot.isExpired()&&hit.shot.getCollisionClass()!=CollisionClass.NONE) deliver(hit);
            hit.shot=null;
            hit.film=null;
            hit.point=null;
        }
        if(count>0) candidates.clear();
        count=0;
        if(metrics!=null) {
            long nanos=System.nanoTime()-t;
            metrics[0]++;
            metrics[1]+=nanos;
            metrics[2]=Math.max(metrics[2],nanos);
        }
    }

    private static boolean eligible(FilmShieldController film) {
        if(!film.fullControl()||film.getProfile().hooks!=ShieldHooks.NONE||!film.isActive()) return false;
        ShieldAPI s=film.fluxOwner().getShield();
        return s!=null&&s.getArc()==360f;
    }

    private void collect(FilmShieldController film) {
        ShipAPI piece=film.getShip();
        float span=2f*(piece.getCollisionRadius()+8f);
        Iterator<Object> it=engine.getAllObjectGrid().getCheckIterator(piece.getLocation(),span,span);
        while(it.hasNext()) {
            if(!(it.next() instanceof DamagingProjectileAPI p)||p.didDamage()||p.isExpired()
                    ||!collides(p,piece)||sameShip(p.getSource(),piece)||p.getDamageAmount()<=0f) continue;
            if(p instanceof MissileAPI m&&!directMissile(m)) continue;
            List<CombatEntityAPI> damaged=p.getDamagedAlready();
            if(damaged!=null&&damaged.contains(piece)) continue;
            if(film.fluxOwner()!=piece&&film.getProfile().suppressSpecLessModuleProjectiles
                    &&!(p instanceof MissileAPI)&&p.getProjectileSpec()==null) continue;
            if(metrics!=null) metrics[3]++;
            if(!path(p)) continue;
            Vector2f point=intersection(piece,p);
            if(point==null) continue;
            float d=distance2(point,start);
            Contact hit=candidates.get(p);
            if(hit==null) {
                if(count==contacts.size()) contacts.add(new Contact());
                hit=contacts.get(count++);
                hit.shot=p;
                candidates.put(p,hit);
            } else if(d>=hit.distance2) continue;
            hit.distance2=d;
            hit.film=film;
            hit.point=point;
        }
    }

    private static boolean directMissile(MissileAPI missile) {
        if(!missile.isArmed()||missile.isFizzling()) return false;
        var spec=missile.getSpec();
        if(spec==null) return false;
        // Squall 一类直击导弹通过 onFire 给发射舰注册伤害回调，无需 onHit。
        // 保留已有命中脚本的处理，近炸、布雷和独立爆炸伤害仍交给原版。
        return spec.getOnHitEffect()!=null || (!missile.isMine() && spec.getExplosionSpec()==null
                && spec.getOnFireClassName()!=null && !spec.getOnFireClassName().isBlank());
    }

    private static boolean sameShip(ShipAPI a,ShipAPI b) {
        if(a==null) return false;
        while(a.getParentStation()!=null) a=a.getParentStation();
        while(b.getParentStation()!=null) b=b.getParentStation();
        return a==b;
    }

    private static boolean collides(DamagingProjectileAPI p,CombatEntityAPI target) {
        CollisionClass t=target.getCollisionClass();
        boolean enemy=p.getOwner()!=target.getOwner();
        return switch(p.getCollisionClass()) {
            case PROJECTILE_FF,RAY,MISSILE_FF,PROJECTILE_NO_FF,PROJECTILE_FIGHTER,
                 RAY_FIGHTER,MISSILE_NO_FF -> switch(t) {
                case SHIP -> enemy||p.getCollisionClass()==CollisionClass.PROJECTILE_FF
                        ||p.getCollisionClass()==CollisionClass.MISSILE_FF||p.getCollisionClass()==CollisionClass.RAY;
                case FIGHTER,MISSILE_FF,MISSILE_NO_FF -> enemy;
                case ASTEROID -> true;
                default -> false;
            };
            case HITS_SHIPS_ONLY_FF -> t==CollisionClass.SHIP;
            case HITS_SHIPS_ONLY_NO_FF -> enemy&&t==CollisionClass.SHIP;
            case HITS_SHIPS_AND_ASTEROIDS -> t==CollisionClass.SHIP||t==CollisionClass.ASTEROID;
            default -> false;
        };
    }

    private boolean path(DamagingProjectileAPI p) {
        ProjectileSpawnType type=p.getSpawnType();
        end.set(p.getLocation());
        if(p instanceof MissileAPI||type==ProjectileSpawnType.PLASMA) start.set(end);
        else if(type==ProjectileSpawnType.BALLISTIC_AS_BEAM||type==ProjectileSpawnType.BEAM) {
            if(p.getTailEnd()==null) return false;
            start.set(p.getTailEnd());
        } else if(type==ProjectileSpawnType.BALLISTIC) {
            BoundsAPI body=p.getExactBounds();
            if(body==null) return false;
            body.update(end,p.getFacing());
            if(body.getSegments().isEmpty()) return false;
            BoundsAPI.SegmentAPI axis=body.getSegments().get(0);
            start.set(axis.getP2());
            end.set(axis.getP1());
        } else return false; // explosions and non-contact effects
        return true;
    }

    private static float distance2(Vector2f a,Vector2f b) {
        float x=a.x-b.x,y=a.y-b.y;
        return x*x+y*y;
    }

    private static float extent(DamagingProjectileAPI p) {
        return p instanceof MissileAPI||p.getSpawnType()==ProjectileSpawnType.PLASMA?p.getCollisionRadius():0f;
    }

    private Vector2f intersection(CombatEntityAPI target,DamagingProjectileAPI p) {
        float r=target.getCollisionRadius()+extent(p);
        Vector2f pos=target.getLocation();
        if(pos.x<Math.min(start.x,end.x)-r||pos.x>Math.max(start.x,end.x)+r
                ||pos.y<Math.min(start.y,end.y)-r||pos.y>Math.max(start.y,end.y)+r) return null;
        BoundsAPI bounds=target.getExactBounds();
        if(bounds==null) return null;
        bounds.update(pos,target.getFacing());
        Vector2f nearest=null;
        float best=Float.POSITIVE_INFINITY;
        BoundsAPI body=p instanceof MissileAPI?p.getExactBounds():null;
        if(body!=null) body.update(p.getLocation(),p.getFacing());
        float radius=extent(p);
        for(BoundsAPI.SegmentAPI edge:bounds.getSegments()) {
            Vector2f a=edge.getP1(),b=edge.getP2();
            if(body!=null) {
                for(BoundsAPI.SegmentAPI side:body.getSegments()) {
                    Vector2f at=Misc.intersectSegments(a,b,side.getP1(),side.getP2());
                    if(at!=null) return at;
                }
                continue;
            }
            Vector2f at=radius>0f?Misc.closestPointOnSegmentToPoint(a,b,end):Misc.intersectSegments(a,b,start,end);
            if(at==null) continue;
            float d=distance2(start,at);
            if(d<best&&(radius<=0f||d<=radius*radius)) {
                nearest=at;
                best=d;
            }
        }
        if(nearest==null&&target instanceof ShipAPI ship) {
            if(p.getSpawnType()==ProjectileSpawnType.BALLISTIC_AS_BEAM)
                return movingRayInside(ship,p);
            if(ship.isPointInBounds(p.getLocation())
                    &&(p.getSource()==null||!p.getSource().isFighter()||p.getElapsed()*p.getMoveSpeed()>50f))
                return new Vector2f(p.getLocation());
        }
        return nearest;
    }

    // 0.98a-RC8 的 MovingRay 可从尾端向前 50 点检查船内命中，即使弹体本身短于 50。
    // 只补原版离散采样点，不能外推整段轨迹，否则会误伤掠过的薄部件。
    private Vector2f movingRayInside(ShipAPI ship,DamagingProjectileAPI p) {
        float speed=p.getMoveSpeed();
        if(p.didDamage()||p.getElapsed()<=(speed<=50f?0.5f:50f/speed)) return null;
        if(ship.isPointInBounds(end)) return new Vector2f(end);
        float len2=distance2(start,end);
        if(!(len2>0f && len2<2500f)) return null;
        Vector2f pos=ship.getLocation();
        float radius=ship.getCollisionRadius();
        float dx=end.x-start.x,dy=end.y-start.y;
        float t=Math.max(0f,Math.min(1f,((pos.x-start.x)*dx+(pos.y-start.y)*dy)/len2));
        float x=start.x+t*dx-pos.x,y=start.y+t*dy-pos.y;
        if(x*x+y*y>radius*radius) return null;
        float invLength=1f/(float)Math.sqrt(len2);
        Vector2f probe=new Vector2f(start.x+dx*invLength*50f,start.y+dy*invLength*50f);
        return ship.isPointInBounds(probe)?probe:null;
    }

    private boolean obstructed(Contact hit) {
        DamagingProjectileAPI p=hit.shot;
        if(!path(p)) return true;
        Vector2f point=hit.point;
        center.set((start.x+point.x)*0.5f,(start.y+point.y)*0.5f);
        float pad=2f*(shieldMargin+extent(p)+1f);
        Iterator<Object> it=engine.getAllObjectGrid().getCheckIterator(center,
                Math.abs(point.x-start.x)+pad,Math.abs(point.y-start.y)+pad);
        while(it.hasNext()) {
            Object obj=it.next();
            if(!(obj instanceof CombatEntityAPI other)||obj==p||obj==hit.film.getShip()
                    ||other.isExpired()||!collides(p,other)) continue;
            if(other instanceof ShipAPI ship) {
                if(ship.isPhased()||sameShip(p.getSource(),ship)) continue;
                ShieldAPI shield=ship.getShield();
                if(shield!=null&&shield.isOn()) {
                    float r=shield.getRadius()+extent(p);
                    Vector2f origin=shield.getLocation();
                    if(distance2(origin,start)<=r*r&&shield.isWithinArc(start)) return true;
                    Vector2f cross=Misc.intersectSegmentAndCircle(start,point,origin,r);
                    if(cross!=null&&shield.isWithinArc(cross)) return true;
                }
            }
            if(other.getExactBounds()==null) {
                float r=other.getCollisionRadius()+extent(p);
                if(distance2(start,other.getLocation())<=r*r||
                        Misc.intersectSegmentAndCircle(start,point,other.getLocation(),r)!=null) return true;
            } else {
                Vector2f cross=intersection(other,p);
                if(cross!=null&&distance2(start,cross)<=hit.distance2) return true;
            }
        }
        return false;
    }

    private void deliver(Contact hit) {
        DamagingProjectileAPI p=hit.shot;
        NativeImpact adapter=NativeImpact.forShot(p);
        if(adapter==null||obstructed(hit)) return;
        ShipAPI piece=hit.film.getShip(),owner=hit.film.fluxOwner();
        if(!adapter.hit(p,piece,owner,hit.point)) return;
        if(metrics!=null) metrics[4]++;
        if(p.didDamage()) {
            p.setCollisionClass(CollisionClass.NONE);
            if(p instanceof MissileAPI) engine.removeEntity(p);
        }
    }
}
