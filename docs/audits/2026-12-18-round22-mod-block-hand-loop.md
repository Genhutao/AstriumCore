# 第 22 轮审计：模组方块物品手持闭环（放置 → 破坏 → 掉落 → 拾取）

日期：2026-12-18
基线：`97c0070`（第 21 轮；模组方块此前只能 `/setblock`，模组方块物品 `/give` 后无法手持放置；
破坏模组方块掉不出物品、拾取也不认运行时 item id）。
目标：让模组方块物品像原版方块一样通过真实玩家动作使用：手持右键放置（生存消耗 1 个）、
世界写入运行时方块 state、生存破坏、掉落物实体生成、靠近拾取回背包。

## 结果

- `heavy_join_probe`（fish-of-thieves，真实宿主）新增两项检查全部 PASS：
  - `server.mod_block_hand_placement`：`/give HeavyProbe fishofthieves:coconut_door 3` → 0x14 槽 41（hotbar 5）
    count=3 itemId=1515；`Set Carried Item(0x34) slot=5` → 主手 `mod:fishofthieves:coconut_door x3 state=29803`；
    `Use Item On(0x3F)` 点击 (0,-60,0) UP 面 → 世界 `(0,-59,0)` 写入 state **29803**（`fishofthieves:coconut_door`），
    生存消耗 1（0x6A 槽 5 → count=2 itemId=1515）；`/execute if block 0 -59 0 fishofthieves:coconut_door run say r21-hand-placed`
    收到 `[Server] r21-hand-placed`。
  - `server.mod_block_break_drop_pickup`：生存 `Player Action(0x28)` START+STOP 破坏 `(0,-59,0)` → Block Update(0x08)
    state **0**；`/execute if block 0 -59 0 minecraft:air run say r21-broken-air` 收到 `[Server] r21-broken-air`；
    掉落 `DEFERRED → CONFIRMED`，item entity SPAWN 队列 itemId=1515，`Add Entity id=12 type=71 (item)`；
    自动拾取（`play item entity PICKUP: picked=1`）后背包整包同步 0x12：槽 41 count **3** itemId=1515（恢复原数量），
    同时 0x12 里原有槽 39/40（banana/coconut）保持 count=1。
- 三个 join 目标回归：`fish-of-thieves`、`big-globe`（`bigglobe:charred_door`，同为方块+物品，
  give 3 与已有 1 个堆叠合并为 4 → 放置后 0x6A count=3 → 拾取后 0x12 count=4）、`artifacts`（无方块，
  手持检查 N/A 记为 PASS）均 `JOIN_OK`；`server.mod_block_hand_placement` /
  `server.mod_block_break_drop_pickup` 与 `content.mod_items_reload_visible`（重连后按断线前实际数量比对）
  全部 PASS；仅剩两项静态注册表边界失败。
- 回归：`functional_probe` op 41/41、nonop 32/32（原版手持放置/破坏路径不受影响）；`container_round2`
  57/57、`container_cursor` 7/7、`crafting` 15/15、`furnace` 10/10；全量严格屏幕（heavy-r8 + r12z）
  `initialized=95 failed=0`、`strict root-init=19/19`、exit=0。

## 宿主日志原文（fish-of-thieves，`build/heavy-join/fish-of-thieves/host.log`）

```
[net] play conn=2 Set Carried Item(0x34) slot=5 -> applied (held slot updated) | slot=5 mod:fishofthieves:coconut_door x3 state=29803
[net] play conn=2 Use Item On(0x3F) hand=0 hit=(0,-60,0) face=1 cursor=(0.500,1.000,0.500) -> place=(0,-59,0) old_state=0 new_state=29803 (fishofthieves:coconut_door) | held item = slot=5 fishofthieves:coconut_door state=29803 (consumed=1, left=2) | store
[net] play conn=2 Block Break(0x28) pos=(0,-59,0) old_state=29803 -> air (state 0) | store_write=applied old=29803 | ... EV_BLOCK2 queued for plugin dispatch (BlockBreakEvent ...)
[net] play conn=2 Block Break drop DEFERRED: state=29803 (fishofthieves:coconut_door) -> wait for plugin event result (confirm_window=600ms; cancelled -> no drop)
[net] play Block Break drop CONFIRMED ... -> item entity SPAWN queued (itemId=1515 count=1; 线程统一生成 + Add Entity 广播)
[net] play item entity PICKUP: player entity_id=1 picked=1 item(s) -> Java inventory (JNI) + 背包整包同步
```

## 实现

| 组件 | 说明 |
|---|---|
| `RealShadowRuntime` | 新增 `RUNTIME_BLOCK_STATE`（模组方块 id → default state）与 `RUNTIME_BLOCK_BY_STATE`（state → id）；`mirrorBlockToWorldLayer` 在注册成功且拿回 default state 时登记；新增 `runtimeBlockDefaultState(id)` 与 `runtimeBlockIdOfState(state)`。 |
| `InventoryBridge.heldItemBlockState/heldItemBlockIndex/heldItemDebug` | 模组物品栈分支：主手可放置 state = 运行时方块 default state（未镜像/非方块 → 0）；index = `runtimeBlockIndex`；调试串输出 `mod:<id> xN state=...`。 |
| `InventoryBridge.placeHeldBlock` | 模组物品分支（在 `synchronized(inventory)` 内）：state 来自运行时方块表（无属性，不适用原版面/朝向规则表）；`instabuild` 创造不扣、生存 `consumeMainHand(1)`；打包 `state/remaining/slot/itemId(runtime)` 与原生路径同构（state 29803 落在 15-bit 线缆空间，打包字段兼容）。未镜像/非法 state → 0（不扣物品）。 |
| `InventoryBridge.rollbackHeldBlock` | 运行时方块 state 分支：按 `runtimeBlockIdOfState` 重建 `ItemStack.modItem(...)` 精确退还（写块失败补偿仍成立）。 |
| `InventoryBridge.collectBlockDropDetailed/materialNameOfState/networkItemIdOfState` | 运行时方块 state 分支：掉落产物为模组物品栈（与掉落物实体同源）；state 名返回模组 id；state → 运行时 item id（破坏掉落物实体 `itemId=1515`）。 |
| `McItem.collectItem` | 运行时 item id 分支：按 `ModItemRegistry.nameOf(itemId)` 重建 `ItemStack.modItem(modId, itemId, count)` 放入该玩家背包（无组件；组件 patch 忽略），走同一 `addItem`/诊断路径；未登记玩家仍返回 -2（物品留在地上）。 |
| `heavy_join_probe` | 4e-bis：`/gamemode survival` → `/give` 方块物品 ×3 → 解码 0x14 得 hotbar 槽 → `Set Carried Item(0x34)` → `Use Item On(0x3F)` 点到 (0,-60,0) UP → 解码 Block Update/0x6A/0x12 → `execute if block` 观察 → `Player Action(0x28)` START+STOP 破坏 → 等确认窗口/掉落/拾取 → 解码 Add Entity 与拾取后的 0x12；`hand_blocks` 取「方块∩物品」或目标显式声明（fish：`fishofthieves:coconut_door`；big-globe：`bigglobe:charred_door`）；新增检查 `server.mod_block_hand_placement`、`server.mod_block_break_drop_pickup`。 |

## 边界与未覆盖（如实）

- **模组方块无属性**：运行时方块每块单 state（无 facing/half/open 等属性）；`coconut_door` 这类原版多状态方块被放置为单一方块（不会生成上半门/开合状态）；`UseItemOn` 的面/朝向规则表只作用于原版方块。
- **无 mod 方块音效/粒子/工具/硬度**：破坏在生存按 START/STOP 立即完成（无挖掘耗时/工具等级）；无模组掉落表（固定掉 1 个同名物品，与原版「掉自身」一致）；无精准采集/时运语义。
- **BlockBreakEvent/BlockPlaceEvent 的 Bukkit 物品/材料语义**：模组物品在事件里 `getType()` 仍是占位 `Material.AIR`（`ItemStack.isModItem()/getModItemId()` 可识别）；`block.getType()` 对运行时 state 可能为 AIR（`rawStateId` 为真实 state）。
- 拾取瞬间（玩家就在掉落点 1.5 格内）可能同 tick 拾取而不下发 Add Entity（`Add Entity id=12` 本次仍观察到）；超距/背包满时掉落物实体保留并可由后续拾取（`collectItem` 返回 -2 时物品留在地上）。
- 组件保真：模组物品无 DataComponent；掉落物 `Set Entity Data` 的组件为默认空 patch。
