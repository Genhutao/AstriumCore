# 第 40 轮审计：模组实体 AI（真实 EntityType 属性/敌对性）+ 战利品上下文（抢夺 / 火焰附加 / fish 实体表）

日期：2026-12-18
基线：第 39 轮（Registry Data / Update Tags 同步）。
目标：补齐模组实体两项真实缺口：
1. 模组实体此前一律按 `0.6×1.8 / 20 HP / passive` 注册（不读真实 `EntityType`），导致模组敌对生物不追击/不攻击；
2. 实体战利品上下文只有 `killedByPlayer` + `looting=0`，且 `entity_properties` 只支持空/`type` 谓词 →
   fish-of-thieves 的实体表（`type_specific` 奖杯/珍藏、`fish_variant_loot_config`、`flags.is_on_fire`、
   `direct_attacker` 主手附魔）直接抛错回退，模组鱼击杀无掉落。

## 实现

### 1. 真实 EntityType 属性与 AI（`RealShadowRuntime.mirrorEntityTypeToWorldLayer(id, value)`）

- `recordContent` 将注册的 `EntityType` 对象传入；镜像时读取：
  - 碰撞箱：`field_18070`（`EntityDimensions`）→ `comp_2185` 宽 / `comp_2186` 高；
  - `MobCategory`：`field_6094` → `method_6133()` 名称；`"monster"` → `hostile=1`（其余被动）。
- 以真实宽高/敌对性调用 `NativeBridge.regRegisterRuntimeMobType(id, width, height, 20.0, hostile)`；
  模组 hostile 实体进入既有的追击/近战 AI（aggro 16 格、reach 2.2、0.14 格/tick 追踪、20 tick 冷却、3.0 伤害、
  自然刷怪 hostile 计数），被动实体仍为游荡（0.06 格/tick）。
- 最大血量仍为 20 HP（未读取模组 `createAttributes` 的 `MAX_HEALTH`）；无模组自定义 AI/装备/交易/繁殖。

### 2. 原版创造/旁观免疫（`native/src/net/acceptor.cpp::settle_mob_attack_on_player`）

- 生物近战结算时若受害者 `PlaySlot::gamemode` 为 1（creative）或 3（spectator）→ 不扣血、不发 Damage Event/
  hurt 动画/击退，并打印 `play mob melee IGNORED: victim=... is in creative mode (vanilla: creative/spectator
  players are not attacked by mobs); attacker wire=... dmg=...`。生物侧仍正常追击并"尝试攻击"（便于验证 AI）。
- 生存/冒险模式行为不变；`mob_probe` 的 `mob_attack_player` 在 survival 下仍通过。

### 3. 实体战利品上下文（Java：`LootTables` / `InventoryBridge` / `MobLootBridge`；native：`mobs.cpp` / `acceptor.cpp`）

| 层 | 内容 |
|---|---|
| `InventoryBridge.heldLootContext(entityId)` | 主手物品：低 8 位 = `minecraft:looting` 等级，`0x100` = 主手有 `minecraft:fire_aspect`（1.21.11 `#minecraft:smelts_loot` = 火焰附加）。 |
| `acceptor.cpp` `combat_net_tick`（mob 分支） | 攻击前 `inventory_held_loot_context(attacker_id)` → `mc_mobs_set_attack_loot_context(looting, smelts)`（一次性）。 |
| `mobs.cpp` | `mc_mobs_player_attack` 消费一次性上下文 → `spawn_drops_for(dead, looting, smelts)` → `fetch_entity_loot(name, looting, smelts)` → `MobLootBridge.evaluateEntityLoot(type, looting, flags)`（bit1 = smelts_loot；`killedByPlayer=true`，fire=false——mob 无燃烧状态）。 |
| `MobLootBridge.evaluateEntityLoot(type, looting, flags)` | → `LootTables.evaluateEntity(type, true, looting, fire, smeltsLoot)`。 |
| `LootTables.entity_properties` | 逐键 AND：`type`（字符串/数组）；`flags.is_on_fire`（=上下文 fire）；`equipment`：仅 `entity="direct_attacker"` 的 `mainhand.predicates.minecraft:enchantments` 支持 `#minecraft:smelts_loot` / `fire_aspect`（levels min/max 判定；其它装备/槽位谓词不匹配）；`type_specific`：`fishofthieves:trophy` / `fishofthieves:treasured` 按"无奖杯/无珍藏"默认 false 匹配（与谓词布尔值比较）；`components`（鱼变体等）不跟踪 → 不匹配；其它未知键 → 不匹配。 |
| `LootTables` 新条件 | `fishofthieves:fish_variant_loot_config` = `config/fishofthieves.json` 的 `general.enableFishItemDropWithVariant`（默认 false；实测生成配置为 false）。 |
| `furnace_smelt` | 条件不满足时跳过；条件满足（着火/火焰附加）仍明确报不支持 → 回退（当前近战无火焰状态，火焰附加需附魔武器；文档化边界）。 |

## 实测证据

### 1. 模组实体 AI（`the-graveyard-fabric`，125.2s，`failed_checks=[]`）

- `graveyard:ghoul` 为 `MobCategory.monster` → 镜像 hostile=1。
- 3 只 ghoul 召唤于 6.0 / 6.0 / 6.0 格外的 (6.5,-59,0.5)、(-5.5,-59,0.5)、(0.5,-59,6.5)（bot 在 0.5,-59,0.5）；
  1.7s 后由 0x23 Sync Entity Position 观测：三只分别移动到距 bot **0.12 / 0.12 / 0.40** 格（`closer_by` 5.88 / 5.88 /
  5.60）→ `hostile_ai_chase` PASS。
- 同窗口宿主日志出现 7 条 `play mob melee IGNORED ... attacker wire=<ghoul> dmg=3.00` → 敌对 AI 真实进入
  攻击范围并尝试近战（创造性免疫，不扣血）→ `hostile_ai_attack_attempted` PASS。
- 击杀掉落：`drop_item_meta` = `{item_id=1114 (rotten_flesh), count=1}`、`{1114, count=2}`（ghoul.json 池 1；
  bone 2.5% 未中）→ `drops_from_table` PASS；`corruption` 0-1 本次未抽中。

### 2. fish-of-thieves 实体表真实求值（202.4s，`failed_checks=[]`）

- `fishofthieves:pondie` 为 `MobCategory.water_creature` → 镜像 hostile=0。
- 2 只 pondie 位于 6 格外；1.7s 后距 bot **8.35 / 5.50** 格（`closer_by` -2.35 / 0.50）→ 不追击 → `passive_ai_no_chase` PASS。
- 击杀 2 只 pondie 后：0x61 `drop_item_meta` = `{item_id=1552, count=1}` ×2；`1552` = `/give fishofthieves:pondie 1`
  的运行时 item id → `pondie_dropped` PASS、`drops_from_table` PASS。
- 求值路径：`pondie.json` 池 1 条目 `fishofthieves:pondie`：`furnace_smelt` 条件（着火/火焰附加）false → 跳过；
  `set_count`（`type_specific: trophy=true`）false → 跳过；`set_custom_data` 变体分支（`components`）false → 跳过；
  末条 `inverted(fish_variant_loot_config)`（配置 false → true）→ `set_custom_data`（组件不携带，保留本体）；
  池 2 5% bone_meal、池 3 2.5% fish_bone 本次未中。→ 掉落真实基础鱼物品。

### 3. artifacts（114.0s，`failed_checks=[]`）与 friends-and-foes / big-globe

- artifacts `artifacts:mimic` 击杀掉落 0x61 `item_id=1508` ∈ artifacts 49 件物品运行时 id 区间；`drops_from_table` PASS。
- friends-and-foes（104.8s）全绿：`moobloom` / `penguin` 可召唤（`server.mob_entity_loot` 目标含 penguin 等）。
- big-globe（137.4s）全绿。

## 回归（最终二进制 rel18 / heavy-r21；heavy-r21 相对 r19/r20 仅增加"生物近战被创造/旁观免疫"的
## gamemode 取值修正与 IGNORED 日志）

- **mob_probe**：13/13 PASS（修复：`PlaySlot::gamemode` 只在方块动作前刷新 → 生物攻击结算改为按
  `server_sync_pull_gamemode` 读 Java `McPlayer.getGameMode()` 版本化值；`mob_attack_player` 在 survival 下恢复通过）。
- **the-graveyard-fabric**（heavy-r21，126.5s）：`failed_checks=[]`；`server.mob_entity_loot` 9/9（含
  `hostile_ai_chase`、`hostile_ai_attack_attempted`、`drops_from_table` 等），`server.registry_mod_dynamic_sync` /
  `update_tags_mod_tag_sync` 亦 PASS。
- **fish-of-thieves**（202.4s，heavy-r19）、**artifacts**（114.0s）、**friends-and-foes**（104.8s，修正 TARGETS 后）、
  **big-globe**（137.4s）：`failed_checks=[]`；fish `server.mob_entity_loot` 9/9（`pondie_dropped`、
  `passive_ai_no_chase`）；artifacts mimic 掉落 1508 ∈ [1505,1553]。
- **严格屏幕 heavy-r20**：`loaded=95 initialized=95 failed=0`，`strict root-init=19/19`。
- **标准 native 探针（rel17/rel18）**：worldgen 59/59、redstone-round3 44/44、redstone-round2 50/50、fluids 12/12、
  functional op 41/41、nonop 32/32、container_round2 57/57；mob_probe rel18 13/13（见上）。
- **自测**：`CommandExecutionSelfTest` 503/503（新增 2 项：type_specific/fish 配置/components + fire/smelts_loot）、
  `CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54；`gen-registry-names.py --check` 一致。

## 边界与未覆盖（如实）

- 模组实体最大血量仍为 20 HP；附魔/装备（`entity_equipment`）、交易（模组村民报价）、繁殖、寻路（A*）、跳跃/游泳/
  飞行、远程弹射物、药水、盔甲减伤均未建模；模组实体不参与自然刷怪（自然刷怪仍只选原版 4 类 hostile / 4 类 passive）。
- 模组实体"装备/交易"未实现：模组实体无装备/交易；村民交易仅有 Java 侧报价工厂数据测试
  （`farmer_offers_probe.py` 在隔离 Fabric 宿主调用 297 条报价工厂，文档明写 "not a world test"），
  **游戏内无村民实体、交易 GUI、村民 AI 或繁殖**（`0x32 merchant_offers` 无发送点、`McPlayer.openMerchant` UOE）；
  堆肥桶已实现。各目标模组数据中无模组实体 `entity_equipment`，big-globe 的 `zombie_villager` 交易数据非模组实体。
- `entity_properties` 变体 `components` 不跟踪（鱼变体未建模，掉落为默认基础鱼物品且 `enableFishItemDropWithVariant`
  false → 与模组默认行为一致）；`trophy`/`treasured` 恒 false；`flags.is_on_fire` 恒 false（mob 无燃烧状态）；
  `direct_attacker` 仅主手 `smelts_loot`（火焰附加）可匹配，其它装备槽/物品谓词不匹配；`furnace_smelt` 条件满足时
  仍不支持；`minecraft:looting` 读取真实主手附魔，但近战探针默认钻石剑无附魔（looting=0）。
- 创造/旁观免疫仅覆盖生物近战结算；其它伤害源（摔落/火焰/命令/插件）未建模。
