# 里程碑：真实 Minecraft 客户端进服 + 玩家互相可见（2026-12-10 17:10）

> **这是 AstriumCore 从"协议自洽"跨到"真实客户端认可"的分界线。**

## 一、环境（可复现）

| 项 | 值 |
| --- | --- |
| 客户端 | Mojang 官方 **1.21.11** 完整安装（4669 文件 / 537 MB / 0 失败）|
| 安装脚本 | `build/tmp/mcclient/install_client.py`（Mojang piston-meta + 4593 资源对象并行下载）|
| 启动脚本 | `build/tmp/mcclient/launch_client.py`（单客户端）/ `multi_client.py`（多客户端）|
| Java | `F:\JDK21\jdk-21.0.3+9` |
| **关键修正** | 1.21.11 直连参数是 **`--quickPlayMultiplayer <host>:<port>`**，不是 `--server/--port` |
| 服务端 | `mcchajian_host.exe 40 --fast --store-attach fixtures/world-20261209/region --store-area 2 --hold-seconds N --net-port P` |

## 二、单客户端：进服并渲染世界

```
客户端错误计数：
  Failed to handle packet    0
  Network Protocol Error     0
  Unbound tags               0
  Missing tag                0
  DecoderException           0

渲染证据：
  Resizing Chunk Sections UBO, capacity limit of 2 reached during a single frame.
  New capacity will be 4.                    ← 客户端在渲染区块

服务端：
  config: client Select Known Packs: core=yes
    -> Registry Data(23 注册表/371 entries)
     + Update Tags(0xD)(14 注册表/602 tags/7264 entry ids/29653 bytes/0 跳过)
     + Finish Configuration
  config: client Finish Configuration ack -> PLAY
  play conn=2 Join Game(0x30) ... player visible（Add Entity）
  play conn=2 Move Player(0x1D/0x1E/0x20) accepted ×40
  play conn=2 Chunk Batch Received(0xA)
  play conn=2 KeepAlive 往返 ×5 全 rtt=0ms
```

## 三、双客户端：玩家互相可见

```
[net] play conn=2 player visible: name="Alice" entity_id=2
      Player Info Update(0x44) + Add Entity(0x1) -> 0 existing player(s); learned 0
      [Add Entity frames=0, send_self=ok, encoded=1]
[net] play conn=3 player visible: name="Bob" entity_id=3
      Player Info Update(0x44) + Add Entity(0x1) -> 1 existing player(s); learned 1
      [Add Entity frames=2, send_self=ok, encoded=2]

两个客户端：Failed to handle packet = 0 / Network Protocol Error = 0 / DecoderException = 0
两个客户端：Resizing Chunk Sections UBO （都在渲染）
```

`learned 1 existing player(s)` = Bob 收到了 Alice 的 Add Entity；`frames=2` = 双向各一个。

## 四、真实客户端挖出的 3 个 bug（自洽验证的盲区）

| # | Bug | 影响 | 为什么 Python 客户端测不出 |
| --- | --- | --- | --- |
| 1 | **从未发送 `Update Tags(0x0D)`** | 客户端校验注册表 tag 绑定失败 → `Unbound tags in minecraft:enchantment/timeline` → CONFIG 阶段断开 | 自研测试客户端不校验 tag 完整性 |
| 2 | **`Synchronize Player Position` 774 格式变了** | 多了 `deltaMovement(f64×3)`，`relatives` 从 u8+VarInt+u8 变成 **i32 位掩码**，去掉 dismount → `DecoderException` | 测试客户端照旧格式写解码器 |
| 3 | **`PalettedContainer` 从 `writeLongArray` 改成 `writeFixedSizeLongArray`** | 无 VarInt 长度前缀，每段多写 2 字节 → 段间错位 → `readerIndex(192)+length(8) exceeds writerIndex(192)` | 同上 |

**教训**：`docs/` 里的"自洽验证 ≠ 正确验证"再次得到印证。**真实客户端是唯一权威。**

## 五、修复后的性能

| 项 | 数值 | 理论下限 | 差距 |
| --- | --- | --- | --- |
| Update Tags 编码 | **0.78 µs**（/O2 预序列化整帧，一次 memcpy）| 0.82 µs | **≈1.0×（到底了）** |
| Add Entity 编码 | **16.97–22.71 ns** | 纯 50B memcpy 1.36–1.53 ns；手工装配 8.42–11.48 ns | +7–12 ns（3× `play_pack_degrees` 逐字节对齐 Java ≈ +4–6 ns）|
| 区块编码 | **6.05 µs/区块** | ~10 µs（审计估计） | **已低于地板 36–44×** |

## 六、遗留（明确否决）

1. **皮肤**：离线模式无 `textures` 属性 → 默认皮肤。协议正确行为，已文档化。
2. **Set Entity Data(0x61)**：可见性不需要，明确否决。
3. **deltaMovement 恒 0**：不伪造。
4. **距离裁剪 / 独立头部朝向**：与既有全量广播同口径，明确否决。

## 七、复现命令

```bash
# 单客户端
python build/tmp/mcclient/run_test.py

# 双客户端（互见）
python build/tmp/mcclient/multi_client.py 75

# 看结果
grep -cE "Failed to handle|Network Protocol|DecoderException" build/tmp/mcclient/client_*.log
grep -E "player visible|learned|frames=" build/tmp/mcclient/server_multi.log
```
