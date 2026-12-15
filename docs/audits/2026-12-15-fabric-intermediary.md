# Fabric 官方 intermediary 映射与完整影子树审计（2026-12-15）

任务：task-178「Fabric 官方 intermediary 映射与完整影子树重建（修复重型模组 class_XXXX/method_XXXX 解析）」。
工作树：`J:/AstriumCore/.agents/worktrees/protocol-393-play-verifier`（分支 `protocol-393-play-verifier`，基线 HEAD `7dcf286`）。
写域：`tools/codegen/gen-nms/**`、`tools/server-bench/fabric-mapping/**`、`build/fabric-intermediary/**`、`docs/audits/2026-12-15-fabric-intermediary.md`。未改 `java/rt/src/mod/**`、`native/**`、红石文件；未 git commit/push。

## 1. 结论

| 交付项 | 结果 | 位置 / 证据 |
| --- | --- | --- |
| 真实 Fabric intermediary 映射产物 | ✅ official ↔ intermediary ↔ named 三命名空间 tiny，10291 类，server 侧 66676 方法 0 unresolved、32403/32405 字段解析（2 个 Fabric 记录组件 quirk 保留 official 名） | `build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny`（7.5 MB）、`merge-report.json` |
| 可编译新树（真实 intermediary + 影子运行时） | ✅ 4376 源全量 `javac --release 21` **0 error**；6831 个 `.class`（6808 mapping 类 + 23 运行时），含 `gen_nms.shadow.*` | `build/fabric-intermediary/classes-real-intermediary/`、`build/fabric-intermediary/javac.log` |
| 配套 C++ dispatch table | ✅ `shadow_dispatch_table.h/.cpp` + `shadow_layout.h`；entries=38054、curated=686（C++ 233 + java_native 453）、`TABLE_FINGERPRINT=0x55807477F5213032` 与 Java `ShadowDispatch.TABLE_FINGERPRINT` 一致、layout=`0x6BECA8462D450A65` | `build/fabric-intermediary/cpp/`、`build/fabric-intermediary/generate.log` |
| 覆盖度量化 | ✅ 4 个重型模组 **server 侧 class 引用 100%**；全 heavy-pack（其余 152 个 jar，24738 类）server 侧 class 引用 100%、方法签名 97.55%、字段 99.98% | `build/fabric-intermediary/coverage.json` |
| 映射/树抽样校验 | ✅ 60/60 类（40 server + 20 client-only）、40/40 方法、40/40 字段；PASS（种子 20261215） | `build/fabric-intermediary/mapping-sample-validation.json` |
| 生成脚本（可复现） | ✅ 一条命令重建映射→树→表→javac→coverage→校验；二次运行与定稿逐项一致 | `tools/server-bench/fabric-mapping/run_fabric_shadow.sh` §7 |
| 与 mod-finish 联调 | ✅ 新树已接入：旧表 check55 冒烟 real-semantics 命中 404 方法/8 类、mixin-targets 25→118、initialized 43→50；新表私有宿主由 mod-finish/lead 侧构建 | §8 |

**关键结论**：之前「2660 errors、大量缺 class_9221/5568」的根因不是 client-only 缺类，也不是映射错位，而是生成器对链式匿名嵌套类命名成 `_1._1`（违反 JLS 8.1「类不能与外层类同名」），导致 javac 在 Enter 阶段放弃登记其后的顶层类，产生 2461 条级联 `cannot find symbol`。修复后全量真实错误仅 13 条（`shadowOf` 自引用被继承成员类型遮蔽），再修 `shadowOf`/枚举 `values()/valueOf()` 后为 0 error。

## 2. 映射链与校验

### 2.1 输入与脚本

- 真实 Fabric intermediary：`build/lead-recipe/intermediary-1.21.11-v2.jar` → `build/lead-recipe/intermediary-mappings.tiny`（`tiny 2 0 official intermediary`，10242 类）；解出的映射即官方 intermediary（`class_2960`=Identifier、`class_2561`=Component、`class_5250`=MutableComponent、`class_10` 等）。
- Mojang ProGuard：`J:/MC-chajian/build/tmp/traffic/client-mappings-1.21.11.txt`（official→named，10291 类）。
- 混淆 server jar：`J:/MC-chajian/build/tmp/server-1.21.11.jar`（7163 类，与 official 命名空间对齐，提供继承/字段描述符/成员集合/枚举常量序）。
- 脚本：`tools/server-bench/fabric-mapping/build_merged_mapping.py`（依赖 `jvmclass.py`，零第三方依赖）。
- 产物：`fabric-1.21.11-official-intermediary-named.tiny`（`tiny 2 0 official intermediary named`，描述符保留在 official 命名空间，生成器原生消费）+ `merge-report.json`。

`build_merged_mapping.py` 解决的三个真实 Fabric tiny 缺口：
1. **override 省略**：子类覆写的方法在 Fabric tiny 里不重复列出，中介名继承自被映射祖先（13114 个 server override 全部经混淆 server jar 继承链解析）。
2. **未混淆成员**：`toString/equals/hashCode`、record accessor、`values/valueOf` 等 official 名保留（server 侧 6370 个）。
3. **Fabric quirk**：`ExtraCodecs$StrictUnboundedMapCodec` 两个私有 record 组件字段（`keyCodec`/`elementCodec`）不在 tiny 中；不猜测，保留 official 名 `a`/`b` 并记录原因。

### 2.2 全量校验（`merge-report.json`）

| 项 | 数值 |
| --- | --- |
| ProGuard 类 / Fabric tiny 类 / server jar 类 / 合并类 | 10291 / 10242 / 7163 / 10291 |
| server 类在 Fabric tiny / 不在 tiny / 不在 ProGuard | 7152 / 11（未混淆的 `DontObfuscate` 与 JFR 事件类）/ 0 |
| ProGuard-only 类（client-only，`com/mojang/blaze3d/**` 等） | 49 |
| 方法总数 / tiny 直出 / override 继承 / client-only 唯一候选启发 / 未混淆保留 / unresolved | 89557 / 49671 / 13114 / 3958 / 8743 / 422 |
| server 方法 resolved / unresolved | **66676 / 0** |
| 字段总数 / tiny 直出 / 未混淆保留 / unresolved | 45679 / 45245 / 432 / 2（上述 record quirk，server 侧仍保留字段名） |
| server 成员集合双向校验（7163 类） | ProGuard→classfile 缺失 0、classfile→ProGuard 缺失 0、字段描述符不一致 0、祖先未选中 0 |
| override 模型校验 | overrides=13114；不在 tiny 13114；经继承链解析 13114；tiny 中重复出现 0；异常遗漏 0 |

### 2.3 随机抽样端到端校验（`mapping-sample-validation.json`，种子 20261215）

脚本 `validate_mapping.py` 独立重建映射/类文件/树，不依赖生成器内部状态：

| 样本 | 结果 | 校验内容 |
| --- | --- | --- |
| 类 60（40 server + 20 client-only） | **60/60 PASS** | merged inter == raw Fabric tiny（或在 tiny 中缺席且未混淆）；merged named == ProGuard；server 类在混淆 jar；树中存在且声明全部非 synthetic 成员；enum 常量体类按 `--enum-bridge-all` 预期被剪枝；client-only 类在 client jar 中存在且不在 server 树 |
| 方法 40 | **40/40 PASS**（25 tiny 直出、13 继承 override、2 未混淆保留） | Fabric tiny 名一致或按规则可证；混淆 jar 声明该 (name,desc)；树中 `(inter 名, official desc 重映射到 intermediary)` 在类或祖先上存在 |
| 字段 40 | **40/40 PASS**（40 tiny 直出） | 同上（字段名 + 重映射描述符） |

说明：生成树**有意不包含** synthetic/bridge 成员（`lambda$*`、`$values()`、`$VALUES`、switch map、编译器桥），模组不会直接调用它们；抽样脚本按 classfile `ACC_SYNTHETIC|ACC_BRIDGE` 过滤。

## 3. 生成器修复（`tools/codegen/gen-nms/src/gen_nms/`）

| 问题（修前） | 根因 | 修复 | 证据 |
| --- | --- | --- | --- |
| 全量 2660 errors，2461 条级联缺类（`class_9221/5568/9015/9437` 等） | `class_3222$1$1` 等生成 `_1` 套 `_1`，JLS 8.1 禁止成员类与外层同名；javac 遇错后不再登记其后顶层类 | `MappingSet.safeClassNameChain()`：链上重名段确定性追加 `_1,_2…`（`_1._1` → `_1._1_1`）；声明与全部引用共用同一映射；`ShadowGenerator.emittedSimpleName()` | 修前 2660 → 修后 13 → 最终 0 |
| 13 条 `shadowOf(long) cannot hide …` | 嵌套类 `_1` 的父类链上有同名匿名成员类型（如 `class_1657._1`），短名 `_1` 被 javac 解析到继承成员类型，返回类型不兼容 | `emitClass` 自引用（`shadowOf` 返回/`new`、singleton、`shadowFromOrdinal`）改用全限定 emitted 名 `selfSourceName` | javac 0；`javap` 可见 `shadowOf` 返回 FQN |
| 枚举 `values()`/`valueOf(String)` 重复定义 | 真实 `enum` 已自带，映射里又有同名静态方法 | `isEnumBuiltinMethod()` 在 enum shell 中跳过 | javac 0 |
| 模组直接 `getstatic` 访问 `class_*` 字段 → IllegalAccessError（mod-finish 实测：class_2246 2434 次、class_1802 1041 次、class_2350 1027 次、class_7924 625 次、class_7923 344 次…） | 映射字段一律生成 `private`（靠 `getField_/setField_` 访问器） | 所有映射字段改为 `public`（static/实例；无 `final`，可读写）；保留 `getField_/setField_` 访问器（mod-finish 的 lazy 字段改写仍可用） | `javap class_7923` 可见 `public static … getField_41132()`；`class_2960` 字段 public |
| 非 Direction 枚举常量字段为 null、无 `ordinal()/values()`（Big Globe 105 处、FarmersDelight 72 处枚举常量引用；`ordinal()/values()` 14–22 处/模组） | 仅 Direction/Axis/AxisDirection 手工 `--enum-bridge` | 新增 `--enum-bridge-all`：所有「ACC_ENUM 且自身有 ACC_ENUM 常量字段」的 320 个真实 server 枚举生成真 Java enum shell；49 个枚举常量体子类按既有规则剪枝；enum shell 保留生成的 `implements`（如 `class_2350 implements class_3542`）；`Direction/Axis/AxisDirection` 的 curated C++ handler 继续走 ordinal ABI | `generate.log`：`auto-bridged 320 real server enum(s)`、`pruned 49`；`javap class_2470` 为 `final class … extends java.lang.Enum` + `public static final` 常量 |
| curated `java_native` 体在 intermediary 命名空间不可编译（`expr:getX()`/`stmts:setX(...)` 按 named 名调用） | 规则以 primary(named) 名书写；intermediary 中方法为 `method_*`、字段访问器为 `getField_*/setField_*` | `resolveJavaNativeBody`/`rewriteSelfCalls`/`resolveSelfCall`：按目标命名空间把自调用重写到字段访问器（优先）或映射方法；无法解析则丢弃该规则（诚实回退 dispatch/UOE） | `dispatch spec: curated=233 resolved=233 unresolved=0`；686 curated 全生效 |

未改：`--dispatch-spec` 语义、C++ handler 实现、ShadowDispatch ABI、ShadowBase/ShadowMemory 运行时、`native/**`、`java/rt/src/mod/**`。

## 4. 新树

| 项 | 数值 |
| --- | --- |
| 源文件 | 4376（4354 顶层 `class_*` + 22 运行时 `gen_nms/shadow/*.java`；含 `net/minecraft/{data,gametest,obfuscate,server,util/profiling/jfr/event}` 未混淆类） |
| 输出目录 | `build/fabric-intermediary/source-intermediary/`（源）、`build/fabric-intermediary/classes-real-intermediary/`（6831 `.class`） |
| 编译命令 | `javac -J-Duser.language=en -J-Duser.region=US -J-Xmx6g -nowarn -encoding UTF-8 --release 21 -proc:none -cp "<paper-1.21.11.jar>;<_testserver/libraries/**/*.jar>" -d <stage> @sources-fwd.txt` |
| 编译结果 | exit 0，`error:` 0；只有 deprecation/removal 提示（`javac.log`） |
| 映射类 | 6808（4354 顶层 + 嵌套；选中 6857 个 nested 类；`--enum-bridge-all` 剪枝 49 个枚举常量体子类后为 6808（v3 仅手工桥 3 个枚举时剪枝 3 个 → 6854）） |
| 方法 / 字段 / 访问器 | 43888 / 32081 / 57866（A=5648, B=827, C=37413） |
| 运行时 | `ShadowBase`、`ShadowMemory`、`ShadowDispatch`、`ShadowIds0..13`（107842 id 常量）、`ShadowSlots0..4`（37121 slot 常量）、`ShadowBase` 静态区 155228B、max-object 3001B |
| 关键类核对 | `class_2960`(Identifier)、`class_2561`/`class_5250`(Component/MutableComponent)、`class_2378`/`class_7923`/`class_7924`(Registry/BuiltInRegistries/Registries)、`class_5321`(ResourceKey)、`class_151`(IdentifierException)、`class_9221`(SyncedDataHolder) 均存在；`class_7923/7924` 保留 `getField_/setField_` 访问器；`--enum-bridge-all` 后 `class_124`(ChatFormatting) 等 320 个真实枚举为真 Java enum |

备注：`classes-real-intermediary` 中匿名嵌套类因源码可表达性限制，二进制名为 sanitized 形式（映射 `class_X$1` → 生成 `class_X$_1`，共 576 个别名，见 `coverage.json.mapping.source_alias_*`）；4 个重点模组（及全 heavy-pack）对这些别名的引用命中为 0。

## 5. C++ dispatch table 与 Java/C++ 一致性

位置：`build/fabric-intermediary/cpp/`（`shadow_dispatch_table.h` 10.6 MB、`shadow_dispatch_table.cpp`、`shadow_layout.h` 4.1 MB）。

| 项 | Java 侧 | C++ 侧 |
| --- | --- | --- |
| 表指纹 | `gen_nms.shadow.ShadowDispatch.TABLE_FINGERPRINT = 0x55807477F5213032`（=6161052348805361714L） | `MC_SHADOW_TABLE_FINGERPRINT = 0x55807477F5213032ULL` |
| 条目数 | `NATIVE_STATUS` 运行时上报 `methods=…` | `MC_SHADOW_TABLE_COUNT = 38054u` |
| curated | — | `MC_SHADOW_CPP_HANDLER_COUNT 233u`、`MC_SHADOW_JAVA_NATIVE_COUNT 453u`（合计 686；`unimplemented(fn=nullptr)=37368`） |
| 布局 | — | `MC_SHADOW_TABLE_LAYOUT_FINGERPRINT = 0x6BECA8462D450A65ULL`；classes=6808，instance-cells=16406，static-cells=20715，cells=37121 |
| 排序/查找 | — | 按 methodId 升序 + Fibonacci 哈希稠密 switch `mc_shadow_dispatch_find`（生成在 header 内，`shadowdispatch.cpp` 直接 `#include`） |

- 表由 `gen_nms.ShadowGenerator --dispatch-spec tools/codegen/gen-nms/dispatch/curated-methods.txt --dispatch-out build/fabric-intermediary/cpp` 生成；`shadow_layout.h` 的类/成员名是 **canonical（named）名**（C++ handler 按 canonical 名读槽位），与 `shadowdispatch.cpp` 一致。
- 未实现方法保留 `fn=nullptr`：native 调度器抛 `UnsupportedOperationException`，消息含 class#member/descriptor/methodId 与缺失原因；不返回假值。
- `--enum-bridge-all` 后 Java `ShadowDispatch` 对枚举 receiver 走 `*_e<arity>`（ordinal）入口，C++ 侧 `mc_shadow_h_direction_*` / `axis_*` / `axisdirection_*` handler 与 `Direction/Axis/AxisDirection` 的 ordinal 表一致；其余枚举无 curated handler 的实例方法按 ordinal 接收后抛 UOE。
- 与旧表的区别：旧 check55 表 2758 entries（named 树 `0xD8DA03586EDAC212`）与新树指纹不同，不能混用。当前 worktree 的 `tools/codegen/gen-nms/out/cpp` 仍不存在，默认 native 构建不嵌入任何表；**check51 必须显式传入本表**：
  ```powershell
  powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 `
    -Preset msvc-x64-debug `
    -ShadowDispatchTableDir build/fabric-intermediary/cpp `
    -ShadowDispatchBuildDir build/check51-native
  ```
  预期 `[host] … dispatch …` 显示 `bound (fingerprint=0x55807477f5213032, methods=38054, implemented=686)`。
- 单 native 二进制只嵌一张表：旧 named 树（`0xA01196FC15AC6D46`）与新表指纹不同；若同一宿主同时跑 named + intermediary 模组，named 侧 C dispatch 会报指纹不匹配。两树共存需 named 树也用本 merged mapping 重新生成；不在本任务范围。本任务中 mod-finish 的 check-fabric-newtable 只跑新树。

## 6. 覆盖度（`build/fabric-intermediary/coverage.json`，v4 定稿树重算）

脚本 `coverage.py`：解析 mod jar（含 Fabric 嵌套 `META-INF/jars/*.jar`）字节码常量池，统计 `net/minecraft/class_*` 的 class/method/field 引用；成员存在性按 JVM 解析语义在「owner 或祖先/接口」中查（name+desc 精确，name-only 另计）；`<init>` 单独统计；owner 为 client-only 的引用单列。

### 6.1 重点重型模组

| 模组 | 扫描类数 | class 引用（总 / 精确 / server 侧） | 方法引用（server 侧 / 精确签名 / 缺口构成） | 字段引用（server 侧 / 精确签名 / 缺口） | 构造器（唯一 / 精确 / 已存在 owner 命中率） |
| --- | --- | --- | --- | --- | --- |
| Big Globe 5.3.2 | 2453 | 595 / 87.23% / **519/519 = 100%** | 1082 / **98.24%** / JDK 继承 19、non-vanilla 0 | 528 / **100%** / 0 | 151 / 12 / 8.39% |
| cc-tweaked 1.117.1 | 1421 | 453 / 70.86% / **321/321 = 100%** | 779 / **98.97%** / JDK 继承 4、non-vanilla 4 | 220 / **100%** / 0 | 83 / 9 / 14.06% |
| FarmersDelight 3.6.16 | 390 | 543 / 85.08% / **462/462 = 100%** | 948 / **97.68%** / JDK 继承 11、non-vanilla 10 | 815 / **99.88%** / 1 | 122 / 17 / 16.67% |
| fabric-api 0.141.7 | 1830 | 816 / 68.38% / **558/558 = 100%** | 895 / **94.08%** / JDK 继承 22、non-vanilla 31 | 375 / **100%** / 0 | 132 / 10 / 10.00% |
| 全 heavy-pack 其余 jar 聚合 | 24738 | 2585 / 76.60% / **1980/1980 = 100%** | 8636 / **97.55%** / JDK 继承 114、non-vanilla 97 | 5078 / **99.98%** / 1 | 1244 / 87 / 9.35% |

- 「class 引用总/精确」低于 server 侧 100%，是因为大量引用指向 **client-only 类**（GUI/渲染/网络客户端等，如 `class_310` MinecraftClient、`class_638` ClientLevel、`class_437` Screen、`class_4587` PoseStack、`class_332` GuiGraphics）；这些类在完整 1.21.11 映射中存在，但不在 server jar，**有意不生成**（不伪造 stub）。所有模组的缺失 class 原因 100% 为 `client-only (present in full 1.21.11 mapping, absent from server jar)`，无 `unmapped`。
- 全量 client-only/unindexed 类：3483（映射 10291 − server 树 6808），清单见 `coverage.json.mapping.client_only_classes`（前 300）及 `source` 可复算。
- 方法缺口构成：
  - **JDK 继承方法**：`getClass/hashCode/equals/toString`、`ordinal`（非 Direction 枚举现为真 Java enum，由 `java.lang.Enum` 提供）、`Iterable.iterator/forEach`、`List.add/get/subList/remove` 等。树只声明 Fabric 映射中存在的成员，JDK 超类型由 JVM 在运行时解析，实际不是缺口。
  - **non-vanilla（Fabric API / mixin 注入 / mod 自定义）**：`class_1799.getRecipeRemainder`、`class_1792.canBeEnchantedWith(..., Fabric EnchantingContext)`、`class_11389.forceAddTag`、`class_8610.completeTask/addTask`、`class_2818.getAttached/setAttached/hasAttached`（Fabric Attachment API）、`class_5421.FARMERSDELIGHT_COOKING` 等；均不在 vanilla 1.21.11 映射（grep 0 命中），真实 Fabric 运行时由 Fabric API mixin/接口提供，本树不伪造。
- 字段缺口：全 heavy-pack 仅 1 个（`class_5421.FARMERSDELIGHT_COOKING`，mixin 注入字段）。
- 构造器缺口：见 §9.2。
- 重算命令：`python tools/server-bench/fabric-mapping/coverage.py --tree build/fabric-intermediary/classes-real-intermediary --mapping build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny --heavy-pack build/heavy-pack/jars --out build/fabric-intermediary/coverage.json --all`。

### 6.2 与旧「派生 intermediary」对比（任务背景）

旧树 `J:/MC-chajian/tools/codegen/gen-nms/classes-real-intermediary` 使用从 Mojang 数字 id 推导的伪 intermediary，与真实 Fabric 编号完全不同；Big Globe 595 个 `class_*` 引用仅 156 个存在。新树对相同引用 server 侧 519/519 命中（client-only 76 个按设计排除），`class_2960/2561/5250/10` 等全部对齐真实 Fabric。

## 7. 可复现性与确定性

脚本：`tools/server-bench/fabric-mapping/run_fabric_shadow.sh [OUT_ROOT]`（默认 `build/fabric-intermediary`）：

1. `build_merged_mapping.py` 生成 merged tiny + merge-report（已存在则复用；`REBUILD_MAPPING=1` 强制）；
2. `javac` 编译 gen-nms 生成器；
3. `ShadowGenerator`（`--enum-bridge-all` + 2 个 carrier-slot + `--dispatch-spec` + `--dispatch-out`）；
4. `javac --release 21` 全量编译（staging → 原子替换）；
5. `javap` 抽取 Java `TABLE_FINGERPRINT` 与 `shadow_dispatch_table.h` 比对（不一致即 FAIL）；
6. `coverage.py --all`、`validate_mapping.py`。

复现验证（2026-12-15，独立输出根 `build/fabric-shadow-repro`；日志 `build/fabric-intermediary/repro-check.log`）：

- **第 1 次完整运行**（含重新生成 merged mapping → 生成器 → 4376 源 javac → 表 → coverage → validation）：`script exit=0`；`javac exit=0 errors=0`、`TREE-JAVAC: OK (6831 classes)`；`FINGERPRINT: MATCH`、`cpp layout-fingerprint = 0x6BECA8462D450A65`；coverage 与 validation 结果与定稿一致。
- **与定稿 `build/fabric-intermediary` 对比**：
  - merged tiny：sha256 `f7fa2870…ddee6` 完全相同；merge-report 去掉 `inputs/output/output_bytes` 路径字段后归一化相同。
  - 生成源树：4376 个 `.java` 的（相对路径+sha256）聚合哈希 `1b207e3ed4df47bb4ddc99961e3552cf5c34d5f393ef50d17f0c995ca2366629` 两次完全相同。
  - 编译产物：6831 个 `.class` 聚合哈希 `498564185afb0d5cd8dbed4b6960f94b44eb7a3921aee8036f80df01404688f1` 两次完全相同（javac 输出字节级一致）。
  - `cpp/`：`shadow_dispatch_table.h`（`0711a609…f5b3e6`）、`shadow_dispatch_table.cpp`（`bb6bd790…e4aa0`）、`shadow_layout.h`（`13afc9ae…4c800`）逐字节相同。
  - `mapping-sample-validation.json`：去掉 `inputs` 路径后归一化相同（同为 PASS：60/60 类、40/40 方法、40/40 字段）。
  - `coverage.json`：数值完全一致（仅 `tree`/`mapping.file` 路径字段不同）；`coverage.py` 已对并列项做 `(-refs, name)` 排序，连续两次运行输出**字节一致**（sha256 `933f32c314474b98234662eeed84ae4d965b49bcc4e1b8a3f3e808e1f6d5110e`）。
- **第 2 次校验运行**（`SKIP_JAVAC=1`，复用已编译类）：脚本完整跑通 [1]→[6]，输出 `entries=38054`、`FINGERPRINT: MATCH`、coverage/validation PASS（见 `repro-check.log`）。
- 生成器确定性：同一输入两次生成 `ShadowDispatch.java`、`shadow_dispatch_table.h/.cpp`、`shadow_layout.h` 字节一致（`--dispatch-out` 与 `--out` 同参数）；`generate.log` 中 `done in` 时间除外。

### 7.1 定稿文件指纹（供联调核对）

| 文件 | SHA-256 |
| --- | --- |
| `build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny` | `f7fa28706ee5fb2928da4128c3bae28c8fcfb3052fc493b02718755e791ddee6` |
| `build/fabric-intermediary/cpp/shadow_dispatch_table.h` | `0711a609c5a96b19f0a95d33fb05aa3d8c2545c7cc2b90bc0a2095b5d1f5b3e6` |
| `build/fabric-intermediary/cpp/shadow_layout.h` | `13afc9ae2194e897ee6a25961c0e106f0f5a1d7a5165b7306d90f2833464c800` |
| `build/fabric-intermediary/coverage.json` | `933f32c314474b98234662eeed84ae4d965b49bcc4e1b8a3f3e808e1f6d5110e` |
| `build/fabric-intermediary/mapping-sample-validation.json` | `3e0f4ea88e1fba5ec9e5f2e127e2cb1114d1d1728afe0cc0fd21b7e0a4ddd0db` |

（完整清单见 `build/fabric-intermediary/checksums.txt`；复现运行写独立目录，不覆盖定稿目录。树/cpp 自 15:26 定稿后未再改动。）

## 8. 与 mod-finish / lead 的联调

- mod-finish 用新树 + 旧表（check55）冒烟（`build/mod-finish/smoke-newtree-check55.log`）：real-semantics 命中 404 方法/8 类，无 VerifyError；mixin targets 25→118，initialized 43→50 → 真实映射显著改善解析。
- **官方宿主实跑（lead，`build/lite-host/check59-fabric`，table=38054、fingerprint `0x55807477F5213032` 一致）**：
  - 严格模式：heavy 19 根**全部 load**（loaded=95、init=50、mixin=118）；init-safe 模式 init=52；
  - 归因：19 根全部已过 load，init 未达 100% 是真实语义/构造器缺口（§9.2/§9.3/§9.5），**不是映射缺类**；即新树目标（「缺类/缺成员显著下降、Mixin 目标可解析」）已达成。
  - mod-finish 最终 Java 复跑：严格 large `95/51/44`、mixin-targets=118；init-safe `95/54/41`，roguelike `1/19` 根 init；旧树基线 `95/43/52`、mixin=25；严格模式下旧树的缺类/ICCE/VerifyError 全部清零。
- 定稿新表 38054 entries / fingerprint `0x55807477F5213032` 已交 mod-finish 自建私有宿主 `build/mod-finish/check-fabric-newtable` 做 strict + init-safe heavy；复现命令见 §5/§11。
- 需求对接：
  - **字段可见性**：已在生成器统一 `public`（生成器侧更干净）；mod-finish 的 ShadowClassLoader 放宽/字段访问器依赖（`getField_*`/`setField_*`）均保留。
  - **构造器缺口**：按 mod-finish 建议**不生成静默占位构造器**（避免 strict 假语义）；由其 `CompatStubs` init-safe 注入占位（`[mod] compat-stub init-safe placeholder-ctors=N … init-only`），strict 保持真实 `NoSuchMethodError` 并记入缺口。
  - **语义改写**：`RealShadowSemantics`（class_2960/2561/5250/2378/7923/7924/5321/151）由 mod-finish 在 ShadowClassLoader 做；`looksLikeRealIntermediary` 所需 `class_2960/2561/5250` 在新树均存在；`class_7923/7924` 字段/访问器名不变。
  - **Codec 静态字段 null**（`Identifier.CODEC` 等）：属语义层，由 mod-finish 侧 Java 反射/DFU 方案处理；本树只保证字段名/类型对齐、`public`。
- 我方未修改 `java/rt/src/mod/**`、`native/**`。

## 9. 已知缺口与未覆盖清单（诚实边界）

### 9.1 client-only（按设计不生成，非缺陷）

- 3483 个类：完整 1.21.11 映射存在、server jar 不存在（client-only 或非 server 索引）；未生成任何空桩。典型：`class_310`(MinecraftClient)、`class_638`(ClientLevel)、`class_746`(Player 客户端)、`class_437`(Screen)、`class_4587`(PoseStack)、`class_4588`(RenderType)、`class_332`(GuiGraphics)、`class_1087`、`class_1058`、`class_11659`(GpuDevice) 等；完整见 `coverage.json.mapping.client_only_classes`。
- 影响：客户端-only 模组/代码路径在服务端树中会缺类（真实服务端也不会加载这些类；若模组把客户端类引用放在服务端可达路径需 Fabric API 的 client 分离/条件加载）。

### 9.2 构造器签名

- 生成类仅有 `public X()`、`protected X(int shadowBytes)`、`protected X(long existingPtr)`，以及 `public static X shadowOf(long)`；**真实带参构造器未生成**（`new Item(Properties)`、`new Identifier(String)`、`new BlockPos(int,int,int)` 等会 `NoSuchMethodError`）。
- 覆盖统计：4 个重点模组唯一构造器引用 151/83/122/132，精确命中 8.39%/14.06%/16.67%/10.00%；全 heavy-pack 1244 个唯一构造器、命中 9.35%。
- 处理：mod-finish init-safe 注入占位构造器；strict 诚实失败。若要生成器补真实签名，需同时引入 marker 类型避免与内部 `(int)/(long)` 构造器冲突并重生成表（会变更表/指纹），本次未做。
- 另：enum shell 的实例方法中 A/B 类现在也走 dispatch（enum receiver ordinal ABI）；非 curated 的抛 UOE（不再访问字段槽），属桥接枚举的已知语义边界。

### 9.3 Fabric API / mixin 注入成员

- 见 §6.1：不在 vanilla 映射的成员（`canBeEnchantedWith`、`getRecipeRemainder`、`forceAddTag`、`FARMERSDELIGHT_COOKING` 等）不生成；真实 Fabric 运行时由 Fabric API mixin/接口提供。
- `class_3542$class_7292.fieldOf` 等 DFU/record codec 调用属 mod 侧 API 误用或 Fabric API 扩展，不在 vanilla 类。

### 9.4 匿名嵌套类别名

- 576 个映射类的匿名/数字段嵌套类（如 `class_3222$1`）无法在 Java 源码中以 `$1` 外层内嵌类表达，生成名为 `class_3222$_1`（二进制名 `net/minecraft/class_3222$_1` vs 映射 `class_3222$1`）。声明与引用自洽、可编译；若模组字节码直接引用 `class_*$1` 二进制名，需混淆层/loader 做别名重写（当前 4 个重点模组与全 heavy-pack 引用命中为 0）。

### 9.5 运行时绑定顺序（`ShadowDispatch` `<clinit>` 早于 `RegisterNatives`，后续修复建议）

- 现象（mod-finish 定位）：宿主 `bind_shadow` 的 JNI `FindClass("gen_nms/shadow/ShadowDispatch")` 会先触发该类 `<clinit>`，早于 `RegisterNatives`；`ShadowDispatch.<clinit>` 调 `nTableFingerprint()` 抛 `UnsatisfiedLinkError` 后把 `NATIVE_READY=false` 固化，随后即使 `RegisterNatives` 成功也持续报 `C++ dispatch is not available -- missing: … nTableFingerprint()`。check39/55/新表宿主与旧 named 树均可复现；诊断确认 `ShadowDispatch` 与宿主同为 AppClassLoader（不是重复类加载）。
- 当前缓解：mod-finish 在 Java 侧 `RealShadowRuntime.repairDispatchBinding()` 中「仅当 native 指纹 == Java `TABLE_FINGERPRINT`」时修复绑定状态（不匹配如实 not-repaired）；修复后新树日志为 `bound (fingerprint=0x55807477f5213032, methods=38054, implemented=686, cppHandlers=233, javaNative=453)`。
- 永久修复建议（后续，不在本次定稿范围，避免改变树/指纹）：生成器让 `ShadowDispatch` 懒探测（`requireNative()` 每次重试 `nTableFingerprint`/`ShadowMemory.ensureNativeLoaded` 后再判定），或宿主在 `RegisterNatives` 之后才触发 `ShadowDispatch` 初始化。

### 9.6 枚举语法的已知边界

- `--enum-bridge-all` 后 `class_124`(ChatFormatting)/`class_2350`(Direction) 等为真 Java enum；枚举常量的 Java 字段名为 intermediary 字段名（如 `field_11043`），与模组字节码 `getstatic` 对齐；`values()/valueOf()/ordinal()` 由 `java.lang.Enum` 提供。
- `Direction#toString` 仍是 `cannotDispatch`（未被 curated 覆盖）；被 Gson `EnumTypeAdapter` 触发时列为 `cannotDispatch` 示例（mod-finish 审计记 15 例）；`RealShadowSemantics` 对 `Component.withStyle(ChatFormatting)` 只记录 token，不受影响。

### 9.7 运行时语义边界

- 37413 个 C 类方法进入 dispatch；其中 686 个 curated（233 C++ handler + 453 java_native）为真实实现；其余 37368 个 `fn=nullptr` 在调用时抛 `UnsupportedOperationException`（含 methodId/描述符/原因），不返回假值；`cannotDispatch` 18505 个因 ABI 无法承载的引用形状（数组/非影子引用/>参数上限/varargs）在生成期即显式拒绝。
- 8 个高频值/注册表类由 mod-finish 在 ShadowClassLoader 做真实 Java 语义改写；其余类保持 ShadowBase 影子语义（A/B 字段槽 0-JNI；字段本身 public 可直读，但默认值 0/null，需由模组赋值或 curated handler 填充）。
- 旧 named 树与本表指纹不兼容（见 §5）。

## 10. 产物清单与改动文件

生成产物（均在 `build/fabric-intermediary/`，`.gitignore` 忽略）：
- `mappings/fabric-1.21.11-official-intermediary-named.tiny`、`mappings/merge-report.json`
- `source-intermediary/`（4376 源）、`classes-real-intermediary/`（6831 class）
- `cpp/shadow_dispatch_table.h`、`cpp/shadow_dispatch_table.cpp`、`cpp/shadow_layout.h`
- `coverage.json`、`mapping-sample-validation.json`
- `generate.log`、`javac.log`、`sources.txt`、`sources-fwd.txt`、`gen-build/`、`checksums.txt`

新增/修改脚本与文档：
- 新增 `tools/server-bench/fabric-mapping/coverage.py`（重型模组覆盖度）
- 新增 `tools/server-bench/fabric-mapping/validate_mapping.py`（映射/树抽样校验）
- 新增 `tools/server-bench/fabric-mapping/run_fabric_shadow.sh`（可复现流水线）
- 新增 `docs/audits/2026-12-15-fabric-intermediary.md`（本文件）
- 修改 `tools/codegen/gen-nms/src/gen_nms/MappingSet.java`（`safeClassNameChain`、`safeSourceName`）
- 修改 `tools/codegen/gen-nms/src/gen_nms/ShadowGenerator.java`（嵌套链名、`shadowOf` FQN、字段 public、枚举内建方法跳过、`--enum-bridge-all`、enum implements、java_native 目标命名空间重写）
- 既有未改：`build_merged_mapping.py`、`jvmclass.py`、`build/lead-recipe/*`、`tools/codegen/gen-nms/dispatch/curated-methods.txt`、`native/**`、`java/rt/src/mod/**`。

## 11. 复现与联调命令

```bash
# 完整重建（映射→生成→javac→表→coverage→校验；默认写 build/fabric-intermediary）
bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh

# 仅重算覆盖度
python tools/server-bench/fabric-mapping/coverage.py \
  --tree build/fabric-intermediary/classes-real-intermediary \
  --mapping build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny \
  --heavy-pack build/heavy-pack/jars --out build/fabric-intermediary/coverage.json --all

# 仅重跑抽样校验
python tools/server-bench/fabric-mapping/validate_mapping.py \
  --merged build/fabric-intermediary/mappings/fabric-1.21.11-official-intermediary-named.tiny \
  --fabric-tiny build/lead-recipe/intermediary-mappings.tiny \
  --proguard J:/MC-chajian/build/tmp/traffic/client-mappings-1.21.11.txt \
  --server-jar J:/MC-chajian/build/tmp/server-1.21.11.jar \
  --client-jar J:/MC-chajian/_testserver/cache/client_1.21.11.jar \
  --tree build/fabric-intermediary/classes-real-intermediary \
  --merge-report build/fabric-intermediary/mappings/merge-report.json \
  --out build/fabric-intermediary/mapping-sample-validation.json
```

宿主联调（lead / mod-finish 侧）：
```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 `
  -Preset msvc-x64-debug `
  -ShadowDispatchTableDir build/fabric-intermediary/cpp `
  -ShadowDispatchBuildDir build/check51-native
# 运行宿主时把新树放到 classpath/影子目录：
#   -Dmcchajian.shadow.dir.intermediary=build/fabric-intermediary/classes-real-intermediary
#   或 MCCHAJIAN_SHADOW_DIR_INTERMEDIARY=<绝对路径>
```

## 12. 验收对照（task-178）

1. **真实映射链**：§2（raw Fabric tiny + ProGuard + server jar；13114 override 经继承链解析；unresolved 仅 client-only 422 + 2 字段 quirk；抽样 60 类/40 方法/40 字段全 PASS）。
2. **覆盖度量化**：§6（server 侧 class 引用 100%；方法/字段缺口逐项归因；`coverage.json`）。
3. **新树带影子运行时、可被加载**：§4 `gen_nms.shadow.*` 齐全；`classes-real-intermediary` 已由 mod-finish 接入（`looksLikeRealIntermediary` 通过；mixin targets 25→118）；`MCCHAJIAN_SHADOW_DIR_INTERMEDIARY` 联调由 mod-finish/lead 执行（新表宿主构建中）。
4. **不伪造空桩**：client-only 不生成；unimplemented 明确 UOE；`cannotDispatch` 显式拒绝；记录缺口清单 §9。
5. **写域**：仅上述写域；未改 `java/rt/src/mod/**`、`native/**`、红石；无 git commit/push。
6. **协作**：已与 lead/mod-finish 同步路径、指纹、覆盖度与构造器/enum 决策（§8）。
