# 2026-12-14：网络发送解耦 + 冷启动整域并行光照

## 范围

按架构评审的四个方向分批推进。本轮落地两个已验证改动：

1. **PLAY 发送 outbox / writer 池**（`native/src/net/acceptor.cpp`）
2. **冷启动整域并行光照**（`native/src/net/play_state.cpp`）

**未在本轮完成**：掉落物活跃索引与首屏分批（只完成了发送解耦，tick 侧活跃扫描仍在）、实体身份统一与布局代码生成。热缓存光照仍是串行，原因见下。

## 1. PLAY outbox / writer 池

- `play_slot_send()` 不再在调用线程做压缩/加密/socket 写，只把原始帧放入每连接有界 outbox（上限 64 MiB）。
- 独立 writer 线程池（默认 2，`MCCHAJIAN_NET_WRITERS=1..16` 可调）独占 `write_mutex`，按入队顺序执行 `send_codec_frame` / 共享预编码帧发送；每个连接同一时刻只有一个 writer 处理，保持包序与 CFB8 流状态。
- 共享光照压缩：无锁读取槽创建时缓存的 `(threshold, level)`，用独立 `PacketCompressor` 按配置组各压缩一次；加密或不满足共享条件的连接回退原始帧由 writer 各自编码。
- 聊天、成员/插件发送、大光照广播统一走队列；注册期 catch-up 仍在槽可见前的 `write_mutex` 内直发，保证首包顺序。
- 断线前 `play_slot_drain()` 等待队列发送完（2 s 上限），避免丢尾部包或慢客户端挂死连接线程；发送失败置 `write_failed` 并停止后续发送。

已知诊断差异：共享光照预编码帧不再记入各连接 `codec->compressor.stats()`，因此 `zstats` 只统计单连接自编码帧；不影响线缆字节。

## 2. 冷启动整域并行光照

- `play_light_flush()` 每批最多 `min(16, 可用域数)` 个域，先由现有线程池并行 `mc_light_domain_build()`，再由 tick 线程按原 job 顺序导出、差异、编码、入队。
- Lite 域池只有 4 个域，批次按 4 切分；批次内禁止 `light_slot_resolve` / `acquire_light_domain` 回收或驱逐已预留槽。
- 并行任务异常/提交失败时由 tick 线程补建。
- **仅在本次 flush 前缓存槽全空闲（冷启动）时启用**，且只并行前 16 个域；其余任务和热缓存 tick 保留原逐任务路径，因此不会改变槽驱逐、基线与 delta 帧，64 路/76 灯客户端包逐字节一致。
- 尝试过“热缓存也整域并行”的 check30：76 灯 P100 53.17 ms / over50 1，但并行分配槽导致 tick115 的光照 delta 基线与旧版不同（语义仍是合法全量刷新，但包序列不再逐字节一致），因此本轮改为冷启动安全并行。

## 验收证据（Windows x64，4 逻辑核，20 模拟玩家，Lite + wire dedup，状态哈希不变）

| 场景 | 基线（check26） | check31（本轮） |
|---|---|---|
| 1024 掉落物 / 1 GiB | P99 22.2749 / P100 288.5644 ms，over50 2 | P99 12.6429 / P100 92.0956 ms，over50 2 |
| 512 掉落物 / 256 MiB | P99 16.4199 / P100 151.2363 ms，over50 2 | P99 8.2620 / P100 61.2823 ms，over50 1 |
| 76 灯 roof stress | P99 56.1588 / P100 73.2682 ms，over50 20 | 两次：P99 60.37 / P100 72.36 / over50 16；P99 52.98 / P100 121.46 / over50 8 |

- 1024/512 场景最慢 tick 从 tick100 网络首屏（约 281 ms）转移为 tick101 首次光照（约 85 ms）。
- 峰值提交内存：1024→226.72 MiB；512/256→229.39 MiB；76 灯→226.66~226.90 MiB。
- 包一致性：三组运行 `state_hash`、`block_streams`、`light_by_receiver`、`moves_by_receiver` 与 check27（outbox alone，串行光照）逐项相同；76 灯光照哈希 `ec5badda…` 与 check26/27 相同。
- 回归：默认/Lite 启动各 7 项通过；JNI 拾取两种模式 `rc=2 ok=1`；wire replay 通过；104 domain exports 11,075,584 B 通过。
- 76 灯热 tick 仍约 40–50 ms，偶发 >100 ms 尖峰；热缓存并行仍需按旧驱逐/基线语义做可证明的波次调度，不能直接开并行。

## 后续

1. 掉落物活跃位图/空闲链表（需 Java `McItem` 与 native 同步维护，避免 20 玩家 × 4096 全表扫描）与首屏增量同步。
2. 热缓存光照的驱逐感知并行波次，保持旧 delta 包序；或做客户端解码态等价验证替代逐字节帧比对。
3. 统一实体身份/槽位（当前 20 玩家仍占约 42 个 player 槽）与单源布局代码生成。
