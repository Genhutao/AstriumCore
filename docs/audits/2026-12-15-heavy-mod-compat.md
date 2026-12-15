# 重型 Fabric/Forge/NeoForge 模组真实兼容审计（2026-12-15）

任务：task-175「重型 Fabric/Forge/NeoForge 模组真实兼容：主模组加载、初始化与加载后可用」（接手执行：mod-finish；另一队友 fabric-finish 交付 task-178 真实 intermediary 新树 + C++ 分发表）。
工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`（分支 `protocol-393-play-verifier`，基线 HEAD `7dcf286`）。
写域：`java/rt/src/com/mcchajian/rt/mod/**`、`java/rt/src/com/mcchajian/rt/mixin/**`、`tools/server-bench/screen_heavy.py`、本文件；未改 `native/**`、红石/命令/容器、fabric-finish 的生成器/新树；未 git commit/push。

## 0. 结论摘要

| 口径（19 个根模组，按 `screened.json` 的 `mod` 字段） | load | init | failed（全部 110 个发现模组） | mixin-targets | 证据 |
| --- | --- | --- | --- | --- | --- |
| 旧"派生 intermediary"树 + 旧表（table=2758）严格模式 | **19/19** | **0/19** | 95 / 43 / 52 | 25 | `build/mod-finish/screen-old-strict.log`、`build/heavy-pack/screen-5xux7gjp/` |
| 新真实 intermediary 树 + 新表（38054）**严格模式**（最终 Java，check59-fabric） | **19/19** | **0/19** | 95 / **51** / **44** | **118** | `build/mod-finish/screen-new-strict-v3.log`、`build/heavy-pack/screen-saip0mry/` |
| 新树 + 新表 **init-safe**（`MCCHAJIAN_COMPAT_INITSTUBS=1`，最终 Java） | **19/19** | **1/19**（roguelike） | 95 / **54** / **41** | **118** | `build/mod-finish/screen-new-initsafe-v2.log`、`build/heavy-pack/screen-gfw2sk13/` |
| 对照：lead 官方宿主 check59-fabric 两轮（相同树/表/参数，早一轮 Java） | 19/19 | 0/19（严格）/ 0/19（init-safe） | 严格 95/50/45；init-safe 95/52/43 | 118 | `build/heavy-pack/screen-46ynypc7/`、`build/heavy-pack/screen-1isydp2c/`、`build/lead-heavy-official-*.log` |

关键事实：

1. **映射错位类失败已清零**：旧树 19 根失败中 10 根为"缺 NMS 类"、4 根 ICCE、3 根 VerifyError、1 根缺方法、1 根缺字段；新树严格模式这五类全部消失（0 例），mixin-targets 由 25 升至 **118**。
2. **本轮新增的真实语义**（strict 与 init-safe 都启用，非占位）：Identifier、Component/MutableComponent、Registry、ResourceKey、BuiltInRegistries/Registries 字段惰性真实值、`Identifier.CODEC` 真实 DFU Codec、`class_151`（IdentifierException）真正 Throwable 化；新树实际命中 **404 方法**（明细 7 个类：`class_7924(141), class_2378(3), class_7923(192), class_2960(29), class_2561(16), class_5250(14), class_5321(9)`；日志 `classes=8` 是 8 次类改写记录，其中一类被加载/改写了两次）；此外 `class_151` 在加载时被整体重建为 `RuntimeException` 子类（3 个构造器；本次 heavy 路径未触发其加载）。
3. **发现并修复一个此前被掩盖的宿主绑定顺序缺陷**（check39/55/新表宿主全部可复现）：宿主 `bind_shadow` 用 JNI `FindClass("gen_nms/shadow/ShadowDispatch")` 取类时 HotSpot 先执行了 `<clinit>`，早于 `RegisterNatives`；`ShadowDispatch.<clinit>` 里 `nTableFingerprint()` 抛 `UnsatisfiedLinkError` 后把 `NATIVE_READY=false` 固化，导致之后所有 C 类方法都报 `C++ dispatch is not available`。本轮在 Java 侧增加**指纹校验后修复**（`RealShadowRuntime.repairDispatchBinding()`；native 指纹与 Java `TABLE_FINGERPRINT` 不一致时绝不伪造）：修复后日志 `[mod] dispatch-binding repaired bound (fingerprint=0x55807477f5213032, methods=38054, implemented=686, cppHandlers=233, javaNative=453)`，strict 的失败从"假性 dispatch unavailable"变为真实的未实现 handler/cannotDispatch。
4. **严格模式 19 根仍 0 init**，剩余阻断均为真实语义缺口（见 §6）：未实现 C++ handler 9 根、缺带参构造器 5 根、Codec 静态常量 null 2 根、BigGlobe AutoCodec 泛型 1 根、GlitchCore 1 根、其他 NPE 1 根。
5. **init-safe 是 opt-in 占位模式，不是真实玩法可用**：`MCCHAJIAN_COMPAT_INITSTUBS=1` 下 19 根中 **roguelike 1 根 init 成功**（全部模组 54 init / 41 fail），但注册表/对象/编解码值均为占位（见 §7），日志逐条标注 `compat-stub ... init-only`。`MCCHAJIAN_COMPAT_INITSTUBS` 默认关闭；`=0` 即严格模式。
6. 样例模组/插件回归（`build/plugin-mod-current`）与基线逐行一致（`build/mod-finish/sample-combined-check52.log` 对比 `combined.log`；`sample-mods-after-real.log` 对比 `sample-mods-check52.log`）。

## 1. 环境、宿主与复现

- 新树：`build/fabric-intermediary/classes-real-intermediary/`（6831 `.class`；4376 源全量 `javac --release 21` 0 error；`--enum-bridge-all` 320 个真 Java enum；详见 `docs/audits/2026-12-15-fabric-intermediary.md`）。
- 新表：`build/fabric-intermediary/cpp/`（`shadow_dispatch_table.h/.cpp`、`shadow_layout.h`；entries=38054、curated=686（C++ 233 + java_native 453）、`TABLE_FINGERPRINT=0x55807477F5213032`、`LAYOUT_FINGERPRINT=0x6BECA8462D450A65`；Java `ShadowDispatch.TABLE_FINGERPRINT` 一致）。
- 旧 named 树（仅作 `MCCHAJIAN_SHADOW_DIR` 的 named 侧）：`J:/MC-chajian/tools/codegen/gen-nms/classes-real-named`。
- 宿主：
  - 最终证据宿主：`build/lite-host/check59-fabric/final/mcchajian_host.exe`（lead 构建，新表；`[host] ShadowDispatch natives bound (22, table=38054)`）。
  - 本轮自建私有宿主（先于 check59 完成，用于定位绑定缺陷）：`build/mod-finish/check-fabric-newtable/final/`，构建命令
    `powershell -File scripts/build-native.ps1 -Preset msvc-x64-rel -ShadowDispatchTableDir build/fabric-intermediary/cpp -ShadowDispatchBuildDir build/mod-finish/check-fabric-newtable`。
  - 旧树基线宿主：`build/lite-host/check52/final/mcchajian_host.exe`（旧表 2758）。
  - 构建锁：`scripts/build-java-rt.ps1` 与 `scripts/build-native.ps1` 共用 `build/.locks/build.lock`；本轮 Java 构建均通过该脚本。最终 Java 构建完成于 **15:36:48**（`[java-build] ok`），晚于最后一次 Java 源码修改（15:36:14）；此后未再改 `java/rt/src/**`，两轮最终 heavy（15:37:14 / 15:37:34）与合成测试均使用该最终构建。
- 运行参数（`tools/server-bench/screen_heavy.py` 已透传三个 env，代码见该文件 72–83 行）：
  - `MCCHAJIAN_SHADOW_CLASSES=<new tree>`
  - `MCCHAJIAN_SHADOW_DIR=<old named tree>`（`--named-shadow`）
  - `MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=<new tree>`（`--intermediary-shadow`；当第一个位置参数 basename 为 `classes-real-intermediary` 时自动指向它）
  - init-safe 追加 `--init-stubs`（或 `ASTRIUM_INIT_STUBS=1`）→ `MCCHAJIAN_COMPAT_INITSTUBS=1`。
- 严格模式最终复现命令：

```bash
ASTRIUM_LITE=1 python -B tools/server-bench/screen_heavy.py \
  build/fabric-intermediary/classes-real-intermediary \
  build/lite-host/check59-fabric/final/mcchajian_host.exe \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --intermediary-shadow build/fabric-intermediary/classes-real-intermediary \
  --pinned
# init-safe：在尾部追加 --init-stubs
```

- 每次测试仍由 `LimitedHost` 限制 1 GiB Job Object + 4 核（`[limit] JobMemoryLimit=1024 MiB affinity=[0, 1, 2, 3]`）；每个单根测试 120 s 超时，全部 exit 0、输出含 `G1-OK`。
- 旧树严格基线复现命令：

```bash
ASTRIUM_LITE=1 ASTRIUM_INTERMEDIARY_SHADOW_DIR=J:/MC-chajian/tools/codegen/gen-nms/classes-real-intermediary \
python -B tools/server-bench/screen_heavy.py J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  build/lite-host/check52/final/mcchajian_host.exe \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named --pinned
```

## 2. 旧树严格基线（对照）

来源：`build/mod-finish/screen-old-strict.log`（staging `build/heavy-pack/screen-5xux7gjp/`），与交接前 `build/heavy-screen-aw-fix.log` 数值一致：large `discovered=110 skipped=15 loaded=95 initialized=43 failed=52 jar-errors=0 mixin-targets=25`；19 根全部 load、全部 init 失败。

| 旧树根失败类别 | 根数 | 根模组 |
| --- | --- | --- |
| 缺 NMS 类（旧 intermediary 映射错位） | 10 | artifacts、bigglobe、biomesoplenty(经 glitchcore)、fishofthieves、friendsandfoes、frostiful(经 cardinal-components-entity)、magic_vibe_decorations、moderner_beta、prefab、repurposed_structures(经 midnightlib) |
| `class_8710`/`class_1761$class_7704` 非接口 ICCE | 4 | farmersdelight、biomeswevegone/crittersandcompanions/graveyard（经 geckolib） |
| `VerifyError: Bad type on operand stack` | 3 | computercraft、decocraft、streamsreflowing |
| 缺方法 `class_2960.method_60655(String,String)` | 1 | roadweaver |
| 缺字段 `class_5198.field_24100` | 1 | roguelike |

交接前已落盘、本轮保留的加载器修复（未回退）：FABRIC_LOADER_VERSION=0.19.5、依赖 SemVer、Sponge Mixin 解析/`@Inject` 等、`Class::method` 入口点、FabricLoader API 面、真实 Fabric API 模块 child-first、Access Widener、CompatStubs。样例回归见 §8。

> 注：旧 named 树的 `ShadowDispatch` 指纹（`0xa01196fc15ac6d46`）与 check52 宿主表（`0xd8da03586edac212`）也不一致，旧树运行里 C 类派发同样不可用（本轮 `dispatch-binding` 修复如实输出 `not-repaired ... binding not repaired`，不伪造）；旧树 19 根的失败都发生在 C 派发之前（缺类/ICCE/VerifyError/缺方法/缺字段），因此基线口径不受影响。新树与 check59 的指纹一致（`0x55807477f5213032`），修复后派发真实可用。

## 3. 新真实树 + 新表：严格模式（strict）

来源：`build/mod-finish/screen-new-strict-v3.log`（staging `build/heavy-pack/screen-saip0mry/`；最终 Java 构建 + check59-fabric）。

- 单根集合：big-globe `loaded=39 init=27 failed=12 mixin=51`；cc-tweaked `43/31/12/40`；farmers-delight `38/26/12/47`；roguelikedungeons `38/26/12/39`；biomes-o-plenty `43/30/13/40`。
- large：`[mod] summary discovered=110 skipped=15 loaded=95 initialized=51 failed=44 jar-errors=0 mixin-targets=118`。
- 证据行：
  - `[mod] real-semantics rewritten-methods=404 classes=8 classes-detail=net/minecraft/class_7924(141),net/minecraft/class_2378(3),net/minecraft/class_7923(192),net/minecraft/class_2960(29),net/minecraft/class_2561(16),net/minecraft/class_5250(14),net/minecraft/class_5321(9)`
  - `[mod] dispatch-binding repaired bound (fingerprint=0x55807477f5213032, methods=38054, implemented=686, cppHandlers=233, javaNative=453)`
  - `[mod] fabric-api surface=42 classes events=19 generated=22 lifecycle-fired=0 loaders=named(11),intermediary(11)`；`[mod] fabric-hooks bound=20 state=named(events=10),intermediary(events=10)`
- 19 根：**load 19/19，init 0/19**。根失败类别：`native-handler-unimplemented` 9、`missing-ctor` 5、`null-codec` 2、`class-cast` 1、`unsupported-op` 1、`npe` 1。
- 全部 44 个失败模组类别：`cannotDispatch` 15、`native-handler-unimplemented` 11、`missing-ctor` 10、`null-codec` 2、`unsupported-op` 2、`missing-class` 1、`npe` 1、`other` 1、`class-cast` 1。

> 说明：`big-globe`/`cc-tweaked` 等单根集合 `initialized` 比 large 多（37 vs 33 等）是因为单根集合只含闭包 2 个 jar、没有 large 里其它根/依赖的交叉失败传播；19 个根在两种集合里均为 0 init。

## 4. 逐根对照表（strict vs init-safe，最终 Java + check59-fabric）

strict 来源 `build/heavy-pack/screen-saip0mry/`；init-safe 来源 `build/heavy-pack/screen-gfw2sk13/`。失败原因已截断，完整行见各 `large/screen.log`。

| 根模组（`mod` / slug） | strict load | strict init | strict 失败原因（类别 + 关键点） | init-safe load | init-safe init | init-safe 失败原因（类别 + 关键点） |
| --- | --- | --- | --- | --- | --- | --- |
| artifacts / artifacts | ✓ | ✗ | missing-ctor：`class_1826.<init>(class_1792$class_1793)`（`new Item(Properties)`） | ✓ | ✗ | missing-ctor：同一构造器（调用点改写未命中，见 §7.3） |
| bigglobe / big-globe | ✓ | ✗ | class-cast：`ClassCastException: builderb0y.bigglobe.config.BigGlobeConfig`（AutoCodec 泛型/反射，待查） | ✓ | ✗ | class-cast：同左 |
| biomesoplenty / biomes-o-plenty | ✓ | ✗ | unsupported-op：依赖 `glitchcore` 的 `GlitchCoreFabric.onInitialize()` 抛 `UnsupportedOperationException`（无 message） | ✓ | ✗ | unsupported-op：同左 |
| biomeswevegone / oh-the-biomes-weve-gone | ✓ | ✗ | native-handler：依赖 `geckolib` 的 `DataComponentType#builder()` 未实现 handler | ✓ | ✗ | npe：`real-shadow registry: value is null for ...`（geckolib 以未占位对象注册） |
| computercraft / cc-tweaked | ✓ | ✗ | missing-ctor：`class_5218.<init>(String)`（入口点类加载期） | ✓ | ✗ | missing-ctor：`class_243.<init>(double,double,double)`（Vec3；调用点改写未命中） |
| crittersandcompanions / critters-and-companions | ✓ | ✗ | native-handler：`geckolib` `DataComponentType#builder()` | ✓ | ✗ | npe：geckolib registry value null |
| decocraft / decocraft | ✓ | ✗ | native-handler：`Item$Properties#setId(ResourceKey)` | ✓ | ✗ | npe：`class_1299$class_1300.method_5905(ResourceKey)`（EntityType.Builder 占位为 null） |
| farmersdelight / farmers-delight-refabricated | ✓ | ✗ | native-handler：`SoundEvent#createVariableRangeEvent(Identifier)` | ✓ | ✗ | npe：`this.field_10647`（BlockState/Property 内部字段 null） |
| fishofthieves / fish-of-thieves | ✓ | ✗ | null-codec：`class_5699.field_41759`（Codec 常量）为 null | ✓ | ✗ | npe：`Collection.toArray()` on null（静态集合常量为 null） |
| friendsandfoes / friends-and-foes | ✓ | ✗ | native-handler：`TagKey#create(ResourceKey,Identifier)` | ✓ | ✗ | npe：`this.field_10647`（BlockState/Property 内部字段 null） |
| frostiful / frostiful | ✓ | ✗ | missing-ctor：依赖 `cardinal-components-entity` 加载期 `class_8710$class_9154.<init>(Identifier)` | ✓ | ✗ | npe：依赖链 `cardinal-components-entity` 内部 NPE（注册表/对象占位） |
| graveyard / the-graveyard-fabric | ✓ | ✗ | native-handler：`geckolib` `DataComponentType#builder()` | ✓ | ✗ | npe：geckolib registry value null |
| magic_vibe_decorations / magic-vibe-decorations | ✓ | ✗ | missing-ctor：`class_1761$class_7913.<init>(class_1761$class_7915, int)` | ✓ | ✗ | npe：`this.field_10647` |
| moderner_beta / moderner-beta | ✓ | ✗ | missing-ctor：`class_3545.<init>(Object,Object)` | ✓ | ✗ | unsupported-op（message 空，位于占位/未实现路径） |
| prefab / prefab | ✓ | ✗ | native-handler：`TagKey#create(ResourceKey,Identifier)` | ✓ | ✗ | npe：`BlockState#setValue` 返回 null（占位 BlockState/Property） |
| repurposed_structures / repurposed-structures-fabric | ✓ | ✗ | native-handler：`TagKey#create(ResourceKey,Identifier)` | ✓ | ✗ | unsupported-op（message 空） |
| roadweaver / roadweaver | ✓ | ✗ | null-codec：`class_2338.field_25064`（BlockPos.CODEC）为 null | ✓ | ✗ | npe：`codec`（占位 Codec 的某次调用返回 null） |
| roguelike / roguelikedungeons | ✓ | ✗ | native-handler：`FeatureFlagSet#of()`（构造器内） | ✓ | **✓** | — |
| streamsreflowing / streams-reflowing | ✓ | ✗ | npe：`class_2246.field_10369`（Blocks 静态常量）为 null → `BlockState` 调用 NPE | ✓ | ✗ | null-codec：`class_6862.method_40090(ResourceKey)` 返回 null（TagKey/Codec 链） |

## 5. 本轮修复点（写域内）

### 5.1 真实 Java 值语义（strict 与 init-safe 共用；非占位）

新增/修改文件：

| 文件 | 职责 |
| --- | --- |
| `java/rt/src/com/mcchajian/rt/mixin/RealShadowSemantics.java` | 影子类定义前改写器：只对真实 intermediary 树（同时存在 `class_2960/2561/5250/2378/7923/7924/5321/151`）生效；把值类高频方法体替换为对 `RealShadowRuntime` 的直线调用；另提供字段 public 放宽（`widenFields`）。旧"派生"树按类指纹跳过，避免同名不同类被误改。 |
| `java/rt/src/com/mcchajian/rt/mixin/RealShadowRuntime.java` | 运行期真实语义：Identifier 校验/拆分/哈希/比较/语言键/异常（`class_151` 可 catch）；Component 值表（literal/translatable/args/fallback/empty/keybind + 兄弟/append/样式记录）；Registry 内存数据 + JDK Proxy 句柄 + 注册/查询/键集；ResourceKey/Registries/BuiltInRegistries 惰性真实值；`Identifier.CODEC`（DFU `Codec.STRING.comapFlatMap`）；宿主绑定顺序修复 `repairDispatchBinding()`；init-safe 占位（Codec/静态字段）。 |
| `java/rt/src/com/mcchajian/rt/mixin/ShadowClassLoader.java` | 定义前：Access Widener → 字段 public 放宽 → 真实语义改写（仅真实树）→ CompatStubs（opt-in）→ init-safe 占位构造器注入（兜底）→ mixin 变换；定义后登记真实语义类（`RealShadowRuntime.registerClass`）。 |
| `java/rt/src/com/mcchajian/rt/mixin/InitSafeConstructors.java` | init-safe 兜底：按需注入占位构造器（忽略参数调 `this()`），日志 `compat-stub ... init-only`。 |
| `java/rt/src/com/mcchajian/rt/mod/ShadowFieldAccessRewriter.java` | 模组/真实 Fabric API 类定义前的字节码改写：`net/minecraft/class_*.field_*` 访问器化（BuiltInRegistries/Registries 惰性字段）；`Codec` 常量（strict 仅 `Identifier.CODEC` 真实；init-safe 其余用 DFU `unit(null)` 占位）；init-safe 带参构造器调用点改写与静态字段占位。 |
| `java/rt/src/com/mcchajian/rt/mod/ModClassLoader.java` | `findClass` 改为自读字节→`ShadowFieldAccessRewriter.rewrite`→`defineClass`；保留 `net.fabricmc.fabric.*` child-first 与 FabricApiStubs 兜底。 |
| `java/rt/src/com/mcchajian/rt/mod/ModLoader.java` | 启动时打印 `dispatch-binding ...`、`real-semantics ...` 与 init-safe `compat-stub ...` 证据行；reset 统计。 |
| `tools/server-bench/screen_heavy.py` | 透传 `MCCHAJIAN_SHADOW_CLASSES` / `MCCHAJIAN_SHADOW_DIR` / `MCCHAJIAN_SHADOW_DIR_INTERMEDIARY`；`--init-stubs`（或 `ASTRIUM_INIT_STUBS=1`）→ `MCCHAJIAN_COMPAT_INITSTUBS=1`；保留 `--pinned` 用法与输出格式。 |

真实语义覆盖（1.21.11 intermediary）：

- **Identifier `class_2960`**：`fromNamespaceAndPath/createUntrusted/withDefaultNamespace/parse/tryParse/bySeparator/tryBySeparator/tryBuild/withPath(String|UnaryOperator)/withPrefix/withSuffix/equals/hashCode/toString/compareTo/isAllowedInIdentifier/validPathChar/validNamespaceChar/isValidPath/isValidNamespace/assertValid*/toDebugFileName/toLanguageKey*/toShort*/` 共 29 方法；真实字段 `field_13353`(namespace)/`field_13355`(path)；非法输入抛真正 `class_151`（`IdentifierException extends RuntimeException`，可被模组 catch）；`Identifier.CODEC` 为真实 DFU Codec（`Codec.STRING.comapFlatMap`，解析失败返回 `DataResult.error`）。
- **Component / MutableComponent `class_2561` / `class_5250`**：`literal/translatable(String|String,Object[])/translatableEscape/translatableWithFallback/empty/nullToEmpty/keybind`；`getString()/getString(int)/tryCollapseToString/getSiblings/getStyle/plainCopy/copy/append(String|Component)/setStyle/withStyle(ChatFormatting|ChatFormatting[]|Style|UnaryOperator)/withColor/withoutShadow/equals/hashCode/toString`（16+14 方法）。文本/翻译键/回退/参数/兄弟节点为真实值；**Style 只记录 format/color token，不解析完整 Style 图/UnaryOperator 链**（`withStyle(UnaryOperator)` 记录为未应用算子，文本与兄弟保持真实）。
- **Registry `class_2378`**：`register(Registry, Identifier|String|ResourceKey, value)` 真实写入内存注册表（返回 value；重复 key 抛 `IllegalStateException`；value null 抛 NPE）；查询 `getValue/get/getOptional/containsKey/getKey/getId/getResourceKey/keySet/entrySet/registryKeySet/stream/key()/freeze()/getValueOrThrow` 对已注册条目返回真实值/键；`Holder`/Codec/tag 类方法显式 `UnsupportedOperationException`（不伪造）。
- **ResourceKey `class_5321` / Registries `class_7924` / BuiltInRegistries `class_7923`**：`create(ResourceKey|Identifier, Identifier)/createRegistryKey/identifier/registry/registryKey/isFor/cast/toString` 共 9 方法；`Registries.*` 141 个字段按真实注册表路径惰性建 `ResourceKey`；`BuiltInRegistries.*` 192 个注册表字段按 `field→注册表` 表（89 项来自 decompiled）惰性建真实 Proxy 句柄；表外字段回退 `minecraft:<field>` 标识。
- **`class_151`**：重建为 `extends java.lang.RuntimeException`（`()V`/`(String)V`/`(String,Throwable)V`），避免模组 `catch (IdentifierException)` 触发 VerifyError/无法捕获。

边界与未实现（明确清单，不伪造）：

- 真实原版注册表内容未 bootstrap：`BuiltInRegistries.X.getValue(minecraft:stone)` 等返回 null；只有模组经 `Registry.register` 写入的条目可见。
- `Holder`/`Holder.Reference`（`class_6880*` 为 ShadowBase 类/接口，无 C++ 分配无法构造）：`getOrThrow(ResourceKey)`/`wrapAsHolder`/`asHolderIdMap`/`byNameCodec`/`holderByNameCodec`/`prepareTagReload` 抛明确 UOE；`get(ResourceKey)` 返回 `Optional.ofNullable(value)`（值是 value 而非 Holder）。
- `Component.getContents()/visit/toFlatList/contains`、`Style` 完整语义、`Identifier.read(StringReader)`、`Identifier.STREAM_CODEC` 未实现（保持生成器原行为）。
- 非 Identifier 的 Codec 静态常量在 strict 下保持 null（`BlockPos.CODEC`、`class_5699.field_41759` 等）。
- 原版对象（Block/Item/BlockBehaviour.Properties/BlockState/Property/EntityType.Builder/SoundEvent/TagKey/FeatureFlagSet/DataComponentType.Builder/...）没有真实实现；需要它们的真实语义需 native curated handler 或值类实现（见 §6）。

### 5.2 字段访问：模组字节码 → 影子字段

- 新树生成器已把映射字段改为 `public`（fabric-finish）；`ShadowClassLoader` 仍做**防御性 public 放宽**（只放宽访问标志，不改存储/final），兼容旧树/未 public 的类。
- 实测旧问题：模组直接 `getstatic` 影子字段（19 根统计：`class_2246` 2434 次、`class_1802` 1041、`class_2350` 1027、`class_7924` 625、`class_7923` 344…）在旧 `private` 字段下会 `IllegalAccessError`；新树 + 放宽后全部可访问。
- 惰性字段：`class_7923`/`class_7924` 的 `getstatic` 被改写成 `getField_*`（由真实语义改写为惰性 Proxy/ResourceKey），避免读到 JVM 静态字段的恒 null。

### 5.3 宿主 JNI 绑定顺序缺陷（本轮新发现，已修）

- 现象：宿主打印 `ShadowDispatch natives bound (22, table=38054)`，但模组首个 C 类派发报 `UnsupportedOperationException: shadow: C++ dispatch is not available -- missing: native dispatch unavailable: java.lang.UnsatisfiedLinkError: 'long gen_nms.shadow.ShadowDispatch.nTableFingerprint()'`。
- 复现证据：`build/mod-finish/diag-old`（旧 named 树）在 check39/check55/check52 上均复现；`build/mod-finish/smoke-newtree-check55.log` 在新树上复现。**不是**重复类加载：`build/mod-finish/diagmods` 显示 `ShadowDispatch` 与宿主一样由 `AppClassLoader` 加载（`hash=1023892928`）。
- 根因：`ShadowMemory.nativeLoadStatus()` 在 `<clinit>` 期记录 `host prebind probe: native methods are not bound yet`，随后 `bound by host` —— 说明 JNI `FindClass` 先触发了类初始化；`ShadowDispatch.<clinit>` 在 `RegisterNatives` 之前执行 `nTableFingerprint()`，捕获异常后把 `NATIVE_READY=false`/`NATIVE_STATUS="unavailable"` 固化为静态终态；之后绑定成功也不再重试。
- 修复：`RealShadowRuntime.repairDispatchBinding()`（`ModLoader.start()` 开头调用，在模组类加载/入口点前）：先让 `ShadowMemory` 探针运行；若 `NATIVE_READY` 已 true 则不动；否则反射调用 native `nTableFingerprint/nTableSize/nImplementedCount/nCppHandlerCount/nJavaNativeCount`，**仅当 native 指纹 != 0 且 == Java `TABLE_FINGERPRINT`** 时用 Unsafe 改写 `NATIVE_READY/NATIVE_FINGERPRINT/NATIVE_STATUS`；指纹不一致则写回 mismatch 状态并返回 `not-repaired`（不伪造）。日志：`[mod] dispatch-binding repaired bound (fingerprint=..., methods=38054, implemented=686, ...)`。
- 建议的永久修复（不在本轮写域）：`native/src/host` 在 `RegisterNatives` 之后才触发 `ShadowDispatch` 初始化，或生成器让 `ShadowDispatch` 懒探测/每次 `requireNative` 重试；当前 Java 侧修复已使 check39/55/新表宿主全部恢复真实 dispatch（strict 与 init-safe 均生效）。

## 6. 严格模式剩余阻断清单（新树 + 新表，19 根 0 init）

全部为真实语义缺口，不是映射/类加载问题。按根模组：

| 类别 | 根模组 | 具体类/方法 |
| --- | --- | --- |
| C++ dispatch 未实现 handler（curated 686 / 38054） | geckolib 依赖链（graveyard、crittersandcompanions、biomeswevegone） | `net/minecraft/core/component/DataComponentType#builder()`（methodId 0x013C…） |
| 同上 | decocraft | `net/minecraft/world/item/Item$Properties#setId(ResourceKey)` |
| 同上 | farmersdelight | `net/minecraft/sounds/SoundEvent#createVariableRangeEvent(Identifier)` |
| 同上 | friendsandfoes、prefab、repurposed_structures | `net/minecraft/tags/TagKey#create(ResourceKey, Identifier)` |
| 同上 | roguelike | `net/minecraft/world/flag/FeatureFlagSet#of()`（构造器内） |
| 缺带参构造器（生成器只发 `()`/`(int)`/`(long)`） | artifacts | `class_1826.<init>(class_1792$class_1793)`（`new Item(Properties)`） |
| 同上 | computercraft | `class_5218.<init>(String)` |
| 同上 | frostiful（经 cardinal-components-entity） | `class_8710$class_9154.<init>(Identifier)` |
| 同上 | magic_vibe_decorations | `class_1761$class_7913.<init>(class_1761$class_7915, int)` |
| 同上 | moderner_beta | `class_3545.<init>(Object, Object)` |
| Codec 静态常量 null | roadweaver | `class_2338.field_25064`（BlockPos.CODEC）`.fieldOf(...)` NPE |
| 同上 | fishofthieves | `class_5699.field_41759` 为 null |
| 同上 | streamsreflowing | `class_2246.field_10369`（Blocks 静态常量）为 null → `BlockState` 调用 NPE |
| 其他 | bigglobe | `ClassCastException: builderb0y.bigglobe.config.BigGlobeConfig`（AutoCodec 反射/泛型；`build/heavy-pack/screen-saip0mry` 仅保留最短 message，完整栈待查） |
| 其他 | biomesoplenty（经 glitchcore） | `GlitchCoreFabric.onInitialize()` 抛 `UnsupportedOperationException`（无 message，疑为 C dispatch/值类未实现路径） |

全部 44 个失败模组中另有 `cannotDispatch` 15 例（生成器无法跨 ABI 的签名：`String`/数组/`Optional`/`List`/`Object` 返回或参数，如 `Direction#toString`、`BlockState#getValue`、`TagKey#create` 等）——这 15 例多为依赖/Fabric API 模块，是 strict 下 `cannotDispatch` 的诚实失败；想清零需要更多 Java 值类语义或生成器/ABI 扩展。

不在本轮可修范围、明确记录：
- curated C++ handler 仅 686/38054（fabric-finish 表；C++ handler 实现属 native/生成器写域）。
- 原版 `Blocks/Items/BlockState/Property/EntityType.Builder/DataComponentType.Builder/GameRuleCategory/TagKey/FeatureFlagSet` 等真实行为。
- AutoCodec 对 `class_2378` 泛型/类型参数的反射要求（lead 提示：`TypeReificationException: interface net.minecraft.class_2378 should not have type parameters`；新树 `class_2378` 是否带泛型或 `Registry` 代理类型触发，尚未修复；列入 BigGlobe 待查项）。
- `GlitchCore` 的 `UnsupportedOperationException` 无 message，待补栈定位；暂列未定位。

## 7. init-safe 模式（显式 opt-in；占位语义，非真实玩法）

启用：`MCCHAJIAN_COMPAT_INITSTUBS=1`（`--init-stubs`）。strict 下该开关为关，以下改写全部不生效。

### 7.1 结果（最终 Java + check59-fabric，`build/heavy-pack/screen-gfw2sk13/`）

- large：`discovered=110 skipped=15 loaded=95 initialized=54 failed=41 jar-errors=0 mixin-targets=118`。
- **19 根：load 19/19，init 1/19（roguelike / roguelikedungeons 完成 `onInitialize()`）**；另 18 根失败类别：`npe` 11、`unsupported-op` 3、`missing-ctor` 2、`class-cast` 1、`null-codec` 1。
- 证据行：
  - `[mod] compat-stub init-safe rewritten-methods=6719 classes=484`（init-only 兜底）
  - `[mod] compat-stub init-safe placeholder-fields=36`（如 `class_2246#field_10104/field_10369`、`class_2383#field_11177`、`class_2741#field_12508/12548`、`class_5198#field_24100`…）
  - `[mod] compat-stub init-safe placeholder-codecs=5`（`class_2338#field_25064` 等，DFU `unit(null)` 占位）
  - 构造器：调用点改写后不再需要注入占位构造器（`placeholder-ctors=0`）；仅当目标类无 `()V` 时退回 `InitSafeConstructors`。
- 对照 lead 官方一轮（较早 Java，`build/heavy-pack/screen-1isydp2c/`）：95 / 52 / 43，19 根 0 init；本轮新增的调用点构造器改写 + 静态字段占位使其变为 95 / 54 / 41，roguelike 1 根 init。

### 7.2 机制（全部仅 init-safe 生效，日志标注 `init-only`）

1. **CompatStubs**（既有）：把影子类里直接调用 `ShadowDispatch` 的方法体替换为安全默认体（void 无操作、基本类型 0、同类型参数/this/无参构造成占位对象），本次命中 6719 方法 / 484 类。
2. **带参构造器调用点改写**（`ShadowFieldAccessRewriter`）：`NEW X; DUP; <args>; INVOKESPECIAL X.<init>(desc)V` → 保留 `NEW/DUP` 与实参求值（副作用不丢），压入 `POP/POP2` 丢弃实参后调 `X.<init>()V`；对抽象/接口/枚举或不含 `()V` 的类不改写（真实 `NoSuchMethodError` 保留）。用于 `new Item(Properties)`、`new Vec3(...)`、`new Block(...)` 等占位对象分配。
3. **静态字段占位**：影子树里恒 null 的静态常量（`Blocks/Items/SoundEvents/...` 对象）在读取处按声明类型构造占位（枚举取 `values()[0]`、具体类无参构造、Identifier 用 `minecraft:placeholder`），同字段稳定同一对象；枚举类自身常量不替换。命中 36 个字段。
4. **Codec 常量占位**：`Identifier.CODEC` 用真实 DFU Codec（两模式）；其余 `Codec`/`MapCodec` 静态常量在 init-safe 用真实 DFU `MapCodec.unit(null)`（及其 `.codec()`）占位，支持 `fieldOf/xmap/comapFlatMap/listOf` 等构造期链式调用；命中 5 个字段。
5. **真实语义**（§5.1）在 init-safe 同样生效：例如 `Registry.register` 仍真实写入内存注册表、Identifier/Component 仍真实值语义——但注册的 value/占位对象不是真实 MC 对象，注册表查询看不到原版条目。

### 7.3 init-safe 仍失败的真实原因（不掩盖）

- **调用点改写未命中 2 例**：`class_1826.<init>(class_1792$class_1793)`（artifacts）与 `class_243.<init>(double,double,double)`（computercraft）仍报 `NoSuchMethodError`。原因：`hasUsableNoArgCtor` 在改写时通过父链 `Class.forName(owner,false,parent)` 探测目标类失败或认为不可实例化（未进一步深挖；`class_1826`/`class_243` 在其它路径可正常 new）。列为残余缺口。
- **NPE 30 例（根 11）**：占位对象的内部字段仍为影子默认值（如 `class_2689.field_10647`、`BlockState#setValue` 返回 null、`EntityType.Builder` 占位为 null、`BlockState/Property` 占位不完整、静态集合常量 null、`real-shadow registry: value is null`（geckolib 注册的 value 解析为 null））。这些是"对象为占位"的必然结果，不属于真实玩法可用。
- **unsupported-op 5 例**：`GlitchCore`/`RepurposedStructures`/`ModernerBeta` 走到未实现路径抛空 message 的 `UnsupportedOperationException`（未定位；属占位/值类缺口）。
- **BigGlobe**：同 strict 的 `ClassCastException BigGlobeConfig`。
- **streamsreflowing**：`class_6862.method_40090(ResourceKey)` 返回 null（TagKey/Codec 链），占位 Codec 不覆盖该方法的返回值。

## 8. 样例模组 / 插件回归

- 样例目录：`build/plugin-mod-current/mods`（mymod= Fabric、forgeexample/forgeruntime=Forge、neomod=NeoForge、clientmod=client-only 跳过）与 `build/plugin-mod-current/plugins`（DemoPlugin、DemoGradle、WorldHashProbe）。
- 命令（cwd=`build/plugin-mod-current`，check52 旧树/旧表）：
  `MCCHAJIAN_SHADOW_CLASSES=J:/MC-chajian/tools/codegen/gen-nms/classes-real-named ASTRIUM_LITE=1 ../../build/lite-host/check52/final/mcchajian_host.exe 40 --fast --no-probe --classes "<abs rt>;<abs demo>" --mods mods --plugins plugins --store-attach world/region --store-area 4 --mc-version 1.21.11`
- 结果（`build/mod-finish/sample-combined-check52.log`，改动前 `sample-mods-check52.log`，改动后 `sample-mods-after-real.log`）：
  - `[mod] summary discovered=5 skipped=1 loaded=4 initialized=4 failed=0 jar-errors=0 mixin-targets=1`；mymod/forgeexample/forgeruntime/neomod 均 init；`[forge] runtime-summary forge-mods=2 neoforge-mods=1 ...`。
  - 与 `build/plugin-mod-current/combined.log` 归一化 diff 仅剩环境差异（lite workers、路径分隔符、`manifest bytes`、`generated=11` vs 旧 13、nTable 日志行），业务输出逐行一致；`[bukkit.json] {"listeners":5,"dispatched":0,"cancelled":0,"exceptions":0}`、`G1-OK` 一致。
  - 改动后 `sample-mods-after-real.log` 与 `sample-mods-check52.log` 归一化 **零 diff**（19 根/依赖真实树不涉及 named 样例路径，真实语义按树指纹仅在真实 intermediary 树启用）；最终构建的 `sample-mods-final.log` 同样 `loaded=4 initialized=4 failed=0 mixin-targets=1`、`G1-OK`，仅多一行如实的 `[mod] dispatch-binding not-repaired unavailable (...; binding not repaired)`（旧 named 树与 check52 表指纹不一致，样例不调用 C 派发故无影响）。
- 合成端到端测试（真实语义 + 字段访问 + 构造器占位 + 异常类型）：`build/mod-finish/mini-test/`，`build/mod-finish/mini-test.log`（strict：`MINI-MOD-OK checks=65`；`field-refs-rewritten=8`；`real-methods=80 real-classes=8`）与 `build/mod-finish/mini-test-initsafe.log`（`MINI-MOD2-OK placeholder-ctor`；`placeholder-ctors=1`）。

## 9. 限制与未实测（必须与结论一起读）

1. **init-safe 不是真实 Minecraft 语义**：注册表/对象/Codec/静态字段均为占位；`compat-stub ... init-only` 日志与 `MCCHAJIAN_COMPAT_INITSTUBS=1` 显式 opt-in 是唯一入口；默认 strict。不能把 init-safe 的 `initialized` 解读为"模组玩法可用"。
2. **strict 下 19 根 0 init**：仍无任何根模组在严格模式完成 `onInitialize()`；已列 §6 清单。距离"进服/世界加载/命令/方块注册可验证"还有真实对象/注册表/handler 工作。
3. **"重型模组"覆盖范围**：`build/heavy-pack/screened.json` 共 32 个真实制品（19 个 ≥200 class 根 + 13 依赖，含真实 `fabric-api-0.141.7+1.21.11.jar`）；**不是 100 个模组**（task-172 的 100 模组清单仅下载/静态分析，尚未全量实跑）；未测 20 个真人客户端同时在线、未测 ARM64、未测性能/内存长期稳定性（仅 40 tick + 1GiB/4 核 Job Object 单次运行，宿主 RSS 峰值 157–249 MiB）。
4. **命名空间共存**：新表只绑定新 intermediary 树；旧 named 树（`classes-real-named`，旧指纹 2758）的 C dispatch 在同宿主里仍会指纹不匹配（named 样例不调用 C dispatch，故样例回归通过）；两树共存需 named 树用同一 merged mapping 重建（不在本 task 范围）。
5. **真实语义边界**：`Holder`/Codec 常量（除 Identifier.CODEC）/Style 完整语义/原版注册表内容/`getContents`/`visit`/`toFlatList` 未实现；`class_151` 以外其它 MC 异常类仍是 ShadowBase（若模组 catch 其它 MC 异常类可能 VerifyError，本轮未遇到/未扫描全量）。
6. **dispatch 绑定修复**：仅当 native 指纹与 Java 表指纹完全一致才修复；指纹不匹配仍按真实 unavailable 失败。永久修复建议在宿主绑定顺序/生成器懒探测（本轮未改 native/**、生成器）。
7. **BigGlobe AutoCodec / GlitchCore** 未定位；`TypeReificationException: interface net.minecraft.class_2378 should not have type parameters` 来自 lead 观察，本轮只记录为待查（可能涉及 `Registry` 代理/新树 `class_2378` 泛型）。
8. **生成器缺口**：带参构造器签名 8–17% 覆盖（fabric-finish 统计）；枚举 `toString()/getSerializedName()` 仍为 cannotDispatch（`Direction#toString` 等被 Gson 枚举适配器调用时失败；仍列在 `cannotDispatch` 15 例内）。

## 10. 证据索引

| 内容 | 路径 |
| --- | --- |
| 本文件 | `docs/audits/2026-12-15-heavy-mod-compat.md` |
| 新树/表/覆盖度 | `docs/audits/2026-12-15-fabric-intermediary.md`、`build/fabric-intermediary/{classes-real-intermediary,cpp,coverage.json}` |
| 旧树严格基线 | `build/mod-finish/screen-old-strict.log`、`build/heavy-pack/screen-5xux7gjp/` |
| 新树严格（最终） | `build/mod-finish/screen-new-strict-v3.log`、`build/heavy-pack/screen-saip0mry/` |
| 新树 init-safe（最终） | `build/mod-finish/screen-new-initsafe-v2.log`、`build/heavy-pack/screen-gfw2sk13/` |
| lead 官方两轮 | `build/lead-heavy-official-strict.log`、`build/lead-heavy-official-initsafe2.log`、`build/heavy-pack/screen-46ynypc7/`、`build/heavy-pack/screen-1isydp2c/` |
| 逐根/分类汇总脚本与输出 | `build/mod-finish/analyze_screen.py`、`build/mod-finish/report_table.py`、`build/mod-finish/final-table.md` |
| dispatch 绑定复现/修复验证 | `build/mod-finish/diag-src/`、`build/mod-finish/diag-old/`、`build/mod-finish/diagmods/`、`build/mod-finish/smoke-newtree-check55.log` |
| 合成端到端测试 | `build/mod-finish/mini-test/`、`build/mod-finish/mini-test.log`、`build/mod-finish/mini-test-initsafe.log` |
| 样例回归 | `build/mod-finish/sample-mods-check52.log`、`build/mod-finish/sample-mods-after-real.log`、`build/mod-finish/sample-combined-check52.log`、`build/plugin-mod-current/combined.log` |
| 私有新表宿主构建记录 | `build/mod-finish/build-newtable-host.log`、`build/mod-finish/check-fabric-newtable/final/` |
