# Astrium 原生 C++ 生态：支持规划与三生态对比

> 版本：v0.1 · 2026-12-10 · 仓库：`J:\MC-chajian`（AstriumCore / McChajian）
> 范围：**只做规划与对比**，不改代码；本文所有"已实现"均有仓库证据，"未实现"明确标注。
> 关联文档：`docs/性能横向对比.md`、`docs/C++优先准则与搬运度矩阵.md`、`docs/三方同时装载-完整兼容实现计划.md`、`docs/真实可用服务端-四柱计划.md`、`docs/多核路线图.md`。

---

## 0. 一页纸摘要

### 0.1 一句话

> **Astrium 原生 C++ 插件生态不是"又一个 Bukkit"，而是三层生态里的第一层：它提供 Bukkit / Fabric / Forge 在结构上永远给不了的"零边界 + 无 GC + 真并行 + 跨语言"执行模型。**

### 0.2 三层生态（本规划的落点）

```
┌────────────────────────────────────────────────────────────────────────┐
│ L4  SDK / 工具链：模板、包管理、调试器、profiling、文档站（规划）        │
├────────────────────────────────────────────────────────────────────────┤
│ 第一层  Astrium 原生（稳定 C ABI，DLL/SO）  ← 主推：性能与能力上限最高  │
├────────────────────────────────────────────────────────────────────────┤
│ 第二层  Bukkit 插件（JVM，jar）             ← 兼容存量生态，按需懒加载  │
│ 第三层  Fabric / Forge 模组（影子层 + Mixin）← 兼容存量生态，按需懒加载 │
├────────────────────────────────────────────────────────────────────────┤
│ 统一事件总线（跨生态优先级 / 取消 / 线程亲和）—— 规划中                 │
├────────────────────────────────────────────────────────────────────────┤
│ C++ 权威核心：世界数据 / tick / 网络 774 / 注册表 / 实体池 / 事件环      │
└────────────────────────────────────────────────────────────────────────┘
```

三层是**并存**关系，不是替代关系：原生层负责"做到兼容层做不到的事"，两个兼容层负责"把现有生态接进来"。兼容层是市场通道，原生层是能力上限。

### 0.3 关键数字（全部标注口径）

| 指标 | 数值 | 口径 / 来源 |
| --- | --- | --- |
| Bukkit 插件 API 调用（跨 JNI） | **~90 ns/次** | **任务给定的外部基线**，见 `native/src/astrium/bench.cpp` 常量 `kJniBaselineNs = 90.0`；不是本仓库复测值 |
| 影子层 + 分发表调用 | **~75 ns/次** | 同上，`kShadowBaselineNs = 75.0`（外部基线） |
| **原生 ABI 目标** | **2–5 ns/次** | `native/include/astrium/plugin.h` 头注释设计目标；**尚未发布实测**（🚧） |
| 方块读（C++ 权威，0 JNI） | **4.10 ns** | `docs/C++优先准则与搬运度矩阵.md` §8.3；审计复测 4.83 / 4.90 / 6.81 ns（`docs/audits/2026-12-10-round16.md` §2.3） |
| 方块写（Java 直写段 + 通知环） | **8.84–10.52 ns**（旧路径 ~90 ns） | `docs/第16轮-交付记录.md` §3；round-16 中位 10.16 ns/op |
| 纯 JNI 往返 | **7.6–8.0 ns** | `docs/audits/2026-12-10-round15.md` §2.3（8.37 / 8.14 / 8.03 ns） |
| Java 侧事件派发 | **29.5 ns/事件，0 分配** | `docs/性能横向对比.md` §2；`docs/语言归属与开销量化.md` §2.3 |
| 实体生命值读（0 JNI） | **2.7–3.2 ns**（另一轮 1.3–2.6 ns） | `docs/当前完成度与差距评估.md` §一；`docs/阶段实现计划.md` 第 9 轮 |
| 区块装载吞吐 | 225 区块 0.28–0.32 s ≈ **800 chunks/s**（Debug /Od） | `docs/性能横向对比.md` §2、§4.1 |
| 多核区块装载 | 8 线程 **1.88×**（Release） | `docs/第18轮-交付记录.md` §1（16.8 ms vs 31.6 ms） |
| 影子分发表 | **2281 项，9 项有 C++ 实现** | `tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h`（表头注释 entries: 2281） |
| 注册表 | 1,166 方块 / 29,671 状态 | `docs/当前完成度与差距评估.md` §一 |
| JVM 常驻成本 | **+58.3 MB RSS**；JVM 创建 +54 ms；Java 初始化 ~250–401 ms（原文两种口径：401 ms 为单阶段、~250 ms 为合计，占启动 49%） | `docs/语言归属与开销量化.md` §2.1–2.2 |

### 0.4 最关键的五项 ⭐ 优势（细节见 §4）

| # | 优势 | 一句话理由 | 状态 |
| --- | --- | --- | --- |
| ⭐1 | **0 JNI 数据路径** | 插件直接拿 C++ 权威内存的指针，方块读 4–6 ns；JVM 插件每一次真正碰数据都要过 JNI 或对象模型 | 部分已实现（宿主侧）/ ABI 侧 🚧 |
| ⭐2 | **无 GC 停顿** | 原生插件路径上没有任何托管堆；事件是栈上 POD，不产生可回收对象 | 设计成立 / 需 P1 验收 |
| ⭐3 | **真多线程世界访问** | C++ 拥有数据与线程，世界读可并行；Folia 的区域线程也只允许区域内访问、跨区域仍需同步，模组直接假设单线程 | 部分已实现（区块并行）/ 插件 API 🚧 |
| ⭐4 | **同进程跨语言 ABI** | 纯 C ABI：C / C++ / Rust / Zig 直接链接；JVM 三大生态的"插件"只能是 JVM 语言 | 头文件已落地 / 未验证 Rust/Zig 🚧 |
| ⭐5 | **热重载与崩溃隔离（模块级）** | DLL 可以真的卸载再装；Java 插件 `/reload` 泄漏，Fabric/Forge 模组根本不支持卸载 | 机制已实现 / 安全验收 🚧 |

### 0.5 本文不吹的牛（先写清楚）

- 原生 ABI 的 2–5 ns 是**设计目标**，当前只有头文件、宿主加载器与基准工具，**没有发布级实测**。
- 我们没有 mob AI / 寻路 / 碰撞 / 光照 / 红石 / 结构 / 流体；这些是三大生态**比我们强**的地方（§3.13 专门列）。
- 热重载、SEH 崩溃隔离目前是**机制存在、验收未做**，不能对用户承诺"热重载 100% 安全"。
- 跨平台只验证了 Windows x64；Linux 分支在代码里有（`#if defined(_WIN32)` / `dlopen`），但**没有跑过**。
- 我们不宣称"服务器整体比 Paper 快"——没有同工作负载基准（`docs/性能横向对比.md` §0 已自我否决过这个宣称）。

---

## 1. 定位与核心论点

### 1.1 问题不是"兼容层够不够"

一个常见的错误提问是：

> "你们已经有 Bukkit 兼容层、Fabric/Forge 兼容层了，为什么还要自己的原生生态？"

这个提问假设**兼容层是能力上限**，原生生态只是"另一种写法"。事实相反：

| 提问方式 | 隐含假设 | 结论 |
| --- | --- | --- |
| 兼容层够不够？ | 只要 API 覆盖够全，三种插件就能做到同样的事 | ❌ 错：**执行模型**不同，不是 API 覆盖面问题 |
| 有没有兼容层永远做不到的事？ | 找到结构性差异，才有做原生层的必要 | ✅ 对：本文 §4 给出 14 项 |

**判断标准只有一条**：能不能做到"兼容层无论怎么优化都做不到"的事。做不到的事不存在，就不该做原生层；存在，就必须做，否则等于把自己的能力上限锁死在别人的执行模型里。

### 1.2 三类结构性上限（不是性能问题，是定义问题）

#### 上限 A：调用边界的成本下限

JVM 插件调用宿主能力的路径是：

```
Java 插件 → Java API 壳 → JNI（或 MethodHandle / FFM）→ C++ 实现 → 返回值封送 → Java
```

纯 JNI 往返本仓库实测 **7.6–8.0 ns**（`docs/audits/2026-12-10-round15.md` §2.3），而"Bukkit 插件一次典型 API 调用"的任务口径是 **~90 ns**（Java 壳 + 参数校验 + 语义提交一起算）。这 90 ns 里有一部分**可以优化**（缓存、批量化、减少跨界），但有三件事**不可能消失**：

1. **跨语言边界本身**（哪怕 8 ns，也是原生调用的 2–4 倍）；
2. **Java 对象模型**（`Location`、`Block`、`ItemStack`、事件对象，都是堆对象，要么分配要么复用，复用的代价是缓存失效与线程限制）；
3. **封送**（`String`、`List`、数组、`Object` 跨边界必须转换，这是语义要求，不是实现细节）。

原生 ABI 的调用是：

```
C++ 插件 → 函数指针 → 宿主实现 → 返回值（POD，寄存器）
```

**整条路径没有边界**——因为插件本来就在同一个地址空间、同一套 C ABI 里。目标 2–5 ns 的意思不是"比 90 ns 快 20 倍"，而是**这类开销在原生生态里根本不存在**。

#### 上限 B：数据归属

- Bukkit 插件操作的是 Java 侧的世界视图；真正的世界数据在 NMS 对象里（Paper）或我们的 C++ store 里（本工程）。
- Fabric/Forge 模组操作的是 Java 堆里的 `Level` / `ServerLevel` 对象，方块状态、区块、实体都在 Java 堆上。
- 我们的 C++ store 是**权威内存**：连续 u16 数组 + 3 KiB 段指针表，Java 侧靠 `Unsafe` 直读（读路径 0 JNI，4–6 ns）。

**关键差别**：JVM 插件永远拿不到"指向权威数据的裸指针 + 稳定布局"这件事。它要么拷贝，要么经对象包装，要么用 JNI 每次取一个字段。**数据归属决定了内存、并发、零拷贝的上限，不是写多少 API 能弥补的。**

#### 上限 C：执行模型

| 执行模型约束 | Bukkit | Fabric | Forge | 原生 ABI |
| --- | --- | --- | --- | --- |
| 插件代码运行在 JVM 里 | 是 | 是 | 是 | **否** |
| 受 GC 影响 | 是 | 是 | 是 | **否**（插件路径） |
| 主线程 tick 模型 | 是（Folia 有区域线程，但绝大多数插件不支持） | 是 | 是 | **否**（可定义阶段与并行域） |
| 可以被真正卸载 | 否（`/reload` 泄漏） | 否 | 否 | **是（DLL 卸载）** |
| 可以用 C/Rust/Zig 写 | 否 | 否 | 否（JNI 只是库，不是插件模型） | **是** |
| 可以直接持有权威内存指针 | 否 | 否 | 否 | **是** |
| 可以决定自身线程 | 否 | 否 | 否 | **是**（API 允许后） |

数据来源：`docs/三方同时装载-完整兼容实现计划.md` §1–§2；`docs/C++优先准则与搬运度矩阵.md` §8；Folia/Paper 公开文档。上表不是"谁好谁坏"，是**四个不同的工程形态**。

### 1.3 兼容层什么时候够、什么时候不够

做原生层不等于否定兼容层。正确的分工：

| 需求 | 用哪层 | 理由 |
| --- | --- | --- |
| 跑一个现成 Bukkit 插件（Essentials 子集、WorldEdit 小操作） | 第二层 | 存量生态、零迁移成本；性能不是第一矛盾 |
| 跑一个现成 Fabric/Forge 模组（改玩法、加内容） | 第三层 | 模组绑定 vanilla Java 内部，只能靠影子层 + Mixin |
| 高频世界读写 / 大量实体扫描 / 批量方块操作 | **第一层** | 90 ns vs 2–5 ns 的边界差，在热路径上是数量级 |
| 需要真并行（多线程世界访问、区域 tick） | **第一层** | 第二/三层的执行模型不允许 |
| 需要极低延迟确定性（反作弊、回放、实时同步） | **第一层** | 无 GC、可固定 tick |
| 需要把已有 C/C++/Rust 库直接链进服务端 | **第一层** | C ABI 直接链接，JVM 侧只能 JNI 包装 |
| 需要跨语言团队（C++ 引擎团队 + Java 业务团队） | **第一层 + 第二层** | 各自用熟悉的语言，事件总线互通 |

**决策规则（写进文档，避免以后争论）**：

> 如果一个需求**只在插件内部逻辑**（读配置、发消息、简单事件回调），走兼容层；
> 如果一个需求**每次 tick 要做、或者每次玩家操作要做、或者要碰世界数据**，走原生层。
> 判据不是"能不能兼容"，而是"这条路径上有没有跨语言边界"。

### 1.4 与既有文档的关系（避免重复与自相矛盾）

| 既有文档 | 它说了什么 | 本文如何接续 |
| --- | --- | --- |
| `docs/三生态共存不可能三角.md` | 早期结论：C++ 核心 + Bukkit + 模组三者同时**全量保真**不成立 | 本文修正为"**分层保真**"：原生层保真最高，兼容层按需降级；技术上通过影子层 + 统一加载器共存（`docs/三方同时装载-完整兼容实现计划.md`），但**每层有明确的能力上限**，不能把兼容层当第一层用 |
| `docs/三方同时装载-完整兼容实现计划.md` | 给出三命名空间影子层 + 统一 Mixin 管线的可行路径 | 本文负责"第一层"——原生 ABI；并定义三层之间的事件总线与互操作边界（§7） |
| `docs/C++优先准则与搬运度矩阵.md` | "让边界根本不存在"的判据 | 本文把该判据延伸到**插件生态**：不只是 Java 与 C++ 之间无边界，插件与宿主之间也无边界 |
| `docs/性能横向对比.md` | 明确拒绝"比 Paper 快"的宣称 | 本文沿用其口径纪律：不拿单点原语冒充整机性能（§9） |
| `docs/真实可用服务端-四柱计划.md` | 网络/插件/事件/玩法四柱的缺口 | 本文的 P1–P6 与四柱并行，不替代四柱 |
| `docs/多核路线图.md` | M1–M5 多核计划 | 本文 P4 消费 M2/M3，P5 依赖 M4 的区域模型（若做） |

### 1.5 本规划成立的三个前提

1. **C++ 宿主继续权威**：世界数据、tick、网络、注册表在 C++ 侧（当前事实，见 §2）。
2. **兼容层继续存在**：不要求用户迁移；原生层是"新能力"，不是"唯一入口"。
3. **ABI 可以被冻结**：v1 冻结后只做加法；否则生态无法积累（§8.2 给承诺）。

### 1.6 读者与不适用范围

- 读者：架构决策者（判断要不要投入）、插件作者（判断值不值得写原生插件）、兼容层维护者（判断边界在哪）。
- 不适用：想找"如何重写 NMS"的人（本规划明确不做，§8.1）；想找"原生插件性能实测"的人（还没有，§2.2/§9 说明为什么不编数字）。

---

## 2. 事实基线：已实现 / 在研 / 未实现

> 规划必须建立在事实之上。本节把"当前仓库里真实存在的东西"和"计划中的东西"分开写。
> 状态图例：✅ 已实现且有实测或门禁证据；🟡 有机制但未验收/未接通；🚧 在研或规划；❌ 未实现。

### 2.1 已实现（有仓库证据）

| 能力 | 状态 | 证据 |
| --- | --- | --- |
| C++ 宿主 + 嵌入 JVM | ✅ | `native/src/host/jvm_host.cpp`；启动横幅 `[astrium] AstriumCore v0.17.0 (debug) — C++ host + embedded JVM`（`build/tmp/_astrium_baseline_stdout.txt`） |
| 世界数据 C++ 权威（Anvil 读/写） | ✅ | `native/src/bridge/anvil.cpp`；往返哈希逐位相等（`docs/第11轮-交付记录.md`） |
| store 段指针表 + 0-JNI 直读 | ✅ | `native/src/bridge/storeview.{h,cpp}`；`docs/contracts/store-view-v2.md`；读 4–6 ns |
| 事件环 C++ ↔ Java（epoch + QSBR） | ✅ | `native/src/bridge/storeview.h` §R3 注释；QSBR 读者进入/离开、retire 列表；`docs/contracts/events-v2.md` |
| 影子层（三命名空间 NMS 类 + Mixin） | ✅ | 生成物 406 类 / 2281 方法（`tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h`）；`java/rt/src/com/mcchajian/rt/mixin/` |
| C 类方法分发表 | ✅ | 2281 项，9 项有 C++ handler，其余显式抛 `UnsupportedOperationException`（表头注释 + 计数） |
| 引用槽 / 引用参数 ABI | ✅ | `docs/contracts/bridge-abi-v1.md`、`handle-unify-v1.md` |
| Bukkit 插件加载 | ✅ | `java/rt/src/com/mcchajian/rt/plugin/PluginLoader.java`（731 行）：C++ 扫 jar 解析 `plugin.yml` → Java `URLClassLoader` → 依赖拓扑 → `onLoad` → `@EventHandler` 注册 → `onEnable` → 逆序 `onDisable`；`fixtures`/`plugins/DemoGradle.jar` |
| Fabric/Forge 模组加载 | ✅ | `java/rt/src/com/mcchajian/rt/mod/ModLoader.java`（934 行）：`fabric.mod.json` / `META-INF/mods.toml` / `META-INF/neoforge.mods.toml` → 依赖 → Mixin 注册 → 入口点 |
| Mixin 变换管线 | ✅（子集） | `MixinRegistry` / `MixinTransformer` / `ShadowClassLoader`；支持 `@Inject` + `@ModifyVariable` 的常用形态；`@Redirect`/`@Overwrite`/`@ModifyArg`/`@ModifyConstant` 等显式抛 `UnsupportedMixinFeatureException`（`MixinScanner.java`） |
| 兼容层懒加载（能力注册表） | ✅ | `java/rt/src/com/mcchajian/rt/capability/CapabilityRegistry.java`；无请求时零激活、零日志；`native/src/host/main.cpp` §"兼容层懒加载"（影子树/ASM 按需进 classpath） |
| 网络（协议 774 / 1.21.11） | ✅ | `native/src/net/`：`handshake` / `login` / `status` / `join_game` / `chunk_packet` / `play_state`（含移动包解析）/ `config_state`；版本事实见 `docs/三方同时装载-完整兼容实现计划.md` 附录（1.21.11 = 774） |
| 多核区块装载/写回（M1） | ✅ | `native/src/bridge/threadpool.{h,cpp}`；8 线程 1.88×（`docs/第18轮-交付记录.md`） |
| 统一共享内存布局清单（MCLAYOUT） | ✅ | `native/src/bridge/layout.{h,cpp}`；8 个区域描述符；`--shm-report` |

### 2.2 在研：Astrium 原生 C++ 插件 ABI（P1）

**当前真实状态：加载器骨架已存在，ABI 未冻结，没有发布级实测。** 证据：

| 组件 | 文件 | 现状 |
| --- | --- | --- |
| ABI 头文件 | `native/include/astrium/plugin.h`（208 行） | ABI v1 草案：3 个必需导出、5 类事件、7 个宿主函数；纯 C、无 STL/RTTI/异常 |
| 宿主加载器 | `native/src/astrium/host.cpp`（879 行）+ `host.h` | 目录扫描 → `LoadLibrary` → 导出解析 → ABI 校验 → init/enable → 分桶派发 → 逆序 disable → `FreeLibrary`；`astrium_host_reload` 已实现 |
| 基准工具 | `native/src/astrium/bench.cpp`（158 行） | `--astrium-bench`：空桶地板、1/8 合成订阅者、真实 DLL 订阅者、`block_get`、与外部基线比值；外部基线 90 ns / 75 ns 是**任务给定值**，代码注释已声明 |
| 宿主接线 | `native/src/host/main.cpp`（第 21 轮） | `--astrium-plugins <dir>`、`--astrium-demo`、`--astrium-bench`；`--astrium-bench` 明确不需要 JVM |
| 实测输出 | **无** | 尚未在 `build/ci-logs/` 或 `docs/` 留下 ABI 派发数字 → 本文一律标 🚧 |

**结论**：P1 的"最小可用 ABI + 加载器"已**部分完成**（约 60–70%），缺的是：ABI v1 冻结文档、真实 DLL 样例端到端门禁、派发/读写的**发布级**基准数字、`api_size` 等向前兼容字段、Linux 验证。

### 2.3 未实现（明确清单，防止误读）

| # | 未实现项 | 影响 | 计划阶段 |
| --- | --- | --- | --- |
| 1 | 原生 ABI 的批量方块 API（`block_get_batch` / `block_set_batch`） | 批量 >10× Java 的判据无法验证 | P2 |
| 2 | 区块 / 方块实体 / 生物群系 / 维度 API | 原生插件不能做"世界级"逻辑 | P2 |
| 3 | 实体 / 玩家完整 API（背包、属性、效果、乘客） | 原生插件不能做"玩法级"逻辑 | P3 |
| 4 | 调度器（同步/异步/定时/tick 阶段） | 原生插件只能被动响应事件 | P4 |
| 5 | 多线程世界访问的公开 API | "真并行"只存在于宿主内部 | P4 |
| 6 | 热重载的安全验收（指针/线程/TLS 残留） | `reload` 可用但不敢承诺安全 | P5 |
| 7 | 崩溃隔离（SEH / minidump / 自动禁用） | 原生插件崩溃 = 进程崩溃 | P5 |
| 8 | 跨生态统一事件总线 | 三种插件各走各的 | P6/§7 |
| 9 | 跨生态互操作 API | 原生 ↔ Bukkit ↔ 模组不能互相调用 | P6/§7 |
| 10 | SDK（CMake 包、模板、`astrium new`） | 新用户上手成本高 | P6 |
| 11 | 调试器 / profiling / 文档站 | 开发体验远不如 Java 生态 | P6 |
| 12 | 包管理器 / 分发 / 版本依赖解析 | 没有生态 | P6 |
| 13 | Linux / macOS 构建与验证 | 只在 Windows x64 验证过 | P2 起 |
| 14 | 多版本协议（ViaVersion 式） | 写死 774，一个版本 | 不做（§8.1） |
| 15 | 光照 / AI / 寻路 / 碰撞 / 红石 | 原生插件做不了完整玩法 | 按兼容层需求驱动（§3.13） |

### 2.4 度量口径声明（先于所有数字）

本仓库的历史数字**全部来自 Debug `/Od` 构建**（`docs/性能横向对比.md` §2 明确警告），同源 `/O2` 快 **10–34×**。因此：

1. 本文引用数字一律保留"Debug / Release"标注；
2. **并行加速比只在 Release 验收**（`docs/第18轮-交付记录.md` §2 的教训：不得用 IAT 钩子或替换 `operator new/delete` 去"修" Debug 数据）；
3. 任务给定的外部基线（90 ns / 75 ns）不冒充本仓库实测；
4. 不把不同工作负载的 MSPT 放在同一张表里比较（`docs/性能横向对比.md` §3.2 的反面例子）。

---

## 3. 功能对比矩阵（本文核心）

### 3.0 图例与读法

| 符号 | 含义 |
| --- | --- |
| ✅ | 该生态**已具备**，可直接使用 |
| 🟡 | **部分具备**：有限制、需额外依赖、或只在特定条件成立 |
| ❌ | **不具备**：在该生态的执行模型内做不到，或没有此概念 |
| 🚧 | **规划/在研**：本工程尚未实现（对外部生态则标"不适用"） |
| ⭐ | **结构性优势**：原生层不是"数值更快"，而是兼容层从架构上做不到（详见 §4） |

三条读法约定：

1. **符号只表示"能力是否可得"，不表示绝对性能。** 例如 Fabric 的 `Level.getBlockState` 在同一 JVM 内可以很快，但它拿不到我们的"权威内存裸指针 + 0 JNI"。
2. **⭐ 不是营销标记，是"结构性差异"标记。** 每一条 ⭐ 必须在 §4 找到对应的机制解释与验收判据。
3. **同列横向比较注意工作量差异**：Bukkit/Fabric/Forge 的 ✅ 背后通常是十年生态，我们的 ✅ 背后是几十人日——所以"我们有 ✅"不等于"生态成熟"（§3.13 专门写他们更强的地方）。

---

### 3.1 性能

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 插件→宿主 API 调用 | 🚧⭐ 目标 2–5 ns（C 函数指针，无边界） | ❌ ~90 ns/次（任务基线：JNI + Java 壳 + 提交） | 🟡 同 JVM 直调可到个位数 ns，但只限 Java 侧；跨到 native 仍付边界成本 | 🟡 同 Fabric | `native/src/astrium/bench.cpp` 外部基线常量；`plugin.h` 设计目标 |
| 2 | 事件派发（每订阅者） | 🚧⭐ 目标 ≤5 ns；连续数组 + 直接指针，无对象 | 🟡 事件对象分配 + 监听器遍历，本仓库自研环 29.5 ns（非 Bukkit 链实测） | 🟡 事件对象 + 数组遍历（经验值 10–50 ns，非本仓库实测） | 🟡 事件总线 + phase，同量级 | `docs/性能横向对比.md` §2；`docs/语言归属与开销量化.md` §2.3 |
| 3 | 方块读 | ✅⭐ 4.10–6.81 ns，0 JNI（指针表 + Unsafe 直读） | 🟡 API 壳 + 对象；跨界 90 ns 量级；Paper 内部可快，但插件拿不到裸指针 | 🟡 同 JVM 直读 `Level`，但每人一格都走 vanilla 语义 + 对象/同步 | 🟡 同 Fabric | 读 4.10 ns（`C++优先准则`§8.3）、4.83/4.90/6.81 ns（round-16 §2.3） |
| 4 | 方块写 | ✅⭐ ~10 ns（直写段 + 通知环，稳态 0 JNI） | 🟡 主线程 + `BlockPlaceEvent` + 镜像；旧 JNI 路径 ~90 ns | 🟡 `setBlock` 触发邻居/光照/更新，几十–数百 ns | 🟡 同 Fabric | `docs/第16轮-交付记录.md` §3（8.84–10.52 ns） |
| 5 | 批量方块操作 | 🚧⭐ 规划 `block_get_batch` / `block_set_batch`，连续 u16 一次遍历 | ❌ 逐方块 API，无批量原语 | 🟡 可自己循环，但每格都走完整语义，无法绕过 | 🟡 同 Fabric | 本文 §5 L0 草案 |
| 6 | SIMD / 向量化 | 🚧⭐ C++ u16 数组可直接 AVX2/AVX-512（规划） | ❌ 无（Java 无法保证向量化） | ❌ Vector API 仍是孵化特性，不能作为插件 ABI | ❌ 同 Fabric | Java Vector API 版本状态见 JDK 文档 |
| 7 | 分配 / GC | ✅⭐ 事件是栈上 POD；原生路径不产生 GC 对象 | ❌ 每事件对象分配；GC 停顿影响尾延迟 | 🟡 可减少分配，但 JVM GC 仍在 | 🟡 同 Fabric | `plugin.h` 事件结构；`docs/语言归属与开销量化.md` §0 |
| 8 | 尾延迟可预测性 | 🚧 目标 p99 由 P4 基准证明（无 GC 抖动） | ❌ GC + 主线程阻塞 | ❌ GC + 单线程 tick | ❌ 同 Fabric | 当前无 p99 数据，标 🚧 |

**维度结论**：性能是原生层**唯一有结构性优势**的维度，但也是**最容易被吹牛**的维度。我们只承诺三条可测的东西：调用开销、事件派发、批量吞吐；不承诺"服务器整体更快"（没有同工作负载基准）。

---

### 3.2 世界访问

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 方块读 | ✅⭐ 4–6 ns，0 JNI | 🟡 API 封装，对象/跨界成本 | 🟡 Java 直读，但无权威指针 | 🟡 同 Fabric | 见 §3.1 #3 |
| 2 | 方块写 | ✅⭐ ~10 ns（Java 侧快路径）/ 原生 ABI 待接 | 🟡 主线程语义 + 事件 | 🟡 完整 vanilla 语义（较贵） | 🟡 同 Fabric | 见 §3.1 #4 |
| 3 | 区块装载吞吐 | ✅⭐ 225 区块 0.28–0.32 s ≈800 chunks/s；8 线程 1.88× | 🟡 无公开"纯装载"基准；Chunky 300+/s 是**生成** | 🟡 继承 vanilla，可多线程生成 | 🟡 同 Fabric | `docs/性能横向对比.md` §2/§4.1；`docs/第18轮-交付记录.md` §1 |
| 4 | 按需流式加载/卸载 | 🚧 引擎有装载/卸载能力，**尚未接玩家移动触发** | ✅ | ✅ | ✅ | 当前装载是启动时固定范围（`docs/当前完成度与差距评估.md` §二 P1#5） |
| 5 | 区块状态内存密度 | ✅⭐ 密实 196 KB/区块，纯 u16 无对象开销 | 🟡 对象化区块，无公开"每区块状态"数字 | 🟡 同 vanilla | 🟡 同 vanilla | `docs/性能横向对比.md` §3.1；口径不同，仅作量级参考 |
| 6 | 方块实体 | 🟡 契约 `blockentity-v1.md` 已冻结，API 未接通 | ✅ | ✅ | ✅ | `docs/contracts/blockentity-v1.md` |
| 7 | 光照 | ❌ 未实现（L6 计划 ~3 周） | ✅ | ✅ | ✅ | `docs/三方同时装载-完整兼容实现计划.md` §3.3 |
| 8 | 生物群系 | 🚧 数据在存档里，未暴露 API | ✅ | ✅ | ✅ | 同上 |
| 9 | 结构 | ❌ 未实现（规划 ~6 周） | ✅ | ✅ | ✅ | 同上 |
| 10 | 维度 | 🚧 单世界窗口（64³ 坐标空间）；多维未接 | ✅ | ✅ | ✅ | 当前世界窗口 x,z∈[0,64)、y∈[-64,64)（`plugin.h` 事件注释） |

**维度结论**：原生层在**"读/写/内存密度/装载吞吐"**上领先；在**"光照/结构/群系/维度/流式"**上落后，且这些不是 ABI 能补的——它们是玩法子系统，必须真的实现（§8.1 明确不假装有）。

---

### 3.3 实体

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 生成 / 销毁 | 🟡 实体池 64 槽 × 48 B；`entitySpawn/Despawn` JNI 已通；原生 ABI 未暴露 | ✅ | ✅ | ✅ | `docs/contracts/entity-pool-v1.md`；`docs/当前完成度与差距评估.md` §一 |
| 2 | 生命值 / 伤害 | ✅⭐ 伤害计算在 C++，`getHealth` 0 JNI 1.3–3.2 ns | 🟡 伤害事件 + 对象；跨界成本 | 🟡 Java 侧计算 | 🟡 同 Fabric | 第 9 轮：0 JNI 1.3–2.6 ns；`entity-damage-v1.md` |
| 3 | 完整属性（速度/护甲/效果） | 🚧 未暴露 | ✅ | ✅ | ✅ | 依赖 vanilla 实体属性系统；我们只实现了生命值/伤害 |
| 4 | AI | ❌ 无（规划 6 周起） | ✅ | ✅ | ✅ | 三大生态**比我们强**，见 §3.13 |
| 5 | 寻路 | ❌ 无 | ✅ | ✅ | ✅ | 同上 |
| 6 | 碰撞 / 物理 | ❌ 无 | ✅ | ✅ | ✅ | 同上 |
| 7 | 装备 | 🚧 未暴露 | ✅ | ✅ | ✅ | 依赖背包/物品栈语义；未接入 |
| 8 | 乘客 / 载具 | ❌ 无 | ✅ | ✅ | ✅ | 依赖实体载具关系；未实现 |

**维度结论**：实体是原生层**当前最弱**的维度。只有"池 + 生命值 + 伤害"是 ✅，其余依赖玩法子系统。原生生态的第一批目标用户因此应是"世界/方块/反作弊/同步"类插件，而不是"AI/生物"类插件。

---

### 3.4 玩家

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 进服 / 移动同步 | ✅ 协议 774 握手、登录、Join Game、移动包解析已通 | ✅ | ✅ | ✅ | `native/src/net/{handshake,login,join_game,play_state}.cpp` |
| 2 | 聊天 | ✅ C++ 侧收发已通 | ✅ | ✅ | ✅ | `native/src/net/play_state.cpp`（聊天/客户端信息解析） |
| 3 | 背包 | 🚧 未暴露（协议/状态未接） | ✅ | ✅ | ✅ | 协议级容器包未接；Bukkit API 直接可用 |
| 4 | 经验 | 🚧/❌ | ✅ | ✅ | ✅ | 未接经验包与状态同步 |
| 5 | 权限 | ❌ 无权限系统 | ✅（`permissions.yml` / Vault） | 🟡 需第三方（LuckPerms 等） | 🟡 同 Fabric | `_testserver/permissions.yml` 为 Paper 参考资产 |
| 6 | 命令 | 🟡 Java 侧 `CommandRegistry` 已存在；原生 ABI 未暴露 | ✅ | ✅ | ✅ | `java/rt/src/com/mcchajian/rt/command/CommandRegistry.java` |
| 7 | Tab 列表 | 🚧 | ✅ | ✅ | ✅ | 未接 Player Info 包 |
| 8 | 计分板 | ❌ | ✅ | ✅ | ✅ | 未接 scoreboard 包 |
| 9 | 进度 / 成就 | ❌ | ✅ | ✅ | ✅ | 未接 advancement 系统 |
| 10 | 药水 / 状态效果 | ❌ | ✅ | ✅ | ✅ | 未接 MobEffect 系统 |

**维度结论**：玩家维度是"网络层已通、玩法层未通"。原生插件目前能做的玩家相关事情：读位置/聊天/触发进服离开事件；不能做：背包、权限、计分板。这些是 P3 的主体。

---

### 3.5 网络

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 自定义包（custom payload） | 🚧⭐ 协议栈在 C++，可零拷贝暴露 custom payload；API 未设计 | 🟡 需 ProtocolLib/NMS 反射，非官方稳定面 | ✅ `PayloadTypeRegistry` | ✅ `SimpleChannel` | 当前 C++ 网络层无插件钩子 |
| 2 | 协议钩子（拦截/改写） | 🚧⭐ 收包在 C++，可在 ns 级过滤；规划 packet hook API | 🟡 Netty 反射 / ProtocolLib | 🟡 只能注册自己的包，不能通用拦截 | 🟡 同 Fabric | 我们收包在 C++；他们只能在 Java 上层反射/注册自己的包 |
| 3 | 压缩 | ✅ zlib（vendored miniz；阈值待接） | ✅ | ✅ | ✅ | `native/third_party/miniz` |
| 4 | 加密（online-mode） | ❌ 当前离线模式；计划 N5 | ✅ | ✅ | ✅ | `docs/真实可用服务端-四柱计划.md` §1.1 |
| 5 | 多版本协议 | ❌ 写死 774（1.21.11） | 🟡 核心单版本，靠 ViaVersion | 🟡 同 | 🟡 同 | `docs/三方同时装载-完整兼容实现计划.md` 附录 |
| 6 | 登录前钩子 | 🚧⭐ C++ 状态机可暴露 pre-login 钩子（规划） | 🟡 `AsyncPlayerPreLoginEvent`（能力有限） | 🟡 | 🟡 | 我们登录状态机在 C++；对方登录事件面窄 |

**维度结论**：网络是原生层**未来的强项**（协议栈在 C++，钩子天然零拷贝），但**现在是空的**：没有任何插件侧网络 API。P2/P3 之前不能宣传"原生网络插件"。

---

### 3.6 事件

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 事件种类 | 🚧 5 类（BlockBreak/Place/PlayerJoin/Leave/Tick） | ✅ 100+ | ✅ 大量 | ✅ 大量 | `plugin.h` 的 `AstriumEventKind` |
| 2 | 取消语义 | 🟡 已实现（`cancelled` + 回滚）；round-16 审计抓出 tick 边界时序问题，已修但仍有未覆盖分支 | ✅ | ✅ | ✅ | `docs/audits/2026-12-10-round16.md` §1.2–1.4 |
| 3 | 优先级 | 🚧 设计为 int priority；v1 ABI 未实现 | ✅ 6 级 `EventPriority` | ✅ phase / order | ✅ priority + phase | `plugin.h` 无 priority 字段 |
| 4 | 异步事件 | 🚧 v1 明确单线程；计划 P4 | 🟡 部分事件可 async | 🟡 可自行调度 | 🟡 可自行调度 | `plugin.h` 头注释"v1 未定义跨线程语义" |
| 5 | 事件过滤 / 预筛选 | 🚧 未设计 | 🟡 `ignoreCancelled` 等 | 🟡 | 🟡 | 未设计预筛选；三大生态有 `ignoreCancelled` 等机制 |
| 6 | **跨生态统一事件** | 🚧⭐ 唯一能统一三层的事件总线（规划） | ❌ 只管自己 | ❌ 只管自己 | ❌ 只管自己 | 本文 §7.2 |

**维度结论**：事件能力"骨架有、血肉少"。5 类事件对原型足够，对生态远不够（真实插件常用事件缺 ~95%，`docs/真实可用服务端-四柱计划.md` §0）。但**跨生态统一事件**是三大生态结构上做不到的（它们各自为政），这是长期差异化点。

---

### 3.7 生命周期

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 热重载 | 🚧⭐ `reload` 已实现（disable → FreeLibrary → LoadLibrary → init → enable），**安全验收未做** | 🟡 `/reload` 可用但官方不推荐，类加载器泄漏 | ❌ 不支持卸载 | ❌ 不支持卸载 | `native/src/astrium/host.cpp:677`；`host.h` 约束"只能在 tick 边界调用" |
| 2 | 卸载 / 隔离 | 🟡 每个 DLL 独立模块，天然内存隔离；跨模块分配被 ABI 禁止 | 🟡 每插件 ClassLoader，但卸载有泄漏 | 🟡 每 mod ClassLoader，不可卸载 | 🟡 同 | `plugin.h` 所有权章节 |
| 3 | 崩溃隔离 | 🚧 计划 SEH + minidump + 自动禁用；**当前崩溃 = 进程崩溃** | 🟡 Java 异常可捕获；JVM 崩溃不可恢复 | 🟡 同 | 🟡 同 | 本文 §8.3 |
| 4 | 启停顺序确定性 | 🚧 逆序 disable 已实现；拓扑顺序未设计 | ✅ 依赖拓扑 | ✅ | ✅ | `host.cpp` 逆序 disable |
| 5 | 数据目录与迁移 | ✅ 宿主提供 `plugin_data_dir`（`<plugins>/<id>/data`） | ✅ | ✅ | ✅ | `plugin.h` 的 `plugin_data_dir` |

**维度结论**：生命周期是原生层**理论优势最大、当前兑现最少**的维度。机制在（DLL 可卸载），但"卸载后无悬垂指针、无线程残留、TLS 析构正确"没有验收；在 P5 做完之前，对外只能说"支持重载"，不能说"安全热重载"。

---

### 3.8 调度

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 同步任务 | 🚧 未暴露 | ✅ `BukkitScheduler` | ✅ ServerTickEvents | ✅ | 宿主无插件调度器；三大生态 scheduler 成熟 |
| 2 | 异步任务 | 🚧 线程池已有（M1），插件 API 未暴露 | ✅ | ✅ | ✅ | `native/src/bridge/threadpool.*` |
| 3 | 定时器 | 🚧 | ✅ | ✅ | ✅ | 同上（调度器未暴露） |
| 4 | tick 阶段细分钩子 | 🚧⭐ ≥ 8 个阶段（规划 10+：pre-tick / 收包 / 区块装载 / 实体 / 方块刻 / 存储提交 / 写回 / post-tick…） | 🟡 只有事件插入点 + `MONITOR` | 🟡 START/END 两个 | 🟡 `Phase.START/END` | 阶段清单为本文设计（§5.2） |
| 5 | 并行 tick / 区域线程 | 🚧 M1 区块并行 1.88×；M4 区域 tick 未做 | 🟡 Paper 本体单线程；Folia 区域并行但插件兼容性差 | ❌ 单线程假设 | ❌ 单线程假设 | `docs/多核路线图.md` §5 |
| 6 | 线程安全的 API | 🚧 v1 单线程；多线程读计划 P4 | 🟡 主线程专用 API | 🟡 | 🟡 | `plugin.h` 头注释 |

**维度结论**：调度能力当前**全面落后**（Java 生态有十年积累），但 `tick 阶段细分` 与 `并行域` 是结构性的：C++ 可以在**任何内部阶段**插钩子（包括 Java 生态看不见的"区块装载中间态""写回提交前"），这是 P4 的核心卖点。

---

### 3.9 数据

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 配置 | 🚧 规划 TOML/JSON（L3）；当前只有数据目录 | ✅ YAML | ✅ 自带 | ✅ `ForgeConfigSpec` | `plugin.h` 只提供目录，不提供解析 |
| 2 | 世界持久化 | ✅ Anvil 读/写、往返哈希逐位相等 | ✅ | ✅ | ✅ | `docs/第11轮-交付记录.md` |
| 3 | NBT | ✅ 通用 NBT 树（12/12 类型往返） | ✅ | ✅ | ✅ | `docs/当前完成度与差距评估.md` §一 |
| 4 | 配方 | 🟡 C++ 解析器已有（`mc_datapack_load_recipes`），插件 API 未暴露 | 🟡 有限 API | ✅ | ✅ | `native/src/datapack/recipe.h` |
| 5 | 战利品表 | 🟡 JSON 可解析，语义未实现 | 🟡 有限 | ✅ | ✅ | `native/src/datapack/json.*` |
| 6 | 数据包（datapack） | 🟡 包遍历 + 路径分类 + 计数已实现；完整加载未接 | ✅ | ✅ | ✅ | `native/src/datapack/pack.cpp`、`datapack.h` |
| 7 | 自定义注册表（方块/物品/实体） | 🚧⭐ C++ 权威注册表（1,166/29,671）+ 三生态合并规划 | 🟡 受限（只能注册有限类型） | ✅ | ✅ | `docs/三方同时装载-完整兼容实现计划.md` §3.2 |

**维度结论**：数据层"底层很强、上层很空"。世界/NBT 已达生产级原型，但插件能用的配置、配方、战利品、注册表 API 基本没有。P2/P6 补。

---

### 3.10 开发体验

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | SDK / 头文件 | 🟡 `plugin.h` 已是可用头文件；CMake 包 / `pkg-config` 未做 | ✅ | ✅ | ✅ | `native/include/astrium/plugin.h` |
| 2 | 模板 / 脚手架 | 🚧 规划 `astrium new` | ✅ | ✅ | ✅ | 仅头文件，无脚手架工具 |
| 3 | 调试器 | 🚧 规划 PDB + minidump；当前只有日志 | ✅ IDE 断点/热替换 | ✅ | ✅ | 无符号/断点/热替换体系 |
| 4 | 日志 | ✅ `log(level, msg)` 已有分级 | ✅ | ✅ | ✅ | `plugin.h` |
| 5 | Profiling | 🚧 微基准 `bench.cpp` 已有；集成 profiler 未做 | ✅ spark / JFR | ✅ | ✅ | `native/src/astrium/bench.cpp` |
| 6 | 错误信息 | 🟡 加载失败明确报错 + `last_error`；运行期无栈回溯 | ✅ 异常栈 | ✅ | ✅ | `host.h` 的错误模型 |
| 7 | 学习曲线 | ❌ C++（生命周期/ABI/线程）门槛显著高于 Java | ✅ | ✅ | ✅ | 客观事实，不美化 |

**维度结论**：开发体验是原生层的**最大短板**。Java 生态的"改一行、热替换、看栈"是十几年工具链积累。P6 必须把"从 0 到跑通 < 5 分钟"当硬指标，否则原生层只能服务内部团队。

---

### 3.11 生态

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 打包格式 | 🚧 规划：DLL + `astrium.toml`（元信息） | ✅ jar + `plugin.yml` | ✅ jar + `fabric.mod.json` | ✅ jar + `mods.toml` | `plugin.h` 的 `AstriumPluginInfo` 已是元信息雏形 |
| 2 | 分发渠道 | 🚧 无 | ✅ Hangar/SpigotMC 等 | ✅ Modrinth/CurseForge | ✅ 同 | 无分发渠道与索引 |
| 3 | 版本管理 | 🚧⭐ ABI 版本不匹配直接拒绝加载（设计已落地） | 🟡 `api-version` 粗粒度 | ✅ | ✅ | `plugin.h`：`ASTRIUM_ABI_VERSION`，宿主拒绝不匹配 |
| 4 | 依赖解析 | 🚧 无（规划 P6） | ✅ `depend`/`softdepend` | ✅ | ✅ | `PluginLoader.java` 已对 Bukkit 插件做依赖拓扑 |
| 5 | 文档 / 示例 | 🚧 规划文档站 + 3 个模板 | ✅ | ✅ | ✅ | 仅有本文与代码注释 |
| 6 | 存量生态规模 | ❌ 0 个第三方原生插件 | ✅ 万级 | ✅ 万级 | ✅ 万级 | 冷启动是最大商业风险（§8.4 R7） |
| 7 | 现有插件可迁移性 | 🟡 概念可映射（事件/命令/世界读写），代码不可直接复用 | ✅ 原生 | ✅ 原生 | ✅ 原生 | YAML/Java 代码需重写 |

**维度结论**：生态维度**全面落后**，且短期内不可能追上。原生层的策略不是"抢生态"，而是"给存量生态里最吃性能的那 1% 插件一个更强的宿主"（§7）。

---

### 3.12 可移植性

| # | 细项 | Astrium 原生 | Bukkit (Paper) | Fabric | Forge | 依据 / 说明 |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | 跨平台（Win/Linux） | 🟡 Windows x64 已验证；Linux 有 `dlopen` 分支，**未验证** | ✅ JVM 跨平台 | ✅ | ✅ | `native/src/astrium/host.cpp` 的 `#if defined(_WIN32)` |
| 2 | 跨语言（C/C++/Rust/Zig） | 🚧⭐ 纯 C ABI 设计上支持；Rust/Zig 绑定未验证 | ❌ 只能 JVM 语言（JNI 是库，不是插件模型） | ❌ | ❌ | `plugin.h` 无 STL/RTTI/异常 |
| 3 | ABI 稳定性 | 🚧 v1 未冻结；冻结规则见 §8.2 | 🟡 跟随 MC 版本 | 🟡 跟随 MC + loader | 🟡 同 | v1 未冻结；对方版本绑定 MC/loader |
| 4 | 架构 / 字节序 | 🚧 隐含 x64 小端（指针/布局）；ARM/32 位未定义 | ✅ | ✅ | ✅ | 未定义 ARM/32 位；JVM 抹平平台差异 |
| 5 | 无 JVM 运行 | 🚧⭐ 原生插件路径不需要 JVM（`--astrium-bench` 明确不建 JVM）；完整服务端仍建 JVM 给兼容层 | ❌ 必须有 JVM | ❌ | ❌ | `native/src/host/main.cpp` 第 639 行注释 |

**维度结论**：可移植性"设计对、验证少"。纯 C ABI 是正确选择（Native ABI 的三个硬约束：无异常、无 STL、无 RTTI），但 Linux/Rust/Zig/ARM 都必须有 CI 才能说"支持"。

---

### 3.13 反方：三大生态比我们强的地方（必须写）

> 只讲自己强的文档没有决策价值。以下每一项，原生层当前都不如对方，且短期补不上。

| # | 能力 | 他们为什么强 | 我们的现状 | 对策略的影响 |
| --- | --- | --- | --- | --- |
| 1 | 玩法子系统（AI/物理/光照/红石/结构/流体） | 十年 vanilla 实现 + 模组生态反复打磨 | 基本为 0 | 原生插件先服务"世界/方块/反作弊/同步"，不碰生物 AI |
| 2 | 事件/API 覆盖面 | Bukkit 100+ 事件、Fabric/Forge 全套 | 5 类事件 + 少数 API | 原生层做"高频事件"，不追求全覆盖 |
| 3 | 工具链与调试 | IDE 断点、热替换、JFR、spark | 日志 + 微基准 | P6 必须补，否则无法吸引开发者 |
| 4 | 生态规模与文档 | 万级插件/模组、教程、问答 | 0 | 靠兼容层导流，不硬抢 |
| 5 | 跨平台成熟度 | JVM 到处跑 | 仅 Windows 实测 | Linux 进 P2 验收 |
| 6 | 协议版本跟进 | ViaVersion 生态/多 loader | 写死 774 | 明确只支持单版本 |
| 7 | 客户端联动（mod 的客户端半边） | 模组自带客户端行为 | 无客户端 | 不做客户端兼容（§8.1） |
| 8 | 权限/经济/聊天等"社会基础设施" | 成熟插件（LuckPerms、Vault、Essentials） | 无 | 通过兼容层复用，不重造 |

**一句话**：原生层的定位是**"给性能敏感场景一个更强的执行模型"**，不是"替代 Bukkit/Fabric/Forge"。谁需要完整玩法，就留在兼容层；谁需要极致性能与并发，就来原生层。

---

### 3.14 矩阵统计与总结

| 维度 | Astrium 原生优势项（⭐） | Astrium 落后项 | 结论一句话 |
| --- | --- | --- | --- |
| 性能 | 调用开销、事件派发、方块读写、批量、SIMD、无 GC | 尾延迟未证明 | **结构性领先，但只承诺可测项** |
| 世界访问 | 方块读写、内存密度、装载吞吐 | 光照/结构/群系/维度/流式 | 世界原语强，玩法子系统弱 |
| 实体 | 伤害/生命值（0 JNI） | AI/寻路/碰撞/装备/乘客 | 最弱维度 |
| 玩家 | 进服/移动/聊天（协议层） | 背包/权限/计分板/进度/药水 | 网络通、玩法未通 |
| 网络 | 自定义包/协议钩子（规划） | 加密/多版本 | 未来强项，现在为空 |
| 事件 | 跨生态统一总线（规划） | 种类/优先级/异步 | 骨架有、血肉少 |
| 生命周期 | 热重载/模块级隔离/崩溃隔离（规划） | 全部未验收 | 理论优势最大、兑现最少 |
| 调度 | tick 阶段细分/并行域（规划） | 同步/异步/定时器 | 全面落后但有结构性钩子 |
| 数据 | 世界/NBT/注册表 | 配置/配方/战利品/数据包 API | 底层强、上层空 |
| 开发体验 | 无 | 全线落后 | 最大短板，P6 硬指标 |
| 生态 | 无 | 全线落后 | 冷启动是最大风险 |
| 可移植 | 跨语言 ABI/无 JVM 运行（规划） | 平台/架构/稳定性 | 设计对、验证少 |

> 统计口径：本节共 **12 个维度、85 个细项、28 处 ⭐**（另加 §3.13 的 8 项"对方更强"）。"优势项"只列 ⭐；结构性机制的完整论证见 §4（14 项）。本文不追求"矩阵里我们更多绿勾"——**如果按绿勾数量比，我们现在全面落后**；本文论点是"按**结构性能力**比，有 14 项对方永远做不到"。

---

## 4. 只有原生生态能做的 14 件事

> 本节是全文的论证核心。每一项都必须回答四个问题：
> ① 能力是什么；② **机制上**为什么只有原生 ABI 能做到；③ Bukkit / Fabric / Forge **各自**为什么做不到；④ 我们现在到哪一步、怎么验收。
>
> 判定标准：如果一项能力只是"原生更快"，不算；必须存在"在对方的执行模型里，这件事**没有定义**或**没有合法路径**"。

### N1. 0 JNI 数据路径（⭐ 核心）

**能力**：插件读写世界数据时，调用链上没有任何跨语言边界——插件函数指针直接进宿主实现，数据指针直接在寄存器里传。

**机制上为什么只有原生能做到**：原生插件与宿主是同一个 C ABI、同一个地址空间、同一套调用约定。"边界"这个概念不存在，所以不需要"消除边界"。

**三大生态为何做不到**：

- **Bukkit**：插件代码在 JVM 里，世界数据在 NMS 对象/C++ store 里，任何真实读写都要跨 JNI（本仓库实测纯 JNI 8 ns，任务口径整条 API 90 ns）。
- **Fabric**：模组在 JVM 里，世界数据在 Java 堆（vanilla `Level`/`ChunkAccess`）。它可以"不跨界"地读 Java 对象，但读的不是权威 C++ 内存；一旦要读我们的 store 就必须跨界，且拿不到稳定布局。
- **Forge**：同 Fabric；另外 Forge 的扩展点是 Java API 与事件总线，不提供"插件内嵌执行器"模型。

**现状**：宿主侧数据路径已 0 JNI（读 4–6 ns）；**插件侧** 0 JNI 路径随 P1/P2 的 ABI 落地（🚧）。

**验收判据**：插件读取 1M 个随机方块，用 `--astrium-bench` 打印的 `block_get` ns/op ≤ 同机 Java 壳路径的 1/10；且抓包/静态扫描确认调用路径无 JNI 导出（`mc_*` JNI 函数计数为 0）。

---

### N2. 事件回调 2–5 ns：函数指针，不是对象 + 反射

**能力**：事件派发 = 查桶（连续数组）→ 循环调函数指针 → 读 `cancelled` 字段。没有事件对象、没有监听器对象、没有反射、没有封送。

**机制上为什么只有原生能做到**：C 函数指针调用是 CPU 的原生间接跳转；事件是 POD 结构体，可以放在栈上。整个派发循环可以被编译器优化到几条指令。

**三大生态为何做不到**：

- **Bukkit**：每个事件是一个 Java 对象（`BlockBreakEvent` 等），监听器是对象 + `MethodHandle`/反射注册；一次派发至少一次对象分配 + 一次多态调用 + 可能的迭代器分配。
- **Fabric**：事件对象 + 监听器数组遍历，单次派发 10–50 ns 量级（公开经验值），且事件对象要进 GC。
- **Forge**：事件总线按 phase 分派，同样是对象 + 数组遍历；`EventBus` 的优先级实现比 Bukkit 更重。

**现状**：宿主分桶派发已实现（`host.cpp`），实测待发布（🚧）；基准工具已就绪（`bench.cpp` 的 `dispatch subs=0/1/8` 与真实 DLL 订阅者）。

**验收判据**：`--astrium-bench` 在 Release `/O2` 下 `dispatch subs=1 synthetic` ≤ 5 ns/op、`subs=8` ≤ 8 ns/op；真实 DLL 跨模块回调 ≤ 8 ns/op；三次运行中位数。

---

### N3. 无 GC 停顿

**能力**：原生插件路径上没有托管堆。插件不因为"分配了事件对象"而触发 GC；宿主也不因为"插件监听器持有引用"而延长对象生命周期。

**机制上为什么只有原生能做到**：C++ 插件自己管理内存；事件是栈上 POD；订阅表是宿主拥有的连续数组。GC 的物理前提（托管堆 + 可达性分析）在原生路径上不存在。

**三大生态为何做不到**：

- **Bukkit / Fabric / Forge**：运行在 JVM 上。即使换成 ZGC/Shenandoah（亚毫秒级停顿），停顿也不为 0；而"每 tick 每插件分配事件对象"会持续制造 GC 压力。更关键的是**尾延迟不可承诺**——GC 是全局事件，插件无法为它设上限。
- 它们可以把"每事件分配"优化成"复用对象"，但复用会引入线程限制与生命周期问题（这正是 Bukkit 事件必须同步派发的原因之一）。

**现状**：设计成立（`plugin.h` 事件为 POD，无堆分配）；需 P1 基准证明"1M 事件 0 次分配"（🚧）。

**验收判据**：`--astrium-bench` 跑 1M 事件，进程 RSS 增量 < 1 MB；抓 ETW/VTune 证明派发路径无 `malloc/new`；连续 1 小时压测无"锯齿"内存曲线。

---

### N4. 真正的多线程世界访问

**能力**：多个线程同时读世界（未来允许按区域写），插件代码可以在自己的线程里跑，不需要"回主线程"。

**机制上为什么只有原生能做到**：数据在 C++，线程模型由我们定义。我们已经有：epoch + QSBR 的指针表回收（`storeview.h`）、多核区块装载（1.88×）、线程池（M1）。插件 API 可以按"读并发 / 写串行 / 区域独占"三档暴露。

**三大生态为何做不到**：

- **Bukkit**：Bukkit API 绝大多数不是线程安全的，主线程模型是**生态契约**（不是实现偷懒）。Folia 用区域线程打破了它，但代价是"绝大多数现有插件不兼容"——所以 Folia 不能算 Bukkit 生态的普遍能力。
- **Fabric**：模组与 vanilla 共享单线程 tick 假设；社区里"off-thread world access"的结论是"不要做"，因为 vanilla 的数据结构没有并发保证。
- **Forge**：同 Fabric；Forge 的 `@SubscribeEvent` 默认在触发线程执行，但世界数据访问仍被单线程假设约束。

**现状**：宿主内部已多线程（区块装载/写回，Release 1.88×）；**插件侧**并发 API 未设计（🚧，P4）。

**验收判据**：纯 CPU tick 阶段（实体扫描/方块统计）8 线程相对 1 线程 ≥ 6×；世界读并发下哈希与单线程逐位一致（10 次重复）；无数据竞争报告（重复运行 + 审计）。

---

### N5. 同进程内跨语言 ABI（C / C++ / Rust / Zig）

**能力**：一个 Rust 写的插件、一个 C 写的插件、一个 C++ 写的插件，都以 `.dll`/`.so` 形式被同一个宿主加载，走同一套 C ABI。

**机制上为什么只有原生能做到**：ABI 是纯 C：无 STL、无 RTTI、无异常、无 name mangling。任何能导出 C 函数的语言都能实现它。

**三大生态为何做不到**：

- **Bukkit**：插件必须是 JVM 类（`JavaPlugin` 子类），C/Rust 只能以 JNI 库形式存在，不是"插件"——没有生命周期、没有事件订阅、没有元数据。
- **Fabric/Forge**：模组必须是 JVM 类 + Mixin；JNI 只是"库调用"，同样不构成插件模型。
- 它们可以支持"JVM 语言之外的 JVM 语言"（Kotlin/Scala），但这仍是 JVM 生态内部。

**现状**：`plugin.h` 已是纯 C（`extern "C"`、POD、无 STL/RTTI）；C++ 样例是 P1 交付物；**Rust/Zig 绑定未验证**（🚧）。

**验收判据**：仓库内提供 C、C++、Rust 三种 hello 插件，CI 三平台（Windows/Linux）各自构建并跑通同一事件；Zig 作为加分项。

---

### N6. 批量方块操作 SIMD 化

**能力**：一次调用处理 N 个方块的读/写/统计（如"区域填充""实体脚下方块扫描"），底层是连续 u16 数组，可向量化。

**机制上为什么只有原生能做到**：数据是连续 u16；C++ 可以用 AVX2/AVX-512 intrinsics、`std::experimental::simd` 或编译器自动向量化；批量接口让"每格一次的调用开销"摊薄为 0。

**三大生态为何做不到**：

- **Bukkit**：没有批量 API（`Block` 是一个个对象）；即使自己循环，每格仍走 API 壳 + 事件 + 同步检查。
- **Fabric/Forge**：Java 侧可以循环调 `getBlockState`，但 JIT 不保证向量化，且每格都走 vanilla 语义（palette 解码、区块查找、线程检查）。Java Vector API 仍是孵化/预览特性，不能作为插件 ABI 的依赖。
- 它们的"优化"只能是"少调 API"，不是"一条 SIMD 指令处理 16 格"。

**现状**：`block_get_batch` / `block_set_batch` 是 P2 交付物（🚧）。

**验收判据**：批量读 1M 格 ≥ 10× Java 逐格路径（同机、同口径）；批量写 100K 格 ≥ 10×；反汇编/编译器报告确认主循环被向量化（AVX2）。

---

### N7. 权威世界数据零拷贝

**能力**：插件直接拿到"权威世界内存"的只读视图（段指针表）或受控写句柄，不复制区块、不序列化、不过对象包装。

**机制上为什么只有原生能做到**：数据的所有权在 C++；3 KiB 段指针表让"拿到指针"是 O(1)；原生插件与宿主同地址空间，指针可以直接用。

**三大生态为何做不到**：

- **Bukkit**：插件拿到的是 API 对象（`Block`、`Chunk`），底层是 NMS 对象图；要让插件持有"裸内存视图"必须绕过 API 并暴露内部布局——这会同时破坏版本兼容与安全边界，Paper 不会做。
- **Fabric/Forge**：模组可以直接摸 vanilla 内部（Mixin 甚至能改字段），但那是 **Java 对象**，不是"连续权威数组"；而且模组摸内部 = 绑定版本，每升级都要重映射。
- 它们的"零拷贝"最多是"不复制 byte[]"，不可能做到"插件直接读宿主的 store 段"。

**现状**：宿主/Java 侧已实现（3 KiB 指针表、0 JNI 读）；**原生插件侧**待 P2 暴露（🚧）。

**验收判据**：插件读 1M 格期间 RSS 不增长、无 memcpy 调用（perf/VTune）、读到的值与 `mc_store_get` 逐格一致。

---

### N8. 热重载不重启（模块级卸载）

**能力**：替换一个插件 DLL，服务端不停机；旧模块 `disable → FreeLibrary`，新模块 `LoadLibrary → init → enable`。

**机制上为什么只有原生能做到**：DLL 是 OS 级模块，卸载是 `FreeLibrary`/`dlclose`；我们在 tick 边界做切换，事件派发已停止，宿主不持有插件指针。

**三大生态为何做不到**：

- **Bukkit**：`/reload` 会重新加载所有插件，类加载器/静态状态/线程池泄漏是公开的老问题；官方不建议在生产用。
- **Fabric**：模组无法卸载——Mixin 已经改写进类字节码，`ClassLoader` 无法真正释放。
- **Forge**：同 Fabric；ModLauncher 没有卸载路径。

**现状**：`astrium_host_reload` 已实现（`host.cpp:677`），但**安全验收未做**：卸载后是否还有悬垂指针、插件自建线程/TLS、静态析构顺序（🚧，P5）。

**验收判据**：同一插件连续 reload 1000 次，RSS 增长 < 5 MB；reload 后事件派发正确（哈希一致）；插件故意注册线程/定时器时，卸载路径能检测并报错（不静默）。

---

### N9. tick 阶段细分钩子

**能力**：插件可以在 tick 的**内部阶段**插钩子：收包前/后、区块装载前/后、实体 AI 前/后、方块刻、存储提交前、写回前、post-tick……而不是只能挂在"tick 开始/结束"（P4 先交付 ≥ 8 个阶段，规划 10+）。

**机制上为什么只有原生能做到**：tick 循环在 C++ 里，阶段是我们自己定义的；钩子就是阶段点上的函数指针数组，成本 ~ns。

**三大生态为何做不到**：

- **Bukkit**：只能挂事件；`MONITOR` 是最细的观察点，但仍然是"事件级"，看不到区块装载/写回等内部阶段。
- **Fabric**：只有 `START_SERVER_TICK` / `END_SERVER_TICK` 两个点。
- **Forge**：`TickEvent.Phase.START/END` 两个点。

**现状**：阶段划分是 P4 设计（🚧）。当前 C++ tick 已有内部阶段（收包、事件 drain、区块、写回），只是没暴露给插件。

**验收判据**：暴露 ≥ 8 个阶段；每阶段钩子总开销（无订阅者时）≤ 0.5 ns/tick；插件只能在声明过的阶段注册（越界注册返回错误码）。

---

### N10. 确定性回放

**能力**：记录"输入 + tick 序号 + 随机种子"，回放时逐 tick 重演，世界哈希逐位一致；可用于反作弊复核、bug 复现、回归测试。

**机制上为什么只有原生能做到**：回放要求"同一输入 → 同一输出"。原生路径没有 GC 抖动、没有 JIT 重编译、线程调度由宿主控制、随机数是显式种子（不是 `java.util.Random` 的隐式状态），因此可以把"不确定性"压到只剩 I/O 与时序。

**三大生态为何做不到**：

- **Bukkit**：插件自己的随机数、异步任务、GC 时机都会让"同输入不同输出"成为常态；服务端本身也不提供回放接口。
- **Fabric/Forge**：模组可以注入任意代码（包括线程与随机源），无法保证确定性；Mixin 注入顺序也可能受加载顺序影响。
- 它们能做"录像"（记录玩家动作），但做不到"确定性重演"。

**现状**：未实现（🚧，P5/P6 可选）。代价是"所有随机源必须走宿主 RNG + 输入事件必须记录"。

**验收判据**：同一回放文件跑 10 次，世界哈希、事件序列、实体状态哈希全部一致；跨进程（不同机器）也一致。

---

### N11. 零分配事件对象

**能力**：事件是栈上结构体，派发过程 0 次堆分配；监听器可以按值读，不需要 `new`。

**机制上为什么只有原生能做到**：C ABI 的事件结构体由宿主在栈上构造，传给回调的指针只在本次调用有效；这是 `plugin.h` 已写明的所有权契约。

**三大生态为何做不到**：

- **Bukkit/Fabric/Forge**：事件是 Java 对象，必须 `new`（或池化，但池化会带来线程限制与生命周期问题）。对象分配 → GC → 尾延迟，这是链式的。
- 它们可以池化，但池化对象不能跨线程、不能持有到下一 tick——本质上是"用限制换分配"，不是"消除分配"。

**现状**：契约已存在（`plugin.h`；事件指针只在回调内有效）；验收随 P1（🚧）。

**验收判据**：1M 事件派发 RSS 增量 < 1 MB；ASan/Valgrind 无堆分配记录。

---

### N12. 崩溃隔离（SEH 捕获 + 自动禁用）

**能力**：原生插件崩溃（空指针、除零、栈溢出）时，宿主捕获异常、记录 minidump、禁用该插件，服务端继续运行。

**机制上为什么只有原生能做到**：Windows 的 SEH / POSIX 的 signal + `siglongjmp` 可以在宿主侧兜住子模块的硬件异常；Java 生态的异常机制管不到 JNI/native 崩溃——native 崩溃会直接带走 JVM。

**三大生态为何做不到**：

- **Bukkit**：Java 异常可以被插件管理器捕获（`exceptions=0` 计数就是证据），但 JVM 自己的崩溃（native 库、OOM killer）不可恢复。
- **Fabric/Forge**：模组在 JVM 里，同样只能捕获 Java 异常；Mixin 注入错误通常直接导致启动失败。
- 它们都做不到"一个插件崩了、其它插件继续跑"。

**现状**：未实现（🚧，P5）。这是**有争议的能力**：SEH 能兜住"故障"，但兜不住"恶意"（§8.3 明确写）。

**验收判据**：故意写一个空指针插件，宿主捕获并打印 `[astrium-plugin] crash id=... minidump=...`，其余插件事件仍正常派发；连续注入 100 次崩溃，进程存活且内存不增长。

---

### N13. 可预测的内存预算

**能力**：原生插件的内存由自己管理，宿主可给出"每插件内存配额"（RSS 观测 + 超限告警/禁用）。

**机制上为什么只有原生能做到**：没有托管堆就没有"GC 什么时候回收"的不确定性；RSS 增长基本等于真实使用。配额可以从"宿主记账 + 插件自报"两层做。

**三大生态为何做不到**：

- **Bukkit/Fabric/Forge**：JVM 堆是共享的，单个插件的分配无法被精确归因（对象图互相引用）；"给一个插件 64 MB"只能靠 ClassLoader 隔离 + 独立 JVM，不现实。
- 它们的 OOM 是全局的：一个插件泄漏，整个服务端 OOM。

**现状**：未实现（🚧，P5 可选）。当前有 RSS 基线测量能力（`docs/语言归属与开销量化.md` §2.1）。

**验收判据**：给插件设 64 MB 配额，插件分配 128 MB 时被宿主拒绝/禁用，进程存活；配额统计误差 < 10%。

---

### N14. 插件与 JVM / MC 版本解耦

**能力**：原生插件只依赖 ABI 版本（`ASTRIUM_ABI_VERSION`），不依赖 Java 17/21、不依赖 MC 1.21.11、不依赖 loader 版本。

**机制上为什么只有原生能做到**：ABI 是纯 C 的二进制契约；宿主升级 MC 版本时，只要 ABI 不变，插件不需要重编译。

**三大生态为何做不到**：

- **Bukkit**：插件绑定 NMS 版本（`v1_21_R1` 之类）或 API 版本；MC 升级通常要重编译/重测，NMS 插件经常直接失效。
- **Fabric**：模组绑定 MC 版本 + intermediary 映射；版本升级必须换映射重编译。
- **Forge**：同 Fabric，且绑定 SRG/ModLauncher 版本。

**现状**：ABI 设计已成立（`plugin.h` 的版本检查 + 宿主拒绝加载）；**尚未冻结**（🚧，P1 收尾）。

**验收判据**：同一个 hello 插件 DLL 在"宿主 1.21.11 + 宿主未来版本（模拟 ABI 不变）"下都能加载；ABI 不匹配时宿主明确拒绝并打印双方版本。

---

### 4.15 小结：优势项与阶段映射

| # | 优势 | 结构性程度 | 当前状态 | 落地阶段 | 对外可宣传时点 |
| --- | --- | --- | --- | --- | --- |
| N1 | 0 JNI 数据路径 | 强（模型差异） | 宿主已实现 / 插件 🚧 | P1–P2 | P2 验收后 |
| N2 | 2–5 ns 事件派发 | 强 | 🚧 | P1 | P1 验收后 |
| N3 | 无 GC 停顿 | 强 | 设计成立 | P1 | P1 验收后 |
| N4 | 真并行世界访问 | 强 | 宿主 M1 / 插件 🚧 | P4 | P4 验收后 |
| N5 | 跨语言 ABI | 强 | 头文件已落地 | P1 | P1 验收后 |
| N6 | 批量 SIMD | 中强 | 🚧 | P2 | P2 验收后 |
| N7 | 权威数据零拷贝 | 强 | 宿主已实现 | P2 | P2 验收后 |
| N8 | 热重载 | 中强（有风险） | 机制已实现 | P5 | P5 验收后 |
| N9 | tick 阶段细分 | 中强 | 🚧 | P4 | P4 验收后 |
| N10 | 确定性回放 | 强（代价高） | 未实现 | P5–P6 | 未定 |
| N11 | 零分配事件 | 强 | 契约已定 | P1 | P1 验收后 |
| N12 | 崩溃隔离 | 中（只兜故障） | 未实现 | P5 | P5 验收后 |
| N13 | 内存配额 | 中 | 未实现 | P5 可选 | 未定 |
| N14 | 版本解耦 | 强 | 设计成立 | P1 | ABI 冻结后 |

> **诚实性说明**：以上 14 项中，**当前已能对外演示的只有 N1/N7 的宿主侧与 N11 的契约**；其余全部依赖 P1–P5。任何对外材料不得把"设计成立"写成"已实现"。

---

## 5. API 设计纲要（分层）

### 5.1 分层总览

```
L4  SDK：构建脚本、模板、调试器、profiling、文档站        （P6）
L3  工具：配置、日志、数据库、网络自定义包、metrics        （P2–P6，可选依赖）
L2  领域 API：World / BlockBatch / Entity / Player / Event / Command / Scheduler
L1  C++ 头文件封装：RAII、模板、类型安全、字符串视图      （header-only）
L0  C ABI：稳定、跨语言、POD、无异常/STL/RTTI              astrium/plugin.h
```

| 层 | 稳定性承诺 | 允许依赖 | 跨语言 | 冻结时点 |
| --- | --- | --- | --- | --- |
| L0 | **二进制稳定（v1 内只加不改）** | 无（仅 `stdint.h`/`stddef.h`） | C/C++/Rust/Zig/… | P1 末 |
| L1 | 源码兼容（头文件可随 minor 演进） | C++17，仅 L0 | C++ | P1 末 |
| L2 | 源码兼容；语义稳定 | L0/L1，header + 薄 inline | C++ | P2–P3 |
| L3 | 语义稳定；可选依赖 | 标准库 + 可选第三方（feature flag） | C++ | P4–P6 |
| L4 | 工具版本独立演进 | 无（构建期） | — | P6 |

**设计铁律**（写进 ABI 评审清单）：

1. 跨模块只传 POD（整数、裸指针、固定数组、不透明句柄）；**禁止** `std::string`/`std::vector`/异常/RTTI 跨边界。
2. 内存所有权必须显式声明（谁分配、谁释放、何时失效）。
3. 所有回调必须"非阻塞、在当前 tick 内返回"；跨线程语义只在声明了线程亲和的 API 上成立。
4. 错误用返回码，不用异常/errno 隐式约定；错误信息经 `last_error` 查询。
5. 枚举数值冻结（只能追加，不能复用/改值）。
6. 结构体演进用 `struct_size` + `flags`，不用"重排字段"。
7. 宿主对不兼容 ABI **拒绝加载**，不做静默降级。

### 5.2 L0：C ABI（`astrium/plugin.h`）

**当前 v1 已定义的接口**（`native/include/astrium/plugin.h`）：

| 类别 | 内容 |
| --- | --- |
| 版本 | `ASTRIUM_ABI_VERSION = 1`；`AstriumPluginInfo.api_version` 必须相等 |
| 不透明句柄 | `AstriumPlugin*` / `AstriumHost*` |
| 事件（5 类） | `EV_BLOCK_BREAK` / `EV_BLOCK_PLACE` / `EV_PLAYER_JOIN` / `EV_PLAYER_LEAVE` / `EV_TICK` |
| 事件结构 | `AstriumBlockEvent` / `AstriumPlayerEvent` / `AstriumTickEvent`（全 POD） |
| 宿主函数表 | `tick_index` / `block_get` / `block_set` / `world_seed` / `log` / `subscribe` / `plugin_data_dir` |
| 插件导出 | 必需：`astrium_plugin_init/enable/disable`；可选：`astrium_plugin_set_self` |

**v1 的已知设计缺口**（冻结前必须决策）：

| 缺口 | 影响 | 建议 |
| --- | --- | --- |
| `AstriumHostApi` 无 `struct_size` | 未来加字段无法安全探测 | **冻结前加**（现在改成本最低）；若已冻结则用 `features` 位图 + 独立扩展表 |
| 无优先级字段 | 无法表达"我在 MONITOR 之后" | `subscribe_ex(priority, flags)` |
| 无批量方块 | 批量性能无法达标 | `block_get_batch` / `block_set_batch` |
| 无区块/实体/玩家/调度 API | 生态做不大 | 按 P2–P4 增量追加 |
| 事件结构无 `struct_size`/`flags` | 事件扩展会破 ABI | 事件头加 `uint16_t struct_size; uint16_t flags;` |

**规划增量草案**（标 🚧；仅示意设计意图，未实现）：

```c
/* ---- 世界：批量（P2）---- */
typedef struct { int32_t x, y, z; } AstriumBlockPos;

/* 一次读 N 格：out 由调用方提供；越界/未装载 -> 0（air），不报错 */
int (ASTRIUM_CALL *block_get_batch)(AstriumHost*,
                                    const AstriumBlockPos* pos,
                                    uint16_t* out, uint32_t count);

/* 一次写 N 格：全成功返回 count；部分失败返回成功数（<0 为参数错误） */
int (ASTRIUM_CALL *block_set_batch)(AstriumHost*,
                                    const AstriumBlockPos* pos,
                                    const uint16_t* states, uint32_t count);

/* ---- 区块（P2）---- */
typedef struct AstriumChunkView {
    uint32_t struct_size;
    int32_t  cx, cz;
    uint32_t section_count;          /* 24 for 1.21.x overworld */
    const uint16_t* const* sections; /* 指向权威段内存；只读；视图生命周期 = 本 tick */
} AstriumChunkView;
int (ASTRIUM_CALL *chunk_view)(AstriumHost*, int32_t cx, int32_t cz, AstriumChunkView* out);

/* ---- 实体 / 玩家（P3）---- */
typedef uint64_t AstriumEntityId;
int (ASTRIUM_CALL *entity_health)(AstriumHost*, AstriumEntityId, float* out);
int (ASTRIUM_CALL *entity_set_health)(AstriumHost*, AstriumEntityId, float value);

/* ---- 调度（P4）---- */
typedef void (ASTRIUM_CALL *AstriumTaskFn)(void* user);
/* flags: bit0 = 允许在 tick 外执行（异步线程）；bit1 = 可重入 */
int (ASTRIUM_CALL *schedule)(AstriumHost*, AstriumTaskFn fn, void* user,
                             uint32_t delay_ticks, uint32_t period_ticks, uint32_t flags);

/* ---- 事件优先级（P4）---- */
/* priority: 0..1000；数值越大越晚执行（见 §7.2 映射表） */
int (ASTRIUM_CALL *subscribe_ex)(AstriumPlugin* self, AstriumEventKind kind,
                                 int32_t priority, uint32_t flags,
                                 AstriumEventFn fn, void* user);

/* ---- 能力查询 / 向前兼容（P1 收尾）---- */
typedef struct AstriumCapabilities {
    uint32_t struct_size;
    uint32_t abi_major, abi_minor;
    uint64_t features;      /* 位图：bit N = 功能 N 可用 */
    uint32_t max_subscribers_per_kind;
    uint32_t max_plugins;
} AstriumCapabilities;
int (ASTRIUM_CALL *query_capabilities)(AstriumHost*, AstriumCapabilities* out);
```

**ABI 演进规则**：

- **v1.x 内只做加法**：新增函数只能追加到函数表末尾（配合 `struct_size` 探测）；新增事件 kind 只能追加枚举值；新增事件字段只能追加到结构体尾部（配合 `struct_size`）。
- **v2 才允许破坏性改动**：宿主提供"v1 兼容加载器 + v2 加载器"双入口，至少跨 2 个发布周期；v1 插件在新宿主上可用 shim 运行。
- **永不改变**：已有枚举数值、已有函数签名、已有字段偏移。
- **弃用流程**：先标记（`deprecated` 注释 + 运行时警告）≥ 1 个 minor 周期，再在下一个 major 移除。

### 5.3 L1：C++ 头文件封装（`astrium/plugin.hpp`）

目标：**零开销、类型安全、不引入跨模块 ABI 依赖**（header-only，inline）。

```cpp
// astrium/plugin.hpp —— 仅依赖 L0；C++17；不把 STL 类型带过 ABI 边界
#pragma once
#include <astrium/plugin.h>
#include <cstdint>
#include <string_view>

namespace astrium {

enum class LogLevel : std::uint32_t { trace = 0, info = 1, warn = 2, error = 3 };

// 轻量宿主视图：只持有函数表指针（不拥有）
class Host {
public:
    constexpr explicit Host(const AstriumHostApi* api) noexcept : api_(api) {}

    std::uint64_t tick() const noexcept { return api_->tick_index(api_->host); }

    std::uint16_t block(std::int32_t x, std::int32_t y, std::int32_t z) const noexcept {
        return api_->block_get(api_->host, x, y, z);
    }
    bool block(std::int32_t x, std::int32_t y, std::int32_t z, std::uint16_t state) const noexcept {
        return api_->block_set(api_->host, x, y, z, state) != 0;
    }

    // 宿主日志：内部截断到 512 字节栈缓冲后调用（避免把堆/所有权带过 ABI）
    void log(LogLevel level, std::string_view msg) const noexcept;

    const AstriumHostApi* api() const noexcept { return api_; }

private:
    const AstriumHostApi* api_;
};

// 事件类型映射：编译期把 C++ 类型关联到 ABI kind
template <class T> struct EventTraits;
struct BlockBreakEvent { AstriumBlockEvent raw; bool cancel() noexcept { raw.cancelled = 1; return true; } };

template <> struct EventTraits<BlockBreakEvent> {
    static constexpr AstriumEventKind kind = ASTRIUM_EV_BLOCK_BREAK;
    static AstriumBlockEvent& from(void* e) noexcept { return *static_cast<AstriumBlockEvent*>(e); }
};

// 订阅句柄：v1 没有 unsubscribe，析构不注销（宿主在 disable 时统一丢弃）；
// 这里只做"登记 + 结果检查"，避免给用户"析构即可注销"的错误预期。
template <class T>
class Subscription {
public:
    Subscription(Host host, AstriumPlugin* self, void (*fn)(void*, AstriumEventKind, void*), void* user)
        : host_(host), self_(self) {
        ok_ = host_.api()->subscribe(self_, EventTraits<T>::kind, fn, user) == 0;
    }
    Subscription(const Subscription&) = delete;
    Subscription& operator=(const Subscription&) = delete;
    ~Subscription() = default; // v1: 宿主在 disable 时统一丢弃
    bool ok() const noexcept { return ok_; }

private:
    Host host_; AstriumPlugin* self_; bool ok_ = false;
};

} // namespace astrium

// 插件声明宏：生成 3 个必需导出，并捕获 C++ 异常（绝不跨 ABI）
#define ASTRIUM_PLUGIN(USER_CLASS)                                                   \
    static USER_CLASS g_plugin;                                                       \
    extern "C" ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(            \
        const AstriumHostApi* api, AstriumPluginInfo* info) {                         \
        try { return g_plugin.init(api, info); }                                      \
        catch (...) { return -1; }                                                    \
    }                                                                                 \
    extern "C" ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(          \
        AstriumPlugin* self) {                                                        \
        try { return g_plugin.enable(self); } catch (...) { return -1; }              \
    }                                                                                 \
    extern "C" ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(         \
        AstriumPlugin* self) {                                                        \
        try { return g_plugin.disable(self); } catch (...) { return -1; }             \
    }
```

**L1 规则**：

- 异常只能在 L1 边界内捕获，**绝不跨 ABI**（宏已处理）。
- 不把 `std::string` 传给宿主：`std::string_view` 转 `char[]` 缓冲，或直接用 `const char*`。
- 不为每个 API 造对象：`Host` 是值类型，编译后就是一个指针。
- L1 不隐藏 `AstriumHostApi`：高级用户可以直接用 L0（逃生通道）。

### 5.4 L2：领域 API

```cpp
namespace astrium {

// 世界：只读视图 / 受控写 / 批量
class World {
public:
    std::uint16_t get(BlockPos p) const;                       // 0 = air
    bool set(BlockPos p, std::uint16_t state);
    std::size_t get_many(std::span<const BlockPos>, std::span<std::uint16_t> out) const;
    std::size_t set_many(std::span<const BlockPos>, std::span<const std::uint16_t>);
    ChunkView chunk(std::int32_t cx, std::int32_t cz) const;   // 只读段指针视图
};

// 实体 / 玩家：句柄 + 视图（不暴露对象图）
class Entity {
public:
    explicit Entity(AstriumEntityId id) : id_(id) {}
    float health() const;  bool alive() const;
private:
    AstriumEntityId id_;
};
class Player : public Entity {
public:
    std::string_view name() const;      // 指到事件/宿主缓冲，仅本 tick 有效
    void send_message(std::string_view) const;
    void teleport(BlockPos) const;
};

// 事件：类型化订阅（编译期 kind）
class EventBus {
public:
    template <class E, class Fn> Subscription<E> on(Fn&& fn);
    template <class E, class Fn> Subscription<E> on(int priority, Fn&& fn);
};

// 命令
void command(std::string_view name, std::function<void(CommandContext&)>);

// 调度
void post(Task);                                   // 下一 tick
PeriodicHandle every(std::uint32_t ticks, Task);   // 周期
void async(Task);                                  // 线程池（P4 后）

// tick 阶段（P4）
enum class TickPhase { pre, net_in, chunk_load, entity, block_tick, store_commit, writeback, post };
void on_phase(TickPhase, PhaseHandler);

} // namespace astrium
```

| 类型 | 语义 | 线程 | 失败模式 |
| --- | --- | --- | --- |
| `World::get/set` | 权威世界读写 | tick 线程 | 越界读 0 / 写返回 false |
| `World::get_many/set_many` | 批量，连续内存 | tick 线程 | 返回成功数 |
| `ChunkView` | 只读段指针 | tick 线程 | 未装载返回空视图 |
| `Entity` | 不透明 ID + 视图 | tick 线程 | 失效 ID 返回默认值 |
| `Player` | 实体 + 玩家能力 | tick 线程 | 下线后返回 false |
| `EventBus::on` | 类型化订阅 | tick 线程 | 返回 `Subscription`（`.ok()` 检查） |
| `Scheduler::post/every` | 延迟/周期 | 声明 | 任务抛异常 → 宿主捕获 + 禁用（P5） |
| `on_phase` | 阶段钩子 | tick 线程 | 只能在阶段白名单注册 |

**L2 与 L0 的关系**：L2 全部是 inline 包装，不增加 ABI 面；每增加一个 L2 类型，必须先有 L0 函数支撑。

### 5.5 L3：工具层

| 工具 | 设计 | 依赖 | 阶段 |
| --- | --- | --- | --- |
| 配置 | `Config`：TOML/JSON 子集解析（复用 `native/src/plugin/yaml.cpp`/`datapack/json.cpp` 的经验）；`get<T>`/`set<T>`；文件在 `plugin_data_dir` | 无（自研小解析器） | P2 |
| 日志 | `Logger`：分级 + 前缀 + 结构化字段（key=value），转发到宿主 `log()` | L0 | P1（已有 `log`） |
| 数据库 | `Db`：可选 SQLite（feature flag），插件自定义数据；默认不引入 | 可选第三方 | P5 |
| 网络 | `Net`：custom payload 注册/发送、包过滤钩子（P5 后） | L0 + C++ net | P5 |
| Metrics | `Metrics`：计数器/直方图，输出到 `plugin_data_dir/metrics.json` | 无 | P4 |

### 5.6 L4：SDK 与工具链

| 交付物 | 内容 | 验收 |
| --- | --- | --- |
| CMake 包 | `find_package(astrium)` → `astrium::plugin`；Windows/Linux 双平台 | 外部工程 3 行接入 |
| 模板 | `astrium new --template=minimal/event/world`；含 `astrium.toml` | `astrium new && cmake --build` 一次成功 |
| 调试 | PDB/符号 + minidump 生成 + `astrium symbolize` | 崩溃能定位到源码行 |
| Profiling | 内置 tracing ring（阶段耗时/事件耗时），导出 chrome trace | 可视化看到 P4 阶段 |
| 文档站 | 20 页：快速开始、ABI 参考、生命周期、线程模型、FAQ | 新用户 5 分钟跑通 |
| 包管理 | `astrium add <plugin>`（本地/URL），校验 ABI + 签名（可选） | 安装/卸载/回滚 |

---

## 6. 分阶段路线图

### 6.1 总览（6 个阶段）

| 阶段 | 目标 | 交付物 | 验收判据 | 预估人日 | 主要风险 | 状态 |
| --- | --- | --- | --- | --- | --- | --- |
| **P1** | 最小可用 ABI + 加载器 | `plugin.h` v1 冻结 + 加载器 + hello 样例 + `--astrium-bench` + 重载 | 事件派发 ≤ 5 ns；hello 端到端；ABI 不匹配拒绝；reload 成功 | **18–22** | ABI 冻结时点 / Windows only | 🟡 进行中（骨架已落地） |
| **P2** | 世界 / 方块完整 API | 批量方块、区块视图、方块实体、注册表查询、配置 | 批量 ≥ 10× Java；225 区块哈希一致；0 JNI 断言 | **26–34** | 语义边界（越界/未装载）/ 线程约束 | 🚧 |
| **P3** | 实体 / 玩家 API | 实体池视图、玩家状态、背包、聊天、命令 | 实体操作 ≥ 10× JNI；进服→移动→破块全链路 | **30–38** | 玩法子系统依赖 / 网络联调 | 🚧 |
| **P4** | 调度与并行 | 同步/异步/定时、tick 阶段钩子、多线程读、并行写域 | 纯 CPU 8 线程 ≥ 6×；阶段钩子无订阅者 ≤ 0.5 ns/tick；确定性 10 次一致 | **26–34** | 数据竞争 / 验收口径（I/O 限制） | 🚧 |
| **P5** | 热重载与隔离 | reload 安全化、SEH 捕获、minidump、崩溃自动禁用、内存配额（可选） | 1000 次 reload 无泄漏；100 次崩溃注入进程存活 | **22–30** | 悬垂指针 / TLS / 栈展开 | 🚧 |
| **P6** | 生态工具 | SDK、3 模板、包管理、调试器、profiling、文档站 | 从 0 到跑通 < 5 分钟；文档 20 页；trace 可视化 | **30–38** | 冷启动 / 文档质量 / 跨平台 | 🚧 |
| | **合计** | | | **152–196** | | |

> 预估口径：1 人日 = 6 小时有效编码 + 评审 + 门禁；不含跨团队等待。按 2 名工程师并行，约 **4–5 个月**；3 名约 **3–4 个月**（integration 成本上升）。
> **P1 已投入约 10–12 人日**（第 21 轮代码：`plugin.h` 208 行 + `host.cpp` 879 行 + `bench.cpp` 158 行 + `main.cpp` 接线 + `host.h`），剩余 6–10 人日。
> **P7（本文不排期的可选强化）**：代码签名、子进程隔离、tick 预算看门狗。仅在 P5 验收后按安全事件驱动，不计入上述人日。

### 6.2 P1：最小可用 ABI + 加载器（🟡 进行中）

**目标**：让一个第三方开发者能写一个 DLL、丢进目录、订阅事件、改方块、看到日志。

**交付物**：

1. `astrium/plugin.h` **v1 冻结**（补 `api_size`/`features` 或明确"v1 不加"；补 `AstriumEventHeader`）。
2. 加载器补全：Windows 稳定 + Linux 构建（`dlopen` 分支编译通过，基础冒烟）。
3. hello 样例：C 与 C++ 各一个，含取消回滚演示（`fixtures` 级，不进主门禁输出）。
4. `--astrium-bench` 在 Release `/O2` 的**发布级数字**（三次中位数，写入本文与 `docs/`）。
5. `astrium_host_reload` 的**最小安全验收**（单插件、无自建线程）。
6. ABI 拒绝加载测试（版本不匹配/缺导出/坏 DLL）与错误信息。

**验收判据**（全部可测）：

| # | 判据 | 方法 |
| --- | --- | --- |
| 1 | 派发 ≤ 5 ns/订阅者（Release） | `--astrium-bench`，`dispatch subs=1 synthetic` 三次中位 |
| 2 | 真实 DLL 跨模块回调 ≤ 8 ns/op | `--astrium-bench` + `bench_plugin.dll` |
| 3 | hello 插件端到端 | 加载 → 订阅 Tick → 改方块 → 读回 → 取消回滚，逐行断言 |
| 4 | ABI 不匹配拒绝 | 改 `api_version` 的坏插件，宿主打印双方版本并跳过 |
| 5 | reload 正确性 | 加载 → reload → 再订阅 → 事件仍只派发一次（不重复） |
| 6 | 零 JVM 路径 | `--astrium-bench` 不创建 JVM（日志无 `[host] jvm created`） |

**风险**：

| 风险 | 等级 | 缓解 |
| --- | --- | --- |
| ABI 冻结过早（后续字段不够用） | 中 | 冻结前补 `struct_size`/`features`；冻结后只加字段 |
| 冻结过晚（样例跟着改） | 中 | 以"hello 插件不改代码能跨 3 个 minor 版本"为冻结判据 |
| Linux 分支只是"能编译" | 中 | P1 末至少跑通 hello 加载（容器/CI） |
| reload 与 QSBR/事件泵交互 | 高 | reload 只在 tick 边界；P1 只验收"无自建线程"场景 |

### 6.3 P2：世界 / 方块完整 API（🚧）

**目标**：原生插件能做"世界级"逻辑（区域扫描、批量替换、地图渲染、反作弊）。

**交付物**：`block_get_batch` / `block_set_batch`；`ChunkView`（段指针只读视图）；方块实体查询；注册表查询（state ↔ 名称/属性）；配置工具（L3）；批量操作的错误语义（越界/未装载/只读）。

**验收判据**：

| # | 判据 | 方法 |
| --- | --- | --- |
| 1 | 批量读 ≥ 10× Java 逐格 | 同机同口径，1M 格，三次中位 |
| 2 | 批量写 ≥ 10× Java 逐格 | 100K 格 |
| 3 | 批量写后哈希一致 | 与逐格写结果比对 storehash |
| 4 | 区块视图与权威数据逐格一致 | 随机采样 10K 格 |
| 5 | 越界/未装载返回 0，不崩溃 | 边界用例（y=-65、未分配段、未装载区块） |
| 6 | 0 JNI 断言 | 静态扫描 + 运行计数 |

**风险**：批量 API 的"部分成功"语义容易被误用；线程约束（批量写只能在 tick 线程）需要在类型/文档双重强调。

### 6.4 P3：实体 / 玩家 API（🚧）

**目标**：原生插件能做"玩家级/实体级"逻辑（活动、统计、经济、反作弊、简单玩法）。

**交付物**：实体池视图（ID + 生命/位置/状态）；玩家状态（位置/游戏模式/背包查询）；聊天收发；命令注册；实体事件（伤害/死亡/生成/销毁）；与原网络层（774）联调。

**验收判据**：

| # | 判据 | 方法 |
| --- | --- | --- |
| 1 | 实体读（生命/位置）≥ 10× JNI | 1M 次 |
| 2 | 进服→移动→破块→放块→聊天 全链路 | 真实客户端（离线模式）或协议级脚本 |
| 3 | 事件与 Bukkit 兼容层不重复派发 | 同一事件只进一次宿主 | 
| 4 | 玩家下线后句柄安全 | 下线 → 调 API → 返回 false，不崩溃 |
| 5 | 背包/聊天 API 语义与 Bukkit 对齐（子集） | 对照表 + 用例 |

**风险**：P3 依赖玩法子系统（AI/物理/背包语义），若 P3 期间四柱的玩法仍为 0，则"完整玩家 API"只能做到"协议级状态"，不能做到"游戏级行为"——**验收判据要按"协议级"写，不能按"游戏级"写**。

### 6.5 P4：调度与并行（🚧）

**目标**：原生插件能声明"我在哪个阶段、哪个线程"运行；世界读可以并行；写按区域串行。

**交付物**：`schedule`/`every`/`async`；8+ tick 阶段钩子；多线程只读世界 API；区域写域（依赖 M3）；确定性事件顺序（层级 + 注册序）。

**验收判据**：

| # | 判据 | 方法 |
| --- | --- | --- |
| 1 | 纯 CPU tick 阶段 8 线程 ≥ 6× | Release；同数据；三次中位 |
| 2 | 区块装载 8 线程 ≥ 1.8× | 沿用 M1 基线（I/O 限制，不承诺线性） |
| 3 | 阶段钩子无订阅者开销 ≤ 0.5 ns/tick | 微基准 |
| 4 | 确定性：1/2/4/8 线程哈希一致 | 10 次重复 |
| 5 | 无丢事件 / 无数据竞争 | 压测 + 审计 |

**风险**：并行正确性是全项目最高风险（`docs/多核路线图.md` M2–M4）；"8 线程线性加速"这个目标**必须限定在纯 CPU 阶段**，不能拿 I/O 受限的区块装载去凑。

### 6.6 P5：热重载与隔离（🚧）

**目标**：不重启换插件；插件崩溃不带走服务端；内存可观测。

**交付物**：reload 安全化（指针/订阅/线程/TLS/析构检查）；SEH 捕获 + minidump；崩溃自动禁用；内存配额（可选）；插件 A/B 交替加载。

**验收判据**：

| # | 判据 | 方法 |
| --- | --- | --- |
| 1 | 1000 次 reload RSS 增长 < 5 MB | 压测脚本 + RSS 采样 |
| 2 | 崩溃注入 100 次进程存活 | 故意空指针/除零插件 |
| 3 | 崩溃信息可定位 | minidump + 符号解析到源码行 |
| 4 | 卸载后无回调 | 卸载 → 触发旧事件 → 计数为 0 |
| 5 | 有自建线程的插件被拒绝/警告 | 插件 metadata 声明 + 运行时检测 |

**风险**：SEH 与 C++ 异常/栈展开的交互复杂；TLS 析构顺序在 DLL 卸载时是经典坑；**明确不承诺"任意插件都能安全重载"**，只承诺"可检测失败 + 文档化边界"。

### 6.7 P6：生态工具（🚧）

**目标**：新用户 5 分钟跑通；开发者有调试/profiling；插件可分发。

**交付物**：SDK（CMake 包 + 3 模板 + `astrium new/build`）；包管理（本地/URL）；调试器（minidump + 符号）；profiling（trace 导出）；文档站 20 页；示例库（5 个）。

**验收判据**：

| # | 判据 | 方法 |
| --- | --- | --- |
| 1 | 从 clone 到 hello world < 5 分钟 | 秒表 + 干净环境脚本 |
| 2 | 3 个模板都能一次构建成功 | CI 矩阵 |
| 3 | 文档站 20 页可访问、含 ABI 参考 | 链接检查 |
| 4 | trace 能看到阶段耗时 | 示例 trace 文件 |
| 5 | 包管理安装/卸载/回滚 | 脚本用例 |

**风险**：工具链是"无底洞"，必须用"5 分钟"作为硬约束，否则会无限扩张。

### 6.8 关键路径与依赖

```
P1（ABI 冻结）
  └─► P2（世界/方块）─┬─► P3（实体/玩家）─┐
                      └─► P4（调度/并行）─┴─► P6（生态工具）
P5（热重载/隔离）依赖 P1 的加载器 + P4 的线程模型
P4 依赖 M2（指针表代际）/ M3（区域写入口）
```

**关键路径**：P1 → P2 → P4 → P6。P3 与 P4 可并行（不同代码域）；P5 可在 P2 后并行启动，但**验收要等 P4 的线程模型**。

---

## 7. 与兼容层的关系：三层生态并存

### 7.1 三层架构与激活策略

```
                       ┌──────────────────────────────────────────┐
                       │          统一事件总线（§7.2）             │
                       └───────┬──────────────┬──────────────┬────┘
                               │              │              │
                    ┌──────────▼───┐  ┌───────▼──────┐  ┌────▼─────────┐
                    │ 第一层 原生   │  │ 第二层 Bukkit │  │ 第三层 模组    │
                    │ C ABI / DLL  │  │ jar / JVM    │  │ 影子层+Mixin  │
                    └──────┬───────┘  └───────┬──────┘  └────┬─────────┘
                           │                  │              │
                    ┌──────▼──────────────────▼──────────────▼─────┐
                    │        C++ 权威核心（世界/tick/网络/注册表）    │
                    └───────────────────────────────────────────────┘
```

**共存原则**：三层是**按需激活**的独立能力，不是"编译期全开"。默认运行时三层都不激活，输出逐字不变（证据：`CapabilityRegistry` 的"零激活、零日志"硬约束；`ModLoader` 的零输出契约；`native/src/host/main.cpp` §"兼容层懒加载"：影子树与 ASM 只在请求模组能力时进 classpath）。

| 层 | 触发条件 | 激活组件 | 默认开销 | 失败隔离 |
| --- | --- | --- | --- | --- |
| 原生 | `--astrium-plugins <dir>`（未来 `MCCHAJIAN_ASTRIUM_PLUGINS`） | `astrium_host` 加载器 | 0（不初始化） | 坏 DLL 跳过，其余插件继续 |
| Bukkit | `--plugins <dir>` / `MCCHAJIAN_PLUGINS_DIR` / manifest | `PluginLoader` + Bukkit 壳 | 0（类不加载） | 坏 jar 跳过；失败明确打印 |
| Fabric/Forge | `--mods <dir>` / `MCCHAJIAN_MODS_DIR` / `-Dmcchajian.mods.dir` | `ModLoader` + 影子层 + ASM + Mixin | 0（类不加载） | 坏模组跳过；mixin 失败明确报错 |

**懒加载的三条硬约束**（已落地，作为后续扩展的红线）：

1. 未被请求的能力：**一行日志都不打**（否则所有既有门禁基线失效）。
2. 激活失败只记一条错误，**不向宿主抛异常**，不影响其它能力。
3. 激活顺序 = 依赖拓扑序（模组依赖影子层），卸载 = 逆序。

### 7.2 统一事件总线（规划）

**目标**：一个事件（如"方块被破坏"）可以被三种插件同时订阅；优先级可跨生态排序；取消语义一致；线程亲和明确。

#### 7.2.1 事件标识

```
EventId = FNV-1a(origin + ":" + name)
  origin ∈ { astrium, bukkit, fabric, forge }
  name   = 规范名（如 block.break / player.join / tick）
```

- 三层各自的事件在**同一张统一表**里注册；同名事件做**语义合并**（如 `astrium:block.break` 与 `bukkit:block.break` 合并为一个"方块破坏"事件，来源只影响"谁先收到"）。
- 合并规则必须显式登记在白名单里（不是自动猜测）；合并失败时保持两个独立事件，宁可不合并。

#### 7.2.2 跨生态优先级映射

统一优先级：`0..1000`，**数值越小越先执行**，`1000` 保留给只读观察者。

| 统一值 | 语义 | Bukkit `EventPriority` | Fabric 阶段 | Forge 阶段 |
| --- | --- | --- | --- | --- |
| 100 | 最早，可改 | `LOWEST` | 事件默认 | 事件默认 |
| 200 | 早 | `LOW` | — | — |
| 400 | 默认 | `NORMAL` | 默认 | 默认 |
| 600 | 晚 | `HIGH` | — | — |
| 800 | 很晚 | `HIGHEST` | — | — |
| 900 | 只读观察，禁止改 | `MONITOR` | — | — |
| 300 / 700 | 阶段钩子 | — | `START` / `END` | `Phase.START` / `Phase.END` |

**排序保证**：`(priority, tier, registration_seq)` 字典序。

- `priority`：语义优先级（上表）。
- `tier`：同优先级时的生态顺序（原生 → Bukkit → 模组），**仅用于确定性**，不用于语义。
- `registration_seq`：同 tier 内的注册顺序；跨进程重启时必须稳定（按插件 id 字典序 + 插件内订阅顺序）。

#### 7.2.3 取消语义

| 规则 | 说明 |
| --- | --- |
| 取消是单向的 | 一旦某监听器写 `cancelled=1`，后续监听器看到的是"已取消"，不能恢复 |
| `MONITOR` 只读 | 统一值 900 的监听器禁止写 `cancelled`（写入被忽略并记一次警告） |
| 回滚由宿主执行 | 事件语义决定回滚动作（方块破坏回滚到 `prev_state`；放置取消则放弃写入） |
| 与 Bukkit 对齐 | `HIGHEST`/`MONITOR` 看到 `isCancelled()==true`；`ignoreCancelled` 语义由 L1 提供 |

#### 7.2.4 线程亲和

| 事件类别 | 线程 | v1 是否允许 |
| --- | --- | --- |
| 世界/方块/实体/玩家/命令 | tick 线程 | ✅ |
| 网络收包（pre-decode） | 网络线程 | 🚧（P4，需声明 `ASTRIUM_EV_FLAG_ASYNC`） |
| 定时器 | tick 线程 | ✅（P4） |
| 异步任务完成回调 | 线程池线程 | 🚧（P4，需显式线程亲和） |

**规则**：事件结构里带 `flags` 位（`ASYNC`/`CANCELLABLE`/`MONITOR_ONLY`），插件必须按声明使用；未声明线程亲和的事件一律在 tick 线程派发。

#### 7.2.5 性能预算

| 场景 | 目标开销 | 验证 |
| --- | --- | --- |
| 只有一层激活 | 退化为该层原路径 + 1 次判空（≤ 0.5 ns/事件） | 微基准 |
| 三层激活，单订阅者 | ≤ 5 ns（原生）+ 兼容层自身成本 | 微基准 |
| 无订阅者 | ≤ 1 ns/事件（空桶检查） | 微基准（同量级参考：round-16 事件环满快路 0.89 ns/条） |
| 总线路由 | ≤ 1 ns/事件（预排序桶，无分配） | 微基准 |

**设计约束**：统一总线**不能**变成"所有事件先序列化再分发"。它必须是"预合并的桶 + 函数指针"，否则会把原生的 5 ns 优势吃掉。

### 7.3 跨生态互操作（能做多少、代价是什么）

**三原则**：

1. **只传 POD**：跨生态调用不传 Java 对象、不传 STL 容器、不传异常。
2. **只在 tick 线程调**：跨生态调用默认同步（tick 线程）；异步调用必须显式声明，否则拒绝。
3. **所有权不跨边界**：谁分配谁释放；跨生态只传"借用指针 + 生命周期 = 本次调用/本 tick"。

| 方向 | 方案 | 限制 | 阶段 |
| --- | --- | --- | --- |
| 原生 → Bukkit 插件 | 宿主提供"Java 服务桥"：Java 侧注册一个 `ServiceShim`（C 函数表），原生插件通过 `call_service("bukkit:xxx", POD)` 调用；宿主负责封送到 tick 线程 | 每次调用 1 次 upcall（约 8 ns）+ 封送；只能传 POD；异常在 Java 侧捕获转错误码；不能持有 Java 对象 | P6 |
| Bukkit 插件 → 原生插件 | 原生插件向宿主注册 `AstriumService`（名称 + 函数表 + 版本）；Java 侧生成薄适配类（JNI 调用函数表），或用统一命令总线 | 需 ABI 版本校验；不传 Java 对象；Java 侧不能直接持有原生指针 | P6 |
| 原生 → Fabric/Forge 模组 | 只通过**统一注册表 / 统一事件总线**交互；不直接调 Java 对象 | 模组对象生命周期不可控；映射版本耦合；越界访问会破坏模组假设 | P6+ |
| Fabric/Forge 模组 → 原生 | 模组通过宿主暴露的稳定 C 入口（JNI/FFM 包装）调用原生内核 | 必须 POD 参数；不能传 `std::string`；调用频率高时 JNI 成本仍在 | P6+ |
| Bukkit ↔ Fabric/Forge | **不直接互调**；通过统一事件总线或中性服务（如经济/权限） | 避免类加载器污染与 NMS 映射冲突 | P6+ |

**典型互操作场景（设计目标）**：

1. 原生反作弊插件检测到异常移动 → 通过统一命令总线让 Bukkit 插件执行 `/kick`。
2. Bukkit 经济插件提供 `economy:withdraw` 服务 → 原生活动插件调用（POD 参数：UUID 两 long + 金额 long）。
3. Fabric 模组注册的自定义方块 → 原生扫描插件读取其 state（经统一注册表映射到 stateId）。
4. 原生调度器在 tick 阶段通知模组（通过事件总线镜像）→ 模组不需要知道原生 ABI。

**互操作的失败模式（必须显式失败，不静默）**：

| 失败 | 行为 |
| --- | --- |
| 服务名不存在 | 返回 `ASTRIUM_ERR_NO_SERVICE`，打印可用服务列表 |
| 服务版本不匹配 | 返回 `ASTRIUM_ERR_VERSION`，不降级调用 |
| 跨线程调用 | 拒绝并返回 `ASTRIUM_ERR_WRONG_THREAD` |
| 对端崩溃 | 宿主捕获（P5）→ 服务标记失效 → 后续调用快速失败 |
| 参数越界 | 返回 `ASTRIUM_ERR_INVALID_ARG`，不写入 |

### 7.4 性能隔离：兼容层不能拖慢原生层

| 隔离项 | 机制 | 验收 |
| --- | --- | --- |
| 类加载隔离 | 未请求的能力不加载任何类（包括加载器自身） | 默认运行类加载计数 = 0；输出逐字不变 |
| 事件隔离 | 原生派发桶与兼容层桶分离，原生路径不经过 Java | 原生事件 5 ns 不受 Bukkit 监听器数量影响 |
| 内存隔离 | 原生插件与 JVM 堆不共享分配器 | 原生插件崩溃/泄漏不触发 JVM OOM（反之亦然，P5 配额） |
| 线程隔离 | 兼容层在主线程；原生异步任务有独立线程池 | 原生 8 线程压测时 Bukkit 事件延迟不劣化（目标） |
| 启动隔离 | 懒加载使"不用就不付费" | 默认启动时间与当前一致（±1%） |

**需要警惕的反模式**：为了"统一"而把原生事件先转成 Java 对象再派发。这会把 5 ns 变成 100 ns+，是**必须禁止**的设计（评审红线）。

### 7.5 三层并存的治理风险

| 风险 | 表现 | 治理 |
| --- | --- | --- |
| 事件顺序争议 | Bukkit 开发者期望 `MONITOR` 最后，原生开发者期望低延迟 | 统一优先级表 + 文档 + 冲突报告 |
| 双重取消/回滚 | 两种插件都取消同一事件 | 取消幂等；回滚由宿主统一执行一次 |
| 线程模型冲突 | 模组假设单线程，原生插件多线程 | 模组激活时强制 `--threads 1` 兼容模式（`三方同时装载` §3.4 已提出） |
| 崩溃耦合 | 原生插件崩溃带走整个进程（含 JVM 插件） | SEH + 可选子进程隔离（P5/P7） |
| 版本三元组 | 宿主版本 × ABI 版本 × MC 版本 | 加载时打印三元组；不匹配明确拒绝 |
| 开发者困惑 | "我该用哪层？" | §1.3 决策规则写进文档首页；SDK 模板给默认建议 |

---

## 8. 风险与不做的事

### 8.1 明确不做什么（14 条）

| # | 不做 | 为什么不做 |
| --- | --- | --- |
| 1 | **不重写完整 NMS** | 影子层 + 分发表是"按需实现"，2281 项里 9 项已实现、其余显式抛错；完整重写 = 重写 Minecraft，不是本项目目标 |
| 2 | **不模拟完整 Forge 事件总线 / ModLauncher** | `ModLoader` 已声明：Forge 入口点只做"注解扫描 + 构造 + 无参 initialize"；需要 Forge 运行时的模组会 `NoClassDefFoundError`，我们明确报错而不是假装支持 |
| 3 | **不做 Java 插件沙箱** | Bukkit/Fabric/Forge 插件本来就是完全信任代码；做沙箱会破坏兼容性 |
| 4 | **不做原生插件沙箱（安全意义上）** | 原生插件是**代码执行**：可以读文件、开 socket、改任意内存。SEH 只兜"故障"，不兜"恶意"。见 §8.3 |
| 5 | **不承诺跨大版本 ABI 兼容** | v1 内只加不改；v2 是破坏性升级，给双版本窗口，但不承诺"v1 插件永远能用" |
| 6 | **P5 前不承诺 Linux 生产可用** | 代码有 `dlopen` 分支，但没验证；不能拿"能编译"当"支持" |
| 7 | **不同时支持多协议版本** | 写死 774（1.21.11）；多版本是 ViaVersion 的领域，不做 |
| 8 | **不做完整玩法子系统（AI/光照/红石/结构/流体）** | 除非兼容层/真实模组驱动；否则是无底洞（`三方同时装载` §3.3 已列 3–6 月/项） |
| 9 | **不做脚本层（Lua/JS）** | 已有 C ABI；脚本层是另一个产品决策，不在本规划 |
| 10 | **不做客户端 mod 兼容** | mod 的客户端半边需要客户端渲染/协议扩展；服务端无法替代 |
| 11 | **不做多进程/多服务器编排** | 单进程三层已经足够复杂；多进程是运维层的问题 |
| 12 | **不承诺"热重载 100% 安全"** | 只承诺"可检测失败 + 文档化边界"；任意插件（自建线程/TLS/静态状态）不可能无条件安全 |
| 13 | **不宣称"整机性能超过 Paper"** | 没有同工作负载基准；`docs/性能横向对比.md` §0 已明确拒绝这种宣称 |
| 14 | **不做"把原生插件劫持进 Bukkit"的方案** | 两套生命周期/线程模型冲突，收益低、风险高；只做 §7.3 的显式互操作 |

### 8.2 ABI 稳定性承诺

#### 8.2.1 v1 冻结清单（P1 末必须逐项签字）

| # | 冻结项 | 内容 |
| --- | --- | --- |
| 1 | 版本号 | `ASTRIUM_ABI_VERSION = 1`；`AstriumPluginInfo.api_version` 必须相等 |
| 2 | 调用约定 | Windows x64 `__cdecl`；Linux `default` 可见性 |
| 3 | 导出符号 | `astrium_plugin_init/enable/disable`（必需）、`astrium_plugin_set_self`（可选） |
| 4 | 枚举数值 | 5 类事件 kind 的数值不可变；新 kind 只能追加 |
| 5 | 事件结构 | `AstriumBlockEvent`/`AstriumPlayerEvent`/`AstriumTickEvent` 字段偏移不可变；扩展只追加 |
| 6 | 宿主函数表 | v1 的 7 个函数签名不可变；新函数只能追加（配 `struct_size`） |
| 7 | 所有权 | 插件拥有的字符串/内存与宿主拥有的指针边界（`plugin.h` 已写明） |
| 8 | 错误模型 | 返回码语义（0 成功 / <0 失败；`last_error` 查询） |
| 9 | 线程模型 | v1 单线程；跨线程 API 未定义 |
| 10 | 头文件哈希 | 冻结后生成 `plugin.h` 黄金哈希；改动必须走 ABI 评审 |

#### 8.2.2 演进矩阵

| 变更类型 | v1.x | v2 | 例子 |
| --- | --- | --- | --- |
| 新增函数 | ✅ 允许（追加 + `struct_size`） | ✅ | `block_get_batch` |
| 新增事件 kind | ✅ 允许（追加枚举值） | ✅ | `EV_CHUNK_LOAD` |
| 新增事件字段 | ✅ 允许（追加 + `struct_size`） | ✅ | 事件加 `player_id` 之外的字段 |
| 改字段顺序/类型 | ❌ 禁止 | ✅ | 不允许在 v1 做 |
| 改函数签名 | ❌ 禁止 | ✅ | 用新函数替代 |
| 改枚举数值 | ❌ 禁止 | ❌ 永远禁止 | 保持二进制兼容 |
| 移除函数/字段 | ❌ 禁止（只弃用） | ✅（v2，经弃用周期） | 弃用 ≥ 1 minor 后移除 |

#### 8.2.3 兼容性验证（每次发布）

1. **黄金头文件**：`plugin.h` 的哈希与上一发布比较；不兼容改动直接阻断。
2. **样例二进制**：P1 冻结时编译的 hello 插件 DLL，必须能被之后所有 v1.x 宿主加载（跨 minor 二进制兼容）。
3. **拒绝测试**：v2 插件加载到 v1 宿主必须被明确拒绝（不是崩溃）。
4. **ABI 门禁**：CI 新增 `astrium-abi` 步骤（编译 + 加载 + 哈希 + 拒绝用例）。

### 8.3 安全模型（必须写进用户文档）

**核心事实：原生插件 = 任意代码执行，没有沙箱。**

| 威胁 | 说明 | 缓解 | 是否解决 |
| --- | --- | --- | --- |
| 崩溃（空指针/除零） | 插件 bug 带走进程 | SEH 捕获 + minidump + 自动禁用（P5） | 部分（只 Windows） |
| 死循环 | 插件卡死 tick | 未来：tick 预算 + 看门狗（P5/P7） | 未解决 |
| 内存耗尽 | 插件无限分配 | 配额 + RSS 观测（P5 可选） | 未解决 |
| 数据破坏 | 插件写坏世界 | 只读视图 + 写接口审计 + 备份 | 部分 |
| 越权（读文件/开网络） | 插件有进程权限 | **无技术缓解**；靠信任 + 代码签名（P7 可选） | 未解决（文档化） |
| 供应链（恶意 DLL） | 用户装了坏插件 | 哈希/签名校验（P7 可选）；默认只从可信目录加载 | 未解决 |

**与三大生态的对比（诚实）**：

- Bukkit / Fabric / Forge 插件**同样没有安全沙箱**（Bukkit 插件能反射、能开 socket；模组能注入任意字节码）。所以"原生插件不安全"不是相对劣势。
- 真正的差别是**崩溃半径**：JVM 插件抛异常可被捕获；原生插件故障 = 进程故障。这就是为什么 P5 的 SEH/minidump 是**必须做**而不是锦上添花。
- **SEH 不是安全边界**：它只能兜硬件异常，不能阻止恶意代码。任何"用 SEH 做沙箱"的说法都是错的，本文明确否定。

**给用户的安全声明模板**（P1 文档就放）：

> Astrium 原生插件以宿主进程权限运行，等同于你直接运行该 DLL。请只安装来源可信的插件；宿主不提供安全沙箱。宿主会捕获插件崩溃并尝试隔离，但这不构成安全保证。

### 8.4 风险登记表

| # | 风险 | 概率 | 影响 | 缓解 | 触发指标 | 责任阶段 |
| --- | --- | --- | --- | --- | --- | --- |
| R1 | ABI 冻结后不够用（字段/函数缺失） | 中 | 高 | 冻结前补齐 `struct_size`/`features`；v2 双窗口 | 冻结后 3 个月内出现"必须破坏 ABI"的需求 | P1 |
| R2 | 性能目标达不到（2–5 ns） | 中 | 高 | 先测再承诺；分桶 + 直接指针 + `/O2`；不达标注明 | `--astrium-bench` 中位 > 5 ns | P1 |
| R3 | 热重载不安全（悬垂指针/TLS） | 高 | 高 | 只承诺"可检测失败"；P5 前不给生产建议 | reload 压测 RSS 增长 > 阈值 | P5 |
| R4 | 并行化引入数据竞争 | 高 | 高 | M2/M3 前置；Release 验收；10 次一致性 | 哈希不一致/事件顺序变化 | P4 |
| R5 | SEH 与 C++ 异常/栈展开冲突 | 中 | 中 | 只在 C ABI 边界捕获；不跨 C++ 栈帧 | 崩溃捕获后状态不一致 | P5 |
| R6 | Linux/跨平台验证不足 | 高 | 中 | P2 起进 CI；容器冒烟 | 仅 Windows 有 CI 证据 | P2 |
| R7 | 生态冷启动（没人写原生插件） | 高 | 高 | 兼容层导流；SDK 5 分钟；先做 2–3 个官方示例插件 | 6 个月内第三方插件数 = 0 | P6 |
| R8 | 兼容层与原生层事件语义冲突 | 中 | 中 | 统一事件总线白名单合并；冲突报告 | 同一事件两种语义 | P6 |
| R9 | 文档把"规划"写成"已实现" | 中 | 高 | 本文 §0.5/§4.15 的诚实清单；发布前逐条核对 | 对外材料出现 🚧 项当 ✅ | 全阶段 |
| R10 | 影子层/模组兼容的版本漂移拖累 ABI | 中 | 中 | ABI 与 MC 版本解耦（N14）；模组兼容不阻塞 ABI | ABI 变更被模组映射绑架 | P2+ |
| R11 | 人员/排期（152–196 人日） | 中 | 高 | 按 2–3 人并行排期；P1/P2 先出可用价值 | 进度偏差 > 30% | 全程 |
| R12 | GPLv3 许可未决议（既有风险） | 高 | 高 | 需人工拍板；不影响内部开发，影响分发 | 对外分发前未决 | P6 |

---

## 9. 度量、验收与门禁

### 9.1 口径纪律（沿用仓库既有规则）

1. **数字必须带口径**：`[实测]` / `[基线]`（任务给定）/ `[引用]`（外部公布）/ `[未实测]`。
2. **Debug 与 Release 不混排**：Debug `/Od` 数字只能用于回归对比；对外性能必须 Release `/O2`。
3. **不拿单点原语冒充整机性能**：4–6 ns 的方块读 ≠ "服务器比 Paper 快"（`docs/性能横向对比.md` §0）。
4. **不挑最小值**：报三次中位数 + ops 数 + 总耗时；异常值要解释。
5. **未实现的不许写"已优化"**：本文所有 🚧 项在对外材料里必须保留 🚧。

### 9.2 基准协议

| 项 | 规定 |
| --- | --- |
| 构建 | Release `msvc-x64-rel`（并行验收必须）；Debug 仅回归 |
| 预热 | ≥ 10% 迭代数；JIT 场景 ≥ 100K 次 |
| 采样 | 三次运行取中位；报 min/median/max |
| 机器 | 同一台、同一电源计划、无其它负载；记录 CPU 型号 |
| 反优化 | 结果写 `volatile` sink；关键路径检查汇编 |
| 外部基线 | 90 ns（JNI）/ 75 ns（影子）只作比值，标注"任务给定" |
| 产物 | 输出写入 `build/bench/`（临时）与 `docs/audits/`（发布级）并附在交付记录里 |

### 9.3 指标表（每阶段可验收）

| 指标 | 目标 | 测量方法 | 产物 |
| --- | --- | --- | --- |
| 原生事件派发（1 订阅者） | ≤ 5 ns | `--astrium-bench` | `bench-dispatch.txt` |
| 原生事件派发（8 订阅者） | ≤ 8 ns | 同上 | 同上 |
| 真实 DLL 跨模块回调 | ≤ 8 ns | `--astrium-bench` + `bench_plugin.dll` | 同上 |
| `block_get`（原生 API） | ≤ 10 ns | `--astrium-bench` | `bench-block.txt` |
| 批量读 1M 格 | ≥ 10× Java 逐格 | 对比脚本 | `bench-batch.txt` |
| 批量写 100K 格 | ≥ 10× Java 逐格 | 同上 | 同上 |
| 8 线程纯 CPU 阶段 | ≥ 6× | Release 压测 | `bench-mt.txt` |
| 区块装载 8 线程 | ≥ 1.8×（I/O 限制） | 沿用 M1 | `docs/第18轮` 口径 |
| 1000 次 reload | RSS 增长 < 5 MB | 压测脚本 | `reload-stress.txt` |
| 100 次崩溃注入 | 进程存活率 100% | 故障注入脚本 | `crash-inject.txt` |
| 默认运行零开销 | 输出逐字不变；启动 ±1% | 与基线 diff + 计时 | `lazy-zero.txt` |
| 新用户 5 分钟 | 从 clone 到 hello world | 秒表脚本 | `quickstart.txt` |

### 9.4 新增门禁建议（P1 起）

| 门禁 | 检查 | 失败即阻断 |
| --- | --- | --- |
| `verify-astrium-abi` | `plugin.h` 黄金哈希；样例插件跨版本加载；坏 ABI 拒绝 | 是 |
| `verify-astrium-bench` | 派发/读/批量阈值（Release） | 是（性能回退 > 20%） |
| `verify-astrium-hello` | 加载 → 订阅 → 改方块 → 取消回滚逐行断言 | 是 |
| `verify-astrium-reload` | reload 100 次 + 事件不重复 + RSS | 是 |
| `verify-astrium-isolation` | 崩溃注入后进程存活 + 其余插件正常 | 是 |
| `verify-lazy-zero` | 默认运行输出与基线逐字一致 | 是 |

### 9.5 阶段 DoD（Definition of Done）

一个阶段算"完成"，必须同时满足：

1. 交付物全部落地（代码 + 文档 + 契约）。
2. 验收判据全部有**可复现命令 + 产物**。
3. 新增门禁进 CI，全绿。
4. 独立审计（沿用仓库"每轮独立审计"铁律）无 A 级问题。
5. 本文档更新状态（✅/🟡/🚧），不把未完成写成完成。

---

## 10. 附录

### 10.1 术语表

| 术语 | 含义 |
| --- | --- |
| Astrium | 本工程对外品牌名（`AstriumCore`），包名保留 `mcchajian` |
| 原生插件 | 以 `.dll`/`.so` 形式加载、走 C ABI 的插件 |
| L0–L4 | 本文的 API 分层（C ABI / C++ 头 / 领域 / 工具 / SDK） |
| 影子层 | 生成的三命名空间 NMS 类树（mojang / intermediary / SRG），转发到同一张 C++ 分发表 |
| 分发表 | 2281 项 `mc_shadow_method_entry`，9 项有 C++ handler，其余显式抛错 |
| 段指针表 | store 的 3 KiB 视图：按区块 × 24 段给出段内存指针，供 0 JNI 直读 |
| QSBR | 基于 epoch 的延迟回收（读者注册 epoch，段先进 retire 列表） |
| 能力注册表 | 兼容层懒加载机制：按环境变量/参数激活 Bukkit/模组/影子能力，默认零激活 |
| 零输出契约 | 未请求能力时不打印任何行，保证既有门禁基线逐字不变 |
| tick 阶段 | C++ tick 循环的内部阶段（pre/net/chunk/entity/blocktick/commit/writeback/post） |
| 三层 | 原生 / Bukkit / Fabric-Forge 兼容层 |

### 10.2 证据索引（本文引用 → 仓库位置）

| 本文结论 | 证据 |
| --- | --- |
| C++ 宿主 + 嵌 JVM | `native/src/host/jvm_host.cpp`；`build/tmp/_astrium_baseline_stdout.txt` |
| 方块读 4–6 ns / 0 JNI | `docs/audits/2026-12-10-round16.md` §2.3；`docs/C++优先准则与搬运度矩阵.md` §8.3 |
| 方块写 ~10 ns（旧 90 ns） | `docs/第16轮-交付记录.md` §3；`docs/audits/2026-12-10-round16.md` §2.1 |
| 纯 JNI 7.6–8.0 ns | `docs/audits/2026-12-10-round15.md` §2.3 |
| 事件派发 29.5 ns / 0 分配 | `docs/性能横向对比.md` §2；`docs/语言归属与开销量化.md` §2.3 |
| 实体池 64×48 B / getHealth 0 JNI | `docs/当前完成度与差距评估.md` §一；`docs/contracts/entity-pool-v1.md` |
| 区块 800 chunks/s / 1.88× 多核 | `docs/性能横向对比.md` §2；`docs/第18轮-交付记录.md` §1 |
| 影子表 2281 / 9 实现 | `tools/codegen/gen-nms/out/cpp/shadow_dispatch_table.h` |
| Java 成本 +58.3 MB / 启动 49% | `docs/语言归属与开销量化.md` §2.1–2.2 |
| Bukkit 插件加载 | `java/rt/src/com/mcchajian/rt/plugin/PluginLoader.java` |
| Fabric/Forge 模组加载 + Mixin 子集 | `java/rt/src/com/mcchajian/rt/mod/ModLoader.java`；`java/rt/src/com/mcchajian/rt/mixin/MixinScanner.java` |
| 懒加载/零输出契约 | `java/rt/src/com/mcchajian/rt/capability/CapabilityRegistry.java`；`native/src/host/main.cpp` §"兼容层懒加载" |
| 网络 774 | `native/src/net/`；`docs/三方同时装载-完整兼容实现计划.md` 附录 |
| 原生 ABI 草案 | `native/include/astrium/plugin.h`；`native/src/astrium/host.{h,cpp}` |
| 基准工具与外部基线 | `native/src/astrium/bench.cpp`（90/75 ns 常量 + 未实测声明） |
| QSBR / 段代际 | `native/src/bridge/storeview.h` §R3 |
| 高熵写回 741 ms/区块（未优化短板） | `docs/第14轮-交付记录.md`；`docs/性能横向对比.md` §4.2 |
| 三生态同时装载的可行路径 | `docs/三方同时装载-完整兼容实现计划.md` |
| 早期"不可能三角"结论 | `docs/三生态共存不可能三角.md`（本文 §1.4 修正为分层保真） |

### 10.3 待决问题（交给 lead/架构评审）

| # | 问题 | 影响 | 建议 |
| --- | --- | --- | --- |
| Q1 | ABI v1 是否现在就加 `struct_size`/`features`？ | 决定未来 2 年的演进成本 | **加**（现在成本最低） |
| Q2 | 原生插件默认优先级是多少（400 还是 500）？ | 影响与 Bukkit 插件的事件顺序语义 | 400（与 NORMAL 对齐） |
| Q3 | P3 验收按"协议级"还是"游戏级"？ | 决定是否被玩法子系统阻塞 | 协议级（游戏级延后） |
| Q4 | Linux 是否进 P1 还是 P2？ | 影响跨平台承诺 | P2 进 CI 冒烟 |
| Q5 | 是否做子进程隔离（P7）？ | 安全模型上限 | 先文档化风险，R5 后再评估 |
| Q6 | 统一事件总线是否在 P6 前做？ | 三层体验一致性 | P6 做最小版（方块/玩家/tick） |
| Q7 | 原生插件是否允许直接调 JNI/Java？ | 破坏"无边界"叙事 | 默认禁止（仅服务桥） |
| Q8 | 官方示例插件做哪 3 个？ | 决定冷启动 | 区域扫描 / 反作弊移动 / 方块统计 |
| Q9 | GPLv3 许可证如何决议？ | 对外分发阻断（既有风险） | 人工拍板，P6 前 |

### 10.4 变更记录

| 版本 | 日期 | 变更 |
| --- | --- | --- |
| v0.1 | 2026-12-10 | 初稿：定位、四列对比矩阵（12 维）、14 项原生独有、L0–L4 API 纲要、P1–P6 路线图、三层生态与互操作、风险与不做清单、度量门禁 |

---

> **最后一句（也是本文的验收标准）**：
> 如果三年后回看，这份规划最大的价值不是"我们做了原生生态"，而是**我们清楚地说出了哪些事只有原生能做、哪些事我们永远不如三大生态**。前者决定要不要做，后者决定能做多大。
