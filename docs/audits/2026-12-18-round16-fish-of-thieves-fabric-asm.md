# 第 16 轮审计：fish-of-thieves（Fabric-ASM 枚举扩展 / NBT / CustomData）→ 19/19

日期：2026-12-18
基线：`51dad1b`（第 15 轮；全量严格屏幕 `initialized=94 failed=1`，唯一失败 `fish-of-thieves`）。
目标：让 `fish-of-thieves` 的 `onInitialize` 严格通过，重型根模组 `strict root-init` 达到 19/19。

## 结果

- 单模：`fish-of-thieves` `strict root-init=1/1` 通过（`screen_heavy --only fish-of-thieves --require-roots`）。
- 全量干净屏幕（r12z）：见下文「r12z 全量结果」。
- 过程中 `fabric-asm` 日志（真实输出）：
  ```
  [mod] fabric-asm: hookUp ok (xyz.bluspring.fork.mm.api.ClassTinkerers)
  [mod] early-riser id=fishofthieves class=com.stevekung.fishofthieves.fabric.asm.EarlyRisers
  [mod] fabric-asm: enum-extensions=1 replacements=1 generated-classes=0
  [mod] fabric-asm: enum transform key=net/minecraft/class_4763$class_5486
  ```
  `generated-classes=0` 是 finish 时（early riser 之后、枚举类加载之前）的计数；实际常量子类字节在枚举类定义时由
  `EnumExtender` 经 `ClassTinkerers.define` 写入 `clazzes`，由 `ShadowClassLoader` 直接提供。

## 根因链与修复

| # | 现象 / 根因 | 修复 |
|---|---|---|
| 1 | `ClassTinkerers.getEnum(GrassColorModifier, "FISHOFTHIEVES_TROPICAL_ISLAND")` 失败：`mm_kilt:early_risers` 入口被忽略、`ClassTinkerers` 未 `hookUp`、Fabric-ASM 的 mixin 插件 `Plugin.onLoad`（依赖 Sponge 内部）未运行 → 枚举扩展从未登记 | 新增 `com.mcchajian.rt.mod.FabricAsmCompat`：`ModLoader.initializeAll` 在任何模组入口点前 `prepare(sharedPrimaryLoader)` 反射调用 `ClassTinkerers.INSTANCE.hookUp(noopUrlConsumer, clazzes, replacers, tinkerers, enumExtensions, postTinkerers)`；`ModDiscoverer` 解析 `mm_kilt:early_risers`/`fabric-asm:early_risers` 到 `ModMetadata.entrypointsEarlyRisers`；`ModLoader.runFabricAsmEarlyRisers()` 实例化并 `run()`；`finishEarlyRisers` 等价 `Plugin$4`+`Plugin.getMixins`：对每个 `EnumAdder` 反射调 `EnumExtender.makeEnumExtender(adder)` → `ClassTinkerers.addTransformation(adder.type, …)`，对 `addEnumSubclass` 的 `structClass` 调 `EnumSubclasser.makeStructFixer(...)` → `addReplacement(...)`（父 struct 同理） |
| 2 | `EnumSubclasser` 用 `EnumSubclasser.class.getResourceAsStream("<structClass>.class")` 读取 struct 类；`Class.getResourceAsStream` 把相对名解析到 `xyz/bluspring/fork/mm/` 包下 → 找不到 `com/stevekung/.../TropicalIslandGrassColorModifier` | `ModClassLoader.findResource` 在直接查找失败且路径以 `xyz/bluspring/fork/mm/` 开头时剥离前缀回退到模组 jar 真实资源 |
| 3 | `StructClassVisitor.<clinit>` 调 `Type.getDescriptor(org.spongepowered.asm.mixin.Mixin.class)` → `NoClassDefFoundError`；`EnumSubclasser` 用 `org.spongepowered.asm.util.Annotations.getInvisible/getValue/setInvisible` 读写 `@CorrectedMethod(s)` → CNFE | 新增 `com.mcchajian.rt.mixin.SpongeApiSupport`（桥接 `SpongeApiClassLoader` 生成的 Sponge 注解类型身份）并在 `ModClassLoader.findClass` 末尾回退；新增真实实现 `org.spongepowered.asm.util.Annotations`（ASM AnnotationNode 的 key/value 读写，语义同 Sponge） |
| 4 | `NoSuchMethodError: class_4763$class_5486.<init>(String,int,String)`：Fabric-ASM 生成的常量子类调用真实枚举构造器 `(name, ordinal, args)`；影子枚举 shell 只有 javac 隐式无参构造器，且常量无参 | 生成器枚举 shell 通用化：从 classfile index 的 `constructors` 记录真实枚举构造器（`(String name,int ordinal,...)` 前缀、`()V` 占位过滤），单一安全构造器时生成对应 Java 构造器（单 String 参数且存在 `id`/`name`/`serializedName` 字段时赋给该字段）；常量按参数声明（该 String 参数取小写常量名，其余安全默认值）；`getSerializedName()` 先返回已填充的 name 字段再回退常量 switch（动态追加常量即返回构造器传入的序列化名） |
| 5 | `UnsupportedOperationException: CustomData#update(DataComponentType, ItemStack, Consumer)V`：fish 的 `FOTMobBucketItem.createRandomBucket` 在 `onInitialize` 构造渔夫交易时写 `DataComponents.BUCKET_ENTITY_DATA`；`CustomData` 全部是 dispatch stub、`CompoundTag` 也是 stub；且 `DataComponentGetter.getOrDefault` 的生成实现委托给组件 map 的 `getOrDefault`（循环/空指针） | 新增 `ShadowNbt`（`class_2487` 的 `field_11515` map 真实 put*/get*Or/contains/get/copy/isEmpty/size/keySet/entrySet/forEach/remove/getCompoundOrEmpty）、`ShadowCustomData`（`EMPTY/of/update/set/isEmpty/copyTag/matchedBy`，走真实 ItemStack 组件 `method_58695`/`method_57379`/`method_57381`）、`ShadowComponents.getOrDefault`；`class_9279.field_49302`（EMPTY）静态种子；对应 curated `java_native` 规则 |

## r12z 全量结果

```
large 19 32 0 578  initialized=95 failed=0 jar-errors=0 mixin-targets=254
strict root-init=19/19  exit=0
ok = big-globe, roadweaver, cc-tweaked, moderner-beta, fish-of-thieves,
     streams-reflowing, farmers-delight-refabricated, friends-and-foes,
     the-graveyard-fabric, roguelikedungeons, biomes-o-plenty, oh-the-biomes-weve-gone,
     decocraft, artifacts, frostiful, repurposed-structures-fabric,
     critters-and-companions, magic-vibe-decorations, prefab
```

- 基线轨迹：r12n `93/2, 17/19` → r12u `94/1, 18/19` → **r12z `95/0, 19/19`**。
- 回归（r12z）：`heavy_join_probe --slug artifacts` → `JOIN_OK`；`--slug big-globe` → `JOIN_OK`
  （`bridge_ok=true`，`/mod-content` + bigglobe 5 条命令）；红石 round3 **44/44 PASS**；
  流体 round2 **12/12 PASS**。

## fish-of-thieves 进服实测

`heavy_join_probe.py` 新增 `fish-of-thieves` 目标（`fishofthieves:banana_leaves` /
`fishofthieves:banana_shoots` 方块、`fishofthieves:banana` / `fishofthieves:coconut` 物品）：

```
[heavy-join] fish-of-thieves -> JOIN_OK; root init; at least one world command succeeded
  root_init=True join=True content_state=world_command_only bridge_ok=True
  PASS mod_blocks_visible / mod_blocks_recognized / mod_items_recognized /
       mod_content_command_works / mod_commands_registered / mod_entities_*
  FAIL content.mod_items_visible :: 0/2 (java_only=2)      ← 世界层模组物品缺口（全局性）
```

## 既有自测回归（r12z 源码，standalone JVM）

| 套件 | 结果 |
|---|---|
| `CommandSelfTest` | PASS 35/35 |
| `CommandExecutionSelfTest` | PASS 285/285 |
| `TabTrimSelfTest` | PASS 12/12 |
| `NamespacedKeySelfTest` | PASS 19/19 |
| `PermissionSelfTest` | PASS 54/54 |
| `ScoreboardSelfTest` | PASS 70/70 |
| `ChatSelfTest` / `MessageSelfTest` | PASS 93/93 / 57/57 |
| `BossSelfTest` | PASS 34/34 |
| `SchedulerSelfTest` | PASS 18/18 |
| `ResourcePackSelfTest` | PASS 23/23 |
| `RecipeSelfTest` / `PlayerDataSelfTest` / `MixinSelfTest` | 环境夹具缺失（standalone 无 datapack table / 宿主 server-dir / `gen-nms/build/tmp/compile-real` 影子目录）；非本轮回归 |

## 仍未覆盖 / 下一轮设计（世界层模组物品 `/give`）

- `/give <player> mod:item` 当前被 `ModContentBridge.BoundaryCommand` 拦截为边界回复
  （`mod_items_visible` 0/2，`java_only=2`，big-globe / fish-of-thieves / artifacts 一致）。
- 现有链路：`BuiltinCommands` 的 `GiveCommand` 只认 `Material.matchMaterial`；`ItemStack` 只有
  `Material` 字段；协议 774 的物品栈 = `count + itemRegistryId + DataComponentPatch`，item id 来自
  Java `InventoryBridge.networkItemId()` / `ContainerStackCodec`（`ItemRegistryIds` 1505 项 +
  `ItemComponentDefaults` 原型表，`BY_PATH` 只含原版材料）；C++ 侧只做 VarInt 编码、不查表；
  `config Registry Data` 目前只含原版条目（`registry_data_has_mod_namespace_entries` 失败）。
- 可行落地（需一次 Java+协议改动，下一轮做）：
  1. `ModItemRegistry`：给 `RealShadowRuntime` 里 `minecraft:item` 注册的模组条目分配运行时
     item id（从 1505 起，懒分配/按 CONTENT 顺序），提供 id↔`ns:path` 映射；
  2. `ItemStack` 增加 mod-item 表示（`modItemId` + `runtimeItemId`；`isEmpty`/`isSimilar`/堆叠上限
     走 mod 分支，`getType()` 对 mod 物品返回明确的哨兵并在 API 侧新增 `getModItemId()`）；
  3. `ContainerStackCodec` / `InventoryBridge.networkItemId` / `itemComponents` 支持运行时原型
     （max 64、空 patch），`GiveCommand` 对带命名空间且命中 `minecraft:item` 注册表的 id 走
     `ItemStack.modItem(...)` → 真实 41 槽背包 `addItem`；`BoundaryCommand` 放行 `give` 分支；
  4. `config Registry Data` 追加模组 item 条目（与 `registry_data_has_mod_namespace_entries` 对齐），
     并补 `heavy_join_probe` 的 `mod_items_visible` / 背包槽位回归；
  5. 真实 vanilla 客户端仍不认未同步的模组物品（与模组方块/实体相同边界，需要 Fabric registry
     sync 语义的客户端；probe 的 bot 以 registry data 解析为准）。

## 仍未覆盖（其他）

- 模组实体 `/summon` 仍 `java_only`（C++ 实体池为原版生物表）。
- 19 个原版命令占位（`attribute data datapack debug fillbiome function jfr loot perf place
  publish recipe return schedule setidletimeout spectate tick timings transfer`）。
- 枚举扩展只对「单一安全构造器」的枚举 shell 生成真实构造器；多构造器/复杂参数枚举保持旧
  shell 行为（Fabric-ASM 若扩展这类枚举会如实失败）。
