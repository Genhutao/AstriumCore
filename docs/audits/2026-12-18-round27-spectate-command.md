# 第 27 轮审计：旁观 `/spectate`（真实 `ClientboundSetCamera(0x5B)` 镜头跟随）

日期：2026-12-18
基线：`4d55ae4`（第 26 轮；执行器 74，占位 9；`/spectate` 仍是"缺 Set Camera 实体镜头包/旁观状态机"占位）。
目标：实现真实 `/spectate <target> [player]`：按 1.21.11 协议发送 `ClientboundSetCamera`（目标网络实体 id），
维护旁观目标状态，对齐原版检查顺序/错误文案与成功回复。

## 结果

- 真实执行器 **74 → 75**；"明确报错"占位 **9 → 8**：
  `attribute data debug fillbiome place publish recipe setidletimeout`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.spectate_command` **PASS**（7 项子条件全真）。
- `CommandExecutionSelfTest`：**380/380 PASS**（374 + 6 项 `/spectate` 断言）；`CommandSelfTest` 35/35、
  `TabTrim` 12/12、`PermissionSelfTest` 54/54。
- 三目标 join：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`、`server.spectate_command` PASS、
  `server.transfer_command` / `server.modblock_persistence` / `server.world_save_clean` / `server.loot_command`
  等保持 PASS；仅剩 2 项静态注册表边界失败。
- 全量严格屏幕（heavy-r10 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- `CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54、`CommandExecutionSelfTest` 380/380。
  （`PermissionSelfTest` 在并发回归时曾因 `tmp/perm-selftest/ops.json` 残留/文件占用出现 AccessDenied 抖动；
  清理 `tmp` 后单跑 54/54 PASS，非本轮代码问题。）

## 协议 ID 依据（1.21.11 / 774）

`ClientboundSetCameraPacket` 位于 clientbound PLAY 注册序（Paper 服务端 jar `GameProtocols`，`javap -c`）：
STREAM_CODEC index 90 + BundleDelimiter 偏移 1 = **0x5B**；同表交叉核对 RecipeBookAdd 0x48、RecipeBookRemove 0x49、
RecipeBookSettings 0x4A、SetPassengers 0x69、Transfer 0x7F 均吻合。`ClientboundSetCameraPacket#write` 实测载荷 =
`VarInt(cameraId)`（1 字节，目标 network entity id）。`kPlayClientboundSetCamera` 写入 `play_state.h`；
发包复用既有 `MessageBridge.sendTo` → `NativeBridge.sendPlayPacket` 通道（无需新 native 逻辑）。

## 实测证据（fish-of-thieves，`evidence.server_spectate`）

第二探针玩家 `HeavyProbe2` 重新加入后：

| 步骤/命令 | 实际结果 |
|---|---|
| （bot1 OP）`/gamemode spectator HeavyProbe2` | `Set HeavyProbe2's game mode to Spectator mode` |
| （bot1 OP）`/spectate HeavyProbe HeavyProbe2` | 回复 `Now spectating HeavyProbe (as HeavyProbe2)`；**目标连接收到 `0x5B`**，payload 解析 `camera_entity_id=1`（raw_len=1）== `HeavyProbe`（bot1）网络实体 id |
| `/spectate HeavyProbe2 HeavyProbe2` | `You cannot spectate yourself`（原版 self 检查优先） |
| `/spectate HeavyProbe2 HeavyProbe` | `Player HeavyProbe is not in spectator mode`（旁观者非旁观模式） |
| `/spectate Nobody` | `Player not found: Nobody` |
| `/spectate @e HeavyProbe2` | `Unsupported player selector @e. Supported selectors are @a, @p, @r and @s without options.` |

7 项子条件（gamemode / reply / 0x5B camera id / self / not-spectator / not-found / selector）全部为真；
同会话 `server.transfer_command`、`server.modblock_persistence`、`server.world_save_clean`、`server.loot_command`、
`server.function_*`、`server.tick_control` 等保持 PASS，仅剩 2 项静态注册表边界。

## 实现

| 组件 | 说明 |
|---|---|
| `native/src/net/play_state.h` | 新增 `kPlayClientboundSetCamera = 0x5B`（含 ID 推导与交叉核对注释）。 |
| `McPlayer.setSpectatorTarget(Entity)` | 真实实现：`null` → camera id = 自身网络实体 id（恢复自身视角）；否则取目标 `getEntityId()`（玩家=网络实体 id，实体池实体=wire id）；`VarInt(cameraId)` 经 `MessageBridge.sendTo(networkEntityId, 0x5B, payload)` 发给本玩家连接；无连接/`sendPlayPacket` 未绑定/写出 0 条连接时抛 `IllegalStateException`（不伪造送达）；目标为自身抛 `IllegalArgumentException`。记录 `spectatorCameraEntityId` 与 `spectatorTarget`。 |
| `McPlayer.getSpectatorTarget()` | 真实状态：返回最近一次 Set Camera 目标；目标玩家已离线时返回 `null`。 |
| `SpectateCommand`（新） | `/spectate <target> [player]`：目标与旁观者均由选择器层解析（`@s/@p/@a/@r`/名字/UUID，必须恰一个在线玩家）；检查顺序同原版：`target == spectator` → `You cannot spectate yourself`；旁观者非 `GameMode.SPECTATOR` → `Player <name> is not in spectator mode`；调用 `setSpectatorTarget`；回复 `Now spectating <target>`（显式指定他人旁观时附 `(as <spectator>)`）；控制台缺 `player` 参数明确报错；`@e`/多目标/未知玩家明确报错；补全玩家目标。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 74→75；`missingReason` 删除 `spectate` 占位（剩余 8）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 75；6 项断言：usage、未知玩家、参数过多、`@e` 选择器明确拒绝、`@a` 无在线玩家、带显式旁观者时的未知目标。 |
| `heavy_join_probe` | 4b-octies：`HeavyProbe2` 重连 → bot1 设其旁观模式 → `/spectate HeavyProbe HeavyProbe2` → 解析 bot2 收到的 `0x5B`（VarInt == bot1 实体 id）→ self / 非旁观者 / 未知玩家 / `@e` 错误路径 → `server.spectate_command`。 |

## 边界与未覆盖（如实）

- **目标范围 = 在线玩家**：`target` 走本运行时的玩家选择器层（`@s/@p/@a/@r`/名字/UUID）；`@e` 等实体选择器与
  **生物目标**不支持（本运行时选择器层没有实体过滤），明确报错不伪造；`/spectate @e[type=...]` 无法工作。
- **镜头由客户端跟随**：服务端只发 `Set Camera(0x5B)` 并记录目标实体 id；目标移动/传送到客户端由既有实体同步
  （Add Entity/Teleport/Set Entity Data）驱动；服务端不额外把旁观者传送到目标位置。目标离开/移除时客户端是否自动
  恢复视角由客户端行为决定（服务端 `getSpectatorTarget()` 对离线玩家返回 null；不主动补发复位包）。
- 无独立"停止旁观"子命令（与原版一致）；`setSpectatorTarget(null)` API 已实现（camera id 设回自身），但 `/spectate`
  语法没有空目标路径；切换目标 = 再次 `/spectate <other> [player]`。
- 旁观者需先处于 `SPECTATOR` 模式（`/gamemode spectator <player>` 或玩家自切）；旁观另一个旁观者允许（原版仅对
  `clientTrackingRange==0` 的实体类型报 cannot_spectate；本运行时玩家目标不触发该检查）。
- 剩余 8 个占位：`attribute data debug fillbiome place publish recipe setidletimeout`。
