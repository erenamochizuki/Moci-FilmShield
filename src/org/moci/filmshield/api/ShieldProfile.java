package org.moci.filmshield.api;
import java.awt.Color;
/** Immutable per-owner configuration. Reuse a profile; do not create one each frame. */
public final class ShieldProfile {
    public enum Control { NATIVE_SHIELD, EXTERNAL }
    public final String id, title, activeText, inactiveText, hudActiveText, hudInactiveText, modifierId, hullmodId;
    public final Control control;
    public final float fluxPerDamage, fragmentationMultiplier;
    /** Whether to override the native collision arc; independent of the film shield's coverage. */
    public final boolean overrideNativeShieldArc;
    public final float nativeShieldArc;
    /** EXTERNAL opt-in: leave the native geometry and rendering alone, except for an explicit arc override. */
    public final boolean preserveNativeShield;
    public final boolean followParent, showStatus, suppressSpecLessModuleProjectiles;
    public final Color lowColor, highColor;
    public final ShieldHooks hooks;
    private ShieldProfile(Builder b) {
        if (b.id == null || b.id.trim().isEmpty()) throw new IllegalArgumentException("Profile id is required");
        if (b.control == null || b.low == null || b.high == null || b.hooks == null) throw new IllegalArgumentException("Null profile option");
        if (b.preserveNativeShield && b.control != Control.EXTERNAL) throw new IllegalArgumentException("preserveNativeShield requires EXTERNAL control");
        if (!Float.isFinite(b.flux) || b.flux < 0 || !Float.isFinite(b.frag) || b.frag < 0) throw new IllegalArgumentException("Flux and fragmentation multipliers must be finite and nonnegative");
        if (!Float.isFinite(b.nativeArc) || b.nativeArc < 0f || b.nativeArc > 360f) throw new IllegalArgumentException("Native shield arc must be finite and within [0, 360]");
        id=b.id; hullmodId=b.hullmodId; control=b.control; title=b.title; activeText=b.on; inactiveText=b.off;
        hudActiveText=b.hudOn; hudInactiveText=b.hudOff; modifierId=b.modifierId;
        fluxPerDamage=b.flux; fragmentationMultiplier=b.frag; followParent=b.parent;
        preserveNativeShield=b.preserveNativeShield;
        overrideNativeShieldArc=b.overrideArc!=null ? b.overrideArc : !preserveNativeShield; nativeShieldArc=b.overrideArc==null && control==Control.NATIVE_SHIELD ? 360f : b.nativeArc;
        showStatus=b.status; suppressSpecLessModuleProjectiles=b.suppress;
        lowColor=b.low; highColor=b.high; hooks=b.hooks;
    }
    public static Builder builder(String id) { return new Builder(id); }
    public static final class Builder {
        private final String id;
        private String hullmodId;
        private Control control=Control.NATIVE_SHIELD;
        private float flux=1f, frag=1f;
        private Boolean overrideArc; // null: use the profile default; explicit arc strategies take precedence.
        private boolean preserveNativeShield;
        private float nativeArc=0f;
        private boolean parent=true, status=true, suppress=false;
        private String title="贴膜盾", on="激活", off="关闭", hudOn="FIELD: ON", hudOff="FIELD: OFF", modifierId="filmshield_absorb";
        private Color low=new Color(55,145,255), high=new Color(255,20,45);
        private ShieldHooks hooks=ShieldHooks.NONE;
        private Builder(String id) { this.id=id; }
        /** Bind legacy attach/constructor callers to an installed FilmShieldProvider hullmod. */
        public Builder hullmodId(String value) {
            if(value==null||value.trim().isEmpty()) throw new IllegalArgumentException("Empty hullmod id");
            hullmodId=value; return this;
        }
        public Builder control(Control v) { control=v; return this; }
        /** EXTERNAL only. Do not resize, hide or recolor the native shield; keep its arc unless explicitly configured. */
        public Builder preserveNativeShield() { preserveNativeShield=true; return this; }
        /** Override the native collision arc in degrees [0, 360]. Native defaults to 360 degrees. External defaults to zero.
         * Nonzero arcs can intercept hits before the film shield; native shield hits use native settlement.
         * Applies to either control mode when a ShieldAPI exists; does not change film coverage or rendering.
         */
        public Builder nativeShieldArc(float degrees) {
            if (!Float.isFinite(degrees) || degrees < 0f || degrees > 360f) throw new IllegalArgumentException("Native shield arc must be finite and within [0, 360]");
            nativeArc=degrees; overrideArc=true; return this;
        }
        /** Never write or restore the native arc, including on detach. Other native shield settings still apply. */
        public Builder preserveNativeShieldArc() { overrideArc=false; return this; }
        /** Native mode uses the hull's shield efficiency, scaled by this value. External mode uses it directly. */
        public Builder fluxPerDamage(float v) { flux=v; return this; }
        public Builder fragmentationMultiplier(float v) { frag=v; return this; }
        public Builder followParent(boolean v) { parent=v; return this; }
        public Builder showStatus(boolean v) { status=v; return this; }
        public Builder suppressSpecLessModuleProjectiles(boolean v) { suppress=v; return this; }
        public Builder colors(Color low, Color high) { this.low=low; this.high=high; return this; }
        public Builder labels(String title,String on,String off,String hudOn,String hudOff) {
            if (title==null||on==null||off==null||hudOn==null||hudOff==null) throw new IllegalArgumentException("Null label");
            this.title=title; this.on=on; this.off=off; this.hudOn=hudOn; this.hudOff=hudOff; return this;
        }
        public Builder modifierId(String value) { if(value==null||value.isEmpty()) throw new IllegalArgumentException("Empty modifier id"); modifierId=value; return this; }
        public Builder hooks(ShieldHooks v) { hooks=v; return this; }
        public ShieldProfile build() { return new ShieldProfile(this); }
    }
}
