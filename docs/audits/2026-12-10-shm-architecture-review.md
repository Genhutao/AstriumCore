# 共享内存实现 × 总体架构 深度验收审查

> 2026-12-10 · 任务 task-103 · 架构级审查（非合规审计）· **只读**，未改任何仓库文件
> 被测：`native/src/bridge/*` + `native/include/mcchajian/bridge/abi.h` + `java/rt/src/com/mcchajian/rt/*`
> 硬件：i5-12400F（6 物理核 / 12 逻辑线程）· 全部数字为本机实测

---

## 0. 结论摘要

| 问题 | 结论 |
| --- | --- |
| Q1 架构兼容 | **半自洽**。单进程单区域 tick 成立；清单是只写诊断物，Java 从不读它 → 双真源 |
| Q2 读取卡顿 | **读路径不卡**（Java 读格 4.98 ns，纯 C++ 5.43 ns）。卡的是**区块装载路径**（每区块一把全局 mutex + 遗留调试插桩 + 6 次时钟/8 次原子）|
| Q3 多线程绑定 | 5/8 块当前即安全，3 块假设单线程；8–12 线程 3.4–4.4× 的主因**不是**伪共享，是**任务粒度不均 + 装载路径串行点** |
| Q4 整体可用性 | **不能**支撑 Folia 式多线程 tick。单线程 tick / 单区域动态加载**可以**（有条件）|
| Q5 完全 C++ | **否**。布局定义 Java 侧重复了 **7 处**；`MCLAYOUT` 已实现但 Java 零消费者 |
| Q6 影子分发（追加）| 设计可行，但**必须**用「编译期常量 ID + 原始类型特化」，否则单次分发 7–14 ns 会把 4.98 ns 的读翻 2–3 倍 |

---

## 1. 实测证据（复现命令与数字）

```
[mcchajian_host --store-attach fixtures\world-20261209\region --store-area 4 5 --fast]
  release: [hold] store-gettype ns_per_op=4.98 / 4.87 / 4.55 / 6.17   [hold] getType 4.37 / 4.39 / 5.44 / 4.60
  debug  : [hold] store-gettype ns_per_op=4.69            [hold] getType 4.32
[--store-load ... --store-bench（纯 C++ 1M 随机 mc_store_get）]
  release: ns_per_op=5.43     debug: ns_per_op=9.41
[40 --fast]（未挂载，64³ 路径）
  [world] bench ops=1000000 ns_per_op=3.43
[--shm-report]
  MCLAYOUT areas=8 total_bytes=1772330 sum_bytes=2919338
  VIEW bytes=3328（头128+表128+指针区3072）· CMDRING 524352 · BRIDGE 1179904（含 WORLD/EVENTRING）
[--store-load --bench-rounds，area=15（225 区块/36 有数据），Release]
  threads: 1→20.14 ms  2→10.33  3→8.28  4→7.95  6→5.95  8→4.60  12→4.68  ⇒ 峰值 4.38×
[area=6（36 区块，全有数据）] 1→4.02 ms  6→1.83  8→1.39  12→1.28  ⇒ 3.15×
[遗留插桩] release 构建仍打印：[dbg-anvil] calls=2475 prologue=10.160ms decomp=79.693ms parse=230.553ms visit=151.306ms
[TEMP 微基准（%TEMP%/shmbench，非仓库代码）]
  指针表间接(v2)=2.260 ns  vs  平铺镜像(v1)=0.425 ns  ⇒ 间接代价 +1.835 ns/读
  head/tail 同缓存行=18.70 ns/次  vs  分行=9.69 ns/次  ⇒ 伪共享 1.93×
  tableswitch=6.6–7.6 ns · 运行期间接表=14.0–14.8 ns · megamorphic iface=13.4–15.8 ns
```

---

## 2. Q1：与总体架构的兼容程度

### 2.1 8 块区生命周期 / 所有权 / 可见性

| kind | 实际分配者 | 生命周期 | 读方 | 自洽性 |
| --- | --- | --- | --- | --- |
| BRIDGE(1) | `VirtualAlloc`(bridge.cpp) | `mc_bridge_create`→`destroy` | C++ + Java | ✅ 有 destroy，但**清单不撤销** |
| WORLD(2) | BRIDGE 子区（reserved[0]） | 同上 | 双读 | ✅ 子区，清单用并集去重 |
| VIEW(3) | 独立 `VirtualAlloc`(storeview.cpp) | 进程内，**无 destroy API** | Java 直读 | ⚠️ 重建无协议（见 2.2）|
| CMDRING(4) | 独立 `VirtualAlloc`，懒分配 | 永不释放 | 双读写 | ✅ 懒分配线程安全 |
| EVENTRING(5) | BRIDGE 子区 | 同上 | Java 读 | ✅ |
| ENTITY(6) | **DLL 静态数组** `g_slots[64]` | 进程 | Java 读 | ⚠️ 不是共享内存，是镜像内静态区 |
| REGTABLE(7) | **DLL 静态数组** `g_state_table[32768]` | 进程，首次调用懒填 | Java 读 | ⚠️ 懒填 `bool ready` **非原子** |
| DEFAULTSTATE(8) | 同上 `g_default_state_table[4096]` | 同上 | Java 读 | 同上 |

**孤儿块**：v1 回退路径 `mc_store_view_build()` 分配的 3 MiB 镜像会被 `mc_store_view_set_current_ptr()` 登记为"当前视图"，但 `mc_store_view_bytes()` 因 magic（`MCSTVIZ1` ≠ `MCSTVIPT`）返回 0 → `layout_regions.cpp` **不登记 VIEW** → 该 3 MiB 成为清单外的孤儿区。此时 `MCCHAJIAN_STORE_VIEW` 指向它、清单里却没有它 —— **清单与单变量指向不同区域**的实例已存在。
**悬垂**：`mc_bridge_destroy` 不调用 `mc_layout_register(kind, 0, 0, 0)`，清单在区释放后仍持有旧 base/bytes（进程随后退出才没暴露）；`store_clear()`（每次 `mc_store_load_region` 开头调用）释放全部段与 chunk，但**不刷新/不失效 v2 指针表**，表内 8B 指针立即悬垂。
**非 OS 共享内存**：8 块全部是 `VirtualAlloc(MEM_COMMIT|MEM_RESERVE)` 匿名页或 DLL 静态区，**不是**命名共享内存/文件映射。文档称"外部诊断工具可查"不成立：地址是本进程 VA，进程外无法映射。它们只是"C++ 与内嵌 JVM 同进程共地址"，对该架构足够，但对"跨进程/外部工具"承诺不成立。

### 2.2 MCLAYOUT 快照语义的死角

- 注册只有**两个调用点**（`main.cpp:460` store-only 路径、`main.cpp:779` JVM 前），**均在任何区域创建之后、JVM 创建之前**。
- `mc_store_view_set_current_ptr()`（视图重建的唯一入口）、`mc_bridge_destroy()`、`store_clear()` **都不触发重注册**；`mc_store_view_refresh_ptrs()` 是死代码（无调用方，已核实）。
- 因此：**"bridge/视图重建后谁重注册" 的答案是：没有人**。若将来支持重建，清单必然陈旧 —— 且 Java 侧更糟（见下）。
- **Java 零消费者**：`java/` 下 `MCLAYOUT` / `MCCHAJIAN_LAYOUT` 命中数 = **0**（已全量 grep）。清单目前只被宿主 `--shm-report` 打印，是**只写诊断物**，不是运行时真相源。

### 2.3 6 个环境变量的不一致风险

| 变量 | 设置点 | Java 读取点 | 时机 | 风险 |
| --- | --- | --- | --- | --- |
| `MCCHAJIAN_LAYOUT` | main.cpp:786 | **无人读** | JVM 前 | 与 5 个单变量**双真源**，可长期漂移且无人发现 |
| `_STORE_VIEW` | main.cpp:727 | StoreView.init()（类初始化一次）| JVM 前 | **一次性缓存**，运行期重建不可能被感知 |
| `_CMD_RING` | main.cpp:771 | NativeBridge.initCmdRing()（由 StoreView.init 触发）| JVM 前 | 环懒分配地址稳定，风险低 |
| `_ENTITY_POOL` | main.cpp:746 | McEntity 静态块 | JVM 前 | 静态数组地址稳定 |
| `_REG_TABLE` / `_DEFAULT_STATE` | main.cpp:737/754 | BlockRegistry 静态字段 | JVM 前 | 表长硬编码（29671/1166），版本升级即漂移 |

结论：**有确凿的不一致风险**，且是结构性的——(a) 清单与单变量双真源，无人交叉校验；(b) 六者都是"JVM 创建前一次性注入"，**没有 re-export / re-attach 协议**，所以任何"重建"都只能保持陈旧或直接悬垂；(c) v1 回退已给出不一致实例。

---

## 3. Q2：有没有"完全错误的设计导致读取卡顿"

**总结论：读一格的路径没有错误设计（也就没有卡顿）；错的是区块装载路径。**

### 3.1 热路径锁

| 位置 | 频率 | 结论 |
| --- | --- | --- |
| `anvil.cpp:region_cache_get()` → `region_cache_mutex()` | **每区块一次** `lock_guard`（`anvil_visit_chunk` 每 chunk 调一次）| ⚠️ 真热路径锁。225 区块/轮 × N 线程抢同一把 `std::mutex`。缓存未命中/代次探测在锁内做 `last_write_time+file_size` |
| `store.cpp:mc_store_cmd_ring_drain()` | tick 边界 | ✅ 无锁（`atomic_ref` + release/acquire）|
| `store.cpp:mc_store_get()` | 每次读 | ✅ 无锁（但有写，见 3.4）|
| `threadpool.cpp` 任务入队/出队 | 每任务 | ⚠️ 单一 `std::mutex` + `deque`，`tasks=min(2N,count)` 次加锁（24 次/轮，量小）|

**遗留调试插桩（release 构建仍在跑）**：`anvil.cpp` 里 `TEMP DBG` 未删——每 chunk 额外 **6 次 `steady_clock::now()` + 4~8 次全局原子 `fetch_add`**（`dbg_scope_t` + `dbg_stats_t`），并打印 `[dbg-anvil]`。按 QPC ≈22 ns、竞争原子 ≈50–150 ns 估：**每区块 0.15–1.2 µs**、225 区块/轮 0.03–0.27 ms，占并行装载时间的 1–7%。这是"测量污染测量"。

### 3.2 指针链深度（Java 读一个方块）

```
StoreView.sectionsBase(字段) → [L1] u64 段指针(指针表) → [L2] u16(8KB 段内) 
   → [L3] BlockRegistry.getShort(59 KB state→blockIndex) → [L4] MATERIALS[blockIndex]
```
= **共享内存 2 级间接 + Java 侧 2 张表**。实测（微基准，隔离 Unsafe 开销）：v2 两级 **2.260 ns** vs v1 平铺一级 **0.425 ns**，**间接代价 +1.835 ns/读**。
端到端：`StoreView.getState`（指针表）→ `materialOfState`（表）→ `McBlock.getType` 全链 **4.98 ns**（release）/4.69 ns（debug，纯 JVM 代码，故与 C++ 优化级别无关）。作为对照，未挂载 64³ 路径 `[world] bench` **3.43 ns**，纯 C++ `mc_store_get` **5.43 ns**。
**判定：指针表用 1.8 ns 换掉 3 MiB 常驻（16 区块）/ 768 MiB（4096 区块），是正确取舍，不必改回平铺。**

### 3.3 对齐

- Java `Unsafe.getShort`：段内偏移 = `local*2`，段基址 64 B 对齐 ⇒ **2 字节自然对齐** ✅
- `Unsafe.getLong`（指针槽）：`sections_off = 128 + chunks*8` ⇒ **8 字节自然对齐** ✅
- 桥/环/清单：`VirtualAlloc` 页对齐，头 128 B，记录 32 B ⇒ 记录不跨 64 B 行 ✅
- **结论：对齐无缺陷**（x86-64 亦容忍非对齐，不存在该风险）。

### 3.4 读路径是否有写

| 读路径 | 是否写 | 说明 |
| --- | --- | --- |
| Java `StoreView.getState`（v2）| **否** ✅ | 只 `getLong`+`getShort`，纯读 |
| Java `McBlock.getType` | **否** ✅ | 同上 + 静态表读 |
| C++ `mc_store_get` | **是** ❌ | `store_get_impl` 在每次 cache miss 时写 `last_chunk/last_cx/last_cz`（`const` 方法 + `mutable`），**非原子**。单线程无害；多线程读 = 数据竞争 + 脏行，且这 3 个字与 `grid` 指针**同一条 64 B 行**（见 3.5 #5）|
| C++ `mc_store_view_refresh_slot` | 是（写路径）| 每写一格刷新 1 个 8B 指针槽 ⇒ 使 Java 正在读的指针表行失效一次（写路径本来如此，可接受）|

### 3.5 伪共享清单（7 处，按严重度）

| # | 结构 | 偏移/布局 | 共享两侧 | 严重度 |
| --- | --- | --- | --- | --- |
| 1 | `mc_chunk_store` 头部 | `grid`+24、`chunks_loaded`+32、`sections_alloc`+40、`last_chunk`+48、`last_cx`+56、`last_cz`+60 —— **全在 0..63 一行** | 每个读者写 `last_*`，同行含人人要读的 `grid` | **高**（多线程读即崩速）|
| 2 | `threadpool` `Job` | `count`/`next`/`remaining` 同 struct（调用栈同一行）+ `next.fetch_add` | 全部 worker | **高**（每取一个 chunk 一次争用原子，见 Q3）|
| 3 | `anvil` 代次全局量 | `g_region_epoch`/`g_region_quiet_ns`/`g_region_inflight` + `g_dbg` 7 个原子相邻 | 全部 worker，每 chunk 读写 | **中** |
| 4 | CMDRING 头 | `head`+24（C++ 写）/`tail`+32（Java 写）**同一行**（布局冻结如此）| Java 生产者 / C++ 消费者 | **中**（实测 1.93× 单次代价；每 tick 仅 2 次操作，摊薄后 ~ns 级）|
| 5 | BRIDGE 头第 0 行 | +16 tick(C++写) / +24 events_pushed(C++写) / +32 commands_pushed(**Java写**) / +40 commands_consumed(C++写) | 双向写同一行 | **中**（每 tick 一次乒乓）|
| 6 | BRIDGE 头第 1 行 | +104 events_consumed(**Java写**)/ +112 events_dropped(C++写) + 只读 capacity/offset | 双向 | **低**（仅丢包时 C++ 写）|
| 7 | ENTITY 池 | 槽 48 B：slot1 跨 64B 行边界（48..95），相邻实体共享行 | 多线程写不同实体血量 | **低**（当前 JNI 单写者；Folia 后变中）|

> 另：`regstate.cpp` 两张表的懒初始化用**普通 `bool`** 作 ready 标志（非原子）——并发首次调用是数据竞争（值相同，实际良性，但形式上是 UB）。

### 3.6 "每次读代价拆解"

| 层 | 代价 | 来源 |
| --- | --- | --- |
| 纯 C++ `mc_store_get`（含边界/`last_chunk` 写/调用）| **5.43 ns** | 实测 `--store-bench`，1M 随机 |
| Java 指针表两级间接（指针槽 + 段内 u16）| **2.26 ns** | 隔离微基准（间接本身）|
| Java 平铺一级（对照）| **0.43 ns** | 同上 |
| Java `StoreView.getState` 全链 | ≈ 3.0–3.5 ns（推算 = 全链 4.98 − Material 映射 ~0.6–1.0 − 调用/分支 ~0.6）| 实测锚点 + 微基准 |
| Java `McBlock.getType` 全链（含 `BlockRegistry` + `MATERIALS[]`）| **4.98 ns** | 实测 `[hold] store-gettype` |
| Material 映射（state→Material）| **0.609 ns**（第 7 轮已实测，BlockRegistry 注释记录）| 仓库内历史实测 |
| **结论** | 读格 5 ns 量级、0 JNI、0 分配、无锁 | 不构成"读取卡顿" |

---

## 4. Q3：是否与多线程深度绑定

### 4.1 逐块线程安全判定

| 区 | 现状 | 判定 |
| --- | --- | --- |
| VIEW（指针表）| 单写者（C++ commit/drain 刷新槽）+ 多读者 | ✅ 只读安全；❌ 无代际（卸载即悬垂）|
| REGTABLE / DEFAULTSTATE | 首次懒填后只读 | ⚠️ 懒填非原子；填好后 ✅ 多线程只读 |
| ENTITY | 静态数组，全部写都经 JNI（宿主线程）| ⚠️ 假设单写者；Java 直读 |
| WORLD(64³) | `overlay` 单份，`begin_tick` 单写者 | ❌ 假设单线程 tick |
| BRIDGE 事件环 | `events_pushed` 单生产者（宿主线程）| ❌ 假设单生产者 |
| BRIDGE 命令环 | `commands_pushed` 单生产者（Java tick 线程）| ❌ 假设单生产者 |
| CMDRING | 注释明确写 "Java 是唯一生产者"；`cmdRingReserve/cmdRingPublish` 用**普通 get/put（非 fetch_add）** | ❌ 硬假设 SPSC |
| store 本体 | 单实例 + 单覆盖层 + 单 `last_chunk` 缓存 + `mc_store_set_current` 单例 | ❌ 假设单线程 |
| MCLAYOUT 清单 | 普通非原子读写，注释自己写明"只在宿主单线程调用" | ❌ 假设单线程 |

### 4.2 所有跨线程共享的可写状态（争用程度）

| 状态 | 写者 | 争用 |
| --- | --- | --- |
| `mc_chunk_store::last_chunk/last_cx/last_cz` | **每个 C++ 读者** | 极高（每次 miss 写 3 字）→ 目前只有单读者所以未暴露 |
| `store_chunk::sections[]` / 段内 u16 | commit / cmdring drain / Java 直写 | 中（写者单，读者多；无同步但有 release/acquire 兜底）|
| `store.overlay_count` + overlay[] | `mc_store_set`（宿主线程）| 高（一旦并行写同 tick 即坏）|
| `anvil g_region_epoch/quiet/inflight` | 所有装载 worker | 高（每 chunk 2 次 `fetch_add`）|
| `anvil g_dbg.*`（遗留插桩）| 所有装载 worker | 高（每 chunk 4–8 次 `fetch_add`）|
| `threadpool Job::next` | 所有 worker | 高（每取一个 chunk 一次 `fetch_add`）|
| `events_pushed` / `commands_pushed` / `commands_consumed` / `events_consumed` | C++ / Java 各一侧 | 低（tick 级）|
| `regstate bool ready` | 首次调用者 | 极低（启动期）|

**3.4× 的归因**：实测 area15 曲线 1→2 = 1.95×、2→3 = 2.43×、3→4 = **2.53×（停顿）**、6 = 3.39×、8 = **4.38×**、12 = 4.30×。
- 4 线程处明显停顿 + 8 线程反超 4 线程，是**任务粒度不均**的签名：`tasks=min(2N,count)`，area6 只有 36 个任务、24 个任务块，数据区块(≈111 µs)与空区块(≈5 µs)混在同一批 → 最长任务决定墙钟。
- 主因**不是**伪共享：伪共享结构（CMDRING 头等）都是 tick 级操作，摊薄到 225 区块/轮可忽略；且 area15（争用更重）反而比 area6 扩展得**更好**（4.38× vs 3.15×）。
- 次因：`anvil` 每区块一把全局 mutex + 每区块 2 次原子 RMW + 遗留插桩 6×时钟/8×原子；`threadpool` 单 deque 单 mutex。
- 结论：**3.4× 与共享内存结构关系不大，与"每 chunk 的串行点 + 粒度不均"关系大**。

### 4.3 指针表无代际 → 多线程悬垂风险

**严重度：P0（一上多线程 tick 必崩）**。
- 指针表是 build 快照，`refresh_slot` 只在 commit/drain 时刷新**已分配的段**；段被 `store_clear()`/卸载 `delete[]` 后，表里仍是旧 VA。
- 无 generation/epoch、无 retire 列表、无读者重试协议（`store-view-v2.md` §3.1 只解决"新分配"，不解决"回收"）。
- Java 侧**不可能**自愈：`base/sectionsBase` 在类初始化时缓存，`attached` 一次为真终身真。
- 崩溃形态：读到已释放页 → AccessViolation(SIGSEGV) 直接杀进程；若页未归还则静默读到别的段 = 更难查的脏数据。

---

## 5. Q4：对整个架构是否完全可用

| 能力 | 结论 |
| --- | --- |
| ① Folia 式多线程 tick | **不可用**（阻塞缺口 B1–B5）|
| ② 动态区块加载/卸载 | **不可用**（B2、B6；且 Java 拒绝负坐标）|
| ③ 插件大量读写 | **有条件可用**：读 OK（5 ns/格），写 0-JNI 快路径 OK（≈10 ns），但受 16384 条/批环与 1024 条覆盖层背压 |

### 阻塞性缺口（不补不能进多线程 tick，按严重度）

| # | 缺口 | 证据 | 严重度 |
| --- | --- | --- | --- |
| B1 | 指针表无代际/epoch 回收协议 | store-view-v2 只覆盖分配；`refresh_ptrs` 死代码 | **P0** |
| B2 | 无卸载/重建契约：`store_clear` 释放段不失效视图；视图/Java 基址均无 re-attach | `store.cpp` load 开头 `store_clear`；Java 缓存 base | **P0** |
| B3 | CMDRING 是硬 SPSC（普通 get/put，`tail` 无 fetch_add），且环满回退 JNI | `NativeBridge.cmdRingReserve/Publish` | **P0** |
| B4 | 单全局 store + 单 overlay + 单 `last_chunk` 缓存 + `mc_store_set_current` 单例 | `store.h/.cpp`；无 `overlay[region_id]` | **P0** |
| B5 | 事件环单生产者 + 容量 1024；批内 `events_pushed` 单写 | `bridge.cpp:push_event_core` | **P1** |
| B6 | 视图=单矩形区域，Java 侧 `x<0||z<0` 直接返回 air，且忽略 chunk table（硬假设 origin=0,0）| `StoreView.sectionPtrOf` | **P1** |
| B7 | MCLAYOUT 无 Java 消费者、无失效/重注册 API | Java grep 命中 0 | **P1** |
| B8 | 无跨区域消息/确定性排序（方案 §3.4 阶段 4 未实现）| 无代码 | **P1** |

### "看起来能用、一上多线程就崩"的定时炸弹

1. **Java 侧六地址一次性注入**：`StoreView.base / NativeBridge.cr* / McEntity.POOL_BASE / BlockRegistry.TABLE_BASE` 全是类初始化时读 `getenv` 的 `static final`。宿主只要重建任一区域，Java 永远读旧地址 —— 无异常、无日志、直接读野指针。
2. **`mc_store_get` 的 `mutable` 写**：一旦有第二个 C++ 线程并行读，`last_*` 立刻数据竞争；即使"碰巧不崩"，`grid` 指针同行被反复置脏，读带宽崩塌。
3. **`store_clear()` 与视图并存**：`--bench-rounds` 已经在做"重装载但不重建视图"，只是因为该路径没有 Java 读者才没炸。任何"动态 unload" 走到同一函数即炸。
4. **`events_pushed` 单写者**：一旦 Java 侧有第二个 tick 线程 push，`pushed` 丢更新 → 事件永久丢失（不是崩溃，是静默数据错，更坏）。

---

## 6. Q5：是否完全 C++ 实现

**布局定义/分配/发布/校验并不全在 C++**：
- **分配**：全在 C++ ✅（`VirtualAlloc` / 静态数组）
- **定义**：C++ 有 `static_assert` 冻结（`abi.h`、`entitypool.cpp`、`world.h`），但 **Java 侧平行定义了 7 处**，靠人手/生成器同步，**运行期只有 magic/abi 版本号能发现漂移**（大小/偏移变化只要不 bump abi 就静默错读）
- **发布**：C++ 写环境变量 ✅；但 `MCLAYOUT` 已实现且**Java 零消费者**，所以"统一清单"在实现上完成度=0
- **校验**：C++ 有 magic/abi/self-heal；Java 有 magic/abi 校验（StoreView/EventRing/NativeBridge）✅，但**没有偏移/尺寸校验**

| # | 位置 | 硬编码内容 | 对应 C++ 真源 | 风险 | 该从 MCLAYOUT 读？ |
| --- | --- | --- | --- | --- | --- |
| 1 | `BridgeLayout.java` | 头部 12 个偏移 + 记录 4 偏移 + `EVENTS_CONSUMED=104`/`DROPPED=112` | `abi.h`（有 `static_assert`）| **中**：有 avi 版本兜底，但字段偏移变更若不 bump 即静默错读 | 部分（头字段可一次性从桥头读；reserved 槽语义文档化即可）|
| 2 | `StoreView.java` | 头 8 偏移、`SECTIONS=24`、`BLOCKS_PER_SECTION=4096`、`PTR_ENTRY=8`、`MIN_Y=-64`；**忽略 chunk table、硬假设 origin=(0,0)** | `storeview.cpp` + `store.h` | **高**：chunks_x/z 从头上读了，但 origin 没读；非 (0,0) 起始的视图必然错格 | **是**（至少读 `+56 origin` 与 chunk table）|
| 3 | `McEntity.java` | 48 B 槽 + 8 个字段偏移 + `POOL_CAPACITY=64` | `entitypool.cpp`（有 `static_assert`）| **高**：槽大小/字段一改，Java 静默错读；无尺寸校验通道 | **是**（清单加"额外交付：槽大小/容量"或专用 MCEPOOL 头）|
| 4 | `BlockRegistry.java` | `STATE_COUNT=29671`、`BLOCK_COUNT=1166`、`AIR_BLOCK_INDEX=19` | `native/gen/` + `regstate.cpp` | **高**：MC 版本升级重生成注册表即越界读；生成器同步但 Java 常量是模板里手写的 | **是**（清单已有 REGTABLE.capacity=29671，应为唯一来源）|
| 5 | `NativeBridge.java` | 通知环头 7 偏移 + 记录 4×u64 打包 + `CR_RECORD_BYTES=32` | `store.h` 注释 + `store.cpp` | **中**：有 magic/abi/capacity 校验 | 部分 |
| 6 | `EventRing.java` | 记录 4 偏移 + `RECORD_BYTES=32` + 经 `BridgeLayout` 的 104/112 | `abi.h` | **中** | 部分 |
| 7 | `WorldView.java` | 世界头 8 偏移 + `BRIDGE_WORLD_OFFSET=96` + `DIM=64` | `world.h` | **中**：`DIM=64` 是产品级硬限制（不是布局，是规模）| 部分 |

`JAVA_HARDCODED_LAYOUT = 7`。**该改为从 MCLAYOUT 读**的首选是 #2/#3/#4（尺寸/容量类，漂移必错），#1/#5/#6 偏移类可用"清单 + 每项 offset/size 描述符 + 类初始化 assert"一次性校验，失败即 fail-fast，比现在的"只校验 magic/abi"强一个数量级。

---

## 7. Q6（追加）：三命名空间影子分发层的开销与正确性

> 现状：`docs/三方同时装载-完整兼容实现计划.md` 只有设计；仓库内 grep `mc_dispatch/method_id/dispatch_table` = **0 命中**，**尚无实现**，故以下是设计审查 + 实测基线。

1. **分发表开销**：实测（随机 method_id，最坏情况）`tableswitch` **6.6–7.6 ns**、运行期间接函数表 **14.0–14.8 ns**、megamorphic 接口 **13.4–15.8 ns**。
   关键结论：**若 `methodId` 是编译期常量，JIT 会把 `switch` 常量折叠 → 0 开销**；若是运行期 `int`（如 `dispatch(int, Object...)`），单次 **7–14 ns**，而整条方块读只有 **4.98 ns** ⇒ **会把读路径拖慢 2–3 倍**。
   更要命的是**跨 JNI 的分发**：仓库自测 JNI `storeSet` ≈ **90 ns/次**（cmd-ring-v1 §1）。任何"影子方法 → JNI → C++ dispatch"的每调用过桥 = 90 ns 量级 = 读路径的 **18×**。
   **要求**：影子层必须是**纯 JVM 内转发**（同一份 Java 实现或 `Unsafe` 直读同一块共享内存），绝不允许每次调用过 JNI；`methodId` 必须是**每个调用点的编译期常量**（生成器直接生成 `invokestatic Impl.foo(args)`），不是运行期查表。
2. **三套命名空间是否三次实例化**：类各生成 3 份是必然（3× 类元数据 + 3× 方法体）。JIT 会把三份 forwarder 都内联到**同一个** `Impl` 目标（目标方法只编译一次），所以**代码缓存膨胀约等于 3× forwarder 的薄桩体积**，可接受；但若生成器把**逻辑**复制进三份影子类（而不是薄转发），就是真三倍代码 + 三倍 JIT 编译时间 + 三倍 icache 压力。**红线：影子类只能是薄桩（≤1 条转发指令）**。
3. **参数封送**：`dispatch(int, Object...)` 每次调用分配 `Object[]`（16–24 B）+ 基本类型装箱（`int>127`/`double` 必分配）⇒ 实测同级开销约 5–20 ns + GC 压力，**在 5 ns 的读路径上不可接受**。必须按签名**原始类型特化**（`dispatchI(int id,int a,int b)`、`dispatchD(...)`…），由生成器按真实方法签名选模板；杜绝 varargs/装箱。
4. **新的重复定义布局风险**：会。三份影子类若各自带 `static final long OFF_X` 之类字段偏移（Mixin 常见的 `@Shadow` 字段访问、或 `Unsafe` 直读），就把 Q5 的 7 处漂移面**再乘 3**。**建议**：布局常量只允许出现在**单一生成物** `McLayout.java`（由 `abi.h` 单一生成器产出），影子层全部 `import static`；并在生成期把 abi 哈希写进三套桩的静态校验，启动时与 C++ 导出的布局指纹比对，不一致 **fail-fast**。
   **最关键一条建议**：**把"分发"设计成编译期零成本的直接调用（薄桩 + 常量 ID + 原始类型签名），而不是运行期的通用 `dispatch(int,Object...)` 表**；一旦做成后者，现在 4.98 ns 的方块读会变成 12–20 ns，且每个模组方法调用都要付这个钱。

---

## 8. 最该先修的 5 条

1. **删掉 `anvil.cpp` 的 TEMP DBG 插桩并做测量复核**（每 chunk 6 次时钟 + 4–8 次争用原子；当前所有装载 benchmark 都被它污染）。
2. **把 `anvil` region 缓存锁降为"每代次一次"或每线程缓存**（现在是每区块一次全局 `std::mutex`，是装载路径唯一的硬串行点）。
3. **`mc_store_get` 去掉读路径写**（`last_*` 改线程本地或干脆去掉；顺带把 `mc_chunk_store` 头部 `last_*` 从 `grid` 缓存行移出）。
4. **给指针表加代际/epoch 回收 + 段释放前先失效指针槽**（多线程硬门槛；B1/B2 一起做）。
5. **让 Java 真正消费 `MCLAYOUT` 并在类初始化时校验全部 offset/size/capacity**（把 7 处手工布局收敛为单一生成物 + fail-fast；同时消灭"清单与 6 个环境变量双真源"）。

---

SHM REVIEW: VERDICT=有条件可用 BLOCKERS=8 FALSE_SHARING=7 JAVA_HARDCODED_LAYOUT=7
