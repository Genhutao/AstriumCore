# 第 111 轮（B4-54）：graveyard `/horde trigger` 真实生成原生生物（EntityType 工厂 → 实体构造 → native summon）

基线：`94ea7c2`（B4-53）。上一轮 `/horde trigger` 已越过 `getLevel → getRandom →
getHeightmapPos`，停在 `EntityType.create(Level, EntitySpawnReason)` 未建模；`/chronicle reset`
已真实可用（静默执行 + 下发 `graveyard:chronicle` payload）。

本轮把 `/horde trigger` 从"部分失败"推进到 **真实生成世界内生物**：真实调用模组实体工厂
构造 `HordeGraveyardEntity` 子类实例，经真实 `ServerLevel.addFreshEntityWithPassengers`
链路调用 native `worldSummon` 在命令位置生成 graveyard 原生生物（客户端收到 Add Entity
0x01，可被原版 AI 驱动追击/攻击）。

## 1. 改动

### 1.1 `EntityType.create(Level, EntitySpawnReason)`（`method_5883`）
- 新增 `entityTypeCreate(type, level, reason)`：读取真实 `EntityType.factory`
  （`field_6101`，`class_1299$class_4049` = `EntityType$EntityFactory`），经反射调用其真实
  `create(EntityType, Level)`；模组工厂 lambda 真实执行并构造出
  `HordeGraveyardEntity` / `CorruptedIllager` / `CorruptedVindicator` 等实体实例。
- 构造后补齐 shadow 构造链未初始化的 `Entity.random`（`field_5974`）为真实
  `RandomSource` 代理（以世界种子/序号混合派种；每个实体独立流）。
- 记录实体 → `minecraft:entity_type` 注册 id（`contentByRegistry` 反查）供生成时使用。

### 1.2 实体坐标/方块位置
- `Entity.setPos / moveTo(DDD)`（`method_5814`）→ `entitySetPos`：记录真实坐标。
- `Entity.blockPosition()`（`method_24515`）→ `entityTrackedBlockPosition`：由记录坐标构造
  真实 `BlockPos`（供模组 `setRandomPatrolTarget` 取 `blockPosition().offset(...)`）。
- `BlockPos.offset(III)`（`method_10069`）→ `blockPosOffset`：真实坐标偏移后返回新
  `BlockPos`。

### 1.3 模组 `finalizeSpawn` 依赖链
- `Mob.getNavigation()`（`method_5942`）→ `mobGetNavigation`：返回绑定了 512B shadow
  内存的真实 `GroundPathNavigation`（`class_1409`）壳；模组 `CorruptedIllager.finalizeSpawn`
  会强转 `(GroundPathNavigation) getNavigation()` 并写导航字段（`class_1408.method_70687`
  等），绑定后不再 `nativePtr=0`。
- `PathNavigation.stop()`（`method_6340`）→ `pathNavStop`：no-op（Java AI 导航未建模，
  native 生物由 C++ AI 驱动）。
- `Mob.finalizeSpawn(...)`（`method_5943`）→ `mobFinalizeSpawn`：基类路径直接返回
  `groupData`；模组子类覆写（如 `CorruptedIllager.finalizeSpawn`、`HordeGraveyardEntity`）
  真实执行。
- `ServerLevel.getCurrentDifficultyAt(BlockPos)`（`method_8404`）→
  `levelCurrentDifficultyAt`：真实 `DifficultyInstance`（`class_1266`；难度枚举取
  `NativeBridge.worldDifficulty()`、时间取 `worldtimeDayTime()`；区域难度因子按 0 基线，
  未做 moon/区域缩放——诚实边界）。

### 1.4 `ServerLevelAccessor.addFreshEntityWithPassengers(Entity)`（`method_30771`）
- 新增 `levelAddFreshEntityWithPassengers(level, entity)`：
  - 仅接受经 `EntityType.create` + `setPos` 得到、且能反查到注册 id 的实体；否则抛
    `UnsupportedOperationException`（不把未知 Java 实体假装加进世界）。
  - 调用真实 `NativeBridge.worldSummon(typeId, x, y, z)`（与 `/summon <mod:entity>` 同一
    native 生物子系统；>0 网络实体 id 即成功），失败按 `worldLastError()` 抛
    `IllegalStateException`（不伪造成功）。

### 1.5 `Mob.populateDefaultEquipmentSlots / populateDefaultEquipmentEnchantments`（`method_5964` / `method_5984`）
- 首次合并批次重跑暴露：部分 horde 生物组合在模组 `finalizeSpawn` 中调用
  `Mob#populateDefaultEquipmentSlots(RandomSource, DifficultyInstance)`，C++ dispatch 无法
  携带参数而抛 `UnsupportedOperationException`（单根采样到另一组生物时未触发）。
- 新增 `mobPopulateDefaultEquipmentSlots` / `mobPopulateDefaultEquipmentEnchantments`
  （base Mob 上重写为 no-op）：实际生物由 native `worldSummon` 子系统初始化（与 `/summon`
  同一 native 装备/属性路径）；**边界**：Java 侧模组装备/附魔逻辑不生效，native 生物初始化
  不读取 Java `HordeGraveyardEntity` 装备字段。
- 修复后 graveyard 单根 `failed=[]`，两命令均 `usable`。

### 1.6 重型探针：严格侧效 + 伤害归属
- `the-graveyard-fabric`：`horde trigger` 期望改为 `usable`；**要求命令窗口内实测到
  ≥1 个 Add Entity(0x01) 帧**（`side_effect_add_entities` / `side_effect_spawn_ok`）才算
  成功，仅有回执文字不算。
- `mob_entity_loot` 的 `entity_real_attack_damage` 改为只统计**本次 `/summon` 的目标生物**
  （按 `attacker wire=<net_id>` 过滤）造成的伤害：horde 真实生成的原生生物（dmg 3.5）不再
  污染 ghoul（4.0）攻击力检查；原始全量 `attack_damages` 仍保留记录。

## 2. 实测

### 2.1 graveyard 单根（`build/tmp/lead17/join-r111-gy7.log`，`MCCHAJIAN_CMD_DEBUG=1`）
- `failed=[]`；`commands_expectations: met=2/2, expects_usable=true`：
  - `/chronicle reset`：`usable / executed_no_reply`，4 条 join 同步 + 命令期 1 条
    `graveyard:chronicle` payload（共 5 条）；
  - `/horde trigger`：`usable / responded`，回执 **`Spawned a graveyard horde.`**（无
    `Command failed`），命令窗口内实测 Add Entity(0x01) 侧效；
- **真实生成证据（host.log）**：`/horde trigger` 执行后连续 `mob SPAWN`（wire=20..33，
  type=164/166，hp=20/25），各 `-> Add Entity(0x1,type=...) -> 1 player(s)`；实际一次生成
  10+ 只原生 graveyard 生物（SpawnHordeCommand 循环 10 次 × 1~2 只；含 captain 判定）。
- **原生 AI 生效**：随后日志出现 `play mob melee IGNORED: victim=1 is in creative mode ...
  attacker wire=20 dmg=3.50` 等——horde 生物由 native AI 追击并尝试攻击（creative 玩家
  按原版规则免伤）。
- `server.mob_entity_loot` 全子项 true（`attack_damages_summoned=[4.0]`；3 只 ghoul 各 3 刀
  击杀，掉落 2 个 `graveyard:corruption`（1549）并拾取）；horde 生物（3.5 伤害）不再干扰。
- 说明：horde 生物由 native 子系统生成；Java 构造出的 `HordeGraveyardEntity` 实例上的
  `setPatrolLeader/setHordeCaptain/setRandomPatrolTarget` 设置**不会**随 native
  `worldSummon` 传递（native 侧无 captain/patrol 标记）。因此：生物真实生成、真实 AI
  追击/攻击；graveyard 的"队长/巡逻目标"Java 行为未生效（诚实边界）。

### 2.2 构建与自测
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.3 全量屏幕（`screen-ofqmgrbq/large/screen.log`）
- `large 19 32 0 679`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **679 MiB**；事件 WARN
  **1 条（未变）**：streams `ServerChunkCache#randomState()`。

### 2.4 REL 9 项顺序回归（最终构建）
- **首次 r111**（`build/rel-r111/`，18:11–18:19）：8/9 exit=0；`command_probe.py` 465/466，
  唯一失败 `banlist.players lists ProbeC with source/reason`：宿主日志显示 `/banlist players`
  正常 `reply_lines=2 | System Chat(0x77) * 2`，但探针聚合到 `"There are 1 ban(s): | "` +
  一段原始 component 字节，第二行未按文本解出（协议聚合偶发；同次 `banlist.all` 通过）。
  与运行时改动无关；最终构建重跑见下。
- **最终 r112**（`build/rel-r112/`，`rel-r112-*.log`，18:51–19:00）：全部 9 项一次顺序通过
  （exit=0，无重试）：`CommandExecutionSelfTest` **504/504（2079 ms）**、crafting 15/15、
  container **66/66**、command **466/466**（banlist 检查恢复通过，确认 r111 为探针聚合
  偶发）、functional op **45/45** / nonop **36/36**、harvest 44/44、mob 14/14、dimension 14/14。

### 2.5 重型 13 根真实进服（最终 `join-r111b-final.log`，19:00–19:28）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**，一次批次全部通过
  （含 `the-graveyard-fabric` `failed=[]`，`Mob` 装备 no-op 修复后合并批次随机生物组合不再
  触发缺陷）。
- **`the-graveyard-fabric`**：`commands_expectations: met=2/2, expects_usable=true`：
  - `/chronicle reset`：`usable`（静默执行 + 下发 chronicle payload）；
  - `/horde trigger`：`usable`，回执 `Spawned a graveyard horde.`，命令窗口实测
    Add Entity(0x01) 侧效（`side_effect_add_entities >= 1`）；
  - `server_mob_entity_loot` 全子项 true（ghoul 攻击力 4.0 仅统计被 summon 目标；
    horde 3.5 伤害不再污染）；`custom_payloads_received` **5 条**（4 join + 1 chronicle reset）。
- 逐根 custom：roadweaver 3 × `map_access_sync`、graveyard 5 × `chronicle`，其余 11 根 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end `ServerChunkCache#randomState()`；
  无 JOIN/SERVER/初始化/建壳 WARN；`cc-tweaked` dump 仍 usable 文本回退、0 WARN。

## 3. 残余边界

- **horde 队长/巡逻标记**：native `worldSummon` 只按 type+pos 生成生物；Java 侧
  `HordeGraveyardEntity` 的 `setPatrolLeader/setHordeCaptain/setRandomPatrolTarget` 状态不
  进入 native 生物；native 生物以自身 AI 追击/攻击（实测 dmg 3.5，creative 免伤）。
- **Java `finalizeSpawn` 语义**：基类 `mobFinalizeSpawn` 直接返回 groupData；模组覆写真实
  执行但依赖的导航为无 AI 的绑定壳（`stop()` no-op）；实体装备/属性等 native 侧由
  `worldSummon` 原生初始化，Java 侧 `finalizeSpawn` 效果不落库。
- **`getCurrentDifficultyAt`**：真实难度枚举+时间，区域难度因子按 0；未实现月相/区域缩放。
- **`serverLevelRandom`**：真实 `java.util.Random` 代理，非原版 Xoroshiro 序列。
- **`addFreshEntityWithPassengers`**：仅支持经 `EntityType.create` 且可反查注册 id 的实体；
  vanilla/未映射 Java 实体如实拒绝；实体乘客（passengers）未处理。
- `Entity.random` 为构造后注入；`Entity` 其余构造期字段（level/rotation 等）仍由 shadow
  构造链决定，未逐字段桥接。
- 既有：streams `RandomState`/noise 未建模；动态注册表空视图；`DimensionDataStorage` 仅内存；
  BlockState 一般查询未接入；WorldData 特性掩码/规则默认值/天气未桥接；CCA Scoreboard 手动
  容器；fish 枚举扩展 mixin；Component 流 codec；DataFixers VerifyError；ChunkHolder
  `updateFutures*`；ARM64 等不变。

## 4. 复现

```bash
# graveyard 命令 + horde 真实生成
MCCHAJIAN_CMD_DEBUG=1 python -B -X utf8 tools/server-bench/heavy_join_probe.py \
  --slug the-graveyard-fabric --shadow build/fabric-r12z/classes-real-intermediary
```
