# 第 62 轮（B4-7）审计：refmap 成员重映射（named 注解 -> 目标命名空间）+ 瞬时通道失败探针修复

日期：2026-12-19
基线：`aa0ddf1`（B4-6 abstract mixin holder）。B4-5 后 `inject skipped` 中 **23 条**是
named 方法名（`@Inject(method="getDrops", desc="")`、`@At(target="...namedHelper...")` 等）：
mixin jar 是 named 编译产物，注解字符串保留 named 名，而影子树是 intermediary 类/方法名；
Fabric/Sponge 通过 `*.refmap.json` 在运行期把这些字符串重映射到 intermediary，本运行时此前
完全忽略 refmap。本轮实现 refmap 解析与扫描期重映射。

## 1. 实现
- **`MixinConfig` / `MixinConfigParser`**：解析配置的 `"refmap"` 字段（此前作为 unknown key
  记录），提供 `refmap()`；新增 `parseJson(String)` 复用于 refmap JSON 解析。
- **`Refmap`**（新类）：
  - `Refmap.load(jar, config)`：从 jar 读取 `config.refmap()`（先精确路径、再配置同目录、
    再按 basename 匹配）；配置无 refmap 或条目缺失返回 null（生产 jar 可省略 refmap）；
    合并 `mappings` 与全部 `data[*]` 段（`named:intermediary` 等），键按内部名归一化。
  - 支持的键/值形态：`Lowner;name(desc)ret`（方法）、`Lowner;name:desc`（字段）、
    `name(desc)ret`、`name:desc`、裸名、点分 owner（`net/minecraft/world/level/Level.levelEvent(...)`，
    键与值两侧都解析 owner/name/desc）。
  - `remapMethod(map, name, desc)`：先按 `name+desc` 精确查找（含带描述符的键），再按裸
    `name` 查找；命中方法映射后返回 `{mappedName, mappedDesc}`（注解 desc 为空时用映射值里的
    描述符，注解 desc 为 named 时用映射出的 intermediary 描述符）；字段映射不用于方法名；
    wildcard/`<init>`/`<clinit>`/`method_*`/`field_*` 不做映射。
  - `remapAtTarget(map, namedTarget)`：精确键 → 归一化 `Lowner;name(desc)ret` /
    `owner.name(desc)ret`（owner 点/斜杠统一）查找；命中返回值（映射值带 owner 时用映射 owner，
    无 owner 时保留原 owner）为 `Lowner;name(desc)ret`。
- **`MixinScanner`**：新增 `scan(..., Map<String,String> refmap)` 重载（旧签名保持）；
  `buildInject` / `buildModifyVariable` 对 `method`（+desc）调用 `Refmap.remapMethod`；
  `@Inject` 的 `@At(target=...)` 调用 `Refmap.remapAtTarget` 后再解析。
- **`MixinRegistry`**：新增 `setRefmapRemap(boolean)`；`registerJar` 对每个配置读取 refmap
  （解析失败只记 note 不阻断）并把该 mixin 的映射传入 `registerMixinScanned` ->
  `MixinScanner.scan`；`ModMixinBinder.openInternal` 以 `perTreeIds` 作为开关——
  **只有非 named 影子树（intermediary/SRG）启用重映射**，named 树里注解本身就是 named，
  不能映射成 intermediary（否则会全部失配）。
- **`MixinSelfTest`**：
  - 配置解析断言更新：`refmap` 被解析（不再算 unknown），改用 `minVersion` 验证 unknown 键；
  - 新增 `refmapmod.jar`（`MixinRefmap` + `refmapmod.refmap.json`）：
    - `@Inject(method="namedProbe")` 经 refmap `namedProbe -> remappedProbe` 命中 shadow
      `Level.remappedProbe()`；断言 handler 收到、在 body 前运行、返回值 55 不变；
    - `@At(value="INVOKE", target="Lnet/minecraft/world/level/Level;namedHelper()V")` 经
      refmap 映射为 `remappedHelper()V`，命中 shadow 调用并先于 helper 运行；
  - 5 项 refmap 断言 PASS；abstract mixin 3 项、CIR 9、参数化 5、TAIL 4、INVOKE 3 不回归。
- **`tools/server-bench/heavy_join_probe.py`**：`run_cmd` 增加**仅在** reply 含
  `命令未执行（命令通道失败）` 时重试一次（记录 `attempts`）；已执行的命令（有真实回复，
  包括错误回复）绝不重试。

## 2. 实测
- **`MixinSelfTest`**：5 项 refmap 断言 + 全部既有断言 PASS；Case 3 仍为 standalone 既有
  harness 限制（缺 `compile-real` 源目录 / 无 shadow natives），与 refmap 无关。
- **严格屏幕（`large` 19 roots，`--require-roots`）**：
  - `large 19 32 0 644`、**root-init 19/19**、`loaded=95 initialized=95 failed=0 jar-errors=0`；
  - `mixin-targets=347`、`mixin handlers=268`、已应用 mixin 583、`mixin skipped=330`（与 r61 一致）；
  - 7 个配置载入 refmap（fish×2、streams、friends-and-foes×2、graveyard×2）；
  - `inject skipped` **113 → 103**；named 方法名跳过 **23 → 7**；**9 个注入点恢复匹配**：
    graveyard `InventoryChangedCriterionMixin`、`ServerPlayNetworkHandlerMixin`、
    `TreeFeatureMixin`；fish `MixinAxeItem`、`MixinNaturalSpawner`、`MixinAxolotl`、
    `MixinBoatSplitFix`、`MixinPotionBrewing`、`MixinFlowingFluid`；
  - 剩余 7 条 named 跳过均为**眼影生成类无方法体**导致（`class_1238`/`class_1254` 的
    `registerTypes`/`registerBlockEntities`/`registerEntities` 是 C++ dispatch 桩：
    `ShadowDispatch.cannotDispatch` + `ATHROW`，没有 `xRETURN`，TAIL/RETURN 无注入点；
    属于生成树 dispatch 边界，不是 refmap 失配）；`MainMixin.main` 同理。
- **heavy_join 全 13 目标（r62 首轮）**：big-globe 228.2 s PASS、graveyard 154.3 s PASS、
  fish 223.0 s PASS、friends 120.6 s PASS、farmers-delight 106.1 s PASS、decocraft 121.9 s
  PASS、roadweaver 102.1 s PASS、roguelikedungeons 102.3 s PASS、prefab 105.8 s PASS；
  artifacts 与 magic-vibe 各在单条命令上出现瞬时通道失败
  `Java executeFromNetwork 返回 null（tick 线程未运行/超时/队列满：命令未执行）`
  （`fillbiome` 的 unknown-biome 检查 / `recipe` 的 give-all 检查，前后命令均成功）；
  两者**单独重跑均 PASS**（artifacts 119.5 s、magic-vibe 103.8 s，失败项均通过）；
  cc-tweaked / streams-reflowing 仍为 round55 的 2 个真实缺口。
  为降低机器负载下的抖动，`run_cmd` 对上述**未执行**瞬时标记重试一次（不掩盖真实错误）。
- **heavy_join 全 13 目标（r62c，更新后 probe 全量重跑）**：11 PASS（big-globe 228.0 s、
  graveyard 155.5 s、fish 224.3 s、artifacts 119.2 s、friends 121.6 s、farmers-delight
  106.0 s、magic-vibe 103.6 s、decocraft 121.7 s、roadweaver 100.8 s、roguelike 102.1 s、
  prefab 103.7 s）；cc-tweaked 104.3 s、streams-reflowing 103.6 s 仍为既有 2 个真实缺口
  （`content.command_expectations_met`/`mod_commands_usable`、`mod_blocks_visible`/
  `mod_blocks_recognized`）。首轮的两个瞬时通道失败在 r62c 中均未复现（首轮单跑重跑
  亦通过）。
- **REL 回归**：见 §3（全绿）。

## 3. REL 回归（全绿）
- `CommandExecutionSelfTest` **504/504**；`crafting_probe` **15/15**；`container_round2` **66/66**；
  `command_probe` **466/466**（`host_exit=0`）；`functional` op **41/41** / nonop **32/32**；
  `harvest_probe` **44/44**；`mob_probe` **14/14**；`dimension_probe` **14/14**。

## 4. 边界与未覆盖（如实）
- **只重映射 `@Inject`/`@ModifyVariable` 的 `method`(+desc) 与 `@At(target=...)`**：
  `@Shadow` / `@Accessor` / `@Invoker` 的 named 成员名尚未重映射（`@Shadow` 字段还需改写
  handler 字节码里的字段引用才能生效；当前跳过项里未出现 `@Shadow` 失配）。
- **仅非 named 影子树启用**：named 树的 mixin 注解已是 named 名，不重映射；SRG 树代码路径
  与 intermediary 共用 `openNamespace`，若 SRG refmap 为 `named:srg`，当前 `mappings`
  取值可能不对（未在 SRG 树实测，失配时按 tolerant skip，不会崩溃）。
- **refmap 值 owner 与目标类不一致时不校验**（真实 Mixin 会校验 owner 归属）；我们的匹配
  仍以目标类中实际存在的方法/调用为准，owner 不符只是匹配不到。
- **`@At` 其它选择器（FIELD/LOAD/STORE/NEW/JUMP/INVOKE_ASSIGN/ModifyConstant/@Redirect/
  @ModifyArg）仍未实现**；`shift`/`args`/`slice` 仍拒绝。
- **生成树 dispatch 桩（cannotDispatch + ATHROW）目标无 RETURN 注入点**：涉及 datafix
  schema（`class_1238`/`class_1254`）的 TAIL/RETURN 注入无法匹配；这是影子树生成策略边界，
  与 refmap 无关。
- **验证口径**：screen 19/19 + 13 目标 heavy（含 2 个瞬时重跑）+ REL 证明无回归；refmap 恢复
  的 9 个注入点的深层玩法未逐一断言（如 fish 斧/繁殖/炼药、graveyard 告示牌/树生成）。
