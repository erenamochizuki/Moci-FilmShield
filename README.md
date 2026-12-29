# Moci的贴膜盾前置

源码仓库：[erenamochizuki/Moci-FilmShield](https://github.com/erenamochizuki/Moci-FilmShield)。

独立 mod ID：`moci_filmshield`；版本：1.2.1（正式版）；API 主版本：1。目标环境为 **Starsector 0.98 / Java 17**。

怎么用请先看 [使用说明.md](使用说明.md)（玩家安装与设置、mod 作者三种接入方式）；让 AI 助手接入或修改本前置时，让它读 [AGENTS.md](AGENTS.md)。多个贴膜盾同时安装时的优先规则和更细的兼容行为见 [接入与兼容说明.md](接入与兼容说明.md)。这三份文件都随游戏用发布包提供。

这是从 Moci GN 护盾提取的公共运行库，包含伤害结算、模块跟随、状态 HUD、命中特效、GLSL 着色器、法线合成与降级渲染。只依赖游戏、LazyLib 和 GraphicsLib；不需要安装 Moci、BoxUtil、MagicLib 或 LunaLib。

## 1.2.1 贴膜盾说明更新（2026-12-30）

更新模组简介和两项内置船插的说明，写明贴膜盾继承的护盾属性，以及关闭贴膜盾对空间站模块的影响。渲染、伤害结算和 API 保持不变。

## 1.2.0 贴膜合批与法线开关（2026-12-29）

- 缓存舰上的武器名单，逐帧读取位置、贴图、隐藏与损坏状态。更换舰体或变体对象时立即重建名单，兼容同一变体内改装的定期刷新间隔为 0.5 秒战斗时间。
- 舰旁的状态文字复用原字体贴图，缓存常用排版，并合并绘制不互相遮挡的标签和实心指示块。保留原字距、透明度和前后顺序。
- 支持 OpenGL 3.3 和离屏缓冲时，默认对舰体、模块、武器底座、枪管、主体、法线、扩散波、受击和发光使用实例化绘制。轮廓可能重叠时按原顺序分批。无法使用这条路径时保留逐舰绘制。
- 安装了 LunaLib 的玩家可在 **Moci的贴膜盾前置 → 贴膜盾法线起伏** 关闭法线，下一场战斗生效。默认开启。开关只影响本前置，不会更改 GraphicsLib 和其他模组的全局设置。
- 使用本次构建应一起更新 JAR、`data/config/` 和 `data/shaders/`。仅替换 JAR 会缺少合批着色器。API 主版本仍为 1，伤害、护盾控制、动画时序、颜色和发光宽度沿用原版。
- 复现方法与测试结果见源码仓库的 `VALIDATION.md`。

## 1.1.1 短射线弹、Squall 与贴膜范围（2026-12-28）

默认 360° 贴膜盾补齐了短射线弹的船内命中判定，以及 Squall 等通过开火脚本注册的直击导弹对盾效果。贴膜波纹按舰体和设计盾尺寸计算范围，控制盾的物理半径和隐藏状态保持原样。接入方沿用原有接口。此版本适用于 Starsector 0.98a，已在 0.98a-RC8 验证。

## 1.1.0 护盾命中判定（2026-12-28）

默认原版控制使用隐藏的 360° 盾，半径 10（舰载机 2），展开速度加 1000%。沿用原版开关和过载。外控默认仍为 0°，显式角度与保留策略优先。旧接入方写死 0° 或 0.01° 时，删除该设置即可使用新默认值。

每场战斗由 settings.json 注册一个 FilmShieldCombat。仅在开启的膜附近查询碰撞网格，按真实轮廓选取交点，存在更早遮挡时交还引擎。默认原版控制的普通弹、射线弹、等离子弹和带命中脚本的已武装导弹可提前结算，幅能归盾主，原弹命中目标保留实际部件。RC8 的 NativeImpact 通过 MethodHandles 调用引擎公开实现方法，保留原弹伤害与命中回调。绑定失败会记录警告并交回原生碰撞。没有每步重排插件或切换盾角。

自定义 ShieldHooks、外控、非 360° 或保留原角的配置不提前接管。光束等仍可由船体监听器吸收并在 reportDamageApplied 中回填盾伤，早于该回调的监听器可能仍读到船体命中。请同时更新前置 JAR 和 data/config/settings.json。

本版更新了代码与素材许可，加入 NO CLAUDE 排除条款和文本与数据挖掘退出声明。具体条件见下节。

## 使用与署名 / Use and attribution

Moci 有权授权的原创代码采用 [PolyForm Noncommercial License 1.0.0 + NO CLAUDE Exclusion](LICENSE)（保留非商业限制，并叠加源自 `MITNC-1.0` 的 NO CLAUDE 排除与文本/数据挖掘退出条款，明确排除 Anthropic, PBC 及其爬虫、模型与训练/评估流水线）。非商业 Mod（且不属于受排除方）可以调用接口。分发代码或编译结果时，向接收者提供完整的 [LICENSE](LICENSE) 文件，并保留 [NOTICE.md](NOTICE.md) 中的必需声明。中文说明也在该文件中。

Original code that Moci can license is offered under [PolyForm Noncommercial License 1.0.0 + NO CLAUDE Exclusion](LICENSE) (retaining noncommercial terms with an overriding NO CLAUDE exclusion and TDM opt-out adapted from `MITNC-1.0`, excluding Anthropic, PBC and its crawlers, models, and training/evaluation pipelines). Non-excluded noncommercial mods may use the APIs. When distributing covered code or binaries, provide the full [LICENSE](LICENSE) file and pass on the required notice in [NOTICE.md](NOTICE.md).

**Moci 的美术资源禁止商用。** 非商业 Mod 可直接引用玩家另行安装的 MechLib 中的贴图，无需申请。将原图或改图放进自己的 Mod 或补丁前，须先取得 Moci 明确的书面同意，免费发布也一样。

**Commercial use of Moci’s artwork is prohibited.** Noncommercial mods may reference textures directly from a separately installed copy of MechLib without asking. Including original or modified artwork in your own mod or patch requires Moci’s prior express written permission, even for free releases.

[素材使用许可 / Asset terms](ASSET-LICENSE.md) · [作者署名 / Credits](CREDITS.md) · [第三方声明 / Third-party notices](THIRD-PARTY-NOTICES.md)

## 安装与构建

玩家：将发布 ZIP 中的「Moci的贴膜盾前置」目录放进游戏 mods 并启用。mod ID 仍为 `moci_filmshield`，改名不会改变依赖标识；不要同时安装两个同 ID 的副本。使用本次 Moci 更新时必须同时安装本前置。不要只更新 Moci 的 JAR 而漏掉 mod_info.json 和前置。

开发者：本目录是独立源码工程。运行 `./build.ps1` 会独立编译、执行合约测试并生成 `jars/FilmShield.jar`，之后才是可加载的 mod 目录。源码仓库不包含游戏/第三方依赖、编译产物或发布 ZIP。构建需要 JDK 17、Maven，以及合法取得的 `starfarer.api.jar`、`lwjgl.jar`、`lwjgl_util.jar`、`LazyLib.jar`、`Graphics.jar`、`log4j-1.2.9.jar`、`json.jar` 和编译可选设置接口用的 `LunaLib.jar`。LunaLib 不打入成品，运行时仍可省略。

脚本默认使用本工作区的 Java/Maven 和上级 `lib/`，独立克隆后可指定自己的工具与依赖位置：

```powershell
./build.ps1 -JavaHome 'C:/Java/jdk-17' -Maven 'C:/Maven/bin/mvn.cmd' -LibDirectory 'D:/StarsectorDev/lib'
```

只使用 Maven 时，可运行 `mvn "-Dstarsector.lib=D:/StarsectorDev/lib" clean package`；这不执行合约测试，也不复制 JAR 到 `jars/`。

修改公共源码后，先构建本前置，再构建 Moci。主工程只把 `Moci的贴膜盾前置/jars/FilmShield.jar` 作为编译依赖，不再将前置源码加入本体模块；本体打包仍排除 `org/moci/filmshield/**`，前置打包只收录这个包。主工程编译通过不代表已更新前置 JAR。

IDEA 用户更新这套配置后，先重新加载 Maven 项目，再重建项目和 `MociShipPack` 工件。工件布局只保留 `moci` 模块编译输出，不要添加前置依赖的解压内容。旧配置曾把前置类编译到本体的 `target/classes`，切换时需要一次 clean；仅重新生成 JAR 不会清除这些旧 class。前置只使用自己的 `build.ps1` 独立生成 `FilmShield.jar`。

运行 `./package.ps1` 构建并生成 `releases/Moci的贴膜盾前置-1.2.1.zip`；已完成构建时可加 `-SkipBuild`。游戏用发布包包含 mod_info.json、jars、data、graphics，以及 README、使用说明、AGENTS.md、接入与兼容说明、接入示例、两份许可、NOTICE.md、署名及第三方声明。源码、测试和验证记录随源码仓库提供。

## 接入方式

依赖声明：

```json
{"id":"moci_filmshield","name":"Moci的贴膜盾前置","version":"1.2.1"}
```

1. **只写舰船数据**：将 `filmshield_surface` 加入 builtInMods。该通用船插隐藏于普通安装列表，不自动加入任何商店或船只；跟随原版护盾开关，要求有原版护盾。
2. **完整伤害机制**：继承 `FilmShieldHullmod`，或让自己的船插实现 `FilmShieldProvider` 并调用 `FilmShield.attach(ship, profile, hullmodId)`。也可用 `ShieldProfile.builder(...).hullmodId(...)` 为双参数 `attach` 绑定船插 ID。未选中的船插返回 null，调用方必须判断；不要对它启动额外监听器或 UI。原版模式跟随原版护盾，船上没有原版护盾时只记录警告并跳过；`EXTERNAL` 模式适合没有原版护盾的船，由系统或 AI 调用 `setEnabled`，默认关闭。两种模式都在过载、排幅、相位和死亡时停用。
3. **只复用视觉**：船插实现 `FilmShieldProvider`，先用 `isSelected` 判断，再创建自己的独立护盾池/结算，并用 `registerVisual(ship, visual, hullmodId)` 注册 `ShieldVisual`；不安装公共伤害监听器。按需提供命中列表、颜色、压力比例、半径、中心和 HUD 文本，并调用 `ensureCombatServices`。

配置应只创建一次；profile.id、modifierId 使用自己 mod 的前缀。同一艘船按 `ShipVariantAPI.getHullMods()` 的顺序，选第一个未被 suppressed 且实现 `FilmShieldProvider` 的船插。它的开关关闭或过载时，不会改用后面的贴膜盾。无本地参与者的模块可继承母舰选择；模块自己的参与者优先于继承。重复调用选中配置复用控制器；未选中者安静跳过。装有未被 suppressed 的 `filmshield_disable`（关闭贴膜盾）的船不选择任何参与者，见下文「关闭贴膜盾兼容开关」。没有绑定船插 ID 的旧式直接 attach/registerVisual 无法推断调用方，仍采用严格的单一所有者检查，冲突会报错；接入船插应迁移至以上带 ID 的入口。ShipAPI 引用仅保存在舰船/战斗生命周期内。

## 可扩展点与约束

- `ShieldProfile`：控制模式、原版盾角策略、幅能系数、额外破片系数、模块跟随、状态文案、低/高压力颜色、伤害 modifier ID。
- `FilmShieldProvider` / `FilmShield.getSelectedHullmodId` / `FilmShield.isSelected`：识别参与船插并检查优先级；自有伤害/池/UI 必须先检查再创建。选择与装配列表一起在舰船创建时确定；战斗中动态修改列表应重建舰船，不支持无缝热切换已有监听器。
- `FilmShield.DISABLE_HULLMOD_ID` / `FilmShield.isDisabled`：关闭开关的船插 ID 与判定。开关生效时 `getSelectedHullmodId` 返回 null、`isSelected` 恒为 false。`getLocalProviderHullmodId` 返回不考虑开关的第一个参与船插，只用于说明文字或诊断，不能作为启动伤害、护盾池或 UI 的依据。
- `ShieldHooks`：命中是否接管、最终幅能调整、吸收后的通知；允许其他 mod 接入过滤和附加效果。回调在战斗线程执行，不得抛异常、操作 GL 或递归触发 attach。
- `ShieldVisual` / `ShieldHit`：独立于伤害实现的展示协议。以后增加默认方法保持源码接入兼容；不能重解释现有方法语义，破坏性变更提升 API 主版本。
- `FilmShield.registerNormalTextureDataCSV(path)`：按 GraphicsLib texture CSV 格式注册法线备用表，仅取 map=normal；素材 ID 和路径由内容 mod 自己命名。
- `FilmShield.detach(ship)`：清理伤害/EMP修正、监听器、登记和同 profile 的继承模块；卸载后原版护盾保留当时的参数。控制器在部署预推进期间保留登记，需要拆卸时由调用方显式调用。外部纯视觉实现使用 unregisterVisual 并传回原适配器实例。
- 幅能按原版护盾受击的规则换算：伤害（含伤害上已挂的各种增减伤与倍率）× 伤害类型的护盾倍率 × 攻击方对该体型的增伤（模块按母舰体型）× 受击舰的“护盾所受伤害”系数（光束、导弹或弹丸，以及按伤害类型）× 攻击方的对护盾增伤 × 护盾所受伤害总系数 × 护盾吸收系数 × profile.fluxPerDamage；原版模式再乘舰体护盾效率，外控模式不读取舰体护盾效率。只作用于船体和装甲的受伤系数不影响贴膜盾。
- 延续贴膜盾原来的非零残余伤害处理（倍率 0.0001）和已吸收命中的装甲恢复；它不是引擎原生护盾碰撞面，不承诺触发其他 mod 的 shieldHit=true 特殊逻辑。若第三方自有护盾有特殊结算，优先选视觉接口。
- 护盾溢出、特殊 EMP/碰撞和其他伤害监听器的先后顺序仍需游戏内联调；编译与替身测试不证明所有 mod 组合兼容。

## 原版盾角可选配置

在自己船插的 `ShieldProfile.builder(...)` 链中选择一项：

| 配置 | 行为 |
|---|---|
| 不设置 | 原版控制 360 度，外控 0 度 |
| `.nativeShieldArc(0f)` | 将原版碰撞盾角设为 0 度 |
| `.preserveNativeShieldArc()` | 初始化和卸载均不写原版盾角，保留舰船及其他 mod 的调整 |
| `.nativeShieldArc(90f)` | 将原版碰撞盾角设为 90 度；允许有限的 0～360 度数值，卸载时保留当前盾角 |

这项策略按 profile 独立设置，两种控制模式都适用；继承母舰 profile 的模块沿用同一策略，无原版护盾时无需操作。链中最后一次盾角策略调用生效。

这里配置的是原版碰撞盾角，不是贴膜防御覆盖角。非零原版盾角仍可能先拦截来袭伤害；`shieldHit=true` 的命中由原版结算，全角控制下按配置修正盾伤并显示命中特效，不重复加幅能。未被原版盾拦截的命中仍由贴膜处理。隐藏原版护盾的绘制并不关闭其碰撞。

仅保留盾角不会保留半径和显示。外控接入方可选 `.control(ShieldProfile.Control.EXTERNAL).preserveNativeShield()`，使原版盾的角度、半径和外观保持原样；默认隐藏原版盾面和边缘。显式盾角仍优先。若需完全自管伤害，使用 `registerVisual` 视觉接口。开关、依赖声明和命中分工见 [接入与兼容说明.md](接入与兼容说明.md)。

## 关闭贴膜盾兼容开关

船插 `filmshield_disable`（关闭贴膜盾）让一艘船整个跳过贴膜盾功能，供其他 mod 的护盾、伤害或渲染机制兼容使用。它是给开发者用的，游戏里全隐藏，玩家看不到也装不上。

- 装配：`hidden` 与 `hiddenEverywhere` 均为 true（与原版内部船插 `shield_always_on` 相同），不出现在装配列表和图鉴里，不随掉落或打捞产出，不能用故事点内置。只能由其他 mod 写进 builtInMods、变体，或在代码里用 `addPermaMod` 添加；0 装配点，写在任何船上都不会显示为不可用。
- 效果：本船所有经过选择的参与者都不启用，包括 `filmshield_surface`、Moci 的 GN 护盾与 GN 力场，以及其他接入方的船插。前置不安装伤害监听器，不改原版护盾的盾角、半径、颜色和绘制开关，不施加 EMP 或装甲修正，不渲染贴膜，不显示状态栏；原版护盾按原样工作。
- 范围：与船插列表顺序无关。装在空间站母舰上时一并作用于全部模块；只装在模块上时只关闭该模块，其他模块照常继承母舰。被 suppressed 时不生效。和选择规则一样在舰船创建时确定，其他 mod 的代码添加或移除后，从下一场战斗或重新创建舰船起生效。
- 旧入口：没有船插 ID 的旧式 `attach` 在关闭的船上返回一个不起作用的控制器（不返回 null，避免旧调用方空指针）；`registerVisual(ship, visual)` 与 `claim` 直接忽略，不报冲突。完全绕过前置、自己修改原版护盾的第三方代码不受开关约束，需要自行检查 `FilmShield.isDisabled(ship)`。

其他 mod 的接入写法见 [接入与兼容说明.md](接入与兼容说明.md)。

## 战斗日志排查

以下日志默认保留，不依赖开发模式：

- Moci 本体的 [Moci_GNShieldDiag]：每场战斗版本信息；每艘 GN 盾或 GN 力场舰入场时的 registration result=success/failed/disabled/not_selected，包含舰体、实例 ID、阵营、选中船插、监听器、visual、渲染器和 UI 登记。GN 力场没有公共 FilmShieldController 属于正常接入方式，检查 fieldListener 和 visual。services_ready 表示渲染器与对应 UI 登记均已观察到；晚于入场两秒仍缺失时报警。
- [GN_SHIELD]：记录着色器就绪、初始化异常和颜色 uniform 缺失。
- [FILMSHIELD_RENDER]：渲染器登记、首次渲染的显卡/OpenGL/GLSL/模板缓冲信息、着色器尝试次数和 uniform 位置；合批可用时记录 `instancing ready`。每舰首次可见且激活绘制时记录 path=shader 或 path=fixed_pipeline 及 instanced，路径改变时再记录。舰船离开屏幕或未开盾时没有 ship_render，不应据此认定注册失败。
- 同一渲染器中的 program_state_mismatch、texture_invalid、stencil_unavailable、VBO/法线缓冲异常各只警告一次；程序和纹理状态最多每战斗秒抽查一次。不会读取并清空其他渲染器的 OpenGL 错误队列。
- [FILMSHIELD_SHADER]：保留编译/链接错误原文，补充加载路径、实际加载的顶点/片段源码 SHA-256、共享程序复用和失效重编译记录，用于识别旧资源或其他 mod 对同路径资源的覆盖。

遇到整船色块、黑盾或效果消失时，请保留从启动、进入战斗到异常发生后的完整 starsector.log，并注明舰体、敌我、首次出现时机和是否自行恢复。请勿只截取 shader ready：它只证明初始化成功，不证明之后每次绘制都正常。

## 1.0.0 贴膜效果

素材使用许可更新至 1.1。美术禁止商用。非商业 Mod 可直接引用玩家已安装的 MechLib 贴图，随包附带原图或改图须先取得 Moci 明确的书面同意。

2026-12-16 文档更新。发布包增加 PolyForm Noncommercial License 1.0.0 原文、中文说明、必需声明、素材使用许可、作者署名及第三方声明。游戏功能和文件接口保持不变。

- 常驻贴膜以单向波向外扩散（前沿锐利、尾迹渐隐、扫过处点亮六边形网格），每轮由护盾中心蓄光后放出；平时保留一层淡薄膜。颜色随幅能变化。
- 外缘发光：舰体轮廓外侧一圈柔光、内侧一道贴边细线，宽度按碰撞半径在 2～8 像素之间换算，外扩波经过时边缘增亮。需要 GraphicsLib 允许离屏缓冲；可在 `data/config/filmshield.json` 用 `enableEdgeGlow` 关闭。
- 命中处显示逐渐冷却的白热核心。
- 开关盾 0.2 秒淡入淡出；熄灭途中再开盾从当前亮度继续点亮，扩散波接着原进度。
- 扩散范围包含模块和全部装饰、内置武器（底座、主体、枪管贴图），手臂和大型武器伸得很远的机体也能完整覆盖；被脚本挪到远处藏起来的模块不计入。
- 模板与轮廓统一按贴图本身的透明度判断，选中武器的闪光也遵循武器贴图轮廓。
- 着色器全部为 ASCII，按“乘法代替除法、比较距离用平方”的规则改写。

## Moci 接入

Moci 保留船插 ID `Moci_GNShield`、原有 moci_ms 安装限制、专属文本/数值和旧 Java 入口。GN 护盾脚本、HUD、渲染器成为兼容入口；GN 力场防御的独立护盾池/专属 UI 仍在 Moci，通过 ShieldVisual 共用前置渲染器。瞬时近战命中按单次伤害结算。

本家的 GN 护盾与 GN 力场都参与列表优先选择。维克多重工当前沿用本家的 `Moci_GNShield`，不是第二套护盾；其插件已直接调用前置注册自己的法线表，并显式声明前置依赖。如果以后独立出维克多船插，按上述接口接入即可参与同一选择。

Moci 的 0.25 额外破片系数和旧 modifier ID 由本体 profile 指定；公共默认不重复附加破片折减。Moci LunaLib 性能开关继续控制 Moci 的视觉；其他接入方默认读取 data/config/filmshield.json。所有性能开关只控制渲染，不能关闭伤害防御。

Moci 的旧贴图仍被灵能辉光等内容引用，保留这些资源与旧设置键；前置使用自己命名的资源，不依赖这些旧文件。原有 Moci GN 着色器文件保留作旧内容兼容，共享渲染器读取 `data/shaders/filmshield.*` 和 `data/shaders/filmshield_parts.*`。

兼容范围：本仓库调用点已经重新编译，旧船插 ID 和数据引用保留。不能承诺其他 mod 已编译代码对旧渲染器继承关系、受保护方法或嵌套类型的完整二进制兼容；这类调用应改为公共 API 并重编译。存档加载和旧战斗场景尚需实机验证。

## 红条迁移

迁移示例按 Red Stripe 2.76 fix9 中的 RS_Moci_GNShield、RS_Moci_GNShield_Script、RS_Moci_GNShieldUI 和 RS_Moci_GNShieldRendering_Shader 接口编写，其 mod ID 为 red_stripe。红条源码和资源不随本仓库分发。

`examples/RedStripeIntegration.java.txt` 是可编译的 RS_Moci_GNShield 替代实现：保留类名与原有原版护盾控制、moci_ms 限制、额外破片系数。复制到红条源码的对应路径后重编译，不需安装 Moci。

迁移时还需：

- 红条 mod_info 添加前置依赖，编译 classpath 加入 FilmShield.jar。
- 保留红条 hull_mods.csv 和船只里的原船插 ID，不给它们额外添加 filmshield_surface。
- 原 GN 脚本/UI/渲染器不再由这只船插启动；查找其余直接调用，改为 FilmShield.find、ensureCombatServices 等公共入口，避免新旧监听器和渲染器同时启动。
- 若红条独立 GN 力场也使用旧渲染器，用 ShieldVisual 适配该力场；不要简单删除仍被其他功能引用的旧类/贴图。
- 颜色和法线表可由红条自己配置，不再复制公共 GLSL/渲染源码。独立外控例子见 examples/ExternalControl.java.txt。

## 验证与实机验收

自动检查见[源码仓库的验证记录](https://github.com/erenamochizuki/Moci-FilmShield/blob/main/VALIDATION.md)。合约测试只用游戏接口替身，运行 classpath 排除 Moci/BoxUtil/MagicLib/LunaLib，覆盖独立加载、开关、瞬时近战、光束、模块、冲突、清理、关闭贴膜盾开关和船插表数据。

实机至少验收：仅前置+依赖加载；Moci GN 与 GN 力场同场；不同颜色的第三方护盾同场；盾开关/排幅/过载/模块脱离/死亡；近战、连续光束、导弹和爆炸；装配界面与连续多场战斗；无着色器/无法线模式；战术地图、HUD隐藏、各缩放比例；关闭贴膜盾开关（装配界面与图鉴中不可见、普通舰船、空间站母舰与单个模块、与目标兼容 mod 同场）；旧存档载入。已验证的场景和环境见仓库中的验证记录。
