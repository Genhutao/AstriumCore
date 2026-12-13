# lootgen —— 方块行为引擎数据生成（P1-03）

**产物（已入库、禁止手改）**：
- `java/rt/src/org/bukkit/block/BlockBehaviorData.java` —— 生成型常量表（掉落程序、
  逐 state 形状/可燃/碰撞位平面、block_state_property 逐 state 真值、材质表）；
- `reference/mcdata/loot_tables.json`（不纳入版本库，见 `.gitignore`）——客户端 jar
  原版掉落表的规范化导出产物。

**手写运行期**：`java/rt/src/org/bukkit/block/BlockBehavior.java`（求值引擎，0 JNI、
0 反射、0 运行期 JSON 解析）。

---

## 1. 数据真源（两条，缺一不可）

| 数据 | 真源 | 为什么不能用别的 |
| --- | --- | --- |
| 掉落表 | 客户端 jar `build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar` 的 `data/minecraft/loot_table/blocks/*.json`（1083 张） | 与 1.21.11 版本严格一致的原版数据包 |
| 方块↔掉落表键 | 服务端 jar NMS `Block.getLootTable()`（探针） | 墙上的火把/告示牌等**共用基础方块的表**，按方块名反推会错 |
| 可燃性 | NMS `BlockState.ignitedByLava()`（= Paper `CraftBlock#isBurnable`） | `BlockBehaviour$Properties` 的代码字段，客户端 jar / blocks.json 都没有 |
| 碰撞/描边形状 / isSolid | NMS `BlockState.getCollisionShape/getShape/blocksMotion`（**逐 state**） | 形状逐 state 变化（如 snow layers=1 碰撞为空、≥2 非空）；blocks.json 只有二值 boundingBox |
| isCollidable | NMS `BlockBehaviour.hasCollision`（方块常量） | 与碰撞形状是否为空不是一回事（light/powder_snow 等差异） |
| 掉落表 `block_state_property` 条件 | NMS 对每个 (block, properties) 请求**逐 state 求值**的真值位表 | state id ↔ 属性值枚举顺序只有 NMS 自己知道 |
| 方块/state 区间 | `reference/mcdata/blocks.json`（P3a 注册表输入） | 与 `com.mcchajian.rt.BlockRegistry` 同一数据源；本工具逐项断言一致 |
| 物品名→Material | `java/rt/src/org/bukkit/Material.java` 枚举常量 | 生成期校验（缺失即 fail-fast） |

> 权威性对拍：`reference/mcdata/blocks.json` 与 PrismarineJS 上游
> `raw.githubusercontent.com/PrismarineJS/minecraft-data/master/data/pc/1.21.11/blocks.json`
> **1166 方块名与 state 区间逐项一致**（0 差异）。

### 探针环境坑（唯一）

Paper 服务端 jar 内置 patched `com.mojang.logging.LogUtils`（含 `getClassLogger`），
**必须先于 `_testserver/libraries` 的同包类**放进 classpath，否则 `Bootstrap.bootStrap()`
抛 `NoSuchMethodError`。`export_block_props.py` 已固定该顺序。

另：`CollisionContext.empty()` 必须在 `Bootstrap.bootStrap()` 之后**局部**取得；
写成 `static final` 字段会让类初始化早于 bootstrap（`BuiltInStack→Item→BuiltInRegistries`
提前注册 → `IllegalArgumentException: Not bootstrapped`）。

---

## 2. 重建命令（仓库根，Windows）

```bash
# 1) 掉落表导出（客户端 jar -> reference/mcdata/loot_tables.json）
python tools/codegen/lootgen/export_loot.py            # 追加 --check 只校验

# 2) NMS 探针（需要本地 _testserver：versions/1.21.11/paper-1.21.11.jar + libraries/）
python tools/codegen/lootgen/export_block_props.py     # 追加 --check 只校验

# 3) 编译成 Java 常量表
python tools/codegen/lootgen/gen_java.py               # 追加 --check 逐字节确定性校验

# 4) 构建 + 自检（自检打印 [blockbehavior] 行；不设环境变量时零输出）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
MCCHAJIAN_BLOCKBEHAVIOR_SELFTEST=1 mcchajian_host.exe 40 --fast
```

确定性：三份产物的 JSON/Java 都由固定排序 + LF + 固定格式生成；`--check`
逐字节比对，同一输入两次运行完全一致。

---

## 3. 掉落表编译语义（与 vanilla 1.21.11 逐项对齐）

支持的：
- 表 `type=minecraft:block`；`pool rolls` 恒 1.0、`bonus_rolls` 恒 0.0（全量核对，异常即拒绝）；
- entry：`minecraft:item` / `minecraft:alternatives`（first-match；嵌套 alternatives 按
  先序遍历展平，顺序与 vanilla `ComposableEntryContainer.or` 完全一致）；
- condition：`survives_explosion`→真；`match_tool`→**假**（工具影响明确否决，等价“无工具”）；
  `random_chance`→RNG；`table_bonus`→RNG(chances[0])（附魔等级 0）；`any_of`/`all_of`/`inverted`；
  `entity_properties`（空 predicate）→实体在场（1.21.11 仅 snow/chorus_flower）；
  `block_state_property`→逐 state 真值位表（NMS 探针导出，精确）；
  `location_check`→邻居 offset 处的 state 经 {@code NeighborStates} 回调读取，再用
  (block,state) 真值表判定（tall_grass/large_fern 的上下半一致性；selftest 有正向
  端到端验证：写入下半+上半后 200 次掉落恰为 ~12.5% 种子、无其它物品）；
  function 自身的 conditions（如 slab 的 type=double）同样编译；
- function：`set_count`（constant / uniform / binomial，含 add）、`apply_bonus`（附魔等级 0
  = 原值，`ore_drops`/`uniform_bonus_count`/`binomial_with_bonus_count` 三式逐式核对字节码）、
  `limit_count`（`IntRange` 语义：仅 min / 仅 max / 两端 clamp）、`explosion_decay`（无爆炸=原值）、
  `copy_components`（本运行时无 BlockEntity 模型 → 无组件可复制）。

明确否决（整块 `getDrops` 抛 UOE，消息点名缺什么，绝不返回半对结果）：
- `minecraft:dynamic`（需要方块实体内容：decorated_pot）；
- 依赖方块实体内容的 `getDrops` 重写（moving_piston）；
- `copy_state`（需要逐 state 属性系统：铜傀儡雕像 8 块）。

已知边界（写在 `BlockBehavior` 文件头）：
- 本运行时无 world RNG：随机判定用 `ThreadLocalRandom`（**分布一致、序列非世界种子**）；
- 工具影响（精准采集/时运/剪刀/正确工具门槛）**明确否决**：`getDrops(tool)` 的 tool 不参与计算；
- `count<=0`（蘑菇方块 uniform 负值被 limit 到 0）不产出物品；
- 无 BlockEntity：容器类只掉“空容器”物品（无自定义名/内容组件）。

覆盖统计（1166 方块）：**953 STATIC（确定性配方）/ 182 PROGRAM（随机或 state/实体/邻居条件）/
21 EMPTY / 10 UNSUPPORTED**；共编译 1081 个 pool、1104 个叶、458 个函数、
289 条条件指令、237 条 block_state_property 逐 state 真值请求（location_check 复用同表）。

---

## 4. 运行期性能形态

- 确定性方块 → `STATIC` 配方表：`blockIndex → (材质, 数量)` 切片，一次数组读 + `ItemStack` 分配，
  无任何条件求值（实测引擎路径 ≈ 7–10 ns/op，含 1 个 `ItemStack` + 1 个 `ArrayList`）；
- 含随机/state/实体条件 → 扁平 `池→组→叶→函数` 数组 + 后缀条件表达式 + `long` 位栈求值
  （0 分配、0 装箱；实测 oak_leaves RNG 路径 ≈ 25–30 ns/op）；
- 逐 state 形状/`blocksMotion` 分类 → 2 bit / 1 bit 位平面（0 分配直接返回单例 VoxelShape）；
- 所有大数组以十六进制字符串常量存储、类初始化时线性解码（避免 JVM 单 `<clinit>` 64KB
  “code too large”上限；见 `gen_java.py` 注释）。
