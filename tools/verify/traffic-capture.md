# 原始协议帧抓包与参考端点记录

`build/tmp/traffic-harness/mcproxy.py` 仍使用本地透明代理。代理入口和上游地址都经过环回地址校验，只接受 `127.0.0.0/8`、`::1` 和 `localhost`。非环回监听会在启动前退出 2。

## 抓包文件

每个连接目录同时包含以下文件。

- `capture.jsonl` 保留现有诊断比对器读取的字段级解码记录。`wire_off` 和 `wire_len` 继续指向解帧后的 `wire.bin`。
- `raw-frames.bin` 按记录顺序连续保存每个完整 TCP 协议帧，包括外层 Packet Length VarInt、压缩状态下的 Data Length VarInt 和原始压缩体。每条 JSON 记录写入 `raw_frame_off`、`raw_frame_len`、`raw_frame_sha256`。
- `meta.json` 增加 `raw_frame_format=minecraft-frame-v1`、`raw_frame_file`、`raw_frame_bytes` 和 `raw_frame_count`。`packets.total_bytes` 是原始 TCP 帧字节总数，旧的 `wire_bytes` 仍是解帧包体总数。

原始帧写入发生在字段解码之前，字段解码失败时也保留完整原帧。收到截断的 TCP 协议帧时，代理在连接元数据中记录错误，校验器据此返回失败。应等连接结束并写出 `meta.json` 后再校验。

## 校验

```sh
python -B tools/verify/check-traffic-capture.py
python -B tools/verify/traffic_capture.py <round>/<target>/capture/conn01
```

校验器逐行检查序号、原始帧偏移/长度/SHA-256、外层 Packet Length、压缩 Data Length、zlib 结束状态、解帧包体偏移/长度、方向计数、解码失败计数和 `meta.json` 总数。任何原始帧篡改、截断、尾部未索引字节、JSON 记录缺字段或 `wire.bin` 不一致都会失败。

## 本地 1.21.11 参考端点

在本地测试服、流量运行目录、参考 API 与下载缓存中均未找到独立的 CraftBukkit 或 Spigot 1.21.11 服务端 JAR。以下三个服务端文件的 SHA-256 均为 `3a73f0cc4020a5eb45629a67629b14263331c68de45552f8505df8060fa8ed43`。

- `_testserver/versions/1.21.11/paper-1.21.11.jar`
- `build/tmp/traffic-harness/run/paper/versions/1.21.11/paper-1.21.11.jar`
- `build/tmp/traffic-harness/run/bukkit/versions/1.21.11/paper-1.21.11.jar`

清单标识为 `Implementation-Title: Paper`、`Implementation-Version: 1.21.11-132-c5eb079`。`reference/api/paper-api-1.21.11-R0.1-20260511.115010-91.jar` 只是 Paper API，不是独立服务端。现有 `bukkit` 目录因此只能标作 Paper 的 Bukkit API 参照，不能在严格验收中宣称独立 Bukkit 端。
