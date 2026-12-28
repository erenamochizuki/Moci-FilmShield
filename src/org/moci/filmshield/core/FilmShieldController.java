package org.moci.filmshield.core;
import java.awt.Color;
import java.util.*;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.combat.listeners.*;
import com.fs.starfarer.api.loading.ProjectileSpawnType;
import com.fs.starfarer.api.util.Misc;
import org.dark.shaders.distortion.DistortionShader;
import org.dark.shaders.distortion.RippleDistortion;
import org.lazywizard.lazylib.MathUtils;
import org.lazywizard.lazylib.VectorUtils;
import org.lwjgl.util.vector.Vector2f;
import org.moci.filmshield.api.*;

/** Surface interception engine. Native control uses a small omnidirectional shield. */
public class FilmShieldController implements DamageTakenModifier, DamageListener, AdvanceableListener, ShieldVisual {
    public static final String KEY="filmshield_absorb";
    public static final Color TEXT_COLOR=new Color(255,155,255,255);
    public static final Color JITTER_COLOR=new Color(155,155,255,75);
    public static final Color JITTER_UNDER_COLOR=new Color(155,155,255,155);
    private static final org.apache.log4j.Logger LOG=Global.getLogger(FilmShieldController.class);
    public enum ParamType { ARC, SHIP, PROJ, BEAM }
    protected final ShipAPI ship;
    protected final ShieldProfile profile;
    private final String hullmodId;
    private final List<Hit> hits=new ArrayList<Hit>();
    private final Set<DamageAPI> modifiedDamage=Collections.newSetFromMap(new IdentityHashMap<DamageAPI,Boolean>());
    private final ShieldAPI originalShield;
    private final String empLevelModifierId; // immuneEMPEffects 专用的修正编号
    private boolean enabled,disposed,pendingArmorRestore,servicesStarted;
    private boolean preserveBypassedArmor;
    // 装甲快照是否新鲜：挂载时或上一帧 advance 末尾刚拍过才算。关盾的帧不拍快照，快照随即过期，
    // 重新开盾的那一帧只重拍不恢复，关盾或过载期间掉的装甲不会被补回。
    private boolean armorSnapshotCurrent;
    private float[][] armorGridCopy;
    // 吸收命中时只备份、恢复命中格周围的窗口：原版一次命中只改命中格周围 5x5（去四角）的装甲，多留一圈。
    // 原先每次吸收都整张网格复制再整张比较，主力舰几百上千格，密集弹幕和光束每帧都要做。
    private static final int ARMOR_WINDOW_RADIUS = 3;
    private int restoreX0,restoreX1,restoreY0,restoreY1; // 待恢复窗口（含两端）
    // 模块扫描节流：attachModules 每次都复制模块列表、对接不上的模块重复查船插，改为隔一段时间扫一次
    private static final float MODULE_SCAN_INTERVAL = 0.5f;
    private float moduleScanTimer;
    // 光束受击节流：光束每帧都结算一次伤害，原先每帧都新增一个受击特效（持续照射时同时存在约 48 个）
    private static final float BEAM_HIT_INTERVAL = 0.08f;
    private final Map<Object,Float> lastBeamHitTime=new IdentityHashMap<Object,Float>();
    public FilmShieldController(ShipAPI ship,ShieldProfile profile) {
        this(ship,profile,profile==null?null:profile.hullmodId);
    }
    public FilmShieldController(ShipAPI ship,ShieldProfile profile,String hullmodId) {
        if(ship==null||profile==null) throw new IllegalArgumentException("Ship and profile are required");
        this.ship=ship; this.profile=profile; this.hullmodId=hullmodId;
        this.empLevelModifierId=profile.modifierId+"_emp_level";
        originalShield=ship.getShield();
        // Compatibility constructors may be called directly. A loser or a disabled ship must never alter the native shield.
        if(FilmShield.isDisabled(ship)||(hullmodId!=null&&!FilmShield.isSelected(ship,hullmodId))) { disposed=true; return; }
        // Native control without a ShieldAPI (e.g. another hullmod removed the shield first) stays inert instead of
        // failing ship creation; shieldless designs should use EXTERNAL.
        if(profile.control==ShieldProfile.Control.NATIVE_SHIELD && originalShield==null
                && !(profile.followParent&&ship.isStationModule()&&ship.getParentStation()!=null)) {
            LOG.warn("[FILMSHIELD] Native control skipped: ship has no shield (profile="+profile.id
                    +", hull="+(ship.getHullSpec()==null?"?":ship.getHullSpec().getHullId())+"); use EXTERNAL for shieldless ships");
            disposed=true; return;
        }
        FilmShield.claim(this);
        init(ship);
    }
    private static final String UNFOLD="moci_filmshield_unfold";
    boolean fullControl() {
        return profile.control==ShieldProfile.Control.NATIVE_SHIELD && profile.overrideNativeShieldArc
                && profile.nativeShieldArc==360f;
    }
    public void init(ShipAPI ignored) {
        if(originalShield!=null) {
            if(profile.overrideNativeShieldArc) originalShield.setArc(profile.nativeShieldArc);
            if(!profile.preserveNativeShield) {
                if(fullControl()) {
                    originalShield.setRadius(ship.isFighter()?2f:10f);
                    ship.getMutableStats().getShieldUnfoldRateMult().modifyPercent(UNFOLD,1000f);
                } else originalShield.setRadius(Math.max(10f,ship.getCollisionRadius()-ship.getHullSize().ordinal()*10f));
                originalShield.setSkipRendering(true);
                originalShield.setInnerColor(new Color(0,0,0,0));
                originalShield.setRingColor(new Color(0,0,0,0));
            }
        }
        // Snapshot the armor grid once so the first combat frame already has a baseline to restore from.
        saveArmor();
        armorSnapshotCurrent=true;
    }
    public ShipAPI getShip() { return ship; }
    public ShieldProfile getProfile() { return profile; }
    public String getHullmodId() { return hullmodId; }
    /** External mode starts disabled. Ship systems/AI decide when it is enabled. */
    public void setEnabled(boolean value) { enabled=value; }
    public boolean isEnabled() { return enabled; }
    ShipAPI fluxOwner() {
        if(profile.followParent&&ship.isStationModule()&&ship.getParentStation()!=null) {
            FilmShieldController parent=FilmShield.find(ship.getParentStation());
            if(parent!=null&&parent.profile.id.equals(profile.id)&&Objects.equals(parent.hullmodId,hullmodId))
                return ship.getParentStation();
        }
        return ship;
    }
    @Override public boolean isActive() {
        if(disposed||!ship.isAlive()||ship.isHulk()||ship.isPhased()) return false;
        ShipAPI owner=fluxOwner();
        if(owner!=ship) {
            FilmShieldController parent=FilmShield.find(owner);
            return parent!=null&&parent.isActive();
        }
        if(owner.getFluxTracker().isOverloadedOrVenting()) return false;
        return profile.control==ShieldProfile.Control.NATIVE_SHIELD
                ? owner.getShield()!=null&&owner.getShield().isOn() : enabled;
    }
    @Override public boolean showStatus() { return profile.showStatus; }
    @Override public String getStatusText() { return isActive()?profile.hudActiveText:profile.hudInactiveText; }
    @Override public Color getLowColor() { return profile.lowColor; }
    @Override public Color getHighColor() { return profile.highColor; }
    @Override public float getLevel(ShipAPI ignored) { return fluxOwner().getFluxLevel(); }
    @Override public List<? extends ShieldHit> getHits() { return Collections.unmodifiableList(hits); }
    /**
     * Legacy access; prefer getHits(). 返回只读视图：外部改动受击列表会绕过 128 条上限，改动时直接抛异常。
     * @deprecated 用 {@link #getHits()}。
     */
    @Deprecated
    public List<Hit> getHitDatas() { return Collections.unmodifiableList(hits); }
    public boolean isDisposed() { return disposed; }
    public static String getKey() { return KEY; }
    protected boolean checkSurvival() { return !ship.isAlive(); }
    protected ParamType getType(Object param,DamageAPI damage) {
        if(param instanceof DamagingProjectileAPI) return ParamType.PROJ;
        if(param instanceof BeamAPI) return ParamType.BEAM;
        if(param instanceof EmpArcEntityAPI) return ParamType.ARC;
        return ParamType.SHIP;
    }
    @Override public String modifyDamageTaken(Object param,CombatEntityAPI target,DamageAPI damage,Vector2f point,boolean shieldHit) {
        if(disposed) return null;
        damage.getModifier().unmodify(profile.modifierId);
        // Finish the preceding absorbed hit before any following bypass hit can alter armor.
        finishArmorRestore();
        if(target!=ship) return null;
        HitEvent event=beginEvent(param,damage);
        if(shieldHit) {
            if(fullControl()&&isActive()) {
                float scale=profile.fluxPerDamage;
                if(damage.getType()==DamageType.FRAGMENTATION) scale*=profile.fragmentationMultiplier;
                if(scale!=1f) damage.getModifier().modifyMult(profile.modifierId,scale);
                showImpact(point,param,damage,damage.getDamage()*damage.getType().getShieldMult(),false);
                return scale==1f?null:profile.modifierId;
            }
            return null;
        }
        // EMP 按命中逐次决定：原版在监听器之后才按 getEmpDamageTakenMult 结算本次命中的 EMP（0.98a applyDamageInner），
        // 被吸收的命中免疫，放行打到船体的命中照常吃 EMP。advance 里按状态设的每帧值只作底线。
        if(!isActive()) { allowEmp(); return null; }
        if(!profile.hooks.shouldAbsorb(ship,param,damage,point)) return passHullHitThrough();
        ShipAPI owner=fluxOwner();
        ShipAPI source=param instanceof BeamAPI ? ((BeamAPI)param).getSource()
                : param instanceof DamagingProjectileAPI ? ((DamagingProjectileAPI)param).getSource() : null;
        boolean beam=param instanceof BeamAPI||damage.isDps();
        float factor=profile.fluxPerDamage;
        if(profile.control==ShieldProfile.Control.NATIVE_SHIELD) {
            if(owner.getHullSpec().getShieldSpec()==null) return passHullHitThrough();
            factor*=owner.getHullSpec().getShieldSpec().getFluxPerDamageAbsorbed();
        }
        factor*=owner.getMutableStats().getShieldAbsorptionMult().getModifiedValue()
                *owner.getMutableStats().getShieldDamageTakenMult().getModifiedValue();
        if(owner!=ship&&profile.suppressSpecLessModuleProjectiles&&param instanceof DamagingProjectileAPI
                &&shouldSuppressFluxForProjectile((DamagingProjectileAPI)param)) factor=0;
        float flux=profile.hooks.modifyFlux(ship,param,damage,computeDamageToShield(damage,source)*factor);
        if(!Float.isFinite(flux)||flux<0) return passHullHitThrough();
        // Preserve instantaneous melee beam hits: duration applies only to DPS, and they generate hard flux.
        boolean hard=damage.isForceHardFlux()||(!damage.isDps()&&!damage.isSoftFlux())||(!beam&&!damage.isSoftFlux());
        saveArmorWindow(point);
        pendingArmorRestore=true;
        FluxTrackerAPI tracker=owner.getFluxTracker();
        // 原版软幅能只要会超过上限就整笔拒收（不加幅能也不过载），而原版护盾受击时加幅能不做上限检查，
        // 超出就过载（0.98a Ship 的护盾受击分支）。被拒收时改按硬幅能再加一次：超出上限即过载，
        // 否则接近满幅时光束等软幅能命中会被吸收却不加幅能，舰船对光束无敌。
        float capacity=Math.max(0f,tracker.getMaxFlux()-tracker.getCurrFlux());
        if(!tracker.increaseFlux(flux,hard)&&!hard) tracker.increaseFlux(flux,true);
        damage.getModifier().modifyMult(profile.modifierId,0.0001f); // Engine requires a nonzero damage multiplier.
        modifiedDamage.add(damage);
        event.converted=true;
        event.flux=flux;
        event.excess=Math.max(0f,flux-capacity);
        showImpact(point,param,damage,flux,true);
        profile.hooks.onAbsorbed(ship,param,flux,hard);
        ship.getMutableStats().getEmpDamageTakenMult().modifyMult(profile.modifierId,0f);
        return profile.modifierId;
    }
    private void showImpact(Vector2f point,Object param,DamageAPI damage,float flux,boolean floating) {
        ShipAPI owner=fluxOwner();
        boolean beam=param instanceof BeamAPI||damage.isDps();
        CombatEngineAPI engine=Global.getCombatEngine();
        if(point!=null&&engine!=null) {
            if(param instanceof DamagingProjectileAPI) createHitRipple(point,owner.getVelocity(),flux,damage.getType(),
                    VectorUtils.getFacing(VectorUtils.getDirectionalVector(owner.getLocation(),point)),Math.max(1f,owner.getCollisionRadius()));
            if(param instanceof DamagingProjectileAPI||(beam&&beamHitDue(param,engine))) {
                if(hits.size()>=128) hits.remove(0);
                hits.add(createHit(point,beam?0.8f:1f,MathUtils.clamp(flux*(beam?0.5f:0.25f),10f,40f)));
            }
            if(floating) engine.addFloatingDamageText(point,flux,TEXT_COLOR,ship,damage.getStats()==null?null:damage.getStats().getEntity());
        }
    }

    // RC8 reads the result after DamageListener callbacks to choose the projectile's onHit flag.
    // Do not let a nested applyDamage borrow the outer hit's result.
    private static final class HitEvent {
        Object param;
        DamageAPI damage;
        boolean converted;
        float flux, excess;
    }
    private final ArrayList<HitEvent> events=new ArrayList<>();
    private int depth;
    private HitEvent beginEvent(Object param,DamageAPI damage) {
        if(depth==events.size()) events.add(new HitEvent());
        HitEvent event=events.get(depth++);
        event.param=param;
        event.damage=damage;
        event.converted=false;
        return event;
    }
    private void clearEvents() {
        while(depth>0) {
            HitEvent e=events.get(--depth);
            e.param=null;
            e.damage=null;
        }
    }
    @Override public void reportDamageApplied(Object source,CombatEntityAPI target,ApplyDamageResultAPI result) {
        if(target!=ship||depth==0) return;
        HitEvent e=events.get(depth-1);
        Object param=ship.getParamAboutToApplyDamage();
        if(param!=null&&param!=e.param) return;
        depth--;
        DamageAPI damage=e.damage;
        e.damage=null;
        e.param=null;
        if(!e.converted||result==null) return;
        result.setType(damage.getType());
        result.setDps(damage.isDps());
        result.setDamageToHull(0f);
        result.setTotalDamageToArmor(0f);
        result.setDamageToPrimaryArmorCell(0f);
        result.setEmpDamage(0f);
        // RC8 uses > 0 even for a fully absorbed hit at the flux cap.
        result.setDamageToShields(Math.max(0.001f,e.flux-e.excess));
        result.setOverMaxDamageToShields(e.excess);
    }

    @Override public void advance(float amount) {
        clearEvents();
        if(disposed) return;
        // 暂停自动离场清理：部署预推进时，新舰也可能带有 wasRemoved 标记。
        // if(!ship.isAlive()||ship.isHulk()||ship.wasRemoved()) { dispose(); return; }
        CombatEngineAPI engine=Global.getCombatEngine();
        if(engine==null||engine.isPaused()) return;
        if(!servicesStarted) { FilmShield.ensureCombatServices(); servicesStarted=true; }
        finishArmorRestore();
        // A hidden native shield (arc 0, which the engine floors to a 1 degree intercept cone) is still steered to the
        // stern while it is up, so it cannot swallow frontal hits before the film sees them. This applies to
        // EXTERNAL too unless the integrator opted into preserveNativeShield(), where the shield is the player's own.
        ShieldAPI nativeShield=ship.getShield();
        boolean nativeUp=nativeShield!=null&&nativeShield.isOn();
        if(nativeUp&&!profile.preserveNativeShield) nativeShield.forceFacing(Misc.normalizeAngle(ship.getFacing()+180f));
        // Only NATIVE_SHIELD films follow the native key, so only they freeze armor while it is up.
        // 跟随母舰的模块以母舰的护盾状态为准（isActive 已按母舰判断）：模块自己的原版盾开着、母舰关着时，
        // 模块的命中不被吸收，装甲也不能冻结，否则伤害按满装甲减免后打进船体、装甲永远不掉。
        boolean filmUp=fluxOwner()==ship?nativeUp:isActive();
        boolean shieldOn=filmUp&&profile.control==ShieldProfile.Control.NATIVE_SHIELD;
        // 只用新鲜的快照恢复：过期的快照是关盾前拍的，拿来恢复会把关盾或过载期间掉的装甲补回来
        if(shieldOn&&armorSnapshotCurrent&&!preserveBypassedArmor) retainArmor();
        for(DamageAPI damage:modifiedDamage) damage.getModifier().unmodify(profile.modifierId);
        modifiedDamage.clear();
        for(Iterator<Hit> it=hits.iterator();it.hasNext();) { Hit hit=it.next(); hit.advance(amount); if(hit.shouldExpire()) it.remove(); }
        moduleScanTimer-=amount;
        if(moduleScanTimer<=0f) { attachModules(); moduleScanTimer=MODULE_SCAN_INTERVAL; }
        pruneBeamHitTimes(engine);
        if(isActive()) ship.getMutableStats().getEmpDamageTakenMult().modifyMult(profile.modifierId,0f);
        else ship.getMutableStats().getEmpDamageTakenMult().unmodify(profile.modifierId);
        if(profile.showStatus&&engine.getPlayerShip()==ship) engine.maintainStatusForPlayerShip(profile.modifierId,
                "graphics/icons/hullsys/fortress_shield.png",profile.title,isActive()?profile.activeText:profile.inactiveText,!isActive());
        armorSnapshotCurrent=shieldOn||preserveBypassedArmor;
        if(armorSnapshotCurrent) saveArmor();
        preserveBypassedArmor=false;
    }
    protected Hit createHit(Vector2f point,float time,float size) { return new Hit(ship,point,time,size); }
    protected void attachModules() { FilmShield.attachModules(ship,profile); }
    public void dispose() {
        if(disposed) return;
        finishArmorRestore();
        disposed=true;
        clearEvents();
        if(fullControl()&&originalShield!=null) ship.getMutableStats().getShieldUnfoldRateMult().unmodify(UNFOLD);
        for(DamageAPI damage:modifiedDamage) damage.getModifier().unmodify(profile.modifierId);
        modifiedDamage.clear(); hits.clear(); lastBeamHitTime.clear();
        ship.getMutableStats().getEmpDamageTakenMult().unmodify(profile.modifierId);
        ship.getMutableStats().getEmpDamageTakenMult().unmodify(empLevelModifierId);
        // Detach only gives the ship back: damage modifiers, EMP modifier, hits, ownership and the listener.
        // The native shield settings written by init() are deliberately NOT written back. A ship that carries a
        // film shield keeps it for its whole life (hullmods cannot be removed from a ship in combat, and the refit
        // screen rebuilds the ShipAPI on every variant change), so a write-back only ever fires on ships that are
        // already gone - or, as in the refit preview, on a live-looking ship that was never in play. Writing the
        // original arc back there made the refit stats panel report the hull arc instead of the attached one.
        if(profile.followParent&&ship.isShipWithModules()) for(ShipAPI module:ship.getChildModulesCopy()) {
            FilmShieldController child=FilmShield.find(module);
            if(child!=null&&child!=this&&child.profile.followParent&&child.profile.id.equals(profile.id)
                    &&Objects.equals(child.hullmodId,hullmodId)) child.dispose();
        }
        FilmShield.release(this);
        ship.removeListener(this);
    }
    private String passHullHitThrough() {
        preserveBypassedArmor=profile.control==ShieldProfile.Control.NATIVE_SHIELD;
        allowEmp();
        return null;
    }
    private void allowEmp() { ship.getMutableStats().getEmpDamageTakenMult().unmodify(profile.modifierId); }
    private void finishArmorRestore() { if(pendingArmorRestore) { retainArmorWindow(); pendingArmorRestore=false; } }

    // 同一束光束隔 BEAM_HIT_INTERVAL 秒才新增一个受击特效；没有来源对象的不节流
    private boolean beamHitDue(Object param,CombatEngineAPI engine) {
        if(param==null) return true;
        float now=engine.getTotalElapsedTime(false);
        Float last=lastBeamHitTime.get(param);
        if(last!=null&&now-last<BEAM_HIT_INTERVAL) return false;
        lastBeamHitTime.put(param,now);
        return true;
    }
    private void pruneBeamHitTimes(CombatEngineAPI engine) {
        if(lastBeamHitTime.isEmpty()) return;
        float now=engine.getTotalElapsedTime(false);
        for(Iterator<Float> it=lastBeamHitTime.values().iterator();it.hasNext();) if(now-it.next()>1f) it.remove();
    }

    // 备份命中点周围的装甲窗口；命中点为空或落在网格外时退回整张网格
    private void saveArmorWindow(Vector2f point) {
        if(disposed) return;
        ArmorGridAPI armor=ship.getArmorGrid();
        if(armor==null) return;
        float[][] grid=armor.getGrid();
        int[] cell=point==null?null:armor.getCellAtLocation(point);
        if(cell==null||grid.length==0) {
            saveArmor();
            restoreX0=0; restoreX1=grid.length-1; restoreY0=0; restoreY1=Integer.MAX_VALUE;
            return;
        }
        ensureArmorCopyShape(grid);
        restoreX0=Math.max(0,cell[0]-ARMOR_WINDOW_RADIUS);
        restoreX1=Math.min(grid.length-1,cell[0]+ARMOR_WINDOW_RADIUS);
        restoreY0=Math.max(0,cell[1]-ARMOR_WINDOW_RADIUS);
        restoreY1=cell[1]+ARMOR_WINDOW_RADIUS;
        for(int x=restoreX0;x<=restoreX1;x++) {
            int y1=Math.min(grid[x].length-1,restoreY1);
            for(int y=restoreY0;y<=y1;y++) armorGridCopy[x][y]=grid[x][y];
        }
    }
    // 只恢复 saveArmorWindow 备份过的窗口：窗口外的快照可能较旧，整张恢复会把同一帧里别处的穿透伤害补回去
    private void retainArmorWindow() {
        if(disposed) return;
        ArmorGridAPI armor=ship.getArmorGrid();
        if(armor==null||armorGridCopy==null) return;
        float[][] grid=armor.getGrid();
        int x1=Math.min(restoreX1,Math.min(grid.length,armorGridCopy.length)-1);
        for(int x=restoreX0;x<=x1;x++) {
            int y1=Math.min(restoreY1,Math.min(grid[x].length,armorGridCopy[x].length)-1);
            for(int y=restoreY0;y<=y1;y++)
                if(grid[x][y]<armorGridCopy[x][y]) armor.setArmorValue(x,y,armorGridCopy[x][y]);
        }
    }
    private void ensureArmorCopyShape(float[][] grid) {
        if(armorGridCopy==null||armorGridCopy.length!=grid.length) armorGridCopy=new float[grid.length][];
        for(int x=0;x<grid.length;x++)
            if(armorGridCopy[x]==null||armorGridCopy[x].length!=grid[x].length) {
                armorGridCopy[x]=new float[grid[x].length];
                System.arraycopy(grid[x],0,armorGridCopy[x],0,grid[x].length);
            }
    }
    public void saveArmor() {
        if(disposed) return;
        ArmorGridAPI armor=ship.getArmorGrid();
        if(armor==null) return;
        float[][] grid=armor.getGrid();
        if(armorGridCopy==null||armorGridCopy.length!=grid.length) armorGridCopy=new float[grid.length][];
        for(int x=0;x<grid.length;x++) {
            if(armorGridCopy[x]==null||armorGridCopy[x].length!=grid[x].length) armorGridCopy[x]=new float[grid[x].length];
            System.arraycopy(grid[x],0,armorGridCopy[x],0,grid[x].length);
        }
    }
    public void retainArmor() {
        if(disposed) return;
        ArmorGridAPI armor=ship.getArmorGrid();
        if(armor==null||armorGridCopy==null) return;
        float[][] grid=armor.getGrid();
        for(int x=0;x<Math.min(grid.length,armorGridCopy.length);x++)
            for(int y=0;y<Math.min(grid[x].length,armorGridCopy[x].length);y++)
                if(grid[x][y]<armorGridCopy[x][y]) armor.setArmorValue(x,y,armorGridCopy[x][y]);
    }
    /**
     * 按护盾等级额外降低 EMP（等级低于 0.25 时按比例放开）。用独立的修正编号，不会被每帧的吸收免疫覆盖；
     * 拆下时一并移除。
     */
    public void immuneEMPEffects(float level) {
        if(disposed) return;
        ship.getMutableStats().getEmpDamageTakenMult().modifyMult(empLevelModifierId,level<0.25f?(0.25f-level)*4f:0f);
    }
    /**
     * 按原版护盾受击的规则换算伤害（0.98a Ship.applyDamageInner 的护盾分支）：
     * 伤害值用 getDamage()，它已含基础伤害 × 伤害上挂着的修正（攻击方伤害输出监听器、先于本监听器的承受监听器）× 倍率；
     * 体型加成（dmg_vs_frig 等）原版在监听器之后才挂上，这里自己乘，模块按母舰体型；
     * 光束（isDps）、导弹、弹丸与各伤害类型都用“护盾所受伤害”一族系数；再乘攻击方的对护盾增伤与伤害类型的护盾倍率。
     * 舰船的护盾所受伤害总系数、护盾效率在调用方的 factor 里。
     */
    private float computeDamageToShield(DamageAPI damage, ShipAPI source) {
        float base = damage.getDamage();
        // A beam may also be the source of an instantaneous melee hit.
        // Only DPS damage is multiplied by a time slice.
        if (damage.isDps()) {
            if (damage.getDamage() > 0) {
                base = damage.getDpsDuration() * damage.getDamage();
            }
        }
        base *= damage.getType().getShieldMult();
        if (base == 0) {
            return 0;
        }
        float mult = 1;
        if (source != null) {
            ShipAPI sizeTarget = ship.getParentStation() != null ? ship.getParentStation() : ship;
            switch (sizeTarget.getHullSize()) {
                case DEFAULT:
                    break;
                case FIGHTER:
                    mult *= source.getMutableStats().getDamageToFighters().getModifiedValue();
                    break;
                case FRIGATE:
                    mult *= source.getMutableStats().getDamageToFrigates().getModifiedValue();
                    break;
                case DESTROYER:
                    mult *= source.getMutableStats().getDamageToDestroyers().getModifiedValue();
                    break;
                case CRUISER:
                    mult *= source.getMutableStats().getDamageToCruisers().getModifiedValue();
                    break;
                case CAPITAL_SHIP:
                    mult *= source.getMutableStats().getDamageToCapital().getModifiedValue();
                    break;
            }
        }
        MutableShipStatsAPI stats = ship.getMutableStats();
        if (damage.isDps()) {
            mult *= stats.getBeamShieldDamageTakenMult().getModifiedValue();
        }
        if (damage.isMissile()) {
            mult *= stats.getMissileShieldDamageTakenMult().getModifiedValue();
        } else if (!damage.isDps()) {
            mult *= stats.getProjectileShieldDamageTakenMult().getModifiedValue();
        }
        switch (damage.getType()) {
            case KINETIC:
                mult *= stats.getKineticShieldDamageTakenMult().getModifiedValue();
                break;
            case HIGH_EXPLOSIVE:
                mult *= stats.getHighExplosiveShieldDamageTakenMult().getModifiedValue();
                break;
            case FRAGMENTATION:
                mult *= stats.getFragmentationShieldDamageTakenMult().getModifiedValue();
                mult *= profile.fragmentationMultiplier;
                break;
            case ENERGY:
                mult *= stats.getEnergyShieldDamageTakenMult().getModifiedValue();
                break;
            case OTHER:
                break;
        }
        if (damage.getStats() != null) {
            mult *= damage.getStats().getDamageToTargetShieldsMult().getModifiedValue();
        }
        return base * mult;
    }

    private boolean shouldSuppressFluxForProjectile(DamagingProjectileAPI projectile) {
        if (projectile == null) {
            return false;
        }
        if (projectile instanceof MissileAPI || projectile.getSpawnType() == ProjectileSpawnType.MISSILE) {
            return false;
        }
        if (projectile.getExplosionSpecIfExplosion() != null) {
            return false;
        }
        return projectile.getProjectileSpec() == null;
    }

    private void createHitRipple(Vector2f location, Vector2f velocity, float damage, DamageType type, float direction,
                                 float shieldRadius) {
        float dmg = damage;
        if (type == DamageType.FRAGMENTATION) {
            dmg *= 0.25f;
        }
        if (type == DamageType.HIGH_EXPLOSIVE) {
            dmg *= 0.5f;
        }
        if (type == DamageType.KINETIC) {
            dmg *= 2f;
        }

        if (dmg < 75f) {
            return;
        }

        float fadeTime = (float) Math.pow(dmg, 0.25) * 0.1f;
        float size = (float) Math.pow(dmg, 0.3333333) * 8f;

        float ratio = Math.min(size / shieldRadius, 1f);
        float arc = 90f - ratio * 14.54136f; // Don't question the magic number

        float start1 = direction - arc;
        if (start1 < 0f) {
            start1 += 360f;
        }
        float end1 = direction + arc;
        if (end1 >= 360f) {
            end1 -= 360f;
        }

        float start2 = direction + arc;
        if (start2 < 0f) {
            start2 += 360f;
        }
        float end2 = direction - arc;
        if (end2 >= 360f) {
            end2 -= 360f;
        }

        RippleDistortion ripple = new RippleDistortion(location, velocity);
        ripple.setSize(size);
        ripple.setIntensity(size * 0.2f);
        ripple.setFrameRate(60f / fadeTime);
        ripple.fadeInSize(fadeTime * 1.2f);
        ripple.fadeOutIntensity(fadeTime);
        ripple.setSize(size * 0.2f);
        ripple.setArc(start1, end1);
        DistortionShader.addDistortion(ripple);

        ripple = new RippleDistortion(location, velocity);
        ripple.setSize(size);
        ripple.setIntensity(size * 0.05f);
        ripple.setFrameRate(60f / fadeTime);
        ripple.fadeInSize(fadeTime * 1.2f);
        ripple.fadeOutIntensity(fadeTime);
        ripple.setSize(size * 0.2f);
        ripple.setArc(start2, end2);
        DistortionShader.addDistortion(ripple);
    }

    public static class Hit implements ShieldHit {
        private Vector2f rel;
        private float time;
        private final float size;
        private final float orgT;

        public Hit(ShipAPI ship, Vector2f location, float time, float size){
            this.rel = Vector2f.sub(location, ship.getLocation(), null);
            VectorUtils.rotate(rel, -ship.getFacing());
            this.orgT = time;
            this.time = time;
            this.size = size;
        }

        public void advance(float amount){
            time -= amount;
        }

        public boolean shouldExpire(){
            return time <= 0;
        }

        public float getSize() {
            return size;
        }

        public Vector2f getRel() {
            return new Vector2f(rel);
        }

        public float getLevel(){
            return (orgT == 0) ? 0 : time / orgT;
        }
    }

}
