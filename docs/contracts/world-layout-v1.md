# 世界内存布局 v1（P2 骨架）

> 状态：**冻结** · 2026-12-09 · 索引号 v1
> 归属：位于桥区内部（`bridge base + world_offset`），**不改变 Bridge ABI v1**——
> 只使用 `mc_bridge_header.reserved[0]`（偏移 96）存放 `world_offset`（0 表示无世界）。

---

## 1. 定位

```
bridge base
 ├─ 0        : mc_bridge_header（128 B，ABI v1）
 │   └─ 96   : reserved[0] = world_offset（本契约新增语义；0 = 无世界）
 ├─ 128      : 命令环
 ├─ ...      : 事件环
 └─ world_offset : 世界块（见下）
```

`world_base = bridge_base + *(uint64*)(bridge_base + 96)`

## 2. 世界块布局（world_base 起，64 字节对齐）

| 偏移 | 类型 | 字段 | 说明 |
| --- | --- | --- | --- |
| 0 | u64 | `magic` | `0x4D43574C445F3031`（"MCWLD_01"） |
| 8 | u64 | `abi` | 1 |
| 16 | u64 | `bits` | 每轴位宽（本版固定 6 → 64×64×64） |
| 24 | u64 | `blocks_off` | 方块数组相对 world_base 的偏移（=128） |
| 32 | u64 | `overlay_off` | 覆盖层相对偏移（=128 + 64³×4） |
| 40 | u64 | `overlay_cap` | 覆盖层容量（4096，2 的幂） |
| 48 | u64 | `overlay_pushed` | Java 写（release 发布） |
| 56 | u64 | `overlay_committed` | C++ 写（release 发布） |
| 64 | u64 | `reserved0` | —— |
| 72 | u64 | `reserved1` | —— |
| 80–127 | — | 保留 | —— |
| 128 | u32×N | `blocks` | 状态数组，N = 64³ = 262144 |
| 128+N×4 | — | `overlay` | 覆盖层记录数组 |

### 2.1 方块索引（A 类原语，纯位运算）

```
index = x | (z << 6) | (y << 12)      // x,z,y ∈ [0,64)
addr  = blocks_off + index * 4
```

越界（任一坐标 ∉ [0,64)）**必须**由调用方判空：返回 `0`（AIR）且不得写内存。

### 2.2 覆盖层记录（B 类原语）

16 字节定长：

| 偏移 | 类型 | 含义 |
| --- | --- | --- |
| 0 | u32 | x |
| 4 | u32 | y |
| 8 | u32 | z |
| 12 | u32 | state |

写入协议（Java → C++）：

1. `seq = overlay_pushed`（本线程 relaxed 读）
2. 若 `seq - overlay_committed >= overlay_cap` → 返回 -1（背压，不覆盖）
3. 写记录到 `overlay_off + (seq & (cap-1)) * 16`
4. `putLongVolatile(overlay_pushed, seq + 1)`（release）

提交协议（C++，**在每个 tick 开始时**执行）：

1. `pushed = load_acquire(overlay_pushed)`、`committed = overlay_committed`
2. 对 `[committed, pushed)` 的每条记录：`blocks[index] = state`（先应用，保证下一 tick 读到新值）
3. `store_release(overlay_committed, pushed)`

> 选择"下一 tick 开始提交"而不是"tick 末提交"，是为了**不改动 Bridge ABI v1 的任何函数签名**：提交挂在已有的 `mc_bridge_begin_tick` 里。

### 2.3 读己之写（语义要求）

Java 侧 `getState` 必须先查覆盖层（`[committed, pushed)` 区间、按 seq 倒序取最新匹配），再查 blocks。
这样在**同一 tick 内** `setState` 后立刻 `getState` 能读到自己写的新值，与 Bukkit 语义一致。

覆盖层查询的代价必须控制在常数级：只扫描**未提交**的记录（通常 < 100 条）。

## 3. 内存规模

| 块 | 字节 |
| --- | --- |
| 世界头 | 128 |
| blocks（64³ × 4） | 1,048,576 |
| overlay（4096 × 16） | 65,536 |
| **合计** | **1,114,240** |

桥区总大小从 65,664 B 增至约 **1.18 MB**（可接受；P3 起改为按区块动态分配）。

## 4. 验收（G3a，P2 骨架门禁）

| # | 判据 | 手段 |
| --- | --- | --- |
| 1 | 世界块存在且 magic/abi 正确 | 宿主打印 `[host] world abi=1 size=64` |
| 2 | A 类读正确 | Java 遍历 64³ 全量，与生成模式逐格比对，0 差异 |
| 3 | A 类零 JNI 且够快 | 1,000,000 次读，≥ 20 M ops/s，全程 0 次 JNI |
| 4 | B 类写 + 读己之写 | setState 后同 tick getState 立即可见 |
| 5 | tick 边界提交 | 下一 tick 后 blocks 数组值与覆盖层一致 |
| 6 | 背压 | 覆盖层写满返回 -1，不覆盖已有记录 |
| 7 | 越界安全 | 越界读返回 0，越界写被拒绝，进程不崩 |

任一项失败 → G3a 不通过。