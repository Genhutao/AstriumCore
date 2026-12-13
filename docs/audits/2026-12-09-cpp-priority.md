# C++ 优先合规 + 算法最优性 · 独立审计报告（2026-12-09）

> 审计方：独立审计智能体（非实现方，**全程只读**，未修改任何代码/脚本/契约）
> 依据：`docs/C++优先准则与搬运度矩阵.md`（§5.1 内存即接口 / §6.1 五类白名单 / §6.2 禁令 / §6.3 门禁）、
> `docs/多Agent协作规划.md` §14（本轮铁律）
> 任务：task-65。写域仅 `docs/audits/**`。

---

## 0. 结论摘要

| 项 | 值 |
| --- | --- |
| 语言归属 A（必须搬） | **4** |
| 语言归属 B（应搬但成本高，本轮书面豁免） | **4** |
| 语言归属 C（合理：壳/转发/事件对象/测试插件/构建期） | **19** |
| 算法 A（热路径存在可证明更优算法） | **4**（8 条热路径中第 2、4、7、8 条） |
| 代码占比 C++ : Java : 其它 | **14,498 : 10,422 : 12,595** |
| §6.3 门禁（Java ≤ 25% 告警 / ≤ 30% 阻断，分母 C+++Java） | **41.8% → 处于阻断线以上**（见 §4） |
| 末行判定 | `FAIL`（A=4 > 0，algoA=4 > 0） |

**一句话**：C++ 侧的"状态与计算"布局是对的，失效点集中在两处**「世界数据在 Java 侧有第二份」**——
注册表（`BlockRegistry.java`，1,810 行生成表 + 自建二分查表）与区块镜像（`StoreView`，3.0 MiB 摊平副本 + 双写）；
以及四处**可证明有更优算法**的热路径（第 2 条写路径逐次 JNI、第 4 条镜像摊平逐格 get ≈40×、第 7 条事件派发每事件排序 3~10×、第 8 条世界装载逐格反解 3~4×）。

---

## 1. 审计范围与方法

### 1.1 范围

| 目录 | 是否运行时 | 判定口径 |
| --- | --- | --- |
| `native/**`（含 `gen/**`，不含 `native/third_party/miniz`） | 运行时（C++） | 作为"§6.1 白名单是否被 Java 越界"的对照基线 |
| `java/rt/src/com/mcchajian/**`（9,188 行） | 运行时（Java） | 逐文件审 §6.1/§6.2 |
| `java/rt/src/org/bukkit/**`（734 行） | 运行时（Java，API 类定义） | L2 必留，只审是否夹带逻辑 |
| `java/demo/**`（500 行） | 测试插件 | 允许，单列 |
| `scripts/**`（32 个 `.ps1` + 1 个 `.sh`，10,923 行） | **构建/验证期** | 单列说明（非运行时语言不计入违规） |
| `tools/**`（`codegen/src` 1,068 行 Java、`regigen` 604 行 Python） | **构建期** | 单列说明 |

**已确认无运行时的第三方语言**：仓库内 `.py` 仅 `tools/regigen/gen_registry.py`（构建期生成 `native/gen/block_registry.gen.cpp` 与 `java/rt/src/com/mcchajian/rt/BlockRegistry.java`），
`.sh` 仅 `scripts/ensure-bom.sh`（构建期依赖清单）；**无 Lua/JS/TS/Rust 运行时**。R3（语言栈只有 C++ 与 Java）**合规**。

### 1.2 严重度定义（与任务书一致）

| 级 | 定义 |
| --- | --- |
| **A** | 必须搬：逻辑直接落在世界数据上，或复制了**已存在于 C++** 的世界数据/查表/规则 |
| **B** | 应搬但成本高：需新 C++ 子系统或契约升版；本轮以书面豁免记账（§5） |
| **C** | 合理：插件宿主 / API 对象壳 / 视图层地址计算 / 事件对象 / 测试插件 / 构建期工具 |

### 1.3 算法 A 的判定规则（本轮显式声明，避免膨胀）

记为 `algoA` 需**同时**满足：
1. 存在可证明更优算法（复杂度/访存/分配/分支/并行维度）；
2. **不改变任何冻结契约的对外可见值**（哈希值、事件内容、镜像字节、派发顺序），即"免费的"优化；
3. 落在**运行时路径**（每 tick 或启动期整量级 O(10^5) 以上）上。

若更优算法只能靠**契约升版**换取（改哈希值、改事件表示、改 ABI），记为"优化项（需契约 v2）"，**不计 algoA**，在表内"风险"列注明。

### 1.4 实测环境与命令（只读）

```
# 世界装载（16 区块、64³ = 262,144 格）
build/native/msvc-x64-debug/mcchajian_host.exe --load-world fixtures/world-20261209/region
  → 0.39 / 0.40 / 0.43 s（3 次）
# 同 16 区块的 store 装载（无逐格 canonical 字符串）作为对照
… --store-load fixtures/world-20261209/region --store-area 4
  → 0.09 / 0.09 / 0.10 s；[store] chunks=16 sections=16 blocks=20606
# C++ 单格读基准
… --store-bench → ops=1000000 ns_per_op=10.18
# Java 读路径（历史冻结数据）
docs/P7c-交付记录.md:16  [hold] store-gettype ns_per_op=4.4–5.6
```
构建为 **debug**，绝对值偏大；本文只用**同构建内相对量**做判断。

---

## 2. 职责 ①：语言归属清单

### 2.1 A 级（必须搬，4 条）

#### A-1 `java/rt/src/com/mcchajian/rt/BlockRegistry.java:23-31`（世界数据表的 Java 副本）

```java
23 |     private static final String[] NAMES = initNames();            // 1166 个方块名
24 |     private static final int[] MIN_STATE = initMinState();
25 |     private static final int[] MAX_STATE = initMaxState();
26 |     private static final int[] DEFAULT_STATE = initDefaultState();
27 |     private static final int[] FLAGS = initFlags();
29 |     private static final int[] STATE_ORDER_BLOCK = initStateOrderBlock();
30 |     private static final int[] STATE_ORDER_MIN = initStateOrderMin();
31 |     private static final int[] STATE_ORDER_MAX = initStateOrderMax();
```
- **理由**：注册表属于 `docs/C++优先准则与搬运度矩阵.md` §3 **A 域「世界数据模型」= L0 100% 全搬**。C++ 侧**同一份数据已存在**：
  `native/gen/block_registry.gen.cpp:4781-4783`（`kNames`）、`:4785-4803`（`mc_reg_find_block`）、
  `:4805-4831`（min/max/default/flags/light）、`:3534`（`state_to_block`）。
  Java 侧这 8 张表共 94,665 B 源码、约 3.1 万个静态表项，是 §6.2「任何世界数据的**副本**（缓存、索引、快照）」的正面命中；
  且 `:1737-1743` 另建 `HashMap<Integer>` 名字索引（1,166 项），与 C++ 并列为**第二份名字索引**。
- **可达性证据**：`FLAGS`（`:1800-1805 isTransparent`）当前**无任何调用方**（全仓 grep 仅定义处），即纯冗余副本。
- **建议归属层**：**L0**（表在 C++，Java 只留 `Material` 枚举映射）。
- **严重度**：**A**（迁移成本低：C++ API 已全备，Java 只需 `mc_reg_*` + 一次性 `name→Material` 惰性缓存）。

#### A-2 `java/rt/src/com/mcchajian/rt/BlockRegistry.java:1749-1766`（世界数据查表逻辑在 Java）

```java
1749 |     public static int blockOfState(int state) {
1753 |         int lo = 0;
1754 |         int hi = BLOCK_COUNT - 1;
1755 |         while (lo <= hi) {                       // ← Java 侧二分查表（区间反解）
1756 |             int mid = (lo + hi) >>> 1;
...
1768 |     public static String nameOfState(int state) { return blockName(blockOfState(state)); }
```
- **理由**：这是"用 Java 实现的、本可放 C++ 的查表/推导"，而且**从世界数据 stateId 直接推导方块身份**——
  正是 §6.1「视图层禁止分支逻辑」与 §6.2「禁止世界数据索引推导」的命中面。
  同一语义在 C++ 是 **O(1) 展开表**：`native/gen/block_registry.gen.cpp:4817-4820`
  （`mc_reg_block_of_state` → `kStateToBlock[state_id]`，29,671 项，无搜索）；Java 侧退化为 O(log 1166) 分支循环。
  两套独立实现还存在**漂移风险**：任一生成器改动后，Java 表与 C++ 表可能给出不同 blockIndex（当前无交叉断言兜底）。
- **热路径影响**：`BukkitBridge.materialOfState`（`java/rt/src/com/mcchajian/rt/bukkit/BukkitBridge.java:134-146`）每格 `getType()` 命中缓存后不再进入，
  所以**不是性能热点，但它是"逻辑在 Java"的结构性违规**（有分支/循环/世界数据推导）。
- **建议归属层**：**L0**（调用 `mc_reg_block_of_state`，仅首次 per-state 走一次 JNI 并缓存 `Material`）。
- **严重度**：**A**。

#### A-3 `java/rt/src/com/mcchajian/rt/store/StoreView.java:234-264` + `native/src/bridge/storeview.cpp:151-183`（世界数据**镜像副本** + 强制双写）

```java
// StoreView.java —— Java 直读的 3.0 MiB 世界数据副本
234 |     public static int getState(final int x, final int y, final int z) { … UnsafeAccess.getShort(addr) … }
257 |     public static boolean setState(final int x, final int y, final int z, final int state) { … putShort … }
// McBlock.java —— 每次写必须"两边都写"才能保持读己之写
92 |             NativeBridge.storeSet(x, y, z, state);   // → C++ store 覆盖层
93 |             StoreView.setState(x, y, z, state);      // → 镜像（第二份世界数据）
```
- **理由 1（副本）**：`native/src/bridge/storeview.cpp:151-183` 把已装载区块的**全部段数据**（`chunks×24×4096×u16`，
  4×4 区块 = 3,145,728 B = **3.0 MiB**）逐格复制到一块独立映射内存，Java 按固定偏移直读。
  这正是 `docs/C++优先准则与搬运度矩阵.md` §5.1 明确否定的形态：
  > 「Java **不再持有世界副本**（这是与"折中架构"镜像方案的关键差别）：世界只有一份，在 native」
  此实现是**镜像方案**，不是"内存即接口"（共享的是副本，不是 store 的段本身）。
- **理由 2（一致性机制）**：镜像在 `mc_store_view_build` 之后**永不刷新**（全仓 grep：`mc_store_view_*` 仅 `storeview.cpp` 与
  `native/src/host/main.cpp:454`，`mc_store_commit` 只落地到 store 段，不碰镜像）。因此 Java 必须**双写**（`McBlock.java:92-93`），
  而 C++ 侧写入（commit / 未来核心逻辑）对 Java 不可见 → `getType()` 会读到**陈旧值**。
  契约自身已把这条列为待决问题：`docs/contracts/store-set-jni-v1.md:40`
  > 「写入是否同步到镜像是本步的**待决问题**」
- **理由 3（内存放大）**：世界数据在 native 侧存在两份（store 段 + 镜像），区块 4096 个时镜像达 **768 MiB**（`kMaxChunks=4096` × 24 × 8 KiB）。
- **建议归属层**：**L0**。替代结构（见 §3 第 4 条）：C++ 发布 `chunks×24` 的**段指针表**（384 项 × 8 B = 3 KiB），
  Java 读一次间接（`sec ? sec[local] : 0`），零拷贝、零刷新、无第二份数据。
- **严重度**：**A**（本轮最值得优先修的结构问题）。

#### A-4 `java/rt/src/com/mcchajian/rt/entity/McEntity.java:160-184`（战斗计算在 Java）

```java
160 |     public void setHealth(final double health) {
161 |         this.health = Math.max(0.0, health);
162 |         if (this.health <= 0.0) { this.dead = true; }
176 |     public void damage(final double amount) {
177 |         if (amount > 0.0 && !dead) {
178 |             health -= amount;
179 |             if (health <= 0.0) { health = 0.0; dead = true; }
```
- **理由**：`docs/C++优先准则与搬运度矩阵.md` §6.2 明文禁止「任何与玩法相关的校验、权限、掉落、**战斗计算**」；
  §3 **D 域「实体/AI」= L0 逻辑全搬（95%）**。`damage/setHealth/dead` 是**直接改写实体世界状态**的判定状态机，
  且派发侧 `EntityProbe` 明确把"谁扣血"交给监听器（`java/rt/src/com/mcchajian/rt/entity/EntityProbe.java:24-27`），形成第二处战斗逻辑（`DemoPlugin` 的 `@EventHandler`）。
- **建议归属层**：**L0**（C++ 实体状态 + `mc_entity_damage`，Java 只留 `Entity` 壳与 `EntityDamageEvent` 事件对象）。
- **严重度**：**A**。迁移依赖尚不存在的 C++ 实体内核（D 域），成本高；但**禁令是绝对的**，故列 A 而非 B，
  本轮不做豁免（豁免只给"合规但暂时保留"的 B 项）。

### 2.2 B 级（应搬但成本高 → §5 书面豁免，4 条）

| # | 位置 | 内容 | 建议层 | 豁免理由（详见 §5） |
| --- | --- | --- | --- | --- |
| B-1 | `java/rt/src/com/mcchajian/rt/bukkit/BukkitBridge.java:40` | `Material[29671]` state→Material 记忆化表（Java 堆上 ~240 KiB 世界数据派生索引） | L1 | 纯函数记忆化、永不错值；消除它需每 state 一次 JNI，反而违反 §5.2 |
| B-2 | `java/rt/src/com/mcchajian/rt/WorldView.java:279-305`、`:311-322` | `probeCommit()`（在 Java 复刻 C++ `mc_store_commit`/`begin_tick` 的覆盖层提交状态机）、`probeResetInitial()`（在 Java 写 262,144 格初始世界）；**唯一调用方是同进程探针** `java/demo/src/com/mcchajian/demo/WorldProbe.java:81`、`:112` | L0 | 探针专用（`docs/contracts/retire-64cube-v1.md` 已规划整体退役），非 tick 路径；见 §5 |
| B-3 | `java/rt/src/com/mcchajian/rt/Bootstrap.java:306-329` | `runStoreCrosscheck()`：Java 侧对 262,144 格逐格比对 store 镜像 vs 64³ 世界（**C++ 已有 `mc_store_crosscheck`**：`native/src/bridge/store.cpp:627-692`） | L0 | 启动期一次性自检；复刻是为了"双实现互证"，有验证价值 |
| B-4 | `java/rt/src/com/mcchajian/rt/bukkit/McPluginManager.java:132-169` 与 `java/rt/src/org/bukkit/plugin/SimplePluginManager.java:112-147` | 两套**逐行重复**的事件派发状态机（优先级稳定排序 + ignoreCancelled + 异常计数） | L2（事件桥必留 Java，重复不必留） | 基类位于只读 `org/bukkit/**`，本轮以子类覆盖修补；合并需改契约 v2 |

### 2.3 C 级（合理，19 条）

| # | 位置 | 内容 | 为何合理 |
| --- | --- | --- | --- |
| C-1 | `Bootstrap.java:140-179`、`:243-267` | 插件类加载、`mcchajian.plugin.class`、生命周期 | §6.1 插件宿主（L2） |
| C-2 | `Bootstrap.java:491-538` | `drainEvents()`：C++ 事件 → `TickEvent`/`BlockEvent`/`BlockBreakEvent` 并派发 | §6.1 事件桥（禁止业务判断，此处确实只有映射） |
| C-3 | `Bootstrap.java:268-288`、`:372-391` | `runHoldBenchmark` / `runStoreGetTypeBenchmark`（1.2M 次 getType 计时） | 验证期基准，无世界数据写入；建议移出 rt jar（非违规） |
| C-4 | `EventRing.java:71-158` | 桥事件环消费（0 JNI、复用调用方缓冲、无分配） | §6.1 事件桥 |
| C-5 | `NativeBridge.java:23-42` | 4 个 `native` 方法声明（JNI 面壳） | §5 边界工程 |
| C-6 | `NativeBridge.java:69-98` | `submitUnsafe()` 命令环 0 JNI 写（地址计算 + release 发布） | §6.1 视图层（仅地址计算） |
| C-7 | `BridgeLayout.java:1-47` | 桥布局常量（偏移/容量/op） | 常量表，非逻辑 |
| C-8 | `UnsafeAccess.java:48-114` | 反射取 `Unsafe` + `MethodHandle` 绑定（只读/写绝对地址） | §6.1 视图层原语 |
| C-9 | `StoreView.java:199-224` | `addressOf()`：世界坐标 → 镜像绝对地址（位运算 + 越界守卫） | §6.1「视图层…仅地址计算」明确允许（守卫分支为越界短路，非玩法逻辑） |
| C-10 | `WorldView.java:191-219` | `getState()` 的 blocks 位运算分支（`x|(z<<6)|(y<<12)`） | 同上；且 P8b-5 后 `:161-163 retire()` 已在 attach 模式短路 → **建议随 64³ 一并删除** |
| C-11 | `McBlock.java:38-57`、`:99-107` | 坐标持有 + 转发 + `toString` | §6.1 API 对象壳（无逻辑） |
| C-12 | `McWorld.java:1-435`、`McPlayer.java:1-2921`、`McEntity.java`（除 A-4 段）、`McServer.java:1-36`、`org/bukkit/**`（734 行） | 419+ 个接口方法的安全默认实现（null/0/false/空集合） | §6.1/L2「Bukkit API 类定义必留 Java」；属 §1 三不可搬运项 |
| C-13 | `event/EventBus.java:14-73`、`event/Event.java`、`event/TickEvent.java`、`event/BlockEvent.java` | Java 内部事件对象与总线（事件对象本身是 Java 语义） | §6.1 事件桥（性能缺陷见 §3 第 7 条） |
| C-14 | `java/demo/src/.../DemoPlugin.java:1-384`、`WorldProbe.java:1-116` | 测试插件：按 tick 打印/回写、覆盖层写读自证、基准 | 测试插件允许（C）；其中 `WorldProbe.java:32-40,69-96` 的 64³ 遍历属测试夹具 |
| C-15 | `entity/EntityProbe.java:1-154` | P6c 实体流程探针（合成实体、派发、读终态） | 探针/测试驱动 |
| C-16 | `scripts/*.ps1`（32 个，10,923 行）、`scripts/ensure-bom.sh` | 构建、CI、逐阶段验收脚本 | **构建/验证期**，非运行时；不计入 Runtime 违规 |
| C-17 | `tools/regigen/gen_registry.py`（604 行 Python） | blocks.json → `native/gen/block_registry.gen.cpp` + `BlockRegistry.java` | **构建期代码生成**；R3 允许（不进入运行时） |
| C-18 | `tools/codegen/src/**`（1,068 行 Java）+ `tools/codegen/pom.xml` | Bukkit/Paper API 桩生成器 | **构建期**。另注：`tools/codegen/gen-api/**`（1,754 文件 / 34,944 行 Java）是**上游 API 源码 vendored**，非本项目代码，未计入占比 |
| C-19 | `tools/verify/*.md`（18 份）、`tools/codegen/api-index.json` | 验收规格与索引 | 非可执行代码 |

---

## 3. 职责 ②：算法最优性审查（8 条热路径）

### 3.1 总表

| # | 热路径 | 复杂度 | 访存局部性 | 分配次数 | 分支可预测性 | SIMD/多线程可用性 | 锁/原子开销 | 结论 | 优化项 | 预期收益 | 风险 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | `McBlock.getType()`→`StoreView.getState` | O(1)，3 次 imul + 1 load | 单 load，good（镜像段 8 KiB 内） | 0 | `isAttached`+6 次域比较，全部可预测 | 不值得（单 load） | 1 次 volatile 读（x86 等价普通 load） | **已达最优**（4.4–5.6 ns/op 已贴近 1-load 下限） | ①`chunks_x` padding 成 2 的幂→imul 变 shl ②`McBlock` 构造期缓存 `addr` | ①+5~10% ②+40~50%（仅同格重复读） | ②镜像须静态（当前是）；①改布局需 store-view v2 |
| 2 | `McBlock.setType`→`mc_store_set` | O(1) 覆盖层追加 | 顺序写 16 B/条 | **1 个 `BlockPlaceEvent` + 每监听器反射**  | 可预测 | 无（单生产者） | **每次写 1 次 JNI 下行（~30 ns）**；`push_event_core` 每事件 1 release | **可优化（A）** | ①写路径改**共享内存覆盖层环**（0 JNI，模式已存在于 `NativeBridge.submitUnsafe:69-98`）②`storeSet` 返回值必须检查（见 3.2 缺陷 D1）③反压上限 1,024/tick | ①~30 ns/写（10 万写/tick ≈ 3 ms/tick）②避免静默丢失 | 需 store-set-jni v2；覆盖层须迁入桥内存 |
| 3 | `mc_store_hash` / `mc_world_string_hash` | O(n) 全量；FNV 串行依赖链 | **`lz` 外层、`ly` 内层 → stride 512 B**（与 `local=(ly*16+lz)*16+lx` 布局相反）；单段 8 KiB 仍 L1 常驻 | 0 | 内层无分支 | SIMD 不可用（乘加串行）；4 路独立累加会**改变哈希值** | 无 | **契约所限的最优**（值被 `docs/contracts/blockstring-v1.md:41-48` 冻结） | ①循环换序（ly 外）→ 顺序访存 ②strhash 改为"哈希 interned id 序列"（去重池已有） | ①+20~40%（内存侧）；②**~15×**（4M 乘法 → 0.26M） | 两者都会**改变哈希值**→ 必须契约 v2 + 全量基线重录 |
| 4 | `mc_store_view_build` | **O(格数)=chunks·24·4096**（1.57M 次 `mc_store_get`） | 顺序写镜像，但每格走完整 `get`（域检查+`last_chunk`+段间接） | 0（一次 VirtualAlloc） | 每格多次分支 | 可用（按段 `memcpy` 可向量化） | 无 | **可优化（A）** | ①**按段 `memcpy`**（空段跳过：镜像已清零）；②**零拷贝段指针表**（384×8 B）③共享页/按需映射 | ①16 ms → ~0.4 ms（**~40×**）②镜像 3.0 MiB → 0 B 拷贝 | ①输出字节不变，零风险；②需 store-view v2 + 段生命周期代际 |
| 5 | 事件打包 `x|z<<6|(y+64)<<12` + 环写 | O(1)/事件 | 32 B/记录，环 1,024 条 = 32 KiB | 0 | 无 | 无 | **每事件 2 次 load（1 acquire）+1 次 release** | **可优化（小）**；表示可更省但契约冻结 | ①**批量发布**（一次 commit 只 release 一次）②紧凑表示：`type(2b)+a(21b)+state(16b)+old(16b)=55b` → **8 B/条** | ①5~10 ns/事件（1,024 条 → 5~10 µs/tick）②环容量 4×（同内存 1,024→4,096） | ①环满语义需精确定义；②事件表示在 `events-v1/events-v2` 冻结 → 需 v3 |
| 6 | 注册表查找：`mc_reg_find_block` 二分 / `state_to_block` 表 / 混合进制反解 | 二分 O(log 1166)=11 次 `strcmp`；`state_to_block` **O(1)**；`mc_reg_state_of` O(∏props) | `kStateToBlock` 58 KiB（L2）；`kNames` 指针表 | 0 | 二分可预测性差（每层不同分支） | 无 | 无 | **可接受**（`find_block` 仅装载期按 palette 项调用，非逐格） | 名字→索引改**启动期一次建开放寻址哈希**（codegen 期亦可） | 装载期 +0.2~0.5 ms | 低（纯派生索引，可用自检断言） |
| 7 | 事件派发 `SimplePluginManager.call` / `McPluginManager.call` / `EventBus.call` | **O(n log n) 排序 + O(n) 反射，每事件** | 数组快照（每次新分配） | **每事件 2+ 次分配**：`toArray(new RegisteredHandler[0])`、TimSort 临时数组、**每监听器 `getParameterTypes()` 克隆数组**、`LinkedHashMap` 迭代器 | 反射调用不可内联 | 无（单线程） | 每事件 ≥2 次 `synchronized` 进出 + 计数 | **可优化（A）** | ①**注册期排序**（插入即有序 / 重建 `dispatchOrder[]`），`call` 零排序 ②`eventType` 已缓存（`McPluginManager:39`），基类仍克隆 → 统一 ③`Method.invoke`→`MethodHandle`/lambda 绑定 ④`EventBus` 换扁平数组 | **3~10×** 派发；**0 分配/事件**（1,024 事件/tick 省 ~2k 次分配） | 低（派发顺序不变，可断言） |
| 8 | 世界装载 `mc_world_load`（逐格 `mc_reg_state_of` + `canonical_block` + `intern_id`） | **O(格 × props × strcmp) + O(格) 字符串构造** | 每格都重新走注册表字符串表，命中率 0 | **每格 1 个 `std::string` + 2·props 个 `std::pair<string,string>` + `vector` + `unordered_map` 插入 ≈ 6~10 次堆分配 → 262,144 格 ≈ 1.5M~2.6M 次分配** | `strcmp` 命中位置不定 → 难预测 | 可批量（按 palette 项并行/向量化） | 无 | **可优化（A，本轮最大）** | **按 palette 项记忆化**：anvil 已把 palette 解析成 `pal[pi]`（`native/src/bridge/anvil.cpp:789-819`），逐格回调（`:856-863`）重复传同一 `keys/vals` → 在 `pal[pi]` 上先算 `stateId` 与 canonical id，逐格只做 1 次数组写 | **装载 0.40 s → ~0.10–0.12 s（3~4×，省 0.2–0.3 s）** | 极低（输出值完全相同；需保证 palette 项与格的映射一致，已有 `pv` 下标可用） |

**algoA = 4**（第 2、4、7、8 条）。

### 3.2 逐条说明与量化依据

#### 第 1 条 · 读路径 `getType()` → `StoreView.getState`（4.4–5.6 ns/op）：**已达最优**

- 读路径结构：接口分派 → `StoreView.isAttached()`（volatile 静态读）→ `addressOf()` 3 次 imul + 6 次域比较 → `Unsafe.getShort` → `materialOfState` 数组命中 → 返回引用。
- 单次读本质是 **一次依赖 load + 一次数组读**，`docs/C++优先准则与搬运度矩阵.md` §5.2 的"直接内存 + Unsafe ≈ 1 ns"已达成；4.4–5.6 ns 的余量主要是接口分派与算术。
- 可做的**微优化**（不计 algoA）：
  1. `StoreView` 布局把 `chunks_x/chunks_z` padding 成 2 的幂（镜像私有，可自由 padding）→ `chunkIndex = (czl<<kz)|cxl`，去掉一次 imul 与一次比较：约 **+5~10%**；
  2. `McBlock` 在构造期把 `addressOf()` 结果固化成 `final long addr`（坐标不可变）→ 同格重复读省掉全部算术：**+40~50%**（收益只对"同 Block 多次 getType"成立，如 `DemoPlugin`/`Probe` 的循环）；
  3. `isAttached()` 改为构造期快照（镜像静态存在，`Bootstrap.java:195` 之后不再变化），去掉每调用一次 volatile。
- **注意**：真正的读路径浪费不在 ns 级，而在 §2.2 A-3 的"读的是副本"——正确性风险远大于性能。

#### 第 2 条 · 写路径 `setType` → `mc_store_set`：**可优化（algoA）**

- 现状（`java/rt/src/com/mcchajian/rt/bukkit/McBlock.java:74-97`）：
  1 次 `new BlockPlaceEvent` → `pm.call(event)`（见第 7 条：排序+分配）→ `stateOfMaterial` → **JNI `storeSet`** → `StoreView.setState`（镜像第二份写）。
- **缺陷 D1（正确性，须立刻修）**：`McBlock.java:92` 丢弃了 `storeSet` 的返回值。`mc_store_set` 在**覆盖层满（`kOverlayCap`）**或越界时返回 0
  （`native/src/bridge/store.cpp:498-508`），此时写入被丢弃，但 `:93` 仍写镜像 → **镜像与 store 永久分叉**（`getType()` 永远读镜像 → 静默"丢写"且不可恢复）。
  当前 `kOverlayCap = 1024`（`native/src/bridge/store.cpp:70`）与事件环容量同为 1,024（`native/include/mcchajian/bridge/abi.h:18`）→
  **每 tick 写入硬上限 1,024 条**，超出即静默丢失。对"世界编辑/生成器/爆炸"类插件这是硬伤。
- **算法更优方案**：写路径已有 0 JNI 的成熟模式（`NativeBridge.java:69-98 submitUnsafe`：环 + release 发布）；
  把 store 覆盖层搬进桥内存、Java 直接 push（1 次 release/写），可去 **~30 ns/写**
  （`docs/contracts/store-set-jni-v1.md:28` 自述"每次写约 30 ns"）。10 万写/tick ≈ **3 ms/tick（6% 的 50 ms 预算）**，
  与 §5.2/§7「每调用一次 JNI 是反模式」一致。
- **契约张力**：`store-set-jni-v1.md:28` 声称"写操作是低频路径（每 tick 个位数），可接受"——该假设对真实插件生态不成立（WorldEdit 类操作 O(10^4~10^5) 写/tick），
  建议把"写频率假设"写进契约并给出反压语义（当前是**静默丢弃**，应至少计数 + 可观测，参照 `events_dropped`）。

#### 第 3 条 · `mc_store_hash` / `mc_world_string_hash`：**契约所限的最优（不计 algoA）**

- 访存问题（真实存在）：`native/src/bridge/store.cpp:599-601` 循环序是 `lz` 外层、`ly` 内层，而段内索引是 `(ly*16+lz)*16+lx` →
  **每 16 次访问跨 512 B**。当前单个 8 KiB 段可 L1 常驻（16 行 × 64 B = 1 KiB 活跃集），所以损失被 L1 吸收，但一旦段变大/缓存被挤，损失放大。
- 换序（`ly` 外 → `lz` 中 → `lx` 内）可得顺序访存 **+20~40%**；但 FNV 是位序敏感的，换序**改变哈希值**，而 `blockstring-v1.md:41-48` 已把"逐字节、index 升序、每格补 0x00"冻结 → 只能走契约 v2。
- `mc_world_string_hash`（`native/src/bridge/worldload.cpp:314-339`）：去重池 `g_strhash.pool` 的存在意味着 262,144 格只有 ~O(10^3) 个不同字符串，
  但实现仍**逐格重新折叠整个字符串**（平均 ~15 B → 每格 16 次乘法，总 ~4.2M 次串行乘法，≈ 4~7 ms）。
  改为"折叠 interned id 序列"可 **~15×**（0.26M 次乘法）；同样改变哈希值 → 契约 v2。
- 结论：当前实现**在冻结契约下已达最优**（4 次/字节乘法是 FNV-1a 的定义），故不记 algoA；两条加速路线写入"待契约 v2"清单。

#### 第 4 条 · `mc_store_view_build`（3.0 MiB 摊平）：**可优化（algoA）**

- 现状 `native/src/bridge/storeview.cpp:151-183`：对每一格调用 `mc_store_get(s, wx, wy, wz)`
  （域检查 + `store_find_chunk` + 段间接 + 空段判断），随后写 u16。位移估算：
  4×4 区块 × 24 段 × 4096 = **1,572,864 次** `mc_store_get`；实测单次 **10.18 ns/op**（debug，`--store-bench`）→ **≈ 16.0 ms**，
  且这是"每格一次函数调用、每格重复解析同坐标块/段"的 O(格数) 算法。
- **更优算法 1（零风险，字节完全一致）**：镜像由 `VirtualAlloc`/`mmap` 得到、**已全零**，等价于 air；因此空段不需要写。
  对每个**非空段**直接 `memcpy(sec_dst, ch->sections[sy], 8192)`。工作量 = 非空段数 × 8 KiB
  （本 fixture 16 段 = 128 KiB；满世界 4×4 区块最多 384 段 = 3.0 MiB）→ **~0.3–0.5 ms（~40×）**。
  注意需要"段内 local 顺序 == 镜像顺序"（`store.cpp:456-459` 与 `storeview.cpp:171-173` 一致，已核对：都是 `(ly*16+lz)*16+lx`）。
- **更优算法 2（零拷贝，需 store-view v2）**：不摊平，改发布 `chunks×24` 的**段指针表**（384 × 8 B = 3 KiB，随 `mc_store_attach` 增量更新）；
  Java 读 = 一次间接 load（`sec == 0 ? 0 : sec[local]`）。
  收益：镜像 3.0 MiB → 0（区块 4,096 时省 **768 MiB**）、构建 O(384) 而非 O(1.57M)、**彻底消除"第二份世界数据"**（同时解决 A-3 与 D1 分叉问题）。
  风险：段指针生命周期/代际（段按需 `new[]`、区块卸载）+ Java 读需 fencing（指针表须 release 发布）。
- 结论：算法 1 属**免费 40× 提速**（不计契约变更）→ **algoA**；算法 2 是 A-3 的推荐长期解。

#### 第 5 条 · 事件打包与环写：**可优化（小），表示更省但契约冻结**

- 表示：`store.cpp:537-539` 是 `a = x | z<<6 | (y+64)<<12`（21 bit 有效），`b = state`（16 bit），`reserved = oldState`（16 bit），
  加 `type`（2 bit 足够）→ **合计 55 bit 可装进一个 u64**；当前每条记录 32 B（`EventRing.java:36 RECORD_BYTES=32`）。
  紧凑化收益：环 1,024 条 32 KiB → 8 KiB（容量可 4× 而不增内存）、Java 每次 drain 4 次 load → 1 次。
  **但**记录格式在 `docs/contracts/events-v1.md`/`events-v2.md` 冻结 → 需 events-v3，故不计 algoA。
- 环写：`native/src/bridge/bridge.cpp:64-83` 每事件 **2 次 load（含 1 次 acquire 读 Java 水位）+ 1 次 release store**。
  一次 `mc_store_commit`（`store.cpp:519-543`）最多推 1,024 条 → 2,048 次 load + 1,024 次 release。批量发布（预检容量 → 写完 → 单次 release）
  可省 ~5~10 ns/事件（1,024 条 ≈ 5~10 µs/tick）。**但**环满语义会让"丢弃哪几条"改变 → 谨慎，故只列优化项。
- 另：`ev_capacity = 1,024` 与覆盖层 1,024 是**同一数量级**，意味着"一 tick 内的写入量"与"事件环容量"完全对齐，任一侧溢出都是静默丢弃。

#### 第 6 条 · 注册表查找：**可接受**

- `mc_reg_block_of_state`（`native/gen/block_registry.gen.cpp:4817-4820`）是 O(1) 展开表（29,671 × u16 = 58 KiB，L2 常驻）→ **已达最优**。
- `mc_reg_find_block`（`:4785-4803`）二分 11 层 × `strcmp`（~60–110 ns/次）。**调用频度只到 palette 项级**：
  `native/src/bridge/anvil.cpp:798` 每个 palette 项一次、`mc_store_load_region`/`mc_world_load` 各一次 → 数量级 O(10^3)，不是逐格。
  改为 codegen 期完美哈希或启动期建表可省 0.2–0.5 ms（整段装载 0.09 s 的 0.5%）→ **不值得算热点**，不作为缺陷。
- 混合进制反解：`mc_reg_state_props`（`native/src/bridge/regstate.cpp:167-214`）O(props≤7)，每个属性 1 次 `div/mod`（~20–26 cycle）。
  非热路径（仅 host CLI `--reg-reverse`/`--state-selftest` 调用，`native/src/host/main.cpp:187-230`）。若将来进 UI/网络序列化，
  建议改为"每方块预存 `num_values[]` 倒数的乘法取模"（省 ~15 cycle/属性）。
- **真正的隐患**在正向 `mc_reg_state_of`（`native/src/bridge/regstate.cpp:66-118`）：**每格**都要 `prop_count` 次
  `mc_reg_gen_prop_at` 函数调用 + 每属性 `n_keys × strcmp` + `num_values × strcmp`（`:87-105`）。它**本身实现不差**（O(∏props)），
  问题在**调用位置**（逐格而非逐 palette 项）→ 归入第 8 条。

#### 第 7 条 · 事件派发 `call`：**可优化（algoA）**

- `java/rt/src/org/bukkit/plugin/SimplePluginManager.java:112-147` 每事件：
  `handlers.toArray(new RegisteredHandler[0])`（**分配 + 复制**）→ `Arrays.sort`（**O(n log n)**，TimSort 运行临时数组）→
  逐监听器 `handler.method.getParameterTypes()[0]`（**每监听器每次克隆一个 `Class[]`**）→ `Method.invoke`（反射）。
- `java/rt/src/com/mcchajian/rt/bukkit/McPluginManager.java:132-169` 完整复制同一结构（`:139` `toArray`、`:142` `Arrays.sort`），
  仅多缓存了 `eventType`（`:39`）；`java/rt/src/com/mcchajian/rt/event/EventBus.java:51-62` 每事件分配 `LinkedHashMap` 迭代器。
- **可证明的更优算法**：
  1. 优先级+注册序是**注册期不变量**（`order` 单调递增，`:101-103`）→ 排序只需在 `registerEvents` 之后做一次，`call` 直接按索引遍历：
     排序开销 O(n log n)/事件 → **O(0)**；
  2. `eventType` 缓存在 handler 里（`McPluginManager:39` 已有），基类也照做 → 去掉 **n 次数组克隆/事件**；
  3. 派发句柄用 `MethodHandle`（`MethodHandles.lookup().unreflect` + `asType`，与 `UnsafeAccess` 已有做法同源）或注册期生成 `Consumer<Event>` → 反射降为直接调用；
  4. `EventBus` 用扁平 `Class[] + Consumer[]`（注册时重建）→ 零迭代器分配。
- **收益**：3~10×（1,024 事件/tick 时从 O(1k·log n) 排序 + ~2k 次分配 → 0 排序、0 分配）；**派发顺序完全不变**（稳定排序 + 单调 `order` 等价于"按 priority 分组后仍按注册序"）→ 零风险。
- 结论：**algoA**。

#### 第 8 条 · 世界装载：**可优化（algoA，本轮最大收益）**

- 现状链路：`anvil_visit_chunk` 已把 palette 解析成 `pal[pi]`（含 `block_index` 与 `keys/vals` 指针，`native/src/bridge/anvil.cpp:789-819`），
  然后**逐格**回调（`:849-866`），回调 `visit_block`（`native/src/bridge/worldload.cpp:172-211`）对**同一 palette 项**重复做：
  1. `mc_reg_state_of(block_index, keys, vals, n_props)`（`worldload.cpp:194`）→ 每属性 `strcmp` 扫描（见第 6 条）；
  2. `canonical_block(...)`（`worldload.cpp:208`）→ 构造 `std::string`（`reserve(64)` = **1 次堆分配**），
     并为每个属性 `std::pair<std::string,std::string>`（`worldload.cpp:118-125`，**2·props 次分配**），再 `stable_sort` + `strcmp`（`:129-133`）；
  3. `g_strhash.intern_id(canon)`（`worldload.cpp:209`）→ 对整串做哈希 + `unordered_map` 查找（插入时再分配）。
  ⇒ **每格 6~10 次堆分配 + 一次字符串排序**，共 262,144 格 → **约 1.5M–2.6M 次分配 + 262,144 次排序**，全部产出的是**同一个字符串**（palette 项常量）。
- **实测（只读）**：同 16 区块，`--load-world` **0.39/0.40/0.43 s**；对照 `--store-load`（同 16 区块、无 canonical/intern，仅 `mc_reg_state_of`）**0.09/0.09/0.10 s**。
  差 ≈ **0.31 s**，其中约 0.05–0.10 s 属"多解析 4 倍段数"的 inflate/NBT 差异，其余 **0.20–0.30 s ≈ 0.8–1.2 µs/格** 就是这条链路的成本
  （与 6~10 次分配 + 排序的量级完全吻合）。
- **可证明更优算法（免费，输出逐字节不变）**：
  1. 在 `pal[pi]` 上**先算一次** `state = mc_reg_state_of(...)` 与 `cell_id = intern_id(canonical_block(...))`；
  2. 逐格只用 `pal[pv]` 的两个整数（`:856-863` 已经在算 `pv`）→ 每格退化成本 = 2 次数组写；
  3. 若还要缓存跨区块重复：`state_cell_id[65536]` 惰性记忆化表（state 唯一决定 canonical 串，29,671 个可能值）。
  工作量从 262,144 次降到 **palette 项数（本 fixture ~1k，满世界 ≤ 12k）** 次 → **装载 0.40 s → ~0.10–0.12 s（3~4×）**，并把 262,144 次 `stable_sort` 归零。
- **风险**：极低。输出（`blocks[]`、`cell_ids[]`、`mc_world_hash`、`mc_world_string_hash`）**完全不变**：
  canonical 串只依赖 palette 项，`intern_id` 的 id 分配顺序取决于"首次见到该串的格序"，而记忆化后首次见到仍来自同一次 palette 展开顺序——
  需在实现时**保持首次 intern 的先后**（按 palette 项首次出现顺序预热即可，已由 `pal[]` 的构造顺序保证）。
- 结论：**algoA**，建议下一轮优先实现（纯收益、零行为变化）。

### 3.3 平行结论（不进 8 条表，但属热路径观察）

| 观察 | 位置 | 判据 | 建议 |
| --- | --- | --- | --- |
| `McWorld.getBlockAt` 每次 new 一个 `McBlock` | `java/rt/src/com/mcchajian/rt/bukkit/McWorld.java:64-65` | 每格 API 调用 1 次分配（~16 B）；插件遍历区块时 O(10^4~10^5) 次/tick | 可做"坐标可变的复用句柄"，但 Bukkit 允许插件持有 `Block` 引用 → **不建议**（语义风险），仅记录 |
| `WorldView.getState` 覆盖层线性回溯 | `java/rt/src/com/mcchajian/rt/WorldView.java:200-214` | O(pending) 每读，pending 上限 4,096 → 最坏 4,096 次比较/读 | 该路径在 attach 模式已 `retire()`（`:161-163`）；非 attach 模式 pending 很小 → 可接受；**随 64³ 一并删除** |
| 事件环容量 = 覆盖层容量 = 1,024 | `native/include/mcchajian/bridge/abi.h:17-18` | 写入/事件上限按 tick 硬封顶 1,024 | 与第 5 条紧凑表示合并升级；短期至少把 `events_dropped` 之外的"写丢弃"也暴露计数 |
| 启动期无条件跑 2 次 1.2M 次基准 | `java/rt/src/com/mcchajian/rt/Bootstrap.java:234`、`:372-391` | 每次启动 ~10 ms 的固定开销（生产启动也跑） | 用 `mcchajian.probe=0` 或闸门包住（当前 `runHoldBenchmark` 未受闸门控制） |

---

## 4. 代码占比

### 4.1 口径

```
C++   = native/**（*.cpp+*.h+*.c，含 gen/**）∖ native/third_party/miniz（vendored 压缩库 9,511 行）
Java  = java/**（*.java）∖ */build/**（构建产物 .class 不计）
其它  = scripts/**（*.ps1 + *.sh）+ tools/**（*.java/*.py 源，∖ out/**、∖ tools/codegen/gen-api 的 34,944 行上游 API vendored 源）
```

| 语言 | 归入行数 | 明细 |
| --- | --- | --- |
| **C++** | **14,498** | `native/gen/block_registry.gen.cpp` 8,490（**58.6% 为生成码**）+ `native/src/**` 5,718 + `native/include/**` 290 |
| **Java** | **10,422** | `com/mcchajian/**` 9,188 + `org/bukkit/**` 734 + `java/demo/**` 500 |
| **其它** | **12,595** | `scripts/**` 10,923（32 个 `.ps1` + 1 `.sh`）+ `tools/codegen/src` 1,068 + `tools/regigen` 604 |
| （不计入） | 44,455 | `native/third_party/miniz` 9,511 + `tools/codegen/gen-api` 34,944（均为 vendored/上游） |

### 4.2 比值

```
AUDIT ratio = 14,498 : 10,422 : 12,595
            = 38.6%  : 27.8%  : 33.6%（占三者总和 37,515）
              （以 C++=100 归一：100 : 71.9 : 86.9）
```

### 4.3 Java 内部构成（判断 §6.3 门禁是否"结构性"而非"逻辑性"越界）

| Java 分块 | 行数 | 性质 |
| --- | --- | --- |
| API 对象壳（`McPlayer` 2,921 + `McEntity` 1,177 + `McWorld` 435 + `McServer` 36 + `org/bukkit/**` 734） | **5,303** | L2 必留（419+ 方法的默认返回） |
| 注册表镜像（`BlockRegistry`） | **1,810** | **A 级待搬**（§2.1 A-1/A-2） |
| 运行时支撑（`Bootstrap` 736 + `BukkitBridge` 327 + `WorldView` 323 + `StoreView` 265 + `UnsafeAccess` 220 + `EventRing` 186 + `McPluginManager` 185 + `NativeBridge` 107 + `McBlock` 108 + `BridgeLayout` 47 + 事件对象 151） | **2,655** | 混合（含 B-1~B-4） |
| 测试插件/探针（`demo/**` 500 + `EntityProbe` 154） | **654** | C |
| **小计（与 `wc -l` 实测一致）** | **10,422** | 5,303 + 1,810 + 2,655 + 654 |

**§6.3 门禁状态（必须记录）**：以 C+++Java 为分母，**C++ 58.2% / Java 41.8%**，
既低于 §1 目标「C++ 占比 ≥ 75–85%」，也高于 §6.3 的「Java > 30% → 阻断」线。
若剔除 5,303 行纯 API 默认实现与 8,490 行生成 C++ 的对称影响，**"手写逻辑"侧 C++ 6,008 vs Java 10,422**——
说明当前 Java 行数主要由 API 壳与注册表镜像贡献，**A-1/A-2（-1,810 行）落地后 Java ≈ 8,612**，
门禁仍在阻断区上方。建议 §6.3 门禁明确"是否把 L2 API 壳/生成码计入分母"，否则该门禁永远亮红灯、失去信号价值。

---

## 5. 本轮已知豁免（B 级书面理由）

> 规则：B 级 = 违反白名单/§6.2，但迁移依赖**尚不存在的 C++ 子系统**或**冻结契约升版**。豁免**仅本轮有效**，须在对应契约/交付记录中登记。

| ID | 豁免对象 | 书面理由 | 到期条件 |
| --- | --- | --- | --- |
| **B-1** | `BukkitBridge.java:40` `Material[29671]` | ① 这是**纯函数**记忆化（stateId → Material），映射无状态、无分支决策、永不错值（state 空间只 29,671）；② 去掉它需每次 `getType()` 走一次 JNI 取名字，直接违反 §5.2（JNI ~20–40 ns vs 读路径目标 ≤ 50 ns/op）与 §7「每调用一次 JNI」反模式；③ 它是 `getType()` 4.4–5.6 ns/op 达标的前提。**结论：以现状保留，A-2 落地后此表可用 `mc_reg_block_name` 惰性填充同样一次。** | 注册表迁 C++（A-2）完成后复核是否可缩为 `byte[] state→blockIndex`（58 KiB → 29 KiB） |
| **B-2** | `WorldView.java:279-305` `probeCommit` / `:311-322` `probeResetInitial` | ① 仅探针使用：`probeCommit` 的文档注释明确"生产路径不使用：正常提交由 C++ 在 begin_tick 完成"，全仓唯一调用方是 `java/demo/src/com/mcchajian/demo/WorldProbe.java:81`（滚动覆盖层水位以验证 10,000 条读己之写）；`probeResetInitial` 由同文件 `:112` 调用以恢复夹具；② 它们是 C++ `mc_store_commit`/`world_init` 的**第二实现**，但目的正是"在首个 tick 之前同步复现 C++ 语义以验证读己之写"，删除会丢掉该断言能力。**代价**：需先在 C++ 暴露 `mc_world_probe_commit()`/`mc_world_reset_initial()` 才能搬。 | `docs/contracts/retire-64cube-v1.md` 的 64³ 整体退役落地时**随类删除**（届时不豁免） |
| **B-3** | `Bootstrap.java:306-329` `runStoreCrosscheck` | ① 启动期一次性自检（262,144 格），不在 tick 路径；② C++ 已有 `mc_store_crosscheck`（`store.cpp:627-692`），但**双实现互证**是当前的验证策略（Java 侧读的是镜像路径，C++ 侧读的是 `mc_store_get`）——若改为调 C++ 就退化为"同一实现自证"，验证价值下降。**代价**：需设计"镜像 vs store"的跨实现断言在 C++ 内完成（读镜像指针 + 读 store 段）。 | store-view v2（段指针表）落地后：镜像侧读与 store 侧读同源，此双写交叉校验失去意义 → 搬入 C++ 或删除 |
| **B-4** | `McPluginManager.java:132-169` 与 `SimplePluginManager.java:112-147` 重复派发 | ① 事件派发**必须**在 Java（§6.1 事件桥）；② 重复的根因是基类位于"只读的 `org/bukkit/**`"，本轮只能以子类覆盖修补（`McPluginManager.java:28-32` 已记录该裁决）；③ 两者语义已一致（`eventType` 过滤 + 稳定排序 + 异常计数）。**结论**：不是"逻辑该搬 C++"，而是"同一语言内重复"，待契约升版（`bukkit-event-subset-v4`）时合并为一处。 | `org/bukkit/**` 解除只读或事件子集契约升版 |

**不予豁免的 A 项**：A-1/A-2（注册表镜像，C++ API 已全备）、A-3（世界数据镜像，§5.1 正面对冲 + 已知一致性缺口）、A-4（战斗计算，§6.2 绝对禁令）。
A-4 虽依赖 D 域实体内核（成本高），但禁令是绝对的，故**不给豁免**，只给修复依赖排序（见 §6）。

---

## 6. 最值得先修的三条（建议实现方顺序）

1. **世界装载按 palette 项记忆化（§3 第 8 条 / algoA）** — `native/src/bridge/worldload.cpp:172-211` + `native/src/bridge/anvil.cpp:856-863`。
   **纯收益、输出逐字节不变**：装载 0.40 s → ~0.10–0.12 s（实测对照差值 0.31 s），消灭 ~1.5M–2.6M 次堆分配与 262,144 次 `stable_sort`。
   风险最低、收益最大，先做它。
2. **`McBlock.setType` 的静默丢写与逐次 JNI（§3 第 2 条 / algoA + 缺陷 D1）** — `java/rt/src/com/mcchajian/rt/bukkit/McBlock.java:92-93`、`native/src/bridge/store.cpp:498-508`。
   立刻可做的**正确性修复**：检查 `storeSet` 返回值；失败时回退（而不是只写镜像）并把丢弃计数暴露出来（对齐 `events_dropped`）。
   随后按 `NativeBridge.submitUnsafe` 的既有模式把写路径改为共享内存环（0 JNI），并同步解掉 1,024/tick 硬上限。
3. **世界数据去重：镜像 → 段指针表 + 注册表回 C++（§2.1 A-3 / A-1 / A-2 + §3 第 4 条）** —
   `native/src/bridge/storeview.cpp:151-183` → 发布 `chunks×24` 段指针表（384×8 B，`store-view-v2`）；Java `StoreView.getState` 变一次间接；
   同时删 `BlockRegistry` 的 8 张表与二分，改 `mc_reg_block_of_state` + `name→Material` 惰性缓存。
   收益：**消除"世界数据第二份"**（3.0 MiB→0，4,096 区块时省 768 MiB）、消除镜像与 store 永久分叉的可能、Java −1,810 行。

紧随其后（低成本）：**事件派发注册期排序 + 缓存 `Class` + `MethodHandle`**（§3 第 7 条，3~10×、零分配/事件、语义不变）。

---

## 7. 审计方法与可复现性声明

- 本报告所有 `文件:行` 均在**打开文件后**确认（`native/gen/block_registry.gen.cpp` 逐段核对 `kStateToBlock:3534`、`mc_reg_find_block:4785-4803`、
  `mc_reg_block_of_state:4817-4820`；`storeview.cpp` 全文件；`worldload.cpp` 全文件；`store.cpp:400-560,576-720`；`regstate.cpp:55-214`；
  `anvil.cpp:770-870`；`bridge.cpp:60-119`；`SimplePluginManager.java` 全文件；`McPluginManager.java` 全文件；`EventBus.java` 全文件；
  `StoreView.java` 全文件；`WorldView.java` 全文件；`BlockRegistry.java:1-40,1690-1810`；`Bootstrap.java:175-244,280-400,470-560`；`McBlock.java` 全文件；
  `McEntity.java:60-190`；`BukkitBridge.java:1-200`；`NativeBridge.java` 全文件；`BridgeLayout.java` 全文件；`UnsafeAccess.java:1-120`）。
- 实测命令均为**只读**（`--load-world` / `--store-load` / `--store-bench` / `--anvil`），未修改仓库任何文件；
  本报告是唯一写入（`docs/audits/2026-12-09-cpp-priority.md`，属授予写域）。
- 局限：① benchmark 为 **debug** 构建，绝对值偏大，只用于同构建内相对比较；② 世界装载对照（`--load-world` vs `--store-load`）
  存在"解析段数 4 倍"的混杂因素，已按 0.05–0.10 s 扣除后给出 0.20–0.30 s 的保守区间；③ `mc_store_hash` 的循环换序收益（+20~40%）为
  基于访存模式的推断，**未实测**（换序会改变哈希值，不能在不升契约的前提下做 A/B 对照）。

---

## 8. 待实现方回填的契约/文档动作

| 动作 | 位置 |
| --- | --- |
| 记录"写频率假设"并给出反压语义（静默丢弃 → 可观测计数） | `docs/contracts/store-set-jni-v1.md:28`、`:40`（待决问题） |
| `store-view-v2`：段指针表或按段 `memcpy` + 镜像刷新语义 | `docs/contracts/store-view-v1.md` |
| `events-v3`（可选）：紧凑 8 B 记录 / 批量发布 | `docs/contracts/events-v1.md`、`events-v2.md` |
| `blockstring-v2`（可选）：id 序列哈希（~15×） | `docs/contracts/blockstring-v1.md:41-48` |
| §6.3 门禁分母口径（是否计入 L2 API 壳与生成码） | `docs/C++优先准则与搬运度矩阵.md` §6.3 |

---

AUDIT RESULT: FAIL (A=4 B=4 C=19 algoA=4 ratio=14498:10422:12595)
