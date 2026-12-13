# 事件双解码 v1（P8b-3）

> 状态：**冻结** · 2026-12-09 · 范围：**仅 Java**；不改 demo、不动非挂载路径、不退役 64³

---

## 1. 解码规则

| type | 含义 | 解码 |
| --- | --- | --- |
| **2** | 旧 `EV_BLOCK`（64³ 假世界） | `x=a&63`、`z=(a>>6)&63`、`y=(a>>12)&63`（保持原样） |
| **3** | 新 `EV_BLOCK2`（真实世界） | `x=a&63`、`z=(a>>6)&63`、`y64=(a>>12)&511`、`y=y64-64` |

两者并存：过渡期内旧路径完全不变，新路径额外产出。

## 2. 行为

- `type=3` → 构造 `BlockBreakEvent`，其 `Block` 为**真实坐标**的 `McBlock`（挂载时读 store，未挂载时读 64³）
- 取消语义与 `type=2` 一致：`isCancelled()` → `setState(..., prevState)`（`prevState` 取 `reserved`）
- **不发新的计数**：`[bukkit.json]` 的 `dispatched` 会把 type=3 计入（因为同样是一次派发）

## 3. 新输出行（只新增）

```
[events2] bl2=<n> consumed=<c> sample=<x1,y1,z1>[;<x2,y2,z2>...]
```

- 实测口径（v1.1 修订）：5-tick emit 运行 → `[events] tick=5 block=3 consumed=8 cancelled=1`、`[events2] bl2=3 consumed=11`、`[bukkit.json] dispatched=8`
- `bl2` = 本次运行消费到的 `EV_BLOCK2` 条数
- `consumed` = 消费总条数（含两种 type）
- `sample` = 最多 3 个 **解码后**坐标（真实世界），用 `;` 分隔
- **不挂载运行**：`bl2=0`、`sample=`（空）

## 4. 验收（P8b-3）

| # | 判据 |
| --- | --- |
| 1 | 挂载 + `--store-emit 5`：`[events2] bl2=3`，`sample=(1,-64,1);(5,-59,5);(63,63,63)` |
| 2 | 非挂载 `40 --fast`：`[events2] bl2=0`，`sample=` 为空 |
| 3 | 旧 `type=2` 路径不变：`[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1`（非挂载） |
| 4 | **同 tick 数对比**：挂载 emit 运行（5 tick）的 `dispatched = 5 + 3 = 8`；40 tick 挂载运行（`--store-emit --fast 40`）为 `11 + 3 = 14`（P8a 的 `setType` 额外派发 1 次，属既有冻结行为） |
| 5 | 既有全部行不变（非挂载） |
| 6 | 回归：g1/g3a/p5a/p5b/p6a–p6d/p7c/p8a/p8b/p8b2 全绿 |

> 判据 2 的"空 sample"必须显式断言，否则挂载/非挂载的区分会退化成"只要不报错就算过"。