package org.moci.filmshield.render;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.io.IOException;

import org.dark.shaders.util.ShaderLib;
import org.dark.shaders.util.TextureData;
import org.dark.shaders.util.TextureData.ObjectType;
import org.dark.shaders.util.TextureData.TextureDataType;
import org.dark.shaders.util.TextureEntry;
import org.lazywizard.lazylib.VectorUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.lwjgl.opengl.ARBFramebufferObject;
import org.lwjgl.opengl.EXTFramebufferObject;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.util.vector.Vector2f;
import org.lwjgl.BufferUtils;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BaseCombatLayeredRenderingPlugin;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.combat.WeaponAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import org.apache.log4j.Logger;

import org.moci.filmshield.api.*;
import org.moci.filmshield.core.FilmShieldController;
import org.moci.filmshield.core.FilmShieldSettings;
import org.lwjgl.opengl.GLContext;

/**
 * 高性能GN护盾渲染器 - 基于着色器技术
 * 结合光环src的性能优势和GN护盾的特色效果
 */
public class FilmShieldRenderer extends BaseCombatLayeredRenderingPlugin {
    private static final Logger LOG = Global.getLogger(FilmShieldRenderer.class);
    private static final float SHADER_RETRY_INTERVAL = 1f;

    public static final String RENDER_KEY = "moci_filmshield.renderer.v1";
    private final CombatEngineAPI engine = Global.getCombatEngine();

    // 着色器系统
    private int shader = 0;
    private int[] uniform;
    private boolean shaderInitialized = false;
    private boolean normalUniformsAvailable = false;
    private FilmShieldShaderManager shaderManager;
    private float shaderRetryTimer = 0f;
    // 是否已经尝试过初始化：首帧立刻试一次，失败后才进入 SHADER_RETRY_INTERVAL 节流重试
    private boolean shaderInitAttempted = false;
    private int shaderInitAttempts;
    private String shaderFailure = "not_attempted";
    private boolean environmentReported;
    private final Set<String> diagnosticWarnings = new HashSet<String>();
    private final Map<ShipAPI, Boolean> reportedRenderPaths = new java.util.IdentityHashMap<ShipAPI, Boolean>();
    private float lastProgramProbe = -10f;

    // 着色器状态优化
    private int currentShader = -1; // 当前绑定的着色器，避免重复绑定
    private boolean shaderStateInitialized = false; // 纹理单元是否已初始化

    // 性能统计（可选）
    private static int shaderBindCount = 0; // 着色器绑定次数统计
    private static int uniformUpdateCount = 0; // uniform更新次数统计

    // GPU优化：uniform缓存系统，减少GPU-CPU通信
    private float cachedType = -999f; // uniform[2] 缓存
    private float cachedSpreadProgress = -999f; // uniform[3].x 缓存，记录扩散动画当前进度
    private float cachedSpreadRadius = -999f; // uniform[3].y 缓存，记录当前用于扩散的护盾半径
    private float cachedQuadRadius = -999f; // uniform[3].z 缓存，记录承载护盾贴图的quad半径
    private float cachedCombinedAlpha = -999f; // uniform[3].w 缓存
    private float cachedFluxLevel = -999f; // uniform[5] 缓存
    // uniform[4] (GN护盾颜色) 是固定值，不需要缓存

    // 浮点数比较的精度阈值
    private static final float UNIFORM_EPSILON = 0.0001f;

    // 模板编号轮换：每艘船用自己的编号（1..255）写模板、按编号比较，整帧只在第一艘船前清一次模板缓冲，
    // 用满 255 个编号才再清。原先每艘船都清一次整屏模板（D24S8 下往往不能快速清除）。
    private int stencilRef = 0;
    // render() 开头查一次当前帧缓冲绑定，两个离屏绘制结束后都绑回它，不再每艘船各 glGetInteger 一次
    // （glGet 会让驱动线程同步等待）。
    private int outerFramebuffer = 0;
    // 当前帧缓冲有没有模板位：没有时模板测试恒通过，贴膜会画成实心方块，整帧跳过。只在帧缓冲绑定变化时重查。
    private int stencilCheckedFramebuffer = Integer.MIN_VALUE;
    private boolean stencilAvailable = true;

    // 以下 GL 资源尺寸固定，整个游戏进程共享、第一次用到时创建、只建一次（和着色器程序一样）。
    // 原因：每场战斗新建一个渲染器实例，而引擎在战斗结束时只清空实体列表、不调用插件的 cleanup
    // （0.98a CombatEngine.destroyInstance；cleanup 只在实体过期被移除时调用，本插件 isExpired 恒为 false），
    // 放在实例上会每场战斗泄漏一套（约 2MB 显存、5 个 GL 对象）。同一时间只有一个战斗引擎，共享是安全的。
    // GPU优化：VBO系统，预计算顶点数据
    private static int shieldQuadVBO = -1; // 顶点缓冲对象ID
    private static boolean vboInitialized = false; // VBO初始化标志
    private static final int VERTICES_PER_QUAD = 4; // 每个四边形4个顶点
    private static final int FLOATS_PER_VERTEX = 4; // 每个顶点4个float (x, y, u, v)

    // 法线合成贴图（用于护盾读取舰船/武器法线高低）
    private boolean normalSettingRead;
    private boolean useNormals;

    private static final int NORMAL_PASS_TEXTURE_SIZE = 512;
    static final float NORMAL_RELIEF_STRENGTH = 3f;
    static final float HIT_NORMAL_RELIEF_STRENGTH = 5f;
    // 法线起伏的光照方向，在这里归一化好再传给着色器（原先着色器每个像素都 normalize 一次这个常量）
    private static final float NORMAL_LIGHT_RAW_X = 0.35f;
    private static final float NORMAL_LIGHT_RAW_Y = -0.75f;
    private static final float NORMAL_LIGHT_RAW_Z = 0.75f;
    private static final float NORMAL_LIGHT_INV_LEN = (float) (1.0 / Math.sqrt(
            NORMAL_LIGHT_RAW_X * NORMAL_LIGHT_RAW_X + NORMAL_LIGHT_RAW_Y * NORMAL_LIGHT_RAW_Y + NORMAL_LIGHT_RAW_Z * NORMAL_LIGHT_RAW_Z));
    static final float NORMAL_LIGHT_DIR_X = NORMAL_LIGHT_RAW_X * NORMAL_LIGHT_INV_LEN;
    static final float NORMAL_LIGHT_DIR_Y = NORMAL_LIGHT_RAW_Y * NORMAL_LIGHT_INV_LEN;
    static final float NORMAL_LIGHT_DIR_Z = NORMAL_LIGHT_RAW_Z * NORMAL_LIGHT_INV_LEN;
    private static final float INV_255 = 1f / 255f; // 颜色分量换算到 0..1
    // 进程内共享，见上方 shieldQuadVBO 处的说明
    private static int normalCompositeTexture = -1;
    private static int normalCompositeBuffer = -1;
    private static boolean normalCompositeInitialized = false;
    private static boolean normalCompositeFailed = false; // 建失败后本进程不再重试

    // 外缘发光：把船体轮廓（和模板同一套透明度阈值）画进一张贴图，着色器在轮廓边缘采样出柔光
    private static final int SILHOUETTE_TEXTURE_SIZE = 512;
    // 外侧柔光宽度（世界单位，1 倍缩放下等于像素）按碰撞半径线性换算：
    // 扎古 Moci_MS_06（34.5）为 2，抚子号 Moci_Nadesico（243.5）为 8，超出两端取端点值。
    private static final float EDGE_GLOW_MIN_WIDTH = 2f;
    private static final float EDGE_GLOW_MAX_WIDTH = 8f;
    private static final float EDGE_GLOW_MIN_RADIUS = 34.5f;
    private static final float EDGE_GLOW_MAX_RADIUS = 243.5f;
    private static final float EDGE_GLOW_WIDTH_PER_RADIUS =
            (EDGE_GLOW_MAX_WIDTH - EDGE_GLOW_MIN_WIDTH) / (EDGE_GLOW_MAX_RADIUS - EDGE_GLOW_MIN_RADIUS); // 编译期常量
    static final float EDGE_GLOW_STRENGTH = 0.8f; // 外缘发光亮度
    static final float INV_HIT_UV_SCALE = 1f / 256f; // 受击坐标传给着色器前的缩放（与着色器里的 256 对应）
    static final float EDGE_GLOW_QUAD_MARGIN = 1.25f; // 外缘发光方块比“最远点 + 发光宽度”多留的倍数
    // 进程内共享，见上方 shieldQuadVBO 处的说明
    private static int silhouetteTexture = -1;
    private static int silhouetteBuffer = -1;
    private static boolean silhouetteInitialized = false;
    private static boolean silhouetteFailed = false; // 建失败后本进程不再重试
    private boolean rimUniformAvailable = false;

    // 着色器文件路径
    private static final String SHADER_VERT_PATH = "data/shaders/filmshield.vert";
    private static final String SHADER_FRAG_PATH = "data/shaders/filmshield.frag";
    private static final String SHADER_KEY = "moci_filmshield.program";
    private static boolean registeredNormalFallbackEnabled = true;

    // GN护盾扩散效果系统
    // RC8 每次 getAllWeapons 都扫描所有部件并新建列表。只保留武器引用，不缓存姿态或可见性。
    private static final class ShieldState {
        final ShipAPI ship;
        List<WeaponAPI> weapons;
        ShipVariantAPI variant;
        ShipHullSpecAPI hullSpec;
        float weaponRefresh;
        List<ShipAPI> modules;
        float fade, progress, extent, radius, retryAt;
        boolean drewShapes, drewNormals;
        float centerX, centerY, offset;
        int step;
        ShieldState(ShipAPI ship) { this.ship = ship; }

        void updateWeapons(float amount) {
            ShipVariantAPI currentVariant = ship.getVariant();
            ShipHullSpecAPI currentHull = ship.getHullSpec();
            weaponRefresh -= amount;
            if (weapons != null && currentVariant == variant && currentHull == hullSpec && weaponRefresh > 0f) return;
            weapons = ship.getAllWeapons();
            variant = currentVariant;
            hullSpec = currentHull;
            // 兼容在同一变体上直接增删武器的接入方。普通损坏、修理和隐藏仍逐帧判断。
            weaponRefresh = .5f;
        }
    }
    private int step;
    private final Map<ShipAPI, ShieldState> states = new java.util.IdentityHashMap<>();
    private final ArrayList<ShieldState> renderableShieldShips = new ArrayList<>();
    // Registration often happens before LunaLib is ready. Do not force a load of every optional texture.
    private static final Map<String, String> normalPaths = new HashMap<>();
    private final Map<String, SpriteAPI> loadedNormals = new HashMap<>();
    private static final Set<String> registeredFallbackNormalCsvs = new HashSet<String>(); // 已注册过的备用法线CSV，避免重复解析
    private static final float SPREAD_RADIUS_REFERENCE = 120f; // 护盾半径修正的基准值，半径接近它时按基础周期播放
    private static final float INV_SPREAD_RADIUS_REFERENCE = 1f / SPREAD_RADIUS_REFERENCE; // 编译期常量
    private static final float SPREAD_RADIUS_EXPONENT = 0.45f; // 护盾半径对扩散周期的影响指数，值越大大船扩散越慢
    private static final float SPREAD_CYCLE_MIN = 6.5f; // 扩散完整往返周期的最小秒数，防止小船扩散过快
    private static final float SPREAD_CYCLE_MAX = 12.5f; // 扩散完整往返周期的最大秒数，防止大船扩散过慢
    // 轮廓模板透明度阈值：只有接近实色像素才会写入模板
    static final float STENCIL_ALPHA_THRESHOLD = 0.8f;

    // 性能优化配置（从LunaSettings读取）
    private int currentFighterCount = 0; // 当前战场舰载机数量

    // Optional combat-local counters. No timing queries or readback in normal play.
    private long[] metrics;
    private final FilmShieldRenderProbe probe = new FilmShieldRenderProbe();
    private FilmShieldBatch batch;
    private boolean unsupportedBarrel;
    private final ArrayList<ShieldState> visible = new ArrayList<>();
    private SpriteAPI surface, fog;

    public FilmShieldRenderer() {
        super();
        // No GL context during hull creation/refit. Initialize inside render only.
    }

    private void initializeShader() {
        shaderInitAttempts++;
        shaderFailure = "program_creation_failed";
        shader = 0;
        uniform = null;
        shaderInitialized = false;
        normalUniformsAvailable = false;
        rimUniformAvailable = false;
        shaderStateInitialized = false;
        currentShader = -1;

        try {
            // 着色器管理器进程内共享：引擎在战斗结束时不调用本插件的 cleanup，按场新建会每场泄漏一个着色器程序
            if (shaderManager == null) shaderManager = FilmShieldShaderManager.getShared();


            // 通过着色器管理器创建着色器
            shader = shaderManager.createShader(SHADER_VERT_PATH, SHADER_FRAG_PATH, SHADER_KEY);

            if (shader != 0 && shaderManager.isShaderValid(SHADER_KEY)) {
                GL20.glUseProgram(shader);
                uniform = new int[] {
                        GL20.glGetUniformLocation(shader, "shieldTex"),
                        GL20.glGetUniformLocation(shader, "fxTex"),
                        GL20.glGetUniformLocation(shader, "type"),
                        GL20.glGetUniformLocation(shader, "state"),
                        GL20.glGetUniformLocation(shader, "gnColor"),
                        GL20.glGetUniformLocation(shader, "fluxLevel"),
                        GL20.glGetUniformLocation(shader, "normalTex"),
                        GL20.glGetUniformLocation(shader, "normalCtrl"),
                        GL20.glGetUniformLocation(shader, "normalLightDir"),
                        GL20.glGetUniformLocation(shader, "lowColor"),
                        GL20.glGetUniformLocation(shader, "highColor"),
                        GL20.glGetUniformLocation(shader, "rimTex")
                };

                // 核心uniform必须可用；法线uniform允许在部分驱动上降级
                boolean baseUniformsValid = true;
                for (int i = 0; i <= 5; i++) {
                    if (uniform[i] == -1) {
                        baseUniformsValid = false;
                        break;
                    }
                }
                normalUniformsAvailable = uniform[6] != -1 && uniform[7] != -1 && uniform[8] != -1;
                // 外缘发光可选：取不到 rimTex 就不画，不影响护盾本体
                rimUniformAvailable = uniform[11] != -1;
                // 颜色 uniform 只降级、不否决：取不到时颜色会留在 (0,0,0) 变成黑盾，但整条着色器路径
                // 仍可用。与其让全部效果退回固定管线，不如留下一条可查的日志。
                if (uniform[9] == -1 || uniform[10] == -1) {
                    LOG.warn("[GN_SHIELD] color uniforms unavailable (lowColor=" + uniform[9]
                            + ", highColor=" + uniform[10] + "); the film renders black, check the shader build");
                }

                if (baseUniformsValid) {
                    // 纹理单元设置将在首次绑定时进行（延迟初始化优化）
                    GL20.glUseProgram(0);

                    shaderInitialized = true;

                    // 着色器预热：触发首次绑定以优化后续性能
                    warmupShader();
                    shaderRetryTimer = 0f;
                } else {
                    shaderInitialized = false;
                    normalUniformsAvailable = false;
                    shaderFailure = "required_uniform_missing";
                    diagnosticWarning("required_uniform_missing", "required uniforms unavailable; locations="
                            + java.util.Arrays.toString(uniform), null);
                }
            } else {
                shaderInitialized = false;
                normalUniformsAvailable = false;
            }


            // 输出着色器管理器统计信息
            shaderManager.printShaderStats();

        } catch (Exception e) {
            shaderInitialized = false;
            normalUniformsAvailable = false;
            LOG.error("[GN_SHIELD] initializeShader exception", e);
            shaderFailure = "init_exception:" + e.getClass().getSimpleName();
        }
    }

    private void ensureShaderInitializedFromRender(float elapsedForRetry) {
        if (!FilmShieldSettings.enableShaders) return;
        if (shaderInitialized) {
            shaderRetryTimer = 0f;
            return;
        }

        // 首帧立刻尝试一次。原先必须先累计满 SHADER_RETRY_INTERVAL 才可能初始化，
        // 于是开盾后的第一秒内一直走无着色器回退分支，表现为整船被实色色块覆盖。
        boolean firstAttempt = !shaderInitAttempted;
        if (firstAttempt) {
            shaderInitAttempted = true;
            shaderRetryTimer = 0f;
        } else {
            shaderRetryTimer += elapsedForRetry;
            if (shaderRetryTimer < SHADER_RETRY_INTERVAL) {
                return;
            }
            shaderRetryTimer = 0f;
        }

        initializeShader();

        // 一次性结果日志：便于区分「首帧就绪」与「回退若干秒后才就绪」
        if (shaderInitialized) {
            LOG.info("[GN_SHIELD] shader ready (" + (firstAttempt ? "first render frame" : "after fallback retry") + ")");
            shaderFailure = "none";
            LOG.info("[FILMSHIELD_RENDER] shader_ready " + renderIdentity() + ", program=" + shader
                    + ", attempts=" + shaderInitAttempts + ", uniforms=" + java.util.Arrays.toString(uniform)
                    + ", normalUniforms=" + normalUniformsAvailable);
        } else if (firstAttempt) {
            LOG.warn("[GN_SHIELD] shader init failed on the first render frame; retrying every " + SHADER_RETRY_INTERVAL + "s");
        }
        if (!shaderInitialized && (shaderInitAttempts <= 2 || shaderInitAttempts == 5 || shaderInitAttempts % 30 == 0))
            LOG.warn("[FILMSHIELD_RENDER] shader_retry " + renderIdentity() + ", attempt=" + shaderInitAttempts
                    + ", reason=" + shaderFailure + ", program=" + shader);
    }

    public static FilmShieldRenderer getInstance() {
        CombatEngineAPI engine=Global.getCombatEngine();
        if(engine==null) return null;
        Object existing=engine.getCustomData().get(RENDER_KEY);
        if(existing instanceof FilmShieldRenderer) return (FilmShieldRenderer)existing;
        FilmShieldRenderer renderer=new FilmShieldRenderer();
        engine.getCustomData().put(RENDER_KEY,renderer);
        engine.addLayeredRenderingPlugin(renderer);
        LOG.info("[FILMSHIELD_RENDER] renderer_registered " + renderer.renderIdentity()
                + ", class=" + renderer.getClass().getName() + ", shadersEnabled=" + FilmShieldSettings.enableShaders);
        return renderer;
    }

    @Override
    public void init(CombatEntityAPI entity) {
    }

    @Override
    public void cleanup() {
        // VBO、法线与轮廓的贴图和离屏缓冲、着色器程序都是进程内共享的，跨战斗复用，不在单个渲染器清理时删除
        renderableShieldShips.clear();
        visible.clear();
        batch = null;
        unsupportedBarrel = false;
        normalSettingRead = false;
        states.clear();
        loadedNormals.clear();
        clampReportedShips.clear();
        reportedRenderPaths.clear();
        diagnosticWarnings.clear();
        shaderInitialized=false;
        shaderInitAttempted=false;
        shaderRetryTimer=0f;
        if(engine!=null && engine.getCustomData().get(RENDER_KEY)==this) engine.getCustomData().remove(RENDER_KEY);
    }

    @Override
    public boolean isExpired() {
        return false;
    }

    @Override
    public void advance(float amount) {
        if (Global.getCombatEngine().isPaused())
            return;
        updateShieldStateCache(amount);
    }

    private static final float SHIELD_FADE_SPEED = 5f; // 0.2 s to fade in or out

    private void updateShieldStateCache(float amount) {
        currentFighterCount = 0;
        renderableShieldShips.clear();
        visible.clear();
        step++;
        float delta = amount * SHIELD_FADE_SPEED;
        for (ShipAPI ship : engine.getShips()) {
            if (ship.isFighter()) currentFighterCount++;
            if (!ship.isAlive() || ship.isHulk()) continue;
            ShieldVisual visual = FilmShield.visual(ship);
            if (visual == null) continue;
            ShieldState state = states.get(ship);
            float fade = state == null ? 0f : state.fade;
            boolean active = visual.isActive() && !ship.isPhased();
            fade = active ? Math.min(1f, fade + delta) : Math.max(0f, fade - delta);
            if (fade <= 0f) continue;
            if (state == null) {
                state = new ShieldState(ship);
                states.put(ship, state);
            }
            state.step = step;
            state.fade = fade;
            state.modules = ship.getChildModulesCopy();
            state.updateWeapons(amount);
            state.extent = getSilhouetteExtent(ship, visual.getCenter(ship), state.modules, state.weapons);
            float radius = computeSpreadRadius(ship, state.extent);
            state.radius = radius;
            state.progress += amount / getSpreadCycleTime(ship, radius);
            if (state.progress >= 1f) state.progress -= (float)Math.floor(state.progress);
            // Modules still advance their own spread and fade while drawn on the parent.
            if (!ship.isStationModule() || !hasFilmParent(ship)) renderableShieldShips.add(state);
        }
        // A dead, detached or fully faded shield must not retain the ship or its last weapon list.
        for (var it = states.values().iterator(); it.hasNext();) if (it.next().step != step) it.remove();
    }

    private float getShieldVisibility(ShipAPI ship) {
        ShieldState state = states.get(ship);
        return state == null ? 0f : visibility(state.fade);
    }

    private static float visibility(float fade) {
        return fade * fade * (3f - 2f * fade);
    }

    private boolean hasFilmParent(ShipAPI module) {
        ShipAPI parent = module.getParentStation();
        return parent != null && parent.isAlive() && !parent.isHulk() && FilmShield.visual(parent) != null;
    }

    private float getShieldSpreadLevel(ShipAPI ship) {
        ShieldState state = states.get(ship);
        return state == null ? 0f : state.progress;
    }

    private static final float SPREAD_RADIUS_PADDING = 50f; // 标准扩散半径额外增加的边距
    private static final float SPREAD_RADIUS_MULT = 1.2f; // 标准扩散半径额外的倍率
    // 按轮廓最远点算的扩散半径：波走到最远处时约在外扩段的一半，还剩约六成亮度
    private static final float SPREAD_EXTENT_MULT = 1.15f;
    private static final float SPREAD_EXTENT_PADDING = 20f;
    private static final float SPREAD_EXTENT_MAX_MULT = 2.5f; // 扩散半径最多取标准公式的倍数
    private static final float MODULE_ATTACH_SLACK = 50f; // 判断模块是否挂在母舰上时多给的余量
    private final Set<ShipAPI> clampReportedShips = new HashSet<>(); // 已记过扩散半径截断日志的船
    private static final float NORMAL_RETRY_INTERVAL = 2f;

    private float getSpreadRadius(ShipAPI ship) {
        ShieldState state = states.get(ship);
        return state == null ? computeSpreadRadius(ship, getCachedSilhouetteExtent(ship)) : state.radius;
    }

    private float getCachedSilhouetteExtent(ShipAPI ship) {
        ShieldState state = states.get(ship);
        if (state != null) return state.extent;
        ShieldVisual visual = FilmShield.visual(ship);
        Vector2f center = visual == null ? ship.getLocation() : visual.getCenter(ship);
        return getSilhouetteExtent(ship, center, ship.getChildModulesCopy(), ship.getAllWeapons());
    }

    // 全周原生盾缩小后只负责开关和碰撞。用舰体设计尺寸限定绘制范围，避免把长枪管截在控制盾附近。
    // 独立视觉、外控、保留盾角和覆写视觉半径的控制器沿用原来的半径。
    private static float visualRadius(ShipAPI ship) {
        ShieldVisual visual = FilmShield.visual(ship);
        if (visual == null) return ship.getCollisionRadius();
        float radius = visual.getRadius(ship);
        if (!(visual instanceof FilmShieldController controller)) return radius;
        ShieldProfile profile = controller.getProfile();
        if (profile.control != ShieldProfile.Control.NATIVE_SHIELD || !profile.overrideNativeShieldArc
                || profile.nativeShieldArc != 360f || ship.getShield() == null
                || radius != ship.getShield().getRadius()) return radius;
        var hull = ship.getHullSpec();
        var spec = hull == null ? null : hull.getShieldSpec();
        float design = spec == null ? 0f : spec.getRadius();
        float base = Math.max(radius, ship.getCollisionRadius());
        return Float.isFinite(design) ? Math.max(base, design) : base;
    }

    // 扩散半径取两者较大：护盾视觉半径的标准公式，
    // 以及舰体轮廓离护盾中心最远点的距离。后者把模块和全部武器（装饰、内置都在 getAllWeapons 里）算进去，
    // 让手臂、大型武器伸出去很远的机体（如夜莺 Moci_MSN_04_2）也能被波扫到、不被绘制范围裁掉。
    private float computeSpreadRadius(ShipAPI ship, float extent) {
        float radius=visualRadius(ship);
        float standard=radius*SPREAD_RADIUS_MULT+SPREAD_RADIUS_PADDING;
        float wanted=Math.max(standard,extent*SPREAD_EXTENT_MULT+SPREAD_EXTENT_PADDING);
        float limit=standard*SPREAD_EXTENT_MAX_MULT;
        if(wanted>limit) {
            // 兜底：绘制范围过大会让轮廓贴图分辨率塌掉（外缘发光铺满整船），截断并记一次日志便于查是哪艘船。
            // 每艘船只在第一次截断时拼日志字符串，之后每帧不再拼接（shipIdentity 还要遍历船插）。
            if(clampReportedShips.add(ship))
                diagnosticWarning("spread_radius_clamped:"+ship.getHullSpec().getHullId(),"spread radius "+wanted
                        +" clamped to "+limit+" (standard="+standard+", extent="+extent+"); "+shipIdentity(ship),null);
            wanted=limit;
        }
        return Math.max(1f,wanted);
    }

    // 舰体、模块、武器（底座、主体、枪管）贴图离 center 最远可能到多远（保守上界，宁大勿小）。
    // 只算模板里真正会画的部分，和 groupModulesByTexture / collectShapeWeapons 用同一套筛选。
    private static float getSilhouetteExtent(ShipAPI ship, Vector2f center, List<ShipAPI> modules, List<WeaponAPI> weapons) {
        float extent = spriteReach(ship.getSpriteAPI(), ship.getLocation(), center);
        if (modules != null) {
            for (ShipAPI module : modules) {
                if (module == null || !module.isAlive() || module.isHulk() || !isModuleAttached(ship, module)) continue;
                extent = Math.max(extent, spriteReach(module.getSpriteAPI(), module.getLocation(), center));
            }
        }
        for (WeaponAPI weapon : weapons) {
            if (!eligibleWeapon(weapon)) continue;
            SpriteAPI under = weapon.getUnderSpriteAPI(), main = weapon.getSprite(), barrel = weapon.getBarrelSpriteAPI();
            if (under == null && main == null && barrel == null) continue;
            Vector2f location = weaponRenderLocation(ship, weapon);
            if (location == null) continue;
            double distance = distanceFromCenter(location, center);
            extent = Math.max(extent, spriteReach(under, distance));
            extent = Math.max(extent, spriteReach(main, distance));
            extent = Math.max(extent, spriteReach(barrel, distance));
        }
        return extent;
    }

    // 挂在母舰上的模块离母舰不会超过两者碰撞半径之和。更远的是被脚本挪走藏起来的
    // （大和的宇宙隼模块战斗中停在约一百万单位外），不算进轮廓，否则扩散半径会被撑到一百万。
    private static boolean isModuleAttached(ShipAPI ship, ShipAPI module) {
        float maxDistance = ship.getCollisionRadius() + module.getCollisionRadius() + MODULE_ATTACH_SLACK;
        float dx = module.getLocation().x - ship.getLocation().x;
        float dy = module.getLocation().y - ship.getLocation().y;
        return dx * dx + dy * dy <= maxDistance * maxDistance;
    }

    // 贴图绕 location 处的支点旋转，任意朝向下离 center 的最远距离不超过：
    // 支点到 center 的距离 + 半对角线 + 支点偏离贴图中心的距离
    private static float spriteReach(SpriteAPI sprite, Vector2f location, Vector2f center) {
        if (sprite == null || location == null) return 0f;
        return spriteReach(sprite, distanceFromCenter(location, center));
    }

    private static double distanceFromCenter(Vector2f location, Vector2f center) {
        float dx = location.x - center.x, dy = location.y - center.y;
        return Math.sqrt(dx * dx + dy * dy);
    }

    private static float spriteReach(SpriteAPI sprite, double distance) {
        if (sprite == null) return 0f;
        float w = sprite.getWidth(), h = sprite.getHeight();
        float ox = sprite.getCenterX() - w * 0.5f, oy = sprite.getCenterY() - h * 0.5f;
        return (float) (distance + 0.5 * Math.sqrt(w * w + h * h) + Math.sqrt(ox * ox + oy * oy));
    }

    // 给不同舰体级别一个基础扩散周期，先拉开大体节奏差异。
    private float getBaseSpreadCycleTime(ShipAPI ship) {
        switch (ship.getHullSize()) {
            case FIGHTER:
                return 6.5f;
            case FRIGATE:
                return 7.25f;
            case DESTROYER:
                return 8.5f;
            case CRUISER:
                return 9.75f;
            case CAPITAL_SHIP:
                return 11.0f;
            case DEFAULT:
            default:
                return 8.5f;
        }
    }

    // 在舰体级别基础上，再按护盾半径做温和修正，避免大船看起来扩散过快。
    private float getSpreadCycleTime(ShipAPI ship, float radius) {
        float baseCycle = getBaseSpreadCycleTime(ship); // 当前舰体级别对应的基础周期
        // 大护盾适度拉长周期，缩小不同尺寸舰船在世界空间里的扩散速度差异。
        float radiusScale = (float) Math.pow(radius * INV_SPREAD_RADIUS_REFERENCE, SPREAD_RADIUS_EXPONENT); // 半径修正系数
        float cycleTime = baseCycle * radiusScale; // 修正后的完整往返周期
        return Math.max(SPREAD_CYCLE_MIN, Math.min(SPREAD_CYCLE_MAX, cycleTime));
    }

    private static final class ShieldRenderData {
        final Vector2f center; // 护盾渲染中心
        final float renderSize; // 护盾外层quad边长
        final float spreadRadius; // shader实际用于推进扩散的护盾半径
        final float silhouetteExtent; // 轮廓最远点离护盾中心的距离，外缘发光只画到这附近

        ShieldRenderData(Vector2f center, float renderSize, float spreadRadius, float silhouetteExtent) {
            this.center = center;
            this.renderSize = renderSize;
            this.spreadRadius = spreadRadius;
            this.silhouetteExtent = silhouetteExtent;
        }
    }

    private ShieldRenderData computeShieldRenderData(ShipAPI ship) {
        if (ship == null || ship.getSpriteAPI() == null) {
            return null;
        }

        if(getShieldVisibility(ship)<=0f) return null; // 开着盾或还在熄灭过程里
        float spreadRadius=getSpreadRadius(ship);
        Vector2f shieldCenter = new Vector2f(FilmShield.visual(ship).getCenter(ship));
        float dx = shieldCenter.x - ship.getLocation().x, dy = shieldCenter.y - ship.getLocation().y;
        float offsetDistance = (float)Math.sqrt(dx * dx + dy * dy);

        // 外层quad按护盾直径构建，只额外留少量边距给羽化和法线起伏。
        return new ShieldRenderData(shieldCenter, renderSize(spreadRadius, offsetDistance), spreadRadius, getCachedSilhouetteExtent(ship));
    }

    private static float renderSize(float radius, float offset) {
        return Math.max(512f, radius * 2f + offset * 2f) * 1.1f;
    }

    private Vector2f computeShieldCenterRelativeToShip(ShipAPI ship, Vector2f shieldCenter) {
        if (ship == null || shieldCenter == null) {
            return new Vector2f();
        }

        Vector2f shieldCenterRel = Vector2f.sub(shieldCenter, ship.getLocation(), null);
        VectorUtils.rotate(shieldCenterRel, -ship.getFacing());
        return shieldCenterRel;
    }

    /**
     * 智能着色器绑定，避免重复的状态切换
     */
    private void bindShaderOptimized() {
        if (!shaderInitialized)
            return;

        // 外部渲染器可能修改当前program，因此这里直接绑定本shader，
        // 避免通过glGetInteger读取GPU状态触发异步渲染管线阻塞。
        if (currentShader != shader) {
            shaderBindCount++; // 统计绑定次数
        }
        GL20.glUseProgram(shader);
        currentShader = shader;

        // 只在首次绑定时设置纹理单元
        if (!shaderStateInitialized) {
            GL20.glUniform1i(uniform[0], 0); // shieldTex -> GL_TEXTURE0
            GL20.glUniform1i(uniform[1], 1); // fxTex -> GL_TEXTURE1
            if (normalUniformsAvailable) {
                GL20.glUniform1i(uniform[6], 2); // normalTex -> GL_TEXTURE2
            }
            shaderStateInitialized = true;
        }
    }

    /**
     * 解绑着色器，恢复固定管线
     */
    private void unbindShader() {
        if (currentShader != 0) {
            GL20.glUseProgram(0);
            currentShader = 0;
        }
    }

    /**
     * 着色器预热：初始化时触发首次绑定，优化后续性能
     */
    private void warmupShader() {
        if (!shaderInitialized)
            return;

        // 触发首次绑定，初始化纹理单元
        bindShaderOptimized();

        // 设置一些默认uniform值，让GPU预热着色器
        if (shaderStateInitialized) {
            GL20.glUniform1f(uniform[2], 0.0f); // type
            GL20.glUniform4f(uniform[3], 0.0f, 256.0f, 256.0f, 1.0f); // state
            GL20.glUniform3f(uniform[4], 0.2f, 0.4f, 1.0f); // gnColor
            GL20.glUniform1f(uniform[5], 0.0f); // fluxLevel
            if (normalUniformsAvailable) {
                GL20.glUniform4f(uniform[7], 0.0f, NORMAL_RELIEF_STRENGTH, 0.0f, 0.0f); // normalCtrl
                GL20.glUniform3f(uniform[8], NORMAL_LIGHT_DIR_X, NORMAL_LIGHT_DIR_Y, NORMAL_LIGHT_DIR_Z); // normalLightDir
            }
        }

        // 解绑
        unbindShader();
    }

    private float calculateTotalShipSize(ShipAPI ship) {
        // 计算包含模块的总尺寸
        float maxSize = Math.max(ship.getSpriteAPI().getHeight(), ship.getSpriteAPI().getWidth());

        List<ShipAPI> modules = ship.getChildModulesCopy();
        if (modules != null) {
            for (ShipAPI module : modules) {
                if (module != null && module.isAlive() && !module.isHulk() && module.getSpriteAPI() != null
                        && isModuleAttached(ship, module)) {
                    float moduleSize = Math.max(module.getSpriteAPI().getHeight(), module.getSpriteAPI().getWidth());
                    float dx = module.getLocation().x - ship.getLocation().x;
                    float dy = module.getLocation().y - ship.getLocation().y;
                    float distance = (float)Math.sqrt(dx * dx + dy * dy);
                    maxSize = Math.max(maxSize, (distance + moduleSize) * 1.2f);
                }
            }
        }

        return maxSize;
    }

    private static boolean eligibleWeapon(WeaponAPI weapon) {
        var slot = weapon.getSlot();
        return slot != null && !slot.isHidden() && (slot.isBuiltIn() || slot.isDecorative()) && !weapon.isDisabled();
    }

    private static boolean shouldRenderWeapon(WeaponAPI weapon) {
        return eligibleWeapon(weapon) && (weapon.getSprite() != null || weapon.getBarrelSpriteAPI() != null
                || weapon.getUnderSpriteAPI() != null);
    }

    /** 模板和轮廓贴图要画外形的武器，两边共用同一份名单，保证判断一致。 */
    private static ArrayList<WeaponAPI> collectShapeWeapons(ShipAPI ship) {
        ArrayList<WeaponAPI> weapons = new ArrayList<WeaponAPI>();
        for (WeaponAPI weapon : ship.getAllWeapons()) {
            if (shouldRenderWeapon(weapon)) {
                weapons.add(weapon);
            }
        }
        return weapons;
    }

    // 武器的绘制位置：装饰性光束武器按原版加上渲染偏移（大和船体外观 DECO_6 就是这种）
    private static Vector2f weaponRenderLocation(ShipAPI ship, WeaponAPI weapon) {
        if (!weapon.isDecorative() || !weapon.isBeam()) return weapon.getLocation();
        Vector2f offset = weapon.getRenderOffsetForDecorativeBeamWeaponsOnly();
        if (offset != null) {
            Vector2f rotated = VectorUtils.rotate(offset, ship.getFacing(), new Vector2f());
            return Vector2f.add(weapon.getLocation(), rotated, rotated);
        }
        return weapon.getLocation();
    }

    /**
     * 画一件武器的完整外形：底座、枪管、主体（和原版一样，枪管用 renderBarrel 处理后坐与多管）。
     * 透明度倍率临时设为 1、画完还原，原因见 renderSilhouetteSprite。
     */
    private void renderWeaponShape(ShipAPI ship, WeaponAPI weapon) {
        Vector2f location = weaponRenderLocation(ship, weapon);
        SpriteAPI under = weapon.getUnderSpriteAPI();
        if (under != null) {
            renderSilhouetteSprite(under, location);
        }
        SpriteAPI barrel = weapon.getBarrelSpriteAPI();
        if (barrel != null) {
            float alphaMult = barrel.getAlphaMult();
            weapon.renderBarrel(barrel, location, 1f);
            barrel.setAlphaMult(alphaMult);
        }
        SpriteAPI main = weapon.getSprite();
        if (main != null) {
            renderSilhouetteSprite(main, location);
        }
        if (metrics != null) metrics[3] += validSprite(under) + validSprite(barrel) + validSprite(main);
    }

    // Empty hardpoint placeholders have a SpriteAPI but no GL texture. Count valid submissions only.
    private static int validSprite(SpriteAPI sprite) {
        return sprite != null && sprite.getTextureId() > 0 && sprite.getWidth() != 0 && sprite.getHeight() != 0 ? 1 : 0;
    }

    /**
     * GPU优化：按纹理ID分组模块，减少纹理绑定次数
     * 注意：保持Java7兼容性，不使用diamond运算符
     */
    private Map<Integer, ArrayList<ShipAPI>> groupModulesByTexture(ShipAPI ship) {
        Map<Integer, ArrayList<ShipAPI>> modulesByTexture = new HashMap<Integer, ArrayList<ShipAPI>>();

        List<ShipAPI> modules = ship.getChildModulesCopy();
        if (modules != null) {
            for (ShipAPI module : modules) {
                if (module != null && module.getSpriteAPI() != null && module.isAlive() && !module.isHulk() && isModuleAttached(ship, module)) {
                    int textureId = module.getSpriteAPI().getTextureId();

                    ArrayList<ShipAPI> moduleList = modulesByTexture.get(textureId);
                    if (moduleList == null) {
                        moduleList = new ArrayList<ShipAPI>();
                        modulesByTexture.put(textureId, moduleList);
                    }
                    moduleList.add(module);
                }
            }
        }

        return modulesByTexture;
    }

    /**
     * GPU优化：智能uniform设置，只在值真正改变时才发送到GPU
     */
    private void setUniform1fCached(int location, float value, float cachedValue) {
        if (Math.abs(value - cachedValue) > UNIFORM_EPSILON) {
            GL20.glUniform1f(location, value);
            uniformUpdateCount++; // 统计uniform更新次数
            // 注意：调用方需要自己更新缓存值
        }
    }

    private void setUniform4fCached(int location, float x, float y, float z, float w,
            float cachedX, float cachedY, float cachedZ, float cachedW) {
        if (Math.abs(x - cachedX) > UNIFORM_EPSILON ||
                Math.abs(y - cachedY) > UNIFORM_EPSILON ||
                Math.abs(z - cachedZ) > UNIFORM_EPSILON ||
                Math.abs(w - cachedW) > UNIFORM_EPSILON) {
            GL20.glUniform4f(location, x, y, z, w);
            uniformUpdateCount++; // 统计uniform更新次数
            // 注意：调用方需要自己更新缓存值
        }
    }

    /**
     * GPU优化：初始化VBO，创建标准化的护盾四边形
     */
    private void initShieldQuadVBO() {
        if (vboInitialized)
            return;
        // 没有 OpenGL 1.5 时没有 VBO，调用方退回立即模式绘制（原先靠 catch 吞掉异常）
        if (!GLContext.getCapabilities().OpenGL15) {
            diagnosticWarning("vbo_unsupported", "OpenGL 1.5 unavailable; shield quad uses immediate mode", null);
            return;
        }

        // 创建标准化的四边形顶点数据 (位置 + 纹理坐标)
        // 格式：每个顶点 = (x, y, u, v)
        float[] quadVertices = {
                // 左下角
                -0.5f, -0.5f, 0.0f, 0.0f,
                // 左上角
                -0.5f, 0.5f, 0.0f, 1.0f,
                // 右上角
                0.5f, 0.5f, 1.0f, 1.0f,
                // 右下角
                0.5f, -0.5f, 1.0f, 0.0f
        };

        // 创建FloatBuffer
        FloatBuffer vertexBuffer = BufferUtils.createFloatBuffer(quadVertices.length);
        vertexBuffer.put(quadVertices);
        vertexBuffer.flip();

        // 生成并绑定VBO
        shieldQuadVBO = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, shieldQuadVBO);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, vertexBuffer, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0); // 解绑

        vboInitialized = true;
    }

    /**
     * GPU优化：使用VBO渲染护盾四边形
     */
    private void renderShieldQuadVBO(float scaleX, float scaleY) {
        if (!vboInitialized) {
            initShieldQuadVBO();
            if (!vboInitialized)
                return; // 初始化失败，回退到立即模式
        }

        // 绑定VBO
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, shieldQuadVBO);

        // 启用顶点数组
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glEnableClientState(GL11.GL_TEXTURE_COORD_ARRAY);

        // 设置顶点指针 (stride = 4 floats per vertex)
        GL11.glVertexPointer(2, GL11.GL_FLOAT, FLOATS_PER_VERTEX * 4, 0); // 位置 (x, y)
        GL11.glTexCoordPointer(2, GL11.GL_FLOAT, FLOATS_PER_VERTEX * 4, 2 * 4); // 纹理坐标 (u, v)

        // 应用缩放
        GL11.glScalef(scaleX, scaleY, 1.0f);

        // 绘制四边形 (4个顶点)
        GL11.glDrawArrays(GL11.GL_QUADS, 0, VERTICES_PER_QUAD);

        // 禁用顶点数组
        GL11.glDisableClientState(GL11.GL_TEXTURE_COORD_ARRAY);
        GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);

        // 解绑VBO
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
    }

    private static void releaseNormalBuffer() {
        if (!normalCompositeInitialized) return;
        if (ShaderLib.useBufferCore()) GL30.glDeleteFramebuffers(normalCompositeBuffer);
        else if (ShaderLib.useBufferARB()) ARBFramebufferObject.glDeleteFramebuffers(normalCompositeBuffer);
        else EXTFramebufferObject.glDeleteFramebuffersEXT(normalCompositeBuffer);
        GL11.glDeleteTextures(normalCompositeTexture);
        normalCompositeInitialized = false;
        normalCompositeBuffer = normalCompositeTexture = -1;
    }

    private void initializeNormalCompositeBuffer() {
        if (normalCompositeInitialized || normalCompositeFailed || !ShaderLib.areBuffersAllowed()) {
            return;
        }
        normalCompositeTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, normalCompositeTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGB8, NORMAL_PASS_TEXTURE_SIZE, NORMAL_PASS_TEXTURE_SIZE, 0,
                GL11.GL_RGB, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);

        if (ShaderLib.useBufferCore()) {
            normalCompositeBuffer = ShaderLib.makeFramebuffer(GL30.GL_COLOR_ATTACHMENT0, normalCompositeTexture,
                    NORMAL_PASS_TEXTURE_SIZE, NORMAL_PASS_TEXTURE_SIZE, 0);
        } else if (ShaderLib.useBufferARB()) {
            normalCompositeBuffer = ShaderLib.makeFramebuffer(ARBFramebufferObject.GL_COLOR_ATTACHMENT0,
                    normalCompositeTexture, NORMAL_PASS_TEXTURE_SIZE, NORMAL_PASS_TEXTURE_SIZE, 0);
        } else {
            normalCompositeBuffer = ShaderLib.makeFramebuffer(EXTFramebufferObject.GL_COLOR_ATTACHMENT0_EXT,
                    normalCompositeTexture, NORMAL_PASS_TEXTURE_SIZE, NORMAL_PASS_TEXTURE_SIZE, 0);
        }

        normalCompositeInitialized = normalCompositeBuffer > 0;
        if (!normalCompositeInitialized) {
            // 建不出离屏缓冲时只是不画法线起伏，并且本进程不再重试（原先每帧每艘船都重建一次）
            normalCompositeFailed = true;
            diagnosticWarning("normal_fbo_failed", "normal framebuffer creation failed; buffer=" + normalCompositeBuffer
                    + "; normal relief disabled", null);
            GL11.glDeleteTextures(normalCompositeTexture);
            normalCompositeTexture = -1;
            normalCompositeBuffer = -1;
        }
    }

    private void initializeSilhouetteBuffer() {
        if (silhouetteInitialized || silhouetteFailed || !ShaderLib.areBuffersAllowed()) {
            return;
        }
        silhouetteTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, silhouetteTexture);
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA8, SILHOUETTE_TEXTURE_SIZE, SILHOUETTE_TEXTURE_SIZE, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, (ByteBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_CLAMP);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_CLAMP);

        if (ShaderLib.useBufferCore()) {
            silhouetteBuffer = ShaderLib.makeFramebuffer(GL30.GL_COLOR_ATTACHMENT0, silhouetteTexture,
                    SILHOUETTE_TEXTURE_SIZE, SILHOUETTE_TEXTURE_SIZE, 0);
        } else if (ShaderLib.useBufferARB()) {
            silhouetteBuffer = ShaderLib.makeFramebuffer(ARBFramebufferObject.GL_COLOR_ATTACHMENT0,
                    silhouetteTexture, SILHOUETTE_TEXTURE_SIZE, SILHOUETTE_TEXTURE_SIZE, 0);
        } else {
            silhouetteBuffer = ShaderLib.makeFramebuffer(EXTFramebufferObject.GL_COLOR_ATTACHMENT0_EXT,
                    silhouetteTexture, SILHOUETTE_TEXTURE_SIZE, SILHOUETTE_TEXTURE_SIZE, 0);
        }

        silhouetteInitialized = silhouetteBuffer > 0;
        if (!silhouetteInitialized) {
            silhouetteFailed = true;
            // 建不出离屏缓冲时只是不画外缘发光，护盾本体照常
            diagnosticWarning("silhouette_fbo_failed", "silhouette framebuffer creation failed; buffer="
                    + silhouetteBuffer + "; edge glow disabled", null);
            GL11.glDeleteTextures(silhouetteTexture);
            silhouetteTexture = -1;
            silhouetteBuffer = -1;
        }
    }

    /**
     * 把舰船、模块和武器的轮廓画进 silhouetteTexture，映射和法线合成贴图相同（贴图 UV 等于护盾四边形的 fragUV）。
     * 透明度阈值和模板缓冲一致，所以贴图里的轮廓就是护盾能画的范围。
     */
    private boolean renderSilhouetteTexture(ShipAPI ship, Vector2f shieldCenter, float shieldSize,
            Map<Integer, ArrayList<ShipAPI>> modulesByTexture, ArrayList<WeaponAPI> shapeWeapons) {
        if (!ShaderLib.areBuffersAllowed() || ship.getSpriteAPI() == null || shieldSize <= 0f) {
            return false;
        }

        int previousFramebuffer = outerFramebuffer; // render() 开头查过一次
        if (!silhouetteInitialized) {
            initializeSilhouetteBuffer(); // 建缓冲时会绑定新缓冲，建完绑回去
            bindFramebuffer(previousFramebuffer);
        }
        if (!silhouetteInitialized) {
            return false;
        }

        GL20.glUseProgram(0);
        currentShader = 0;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            bindFramebuffer(silhouetteBuffer);
            GL11.glViewport(0, 0, SILHOUETTE_TEXTURE_SIZE, SILHOUETTE_TEXTURE_SIZE);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_SCISSOR_TEST); // 外部开着裁剪时 512 贴图只会被部分清除
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glEnable(GL11.GL_ALPHA_TEST);
            GL11.glAlphaFunc(GL11.GL_GREATER, STENCIL_ALPHA_THRESHOLD);
            GL11.glColorMask(true, true, true, true);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glClearColor(0f, 0f, 0f, 0f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glLoadIdentity();
            GL11.glOrtho(0, SILHOUETTE_TEXTURE_SIZE, 0, SILHOUETTE_TEXTURE_SIZE, -1, 1);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            GL11.glTranslatef(SILHOUETTE_TEXTURE_SIZE * 0.5f, SILHOUETTE_TEXTURE_SIZE * 0.5f, 0.0f);
            float scale = SILHOUETTE_TEXTURE_SIZE / shieldSize;
            GL11.glScalef(scale, scale, 1.0f);
            GL11.glRotatef(-ship.getFacing(), 0.0f, 0.0f, 1.0f);
            GL11.glTranslatef(-shieldCenter.x, -shieldCenter.y, 0.0f);

            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            SpriteAPI ss = ship.getSpriteAPI();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, ss.getTextureId());
            renderSilhouetteSprite(ss, ship.getLocation());
            for (Map.Entry<Integer, ArrayList<ShipAPI>> entry : modulesByTexture.entrySet()) {
                GL11.glBindTexture(GL11.GL_TEXTURE_2D, entry.getKey());
                for (ShipAPI module : entry.getValue()) {
                    renderSilhouetteSprite(module.getSpriteAPI(), module.getLocation());
                }
            }
            for (WeaponAPI weapon : shapeWeapons) {
                renderWeaponShape(ship, weapon);
            }
            if (metrics != null) {
                metrics[3]++;
                for (var modules : modulesByTexture.values()) metrics[3] += modules.size();
            }
        } finally {
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            bindFramebuffer(previousFramebuffer);
            GL11.glPopAttrib();
        }
        return true;
    }

    /**
     * 轮廓贴图里按贴图本身的透明度画，不乘贴图当前的透明度倍率，和模板那一步（着色器 type 3 只看贴图透明度）判断一致。
     * 原因：原版“选中武器闪光”（0.98a 混淆类 combat.entities.ship.A.OoOO 的闪光绘制）会把武器贴图的透明度倍率
     * 设成 本来透明度 × 闪光亮度 × 0.5 后不改回，贴膜盾在舰船之后绘制时读到的是这个值。若照用，闪光期间武器会被
     * 轮廓贴图漏掉、却仍在模板里，内侧细线就会把整件武器铺满（实机录屏：选中武器时整块平涂成淡蓝/粉紫）。
     * 画完还原倍率，不改变原版留下的状态。
     */
    private static void renderSilhouetteSprite(SpriteAPI sprite, Vector2f location) {
        float alphaMult = sprite.getAlphaMult();
        sprite.setAlphaMult(1f);
        sprite.renderAtCenter(location.x, location.y);
        sprite.setAlphaMult(alphaMult);
    }

    /**
     * 外缘发光：船体内侧一道贴边的细线（模板 = 1），船体外侧一圈柔光（模板 != 1）。
     * 调用时模板缓冲里仍是本舰的轮廓，着色器已绑定，颜色与幅能 uniform 已由扩散波设置。
     */
    private void renderEdgeGlow(ShipAPI ship, ShieldRenderData shieldData, float spreadLevel, float combinedShieldAlpha,
            int stencilRef) {
        bindShaderOptimized();
        GL13.glActiveTexture(GL13.GL_TEXTURE3);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, silhouetteTexture);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL20.glUniform1i(uniform[11], 3);
        if (normalUniformsAvailable) {
            GL20.glUniform4f(uniform[7], 0.0f, 0.0f, 0.0f, 0.0f); // 发光不叠法线起伏
        }
        float renderSize = shieldData.renderSize;
        GL20.glUniform4f(uniform[3], spreadLevel, shieldData.spreadRadius, renderSize * 0.5f, combinedShieldAlpha);
        float glowWidth = getEdgeGlowWidth(ship);
        GL20.glUniform3f(uniform[4], 1f / renderSize, glowWidth, EDGE_GLOW_STRENGTH);
        // 只画轮廓最远点 + 发光宽度那么大的方块：外侧柔光每个像素要采样 16 次，原先铺满整个护盾四边形
        // （最小 563 见方），绝大部分像素离船体很远、算完输出 0。贴图坐标按同一映射截取，发光位置不变。
        float glowHalf = Math.min(renderSize * 0.5f, shieldData.silhouetteExtent + glowWidth * EDGE_GLOW_QUAD_MARGIN + 4f);

        GL11.glPushMatrix();
        GL11.glTranslatef(shieldData.center.x, shieldData.center.y, 0.0f);
        GL11.glRotatef(ship.getFacing(), 0.0f, 0.0f, 1.0f);
        GL11.glEnable(GL11.GL_BLEND);
        applyShieldBlend();
        GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);

        GL11.glStencilFunc(GL11.GL_EQUAL, stencilRef, 255);
        GL20.glUniform1f(uniform[2], 4.0f);
        drawCenteredSubQuad(glowHalf, renderSize);

        GL11.glStencilFunc(GL11.GL_NOTEQUAL, stencilRef, 255);
        GL20.glUniform1f(uniform[2], 5.0f);
        drawCenteredSubQuad(glowHalf, renderSize);
        GL11.glPopMatrix();

        // 直接改了 type / state / gnColor，作废缓存
        cachedType = cachedSpreadProgress = cachedSpreadRadius = cachedQuadRadius = cachedCombinedAlpha = -999f;
    }

    /** 外侧柔光宽度：按碰撞半径在扎古（2）和抚子号（8）之间线性换算，两端截断。 */
    static float getEdgeGlowWidth(ShipAPI ship) {
        float width = EDGE_GLOW_MIN_WIDTH + (ship.getCollisionRadius() - EDGE_GLOW_MIN_RADIUS) * EDGE_GLOW_WIDTH_PER_RADIUS;
        return Math.max(EDGE_GLOW_MIN_WIDTH, Math.min(EDGE_GLOW_MAX_WIDTH, width));
    }

    /**
     * 以护盾中心为原点、半边长 half 的方块，贴图坐标取护盾四边形（边长 renderSize）里对应的那一块，
     * 与 renderShieldQuadVBO 的映射一致（x 对 u、y 对 v，左下角为 0）。
     */
    private static void drawCenteredSubQuad(float half, float renderSize) {
        float uvHalf = half / renderSize;
        float u0 = 0.5f - uvHalf, u1 = 0.5f + uvHalf;
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(u0, u0);
        GL11.glVertex2f(-half, -half);
        GL11.glTexCoord2f(u0, u1);
        GL11.glVertex2f(-half, half);
        GL11.glTexCoord2f(u1, u1);
        GL11.glVertex2f(half, half);
        GL11.glTexCoord2f(u1, u0);
        GL11.glVertex2f(half, -half);
        GL11.glEnd();
    }

    private void bindFramebuffer(int framebuffer) {
        if (ShaderLib.useBufferCore()) {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        } else if (ShaderLib.useBufferARB()) {
            ARBFramebufferObject.glBindFramebuffer(ARBFramebufferObject.GL_FRAMEBUFFER, framebuffer);
        } else {
            EXTFramebufferObject.glBindFramebufferEXT(EXTFramebufferObject.GL_FRAMEBUFFER_EXT, framebuffer);
        }
    }

    private void unbindFramebuffer() {
        bindFramebuffer(0);
    }

    private float getShipCombinedAlpha(ShipAPI ship) {
        return ship.getAlphaMult() * ship.getExtraAlphaMult() * ship.getExtraAlphaMult2();
    }

    private void renderMatchedNormalSprite(SpriteAPI normalSprite, SpriteAPI originalSprite, Vector2f location, float alpha) {
        if (normalSprite == null || originalSprite == null || location == null) {
            return;
        }

        normalSprite.setAngle(originalSprite.getAngle());
        normalSprite.setSize(originalSprite.getWidth(), originalSprite.getHeight());
        normalSprite.setCenter(originalSprite.getCenterX(), originalSprite.getCenterY());
        normalSprite.setAlphaMult(alpha);
        normalSprite.renderAtCenter(location.x, location.y);
        if (metrics != null) { metrics[3]++; metrics[5]++; }
    }

    public static boolean isRegisteredNormalFallbackEnabled() {
        return registeredNormalFallbackEnabled;
    }

    public static void setRegisteredNormalFallbackEnabled(boolean enabled) {
        registeredNormalFallbackEnabled = enabled;
    }

    /**
     * Optional explicit fallback registry for mods that want GN shield relief without relying on
     * GraphicsLib's global normal-map table. The CSV format matches GraphicsLib texture data CSVs,
     * but only rows with map=normal are consumed here.
     */
    public static void registerNormalTextureDataCSV(String localPath) {
        if (localPath == null || localPath.isEmpty()) {
            return;
        }
        registeredNormalFallbackEnabled = true;
        if (!registeredFallbackNormalCsvs.add(localPath)) {
            return;
        }

        try {
            JSONArray textureData = Global.getSettings().loadCSV(localPath);
            for (int i = 0; i < textureData.length(); i++) {
                try {
                    JSONObject entry = textureData.getJSONObject(i);
                    if (entry.optString("id").isEmpty() ||
                            entry.optString("type").isEmpty() ||
                            entry.optString("map").isEmpty() ||
                            entry.optString("path").isEmpty()) {
                        continue;
                    }
                    if (!"normal".equals(entry.optString("map"))) {
                        continue;
                    }

                    ObjectType objectType;
                    switch (entry.optString("type")) {
                        case "ship":
                            objectType = ObjectType.SHIP;
                            break;
                        case "turret":
                            objectType = ObjectType.TURRET;
                            break;
                        case "turretbarrel":
                            objectType = ObjectType.TURRET_BARREL;
                            break;
                        case "turretunder":
                            objectType = ObjectType.TURRET_UNDER;
                            break;
                        case "hardpoint":
                            objectType = ObjectType.HARDPOINT;
                            break;
                        case "hardpointbarrel":
                            objectType = ObjectType.HARDPOINT_BARREL;
                            break;
                        case "hardpointunder":
                            objectType = ObjectType.HARDPOINT_UNDER;
                            break;
                        default:
                            continue;
                    }

                    String keySuffix = getStaticTextureObjectKey(objectType, entry.optInt("frame", 0));
                    if (keySuffix == null) {
                        continue;
                    }

                    normalPaths.put(entry.optString("id") + keySuffix, entry.optString("path"));
                } catch (Exception ex) {
                    // 其他 mod 的数据文件写错一行不该让游戏崩溃：跳过这一行，但记下是哪一行（原先连日志都没有）
                    LOG.warn("[FILMSHIELD] Skipped malformed normal CSV row " + (i + 2) + " in " + localPath
                            + " (row number counts the header as row 1)", ex);
                }
            }
        } catch (IOException | JSONException e) {
            registeredFallbackNormalCsvs.remove(localPath);
            LOG.warn("[FILMSHIELD] Failed to register fallback normal CSV: " + localPath, e);
        }
    }

    private static String getStaticTextureObjectKey(ObjectType type, int frame) {
        String typeStr;
        switch (type) {
            case SHIP:
                typeStr = "$$$ship";
                break;
            case TURRET:
                typeStr = "$$$turret";
                break;
            case TURRET_BARREL:
                typeStr = "$$$turretbarrel";
                break;
            case TURRET_UNDER:
                typeStr = "$$$turretunder";
                break;
            case HARDPOINT:
                typeStr = "$$$hardpoint";
                break;
            case HARDPOINT_BARREL:
                typeStr = "$$$hardpointbarrel";
                break;
            case HARDPOINT_UNDER:
                typeStr = "$$$hardpointunder";
                break;
            default:
                return null;
        }
        return typeStr + frame;
    }

    private SpriteAPI getRegisteredFallbackNormalSprite(String id, ObjectType type, int frame) {
        if (!registeredNormalFallbackEnabled || id == null || id.isEmpty()) {
            return null;
        }

        String keySuffix = getStaticTextureObjectKey(type, frame);
        if (keySuffix == null) {
            return null;
        }
        String path = normalPaths.get(id + keySuffix);
        if (path == null) return null;
        SpriteAPI sprite = loadedNormals.get(path);
        if (sprite != null || loadedNormals.containsKey(path)) return sprite;
        try {
            var settings = Global.getSettings();
            sprite = settings.getSprite(path);
            if (sprite == null || sprite.getHeight() < 1f || sprite.getTextureId() <= 0) {
                settings.loadTexture(path);
                sprite = settings.getSprite(path);
            }
            if (sprite == null || sprite.getHeight() < 1f || sprite.getTextureId() <= 0) {
                diagnosticWarning("invalid_normal:" + path, "Invalid registered normal " + path, null);
                sprite = null;
            }
        } catch (IOException ex) {
            diagnosticWarning("load_normal:" + path, "Cannot load registered normal " + path, ex);
            sprite = null;
        }
        loadedNormals.put(path, sprite);
        return sprite;
    }

    @SuppressWarnings("unchecked")
    private ArrayList<String> getShipNormalFallbackIds(ShipAPI ship) {
        ArrayList<String> ids = new ArrayList<String>();
        if (ship == null || ship.getHullSpec() == null) {
            return ids;
        }

        if (engine != null && engine.getCustomData() != null) {
            Object overrideData = engine.getCustomData().get("SL_shipTexOvd");
            if (overrideData instanceof Map) {
                Map<ShipAPI, String> shipTextureOverrides = (Map<ShipAPI, String>) overrideData;
                String overrideId = shipTextureOverrides.get(ship);
                if (overrideId != null && !overrideId.isEmpty()) {
                    ids.add(overrideId);
                }
            }
        }

        String hullId = ship.getHullSpec().getHullId();
        if (hullId != null && !hullId.isEmpty() && !ids.contains(hullId)) {
            ids.add(hullId);
        }

        String parentHullId = ship.getHullSpec().getDParentHullId();
        if (parentHullId != null && !parentHullId.isEmpty() && !ids.contains(parentHullId)) {
            ids.add(parentHullId);
        }

        String baseHullId = ship.getHullSpec().getBaseHullId();
        if (baseHullId != null && !baseHullId.isEmpty() && !ids.contains(baseHullId)) {
            ids.add(baseHullId);
        }

        return ids;
    }

    private SpriteAPI getShipNormalSprite(ShipAPI ship) {
        if (ship == null || ship.getHullSpec() == null) {
            return null;
        }

        TextureEntry entry = ShaderLib.getShipTexture(ship, TextureDataType.NORMAL_MAP);
        if (entry != null && entry.sprite != null) {
            return entry.sprite;
        }

        for (String candidateId : getShipNormalFallbackIds(ship)) {
            SpriteAPI sprite = getRegisteredFallbackNormalSprite(candidateId, ObjectType.SHIP, 0);
            if (sprite != null) {
                return sprite;
            }
        }
        return null;
    }

    private SpriteAPI getWeaponNormalSprite(WeaponAPI weapon, ObjectType hardpointType, ObjectType turretType) {
        if (weapon == null || weapon.getSlot() == null) {
            return null;
        }
        ObjectType objectType = weapon.getSlot().isHardpoint() ? hardpointType : turretType;
        int frame = 0;
        if (weapon.getAnimation() != null) {
            frame = weapon.getAnimation().getFrame();
        }

        TextureEntry entry = TextureData.getTextureData(weapon.getId(), TextureDataType.NORMAL_MAP, objectType, frame);
        if (entry != null && entry.sprite != null) {
            return entry.sprite;
        }
        if (frame != 0) {
            entry = TextureData.getTextureData(weapon.getId(), TextureDataType.NORMAL_MAP, objectType, 0);
            if (entry != null && entry.sprite != null) {
                return entry.sprite;
            }
        }

        SpriteAPI sprite = getRegisteredFallbackNormalSprite(weapon.getId(), objectType, frame);
        if (sprite == null && frame != 0) {
            sprite = getRegisteredFallbackNormalSprite(weapon.getId(), objectType, 0);
        }
        return sprite;
    }

    private boolean renderWeaponNormal(ShipAPI ship, WeaponAPI weapon, FilmShieldParts dest, Vector2f weaponLocation,
                                       SpriteAPI originalUnder, SpriteAPI originalBarrel, SpriteAPI originalMain) {
        boolean rendered = false;
        float shipAlpha = getShipCombinedAlpha(ship);
        SpriteAPI underNormalSprite = originalUnder == null ? null : getWeaponNormalSprite(weapon, ObjectType.HARDPOINT_UNDER, ObjectType.TURRET_UNDER);
        if (originalUnder != null && underNormalSprite != null) {
            float alpha = Math.min(shipAlpha, originalUnder.getAlphaMult());
            if (dest != null) dest.add(underNormalSprite, originalUnder, weaponLocation, alpha);
            else renderMatchedNormalSprite(underNormalSprite, originalUnder, weaponLocation, alpha);
            rendered = true;
        }

        SpriteAPI barrelNormalSprite = originalBarrel == null ? null : getWeaponNormalSprite(weapon, ObjectType.HARDPOINT_BARREL, ObjectType.TURRET_BARREL);
        if (metrics != null && dest == null && originalBarrel != null && barrelNormalSprite != null) { metrics[3]++; metrics[5]++; }
        if (originalBarrel != null && barrelNormalSprite != null && weapon.isRenderBarrelBelow()) {
            normalBarrel(dest, weapon, barrelNormalSprite, originalBarrel, weaponLocation,
                    Math.min(shipAlpha, originalBarrel.getAlphaMult()));
            rendered = true;
        }

        SpriteAPI mainNormalSprite = originalMain == null ? null : getWeaponNormalSprite(weapon, ObjectType.HARDPOINT, ObjectType.TURRET);
        if (originalMain != null && mainNormalSprite != null) {
            float alpha = Math.min(shipAlpha, originalMain.getAlphaMult());
            if (dest != null) dest.add(mainNormalSprite, originalMain, weaponLocation, alpha);
            else renderMatchedNormalSprite(mainNormalSprite, originalMain, weaponLocation, alpha);
            rendered = true;
        }

        if (originalBarrel != null && barrelNormalSprite != null && !weapon.isRenderBarrelBelow()) {
            normalBarrel(dest, weapon, barrelNormalSprite, originalBarrel, weaponLocation,
                    Math.min(shipAlpha, originalBarrel.getAlphaMult()));
            rendered = true;
        }

        return rendered;
    }

    private static void normalBarrel(FilmShieldParts dest, WeaponAPI weapon, SpriteAPI normal, SpriteAPI original,
                                     Vector2f location, float alpha) {
        if (dest != null) {
            dest.barrel(weapon, normal, original, location, alpha);
        } else {
            normal.setSize(original.getWidth(), original.getHeight());
            normal.setCenter(original.getCenterX(), original.getCenterY());
            weapon.renderBarrel(normal, location, alpha);
        }
    }

    private boolean renderNormalCompositeTexture(ShipAPI ship, Vector2f shieldCenter, float shieldSize) {
        if (!ShaderLib.areBuffersAllowed()) {
            return false;
        }
        if (ship == null || shieldCenter == null || shieldSize <= 0f) {
            return false;
        }

        int previousFramebuffer=outerFramebuffer; // render() 开头查过一次
        if (!normalCompositeInitialized) {
            initializeNormalCompositeBuffer(); // 建缓冲时会绑定新缓冲，建完绑回去
            bindFramebuffer(previousFramebuffer);
        }
        if (!normalCompositeInitialized || normalCompositeTexture == -1 || normalCompositeBuffer == -1) {
            return false;
        }

        boolean renderedAny = false;
        boolean attribPushed = false;
        boolean projectionPushed = false;
        boolean modelViewPushed = false;
        try {
            // 法线合成pass使用固定管线绘制，结束后由主护盾pass重新绑定shader。
            GL20.glUseProgram(0);
            currentShader = 0;

            // 在修改viewport前保存状态，确保退出时无需从GPU读取原始viewport。
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            attribPushed = true;

            bindFramebuffer(normalCompositeBuffer);
            if (metrics != null) metrics[9]++;
            GL11.glViewport(0, 0, NORMAL_PASS_TEXTURE_SIZE, NORMAL_PASS_TEXTURE_SIZE);
            GL11.glDisable(GL11.GL_BLEND);
            GL11.glDisable(GL11.GL_STENCIL_TEST);
            GL11.glDisable(GL11.GL_SCISSOR_TEST); // 外部开着裁剪时 512 贴图只会被部分清除
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glColorMask(true, true, true, true);
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glClearColor(0.5f, 0.5f, 1.0f, 1.0f);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);

            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPushMatrix();
            projectionPushed = true;
            GL11.glLoadIdentity();
            GL11.glOrtho(0, NORMAL_PASS_TEXTURE_SIZE, 0, NORMAL_PASS_TEXTURE_SIZE, -1, 1);

            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPushMatrix();
            modelViewPushed = true;
            GL11.glLoadIdentity();

            GL11.glTranslatef(NORMAL_PASS_TEXTURE_SIZE * 0.5f, NORMAL_PASS_TEXTURE_SIZE * 0.5f, 0.0f);
            float scale = NORMAL_PASS_TEXTURE_SIZE / Math.max(1f, shieldSize);
            GL11.glScalef(scale, scale, 1.0f);
            GL11.glRotatef(-ship.getFacing(), 0.0f, 0.0f, 1.0f);
            GL11.glTranslatef(-shieldCenter.x, -shieldCenter.y, 0.0f);

            SpriteAPI shipNormalSprite = getShipNormalSprite(ship);
            if (shipNormalSprite != null && ship.getSpriteAPI() != null) {
                renderMatchedNormalSprite(shipNormalSprite, ship.getSpriteAPI(), ship.getLocation(),
                        getShipCombinedAlpha(ship));
                renderedAny = true;
            }

            List<ShipAPI> modules = ship.getChildModulesCopy();
            if (modules != null) {
                for (ShipAPI module : modules) {
                    if (module == null || !module.isAlive() || module.isHulk() || !isModuleAttached(ship, module) || module.getSpriteAPI() == null) {
                        continue;
                    }
                    SpriteAPI moduleNormalSprite = getShipNormalSprite(module);
                    if (moduleNormalSprite != null) {
                        renderMatchedNormalSprite(moduleNormalSprite, module.getSpriteAPI(), module.getLocation(),
                                getShipCombinedAlpha(module));
                        renderedAny = true;
                    }
                }
            }

            for (WeaponAPI weapon : ship.getAllWeapons()) {
                if (shouldRenderWeapon(weapon) && renderWeaponNormal(ship, weapon, null, weaponRenderLocation(ship, weapon),
                        weapon.getUnderSpriteAPI(), weapon.getBarrelSpriteAPI(), weapon.getSprite())) {
                    renderedAny = true;
                }
            }
        } finally {
            if (modelViewPushed) {
                GL11.glMatrixMode(GL11.GL_MODELVIEW);
                GL11.glPopMatrix();
            }
            if (projectionPushed) {
                GL11.glMatrixMode(GL11.GL_PROJECTION);
                GL11.glPopMatrix();
            }
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            bindFramebuffer(previousFramebuffer);
            if (attribPushed) {
                GL11.glPopAttrib();
            }
        }

        return renderedAny;
    }

    @Override
    public EnumSet<CombatEngineLayers> getActiveLayers() {
        return EnumSet.of(CombatEngineLayers.ABOVE_SHIPS_AND_MISSILES_LAYER);
    }

    @Override
    public float getRenderRadius() {
        return 1000000f;
    }

    @Override
    public void render(CombatEngineLayers layer, ViewportAPI viewport) {
        if(layer!=CombatEngineLayers.ABOVE_SHIPS_AND_MISSILES_LAYER||engine==null) return;
        metrics = engine.getCustomData().get("moci_filmshield_render_metrics") instanceof long[] m
                && m.length >= 10 && !engine.isPaused() ? m : null;
        long started = metrics == null ? 0L : System.nanoTime();
        // Preserve the first-frame shader initialization and failure retry, even with shields down.
        // Outside the viewport we still advance the animation, but need no GL state saves or clears.
        visible.clear();
        for (ShieldState state : renderableShieldShips) {
            ShipAPI ship = state.ship;
            if (shouldSkipFighterRendering(ship)) continue;
            Vector2f center = FilmShield.visual(ship).getCenter(ship);
            state.centerX = center.x;
            state.centerY = center.y;
            float dx = center.x - ship.getLocation().x, dy = center.y - ship.getLocation().y;
            state.offset = (float)Math.sqrt(dx*dx + dy*dy);
            float radius = Math.max(ship.getCollisionRadius(), state.radius) + state.offset;
            if (viewport.isNearViewport(ship.getLocation(), radius * 2f)) visible.add(state);
        }
        if (visible.isEmpty() && normalSettingRead && (shaderInitialized || !FilmShieldSettings.enableShaders)) {
            if (metrics != null) {
                metrics[0]++;
                metrics[1] += System.nanoTime() - started;
            }
            return;
        }
        if (metrics != null) {
            // Do not bill asynchronous query readback to the renderer.
            long beforeProbe = System.nanoTime();
            probe.begin(metrics);
            started += System.nanoTime() - beforeProbe;
        }
        boolean supportsShaders=GLContext.getCapabilities().OpenGL20;
        int oldProgram=supportsShaders?GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM):0;
        int oldTexture=GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        int oldMatrixMode=GL11.glGetInteger(GL11.GL_MATRIX_MODE);
        int oldArrayBuffer=GLContext.getCapabilities().OpenGL15?GL11.glGetInteger(GL15.GL_ARRAY_BUFFER_BINDING):0;
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_VERTEX_ARRAY_BIT | GL11.GL_CLIENT_PIXEL_STORE_BIT);
        ShipAPI renderingShip = null;
        try {
            if (!normalSettingRead) {
                useNormals = FilmShieldSettings.useNormalRelief();
                normalSettingRead = true;
                if (!useNormals) {
                    releaseNormalBuffer();
                    FilmShieldBatch.releaseNormals();
                }
            }
            try { reportEnvironment(); }
            catch (RuntimeException error) { diagnosticWarning("environment_probe_exception", "GL environment probe failed", error); }
            ensureShaderInitializedFromRender(Math.max(0.016f,engine.getElapsedInLastFrame()));
            if(supportsShaders && !shaderInitialized) GL20.glUseProgram(0);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL13.glClientActiveTexture(GL13.GL_TEXTURE0);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            // 模板写掩码和清除值显式设好（随外层 glPushAttrib 一起恢复），不依赖别的 mod 留下的状态
            GL11.glStencilMask(0xFF);
            GL11.glClearStencil(0);
            stencilRef = 0;
            outerFramebuffer = ShaderLib.areBuffersAllowed() ? GL11.glGetInteger(0x8CA6) : 0; // FRAMEBUFFER_BINDING
            if (outerFramebuffer != stencilCheckedFramebuffer) {
                stencilCheckedFramebuffer = outerFramebuffer;
                stencilAvailable = GL11.glGetInteger(GL11.GL_STENCIL_BITS) > 0;
                if (!stencilAvailable)
                    diagnosticWarning("stencil_unavailable_skip", "stencilBits=0 on framebuffer " + outerFramebuffer
                            + "; film shield skipped while it stays bound", null);
            }
            if (!stencilAvailable || visible.isEmpty()) return;
            if (surface == null) surface = Global.getSettings().getSprite("fx", "filmshield_surface");
            if (fog == null) fog = Global.getSettings().getSprite("fx", "filmshield_fog");
            // Keep processShield overrides working for existing subclasses.
            if (!unsupportedBarrel && getClass() == FilmShieldRenderer.class && FilmShieldSettings.enableInstancing && shaderInitialized
                    && GLContext.getCapabilities().OpenGL33 && ShaderLib.areBuffersAllowed()) {
                if (batch == null) batch = new FilmShieldBatch();
                if (batch.available()) {
                    batch.begin(FilmShieldSettings.enableEdgeGlow && rimUniformAvailable);
                    float pixelSize = viewport.getViewMult();
                    float now = engine.getTotalElapsedTime(false);
                    batch.checkResources(now);
                    try {
                        for (ShieldState state : visible) {
                            renderingShip = state.ship;
                            queueShield(state, pixelSize, now);
                        }
                    } catch (FilmShieldParts.UnsupportedBarrel ex) {
                        // No draws have been submitted yet. Leave non-standard SpriteAPI use to the native renderer.
                        unsupportedBarrel = true;
                        diagnosticWarning("custom_barrel", "Using native barrel rendering for " + shipIdentity(renderingShip), ex);
                    }
                    if (metrics != null && metrics.length >= 14) metrics[10] += System.nanoTime() - started;
                    if (!unsupportedBarrel && batch.draw(shaderManager, outerFramebuffer, fog.getTextureId(), metrics)) {
                        for (ShieldState state : visible) {
                            if (state.drewShapes && (now - lastProgramProbe >= 1f || !reportedRenderPaths.containsKey(state.ship)))
                                reportRenderPath(state.ship, surface, fog, state.drewNormals, batch);
                        }
                        return;
                    }
                    currentShader = -1;
                }
            }
            bindShaderOptimized();
            for (ShieldState state : visible) {
                ShipAPI ship = state.ship;
                cachedType=cachedSpreadProgress=cachedSpreadRadius=cachedQuadRadius=cachedCombinedAlpha=cachedFluxLevel=-999f;
                renderingShip = ship;
                processShield(ship);
            }
        } catch (RuntimeException error) {
            diagnosticWarning("render_exception", "program=" + shader + ", shaderInitialized=" + shaderInitialized
                    + ", " + (renderingShip == null ? "before_ship_pass" : shipIdentity(renderingShip)), error);
            throw error;
        } finally {
            if(supportsShaders) GL20.glUseProgram(oldProgram);
            currentShader=-1;
            GL13.glActiveTexture(oldTexture);
            if(GLContext.getCapabilities().OpenGL15) GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER,oldArrayBuffer);
            GL11.glMatrixMode(oldMatrixMode);
            GL11.glPopClientAttrib();
            GL11.glPopAttrib();
            if (metrics != null) {
                metrics[0]++;
                metrics[1] += System.nanoTime() - started;
                probe.end();
            }
        }
    }

    // 取本艘船的模板编号；本帧第一艘船或编号用满时先清模板缓冲
    private int nextStencilRef() {
        if (stencilRef >= 255) {
            stencilRef = 0;
        }
        if (stencilRef == 0) {
            GL11.glClear(GL11.GL_STENCIL_BUFFER_BIT);
        }
        return ++stencilRef;
    }

    private void queueShield(ShieldState state, float pixelSize, float now) {
        ShipAPI ship = state.ship;
        state.drewShapes = false;
        if (ship.getSpriteAPI() == null) return;
        ShieldVisual visual = FilmShield.visual(ship);
        FilmShieldBatch.Hull hull = batch.next();
        hull.shipX = ship.getLocation().x;
        hull.shipY = ship.getLocation().y;
        float dx = state.centerX - hull.shipX, dy = state.centerY - hull.shipY;
        float size = renderSize(state.radius, state.offset);
        hull.reset(state.centerX, state.centerY, ship.getFacing(), size);
        hull.spread = state.radius;
        hull.progress = state.progress;
        hull.alpha = getShipCombinedAlpha(ship) * visibility(state.fade);
        hull.flux = Math.max(0f, Math.min(1f, visual.getLevel(ship)));
        hull.low = visual.getLowColor();
        hull.high = visual.getHighColor();
        hull.glowWidth = getEdgeGlowWidth(ship);
        hull.glowHalf = Math.min(size * .5f, state.extent + hull.glowWidth * EDGE_GLOW_QUAD_MARGIN + 4f);
        boolean normals = useNormals && normalUniformsAvailable && now >= state.retryAt;
        appendShip(hull, ship, normals);
        List<ShipAPI> modules = state.modules;
        if (modules != null) {
            for (ShipAPI module : modules) {
                if (module == null || !module.isAlive() || module.isHulk() || !isModuleAttached(ship, module)) continue;
                appendShip(hull, module, normals);
            }
        }
        for (WeaponAPI weapon : state.weapons) {
            if (!eligibleWeapon(weapon)) continue;
            SpriteAPI under = weapon.getUnderSpriteAPI(), barrel = weapon.getBarrelSpriteAPI(), main = weapon.getSprite();
            if (under == null && barrel == null && main == null) continue;
            Vector2f location = weaponRenderLocation(ship, weapon);
            hull.shapes.add(under, under, location, 1f);
            hull.shapes.barrel(weapon, barrel, barrel, location, 1f);
            hull.shapes.add(main, main, location, 1f);
            if (normals) renderWeaponNormal(ship, weapon, hull.normals, location, under, barrel, main);
        }
        if (normals && hull.normals.count == 0) state.retryAt = now + NORMAL_RETRY_INTERVAL;
        hull.centerRelX = hull.c * dx + hull.s * dy;
        hull.centerRelY = hull.c * dy - hull.s * dx;
        var hits = visual.getHits();
        if (hits != null && !hits.isEmpty())
            drawHits(hits, visual, ship, ship, null, hull.alpha, null, hull.invSize, hull);
        if (modules != null) {
            for (ShipAPI module : modules) {
                if (module == null || !module.isAlive() || module.isHulk() || !isModuleAttached(ship, module)) continue;
                ShieldVisual child = FilmShield.visual(module);
                if (child == null || child == visual) continue;
                var childHits = child.getHits();
                if (childHits != null && !childHits.isEmpty())
                    drawHits(childHits, child, ship, module, module, hull.alpha, null, hull.invSize, hull);
            }
        }
        batch.accept(hull, pixelSize);
        state.drewShapes = hull.shapes.count > 0;
        state.drewNormals = hull.normals.count > 0;
    }

    private void appendShip(FilmShieldBatch.Hull hull, ShipAPI ship, boolean normals) {
        SpriteAPI sprite = ship.getSpriteAPI();
        if (sprite == null) return;
        hull.shapes.add(sprite, sprite, ship.getLocation(), 1f);
        if (normals) hull.normals.add(getShipNormalSprite(ship), sprite, ship.getLocation(), getShipCombinedAlpha(ship));
    }

    protected void processShield(ShipAPI ship) {
        ShieldRenderData shieldData = computeShieldRenderData(ship);
        if (shieldData == null) {
            return;
        }

        SpriteAPI shield = Global.getSettings().getSprite("fx", "filmshield_surface");
        SpriteAPI hitFx = Global.getSettings().getSprite("fx", "filmshield_fog");

        float max = shieldData.renderSize;
        float spreadRadius = shieldData.spreadRadius; // 当前护盾的视觉半径，控制扩散带最远跑到哪里
        float quadRadius = max * 0.5f; // 承载护盾的绘制quad半径，负责把UV映射回世界距离
        Vector2f shieldCenter = shieldData.center;
        Vector2f size = new Vector2f(max, max);
        Vector2f uv = new Vector2f(1.0f, 1.0f);

        // 计算透明度和效果参数
        // 舰船自身透明度 × 开关盾的点亮程度：常驻波、受击、外缘发光一起淡入淡出
        float combinedShieldAlphaBase = ship.getAlphaMult() * ship.getExtraAlphaMult() * ship.getExtraAlphaMult2()
                * getShieldVisibility(ship);
        float combinedShieldAlpha = combinedShieldAlphaBase * 1.0f; // 恢复简单透明度
        float spreadLevel = getShieldSpreadLevel(ship);
        ShieldVisual visual = FilmShield.visual(ship);
        float fluxLevel = Math.max(0f, Math.min(1f, visual.getLevel(ship)));
        boolean hasNormalRelief = false;

        // OpenGL状态设置
        GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_STENCIL_TEST);
        GL11.glDisable(GL11.GL_DEPTH_TEST);

        // 第一步：绘制船只轮廓到模板缓冲
        GL11.glColorMask(false, false, false, false);
        int ref = nextStencilRef();
        GL11.glStencilFunc(GL11.GL_ALWAYS, ref, 255);
        GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_REPLACE);
        GL11.glEnable(GL11.GL_ALPHA_TEST);
        GL11.glAlphaFunc(GL11.GL_GREATER, STENCIL_ALPHA_THRESHOLD);

        if (shaderInitialized) {
            bindShaderOptimized();
            // GPU优化：缓存uniform设置 - 模板渲染模式
            setUniform1fCached(uniform[2], 3.0f, cachedType);
            if (Math.abs(3.0f - cachedType) > UNIFORM_EPSILON) {
                cachedType = 3.0f;
            }
            // 模板只按贴图透明度判断：清掉上一艘船留下的法线起伏，否则它会抬高透明度，
            // 让半透明边缘进了模板却不在轮廓贴图里（外缘发光会出现错位的细线）
            if (normalUniformsAvailable) {
                GL20.glUniform4f(uniform[7], 0.0f, 0.0f, 0.0f, 0.0f);
            }
        }

        // 渲染主舰船
        long beforeShapes = metrics == null ? 0 : metrics[3];
        SpriteAPI ss = ship.getSpriteAPI();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, ss.getTextureId());
        ss.renderAtCenter(ship.getLocation().x, ship.getLocation().y);

        // GPU优化：批处理渲染模块（按纹理分组）
        Map<Integer, ArrayList<ShipAPI>> modulesByTexture = groupModulesByTexture(ship);
        for (Map.Entry<Integer, ArrayList<ShipAPI>> entry : modulesByTexture.entrySet()) {
            // 每个纹理只绑定一次
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, entry.getKey());

            // 批量渲染所有使用此纹理的模块
            for (ShipAPI module : entry.getValue()) {
                SpriteAPI moduleSpr = module.getSpriteAPI();
                moduleSpr.renderAtCenter(module.getLocation().x, module.getLocation().y);
            }
        }

        // 武器的完整外形（底座、枪管、主体），和轮廓贴图共用同一份名单与画法
        ArrayList<WeaponAPI> shapeWeapons = collectShapeWeapons(ship);
        for (WeaponAPI weapon : shapeWeapons) {
            renderWeaponShape(ship, weapon);
        }
        if (metrics != null) {
            metrics[2]++;
            metrics[3]++;
            for (var modules : modulesByTexture.values()) metrics[3] += modules.size();
            metrics[4] += metrics[3] - beforeShapes;
        }

        // 额外法线合成贴图：读取舰船/武器法线，供护盾shader做起伏光照
        if (useNormals && normalUniformsAvailable) {
            // 上次什么法线都没画出来的船，隔 NORMAL_RETRY_INTERVAL 秒再试：没有法线图时这一步也要切缓冲、清屏、逐个查表
            float now = engine.getTotalElapsedTime(false);
            ShieldState state = states.get(ship);
            if (state != null && now >= state.retryAt) {
                hasNormalRelief = renderNormalCompositeTexture(ship, shieldCenter, max);
                if (!hasNormalRelief) state.retryAt = now + NORMAL_RETRY_INTERVAL;
            }
        }
        // 外缘发光用的轮廓贴图；需要着色器、rimTex uniform、VBO 和离屏缓冲都可用
        if (!vboInitialized) {
            initShieldQuadVBO();
        }
        boolean hasEdgeGlow = FilmShieldSettings.enableEdgeGlow && shaderInitialized && rimUniformAvailable
                && vboInitialized && renderSilhouetteTexture(ship, shieldCenter, max, modulesByTexture, shapeWeapons);
        if (shaderInitialized) {
            bindShaderOptimized();
        }

        try { reportRenderPath(ship, shield, hitFx, hasNormalRelief); }
        catch (RuntimeException error) { diagnosticWarning("render_probe_exception", "GL diagnostic probe failed", error); }

        // 第二步：在船只轮廓内渲染护盾
        GL11.glStencilFunc(GL11.GL_EQUAL, ref, 255);
        GL11.glStencilOp(GL11.GL_KEEP, GL11.GL_KEEP, GL11.GL_KEEP);
        GL11.glColorMask(true, true, true, true);
        GL11.glAlphaFunc(GL11.GL_GREATER, 0.0f);
        GL11.glDisable(GL11.GL_ALPHA_TEST);

        // 渲染护盾效果
        GL11.glPushMatrix();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, shield.getTextureId());
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, hitFx.getTextureId());
        if (hasNormalRelief) {
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, normalCompositeTexture);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);

        // 使用护盾中心位置而不是舰船中心位置
        GL11.glTranslatef(shieldCenter.x, shieldCenter.y, 0.0f);
        GL11.glRotatef(ship.getFacing(), 0.0f, 0.0f, 1.0f);
        GL11.glEnable(GL11.GL_BLEND);
        applyShieldBlend();

        // 设置着色器参数（GN护盾定制版）- GPU优化版本
        if (shaderInitialized) {
            // type = 0: 普通扩散模式 - 缓存优化
            setUniform1fCached(uniform[2], 0.0f, cachedType);
            if (Math.abs(0.0f - cachedType) > UNIFORM_EPSILON) {
                cachedType = 0.0f;
            }

            // state: (spreadProgress, shieldRadius, quadRadius, combinedAlpha)
            // 扩散距离按护盾半径推进，quad半径只负责把fragUV换算回世界距离。
            setUniform4fCached(uniform[3], spreadLevel, spreadRadius, quadRadius, combinedShieldAlpha,
                    cachedSpreadProgress, cachedSpreadRadius, cachedQuadRadius, cachedCombinedAlpha);
            if (Math.abs(spreadLevel - cachedSpreadProgress) > UNIFORM_EPSILON ||
                    Math.abs(spreadRadius - cachedSpreadRadius) > UNIFORM_EPSILON ||
                    Math.abs(quadRadius - cachedQuadRadius) > UNIFORM_EPSILON ||
                    Math.abs(combinedShieldAlpha - cachedCombinedAlpha) > UNIFORM_EPSILON) {
                cachedSpreadProgress = spreadLevel;
                cachedSpreadRadius = spreadRadius;
                cachedQuadRadius = quadRadius;
                cachedCombinedAlpha = combinedShieldAlpha;
            }

            // GN护盾颜色（基础蓝色）- 固定值，每次都设置（但GPU驱动会优化）
            GL20.glUniform3f(uniform[4], 0.2f, 0.4f, 1.0f);
            java.awt.Color low=visual.getLowColor(), high=visual.getHighColor();
            GL20.glUniform3f(uniform[9],low.getRed()*INV_255,low.getGreen()*INV_255,low.getBlue()*INV_255);
            GL20.glUniform3f(uniform[10],high.getRed()*INV_255,high.getGreen()*INV_255,high.getBlue()*INV_255);

            // 幅能等级（用于颜色混合）- 缓存优化
            setUniform1fCached(uniform[5], fluxLevel, cachedFluxLevel);
            if (Math.abs(fluxLevel - cachedFluxLevel) > UNIFORM_EPSILON) {
                cachedFluxLevel = fluxLevel;
            }

            // 法线起伏控制：读取舰船/武器normal并调制护盾亮度
            if (normalUniformsAvailable) {
                GL20.glUniform4f(uniform[7], hasNormalRelief ? 1.0f : 0.0f, NORMAL_RELIEF_STRENGTH, 0.0f, 0.0f);
                GL20.glUniform3f(uniform[8], NORMAL_LIGHT_DIR_X, NORMAL_LIGHT_DIR_Y, NORMAL_LIGHT_DIR_Z);
            }

        } else {
            // 如果着色器未初始化，设置基础颜色（蓝色到红色渐变）
            java.awt.Color low=visual.getLowColor(),high=visual.getHighColor();
            float r=(low.getRed()+(high.getRed()-low.getRed())*fluxLevel)*INV_255;
            float g=(low.getGreen()+(high.getGreen()-low.getGreen())*fluxLevel)*INV_255;
            float b=(low.getBlue()+(high.getBlue()-low.getBlue())*fluxLevel)*INV_255;
            GL11.glColor4f(r, g, b, combinedShieldAlpha);
        }

        // GPU优化：使用VBO渲染护盾四边形（替代立即模式）
        if (!vboInitialized) {
            initShieldQuadVBO(); // 尝试初始化VBO
        }

        if (vboInitialized) {
            // VBO渲染：预计算顶点，GPU缓存，高性能
            renderShieldQuadVBO(size.x, size.y);
        } else {
            // 回退到立即模式（VBO初始化失败时）
            float halfX = size.x * 0.5f;
            float halfY = size.y * 0.5f;
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(0.0f, 0.0f);
            GL11.glVertex2f(-halfX, -halfY);
            GL11.glTexCoord2f(0.0f, uv.y);
            GL11.glVertex2f(-halfX, halfY);
            GL11.glTexCoord2f(uv.x, uv.y);
            GL11.glVertex2f(halfX, halfY);
            GL11.glTexCoord2f(uv.x, 0.0f);
            GL11.glVertex2f(halfX, -halfY);
            GL11.glEnd();
        }

        GL11.glPopMatrix();

        // 渲染击中效果
        renderHitEffects(ship, shield, hitFx, combinedShieldAlphaBase, shieldData, hasNormalRelief);

        // 外缘发光：放在最后，船体外侧那一半要用模板取反
        if (hasEdgeGlow) {
            renderEdgeGlow(ship, shieldData, spreadLevel, combinedShieldAlpha, ref);
        }
        if (metrics != null) metrics[3] += hasEdgeGlow ? 3 : 1;

        // 清理OpenGL状态
        GL11.glDisable(GL11.GL_STENCIL_TEST);
        GL11.glStencilFunc(GL11.GL_ALWAYS, 0, 255);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glPopAttrib();
    }

    /**
     * 护盾着色器的扩散波和受击输出预乘颜色（rgb 已乘覆盖度，alpha 是覆盖度），
     * 这样同一个像素既能给浅色船体染色，又能在深色船体上加光。
     * 固定管线回退时 glColor 是普通颜色，仍用普通混合。
     */
    private void applyShieldBlend() {
        if (shaderInitialized) {
            GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        } else {
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        }
    }

    private void renderHitEffects(ShipAPI ship, SpriteAPI shield, SpriteAPI hitFx, float combinedShieldAlphaBase,
            ShieldRenderData shieldData, boolean hasNormalRelief) {
        ShieldVisual visual=FilmShield.visual(ship);
        java.util.List<? extends ShieldHit> hitDatas=visual==null?null:visual.getHits();
        ArrayList<ShipAPI> hitModules=collectHitModules(ship,visual);

        if ((hitDatas == null || hitDatas.isEmpty()) && hitModules == null) {
            return;
        }

        Vector2f shieldCenterRel = computeShieldCenterRelativeToShip(ship, shieldData != null ? shieldData.center : null);
        float invShieldRenderSize = shieldData != null && shieldData.renderSize > 0f ? 1f / shieldData.renderSize : 0f;

        // 击中特效开始渲染

        GL11.glPushMatrix();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, shield.getTextureId());
        GL13.glActiveTexture(GL13.GL_TEXTURE1);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, hitFx.getTextureId());
        if (hasNormalRelief) {
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, normalCompositeTexture);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0);

        GL11.glTranslatef(ship.getLocation().x, ship.getLocation().y, 0.0f);
        GL11.glRotatef(ship.getFacing(), 0.0f, 0.0f, 1.0f);
        GL11.glEnable(GL11.GL_BLEND);
        applyShieldBlend();

        if (shaderInitialized && normalUniformsAvailable) {
            GL20.glUniform4f(uniform[7], hasNormalRelief ? 1.0f : 0.0f, HIT_NORMAL_RELIEF_STRENGTH, 0.0f, 0.0f);
            GL20.glUniform3f(uniform[8], NORMAL_LIGHT_DIR_X, NORMAL_LIGHT_DIR_Y, NORMAL_LIGHT_DIR_Z);
        }

        if (hitDatas != null) {
            drawHits(hitDatas, visual, ship, ship, null, combinedShieldAlphaBase, shieldCenterRel, invShieldRenderSize, null);
        }
        if (hitModules != null) {
            for (ShipAPI module : hitModules) {
                ShieldVisual moduleVisual = FilmShield.visual(module);
                drawHits(moduleVisual.getHits(), moduleVisual, ship, module, module, combinedShieldAlphaBase,
                        shieldCenterRel, invShieldRenderSize, null);
            }
        }

        GL11.glPopMatrix();
    }

    /**
     * 跟着母舰一起画、而且自己有受击记录的模块。模块的受击记在模块自己的控制器里，坐标也相对模块，
     * 原先渲染只读母舰的受击列表，打在模块上的受击永远不显示。没有这样的模块时返回 null（不分配列表）。
     */
    private static ArrayList<ShipAPI> collectHitModules(ShipAPI ship, ShieldVisual shipVisual) {
        if (!ship.isShipWithModules()) {
            return null;
        }
        ArrayList<ShipAPI> result = null;
        for (ShipAPI module : ship.getChildModulesCopy()) {
            if (module == null || !module.isAlive() || module.isHulk() || !isModuleAttached(ship, module)) continue;
            ShieldVisual moduleVisual = FilmShield.visual(module);
            if (moduleVisual == null || moduleVisual == shipVisual) continue;
            java.util.List<? extends ShieldHit> hits = moduleVisual.getHits();
            if (hits == null || hits.isEmpty()) continue;
            if (result == null) result = new ArrayList<ShipAPI>();
            result.add(module);
        }
        return result;
    }

    /**
     * 画一组受击。frameShip 是当前矩阵所在的舰船（母舰）；hitShip 不为 null 时，受击坐标相对 hitShip（模块）的
     * 位置和朝向记录，先换算到世界坐标再换算到 frameShip 的坐标系。
     */
    private void drawHits(java.util.List<? extends ShieldHit> hitDatas, ShieldVisual visual, ShipAPI frameShip,
            ShipAPI levelShip, ShipAPI hitShip, float combinedShieldAlphaBase, Vector2f shieldCenterRel,
            float invShieldRenderSize, FilmShieldBatch.Hull queued) {
        for (ShieldHit hit : hitDatas) {
            float hitLevel=hit.getLevel(), hitSize=hit.getSize();
            Vector2f rel=hit.getRel();
            if (hitShip != null) {
                Vector2f world = VectorUtils.rotate(rel, hitShip.getFacing(), new Vector2f());
                world.x += hitShip.getLocation().x - frameShip.getLocation().x;
                world.y += hitShip.getLocation().y - frameShip.getLocation().y;
                rel = VectorUtils.rotate(world, -frameShip.getFacing(), world);
            }

            if (queued != null) {
                queued.hit(rel.x, rel.y, hitSize, hitLevel, Math.max(0f, Math.min(1f, visual.getLevel(levelShip))));
                continue;
            }
            if (metrics != null) { metrics[3]++; metrics[6]++; }
            if (shaderInitialized) {
                // type = 1: 击中效果模式
                GL20.glUniform1f(uniform[2], 1.0f + combinedShieldAlphaBase);

                // state: (life, size, relX, relY)
                GL20.glUniform4f(uniform[3], hitLevel, hitSize,
                        rel.x * INV_HIT_UV_SCALE, rel.y * INV_HIT_UV_SCALE);

                // hit 分支会把 gnColor 临时当作法线映射参数读取。
                GL20.glUniform3f(uniform[4], shieldCenterRel.x, shieldCenterRel.y, invShieldRenderSize);
                GL20.glUniform1f(uniform[5], Math.max(0f,Math.min(1f,visual.getLevel(levelShip))));
            }

            GL11.glBegin(GL11.GL_QUADS);
            GL11.glTexCoord2f(0.0f, 0.0f);
            GL11.glVertex2f(-hitSize + rel.x, -hitSize + rel.y);
            GL11.glTexCoord2f(0.0f, 1.0f);
            GL11.glVertex2f(-hitSize + rel.x, hitSize + rel.y);
            GL11.glTexCoord2f(1.0f, 1.0f);
            GL11.glVertex2f(hitSize + rel.x, hitSize + rel.y);
            GL11.glTexCoord2f(1.0f, 0.0f);
            GL11.glVertex2f(hitSize + rel.x, -hitSize + rel.y);
            GL11.glEnd();
        }
    }

    // 着色器创建方法已移至FilmShieldShaderManager

    private String renderIdentity() {
        return "engine=0x" + Integer.toHexString(System.identityHashCode(engine))
                + ", renderer=0x" + Integer.toHexString(System.identityHashCode(this))
                + ", t=" + (engine == null ? -1f : engine.getTotalElapsedTime(false));
    }

    private static String shipIdentity(ShipAPI ship) {
        return "hull=" + ship.getHullSpec().getHullId() + ", ship=" + ship.getId()
                + ", member=" + ship.getFleetMemberId() + ", owner=" + ship.getOwner()
                + ", selected=" + FilmShield.getSelectedHullmodId(ship)
                + ", visual=" + (FilmShield.visual(ship) == null ? "null" : FilmShield.visual(ship).getClass().getName());
    }

    private void diagnosticWarning(String key, String message, Exception error) {
        if (!diagnosticWarnings.add(key)) return;
        String line = "[FILMSHIELD_RENDER] " + key + " " + renderIdentity() + ", " + message;
        if (error == null) LOG.warn(line); else LOG.warn(line, error);
    }

    private void reportEnvironment() {
        if (environmentReported) return;
        environmentReported = true;
        LOG.info("[FILMSHIELD_RENDER] environment " + renderIdentity()
                + ", vendor=" + GL11.glGetString(GL11.GL_VENDOR)
                + ", gpu=" + GL11.glGetString(GL11.GL_RENDERER)
                + ", gl=" + GL11.glGetString(GL11.GL_VERSION)
                + ", glsl=" + (GLContext.getCapabilities().OpenGL20 ? GL11.glGetString(GL20.GL_SHADING_LANGUAGE_VERSION) : "unsupported")
                + ", shadersEnabled=" + FilmShieldSettings.enableShaders
                + ", normalRelief=" + useNormals
                + ", edgeGlow=" + FilmShieldSettings.enableEdgeGlow
                + ", buffersAllowed=" + ShaderLib.areBuffersAllowed()
                + ", stencilBits=" + GL11.glGetInteger(GL11.GL_STENCIL_BITS));
    }

    private void reportRenderPath(ShipAPI ship, SpriteAPI surface, SpriteAPI fx, boolean normalRelief) {
        reportRenderPath(ship, surface, fx, normalRelief, null);
    }

    private void reportRenderPath(ShipAPI ship, SpriteAPI surface, SpriteAPI fx, boolean normalRelief, FilmShieldBatch active) {
        int program = active == null ? shader : active.effectProgram();
        int normalBuffer = active == null ? normalCompositeBuffer : active.normalFramebuffer();
        Boolean previous = reportedRenderPaths.get(ship);
        if (previous == null || previous.booleanValue() != shaderInitialized) {
            reportedRenderPaths.put(ship, shaderInitialized);
            String line = "[FILMSHIELD_RENDER] ship_render path=" + (shaderInitialized ? "shader" : "fixed_pipeline")
                    + " " + renderIdentity() + ", " + shipIdentity(ship) + ", program=" + program
                    + ", instanced=" + (active != null)
                    + ", reason=" + (!FilmShieldSettings.enableShaders ? "config_disabled" : shaderFailure)
                    + ", surfaceTex=" + surface.getTextureId() + ", fxTex=" + fx.getTextureId()
                    + ", hullTex=" + ship.getSpriteAPI().getTextureId()
                    + ", normalRelief=" + normalRelief + ", normalBuffer=" + normalBuffer
                    + ", renderSize=" + calculateTotalShipSize(ship) + ", modules=" + ship.getChildModulesCopy().size();
            if (shaderInitialized) LOG.info(line); else LOG.warn(line);
            if (surface.getTextureId() <= 0 || fx.getTextureId() <= 0)
                diagnosticWarning("texture_missing", "shield texture unavailable; " + shipIdentity(ship), null);
        }
        // GL queries run on the render thread, at most once per combat second for this renderer.
        float now = engine.getTotalElapsedTime(false);
        if (shaderInitialized && now - lastProgramProbe >= 1f) {
            lastProgramProbe = now;
            boolean valid = GL20.glIsProgram(program);
            int linked = valid ? GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) : 0;
            int bound = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
            if (!valid || linked == GL11.GL_FALSE || bound != program)
                diagnosticWarning("program_state_mismatch", "program=" + program + ", valid=" + valid
                        + ", linked=" + linked + ", bound=" + bound + ", " + shipIdentity(ship), null);
            if (!GL11.glIsTexture(surface.getTextureId()) || !GL11.glIsTexture(fx.getTextureId()))
                diagnosticWarning("texture_invalid", "surfaceTex=" + surface.getTextureId()
                        + ", fxTex=" + fx.getTextureId() + ", " + shipIdentity(ship), null);
            int stencilBits = GL11.glGetInteger(GL11.GL_STENCIL_BITS);
            if (stencilBits == 0)
                diagnosticWarning("stencil_unavailable", "stencilBits=0; hull mask unavailable; " + shipIdentity(ship), null);
        }
    }

    public boolean isShaderInitialized() {
        return shaderInitialized;
    }

    /**
     * 判断是否应该跳过舰载机的护盾渲染
     * 两种情况会跳过：
     * 1. LunaSettings中"禁用舰载机特效"开关启用
     * 2. LunaSettings中"启用数量限制"开关启用且战场舰载机数量超过阈值
     */
    private boolean shouldSkipFighterRendering(ShipAPI ship) {
        ShieldVisual visual=FilmShield.visual(ship);
        return visual==null||!visual.shouldRender(ship,currentFighterCount);
    }

    /**
     * 获取性能统计报告（可用于调试）
     */
    public static String getPerformanceStats() {
        return String.format("Shader Performance - Binds: %d, Uniform Updates: %d",
                shaderBindCount, uniformUpdateCount);
    }

    /**
     * 重置性能统计
     */
    public static void resetPerformanceStats() {
        shaderBindCount = 0;
        uniformUpdateCount = 0;
    }
}
