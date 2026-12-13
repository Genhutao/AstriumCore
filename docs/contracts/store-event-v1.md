# store 事件 v1（P8b-2）

> 状态：**冻结** · 2026-12-09 · 范围：**只做 C++ 侧**（store 覆盖层 + `EV_BLOCK2` 发射 + 自检 CLI）；**不改 Java、不动非挂载路径**

---

## 1. 为什么要新事件类型

旧 `EV_BLOCK.a = x | (z<<6) | (y_fake<<12)`，`y` 只有 6 位（位 12..17）。真实世界 `y∈[-64,319]` 需要 9 位。

**位宽重排**（互不重叠，21 位足够）：

```
a = x | (z << 6) | ((y + 64) << 12)
    x: 位 0..5   (6 位, [0,64))
    z: 位 6..11  (6 位, [0,64))
    y64: 位 12..20 (9 位, [0,384))
```

## 2. store 覆盖层（C++ 内部）

| 项 | 规则 |
| --- | --- |
| 容量 | 1024 条 × 16B |
| 记录 | `{u32 x, u32 y, u32 z, u32 state}` |
| 写 | `mc_store_set` 改为**写覆盖层**（不再直接改段） |
| 提交 | `mc_store_commit(store)`：逐条应用到段内 u16，并（若已绑定 bridge）发 `EV_BLOCK2` |
| 前值 | 提交时读段内旧值 → 作为事件 `reserved` |
| 背压 | 覆盖层满 → `mc_store_set` 返回 0 |

> 兼容性：CLI `--store-set` 在打印前调用一次 `mc_store_commit`，因此 `--store-set ... --store-hash` 的**可观察行为与 P8b-1 完全一致**（p8b 门禁不应变化）。

## 3. bridge 绑定与事件

```c
void mc_store_bind_bridge(mc_chunk_store* s, mc_bridge* b);
```

- 绑定后，`commit` 对每条实际应用记录发 `EV_BLOCK2(type=3, a=打包坐标, b=新 state, reserved=旧 state)`
- 未绑定 → 只提交，不发事件

## 4. 自检 CLI

```
mcchajian_host.exe --store-attach <region> --store-area 4 --store-emit
[storeemit] committed=<n> events=<n> sample_a=<a> sample_b=<b> sample_prev=<p>
```

- 依次写入 3 条已知坐标（如 `(1,-64,1)=85`、`(5,-59,5)=10`、`(63,63,63)=7`），提交，打印事件数与前 3 条的 `a/b/reserved`
- **手动核验**（算式已逐条验算）：
  - `(1,-64,1)` → `1 | (1<<6) | (0<<12)` = **65**
  - `(5,-59,5)` → `5 | (5<<6) | (5<<12)` = **20,805**
  - `(63,63,63)` → `63 | (63<<6) | (127<<12)` = **524,287**（= 0x7FFFF）

## 5. 验收（P8b-2）

| # | 判据 |
| --- | --- |
| 1 | `--store-emit` 输出 `committed=3 events=3` |
| 2 | `sample_a` 三个打包值 = **65、20,805、524,287** |
| 3 | `sample_b` = 写入的 state；`sample_prev` = 写入前旧值（`(5,-59,5)` 前值为 0） |
| 4 | 覆盖层满 → `set` 返回 0（1024 条写满后第 1025 条） |
| 5 | 未绑定 bridge 时提交成功但 `events=0` |
| 6 | **p8b 门禁（6/6）与全量 CI 不回退** |

## 6. 不做

- 不改 Java 解码（`EV_BLOCK2` 暂不被 Java 消费；过渡期双事件并存）
- 不改非挂载路径（`WorldView`/旧 `EV_BLOCK` 完全不动）
- 不写回 `.mca`