# 第 110 轮（B4-53）：模组命令真实执行链——命令源关卡/随机源/列高度 + 命令源玩家连接绑定（保留 CC 文本回退）

基线：`f4113a3`（B4-52）。上一轮重型 `join-r109-final.log` 中 `the-graveyard-fabric`
两个模组命令均为真实失败（探针 `expect_met` 仅因按"注册失败"归类而维持 true）：

- `/chronicle reset` → `ServerPlayNetworking.send(player, payload)` 内
  `NullPointerException: ... class_3244.method_14364 ... because "player.field_13987" is null`；
- `/horde trigger` → `CommandSourceStack.getLevel()`（`method_9225`）返回 null，
  `SpawnHordeCommand` 随即 `level.getRandom()`（`method_8409`）NPE。

本轮把这两个命令的真实执行链补齐，并以真实模组进服 + 命令窗口内 payload 侧效验证。

## 1. 改动

### 1.1 `CommandSourceStack.getLevel()`（`method_9225`）
- 原实现固定返回 null（"宿主没有真实 ServerLevel 对象"）。
- 现：优先读真实字段 `field_9828`（`level`）；否则按命令源玩家（`commandSourcePlayer`）→
  `serverPlayerLevel`，或实体字段 `field_9820` → 真实维度关卡；console/无源回退真实
  overworld `ServerLevel` 壳；仅当 shadow 层不可用（plugin-only 宿主）时返回 null。

### 1.2 `Level.getRandom()` / `ServerLevel.getRandom()`（`method_8409`）
- 新增 `serverLevelRandom(level)`：每关卡一个真实 `RandomSource`（`class_5819`）接口代理，
  底层 `java.util.Random`，种子取 `worldSeed()` 混合关卡身份；`fork` 等派生子流。
- 支持 `nextInt()/nextInt(bound)/nextInt(origin,bound)/nextIntBetweenInclusive/
  nextLong/nextBoolean/nextFloat/nextDouble/nextGaussian/setSeed/consumeCount`。
- 同时注册在 Level 与 ServerLevel 两个目标（`method_8409` 为继承声明）。
- **边界（诚实）**：真实随机行为与种子来源，但不是原版 Xoroshiro/位级同序；仅用于
  模组命令/事件的随机取样，不能用于复现原版确定性序列。

### 1.3 `CommonLevelAccessor.getHeightmapPos`（`method_8598` 接口默认方法）
- 新增 `levelGetHeightmapPos(level, type, pos)`：经 `NativeBridge.storeGet(x,y,z)` 从
  y=319 向下扫描主世界真实存档列，找最高非空气方块（`minecraft:air/cave_air/void_air`
  视为空气），返回真实 `BlockPos(x, y+1, z)`；整列空气回退 `(x,-63,z)`。
- **边界（诚实）**：未区分 `Heightmap.Types`（motion blocking / leaves / fluids 等），
  近似 world surface；仅主世界存档；跨维度无 store。

### 1.4 命令源玩家：真实 `ServerPlayer` 子类 + 连接绑定（CC 文本回退保留）
- 旧行为：`playerForSender` 返回未绑定连接（`field_13987=null`）的合成 `class_3222` 壳；
  CC `PlatformHelper.isFakePlayer` 因此识别为命令源 → `/computercraft dump` 走文本回退；
  但任何模组命令/事件经 `ServerPlayNetworking.send` 真实回包都会 NPE。
- 现：`playerForSender` 生成 **`net.minecraft.class_3222$CommandSourceShell`**（ASM 运行时
  生成 `class_3222` 的真实子类，`DefLoader` 定义），经 `linkPlayerConnection` 绑定
  `ServerGamePacketListenerImpl`（`field_13987` 非空）并由 `PLAYER_SENDERS` 映射回真实
  Bukkit 玩家：
  - `instanceof ServerPlayer` / `field_13987` / 连接回包全部真实可用；
  - `getClass() != class_3222` 使 CC `PlatformHelper.isFakePlayer` 仍判为命令源合成视图
    → `/computercraft dump` 仍走文本回退，不撞未建模的 `ComponentSerialization.STREAM_CODEC`；
  - 若子类生成/实例化失败（`MCCHAJIAN_CMD_DEBUG=1` 会打印真实原因），回退旧未绑定壳，
    CC 文本回退仍可用。
- `commandSourceLevel` 对子类玩家经 `PLAYER_SENDERS` 正确取到真实关卡。

### 1.5 重型探针：静默成功必须带实测侧效
- `the-graveyard-fabric` 期望表：`chronicle reset` → `usable`（原 `registered_failure`）；
  `horde trigger` 仍 `registered`（当前为部分失败，如实保留）。
- `classify_mod_command(..., allow_silent_side_effect)`：空回执仅在
  `expect=usable` 且**命令窗口内实测到新自定义 payload**（`CUSTOM_PAYLOAD_EVIDENCE` 增量，
  记录在 `side_effect_payloads`）时归为 `usable/executed_no_reply`；其他空回执仍为
  `unknown`，不把静默当成功。

## 2. 实测

### 2.1 graveyard 单根（`build/tmp/lead17/join-r110-gy5.log`，`MCCHAJIAN_CMD_DEBUG=1`）
- `failed=[]`；`commands_expectations`: `met=2/2`、`expects_usable=true`。
- `/chronicle reset`：`state=usable`、`classification=executed_no_reply`、`reply=""`、
  `side_effect_payloads=[{"channel":"graveyard:chronicle","bytes":2}]`；`custom_payloads_received`
  从 4 条增至 **5 条**（第 5 条为 issuer 目标 `target=1 bytes=2 rc=1`）；host.log：
  `fabric send channel=graveyard:chronicle target=1 bytes=2 rc=1` +
  `Chat Command "/chronicle reset" -> EXECUTED ... reply_lines=0 ... 0 sent`。命令真实成功并
  向命令执行者下发了模组同步载荷。
- `/horde trigger`：`Spawned a graveyard horde. | Command failed: UnsupportedOperationException:
  shadow: net/minecraft/world/entity/EntityType#create(Lnet/minecraft/world/level/Level;
  Lnet/minecraft/world/entity/EntitySpawnReason;)Lnet/minecraft/world/entity/Entity; ...`
  → 已推进过 `getLevel`、`getRandom`、`getHeightmapPos` 三层，剩余阻塞为真实实体创建
  `EntityType.create` 未建模；探针按 `registered_failure` 如实记录 `partial_success=true`。

### 2.2 cc-tweaked 单根（`build/tmp/lead17/join-r110-cc.log`）
- `failed=[]`；`/computercraft dump`：`state=usable`、回执
  `Computer | On | Position | ...`（文本回退保留）；事件 WARN **0 条**。

### 2.3 构建与自测
- 构建成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.4 全量屏幕（`screen-1pbpr019/large/screen.log`）
- `large 19 32 0 673`；`discovered=110 skipped=15 loaded=95 initialized=95 failed=0
  jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **673 MiB**；事件 WARN
  **1 条（未变）**：streams `ServerChunkCache#randomState()`。

### 2.5 REL 9 项顺序回归（`build/rel-r110/`，`rel-r110-*.log`，16:55–17:04）

最终构建全部 9 项一次顺序通过（exit=0，无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（1812 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0` |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

### 2.6 重型 13 根真实进服（`join-r110-final.log`，17:05–17:32）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**（一次批次全部通过，无单根重试；
  `friends-and-foes` 本轮也无 `client.command_tree_received` 瞬时失败）。
- **`the-graveyard-fabric`**：`commands_expectations: met=2/2, expects_usable=true`：
  - `/chronicle reset`：`state=usable`、`classification=executed_no_reply`、`reply=""`；
    `custom_payloads_received` **5 条**（4 条 join 同步 + 1 条命令期新 payload；host.log
    `fabric send channel=graveyard:chronicle target=1 bytes=2 rc=1` 与命令 0 回执行相邻），
    运行期由 `side_effect_payloads` 侧效增量放行（汇总 JSON 的 `per_command` 仅保留
    state/classification/reply 字段）；
  - `/horde trigger`：`registered_failure`、`partial_success=true`，已越过 getLevel/getRandom/
    getHeightmapPos，停在 `EntityType#create`（如实保留为部分失败）。
- 逐根 `custom_payloads_received`：
  - `the-graveyard-fabric`：**5** × `graveyard:chronicle`（含命令期 1 条）；
  - `roadweaver`：3 × `roadweaver:map_access_sync`（零事件 WARN）；
  - 其余 11 根 `[]`。
- **事件 WARN 仍 1 条（未变）**：`streams-reflowing` tick-end `ServerChunkCache#randomState()`；
  无 JOIN/SERVER/初始化/建壳 WARN。
- `cc-tweaked` 在合并批次中 `/computercraft dump` 仍为 `usable` 文本回退、0 WARN。

## 3. 残余边界

- **`/horde trigger` 实体创建**：`EntityType.create(Level, EntitySpawnReason)` 未建模 →
  graveyard horde 实体无法真正生成；命令仍为诚实部分失败（`partial_success=true`）。
  需真实实体工厂/`EntityType` 注册 → 实体实例化链路（`GhoulEntity` 等模组实体构造 + 世界
  添加）；当前 `ServerLevel.addFreshEntity` 亦未建模。
- **`ServerLevel.getRandom()`**：真实 RNG 但非原版 Xoroshiro/位级同序。
- **`getHeightmapPos`**：未区分高度图类型；仅主世界 store；列扫描 384 次 `storeGet`。
- **命令源子类**：仅玩家源命令；console 源仍返回 `overworld` 关卡（无真实 console 实体）；
  子类失败时回退未绑定壳（该情况下模组回包命令会 NPE，CC 文本回退不受影响）。
- 既有：streams `RandomState`/noise 未建模；动态注册表空视图；`DimensionDataStorage` 仅内存；
  BlockState 一般查询未接入；WorldData 特性掩码/规则默认值/天气未桥接；CCA Scoreboard 手动
  容器；fish 枚举扩展 mixin；Component 流 codec；DataFixers VerifyError；ChunkHolder
  `updateFutures*`；ARM64 等不变。

## 4. 复现

```bash
# graveyard 命令实测（单根；含真实命令执行与 payload 侧效）
MCCHAJIAN_CMD_DEBUG=1 python -B -X utf8 tools/server-bench/heavy_join_probe.py \
  --slug the-graveyard-fabric --shadow build/fabric-r12z/classes-real-intermediary
# cc 文本回退回归
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug cc-tweaked \
  --shadow build/fabric-r12z/classes-real-intermediary
```
