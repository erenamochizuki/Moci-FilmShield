# AGENTS.md：Moci的贴膜盾前置（FilmShield）

给 AI 编程助手看的接入与维护说明。第一部分讲**在别的 mod 里接入本前置**，第二部分讲**修改本仓库**。给人看的版本是 [使用说明.md](使用说明.md)；行为细节以 [接入与兼容说明.md](接入与兼容说明.md) 和源码为准，三者冲突时以源码为准并修正文档。

## 基本事实

| 项 | 值 |
|---|---|
| mod ID | `moci_filmshield`（常量 `FilmShield.MOD_ID`） |
| 版本 / API 主版本 | `1.2.1` / `1`（`FilmShield.API_VERSION`） |
| 游戏 / Java | Starsector 0.98 / Java 17 |
| 运行依赖 | LazyLib（`lw_lazylib`）、GraphicsLib（`shaderLib`）。不依赖 Moci、MagicLib、LunaLib |
| 公共包 | `org.moci.filmshield.api`（`FilmShield`、`FilmShieldProvider`、`ShieldProfile`、`ShieldVisual`、`ShieldHit`、`ShieldHooks`） |
| 可继承的实现 | `org.moci.filmshield.core.FilmShieldHullmod`、`FilmShieldController` |
| 编译依赖 | `Moci的贴膜盾前置/jars/FilmShield.jar` |
| 自带船插 | `filmshield_surface`（通用贴膜盾，隐藏，只能 builtIn）、`filmshield_disable`（关闭开关，全隐藏） |
| 线程 | 所有 `FilmShield.*` 只在战斗线程（舰船创建、`advance`、渲染回调）调用。没有静态的舰船注册表 |

## 第一部分：在别的 mod 里接入

### 必做

1. 接入方 `mod_info.json` 的 `dependencies` 加：`{"id":"moci_filmshield","name":"Moci的贴膜盾前置","version":"1.2.1"}`。
2. 编译 classpath 加 `FilmShield.jar`；**不要**把它或 `org/moci/filmshield/**` 打进接入方自己的 jar。
3. 接入用的船插必须实现 `FilmShieldProvider`（继承 `FilmShieldHullmod` 会自动带上）。没有这个标记的船插不参加选择。

### 选择路线

```
接入方需要写代码吗？
├─ 不需要：船有原版护盾 → .ship 的 builtInMods 加 "filmshield_surface"（路线 A），结束
└─ 需要
   ├─ 伤害交给前置结算？
   │   ├─ 是，能继承 FilmShieldHullmod → 路线 B1
   │   ├─ 是，已有自己的船插基类      → 路线 B2
   │   └─ 船没有原版护盾              → B1/B2 + .control(EXTERNAL)
   └─ 否，接入方自己有护盾池和伤害结算 → 路线 C（只借画面）
```

### 路线 B1：继承 FilmShieldHullmod

```java
import org.moci.filmshield.api.ShieldProfile;
import org.moci.filmshield.core.FilmShieldHullmod;

public class MyCoating extends FilmShieldHullmod {
    private static final ShieldProfile PROFILE = ShieldProfile.builder("mymod:coating_v1")
        .modifierId("mymod_coating_absorb")
        .build();
    @Override protected ShieldProfile getProfile(ShipAPI ship) { return PROFILE; }
}
```

基类的 `applyEffectsAfterShipCreation` 用回调传入的船插 ID 调 `FilmShield.attach(ship, profile, id)`；`isApplicableToShip` 要求 `ship.getShield() != null`。外控模式（船无原版护盾）需要覆盖 `isApplicableToShip`。

### 路线 B2：自己的船插基类

```java
public class MyCoating extends MyBaseHullMod implements FilmShieldProvider {
    private static final ShieldProfile PROFILE = ShieldProfile.builder("mymod:coating_v1").build();

    @Override public void applyEffectsAfterShipCreation(ShipAPI ship, String id) {
        FilmShieldController c = FilmShield.attach(ship, PROFILE, id);
        if (c == null || FilmShield.find(ship) != c) return;  // 成功登记后再添加副作用
        // 外控模式：c.setEnabled(true/false)，默认关
    }
}
```

### 路线 C：只借画面

```java
@Override public void applyEffectsAfterShipCreation(ShipAPI ship, String id) {
    if (!FilmShield.isSelected(ship, id)) return;   // 必须在创建护盾池/监听器/UI/改属性之前
    ShieldVisual v = new MyVisual(ship);            // 每艘船一个实例，保存引用
    if (!FilmShield.registerVisual(ship, v, id)) return;
    FilmShield.ensureCombatServices();
    // 然后才创建自己的护盾池、伤害监听器、UI
}
// 移除时：FilmShield.unregisterVisual(ship, 同一个 v)
```

`ShieldVisual` 约定（只有 `isActive()` 必须实现，其余有默认值）：

| 方法 | 含义 |
|---|---|
| `isActive()` | 本帧是否画贴膜（开关盾的 0.2 秒淡入淡出由渲染器处理） |
| `getLevel(ship)` | 0～1 的压力比例，决定低/高颜色的插值。默认 `ship.getFluxLevel()` |
| `getLowColor()` / `getHighColor()` | 默认 `(55,145,255)` / `(255,20,45)` |
| `getHits()` | 受击点列表，见下 |
| `getRadius(ship)` / `getCenter(ship)` | 默认取原版护盾，无护盾时取碰撞半径和舰船位置 |
| `showStatus()` / `getStatusText()` | 状态栏。默认不显示 |
| `shouldRender(ship, fighters)` | 返回 false 只关画面，不得用于关防御 |

`ShieldHit`：`getRel()` 是相对舰船中心、再旋转 `-facing` 的坐标（世界单位）；`getSize()` 是受击光斑半径（世界单位）；`getLevel()` 是剩余寿命比例，从 1 降到 0。可直接复用 `FilmShieldController.Hit`（构造参数：舰船、世界坐标命中点、持续秒数、大小；每帧 `advance(amount)`，`shouldExpire()` 后移除）。

### ShieldProfile 构建器

`ShieldProfile.builder(id)`，`id` 必填且非空。全部选项与默认值：

| 方法 | 默认 | 约束 / 说明 |
|---|---|---|
| `hullmodId(String)` | null | 把双参数 `attach` 绑定到某只船插，让它参加选择 |
| `control(Control)` | `NATIVE_SHIELD` | `EXTERNAL`：不跟原版盾键，`setEnabled` 控制，默认关 |
| `fluxPerDamage(float)` | 1 | 有限且 ≥ 0 |
| `fragmentationMultiplier(float)` | 1 | 破片伤害额外系数，有限且 ≥ 0 |
| `followParent(boolean)` | true | 空间站模块继承母舰的贴膜（模块自己有参与者时用自己的） |
| `showStatus(boolean)` | true | |
| `colors(Color low, Color high)` | 蓝 / 红 | 不能为 null |
| `labels(title, on, off, hudOn, hudOff)` | 贴膜盾 / 激活 / 关闭 / FIELD: ON / FIELD: OFF | |
| `modifierId(String)` | `filmshield_absorb` | 非空。**接入方应改成自己的前缀** |
| `hooks(ShieldHooks)` | `ShieldHooks.NONE` | 不能为 null |
| `nativeShieldArc(float)` | 原版控制 360，外控 0 | 0～360，否则 `IllegalArgumentException`。只在初始化时写一次 |
| `preserveNativeShieldArc()` | — | 不写原版盾角 |
| `preserveNativeShield()` | — | **只能配 `EXTERNAL`**，否则 `build()` 抛异常。保留原版盾的角度、半径、外观和朝向 |
| `suppressSpecLessModuleProjectiles(boolean)` | false | 继承母舰贴膜的模块被没有 projectile spec 的弹丸（非导弹、非爆炸）击中时，照常吸收但不产生幅能 |

盾角策略以链中最后一次调用为准；显式 `nativeShieldArc` 优先于 `preserveNativeShield`。

### ShieldHooks（可选）

```java
.hooks(new ShieldHooks() {
    public boolean shouldAbsorb(ShipAPI ship, Object source, DamageAPI dmg, Vector2f point) { return true; }
    public float modifyFlux(ShipAPI ship, Object source, DamageAPI dmg, float flux) { return flux; }
    public void onAbsorbed(ShipAPI ship, Object source, float flux, boolean hardFlux) {}
})
```

在战斗线程调用；**不得抛异常、不得调用 OpenGL、不得在里面 `attach`**。`shouldAbsorb` 返回 false 时这次命中正常伤害船体，且不会被冻甲抹掉。

### 关闭开关 filmshield_disable

- 本船或其空间站母舰装有未被 suppressed 的 `filmshield_disable` 时，`FilmShield.isDisabled(ship)` 为 true，所有参与者都不生效：带 ID 的 `attach` 返回 null，`registerVisual(ship, v, id)` 返回 false，`isSelected` 恒 false。
- 已声明本前置依赖的 mod：直接写进 builtInMods 或变体。
- **未**声明依赖的 mod：不得在数据文件里写这个 ID；运行时先 `Global.getSettings().getModManager().isModEnabled("moci_filmshield")`，再复制变体后 `addPermaMod("filmshield_disable")`，只用字符串，不引用前置的类。完整写法见 [接入与兼容说明.md](接入与兼容说明.md)。

### 法线贴图

在 `ModPlugin.onApplicationLoad` 调 `FilmShield.registerNormalTextureDataCSV("data/config/<自己的>.csv")`。GraphicsLib texture CSV 格式，只读 `map=normal` 行。可以多个 mod 各注册一张。只登记路径，开启法线时按需加载。LunaSettings 的 `moci_filmshield_normalRelief` 只控制贴膜法线，不能修改 GraphicsLib 全局设置，也不要卸载共享资源。

### 必须遵守

- `ShieldProfile` 写成 `static final`，只建一次。profile ID、`modifierId`、资源路径都加接入方前缀。
- `attach` 返回 null / `isSelected` 为 false / `registerVisual` 返回 false 时，**立即返回**，不加监听器、不改属性、不建 UI、不隐藏原版盾。
- 不要给已接入的船再加 `filmshield_surface`，它也是参与者，会参与竞争。
- 不要为同一只船插同时启动旧护盾脚本和前置控制器。
- `FilmShield.find(ship)` 返回已登记的标准控制器；纯视觉接入用 `FilmShield.visual(ship)` 查询。改开关、强转、`detach` 之前先核对 `controller.getHullmodId()` 或 profile ID。
- `FilmShield.detach` 不会还原原版护盾参数（盾角、半径、颜色、绘制开关）。不要在运行时热拆在场舰船；要改装配就重建舰船。
- 选择在舰船创建时按 `ShipVariantAPI.getHullMods()` 顺序确定（含 builtIn，跳过 suppressed）；不是 mod 加载顺序，也不是装配界面的显示顺序。战斗中改船插列表不会热切换。
- 原版模式（`NATIVE_SHIELD`）遇到无原版护盾的船只记警告、返回不起作用的控制器；无原版护盾的设计用 `EXTERNAL`。
- 原版盾角非 0 时，打在原版盾上的命中（`shieldHit=true`）由原版结算，贴膜不重复加幅能，`ShieldHooks` 也不会被调用。
- 渲染相关开关（`shouldRender`、`data/config/filmshield.json`）只能关画面，不能关防御。

### 接入后自查

- [ ] `mod_info.json` 依赖版本是 `1.2.1`
- [ ] 接入方 jar 里没有 `org/moci/filmshield/`
- [ ] 船插类实现了 `FilmShieldProvider`，`hull_mods.csv` 的 `script` 列指向它
- [ ] 所有副作用都在选择判断之后
- [ ] ID 都带接入方前缀
- [ ] 进游戏后 `starsector.log` 里有 `[FILMSHIELD_RENDER]` 的 `path=shader`；出现 `[FILMSHIELD_SHADER]` 编译/链接错误或 `path=fixed_pipeline` 时先查显卡与 `enableShaders`
- [ ] 实机至少看：开关盾、过载/排幅、受击、多只贴膜盾同船时的优先顺序

参考代码：`examples/ExternalControl.java.txt`（外控与纯视觉）、`examples/MociIntegration.java.txt`、`examples/RedStripeIntegration.java.txt`（可编译的完整船插）。

## 第二部分：修改本仓库

### 构建与测试

```powershell
./build.ps1      # Maven 编译 + 合约测试 + 渲染诊断测试，产出 jars/FilmShield.jar
./package.ps1    # 构建并打发布包 releases/Moci的贴膜盾前置-<version>.zip；已构建过可加 -SkipBuild
```

需要 JDK 17、Maven，以及放在 `-LibDirectory`（默认上级 `lib/`）里的 `starfarer.api.jar`、`lwjgl.jar`、`lwjgl_util.jar`、`LazyLib.jar`、`Graphics.jar`、`log4j-1.2.9.jar`、`json.jar` 和仅用于编译设置接口的 `LunaLib.jar`。运行时 LunaLib 仍为可选。这些第三方文件、编译产物和发布包都不进 git。测试在 `tests/`，只用游戏接口替身，不需要启动游戏。

使用 OpenGL 3.3 实例化时，`FilmShieldParts` 收集部件，`FilmShieldBatch` 提交各通道，`filmshield_parts.*` 和 `filmshield.*` 一起分发。后者用 `FILMSHIELD_BATCH` 宏区分实例和逐舰输入。材质不同不能重排半透明精灵，形状可能重叠时不能共享模板编号。保留每 512 纹素对应的世界范围和逐舰回退。驱动验证在构建后运行 `./tests/check-render.ps1 -GameRoot <0.98a 游戏根目录>`。

### 旧版方法兼容

贴膜盾是多个 Mod 共用的前置。升级时尽量让旧接入方的 JAR 无需重新编译即可继续运行，旧源码也能原样编译。

- 保护 `org.moci.filmshield.api`、`FilmShieldHullmod` 的继承与覆写入口，以及 `FilmShieldController` 等供接入方直接使用的方法。保留原包名、类名、方法名、参数类型与顺序、返回类型、可见性和静态或实例调用方式。
- 同一 API 主版本内不得改变已有方法的含义。新功能优先增加重载或新方法。需要改名或调整参数时，保留旧签名并转调新实现，沿用旧默认值、返回含义和回调时机。弃用时用 `@Deprecated` 和 Javadoc 标明替代入口。给 `ShieldHooks`、`ShieldVisual` 等外部实现的接口增加方法时必须提供兼容的 `default` 实现。
- 重构私有方法前，搜索已知接入方和回归脚本中的直接引用及反射字符串。能迁移的调用改走公开入口，暂时无法迁移且确有外部依赖时尽量保留转发方法。新测试优先通过公开入口验证实际行为。
- 改动接入接口时，对照旧版正式发布的 JAR，分别验证旧接入方源码能用新版编译、用旧版编译的接入方能直接在新版运行。执行受影响的方法并核对结果，记录验证版本和未覆盖项。
- 确实无法兼容时，先说明受影响的旧签名、接入方和迁移方案。破坏性改动必须提升 API 主版本 `FilmShield.API_VERSION`，并更新[接入与兼容说明](接入与兼容说明.md)和版本记录。

### 规则

- **着色器**（`data/shaders/*.frag|*.vert`，`#version 110`）：
  - 整个文件只用 ASCII，**注释也不能有中文**，否则 NVIDIA 驱动编译失败、特效整段不显示。
  - 能写成乘法就不用除法：除以常数写成乘倒数；变量除数重复用到时先算一次倒数。
  - 比较距离用平方（`dot(v, v) < r * r`），只有距离本身参与线性计算时才 `sqrt`。
  - 改完要用真实显卡驱动编译、链接一遍；浏览器 WebGL 能编译不代表 NVIDIA 能过。
  - 着色器里用到的 uniform 不能被优化掉，否则 Java 侧取不到位置会走降级。
- **每帧代码**（`advance`、渲染）：同样遵守乘法代替除法、距离用平方；不在每帧分配大对象；GL 资源只在渲染回调里创建，并在失效时重建。
- **伤害逻辑**：行为改动要同步改合约测试；数值换算的说明在 README 的“可扩展点与约束”一节。
- **版本**：`mod_info.json` 的 `version` 决定 jar 名和发布包名；改版本时同时改 README、`接入与兼容说明.md`、`使用说明.md` 里的版本号和依赖示例。
- **文档**：用户可见的改动写进 README 的版本小节和 `CHANGES.md`；验证结果写进 `VALIDATION.md`，没在游戏里实测的要写明“未实机验证”。接口或用法变了，同时更新 `使用说明.md` 和本文件。
- **发布包**内容由 `package.ps1` 的清单决定；新增要随包分发的文档需要加进清单。
