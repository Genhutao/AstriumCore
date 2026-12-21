# 第 113b 轮（B4-57）：graveyard `/horde trigger` 合并批次稳健性——entityData / 装备槽

基线：`81b3394`（B4-55）+ 本轮 worldgen 深板岩/岩浆（B4-56，见
`2026-12-21-round113-worldgen-deepslate-lava.md`）。

B4-56 首次全量批次 `join-r113-final.log` 中 `the-graveyard-fabric` 出现
`bridge_ok=False`（仅 `content.command_expectations_met`）：
`/horde trigger` 回执 `Spawned a graveyard horde. | Command failed: NullPointerException:
Cannot invoke "net.minecraft.class_2945.method_12778(...)" because "this.field_6011" is null`
（`AnimatedCorruptedIllager.finalizeSpawn` 写 `entityData`）。属随机 horde 生物组合触发：
`/horde trigger` 每次随机选 `HordeGraveyardEntity` 子类（ghoul/revenant/corrupted
pillager/vindicator/acolyte 等），其中 `AnimatedCorruptedIllager` 组合在单根采样中未遇到。
补齐后第二轮单根又暴露 `LivingEntity#setItemSlot` 未建模（同一 finalizeSpawn 链给
corrupted illager 配装备）。本轮把这两个真实实体 finalizeSpawn 依赖补上，使任意随机组合
均可真实执行并生成原生生物。

## 1. 改动（Java 运行时）

### 1.1 `Entity.entityData`（`field_6011`）初始化
- `entityTypeCreate` 在真实工厂构造实体后，补齐 shadow 构造链未初始化的
  `Entity.entityData`：若 `field_6011` 为 null，写入绑定了 128B shadow 内存的真实
  `SynchedEntityData`（`class_2945`）壳。`Entity.random` 注入保持（B4-54）。

### 1.2 `SynchedEntityData`（`class_2945`）Java 侧真实 Map 存储
- 新增目标类 `class_2945`，重写：
  - `method_12778(DataParameter, Object)V`（set）、`method_49743(DataParameter,Object,boolean)V`
    （set forced）、`method_12785`；→ `synchedDataSet` 写入
    `IdentityHashMap<entityData, Map<param, value>>`；
  - `method_12789(DataParameter)Object`（get）→ `synchedDataGet` 读回（未设置返回 null）；
  - `method_12786()Z`（isDirty）→ false；`method_12783`（getItem）→ null；
    `method_12781`（packDirty）→ 空列表；`method_12779`（assignValues）→ no-op。
- 语义边界：Java 侧 entityData 仅服务模组 `finalizeSpawn`/构造期读写；实际生成走
  native `worldSummon`，native 生物自带同步数据；Java 侧数据不编码进网络包。

### 1.3 `LivingEntity`（`class_1309`）装备槽
- 新增目标类 `class_1309`，重写：
  - `method_5673(EquipmentSlot, ItemStack)V`（setItemSlot）、`method_6122(InteractionHand,
    ItemStack)V`（setItemInHand）→ `livingEntitySetItemSlot/SetItemInHand` 写入
    `IdentityHashMap<entity, Map<slotName, ItemStack>>`；
  - `method_6118(EquipmentSlot)ItemStack`（getItemBySlot）、`method_6047()ItemStack`
    （getMainHandItem）、`method_6079()ItemStack`（getOffhandItem）→ 读回已记录物品；
    未记录返回真实 `ItemStack.EMPTY`（`class_1799.field_8037`，不可用时分配影子壳）。
- 语义边界：Java `finalizeSpawn` 设置的武器/装备被真实记录且可被后续 get 读回；实际
  生成走 native `worldSummon`（native 生物初始化自己的装备/属性），**Java 侧装备不会
  携带到 native 生物**；如 corrupted pillager 的弩等装备在 native 生物上不保证出现。

## 2. 实测

### 2.1 graveyard 单根（`join-r114-gy2.log`，`MCCHAJIAN_CMD_DEBUG=1`）
- `failed=[]`；`commands_expectations: met=2/2, expects_usable=true`：
  - `/chronicle reset`：`usable / executed_no_reply`（0 回执 + 命令期 2B `graveyard:chronicle`
    payload，`fabric send channel=graveyard:chronicle target=1 bytes=2 rc=1`）；
  - `/horde trigger`：`usable / responded`，回执 **`Spawned a graveyard horde.`**，无
    `Command failed`；命令窗口 Add Entity(0x01) ≥1（探针严格侧效）。
- host.log：`/horde trigger` 后真实 `mob SPAWN`（wire 50..58+，type 158/159/160，
  hp=24.0，`-> Add Entity(0x1,type=...) -> 1 player(s)`）；本轮随机组合为 corrupted
  illager 系（此前触发 entityData/setItemSlot 的组合），现在全部通过。
- `server.mob_entity_loot` 全子项 true（ghoul 攻击力 4.0 仅统计被 summon 目标；horde
  伤害不污染）。
- `MixinSelfTest`：**PASS 153 / FAIL 0**；Java 构建成功。

### 2.2 全量 REL（最终构建，`build/rel-r115/`，21:16–21:24）
- 9/9 一次顺序通过（exit=0）：`CommandExecutionSelfTest` **504/504（1927 ms）**、crafting
  15/15、container **66/66**、command **466/466**、functional op **45/45** / nonop **36/36**、
  harvest 44/44、mob 14/14、dimension 14/14。

### 2.3 重型 13 根真实进服（`join-r113b-final.log`，21:25–21:55）
- **13/13 `JOIN_OK`、13/13 `bridge_ok=true`**；`the-graveyard-fabric` `failed=[]`：
  `commands_expectations met=2/2, expects_usable=true`，`/chronicle reset` 与
  `/horde trigger` 均 `usable`，`server_mob_entity_loot` 全子项 true，custom 5 ×
  `graveyard:chronicle`。
- 合并批次中 `artifacts` / `farmers-delight-refabricated` / `prefab` 仅
  `client.command_tree_received` 瞬时丢失（已知探针在负载下漏收 Declare Commands 0x10 的
  时序噪声，与运行时无关）；三者单根重跑均 **`failed=[]`**
  （`join-r113b-{artifacts,farmers,prefab}-retry.log`）。
- 其余根：roadweaver 3 × `roadweaver:map_access_sync`（零 WARN），其余 `[]`。
- **事件 WARN 1 条（未变）**：`streams-reflowing` tick-end
  `ServerChunkCache#randomState()`；无 JOIN/SERVER/初始化/建壳 WARN；cc dump 仍 usable
  文本回退、0 WARN。

## 3. 残余边界

- **Java finalizeSpawn 效果与 native 生物分离**：native `worldSummon(type,x,y,z)` 只携带
  类型+坐标；Java 侧记录的 entityData（Decay/Claws/生成计时等）与装备槽物品不会同步到
  native 生物；native 生物以自身属性/装备/AI 运行（graveyard 生物的血量/攻击力已由 B3-5
  属性镜像按类型写入 native 生物；具体武器外观/远程 AI 不保证）。
- **更多 finalizeSpawn 组合仍可能暴露新字段**：本轮按实际失败补了 entityData/装备槽；
  其余基类字段（level/rotation/attributes 对象等）仍由 shadow 构造链/按需 helper 决定；
  未对全部 19 个 graveyard 实体逐一强制 spawn 验证。
- **entityData 同步**：不参与网络同步/保存；仅 Java 侧内存 Map。
- 世界生成边界同 `round113-worldgen-deepslate-lava.md`；其余运行时边界同前。

## 4. 复现

```bash
MCCHAJIAN_CMD_DEBUG=1 python -B -X utf8 tools/server-bench/heavy_join_probe.py \
  --slug the-graveyard-fabric --shadow build/fabric-r12z/classes-real-intermediary
```
