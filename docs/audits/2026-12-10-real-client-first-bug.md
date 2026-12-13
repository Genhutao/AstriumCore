# 真实客户端验证 — 首个真 bug 发现记录（P0-02）

> 日期：2026-12-10 16:01
> 环境：真实 Minecraft **1.21.11** 客户端（Mojang 官方 jar，`build/tmp/mcclient/install/`）
> 结论：**真实客户端已成功启动、成功 TCP 连接、协议 774 握手成功、Login Success**，但卡在 **CONFIGURATION → PLAY** 转换。

## 一、搭环境过程（可复现）

1. `build/tmp/mcclient/install_client.py` — 从 Mojang 下载 1.21.11 全量客户端
   - 版本 json、client.jar（31 MB）、107 个库、**4593 个资源对象（434.6 MB）**
   - 结果：4669 文件 / 537 MB / **0 失败**
2. `build/tmp/mcclient/launch_client.py` — 启动（离线账号 `AstriumTester`）
   - **关键修正**：1.21.11 的直连参数是 **`--quickPlayMultiplayer <host>:<port>`**，
     **不是** `--server/--port`（已用 `javap -p -c net.minecraft.client.main.Main` 提取全部选项名验证）
   - Java：`F:\JDK21\jdk-21.0.3+9`
3. `build/tmp/mcclient/run_test.py` — 起服务端（`--store-attach fixtures/world-20261209/region --hold-seconds 70`）+ 拉客户端

## 二、真实客户端实测日志（服务端侧）

```
[net] listening on 0.0.0.0:25665 (protocol=774 version="AstriumCore 0.19")
[net] accept conn=1        ← 客户端 SLP/探测
[net] close conn=1
[net] accept conn=2
[net] handshake protocol=774 address="127.0.0.1" port=25665 next_state=2   ✅ 版本正确
[net] login success name="AstriumTester" uuid=35ae85d8-... client_uuid=yes(774) online=1  ✅
[net] close conn=2
```

## 三、客户端侧失败（精确到包）

```
[16:01:34] [Render thread/INFO]: Connecting to 127.0.0.1, 25665
[16:01:35] [Render thread/ERROR]: Failed to handle packet acj@1a701a60, disconnecting
[16:01:35] [Render thread/WARN]: Client disconnected with reason: Network Protocol Error

v: Registry Loading
	at acj.a(SourceFile:22)
	...
Caused by: java.lang.IllegalStateException: Failed to load registries due to errors
```

**`acj` 身份**（用 Mojang 官方 `client_mappings` 解析，`build/tmp/mcclient/client.txt`）：
```
net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket -> acj:
```

## 四、根因（客户端打印的具体错误）

```
>> Errors in element minecraft:enchantment:
java.lang.IllegalStateException: Unbound tags in registry ResourceKey[minecraft:root / minecraft:enchantment]:
  [minecraft:exclusive_set/armor, minecraft:exclusive_set/boots, minecraft:exclusive_set/bow,
   minecraft:exclusive_set/crossbow, minecraft:exclusive_set/damage,
   minecraft:exclusive_set/mining, minecraft:exclusive_set/riptide]

>> Errors in element minecraft:timeline:
java.lang.IllegalStateException: Unbound tags in registry ResourceKey[minecraft:root / minecraft:timeline]:
  [minecraft:in_end, minecraft:in_nether, minecraft:in_overworld]
```

## 五、**Bug：CONFIGURATION 状态从未发送 `Update Tags(0x0D)`**

`native/src/net/config_state.h:26` 自己就写着：
```
//   UpdateEnabledFeatures 0x0C / UpdateTags 0x0D / SelectKnownPacks 0x0E
```
但 `acceptor.cpp` 实际只发送 4 个 config 包（grep `append_config_` 全部结果）：
```
append_config_feature_flags   (0x0C)
append_config_select_known_packs (0x0E)
append_config_registry_data   (0x07)
append_config_finish          (0x03)   ← 从没发过 0x0D
```

**为什么之前的 Python 测试客户端没发现**：它只按格式解码包，**不校验注册表 tag 绑定的完整性**。
真实客户端在 `Registry Data` 之后会校验每个 entry 引用的 tag 是否已绑定 → 失败 → 在 `FinishConfiguration` 处理时抛 `IllegalStateException`。

## 六、修复数据来源（已验证可用）

客户端 jar 内自带**原版 datapack 的全部 tag**：
```
Python 统计 build/tmp/mcclient/install/versions/1.21.11/1.21.11.jar
  data/minecraft/tags/**/*.json  →  625 个核心 tag 文件
确认存在：
  data/minecraft/tags/enchantment/exclusive_set/armor.json      FOUND
  data/minecraft/tags/timeline/in_overworld.json                FOUND
  data/minecraft/tags/timeline/in_nether.json                   FOUND
  data/minecraft/tags/timeline/in_end.json                      FOUND
```
分布：`blocks` 相关最多、`item` 数百、`biome` 68、`structure` 20、`enchantment` 数十、`timeline` 3、`damage_type` 数十。

## 七、修复方案（待实现）

1. **新增 `append_config_update_tags(WriteBuffer&)`**（`config_state.cpp`）
   - 线缆格式（774，需用 `paper-1.21.11.jar` 反汇编 `ClientboundUpdateTagsPacket` 最终确认）：
     `VarInt 注册表数` → 每个：`Identifier 注册表名` + `VarInt tag 数` →
     每个 tag：`Identifier tag 名` + `VarInt entry 数` + `VarInt[] entry id`
   - 数据源：从客户端 jar / 服务端 jar 提取 625 个 tag JSON → 生成静态表（构建期生成，运行期只读）
2. 在 `Registry Data` 之后、`Finish Configuration` 之前发送
3. **验收必须用真实客户端**（Python 客户端测不出 tag 绑定）

## 八、待办

- [ ] 反汇编确认 `ClientboundUpdateTagsPacket` 精确线缆格式（774）
- [ ] 提取 tag 数据 → 生成 C++ 静态表（注意 entry id 需要映射到我们的注册表 id 空间）
- [ ] 实现 + 接线
- [ ] 真实客户端重测：能否进 PLAY 并看到世界

## 九、验证手段

```bash
# 1. 确保客户端已装
python build/tmp/mcclient/install_client.py
# 2. 起服务端 + 真实客户端（60s）
python build/tmp/mcclient/run_test.py
# 3. 看结果
grep -E "\[net\] (handshake|login|accept|close)" build/tmp/mcclient/server.log
grep -iE "Failed to handle|disconnect|Registry|Unbound" build/tmp/mcclient/client.log
```

---

# 后续：用户实测 bug 已修复（2026-12-10 23:50）

## 用户原始报告
> "部分红石相关的方块放到地上直接变成了stone，手中原本的方块也变成stone，
> 红石粉（红石电路通红石信号无反应），拉杆拉动无反应"

## 定性（3 条，2026-12-10 21:30 首次判定）
| 现象 | 定性 | 处置 |
| --- | --- | --- |
| 手中方块变 stone | **不是 bug** —— 默认背包预设就是 `STONE × 64` | 无需修 |
| **放红石块变 stone** | **真 bug** —— 服务端 creative 但不处理 `Set Creative Mode Slot(0x37)` | **已修** |
| 红石粉/拉杆无反应 | **明确否决** —— 无红石模拟（需完整 tick 状态机+供电图+网络同步） | 明确否决 |

## Bug 完整因果链（协议级复现确认）
```
用户选红石块 → 客户端本地变红石块 → 发 0x37（服务端静默忽略）
→ 服务端背包仍是 STONE x64（夹具）
→ 放块 → placeHeldBlock() 读自己背包 = STONE
→ 放置 state = 1 (stone)              ← 用户看到"变成 stone"
→ 服务端 0x6A 再把 STONE 同步给客户端
→ 客户端手里也变回 stone               ← 用户看到"手中也变了"
```
复现日志证据：`[net] play conn=1 ignore unimplemented packet id=0x37 (7 bytes; log first time only)`

## 修复（`creative-place-fix`）
1. `play_state.{h,cpp}`：0x37 包 ID/解析（`short` 大端 + ItemStack VarInt；组件补丁显式拒绝不猜）
2. `acceptor.cpp`：`handle_play_set_creative_mode_slot`（**仅 gamemode==1 接受**）+ JNI `setCreativeItem`
3. `InventoryBridge.java`：菜单槽→本地槽映射、`itemId→Material/maxStackSize` O(1) 反查、非法输入显式拒绝

## 验证（真机 + 协议级）
| 场景 | 结果 |
| --- | --- |
| 红石块 | `state=11109` → store `old_state=11109` ✅ |
| 钻石块 | `state=5108` ✅ |
| 橡木板 | `state=15` ✅ |
| 生存模式 | `REJECTED (gamemode=0 != 1)` ✅ |
| 非法输入 6 类 | 全部 `REJECTED` + 原因 ✅ |
| **真实客户端** | 手中即 REDSTONE_BLOCK → 真实右键放置 → `new_state=11109` ✅ |

## 铁律第四条：包 ID 三源交叉验证
`paper-1.21.11.jar GameProtocols` javap（第 609 行）+ 既有实测 dump（`ids_result.txt:198`）+ **权威 `reference/mcdata-remote/1.21.11/protocol.json`**（`0x37 -> set_creative_slot`，`slot: i16 + item: UntrustedSlot`）

真实 codec 解码：`slot=36 REDSTONE_BLOCK x64 = [00 24 40 CF 05 00 00]`；`id=1505` → codec **抛 `IllegalArgumentException`**（我方已自行拒绝）

## 遗留（明确）
1. **DataComponent 物品**首版显式拒绝（native 无组件注册表，不猜长度、不伪造）
2. 红石/流体**明确否决**（需完整 tick 调度 + 供电图 + 流体重力 + 网络同步）
