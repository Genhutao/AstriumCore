# 第 29 轮审计：玩家空闲踢出 `/setidletimeout`（native 空闲计时 + `multiplayer.disconnect.idling`）

日期：2026-12-18
基线：`eba7342`（第 28 轮；执行器 76，占位 7；`/setidletimeout` 仍是"无 idle 计时与空闲跟踪"占位）。
目标：实现真实 `/setidletimeout <minutes>`：native 连接层跟踪"玩家动作"入站包，超过阈值无动作时真实发送
`Disconnect(0x20)`（文本 `You have been idle for too long!`）并关闭连接，退服清理照常；0 = 关闭。

## 结果

- 真实执行器 **76 → 77**；"明确报错"占位 **7 → 6**：
  `data debug fillbiome place publish recipe`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.setidletimeout_command` 与
  `server.idle_kick` **PASS**（fish 实测 1 分钟空闲踢出 + 重连）；其他目标 `setidletimeout_command` PASS、
  `idle_kick` 为 N/A。
- `CommandExecutionSelfTest`：**393/393 PASS**（388 + 5 项 `/setidletimeout` 断言）；`CommandSelfTest` 35/35、
  `TabTrim` 12/12、`PermissionSelfTest` 54/54。
- 三目标 join：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`、`server.setidletimeout_command` PASS
  （`server.idle_kick`：fish 实测踢出 PASS；artifacts/big-globe 因非 fish 跳过 60s 等待记 N/A PASS）；
  `server.attribute_command` / `server.spectate_command` / `server.transfer_command` /
  `server.modblock_persistence` 等保持 PASS；仅剩 2 项静态注册表边界失败。
- 回归（新标准 rel 宿主/桥）：红石 44/44、流体 12/12、`mob_probe` pass=True（`failed=[]`）、`functional_probe`
  op 41/41 & nonop 32/32（`failed=[]`）、`container_round2` 57/57；全量严格屏幕（heavy-r11 + r12z）
  `initialized=95 failed=0`、`strict root-init=19/19`、exit=0。

## 实测证据（fish-of-thieves，`evidence.server_idle`）

| 命令 / 观测 | 实际结果 |
|---|---|
| `/setidletimeout 5` | `The player idle timeout is now 5 minute(s)` |
| `/setidletimeout 0` | `The player idle timeout is now disabled` |
| `/setidletimeout abc` | `Invalid minutes: abc (expected 0..100000; 0 disables the idle timeout)` |
| `/setidletimeout -1` | `Invalid minutes: -1 (expected 0..100000; 0 disables the idle timeout)` |
| `/setidletimeout 1` 后空闲等待 | 回复 `The player idle timeout is now 1 minute(s)`；玩家不再发送动作包（仅保活回复/后台包）；host.log：`player idle for 60039 ms (> 1 minute(s)) -> Disconnect(0x20) multiplayer.disconnect.idling sent=1 -> closing connection`；bot 收到 `Disconnect(0x20)`，reason 文本含 **`You have been idle for too long!`**；连接关闭（`conn=7 disconnect reason: idle timeout (player idle timeout reached)`） |
| 重连 | 同名 `HeavyProbe` 重新登录成功（空闲踢出不是封禁；退服清理/玩家数据写回正常）；`/setidletimeout 0` 再次确认 disabled；随后 `/stop` 正常停服 |

`evidence.server_idle.idle_kick`：`kicked=true`、`reason_ok=true`（reason 文本匹配）、`rejoin_ok=true`、
`rejoin_disable_reply` = disabled 文案；`host.log` 记录 `player idle for ... ms (> 1 minute(s)) -> Disconnect(0x20)
multiplayer.disconnect.idling sent=1 -> closing connection`。

## 实现

| 组件 | 说明 |
|---|---|
| `play_state.h` / `play_state.cpp` | 新增 `kPlayClientboundDisconnect = 0x20`；`append_play_disconnect_plain(out, text)`：payload = 根 `TAG_String`（`0x08` + u16 长度 + Java modified UTF-8，与 Java `MessageWire.componentNbt(纯文本)` 同构）+ `packet_append(0x20)`；声明 `set_idle_timeout_minutes` / `idle_timeout_minutes`。 |
| `acceptor.cpp` | `PlaySlot::last_action_ms`（atomic steady 毫秒）；`register_play_player` 初始化；`handle_play_packet` 对**非后台**入站 PLAY 包刷新时间（排除 keepalive 0x1B、pong 0x2C、ping request 0x25、accept teleportation 0x00、chunk_batch_received 0x0A、client_tick_end 0x0C、client_information 0x0D、command_suggestion 0x0E、custom_payload 0x15、resource pack 0x30）；连接线程每 ≤200ms 循环里检查阈值（`last_action_ms > 0 && now-last > minutes*60000`）→ 发 Disconnect + `close_reason = "idle timeout ..."` → 正常退出清理段（playerdata 写回/退服注销/关 socket）；全局 `g_idle_timeout_minutes` + `set_idle_timeout_minutes`/`idle_timeout_minutes`。 |
| `jvm_host.cpp` / `NativeBridge` | JNI `setIdleTimeoutMinutes(int)` → `mc::net::set_idle_timeout_minutes`；`NativeBridge.setIdleTimeoutMinutes(int)`。 |
| `SetIdleTimeoutCommand`（新） | `/setidletimeout <minutes>`：0..100000（越界/非整数明确报错）；0 → `The player idle timeout is now disabled`；N → `The player idle timeout is now N minute(s)`（原版 en_us 文案）；独立 JVM 无 native 绑定时报 `Idle timeout control is unavailable ... not bound`，不伪造；补全 `0 1 5 15 30`。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 76→77；`missingReason` 删除 `setidletimeout` 占位（剩余 6）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 77；5 项断言（usage、非整数/负数/过大拒绝、独立 JVM native 未绑定明确报不可用）。 |
| `heavy_join_probe` | 4j：`/setidletimeout 5/0` 回复、非法/负数拒绝；fish 额外：设 1 分钟 → 等待（≤95s，仅保活/后台包）→ 断言 `kicked` + Disconnect 文本 `You have been idle for too long!` → 重连成功 → `/setidletimeout 0` → 用重连后的 bot 发送 `/stop`；`server.setidletimeout_command`、`server.idle_kick`。 |

## 边界与未覆盖（如实）

- **空闲判定为"无玩家动作入站包"**：排除 keepalive/pong/ping/teleport-confirm/chunk-batch/client-info/
  client-tick-end/command-suggestion/custom-payload/resource-pack 等后台包（近似原版 `resetLastActionTime`
  只覆盖动作/移动/交互/命令/容器等入站包；未逐包对齐原版清单，例如客户端纯视角/移动包都算动作）。
- **Disconnect 文本为纯文本组件**（`You have been idle for too long!`，与 en_us 译文一致），不是
  `translatable` 组件（客户端非英文语言环境仍显示英文）；不派发 `PlayerKickEvent`（无该事件的
  native 侧派发路径；踢出原因在 host.log 记录）。
- 阈值仅由 `/setidletimeout` 设置（不从 `server.properties` 的 `player-idle-timeout` 读取）；参数范围
  0..100000（原版 `integer()` 接受任意 int；负值在本运行时明确拒绝）；空闲检查在连接线程 ≤200ms 循环
  中执行，因此实际踢出时刻为阈值后 ≤~0.2s。
- 踢出后连接关闭前已发 Disconnect；玩家数据写回/退服清理走既有路径（fish 重连验证正常）。
- 剩余 6 个占位：`data debug fillbiome place publish recipe`。
