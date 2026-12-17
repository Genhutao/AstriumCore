# 第 25 轮审计：模组方块持久化（modblocks 侧车）+ 世界存档安全降级

日期：2026-12-18
基线：`c79a47c`（第 24 轮；记录真实缺口：放置/`/setblock` 的模组方块 state ≥29671 超出原版注册表
0..29670，退出写回时整块 region 失败 `rc=-5 not representable`，同区块世界改动一并丢失）。
目标：让模组方块与同区块普通方块改动都能正常落盘，并让模组方块在**重启后真实还原**。

## 结果

- 退出写回 **不再失败**：fish / big-globe 首次会话 `[worldsave] region 写回：dirty=2 written=2 sections=3`
  无 `rc=-5`；同区块普通方块改动（`/setblock 10 100 10 stone`）与模组方块一起持久化。
- **模组方块重启后真实还原**：`heavy_join_probe` 新增 `server.modblock_persistence` 与
  `server.world_save_clean` 检查，fish-of-thieves PASS。
- 三目标 join：`fish-of-thieves` / `big-globe` / `artifacts` 均 `JOIN_OK`；`server.modblock_persistence`
  （fish/big-globe 实测重启还原；artifacts 无方块物品为 N/A）与 `server.world_save_clean` PASS，
  `server.loot_command` / `server.mod_block_*` / `content.mod_items_*` 保持 PASS；仅剩 2 项静态注册表边界失败。
  （big-globe 在并发构建/回归抢占 CPU 时出现过一次 `client.command_tree_received` 超时抖动；单独重跑 PASS，
  非本轮代码问题。）
- 回归（新标准 rel 宿主/桥，含 store/worldsave 改动）：红石 44/44、流体 12/12、`mob_probe` pass=True
  （`failed=[]`）、`functional_probe` op 41/41 & nonop 32/32（`failed=[]`）、`container_round2` 57/57；
  全量严格屏幕（heavy-r10 + r12z）`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。

## 实测证据（fish-of-thieves，`evidence.restart_persist` + `host.log`/`host2.log`）

放置：手持闭环破坏拾取后，再次手持 `fishofthieves:coconut_door` 右键地面 `(2,-60,1)` →
世界 `(2,-59,1)` 写入运行时 state（`/execute if block 2 -59 1 fishofthieves:coconut_door` → `r18-left-placed`）。
同会话另有 `/setblock 12 100 11 fishofthieves:banana_leaves`、`(13,100,11) banana_shoots`（第 4c 轮），
以及原版 `/setblock 10 100 10 stone`——全部位于脏区块 `(0,0)`。

首次宿主退出写回（`host.log`）：

```
[worldsave] 脏区块清单(2/2): (0,0) (3,3)
[modblocks] 侧车已写回 3 个模组方块 -> ...\world\modblocks.dat
[worldsave] region 写回：dirty=2 written=2 sections=3 bytes=933888 dir=...\world\region
```

`world/modblocks.dat`：

```
# mcchajian-modblocks-v1
0 0 2 -59 1 fishofthieves:coconut_door
0 0 12 100 11 fishofthieves:banana_leaves
0 0 13 100 11 fishofthieves:banana_shoots
```

第二次宿主会话（同一 `world/region`，重新加载模组与数据包）加入玩家后：

| 检查命令 | 结果 |
|---|---|
| `/execute if block 2 -59 1 fishofthieves:coconut_door run say r18-persisted-modblock` | `[Server] r18-persisted-modblock`（模组方块由侧车还原进区块并被世界查询命中） |
| `/execute if block 10 100 10 stone run say r18-persisted-vanilla` | `[Server] r18-persisted-vanilla`（同区块普通方块改动落盘成功） |

第二次退出：`[worldsave] 脏区块清单(2/2): (0,0) (3,3)`、`[modblocks] 侧车已写回 3 个模组方块`、
`region 写回：dirty=2 written=1 sections=1`、exit=0；`restart_persist`: `joined=true`、
`modblock_observed=true`、`vanilla_observed=true`、`first_save_clean=true`、`second_save_clean=true`、
`second_region_ok=true`、`exit_code=0`。

## 实现

| 组件 | 说明 |
|---|---|
| `native/src/bridge/modblocks.{h,cpp}`（新） | 侧车文件 `<world>/modblocks.dat`（`region/` 的父目录；其它目录用该目录）：文本头 `# mcchajian-modblocks-v1` + 每行 `cx cz x y z namespace:path`；`save()` 写 `.tmp` 后原子替换（父目录自动创建）；`load()` 文件缺失合法返回空、坏行跳过并报告、IO 错误返回 false。 |
| `store.cpp` | `mc_chunk_store` 新增 `modblocks` 映射（按区块 key）+ 互斥 + 已加载标记；`store_clear` 复位；`modblocks_ensure_loaded`（`mc_store_load_region` 并行装载前 / 单区块加载前一次性读入）；`modblocks_write_entry`（`mc_reg_runtime_find_block(name)` → `mc_reg_runtime_default_state`，按需 CAS 分配段并写入 state；未注册返回等待；域外丢弃）；`modblocks_apply_chunk`（批量/单区块解码后应用已注册条目，未注册的保留）；`modblocks_apply_registered`（运行时方块注册后把**已装载**区块中等待该名字的条目落地，未装载区块留待加载）；`mc_store_on_runtime_block_registered`（取 `mc_store_current()` 调用）。 |
| `regstate_runtime.cpp` | `mc_reg_runtime_register_block` 改用 `std::unique_lock`，注册完成并释放 `g_mutex` 后调用 `mc_store_on_runtime_block_registered(name)`（在锁外调用，避免与 `find_block` 自锁/锁序问题）。 |
| `store.h` | 声明 `mc_store_on_runtime_block_registered(const char* name)`。 |
| `worldsave.cpp` | `SaveCapture::copy_states`：遇到运行时 state（≥ `mc_reg_state_count()`）→ 记录 `(cx,cz,x,y,z,运行时方块名)` 到 `mod_blocks`，并把区块本体该格降级为 `0`（air）；原版方块与区块 NBT 其它标签不变。`update_modblocks_sidecar()`：region 写回成功后，保留未保存区块的旧侧车条目、按本次保存区块的 `mod_blocks` 重建；旧侧车不可读时不覆盖；写失败打 stderr 但不影响世界本体成功。**两条保存路径都接入**：`save_chunks_grouped`（`mc_world_save_all`/`mc_world_save_region_from_store`）与 `mc_world_dirty_flush`（shutdown 实际路径，经 `DirtyCapture`）。`fill_block_states`/`make_palette_entry` 的 "not representable" 明确拒绝保留为纵深防御（非运行时未知 state 仍不静默写空气）。 |
| `heavy_join_probe` | 手持闭环末尾再放一个模组方块并留在世界（`(2,-59,1)`，回退 `(0,-59,0)`；`r18-left-placed` 观测）；首宿主退出后 5b 段：检查侧车文件/日志、等待 `[mod] summary` 后以 8 次尝试/70s 期限重新加入第二个宿主会话，`execute if block` 校验模组方块与同区块 `stone`，再 `/stop` 并校验第二次保存干净；新增 `server.modblock_persistence`、`server.world_save_clean`。 |
| 探针修正 | 基线 `/summon` 改为被动 `cow`（(20,100,16)）：远端区块未加载的 `/summon zombie 2000 100 2000` 被拒（`chunk is not loaded at target position`），而近处僵尸在慢/重目标会击杀探针玩家；`pre_counts` 改为按线序取每物品**最新**数量（`0x12` 全量、`0x14`/`0x6A` 单槽；留放方块会再消耗 1 个）。 |

## 边界与未覆盖（如实）

- **侧车是独立文本文件，不属于原版区块 NBT/region**；仅由本运行时的保存路径维护。用其它工具/版本覆盖 region 而不同步 `modblocks.dat` 时，旧条目可能在新地形上还原（或新模组方块不还原）；条目按区块整体重建：任何保存该区块的操作都会先丢弃该区块旧条目再按当前区块状态重建。
- **只保存当前 store 中已装载且脏的区块**：未装载区块沿用旧侧车条目；未保存（非脏）区块的运行时方块沿用旧条目（其区块本体里仍是上次写入的占位空气）。
- **还原依赖模组注册**：侧车按方块**名字**还原为运行时 default state（运行时方块无属性，单 state）；若某个模组/方块未加载，其条目保留不应用（区块里该格保持 air）；加载区块早于模组注册时先挂起，注册后落地到已装载区块（未装载的等区块加载时应用）。
- **其它写盘工具路径未接入侧车**：`mc_world_save_new_chunk`（直接按 states 建新块）、`mc_region_write_from_store`（`--region-write-dir` 导出，`bridge/regionwrite.cpp`）仍按原逻辑拒绝运行时 state；它们不是正常停服保存路径。
- 模组方块若被 `/fill`/`clone`/`/setblock` 等替换回普通方块：该区块下次保存时旧侧车条目被移除（不会复活）；若该区块从未再保存，旧条目仍留在侧车（下次加载会在该位置还原模组方块，直到该区块被再次保存）。
- 未实现模组方块实体/NBT、模组方块属性持久化（运行时方块本身无属性）。
