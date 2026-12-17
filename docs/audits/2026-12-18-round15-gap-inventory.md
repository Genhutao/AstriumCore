# 第 15 轮：剩余缺口清单与下一步设计（2026-12-18）

基线：`7c5cd48`（第 14 轮；全量严格屏幕 `initialized=94 failed=1`、`strict root-init=18/19`；仅 `fish-of-thieves` 失败）。
本轮先把「当前真实剩余缺口」按可复现证据重新盘点，并修掉一处自测漂移；后续轮次按本清单推进。

## 1. 重型模组兼容（目标 2）

| 项 | 当前状态 | 证据 |
|---|---|---|
| 19 个重型根模组 onInitialize 严格通过 | **18/19** | `screen_heavy --only large --require-roots`：`initialized=94 failed=1`，`strict root-init=18/19`，`mixin-targets=254` |
| `fish-of-thieves` | **失败（唯一）** | `ClassTinkerers.getEnum(GrassColorModifier, "FISHOFTHIEVES_TROPICAL_ISLAND")`：`IllegalArgumentException: Unable to find ... in class net.minecraft.class_4763$class_5486`（`BiomeSpecialEffects$GrassColorModifier`，影子树里的真实 Java 枚举 shell，没有该常量） |
| 其余 18 个的进服/内容 | 已测 | `heavy_join_probe`：`artifacts` `JOIN_OK`（java_only）；`big-globe` `JOIN_OK`、`verdict.bridge_ok=true`、5 条命令（`bigglobe:locate/respawn/evaluate/dumpRegistries` + `mod-content`）、`/setblock bigglobe:charred_door` 成功、`/mod-content` 列出 100+ 模组内容 |
| 模组**物品**进世界层（`/give`） | **缺口** | `heavy_join_probe`：`/give HeavyProbe bigglobe:charred_door` → “registered by mod in the Java registry ... world layer cannot hold it”；`mod_items_visible` 0/2（`java_only=2`）；`artifacts` 同样 `java_only` |
| 模组**实体**进世界层（`/summon`） | **缺口** | `RealShadowRuntime.ContentEntry.worldBoundary()`：entity_type → “C++ mob/entity pool (vanilla mob types) not dynamically extended；/summon not available”；`ModContentBridge.BoundaryCommand` 仅放行已镜像的 mod 方块 |
| 模组**方块**进世界层 | 已支持 | `mirrorBlockToWorldLayer` → `NativeBridge.regRegisterRuntimeBlock`（C++ 运行时方块表，`regstate_runtime.cpp`）；`/setblock` 世界层真实生效 |

### fish-of-thieves 阻塞的精确机制（已查明）

fish-of-thieves 把 `Fabric-ASM-2.5.3.jar`（`mm_kilt`，Fabric-ASM fork）jar-in-jar 打包：

1. `fabric.mod.json` 有自定义 entrypoint `"mm_kilt:early_risers": ["com.stevekung.fishofthieves.fabric.asm.EarlyRisers"]`；
   当前 `ModLoader` 忽略未知分组（日志 `忽略未知 entrypoints 分组 'mm_kilt:early_risers'`），**从未执行**。
2. `EarlyRisers.run()`：经 `FabricLoader.getInstance().getMappingResolver().mapClassName("intermediary",
   "net.minecraft.class_4763$class_5486")` 取类名，然后
   `ClassTinkerers.enumBuilder(type, String.class).addEnumSubclass("FISHOFTHIEVES_TROPICAL_ISLAND",
   "com.stevekung.fishofthieves.fabric.asm.TropicalIslandGrassColorModifier", "fishofthieves:tropical_island").build()`。
3. Fabric-ASM 的机制（已反编译确认）：
   - `ClassTinkerers` 是单例枚举；`hookUp(urlConsumer, clazzes, replacers, tinkerers, enumExtensions, postTinkerers)`
     由 mixin 插件 `xyz.bluspring.fork.mm.Plugin.onLoad` 调用后才把 `enumExtensions` 等字段接上；
     当前运行时的 `mixins.mm_kilt.json` 被扫描为 0 个 mixin 类，`Plugin.onLoad`（依赖 Sponge
     `MixinEnvironment.getCurrentEnvironment().getActiveTransformer()`、`ExtensionClassExporter`、KnotClassLoader
     `addURL` 反射）**没有运行**。
   - `EnumExtender.makeEnumExtender(EnumAdder)` 返回 `Consumer<ClassNode>`：改写枚举 `<clinit>`（追加
     `new <anon子类>("<CONST>", <ordinal>, args...)`、扩 `$values()` 与 `$VALUES`、登记 `EnumExtender.POOL`）、
     通过 `EnumSubclasser.defineAnonymousSubclass(...)` 生成常量子类字节码，并用 `ClassTinkerers.define(name, bytes)`
     把子类字节放进 `clazzes` map；`EnumSubclasser` 还会为 `FOTGrassModifier`/`TropicalIslandGrassColorModifier`
     生成 `struct` 转发（`Plugin.onLoad` 另以 `addReplacement` 注册 `makeStructFixer`）。
   - `ClassTinkerers.getEnum(Class, name)` 只是遍历 `enumClass.getEnumConstants()` 按 `Enum.name()` 查找。

**可行的兼容实现（不需要 Sponge Mixin）**：在 `java/rt` 增加 `FabricAsmCompat`：
1. 模组加载后、入口点初始化前：若 `xyz.bluspring.fork.mm.api.ClassTinkerers` 可加载，反射调用
   `ClassTinkerers.INSTANCE.hookUp(noopUrlConsumer, clazzesMap, replacersMap, tinkerersMap, enumExtensionsSet, postTinkerersMap)`；
2. 执行 `mm_kilt:early_risers` entrypoints（实例化后若 `Runnable` 调 `run()`）；读回 `enumExtensions`；
3. 对每个 `EnumAdder`：把 `type` 归一化为影子树内部名（named→intermediary，经 `MappingSet`），反射调用
   `EnumExtender.makeEnumExtender(adder)` 得到 `Consumer<ClassNode>`；
4. 在 `ShadowClassLoader` 定义枚举类前应用该 consumer；`clazzesMap` 里的生成类由 `ShadowClassLoader` 直接提供；
   `replacersMap`/`tinkerersMap` 里的 `Consumer<ClassNode>` 在 `ModClassLoader.findClass` 变换阶段应用到同名模组类；
5. `ClassTinkerers.getEnum` 随后即可在真实枚举常量数组里找到新增常量。

**已预见的后续长尾**（即使枚举扩展打通也可能继续遇到）：`FishOfThievesFabric.onInitialize` 注册大量
`Fabric DynamicRegistries.registerSynced`（8+ 个 variant 动态注册表）、变体 codec、方块/物品/实体/刷怪/战利品。
需要逐项迭代（每轮 shadow 重建约 6 分钟）。

## 2. 原版命令占位（目标 1）

`BuiltinPermissions` 的 86 个已知命令名 vs `BuiltinCommandRegistry.IMPLEMENTED`（64 个真实执行器，含别名）。
**仍为“明确报错”占位的 19 个**：

```
attribute  data  datapack  debug  fillbiome  function  jfr  loot  perf  place
publish  recipe  return  schedule  setidletimeout  spectate  tick  timings  transfer
```

分类（决定实现路径）：

| 命令 | 需要的真实后端 | 现状 |
|---|---|---|
| `attribute` | 实体属性层。**注意**：Bukkit `McEntity`/native 实体池与 NMS 影子 `AttributeInstance/AttributeMap`（`class_1324`/`class_5131`，`ShadowAttributes` 真实实现）是两套；`/attribute` 目标需落在 native 实体/玩家属性上，或先把属性桥到影子层 | 需设计 |
| `tick` (`freeze/unfreeze/step/sprint/query`) | 宿主 tick 循环冻结/步进（native `jvm_host`/`bridge` 的 begin_tick 推进） | 需 native 改动 |
| `fillbiome` | 世界层 biome 写入（C++ `attrs.cpp` 只读 biome） | 需 native 写入路径 |
| `data` | 方块/实体/存储 NBT 读写（`data get/merge/modify/remove`） | 实体 NBT/存储层未建 |
| `loot` | 战利品表求值 + 掉落物/给物品（`shadow` loot 层存在；世界掉落物实体无） | 部分可做 |
| `recipe` | 配方书：`McPlayer.discoverRecipe/undiscoverRecipe` 目前是 UOE（“缺配方子系统：native 只解析不持久，Java 无配方表”） | 需配方书 + 协议包 |
| `function` / `return` / `schedule` | 命令函数引擎 + tick 调度器 | 未建 |
| `place` | `place feature/structure/jigsaw/template`（worldgen 层已有部分数据；template 无） | 部分可做 |
| `datapack` | 数据包列表/启停（宿主无 datapack 资源管理器；`FileToIdConverter.listMatchingResources*` 已返回空 Map） | 需资源系统 |
| `spectate` / `transfer` / `publish` / `setidletimeout` | 相机/跨服传输/局域网发布/空闲超时 | 网络/会话层未建 |
| `jfr` / `perf` / `debug` / `timings` | 性能采样/调试输出（`/tps` 已有真实 tick 采样，可复用其数据源做部分项） | 低风险可做 |

命令自测：`CommandExecutionSelfTest` 修正 `EXPECTED_IMPLEMENTED` 63→64 后 **285/285 PASS**（`world.*` 因
worktree 内无 `_testserver/world/level.dat` 夹具而 SKIP）。

## 3. 下一步优先级（按收益/风险）

1. **fish-of-thieves 兼容层**（`FabricAsmCompat` + 枚举扩展）→ 冲击 `strict 19/19`；风险在枚举字节码改写与后续动态注册表长尾。
2. **世界层模组物品 `/give`**：给 C++ 加运行时物品表（对齐 `regRegisterRuntimeBlock`）、Java 侧 `ItemStack`/背包允许 mod item
   （`Material` 枚举无法表示 mod 物品，需要独立的 mod-item 表示并按协议槽位编码），并放开 `BoundaryCommand` 的 `give` 分支。
   影响所有模组的真实可玩性（big-globe/artifacts/… 的 `mod_items_visible` 都是 0/2 `java_only`）。
3. 剩余 19 个命令中低风险项：`/perf`、`/debug`、`/timings`（复用 `/tps` 的 tick 采样）、`/attribute`（先做只读 get + 玩家/实体属性桥）、
   `fillbiome`（native 世界层 biome 写）等。

## 复现

```bash
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.command.CommandExecutionSelfTest
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12u/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug big-globe \
  --shadow build/fabric-r12u/classes-real-intermediary \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```
