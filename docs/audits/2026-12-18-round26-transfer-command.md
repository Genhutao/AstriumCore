# 第 26 轮审计：跨服转移 `/transfer`（真实 `ClientboundTransfer(0x7F)` + 断开）

日期：2026-12-18
基线：`1fee857`（第 25 轮；执行器 73，占位 10；`/transfer` 仍是"缺跨服转移通道：McPlayer.transfer UOE"占位）。
目标：实现真实 `/transfer`：按 1.21.11 协议发送 `ClientboundTransfer` 包（hostname + port）并断开当前连接，
对齐原版参数语法与 Paper 的 "Transfer + disconnect" 语义。

## 结果

- 真实执行器 **73 → 74**；"明确报错"占位 **10 → 9**：
  `attribute data debug fillbiome place publish recipe setidletimeout spectate`。
- `heavy_join_probe`（fish-of-thieves，真实宿主）新增检查 `server.transfer_command` **PASS**（5 项子条件全真）。
- `CommandExecutionSelfTest`：**374/374 PASS**（367 + 7 项 `/transfer` 断言）；`CommandSelfTest` 35/35、
  `TabTrim` 12/12、`PermissionSelfTest` 54/54。
- 三目标 join：`fish-of-thieves` / `artifacts` / `big-globe` 均 `JOIN_OK`、`server.transfer_command` PASS、
  `server.modblock_persistence` / `server.world_save_clean` / `server.loot_command` 等保持 PASS；仅剩 2 项静态
  注册表边界失败。（big-globe 首次回归时探针留放方块扫描误捕同窗口无关 0x08 方块更新（(52,-58,58)）导致
  位置记错；已把扫描钉死在期望放置格 `(tx,ty+1,tz)`，重跑 PASS。）
- 全量严格屏幕（heavy-r10 + r12z）：`initialized=95 failed=0`、`strict root-init=19/19`、exit=0。
- `CommandSelfTest` 35/35、`TabTrim` 12/12、`PermissionSelfTest` 54/54；`CommandExecutionSelfTest` 374/374。

## 协议 ID 依据（1.21.11 / 774）

`ClientboundTransferPacket` 是 common 包、内联进 PLAY。用 Paper 1.21.11 服务端 jar 的
`GameProtocols` 注册序（`javap -c`）计算 clientbound PLAY 列表：`ClientboundTransferPacket` 在
STREAM_CODEC 注册序列 index 126 + BundleDelimiter 偏移 1 = **0x7F**；同表交叉核对既有实测 ID：
Disconnect 0x20、CustomPayload 0x18、KeepAlive 0x2B、ServerData 0x54、ResourcePackPush 0x4F 全部吻合。
`ClientboundTransferPacket#write` 实测载荷 = `writeUtf(host)`（VarInt 字节长 + UTF-8）+ `writeVarInt(port)`。

## 实测证据（fish-of-thieves，`evidence.server_transfer`）

第二探针玩家 `HeavyProbe2` 加入后，OP `HeavyProbe` 执行 `/transfer 127.0.0.1 <port> HeavyProbe2`：

| 观测 | 实际值 |
|---|---|
| 命令回复 | `Transferred HeavyProbe2 to 127.0.0.1:54261` |
| 目标连接收到的 0x7F 包 | payload 解析：`host="127.0.0.1"`, `port=54261`（raw_len=13 = 1+9+3：VarInt 长度 + 9 字节主机 + 3 字节 VarInt 端口） |
| 断开 | 收到 `Disconnect(0x20)`，reason = `Transferred to 127.0.0.1:54261`；bot2 `kicked=true`、连接关闭 |
| 目标服可重新加入 | 同名 `HeavyProbe2` 重新登录成功（`rejoin_ok=true`；transfer 不是封禁；离开时玩家数据正常写回） |

5 项子条件（reply / 0x7F payload / 0x20 / bot2 closed / rejoin）全部为真；同会话其余检查
（`server.modblock_persistence`、`server.world_save_clean`、`server.loot_command`、`server.function_*`、
`server.tick_control`、`server.mod_block_*`、`content.mod_items_*`）保持 PASS，仅剩 2 项静态注册表边界。

## 实现

| 组件 | 说明 |
|---|---|
| `native/src/net/play_state.h` | 新增 `kPlayClientboundTransfer = 0x7F`（含 ID 推导与交叉核对注释）。发包复用既有 `NativeBridge.sendPlayPacket` → `play_send_encoded_packet` 通道（无需新 native 逻辑）。 |
| `McPlayer.transfer(String, int)` | 真实实现：校验 host（1..255、可打印非空白 ASCII）与 port（1..65535）；编码 `Transfer` 载荷（VarInt 长度 + UTF-8 host + VarInt port）；`sendToSelf(0x7F, payload)` 发给本玩家连接；成功后 `transferred=true` 并 `kickPlayer("Transferred to host:port")`（发送 Disconnect 0x20）。无连接（`networkEntityId<=0`）或 JNI 未绑定时抛 `IllegalStateException`，不伪造送达；`isTransferred()` 现在反映真实状态。 |
| `TransferCommand`（新） | `/transfer <hostname> [port] <players>`（对齐 1.21.11 Paper `TransferCommand`：port 缺省 25565；players 为选择器/名/UUID，用 `CommandSupport.playerTargets` 解析 `@a/@s/@p/@r`/名字/UUID）；host/port 校验；逐个目标调用 `Player.transfer`；单个/多个成功回复；全部失败返回明确错误（含首因）；部分失败列出失败者；补全玩家目标。 |
| `BuiltinCommandRegistry` | `IMPLEMENTED` 73→74；`missingReason` 删除 `transfer` 占位（剩余 9）。 |
| `CommandExecutionSelfTest` | `EXPECTED_IMPLEMENTED` 74；7 项断言：usage、非法 port 文本、越界 port、无匹配玩家（缺省/显式 port 两路径）、参数过多、非玩家来源 `@s` 明确拒绝。 |
| `heavy_join_probe` | 4b-septies：第二个 bot `HeavyProbe2` 加入 → OP 执行 `/transfer 127.0.0.1 <port> HeavyProbe2` → 解析目标连接 0x7F 载荷、0x20 Disconnect、连接关闭 → 同名重连验证不是封禁；`server.transfer_command`。 |

## 边界与未覆盖（如实）

- **本地不迁移玩家数据**：`/transfer` 只发 Transfer + 断开；玩家数据在离开时按正常退服写回**本服**；不向目标服推送玩家数据
  （无代理/跨服数据同步协议）。目标服需自行允许该玩家加入（离线模式/正版验证取决于目标服）；目标地址不校验可达性
  （与原版一致：服务器只发指令，由客户端连接）。
- `hostname` 不接受空串/空白/控制字符（>255 字符拒绝）；IPv6 字面量如含 `:` 可发送（客户端解析），但未做 IPv6 专项测试。
- Transfer 之后用 Disconnect(0x20) 关闭会话（Paper 语义）；没有 `StoreCookie`/`CookieRequest` 跨服数据 cookie 流程。
- 被转移玩家在服务端 `onLeave` 时才从在线列表移除（bot 收到 0x20 后关闭连接；真实客户端收到 Transfer 后自行断开）。
- 剩余 9 个占位：`attribute data debug fillbiome place publish recipe setidletimeout spectate`。
