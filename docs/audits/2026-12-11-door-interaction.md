# 门交互回归（Minecraft 1.21.11）

隔离副本使用用户测试世界里的橡木门。原始存档在 `(69,-58,74)` 为下半扇，`(69,-57,74)` 为上半扇。服务端日志记录了用户点击下半扇。初始日志显示 OpenGL API 高严重性错误，未提供足以定位进程退出的原生堆栈。

## 代码与数据依据

- [mc_store_apply_silent](../../native/src/bridge/store.cpp#L825) 返回 `1` 表示写入成功。旧开门分支用 `== 0` 识别另一半写入成功，漏掉正确的方块更新、邻居通知和脏区块登记。
- [DoorBlock.updateShape](../../build/tmp/decompiled/net/minecraft/world/level/block/DoorBlock.java#L90) 从发生变化的一半复制状态属性并保留另一半的 `HALF`。修复根据被点击状态推导另一半的目标状态。
- 旧路径在发送方块增量后，还把开门登记为光照变更，其[光照同步](../../native/src/net/play_state.cpp#L5166)复用整区块包 `0x2C`。当前 C++ [光照属性表](../../native/src/world/light.cpp#L119) 按方块类型取遮光和发光值，开合时这两项保持相同。修复保留[邻居通知](../../native/src/net/play_state.cpp#L5034)，门只发送方块增量。
- 实际改变遮光或发光的操作仍走既有光照同步路径。1.21.11 协议另有独立的 [`Update Light`（`0x2F`）](../../reference/mcdata-remote/1.21.11/protocol.json#L9978)，其[原版编码](../../build/tmp/decompiled/net/minecraft/network/protocol/game/ClientboundLightUpdatePacket.java#L32)发送区块坐标和光照数据。

## 实测

使用同一 Minecraft 1.21.11 客户端，通过原版 `MultiPlayerGameMode.useItemOn` 执行四次交互。脚本仅指定位置和调用时间。每个服务端保留完整会话抓包。旧版用修复前留存的 Debug 二进制，修复版用本轮 Release 二进制。以下对比只比较协议内容和包数。

| 服务端 | 成功交互 | 每次增量更新包含的门半扇 | 门所在区块整包重发 | 客户端进程 |
|---|---:|---:|---:|---|
| [AstriumCore 旧版](../../build/tmp/door-regression/before/official/door-events.json) | 4/4 | 1 | 4 | 在线 |
| [AstriumCore 修复版](../../build/tmp/door-regression/after/official/door-events.json) | 4/4 | 2 | 0 | 在线 |
| [Paper](../../build/tmp/door-regression/paper/official/door-events.json) | 4/4 | 2 | 0 | 在线 |

Paper 测试开始时门处于打开状态，AstriumCore 两次测试开始时门处于关闭状态。三组数据均按每次开关后的方块状态来核对。原版客户端在旧版和修复版均未重现用户报告的崩溃，仍需在用户原来的运行环境复测。

旧版每次重发的未压缩包体为 59,353 字节，压缩后的 TCP 应用层帧为 1,361 字节。四次交互合计移除 237,412 字节未压缩包体对应的 5,444 字节帧，同时每次增量补上四字节的另一半状态记录。这些数字衡量门的网络开销。

复验入口为 [verify_door.py](../../build/tmp/door-regression/verify_door.py)。真实客户端原始会话分别存于[旧版捕获](../../build/tmp/door-regression/before/official/capture/conn01/capture.jsonl)、[修复版捕获](../../build/tmp/door-regression/after/official/capture/conn01/capture.jsonl)和 [Paper 捕获](../../build/tmp/door-regression/paper/official/capture/conn01/capture.jsonl)，同目录保存 `wire.bin`。

Java 构建完成。Release 的 `host_smoke` 最初因 CTest 从 staging 启动而找不到相对路径的运行时程序集。指定[测试工作目录](../../native/CMakeLists.txt#L202)后复测 1/1 通过。[Release 构建日志](../../build/tmp/door-regression/native-final.log#L12)
