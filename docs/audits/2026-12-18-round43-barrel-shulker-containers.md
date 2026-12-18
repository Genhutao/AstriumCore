# 第 43 轮（B1a）审计：木桶 + 潜影盒成为真实 27 槽容器

日期：2026-12-18
基线：`8318827`（全量缺口清单）。本轮开始按 B1→B5 批量补齐；B1a = 容器扩展第一批：把 **木桶(barrel)** 与
**潜影盒(shulker_box / 16 色变体)** 从 `container_other`（只消费右键）提升为真实 27 槽容器 GUI：
打开菜单、槽位事务、关闭/重开、跨重启持久化、漏斗交互、生存破坏掉落内容物全部走真实链路。

## 实现

### native：`blockentity.h/.cpp`（容器 Kind 与 BE 生命周期）
- `Kind` 追加 `barrel`、`shulker_box`（追加在枚举末尾，既有 Kind 数值不变）。
- `entity_id`：`barrel → minecraft:barrel`、`shulker_box → minecraft:shulker_box`；`container_slots` 均 27。
- `single_chest_window_kind(kind)`：木桶/潜影盒复用箱子单窗口布局（`chest_layout_locked` 返回单例，**永不拼接双箱**）；
  `read_chest`/`chest_current`/`commit_chest`/`chest_binding` 全套复用。
- `kind_of_state`：新增 `barrel`；潜影盒按方块名匹配 `shulker_box` 与 `*_shulker_box`（17 种变体）。
- `load`：潜影盒 BE 的 NBT `id` 接受 `minecraft:shulker_box` 或任意 `*_shulker_box`（原版存档按颜色变体写 id）。
- 漏斗：`hopper_container(kind)` = 非 none 且非 shulker_box → **木桶可被漏斗推/拉**；**潜影盒不被漏斗交互**（vanilla 规则）。
- 放置/破坏：`apply_block` 自动建/删 BE（`new_entity`/`entity_id`）；`store.cpp` 的 `block_changed` 与破块路径
  （`acceptor.cpp:13915` 读 BE 快照 → 掉落内容物）自动覆盖新 Kind。

### native：`play_state.cpp` / `play_state.h` / `acceptor.cpp`（菜单、音效、Block Action）
- 交互分类：`barrel`、`shulker_box`、`*_shulker_box` 从 `container_other` 迁入 `chest` 类（打开真实窗口）。
- `open_chest_window`：
  - 木桶：MenuType `generic_9x3`(2) + 标题 `container.barrel`；潜影盒：MenuType `SHULKER_BOX`(20) +
    标题 `container.shulkerBox`；箱子/陷阱箱/双箱保持原样。
  - Block Action(0x07)：仅箱子族发送（开/关动画）；木桶/潜影盒不发。
  - 开箱音效(0x73)：箱子 `block.chest.open`(329)；木桶 `block.barrel.open`(141)；潜影盒
    `block.shulker_box.open`(1404)。
- 关窗：按 `stored_window_kind` 选真实关箱音（箱子 327 / 木桶 `block.barrel.close`(140) / 潜影盒
  `block.shulker_box.close`(1403)）。
- 常量：`kPlaySoundRegistryBlockBarrelOpen/Close`、`kPlaySoundRegistryBlockShulkerBoxOpen/Close`
  （SoundRegistryIds 注册表 id：141/140、1404/1403）。

### 探针：`tools/server-bench/container_round2_probe.py`
- 新增 9 项（host1 + host2 重启后）：
  1. `barrel.open_window_type2`：MenuType 2、标题 `container.barrel`、63 槽、hotbar0→菜单槽 54；
  2. `barrel.click_place_slot0`：拾取热键 0 → 放入槽 0；
  3. `shulker.open_window_type20`：MenuType 20、标题 `container.shulkerBox`、63 槽；
  4. `shulker.click_place_slot0`；
  5. `barrel.restart_persists`：重启后重开槽 0 = (stone,4)；
  6. `shulker.restart_persists`：重启后重开槽 0 = (stone,3)；
  7. `barrel.hopper_pulls_from_barrel`：漏斗在 (0,-59,0)、木桶在 (0,-58,0)；GUI 放 2 石后关闭，1.8s 后
     漏斗槽 0 = (stone,2)；
  8. `barrel.survival_break_drops_contents`：生存破坏 → 方块变 air + ≥2 个 type-71 掉落物（木桶物品 + 内容物）；
  9. `shulker.survival_break_drops_contents`：同上（潜影盒 + 内容物）。
- host1/host2 保持时间余量放宽（`args.seconds + 28 / + 30`），避免新增测试段超出原 hold 窗口。

## 实测

- `container_round2_probe.py`（rel21）：**66/66 PASS**（原 57 项 + 新增 9 项）。
  关键证据：`barrel.open_window_type2 PASS type=2 title=...container.barrel... count=63 hotbar0_menu54=(1, 4)`；
  `shulker.open_window_type20 PASS type=20 ...container.shulkerBox... count=63`；
  `barrel.restart_persists PASS slot0=(1, 4)`；`shulker.restart_persists PASS slot0=(1, 3)`；
  `barrel.hopper_pulls_from_barrel PASS hopper_slots=[(1, 2),(0,0),...]`；
  `barrel.survival_break_drops_contents PASS broke=True item_entities(type71)=2`；
  `shulker.survival_break_drops_contents PASS broke=True item_entities(type71)=2`。

## 回归（rel21 / heavy-r23）
- `container_round2_probe.py`：**66/66 PASS**（含新增 9 项；原有 57 项全过）。
- `functional_probe`：op 41/41、nonop 32/32；`mob_probe` 13/13；`worldsim_probe` PASS（0 failure）。
- 严格屏幕 `heavy-r23`：`loaded=95 initialized=95 failed=0`、`strict root-init=19/19`、峰值 574 MiB（1 GiB/4 核）。
- 注：`worldsim_probe.py` 参数为位置参数 `bridge.dll region`（非 `--dll`），本轮按正确用法复跑通过。

## 边界与未覆盖
- 潜影盒放入背包的「带内容物物品」语义（放下时保留内容物、掉落时掉落内容物）未实现：破坏潜影盒时内容物直接
  作为掉落物 + 潜影盒空物品；潜影盒无朝向/开启动画状态（BE 无 animation 字段）。
- 木桶/潜影盒不掉落特殊声音/粒子；潜影盒不被活塞推动等原版规则未建模（与既有方块行为边界一致）。
- 木桶/潜影盒 GUI 不触发 Bukkit `InventoryOpenEvent`（容器事件体系既有边界）。
- 末影箱（按玩家 UUID 持久化 27 槽）仍未实现；附魔台/铁砧见后续批次。
