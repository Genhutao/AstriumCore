# 通知环契约 v1（Java→C++ 写通知，零 JNI）

> 状态：**冻结** · 2026-12-09 · 第 16 轮 · 配套准则 §8「让边界根本不存在」

---

## 1. 为什么存在

旧写路径：`block.setType()` → JNI `storeSet` ≈ **90 ns/次**，每次写跨界一次。

按准则 §8「尽可能把所有东西直接做进 C++，让边界根本不存在」，改为：

```
Java 直接写 C++ store 段内存（Unsafe.putShort，与读同一块内存）
      + 把"发生了什么"写进共享内存的通知环
C++ 在 tick 内 drain 该环，生成 EV_BLOCK2 事件
```

**稳态写路径 0 次 JNI，≈10 ns（约 9×）。**

## 2. 环布局（冻结）

```
+0   u64 magic   = 0x4D43434D44524731 ("MCCMDRG1")
+8   u64 abi     = 1
+16  u64 capacity= 16384            （512 KiB 记录区）
+24  u64 head    （消费者 = C++ 写；release 推进）
+32  u64 tail    （生产者 = Java 写；release 发布）
+40  u64 dropped （通知环自身越界/不可消费的丢弃数，C++ 写）
+48  u64 reserved
+56  u64 reserved
+64  记录区：每条 32 B
       +0  u32 x          +4  u32 y         +8  u32 z
       +12 u32 newState   +16 u32 oldState  +20 u32 flags（0）
       +24 u64 seq
```

- 容量：64B 头 + 16384 × 32B = **524,352 B**
- 分配：`VirtualAlloc`/`mmap`，**64B 对齐**，懒分配，进程内稳定，永不释放
- 基址交给 JVM：环境变量 **`MCCHAJIAN_CMD_RING`**（十进制）
- 单生产者（Java）/ 单消费者（C++），实际同为宿主线程 → 内存序用 release/acquire 即足

## 3. 语义契约

### 3.1 快路径（0 JNI）
```
1. 取段指针 ptr（v2 指针表）
2. ptr == 0 → 回退 storeSet（C++ 分配段）        ← 慢路径
3. old = getShort(ptr + local*2)                 ← 事件要的 reserved
4. putShort(ptr + local*2, newState)             ← 直写，读己之写天然成立
5. 环追加 {x,y,z,newState,old}                   ← 环满 → 回退 storeSet
```
### 3.2 事件生成时机（**关键**）

**必须在本 tick 的 `plugin.onTick` 之后、`drainEvents()` 之前**由 Java 调用 `NativeBridge.drainWrites()`。

理由（第 16 轮审计实证）：若只在宿主 tick 顶部 drain，会
- 事件**延迟一整 tick** 派发
- **最后一 tick 的直写事件永远不 drain**（静默丢失）

实测对照（`MCCHAJIAN_BENCH_WRITE=1000`）：

| 运行 | 只在 tick 顶部 drain | 同 tick drain（现行）|
| --- | --- | --- |
| `--fast 2` | `bl2=1024`（末 tick 丢 1000）| **`bl2=2024`** |
| `--fast 3` | `bl2=2024`（靠下一 tick 救回）| **`bl2=2024`** |
| 差 | **+1000 = bug 签名** | **0 = 边界消失** |

宿主 tick 顶部的 drain **保留为兜底**（上一 tick 残留），不是主路径。

### 3.3 事件内容
`EV_BLOCK2`：`a = x | (z<<6) | ((y+64)<<12)`、`b = newState`、`reserved = oldState`。

### 3.4 回退（慢路径）条件
| 条件 | 行为 |
| --- | --- |
| 段指针 == 0（未分配）| `storeSet`（C++ 分配段 + 同步提交，事件不丢）|
| 环未挂载 / 环满 | `storeSet`（保证不丢）|
| 未挂载 store | 返回 0（调用方 `noteDrop()`）|

## 4. 计数口径（分列，不得混用）

| 计数器 | 含义 |
| --- | --- |
| 环 `+40 dropped` | 通知环自身丢弃 |
| 桥头 `reserved[2]` = `events_dropped` | **事件环**满导致的事件丢弃 |
| Java `cmdRingFallbacks` | 回退到 `storeSet` 的次数 |

## 5. 已知边界与限制

| 项 | 说明 |
| --- | --- |
| 单批 1M 写会回退 61 次 | 1M / 16385 ≈ 61，属环容量结构性下限；正常 tick（≤16384 写）为 0 |
| 首触未分配段回退 1 次 | 设计内：`ptr==0` 必须由 C++ 分配段 |
| 事件环容量 1024 | 一批 2024 条 EV_BLOCK2 会冲满事件环（既有语义，非本环问题）|

## 6. 相关 API

```c
uint64_t* mc_store_cmd_ring(void);                 // 环基址（未初始化返回 nullptr）
uint32_t  mc_store_cmd_ring_capacity(void);        // 16384
uint64_t  mc_store_cmd_ring_drain(mc_chunk_store* s); // 返回消费条数

// JNI（Java: NativeBridge.drainWrites()）
void mc_jni_storeDrainWrites(JNIEnv*, jclass);
```
