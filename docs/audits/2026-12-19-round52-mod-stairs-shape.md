# 第 52 轮（B3-6）审计：模组楼梯 shape（straight / inner / outer）邻域更新与可逆恢复

日期：2026-12-19
基线：`5a056d2`（B3-5 模组实体真实属性）。B3-3（round49）让模组楼梯放置时按点击面/yaw
解析 `facing/half`，但 `shape` 一律写 `straight`，且邻接楼梯放/破后不重算——模组楼梯永远
不会出现拐角（inner/outer），拆掉相邻楼梯也不会回到 `straight`（缺口 A6/A11 的方块形状部分）。

## 1. 实现（`ModBlockPlacement`，Java 侧，无需 native 改动）
- `neighborUpdates(oldState,newState,x,y,z)` 新增楼梯重算段：对变化点同层 3x3 邻域内所有
  **模组**楼梯（props 含 `shape` + `facing` + `half`）按原版 `StairsBlock.getStairsShape` 语义
  计算目标 shape，与当前 state 不同则输出 `{x,y,z,newState}`，由既有 native
  `apply_mod_block_shape_followups` 静默写 state 并广播 0x08：
  - `front = pos + facing`：若 front 为同 `half` 楼梯且轴与当前 `facing` 不同，并且
    `canTakeShape(pos, front.facing.opposite)` 为真 → `front.facing == facing.ccw ? outer_left
    : outer_right`；
  - 否则 `back = pos + facing.opposite`：若 back 为同 `half` 楼梯且轴不同，并且
    `canTakeShape(pos, back.facing)` 为真 → `back.facing == facing.ccw ? inner_left : inner_right`；
  - 否则 `straight`。
  - `canTakeShape(pos, dir)`：`pos+dir` 处不是与当前楼梯同 `facing` + 同 `half` 的模组楼梯
    （原版楼梯/其它方块视为可让出拐角）；`ccw` 映射 N→W→S→E→N（与既有 `clockwise` 互逆）。
- 中心位置（新放置的楼梯）与四个正邻/四个对角邻都在 3x3 内，所以：
  - 先放楼梯 A 再在旁边放楼梯 B：A 的 shape 从 `straight` 变为 `inner_*/outer_*`；
  - 拆掉 B：A 恢复 `straight`；
  - `oldState/newState` 为破坏（newState=0）时中心跳过，邻域楼梯按当前 store 实时状态重算。
- 兼容性：只处理模组楼梯（`minecraft:` 命名空间跳过，原版楼梯形状仍由既有方块刻/红石链处理）；
  楼梯的其它属性（`waterlogged` 等）原样保留，经 `runtimeBlockStateFor` 精确查表，不伪造 state。

## 2. 探针（`heavy_join_probe`：`server.mod_block_placement_states`，big-globe）
在既有 16 项（stairs 朝向北/南+top、trapdoor、log 3 轴、slab、门两格、栅栏连接/断开、门半格
联动移除）之后新增 6 项楼梯形状测试（清理 (1..4,-59,2..3) 后用 `bigglobe:charred_stairs` 摆放）：
- `outer_left`：中心 (2,2) 朝东，前方 (3,2) 朝北 → 中心 `shape=outer_left`，前方 `straight`；
- 拆前方 (3,2) → 中心恢复 `straight`（`stairs_outer_left_revert`）；
- `inner_left`：后方 (1,2) 朝北 → 中心 `shape=inner_left`；
- `inner_right`：拆掉后改放后方朝南 → 中心 `shape=inner_right`；
- `outer_right`：中心 (3,2) 朝东，前方 (4,2) 朝南 → 中心 `shape=outer_right`。

## 3. 实测（heavy-r33 + 新 Java）
- `big-globe`：`JOIN_OK, failed_checks=[]`（226.0 s）；`server_mod_block_placement_states`
  **22/22** 全过（原 16 项 + 新 6 项，`stairs_outer_left/front_straight/revert`、
  `stairs_inner_left/right`、`stairs_outer_right` 均 True）；`server.mod_block_states_tool_loot`、
  配方、`/mod-content`、持久化/重启等既有断言全部通过。
- 本轮只改 Java 与探针（native host 仍 heavy-r33；`heavy-r5/final` 已发布），无 native 重编译。

## 4. 边界与未覆盖（如实）
- **仅模组楼梯互推**：模组楼梯与**原版**楼梯相邻时的 inner/outer 不计算（原版 state 属性不在
  `runtimeBlockStatePropsMap` 运行时表内；原版楼梯形状由既有原版方块刻/红石路径处理，未见对
  模组楼梯的交叉更新）——文档如实标注；纯模组楼梯布局完整。
- **只支持同 `half`**：上下半楼梯不互相形成 inner/outer（与原版一致：`getStairsShape` 要求
  `half` 相同）。
- **未接入模组墙 `tall` 侧、栅栏门 `in_wall`、门 `hinge` 邻接规则、按钮/压力板/告示牌朝向**：
  墙侧仍 `low/none`（`up` 已计算）；栅栏门 `in_wall` 放置恒 `false`；这些需更多方块属性语义。
- **原版方块刻不驱动模组楼梯**：本类只在玩家放置/破坏（含 native `apply_mod_block_shape_followups`）
  路径触发；活塞推动、`/setblock`、爆炸等外部改块不会触发模组楼梯重算（原版楼梯也走方块刻）。
- **`/setblock` 模组楼梯**：通过命令直接放置时走默认 state（不经 `resolve`），不计算 facing/
  half/shape；本轮未改命令路径。
- **性能**：每次放置/破坏对 3x3 做最多 9 次 state 查询，映射/表查找 O(1)，仅在模组方块变更时；
  原版方块变更不进入（`nId.startsWith("minecraft:")` 跳过中心/邻居，但 3x3 循环仍读取 store，
  最多 9 次 `storeGet`）。
