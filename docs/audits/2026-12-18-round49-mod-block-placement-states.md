# 第 49 轮（B3-3）审计：模组方块放置状态 + 门两格 + 相邻栅栏/墙连接更新

日期：2026-12-18
基线：`a82ebb2`（B3-2 采集规则 + 内置原版战利品表）。B3-1 让模组方块拥有真实多变体
StateDefinition、B3-2 补齐硬度/工具，但**放置仍一律写 default state**：楼梯永远朝北/下半、
门只放一半、栅栏永不连接、柱永远 y 轴、台阶永远 bottom、活板门/栅栏门永远朝北。本轮把
`getStateForPlacement` + `updateShape` 的模组方块版本接到真实网络放块/破块路径。

## 1. 实现
- **`ModBlockPlacement.java`**（新，`com.mcchajian.rt.inventory`）
  - 形状识别完全基于真实属性表（`RealShadowRuntime.runtimeBlockDefaultProps`），不依赖方块类：
    * 楼梯（`shape+half+facing`）：`facing = Direction.fromYRot(yaw)`（0=南 90=西 180=北 270=东）；
      `half = clickedFace==DOWN || (clickedFace!=UP && clickY-posY>0.5) ? top : bottom`；
      `shape=straight`；
    * 柱（`axis` 无 `facing`）：`axis = clickedFace.getAxis()`（DOWN/UP→y，NORTH/SOUTH→z，WEST/EAST→x）；
    * 台阶（`type+waterlogged`）：目标已是同种台阶 → `double`（若 native 可替换）；
      否则 `clickedFace==DOWN || (clickedFace!=UP && clickY>0.5) ? top : bottom`；
    * 活板门（`half+facing+open+powered`）：侧击 → `facing=clickedFace`、`half` 取点击高度；
      上/下击 → `facing = opposite(horizontal yaw)`、`half = UP?bottom:top`；`open/powered=false`；
    * 栅栏门（`in_wall+facing+open+powered`）：`facing=horizontal yaw`、其余 false；
    * 门（`hinge+half+facing+open+powered`）：上方必须可替换（否则返回 0 拒绝、**不扣物品**）；
      `facing=horizontal yaw`、`hinge=left`、`open/powered=false`；下半 state 为主块，**上半
      state（half=upper）作为伴随块**（dx=0,dy=+1,dz=0）返回；
    * 栅栏/墙（`north+east+south+west`）：四邻连接态按原版 `connectsTo` 近似逐向计算；墙另有
      `up = 上方为实心`、侧值 `low`/`none`。
  - 精确 state 由 `RealShadowRuntime.runtimeBlockStateFor(id, 完整属性 token)` 查表，不伪造 id；
    未知形状（按钮/压力板/告示牌等）回退 default state。
  - **`neighborUpdates(oldState,newState,x,y,z)`**：返回扁平 `{x,y,z,newState}`：
    1) 破坏/替换门的一半 → 另一格（y±1 同方块）写入 air；
    2) 变化点四邻中凡是模组栅栏/墙（属性含 north/east/south/west 且非 `minecraft:`）→ 读取
       四邻重新计算连接（含 `up`），与当前 state 不同才输出。
  - 连接判定 `connectsTo`：同种方块；`fence_gate` 按 `FenceGateBlock.connectsToDirection`
    （gate facing 轴 == 朝栅栏方向顺时针轴）；其它模组栅栏/墙视为相接；原版方块按
    `BlockBehavior.isSolid(state)` 且排除 `isExceptionForConnection`（树叶/屏障/南瓜/西瓜/
    潜影盒等）；模组方块实心为启发式（排除 leaves/sapling/flower/grass/plant/sign/torch/
    button/pressure_plate/rail/carpet/vine/water/lava/cloud/... 名单）。
  - 读取世界：复用已有 `NativeBridge.storeGet(x,y,z)`（连接线程 TLS store + `ensure_store_chunk`）。
- **`InventoryBridge`**：新增 `placeHeldBlock(entityId, clickedFace, yaw, instabuild, tx, ty, tz,
  clickOffsetY)`（模组方块走 `ModBlockPlacement.resolve`，被挡返回 0 不扣物品；原版物品沿用
  `PlacementStateTable`）、`placeSecondary()`、`modNeighborUpdates(old,new,x,y,z)`；旧重载保持不变
  （自检/托管容器预览仍按 default/旧规则）。
- **native（`acceptor.cpp`）**：
  - JNI：`placeHeldBlock (IIFZIIIF)J`（新增目标坐标 + 点击高度）、`placeSecondary ()J`、
    `modNeighborUpdates (IIIII)[I`；
  - 网络放块调用传入 `(px,py,pz)` 与 `clickOffsetY = (use.y + use.cursor_y) - py`；
  - 放块广播后、破块广播后调用 `apply_mod_block_shape_followups(...)`：
    * 放置：先写伴随块（门上半格；静默写 + Broadcast 0x08/0x52），再做邻接形状更新；
    * 破坏：做伴随块移除（门另一半）+ 邻接形状更新；
    * 所有跟随块写走新 `play_store_write_state_silent`（仅 store CAS + 脏标记；**不派发**
      EV_BLOCK2/EV_BLOCK_PLACE，形状变化不是破块/放块；不写事件、不动容器），成功后广播
      Block Update；日志 `mod block secondary placed` / `mod block shape update`。
- **`play_state.{h,cpp}`**：新增 `play_store_write_state_silent(store,x,y,z,expected,state)`（持
  `play_store_write_mutex`；expected 不符则只有当前已是目标态才视为成功；拒绝托管容器）。
- **探针（`heavy_join_probe`）**：big-globe 新增 `server.mod_block_placement_states`（16 项），
  覆盖：楼梯（地面 yaw180→north/bottom；点击石支撑北面+0.75 高度+yaw0→south/top）、柱
  （y/x/z 三轴）、活板门（上击→north/bottom）、台阶（bottom + 支撑下击→top）、门（yaw90→
  west 下半+上半；破下半→两格皆 air）、栅栏 A/B 连接（A 南邻台阶→south=true；B 在 A 北侧
  → A north=true & B south=true；破 B→A north=false；破台阶→A 全 false）。
  另修 hand-loop 留块检测：门下半+上半同 section 会聚合为 `0x52`，旧代码只认 `0x08` → 改为
  `decode_block_updates` 解 0x08/0x52。

## 2. 实测（heavy-r30 / big-globe）
- `big-globe heavy_join`：**`JOIN_OK; root init; failed_checks=[]`**（211.7 s）：
  `server.mod_block_placement_states` 16/16、`server.mod_block_states_tool_loot`、
  `server.mod_block_hand_placement`（含两格门、0x52 留块）、`server.modblock_persistence`
  （重启后门/方块持久化）、`server.loot_*`、mob/root 等全部通过。
- 日志证据（节选）：`place=(4,-59,3) new_state=30247 (bigglobe:charred_fence)`；
  放 B `(4,-59,2)` 后 `shape update: (4,-59,3) state=30247 -> 30239`；破 B 后
  `30239 -> 30247`；破台阶后 `30247 -> 29743`（默认态）；门 `secondary placed:
  (3,-58,2) state=0 -> 29811 (companion of (3,-59,2) state=29819)`；破门下半后
  `shape update: (3,-58,2) state=29811 -> 0`。
- 回归：见 §3（REL：functional/mob/harvest/container/command/dimension；heavy：
  graveyard/fish/friends + 严格屏幕）。

## 3. 回归与边界
- REL 回归（rel 宿主 + 新 Java）：
  - `functional` op **41/41**、nonop **32/32**（原版放块/交互/破块路径不变）；
  - `mob_probe` **14/14**；`harvest_probe` **44/44**；`container_round2_probe` **66/66**；
    `command_probe` **466/466**；`dimension_probe` **14/14**；
  - `CommandExecutionSelfTest` **504/504**、`CommandSelfTest` 35/35。
- heavy-r30（新 native + 新 Java + shadow 类 + 内置 zip）：
  - big-globe `failed_checks=[]`（211.7 s；§2 新 16 项放置/连接断言全过）；
  - the-graveyard-fabric `failed_checks=[]`（126.1 s）；
  - fish-of-thieves `failed_checks=[]`（201.8 s）；
  - friends-and-foes `failed_checks=[]`（106.3 s）；
  - 严格屏幕：`large 19/32`、root-init **19/19**、`loaded=95 initialized=95 failed=0`、
    `mixin-targets=254`、峰值 571 MiB。
- **边界（如实）**：
  - **仅模组方块做形状更新**：原版栅栏/楼梯/墙/门的邻接 shape 更新仍走既有（有限）路径，
    本轮未改动原版方块；变化点四邻为 `minecraft:` 时跳过。
  - **楼梯 shape 恒为 `straight`**：未实现 `getStairsShape`（inner/outer left/right 邻接推断）；
    门 `hinge` 恒为 `left`（未按左右邻门推断）；`fence_gate.in_wall` 恒 false；`waterlogged`
    恒 default false（流体模型未接入放置）；按钮/压力板/拉杆/告示牌/挂签/墙高矮等回退默认态。
  - **模组"实心"为启发式**：`modSolid` 按 id 名单排除非实心；台阶/活板门/门被当作实心 →
    栅栏可能对顶台阶/门过度连接（探针已按该行为断言 B 与顶台阶）；原版实心用
    `BlockBehavior.isSolid`（`blocksMotion`）近似 `isFaceSturdy`（方向性未建模）。
  - **邻接更新范围**：只更新变化点水平四邻的模组栅栏/墙；不做对角/上方链式传播（破一个
    支撑只直接更新四邻；复杂红石/门联动未建模）。`/setblock`、`/fill`、命令桥写入不触发
    形状跟随（仅网络放置/破坏路径）；Java 插件 Block.setType 亦不触发。
  - **插件取消回滚**：A-7 回滚只恢复中心方块；门伴随上半格与邻接栅栏连接更新**不随
    BlockPlaceEvent/BlockBreakEvent 取消回滚**（取消放门可能留下上半格；取消破门不恢复）。
  - **台阶 double**：目标位置已是同种台阶时 Java 返回 double state，但 native
    `play_place_target_replaceable` 是否允许替换同种台阶未单独验证/探针未覆盖；若被拒则
    回退旧行为（不可叠放）。
  - **性能**：每次放置/破坏多一次 JNI（`modNeighborUpdates`）+ 至多 4 次 `storeGet`（邻接）
    与少量静默写；仅网络低频路径；未做批量基准（单次 < 1 ms 量级预期，未测）。
  - 形状跟随写不触发光照/方块刻/邻接红石更新（形状方块通常不发光；不驱动已实现的红石
    机制）。
