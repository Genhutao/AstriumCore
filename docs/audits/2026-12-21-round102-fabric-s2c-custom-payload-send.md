# 第 102 轮（B4-45）：真实 Fabric S2C 自定义载荷出站（ServerPlayNetworking.send）+ 连接/载荷 codec 语义

基线：`c03b8fd`（B4-44；`screen-6y70fthl`：19/19 root init、95/95 初始化、abstract 0、
applied 878、targets 469、RSS 670；`join-r101-final.log`：13/13 JOIN_OK、13/13 failed=[]；
`rel-r101` 全绿 + command_probe 单跑重试 466/466）。

本轮目标来自 B4-44 暴露的真实 join 缺口：roadweaver 的
`ServerPlayConnectionEvents.JOIN` 监听器调用真实 Fabric API
`ServerPlayNetworking.send(player, payload)` 时：
1. `player.field_13987`（ServerPlayer 的连接 handler 字段）为 null → Fabric API 内 NPE；
2. 真实 Fabric API 走 `player.field_13987.method_14364(ClientboundCustomPayloadPacket)`，
   影子树里该方法在父类 `ServerCommonPacketListenerImpl`（class_8609）上，C++ dispatch
   无法携带外部 `Packet` 参数；
3. payload 的 `CODEC` 由 `CustomPacketPayload.codec(StreamEncoder, StreamDecoder)`
   （`class_8710.method_56484`）构造，影子树里是返回空占位 `class_10185$_1` 的 C++ 桩，
   编码器丢失；
4. JOIN 事件派发早于 native 为本连接创建 PlaySlot（在线槽），此刻按 entity_id 发帧
   返回 0 连接。

## 1. 实现（全部真实语义，不伪造发送/不猜 payload 布局）

### 1.1 玩家 ↔ 连接 handler 双向绑定
- `RealShadowRuntime.playerShellFor`：创建绑定 Bukkit 玩家的 ServerPlayer 壳后调用
  `linkPlayerConnection`：创建 `class_3244`（ServerGamePacketListenerImpl）壳，写入
  `handler.field_14140 = player`，并回写 `player.field_13987 = handler`。
- `connectionHandler` 复用同一已绑定 handler（不再每次新建）；`playerForSender` 复用。
- 这样真实 Fabric API `ServerPlayNetworking.send/getSender` 读到的 `player.field_13987`
  是真实连接 handler 壳。

### 1.2 `ServerCommonPacketListenerImpl.send(Packet)`（method_14364）
- `RealShadowSemantics` 新增目标 `net/minecraft/class_8609`（`SERVER_COMMON_LISTENER`），
  与 `class_3244` 一起重写 `method_14364(Lnet/minecraft/class_2596;)V` →
  `connectionSendPacket`。
- `connectionSendPacket(handler, packet)`：
  - 仅接受 `ClientboundCustomPayloadPacket`（`class_2658`，读 `comp_1646` 字段得到
    `CustomPayload`）；其它 Packet 明确抛 `UnsupportedOperationException`（不静默丢弃/不伪造）；
  - 由 handler → `field_14140` → 绑定 Bukkit `McPlayer` → `getNetworkEntityId()` 取得真实
    网络实体号；无连接玩家/实体号 ≤0 时如实记录并跳过；
  - 通过真实 Fabric `PayloadType` 编码 payload（见 §1.3）；
  - 以真实 774 PLAY `custom_payload`（客户端包 ID **0x18**）帧发送：
    payload body = `varint(channelLen) + channel UTF-8 + payloadData`，经
    `NativeBridge.sendPlayPacket(target, 0x18, body)` 写到该玩家连接（不要求 Bukkit
    `minecraft:register` 频道注册，符合 Fabric/vanilla custom payload 行为）。

### 1.3 Fabric payload codec 真实语义（`class_8710.method_56484`）
- `RealShadowSemantics` 新增目标 `net/minecraft/class_8710`（`CUSTOM_PAYLOAD`），重写
  `method_56484(Lclass_9143;Lclass_9141;)Lclass_9139;` → `RealShadowRuntime.customPayloadCodec`。
- `customPayloadCodec(encoder, decoder)` 返回一个真实 `class_9139`（PacketCodec）JDK 代理，
  持有模组/vanilla 传入的 encoder（`class_9143`）与 decoder（`class_9141`）：
  - `encode(...)` → 调用 encoder 的真实 lambda；参数顺序按 `class_9143.encode(value, buf)`
    （实测 mod lambda 签名 `(AccessSyncPayload, class_9129)`，与 `class_9142.encode(buf, value)`
    相反）；
  - `decode(...)` → decoder lambda；
  - 其它组合子方法返回 proxy/默认值或明确 UOE（不伪造组合语义）。
- `fabricPayloadChannelBytes(payload)`：
  - `payload.method_56479()` → `class_9154` → 字段 `comp_2242`（Identifier）→ channel 文本；
  - 通过真实 `PayloadTypeRegistryImpl.PLAY_S2C` 的 `packetTypes` 查该 channel 的
    `PayloadType`（`class_8710$class_9155`，字段 `comp_2244` = codec）；
  - 构造真实 `RegistryFriendlyByteBuf`（`class_9129`，底层 Netty `Unpooled.buffer()`，
    注册表访问用 §B4-44 的真实 RegistryAccess）；
  - 调 `class_9142.encode(codec, buf, payload)` → 若 codec 为我们的代理则进入模组真实
    write lambda（例如 `class_9129.method_52964(boolean)` → Netty `writeBoolean`）；
  - 读取 `writerIndex()` 字节作为 payload data（不猜测字段布局）。
- 反射访问对非 public payload 类（如 `MapNetworkFabric$AccessSyncPayload`）统一
  `setAccessible(true)`，避免 `IllegalAccessException`。

### 1.4 Join 时序：PlaySlot 尚未创建时的延迟 flush
- 实测 native 在 `send_play_initial` 完成后才创建 `PlaySlot`（`slot->entity_id =
  play_session.entity_id`），而 `PlayerEventDispatcher.pump` 派发 JOIN 更早；此时
  `play_send_encoded_packet` 返回 0。
- `connectionSendPacket` 遇到 rc=0 时把 `{target, 0x18 body, channel}` 入队
  `PENDING_FABRIC_SENDS`（日志 `fabric send queued ...`），不谎称已发送；
- `Bootstrap` tick 在 `PlayerEventDispatcher.pump` 后调用
  `RealShadowRuntime.flushPendingFabricPackets()`：槽就绪后重发，成功日志
  `fabric send flushed channel=... target=... bytes=... attempts=N`；最多重试 60 tick，
  仍失败如实记录 `dropped`。

### 1.5 探针证据增强
- `tools/server-bench/heavy_join_probe.py` 的 `HeavyBot` 在 PLAY 阶段捕获 `0x18`
  Clientbound Custom Payload，解析 channel（`read_mcstr`）与剩余字节数，写入
  `result.json` 的 `evidence.custom_payloads_received`（只增证据，不参与判定/不改变通过条件）。

## 2. 实测（roadweaver 单根）

命令：
```bash
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug roadweaver \
  --shadow build/fabric-r12z/classes-real-intermediary
```

- **出站链路端到端成立**（`build/heavy-join/roadweaver/host.log`）：
  - `[mod] fabric send queued channel=roadweaver:map_access_sync target=1 bytes=1 (connection slot not ready yet)`
  - `[mod] fabric send flushed channel=roadweaver:map_access_sync target=1 bytes=28 attempts=4`
    （body=varint(26)+`roadweaver:map_access_sync`(26)+1 字节 boolean，共 28 字节；rc>0）；
  - 客户端探针真实收到并解析：`evidence.custom_payloads_received =
    [{"channel": "roadweaver:map_access_sync", "bytes": 1}]`；
  - 结果：`JOIN_OK; root init; MOD WIRE DATA ONLY; failed=[]; bridge_ok=True`。
- **JOIN 监听器进展**：
  - 首个进服（OP 玩家 `HeavyProbe`）：`MapAccessService.canOpenMap` 经权限短路，
    `ServerPlayNetworking.send` 真实出站成功 → join 监听器**无 WARN**；
  - 第二次进服（非 OP `HeavyProbe2`）：`canOpenMap` 走
    `player.level().getServer()`；`ServerPlayer#level()`（method_51469）仍未建模 →
    该连接 join WARN（真实剩余缺口）；`failed=[]` 不受影响。
  - roadweaver SERVER_STARTED 仍为 `MinecraftServer#getLevel`（`Level.OVERWORLD` 静态键
    未 seed + `ServerLevel` 未建模）；SERVER_STOPPING `getAllLevels()` null；tick-end
    `getPlayerList()` null —— 均为真实未建模项，WARN 隔离。
- 构建：`scripts/build-java-rt.ps1` 成功；`MixinSelfTest` **PASS 153 / FAIL 0**。

### 2.1 全量屏幕（最终 `screen-hdie_kb2/large/screen.log`；中间 `screen-opal60gx`）

- 最终摘要：`large 19 32 0 670`；`discovered=110 skipped=15 loaded=95 initialized=95
  failed=0 jar-errors=0 mixin-targets=469`；`strict root-init=19/19`；RSS **670 MiB**
  （与 B4-44 相同；中间构建 `screen-opal60gx` 为 662 MiB）。
- 与 B4-44（`screen-6y70fthl`）同口径对比（脚本 grep 计数）：targets 469、applied 469、
  inject skipped 244、modifyArg skipped 34、VerifyError 2、interface 172、transform 461、
  abstract 0、spec skipped 45、direct unavailable 1 —— **全部不变**；新增 `class_8710` /
  `class_8609` / `class_1297.toString` 目标未引入新 VerifyError 或初始化失败。
- 事件 WARN 与 B4-44 相同（11 API + 1 hook）：farmers/friends/biomes 的 template_pool、
  modernerb registries()/getAllLevels、roadweaver getLevel、cc getWorldData、thermoo
  thermoo:environment、cca scoreboard、tick-end getPlayerList、SERVER_STOPPING levels。

### 2.4 重型 13 根真实进服（最终 `join-r102b-final.log`，08:51–09:19）

- **13/13 `JOIN_OK`、13/13 `failed=[]`、13/13 `bridge_ok=true`**；11 根 `world_command_only`、
  `roguelikedungeons` `command_only`、`streams-reflowing`/`roadweaver` `wire_only`。
  - 首次重型（08:07 启动）中 cc 因 §2.3 的 `Entity.toString` 回归失败、magic-vibe 出现
    命令树瞬时失败；修复后最终重跑全部通过（cc 的 `/computercraft dump` 文本回退
    `usable`，command_expectations_met 通过）。
- **逐根 `custom_payloads_received` 证据**（探针只记录本根收到的 0x18 载荷，逐根隔离）：
  仅 `roadweaver` 收到
  `[{"channel": "roadweaver:map_access_sync", "bytes": 1}]`；其余 12 根 `[]`
  （无 Fabric 出站载荷，符合预期）。
- **join 监听器真实 WARN 变化**：
  - 4 根（decocraft / streams-reflowing / graveyard / roadweaver 的第二次非 OP 进服）
    均为 `ServerPlayer#level():LServerLevel` 未建模（`methodId=0x4D483B5A`）；roadweaver
    首次 OP 进服已无 join WARN（真实出站 map_access_sync 成功）；
  - 其它 WARN 与屏幕一致：farmers 等 template_pool、cc `getWorldData`、thermoo 等
    SERVER_STARTED/STARTING、tick-end `getPlayerList`、allow-block-break `state`、
    SERVER_STOPPING `levels`。

### 2.2 REL 9 项顺序回归（最终 `build/rel-r102b/`，`rel-r102b-*.log`，08:42–08:50）

最终构建全部 9 项一次顺序通过（无重试）：

| 项 | 结果 |
| --- | --- |
| `CommandExecutionSelfTest` | **504/504 PASS**（3165 ms） |
| `crafting_probe.py` | **15/15** |
| `container_round2_probe.py` | **66/66 PASS** |
| `command_probe.py` | **466/466 PASS**，`host_exit=0`（含 `plugins lists CommandStateProbe + DemoPlugin`，一次通过） |
| `functional_probe.py --mode op --seconds 24` | **45/45**，`pass=true` |
| `functional_probe.py --mode nonop --seconds 24` | **36/36**，`pass=true` |
| `harvest_probe.py` | **44/44 PASS** |
| `mob_probe.py` | **14/14**，`mob_probe.json pass=true` |
| `dimension_probe.py` | **14/14 PASS** |

- 中间构建（`build/rel-r102/`，08:00 前）同样 9 项全绿（selftest 2380 ms）；最终构建
  复跑全绿。B4-45 新增 tick flush 仅在 `PENDING_FABRIC_SENDS` 非空时工作（无出站载荷时
  单次 `isEmpty()` 返回）；REL 全绿证明无回归。

## 2.3 回归排查与修复（真实失败 → 根因 → 修复）

在首次重型 `--all`（08:07 启动）与 cc 单根调试中暴露两类回归，均已定位修复并复测：

1. **CC `/computercraft dump` 从文本回退误入网络发送**：
   - 根因：B4-45 `linkPlayerConnection` 对**所有**玩家壳（含命令源合成壳）都设置
     `player.field_13987`；CC 的 `PlatformHelper.isFakePlayer(ServerPlayer)` 判定为
     `field_13987 == null || player.getClass() != class_3222`，于是命令源视图不再被判为
     fake → `CommandUtils.isPlayer`=true → `TableBuilder.display` 走
     `ServerNetworking.sendToPlayer(ChatTableClientMessage)` → 组件流 codec
     `class_8824.field_48540` 的 `encode` 落到 C++ `StreamEncoder#encode` 未建模 stub
     （`UnsupportedOperationException`），dump 失败。
   - 修复：`playerForSender`（命令源/展示用合成 ServerPlayer 视图）恢复为不绑定连接
     （`field_13987` 保持 null）；真实 JOIN/连接 handler 由
     `connectionHandler → playerShellFor` 建立双向绑定。CC 按自身语义走文本表格回退，
     `/computercraft dump` 恢复 `usable`；roadweaver JOIN 仍走链接壳，出站 map_access_sync
     不受影响。
   - 调试证据：`Command failed: IllegalStateException: ... cannot encode Fabric payload
     dan200.computercraft.shared.network.client.ChatTableClientMessage ... StreamEncoder#encode`
     与堆栈 `ChatTableClientMessage.write → class_9142.encode → ShadowDispatch`。
2. **`Entity.toString` 阴影 dispatch 错误**：
   - 根因：`connectionSendPacket` 跳过分支日志里对玩家壳做字符串拼接
     （`" player=" + playerShell` → `String.valueOf` → 阴影 `class_1297.toString` C++
     dispatch 未建模）。
   - 修复：日志只记录类名/包名（不再拼接阴影对象）；并新增真实语义
     `Entity.toString()` → `name['uuid']`（`entityToString`，绑定玩家用真实名字/UUID，
     未绑定实体用类名/全零 UUID，不冒用身份）。同时 `connectionSendPacket` 支持
     sender 为等价 Bukkit Player 视图时按 UUID 解析在线 `McPlayer` 取得真实 network id。
3. **探针瞬时噪声（如实记录）**：
   - 首次重型 `--all` 中 cc 的 `Entity.toString` 失败为上述真实回归；magic-vibe 的
     `client.command_tree_received` / `server.transfer_command` 失败与 cc 单根调试中
     偶发 `client.command_tree_received` 同类：bot 在首屏大包/命令树到达窗口内未捕获
     `Declare Commands(0x10)`；同一构建/同一命令**重跑 cc 单根 `failed=[]`**（dump
     `usable`，命令树收到）。最终重型 `--all` 重跑结果见 §2.4。
   - 为定位命令失败，新增 **env 门控**调试开关 `MCCHAJIAN_CMD_DEBUG=1`（CommandBridge /
     ModContentBridge 打印失败堆栈；默认关闭零输出），探针 env 允许列表透传该变量。

## 3. 残余边界（本轮实测暴露 / 仍未建模）

- **`ServerLevel` / 世界对象**：`ServerPlayer#level()`、`MinecraftServer#getLevel/getAllLevels/
  getPlayerList/getScoreboard/getWorldData` 均未建模；`Level.OVERWORLD/NETHER/END` 静态键
  仍为 null。导致：roadweaver 非 OP join（`level().getServer()`）、SERVER_STARTED/
  SERVER_STOPPING、tick-end；streams/graveyard/decocraft join 的 `ServerPlayer#level()`
  仍 WARN。
- **Payload 编码边界**：仅支持通过 `CustomPacketPayload.codec(encoder, decoder)`
  （`class_8710.method_56484`）构造的 payload；使用 `method_56485`（fallback provider）或
  其它 codec 构造方式的 payload 仍走影子占位/明确失败；`class_9142.encode` 若落到
  C++ `StreamEncoder` 未 curated 项会如实抛错。`PacketSender` 形参仍传 null（未构造真实
  Fabric addon `PacketSender`）；仅 `ServerPlayNetworking.send/getSender` 通过
  `player.field_13987` 链路工作。
- **Send 范围**：`ServerCommonPacketListenerImpl.send(Packet)` 仅建模
  `ClientboundCustomPayloadPacket`；其它 Packet 类型明确 UOE；不伪造通用发包。
- 既有：动态世界生成注册表（biome/template_pool）仍只在 native；cc `getWorldData` /
  CreativeModeTabs；fish/cc DataFixers VerifyError；ChunkHolder updateFutures*；ARM64 阻塞。

## 4. 复现

```bash
timeout 1200 powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
CP="java/rt/build/classes;java/demo/build/classes;$(cat tools/codegen/deps-cp.txt)"
F:/JDK21/jdk-21.0.3+9/bin/java.exe -cp "$CP" com.mcchajian.rt.mixin.selftest.MixinSelfTest
python -B -X utf8 tools/server-bench/heavy_join_probe.py --slug roadweaver \
  --shadow build/fabric-r12z/classes-real-intermediary
```
