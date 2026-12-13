# store 视图 v2：段指针表（第 8 轮，A-3 整改）

> 状态：**冻结** · 2026-12-09 · 替换 v1 的 3.0 MiB 镜像副本

---

## 1. 为什么要改（审计 A-3，连续 7 轮未动）

v1 把 store 全部内容摊平成**独立副本**（16 区块 = 3.0 MiB；上限 4096 区块 = **768 MiB**），
且 `McBlock.setType` 同一次写要落两处（JNI storeSet + 镜像 setState）。

## 2. v2 形态：指针表直指 store 段（零副本）

```
+0    u64 magic   = 0x4D43535456495054  ("MCSTVIPT")
+8    u64 abi     = 2
+16   u64 chunks_x
+24   u64 chunks_z
+32   u64 chunk_table_off = 128
+40   u64 sections_off
+48   u64 bytes            = chunks*24*8（指针区大小）
+56   u64 origin       = (u32 cx0) | ((u64)(u32)cz0 << 32)   ← chunk 原点，供 O(1) 单槽刷新
+64..127  保留
+128  chunk table：chunks × 8B（u32 cx, u32 cz）
+...   sections：chunks × 24 × u64 段指针（0 = 该段未分配 = air）
```

- **指针指向 store 内部 8 KB 段**（`mc_store_section_ptr`），不再复制数据
- 常驻开销：16 区块 = **3,072 B**（v1 为 3,145,728 B）；4096 区块 = 768 KiB（v1 为 768 MiB）
- 段内布局与 store 一致：`local=(ly*16+lz)*16+lx`

## 3. 写路径改为同步提交

`mc_jni_storeSet`：`mc_store_set(...)` 后**立即** `mc_store_commit(...)`。

| 收益 | 说明 |
| --- | --- |
| 同 tick 读己之写 | 提交后段内存已更新，Java 直接读到 |
| 解掉 1024 条/tick 上限 | 覆盖层不再跨 tick 累积 |
| 事件 prev 正确 | commit 内先读旧值再写，故 `reserved` 仍是真实前值 |

> **v1.2（第 10 轮）**：`McBlock.setType` 不再做"冗余二次写"（opt-3）。
> **v1.3（第 16 轮）**：`StoreView.setState` **重新成为写主路径**，但语义已变 ——
> 它不再是"写镜像"，而是**直接写 C++ 权威段内存 + 通知环**（0 JNI，见 `cmd-ring-v1.md`）。
> `McBlock.setType` 与 `DemoPlugin.writeBlock` 都走它；仅 `ptr==0`/环满/未挂载时回退 `storeSet`。

### 3.1 指针表必须随段分配刷新（v1.1 修订）

指针表是 build 时快照。`storeSet` + commit **按需分配新段**后（如写入 fixture 未分配的 section），
槽位仍为 0 → Java 读到 air，语义断裂。

因此提交路径必须**就地刷新指针表**：

```c
void mc_store_view_set_current_ptr(void* base);              // 宿主在 build 成功后登记
void mc_store_view_refresh_ptrs(struct mc_chunk_store* s);   // 原地重写 chunks*24 槽位
```

- 刷新点下沉到 **`mc_store_commit` 的逐条循环**：每条应用后只刷它涉及的 1 个槽位
- **O(1) 实现**：头 `+56 origin` 存 chunk 原点，`refresh_slot` 直接算 `idx`，不扫 chunk table
  （第 9 轮曾是"单槽但双重扫表"，实测 64 区块末槽 +130 ns；第 10 轮改为真 O(1)，
  审计实测 16/64/225 区块的首槽 vs 末槽 **86.5 vs 88.7 ns，无随规模增长**）
- 全表刷新 `mc_store_view_refresh_ptrs` 保留但已无调用方（死代码，可后续删）

## 4. 判据

| # | 判据 |
| --- | --- |
| 1 | `[store-attach] bytes=` ≤ **4 KiB**（16 区块指针区 3,072 B） |
| 2 | `[storeview] attached=1 chunks=16` + `abi=2` |
| 3 | `[storeview] sample` 三点仍为 BEDROCK/DIRT/AIR |
| 4 | `[storeview] crosscheck diffs=0`（262,144 格；**仅在 build 后、任何写入前有效**） |
| 5 | `[storeview] write ... ok=1`（同 tick 读己之写） |
| 6 | 两套运行既有行逐字不变 |
| 7 | 23 道门禁全绿 |

## 5. 不做（本轮）

- 不动事件协议、不动 64³ 自检世界
- 不做 store 写回 `.mca`（持久化）
- 不删 `mc_store_view_build`（v1 保留一轮，便于回退）

---

## 6. 已知语义差异（v1.1）

`--store-emit` 场景下 `crosscheck diffs=1` 属**预期**：0 拷贝视图会看到 build 之后写入的 seed 值，
而 64³ 世界那份快照没有对应更新。crosscheck 的语义因此被限定为"build 后、任何写入前的一致性证明"，
不再用于写入后的持续校验。

---

## 7. 相关 API 登记（v1.2）

```c
// A-7：取消回滚的静默写（写段 + 只刷该槽、**不发事件**）
int mc_store_apply_silent(mc_chunk_store* s, int x, int y, int z, uint32_t state);

// JNI 侧
jint mc_jni_storeApplySilent(JNIEnv*, jclass, jint x, jint y, jint z, jint state);
// Java: NativeBridge.storeApplySilent(int,int,int,int) -> int
```

用途：`BlockBreakEvent` 被取消后，把段值回滚到 `reserved`（前一 tick 的值）。
**必须**经此 API 而非 Java 直写——否则会绕过 C++ 权威、且非幂等（审计 A-7）。
