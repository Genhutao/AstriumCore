# 工作台合成 / 容器光标 / 箱子持久化实测（2026-12-15）

## 1. 工作台合成闭环（`tools/server-bench/crafting_probe.py`，7/7 PASS）

宿主 `build/lite-host/check50/final/mcchajian_host.exe`；证据 `build/crafting-probe/result.json`、`host.log`。

| 检查 | 结果 |
| --- | --- |
| 放置工作台 `(0,-59,0)` state=5109 | PASS |
| 右键打开 `Open Window type=12` + 46 槽 `Container Set Content(0x12)` | PASS |
| 创造槽给 OAK_LOG；shift-click 快捷栏 → 合成格 slot 1 | PASS |
| 配方匹配（`#minecraft:oak_logs` 标签）→ 结果槽 `OAK_PLANKS ×4` | PASS |
| shift-click 结果槽 → 玩家背包；合成格 OAK_LOG 被消耗 | PASS |
| 结果槽清空后按空网格重算（不再产出幽灵结果） | PASS |

宿主日志（合成点击事务）：

```
crafting click: slot=37 mode=1 changes=2 top_edits=1 result_taken=0 sent_state=1
crafting change[0]: owner=1 index=0 before=1/id134 after=0/id0 source=0
crafting change[1]: owner=2 index=1 before=0/id0 after=1/id134 source=1
crafting edit: slot=1 after=1/minecraft:oak_log
crafting click: slot=0 mode=1 changes=2 top_edits=1 result_taken=1 sent_state=2
crafting change[0]: owner=1 index=9 before=0/id0 after=4/id36 source=2
crafting change[1]: owner=2 index=0 before=4/id36 after=0/id0 source=0
crafting edit: slot=0 after=0/
```

实现：
- `native/src/world/crafting_rules.{h,cpp}`：基于活的原生配方表（1470 条）匹配 `crafting_shaped`（含水平镜像）与
  `crafting_shapeless`，支持物品 id 与 `#tag`；`native/gen/furnace_data.gen.cpp` 现包含全部 198 个物品标签/1897 条成员。
- `native/src/net/acceptor.cpp`：工作台 10 槽（结果 + 3×3 网格）保存在连接局部 `StoredWindow`；点击复用
  `container_tx` 事务（`commit_storage=false`，不写 block-entity），结果槽 shift-click 由 `sync_crafting_window`
  记账：移走结果时每个非空格各消耗 1 个，再重算结果。
- `native/src/net/container_slots.cpp`：允许 `QUICK_MOVE` 点击结果槽（由菜单调用方记账；其它点击仍按原语义拒绝）。
- 修复 `encode_stored_window` 空槽未清 `descriptors.top` 导致重同步“幽灵物品”的缺陷。

边界：工作台 3×3 网格是菜单内瞬态状态（与原版一致，关窗即丢）；未接 `PlayerCraftEvent`/配方书点击；
`crafting_special_*` / 神化/锻造等特殊配方不在匹配范围（保持占位/不匹配）。

## 2. 容器光标与箱子持久化（`tools/server-bench/container_cursor_probe.py`，7/7 PASS）

证据 `build/cursor-probe/result.json`、`host.log`：

1. 放箱子 `(0,-59,0)` state=3787；打开 `type=2 / 63 槽`。
2. 普通点击（mode=0，PICKUP）：窗口槽 54（快捷栏 0，STONE×64）→ 光标；
   `0x12` 显示快捷栏已空。
3. 再点击箱子槽 0：光标 STONE×64 落入箱子；`0x12` 显示 `slot0=(STONE,64)`。
4. 关窗、宿主退出、重启用同一世界副本；重新打开箱子：`slot0=(STONE,64)`，玩家快捷栏无 STONE
   → 箱子内容经 block-entity + region 写回真实持久化。
5. 修复点：`prepare_stored_slot_edits` 支持 `Owner::cursor` 源；`apply_menu_click` 填充
   `container_slots::Snapshot.cursor` 并开启 `allow_cursor`；`PlayRuntime::menu_cursor` 在点击后由
   `transaction.cursor.after` 更新。`apply_cursor_descriptor`/`update_menu_cursor` 位于 acceptor.cpp。

边界：
- 光标只支持**无组件原型物品**（`Components::prototype`）；带 NBT/附魔等组件的光标操作会被
  `container_slots::can_write` 拒绝并权威回滚（不静默丢组件）。
- 关窗/切窗时若光标仍有物品：当前清空光标（未实现退回背包/掉落物）；普通测试保持光标为空。
- 玩家背包窗口（window 0）的普通点击也已走同一光标路径，但本轮探针主要覆盖容器窗口。

## 3. 熔炉回归

- `furnace_probe.py` 在集成版 check50 仍 **10/10 PASS**；修复了熔炉 tick 使 block-entity revision 前进后
  点击被 `revision` 相等条件误拒的问题（`sync_stored_window` 以 stateId 为门，revision 从权威块实体刷新）。

## 4. 3x3 有序配方（铁镐）与空格匹配修复

- 探针在 2x2 工作台（4 木板）之后继续用光标放置 3x3：`III / _S_ / _S_`
  （3 铁锭 + 2 木棍）→ 结果槽出现 `iron_pickaxe ×1`，shift-click 取出后 5 格全部消耗，
  成品进入背包（`build/crafting-probe/result.json`：**15/15 PASS**）。
- 该用例暴露并修复了一个真实匹配 bug：`crafting_rules.cpp::shaped_match` 对配方中的**空格**
  错误调用 `match_ing(empty, grid_cell)`，恒返回 false，导致所有带空位的 3x3 有序配方
  （铁镐/剑/斧等）无法合成；现在空格要求网格对应格也为空，2x2 无空格配方保持通过。
- 复现：`python -B tools/server-bench/crafting_probe.py --host build/lite-host/check59-fabric/final/mcchajian_host.exe --region J:/MC-chajian/fixtures/world-20261209/region --out build/crafting-probe --seconds 55`
