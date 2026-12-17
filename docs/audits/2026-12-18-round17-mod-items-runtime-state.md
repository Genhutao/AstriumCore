# 第 17 轮审计：世界层模组物品 `/give` + 运行时方块 state 15-bit 修复

日期：2026-12-18
基线：`84d3a5b`（第 16 轮：`initialized=95 failed=0`、`strict root-init=19/19`；fish-of-thieves join `JOIN_OK`，物品 `0/2 java_only`）。
目标：让模组物品真实进入世界层（`/give` → 41 槽背包 → 774 槽位包 → 磁盘存档 → 重连恢复），并修复过程中暴露的运行时方块 state 编码缺陷。

## 结果

| 检查 | fish-of-thieves | big-globe | artifacts |
|---|---|---|---|
| `content.mod_items_visible` | PASS（2/2） | PASS（2/2） | PASS（2/2） |
| `content.mod_items_recognized` | PASS | PASS | PASS |
| `content.mod_items_wire_synced` | PASS | PASS | PASS |
| `content.mod_items_disk_persisted` | PASS | PASS | PASS |
| `content.mod_items_reload_visible` | PASS | PASS | PASS |

- 三个 join 目标均为 `JOIN_OK; root init; content_state=world_command_only`，`host.clean_exit` PASS。
- 全量严格屏幕（新宿主 `heavy-r5/final` = r6 构建 + `build/fabric-r12z`）：
  `initialized=95 failed=0`，`strict root-init=19/19`，`exit=0`（`build/tmp/lead15/screen-r12z-h2.log`）。
- 仍失败的项均为**静态注册表/协议边界**（非本轮引入）：`content.registry_data_has_mod_namespace_entries`
  （原版静态 item/block 注册表由客户端 core pack 固定，config Registry Data 只带 23 个动态注册表）、
  `content.update_tags_has_mod_namespace`（Update Tags 仅原版 tags）。

## 实现（模组物品 `/give` → 运行时 item id → 槽位/存档/重连）

1. **`com.mcchajian.rt.inventory.ModItemRegistry`（新）**：模组物品运行时 item id 从
   `ItemRegistryIds.COUNT`（1505）起，按 `minecraft:item` 注册表中非 `minecraft:` 条目 **id 字典序**
   一次性分配（与加载顺序无关；本进程/本次进服内稳定）；`runtimeIdFor` 只对已注册模组物品分配，
   `runtimeIdOrAllocate` 供读档在模组未加载时仍保留身份（磁盘按 `ns:path` 保存）。`nameOf/isRuntimeId` 反查。
2. **`org.bukkit.inventory.ItemStack`**：新增模组物品表示（`modItemId` + `modRuntimeId`；
   `ItemStack.modItem(id, runtimeId, count)`；`isModItem()/getModItemId()/getModItemRuntimeId()`）。
   `getType()` 返回占位 `Material.AIR`；`isEmpty()`（只按数量）、`isSimilar()`（按模组 id）、
   `getMaxStackSize()`（64）、`clone`/复制构造器/`setType`/`withType`/`equals`/`toString`/`serialize`/`deserialize`
   均按模组分支。
3. **`InventoryBridge.networkItemId`**：模组栈返回其运行时 item id（774 槽位包 `0x12`/`0x14`/`0x6A`/掉落物
   实体因此携带 `>=1505` 的 id）；`itemComponents` 走 `ItemStack.componentPatchBytes()` → 空 patch `{0,0}`；
   `storedPrototypeId` 识别运行时 id。
4. **`GiveCommand`**：`ns:path` 且非 `minecraft:` 命名空间时解析 `ModItemRegistry`（未知 → `Unknown item`），
   构造模组栈交给真实 `PlayerInventoryImpl.addItem`；回复 `Gave N <ns:path> to <player>`。
   `ModContentBridge.BoundaryCommand` 对 `give`：Java 注册表有该 `minecraft:item` 条目且拿到运行时 id 时
   放行给原版执行器（与 `setblock` 的运行时方块表放行同构）。
5. **持久化**：`PlayerInventoryImpl.getSavedItem` 对模组栈返回 `SavedItem(ns:path, count, 空 payload)`；
   `PlayerRegistry` 读档时原生把原型物品写成 3 字段行（无 payload 标记），旧路径对 `Material.matchMaterial`
   为 null 的 id 只能记成空投影；现补：模组命名空间行按原型 payload 调 `ContainerStackCodec.decodeDiskStack`
   → `ItemStack.modItem(...)` → `setLoadedItem`（模组物品未加载时仍退回 opaque，绝不冒充原版物品）。
6. **`ContainerStackCodec`**：`encode`/`encodeDiskStack`/`decodeDiskStack` 支持模组 id（仅原型、无组件；
   非空组件 payload 明确拒绝）。
7. **`WorldBoundary`/`describe`**：`ContentEntry.worldBoundary()` 物品返回 `world-layer-available ... runtime item id N`；
   `PlayerInventoryImpl.describe()` 输出模组 id。

## 过程中发现的真实缺陷：运行时方块 state ≥ 32768 导致区块编码失败（重连断线）

- 现象：`/give` + 重连验证时，第二次进服在首屏区块阶段被断开：
  `[chunk] encode: state 0x9C91 (40081) at section index 1212 exceeds 15-bit wire limit`
  → `play initial sequence failed: play: chunk (0,0) encode failed (rc=-4), closing`。
- 根因：`native/src/bridge/regstate_runtime.cpp` 把运行时方块 state 起点设为 `kRuntimeStateBase = 40000`；
  而 1.21.11 区块包（`chunk_packet.cpp` 的 15-bit 直接调色板）与区块磁盘格式的 block state 都是 15-bit
  （原版 29671 个 state 正好 < 32768）。`/setblock` 首次进服（区块尚未含模组方块）可能成功，但区块一旦含
  运行时 state ≥ 32768，重连/区块重载/编码必失败——**此前任何在区块里放过模组方块的存档都无法再次进服**。
- 修复：`kRuntimeStateBase = 29671`，上界 `kRuntimeStateLimit = 32768`（运行时可用 state = 29671..32767，
  共 **3097** 个）；超出即明确拒绝注册（`runtime block state space exhausted ... block stays java-registry-only`），
  不静默截断。`worldBoundary()` 文案同步说明。`itemdrop.cpp` 的实心直查表按运行时方块 flags/state 增量补齐
  （模组方块可能在实心表首次构建之后才注册）。
- 影响：`decocraft`（3527 个方块）前 3097 个镜像进世界层，余 430 个如实留在 `java-registry-only`
  （`/setblock` 给出边界回复；`/mod-content` 可查）。这是 15-bit 线缆/磁盘格式的真实上限，不能靠加大常量绕过。
- 验证：修复后重连不再出现 15-bit 错误；重连 `0x12` 携带原运行时 id 的模组物品；`host.clean_exit` PASS。

## 实测证据（fish-of-thieves，`build/heavy-join/fish-of-thieves/`）

- `/give HeavyProbe fishofthieves:banana` → 回复 `Gave 1 fishofthieves:banana to HeavyProbe`；
  线缆 `Set Container Slot(0x14)`：`slot=39, count=1, itemId=1508, added=0`；
  `/give HeavyProbe fishofthieves:coconut` → `slot=40, itemId=1512`。
- 断线存档：`world/playerdata/<uuid>.dat`（gzip NBT）`Inventory` 5 条，含
  `fishofthieves:banana`、`fishofthieves:coconut` 的 `ns:path` 与 count。
- 重连：`playerdata Inventory entries=5 -> Java 背包 applied=5`；首屏 `Container Set Content(0x12)` 槽
  39/40 携带 `1508`/`1512`（与 `/give` 时一致）。
- 探针新增：`decode_inventory_sync()`（解析 `0x12`/`0x14`/`0x6A` 简单栈）、4d 的 `wire_*` 字段、
  4h 断线→存档→重连读档验证与 `content.mod_items_wire_synced/disk_persisted/reload_visible` 三项检查。

## 回归（第 17 轮改动后，标准 `msvc-x64-rel` 新 DLL + 新 Java 类）

| 探针 / 自测 | 结果 |
|---|---|
| `redstone_round3_probe --dll build/native/msvc-x64-rel/mcchajian_bridge.dll` | **44/44 PASS**（`piston_anim=on`） |
| `fluids_round2_probe --dll ...` | **12/12 PASS** |
| `container_round2_probe --dll ...` | **57/57 PASS** |
| `container_cursor_probe` | pass=True（7/7） |
| `crafting_probe` | pass=True（15/15） |
| `furnace_probe` | pass=True（10/10） |
| `functional_probe --mode op` | pass=True（41/41 checks，failed=[]） |
| `functional_probe --mode nonop` | pass=True（32/32 checks，failed=[]） |
| `CommandSelfTest` / `CommandExecutionSelfTest` / `TabTrim` | 35/35、285/285、12/12 |
| `NamespacedKey` / `Scoreboard` / `Chat` / `Boss` / `Scheduler` / `ResourcePack` | 19/19、70/70、93/93、34/34、18/18、23/23 |
| 全量严格屏幕（新宿主 + r12z） | `initialized=95 failed=0`，`strict root-init=19/19` |

（`functional_probe` 本轮为 41/32 项全过，与 12-16 记录的 45/36 差 4 项来自当时额外的命令插件/检查项；`failed=[]`、`pass=true`。）

## 复现

```
# 1) native（含运行时 state/实心表修复）
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
#    重宿主（匹配当前影子树分派表）：
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900 \
  -ShadowDispatchTableDir <repo>/build/fabric-r12z/cpp -ShadowDispatchBuildDir build/lite-host/heavy-r6
# 产出 build/lite-host/heavy-r6/final/{mcchajian_host.exe,mcchajian_bridge.dll}（本轮已复制到 heavy-r5/final）
# 2) Java
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
# 3) join 实测（三目标；包含模组物品 wire/存档/重连检查）
python -B tools/server-bench/heavy_join_probe.py --slug fish-of-thieves \
  --shadow build/fabric-r12z/classes-real-intermediary \
  --named-shadow J:/MC-chajian/tools/codegen/gen-nms/classes-real-named
```

## 仍未覆盖 / 边界（如实）

- **模组物品能力边界**：无组件（`setItemMeta`/组件 patch 不支持）、不参与容器事务
  （`describeContainerItems` 对其标记 unknown，点容器/合成/拾取交换不处理）、无主手放置/使用行为、
  无创造模式物品栏条目；真实 vanilla 客户端不认运行时 item id（静态注册表 core pack 固定，同模组方块边界）。
- `artifacts` 的模组实体 `/summon` 仍 `java_only`（`mod_entities_visible 0/1`）——下一项。
- 19 个原版命令占位未实现。
- 其余目标 1 内容（动态世界生成、多维度/下界末地、红石剩余项等）见第 15 轮缺口盘点与后续轮次。
