# 2026-12-17 第 12 轮：bigglobe 从 ClothConfig 混入推进到接口混入墙

## 结论

`big-globe` 本轮**仍未修好**，`onInitialize` 仍抛异常、严格根门禁仍不过。但失败点从「ClothConfig
接口 mixin 被跳过」一路推进到「`BlockEntityType` 需要接口 mixin 边」——中间修掉 7 组真实缺口，
全部是通用修复。

全量严格屏幕无回归：

```
large 19 32 0 557 ['[mod] summary discovered=110 skipped=15 loaded=95 initialized=89
                   failed=6 jar-errors=0 mixin-targets=255'] True
strict root-init=13/19   （与基线一致，13 个 ok 模组不变）
```

`mixin-targets` 249 → 255（多出的由 sibling classpath 与 `@Mutable` 接受带来）。

## 本轮修掉的真实缺口（按 bigglobe 撞上的顺序）

| # | 失败点 | 修复 |
|---|---|---|
| 1 | `BigGlobeConfig_ImplementConfigData` mixin 被跳过：`NoClassDefFoundError: me/shedaniel/autoconfig/ConfigData` | 混入扫描用 `URLClassLoader` 原本只含本 jar；改为把 `jarLoadOrder()` 的全部 jar 放进扫描 classpath（提交 `4208982`）。现日志：`mixin interface ... -> BigGlobeConfig: interfaces=1` |
| 2 | `TypeReificationException: interface net.minecraft.class_2378 should not have type parameters`（AutoCodec `ReifiedType.parameterize(Registry.class, ...)`） | shadow 类丢失类级泛型：`ClassFileIndex` 解析类 `Signature` 的类型参数名 → `ClassMapping.typeParameters` → 类头输出 `<T,...>`（324 个泛型类） |
| 3 | 嵌套 `ExceptionInInitializerError` 根因不可见 | `ModLoader.frames()` 追加 outer→inner cause 链（class+message，最多 6 层） |
| 4 | `MappingResolver.mapMethodName` 返回 owner 类名而非成员名 → `Class.getDeclaredMethod("net.minecraft.class_4970")` 抛 `NoSuchMethodException` → EIIE | 修复 `FabricLoaderBridge.getMappingResolver()` 桩：`mapMethodName`/`mapFieldName` 返回 `args[2]`（4 参签名的成员名），`mapClassName`/`unmapClassName` 仍返回 `args[1]` |
| 5 | `BigGlobeBlocks.register` 的 `IllegalArgumentException: Name mismatch`（`block.getDescriptionId()` 与 `Util.makeDescriptionId("block", id)` 不符） | 见下方「description id 链」五项 |
| 6 | `FlattenableBlockRegistry.register` NPE：`ShovelItem.getPathStates()` 为 null | 初始化 `AxeItem.STRIPPABLES`(field_7898)、`ShovelItem.FLATTENABLES`(field_8912) 为 `new java.util.HashMap()`（`HoeItem.TILLABLES`=field_8023 已有 `ShadowTilling.defaults()`） |
| 7 | `BlockEntityTypeMixin` / `BlockEntityType_AddBlockHook` 被 `@Mutable` 拒绝 | 字段注解扫描接受 `@Mutable`（与 `@Final` 同样「接受并忽略」——生成的 shadow 字段本就非 final 可写） |

### description id 链（第 5 项）拆解

1. **`Block(Properties)` 不保留 Properties**：生成器给子类构造器发 `super(shadowBytes)` 以分配正确
   大小，不调用真实父构造器；`BlockBehaviour` 的 `field_23155`（properties）因此从未被写入。
   修 `ctor_plan.py`：预扫描填完整 `parsed_super`（原来按类名字母序增量填，子类常看到截断的父链），
   对 Block 继承体系（class_2248 的后代）的构造器，若参数是 Properties 且未赋值，就补
   `field_23155=argN`；`class_2248(Properties)` 自身加 `SPECIAL_ASSIGNS`。
2. **`BlockBehaviour.getDescriptionId()`** 原本是 `"block.minecraft.block_" + identityHashCode` 占位；
   改为 `ShadowBlockBehaviour.descriptionId(this)`：读 `field_54005` → 否则读
   `properties.descriptionId`（`DependantName.fixed` 覆盖）→ 否则按 `properties.id` 算
   `"block." + namespace + "." + path`。
3. **`Properties.overrideDescription`** 原本 `expr:this` no-op → 实现为存 `DependantName.fixed(s)`。
4. **`DependantName.fixed/get`** 原本 ABI stub → `ShadowBlockBehaviour.FixedName` 实现。
5. **`ResourceKey` 工厂 + `Registries` 静态字段**：`ResourceKey.create/createRegistryKey/identifier/
   registry/registryKey` 全是 ABI stub（返回 null）；`Registries.BLOCK`（class_7924.field_41254）等
   静态字段从未初始化。新增 `ShadowRegistryKeys`（工厂 + `worldgen/` 路径表），`ShadowGenerator`
   为 `class_7924` 的每个静态 `class_5321` 字段生成真实 registry key 初始化器。
6. 注意：`Properties` 的 `field_54006/54008` 是 slot-backed，setter 只写 slot，helper 必须用
   `getField_*` 读取——第一版读普通字段拿到 null。

## 一个被否决的尝试（如实记录）

让 `ctor_plan` 的「继承链同类型字段」通用 fallback 生效（原代码因拿官方类名比
`net/minecraft/` 前缀而永远不触发）后，修复了 Block 的问题，但也出现误配：`class_2356` 的浮点
参数被赋给 `class_2248.field_23160`（`explosionResistance`）。该通用启发式不安全，已收窄为只处理
Block 的 Properties 参数。收窄前的通用版本（r12d）全量屏幕也是 89/6、13/19，但代码层面仍是错的，
所以没有保留。

## bigglobe 当前阻塞（下一轮入口）

```
ClassCastException: class net.minecraft.class_2591 cannot be cast to
    class builderb0y.bigglobe.mixinInterfaces.MutableBlockEntityType
```

`BlockEntityType_AddBlockHook` 是一个接口 mixin：`implements MutableBlockEntityType`，用
`@Shadow @Mutable Set<Block> field_19315` 和两个实现方法 `bigglobe_getBlocks()` /
`bigglobe_addValidBlock(Block)`。`@Mutable` 现在已接受，但 `MixinTransformer` 对 shadow 目标仍
`interfaceEdges=false`，接口边与方法移植都不生效。

这与 `frostiful`（`RuleCategoryExtensions`）和 `critters-and-companions`（`arch$tab`）是**同一道
墙**：`docs/audits/2026-12-17-shadow-mod-type-visibility.md` 记录过完整尝试——只加接口边 → 变
`AbstractMethodError`；移植方法 → `initialized 87→73`、`strict 12/19→2/19` 的大回归，已回退。
出路是「由影子加载器定义 mixin 接口副本」或重排加载器布局，属于架构级改动。

## 其余失败模组（本轮未动）

| 模组 | 阻塞 |
|---|---|
| `moderner-beta` | `MapCodec$11` cast（需建模真实 codec 形状） |
| `fish-of-thieves` | Fabric-ASM（mm_kilt）的 `IMixinConfigPlugin` 动态生成 mixin 扩展枚举，宿主未实现插件机制 |
| `oh-the-biomes-weve-gone` | data-gen 辅助层（`VegetationPlacements#treePlacement` 等；模组引用 107 个 `data/worldgen` 成员） |
| `frostiful` / `critters-and-companions` | 接口 mixin 墙（同上） |

## 回归验证

| 项 | 结果 |
|---|---|
| 全量严格屏幕（r12f） | `initialized=89 failed=6`，`strict root-init=13/19`，`mixin-targets=255` |
| `heavy_join_probe.py --slug artifacts` | `JOIN_OK`，`/forceload` 五项全 PASS |
| `redstone_round3_probe.py` | 44/44 PASS（piston_anim=on） |
| `fluids_round2_probe.py` | 12/12 PASS |

## 复现

```
SKIP_COVERAGE=1 SKIP_VALIDATE=1 bash tools/server-bench/fabric-mapping/run_fabric_shadow.sh \
  build/fabric-r12f
python -B tools/codegen/gen-nms/netty_buffers.py \
  build/fabric-r12f/mappings/fabric-1.21.11-official-intermediary-named.tiny \
  J:/MC-chajian/build/tmp/server-1.21.11.jar build/fabric-r12f/classes-real-intermediary \
  --libraries J:/MC-chajian/_testserver/libraries
python -B -X utf8 tools/server-bench/screen_heavy.py \
  build/fabric-r12f/classes-real-intermediary build/lite-host/heavy-r5/final/mcchajian_host.exe \
  --pinned --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named \
  --only large --require-roots
```

单类调试技巧：只改 `extra-src` helper 时，把文件拷进 `build/fabric-r1XX/source-intermediary/...`
后用 `javac -cp classes-real-intermediary -d classes-real-intermediary` 重编那一个类即可，省去整棵
影子树重建（~5 分钟）。注意别把临时调试输出留在 `extra-src` 源里。
