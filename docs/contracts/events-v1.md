# 事件协议 v1（P4b）

> 状态：**冻结** · 2026-12-09 · **不改 Bridge ABI v1**：仅使用 `mc_bridge_header.reserved[1]`（偏移 104）存放 `events_consumed`。

---

## 1. 事件记录（复用既有 32B 环）

```
struct mc_event { uint64 type; uint64 a; uint64 b; uint64 reserved; }
```

| type | 名称 | a | b |
| --- | --- | --- | --- |
| 1 | `EV_TICK` | tick 序号 | **世界哈希低 64 位**（无世界时为 0） |
| 2 | `EV_BLOCK` | 方块 index（`x\|(z<<6)\|(y<<12)`） | 新 stateId |

- `EV_TICK`：宿主每次 `mc_bridge_begin_tick` 后推入
- `EV_BLOCK`：`mc_bridge_begin_tick` 内**每应用一条覆盖层记录**推入一条
- 环形容量 1024；满则丢弃并累加丢包计数（写入 header 的 `reserved[2]`，偏移 112）

## 2. 消费协议（Java 侧）

| 字段 | 偏移 | 写方 | 语义 |
| --- | --- | --- | --- |
| `events_pushed` | 24 | C++ | release 发布 |
| `events_consumed` | **104（reserved[1]）** | Java | release 发布 |
| `events_dropped` | **112（reserved[2]）** | C++ | 丢弃总数 |

Java 每 tick 读 `[consumed, pushed)` 区间的记录（`index & (cap-1)`），处理后 `events_consumed = pushed`。

## 3. Java 输出（Bootstrap 每 tick 消费）

tick 结束时（最后一 tick）打印：

```
[events] tick=<n> block=<m> consumed=<n+m> dropped=<d>
```

## 4. 验收（P4b-1）

| # | 判据 |
| --- | --- |
| 1 | 40 tick 运行：`tick=40`（每 tick 一条 EV_TICK） |
| 2 | DemoPlugin 在 tick 0/10/20/30 写入共 4 个方块 → `block=4` |
| 3 | `consumed = tick + block` |
| 4 | `dropped = 0` |
| 5 | `EV_TICK.b` 在装载世界时非 0（世界哈希已注入） |
| 6 | G1 仍 9/9（不影响既有断言） |

> 说明：`EV_TICK.b` 只在宿主装载了 64³ 世界时非 0；P4b 的 G1 流程不装载世界，故断言 5 用 `--load-world` 分支单独验证。