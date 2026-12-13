# Bukkit 事件子集 v2（P6a 增量）

> 状态：**冻结** · 2026-12-09 · 在 v1 之上增量，**不改 C++ 事件协议**（不新增事件类型）

---

## 1. 增量内容

| 项 | 变化 |
| --- | --- |
| `org.bukkit.event.player.PlayerJoinEvent` | 新增手写类：`extends Event`，`Player getPlayer()` |
| `org.bukkit.block.Block` 实现 | 从**动态代理**改为**真实类** `com.mcchajian.rt.bukkit.McBlock` |
| `org.bukkit.Server` 实现 | 从动态代理改为**真实类** `com.mcchajian.rt.bukkit.McServer` |
| `Player` 句柄 | 仍用动态代理（`org.bukkit.entity.Player` 是生成的大接口），提供 `getName/getUniqueId/getWorld/getLocation/isOnline` |
| PlayerJoinEvent 来源 | **Java 侧合成**：首个 tick 用 `Player` 代理触发一次（C++ 尚无玩家源） |

> 为什么合成而不新增 `EV_JOIN`：C++ 事件协议已冻结在 `events-v1/v2`，5 道既有门禁（p4b/p5a/p5b 等）锚定了 `consumed=44`。新增事件类型会让这些基线全部失效，收益不足以抵消破坏。

## 2. 输出格式变更（唯一一处）

```
[bukkit] listeners=2 dispatched=5 cancelled=1 exceptions=0
[demo] join player=McPlayer event=PlayerJoinEvent
[hold] getType ns_per_op=<x.xx> ops=1000000
```

- `dispatched` 由 4 → **5**（4 条 BlockBreakEvent + 1 条 PlayerJoinEvent）
- `listeners` 由 1 → **2**（DemoPlugin 两个 @EventHandler 方法）
- `[events]`、`[demo] revert`、`[world] tickcommit` 行**完全不变**

## 3. 验收（P6a）

| # | 判据 |
| --- | --- |
| 1 | `[bukkit] listeners=2 dispatched=5 cancelled=1 exceptions=0` |
| 2 | `[demo] join player=... event=PlayerJoinEvent` |
| 3 | `[hold] getType ns_per_op` ≤ 50（真实类 vs 代理：代理实测约 20–40 ns/次；真实类应 ≤ 10） |
| 4 | `[events]`、`[demo] revert`、`G1-OK` 不变 |
| 5 | 两次运行一致 |
| 6 | 回归：g1/g3a/p3a/p3b/p3c/p4a/p4b/p5a 全绿 |

## 4. 生成器白名单

新增 `org.bukkit.event.player.PlayerJoinEvent`（手写），白名单 12 → **13** 项。