# 方法论纠正：`srcdiff` 的 C 类统计是 **native-only 视角**

## 问题
`build/tmp/srcdiff/c-class.md` 报 **94 种 clientbound 包"0 发送点"**。
但其中很多**实际在发送** —— 因为它们的编码通道在 **Java 侧**：

```
Java: McPlayer/McScoreboard/McBossBar → *Wire 编码器 → NativeBridge.sendPlayPacket
native: 只做 packet_append 加帧
```

`srcdiff-send` 的扫描范围是 `native/src/net/**` 的 `kPlayClientbound*` 常量 + `append_play_*` 调用点，
**没有扫 Java 侧的 `*Wire` 编码器 → `NativeBridge.sendPlayPacket` 链路**。

## 已验证的误判（`fix-ui-packets` 逐包核实）
| 包 | c-class 判定 | 真实 |
| --- | --- | --- |
| `0x09 boss_bar` | C（0 发送点）| **已实现**（`BossBridge` → 0x09）|
| `0x55 action_bar` | C | **已实现**（`MessageBridge` → 0x55）|
| `0x6E/0x70/0x71 title` | C | **已实现**（`MessageBridge` → 0x70/0x6E/0x71）|
| `0x60/0x68/0x6B/0x6C 计分板` | C | **已实现**（`ScoreboardWire` → 四包）|

## 结论
**94 这个数字不可信**。真实覆盖率需要用**双视角**统计：
1. native 侧 `kPlayClientbound*` + `append_play_*`
2. **Java 侧 `*Wire` 编码器 + `NativeBridge.sendPlayPacket` 调用点**

## 正确做法（下次审计）
```bash
# 必须同时扫两个方向
grep -rn "kPlayClientbound\|append_play_" native/src/net/ | grep -v "\.h:"
grep -rn "sendPlayPacket\|NativeBridge.sendPlayPacket" java/rt/src/ | head -30
# 以及每个 *Wire 类里的 packet id 常量
grep -rn "0x09\|0x55\|0x60\|0x68\|0x6B\|0x6C\|0x6E\|0x70\|0x71" java/rt/src/com/mcchajian/rt/**/*Wire.java
```

## 教训
**"审计自己的覆盖面也会写错"** —— 与"验收判据本身也会写错"同类。
`srcdiff-send` 的 A 类=0 结论（43 个已实现包字节正确）仍然成立，
但 **C 类的"94"是下限不是上限**：真实未实现数 < 94。

## 已确认真实的未实现（`fix-ui-packets` 核实）
| 包 | 状态 |
| --- | --- |
| `0x32 merchant_offers` | UOE（缺交易子系统）|
| `0x13 craft_progress_bar` | UOE（缺 GUI/容器界面子系统）|
| `0x24 explosion` | UOE（缺爆炸子系统）|
| `0x11 close_window` / `0x21 disguised_chat` | 死常量（定义但 0 调用）|
