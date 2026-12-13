# 64³ 退役 v1（P8b-5/6）

> 状态：**冻结** · 2026-12-09 · 目标：**attach 模式不再使用 64³**；64³ 降级为"非挂载自检世界"
> 结论前置：**这轮不迁移 g3a/p5a/p6b 基线** —— 它们跑的是非挂载路径，64³ 仍在，逐字不变

---

## 1. 退役的准确含义

| 模式 | 世界 | 说明 |
| --- | --- | --- |
| **挂载（attach）** | store（真实存档） | 读写、事件、校验**全部**走 store；`WorldView` 不可用 |
| **非挂载** | 64³ | **保持不变**，作为确定性自检世界（g3a/p5a 等继续用它） |

> 这是刻意选择：把 64³ 删除会让 8 道非挂载门禁同时失去立足点，收益为零。退役 = **职责上的退役**，不是代码删除。

## 2. 本轮的实现增量（仅 Java）

1. **`DemoPlugin` 的校验读**（tick2 的 tickcommit、tick3 的 revert）改为：
   - `StoreView.isAttached()` → `StoreView.getState(x, y, z)`（真实坐标）
   - 否则 → `WorldView.rawState(...)`（保持原样）
2. **`DemoPlugin` 的回写**已由 P8b-4a 的 `writeBlock` 覆盖（挂载走 storeSet）
3. **`WorldView` 在挂载模式下的调用一律短路**（防御）：任何残留调用不得影响世界，只能返回 0
4. **attach 运行新增失真检测**：`[world] attach-state=store`（表明校验读源）

## 3. 期望输出变化（仅 attach 运行）

| 行 | 改前（attach） | 改后（attach） |
| --- | --- | --- |
| `[world] tickcommit ...` | `raw=0 expect=12345 ok=0` | **`raw=12345 expect=12345 ok=1`**（校验读走 store） |
| `[demo] revert ...` | 走 WorldView（可能不符） | **真实 state 对比** |
| `[world] attach-state=` | 无 | **`store`** |
| 非挂载所有行 | — | **逐字不变** |

## 4. 验收（P8b-5/6）

| # | 判据 |
| --- | --- |
| 1 | attach 运行：`[world] tickcommit ... ok=1` 且 `[world] attach-state=store` |
| 2 | attach 运行：`[demo] revert ... ok=1` |
| 3 | 非挂载运行：所有既有行**逐字不变**（含 `[world] tickcommit ... ok=1`、`[demo] revert ... prev=20802 ok=1`） |
| 4 | `[events2]`/`[bukkit.json]` 计数不变（P8b-4a 基线） |
| 5 | 回归：全部 23 道门禁绿（p8a/p8b3 若基线随"校验读切 store"变化，需同步更新并记录） |

## 5. 不做

- 不删 64³ 代码、不改 `world_init`、不动非挂载路径
- 不迁移 g3a/p5a/p6b 基线（见 §1）
- 不做写回 `.mca`（持久化仍缺）