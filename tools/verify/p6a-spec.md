# P6a 自动验收规格（真实句柄 getType 缓存 + PlayerJoinEvent 派发）

> 依据：P6a 任务（真实 `Block` 句柄 + `PlayerJoinEvent` 事件合成）
> 验收脚本：`scripts/verify-p6a.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「真实 `Block` 句柄缓存 `Material`（`getType` 走本地缓存而非代理/反射）+ 合成 `PlayerJoinEvent`
并派发」这两项能力变成可重复门禁：`[hold] getType ns_per_op<=50`、`[demo] join
player=... event=PlayerJoinEvent` 成立，且 `[bukkit.json]` 四字段与**由事件行推导的期望值**一致
（不再硬编码基线），既有 `[events]` / `[demo] revert` / `[world] tickcommit` 行数值不变、两次运行逐字节稳定。

## 1. 不可变基线

默认命令 `mcchajian_host.exe 40 --fast`（宿主 `[host] classpath += N dep jar(s)` 打到 **stderr**，
PowerShell 显示为 NativeCommandError，但 exit=0；脚本合并 stdout+stderr 后按文本断言）。

| 项 | 值 | 含义 |
| --- | --- | --- |
| `[hold]` | `getType ns_per_op=<x> ops=1000000`，`x <= 50` | 真实句柄 `getType` 命中本地缓存的 `Material`，单次调用纳秒级（非代理/反射） |
| `[demo] join` | `player=McPlayer event=PlayerJoinEvent` | `PlayerJoinEvent` 已合成并派发到插件监听器 |
| `[bukkit]` | 存在且四字段齐全（不冻结数值） | 兼容旧格式：只要求 `listeners=<n> dispatched=<n> cancelled=<n> exceptions=<n>` 行存在 |
| `[bukkit.json]` | `{"listeners":L,"dispatched":D,"cancelled":C,"exceptions":E}`，L/D/C/E 由事件行推导 | 结构化计数行；四字段期望值见下方「推导规则」 |
| `[demo] bukkit` | `event=BlockBreakEvent priority=HIGH cancelled=1` | 既有 HIGH 优先级处理器命中并取消（P5b 基线，须不变） |
| `[events]` | `tick=40 block=4 consumed=44 dropped=0 cancelled=1` | 既有事件环计数（P5a 基线，须不变） |
| `[demo] revert` | `index=20802 state=20802 prev=20802 ok=1` | 既有回写闭环（P5a 基线，须不变） |
| `[world] tickcommit` | `... raw=12345 expect=12345 ok=1` | 既有世界提交闭环（P4 基线，须不变） |
| `G1-OK` | 出现 | G1 全链路仍成立 |

说明：

- **`dispatched` 的基础 `4`**：4 次 `EV_BLOCK`（tick 0/10/20/30 各 1 次写）构造 `BlockBreakEvent`；
  再叠加实际出现的 join / place 事件行各 +1（见下方推导规则）。
- **`cancelled`**：来自 `[demo] bukkit ... cancelled=1` 与 `[demo] place ... cancelled=1` 两类取消行各 +1。
- **`exceptions=0`**：监听器内部不抛错。**若 `SimplePluginManager` 丢失事件类型过滤**
  （把不匹配的 `Event` 子类也派给监听器，导致监听器方法参数类型不符），会出现 `exceptions>0`
  —— 见 §4.1。
- **`ns_per_op<=50`**：`getType` 已缓存 `Material`，实测约 3~4ns；阈值 50ns 留出抖动余量，
  若仍走动态代理/反射则通常达数百 ns 量级而被判失败。

### `[bukkit.json]` 期望值推导规则（P7b，关键）

门禁**不再硬编码** `listeners` / `dispatched` / `cancelled`，而是解析 `[bukkit.json]` 四字段，并从
**当次 `40 --fast` 实际输出中是否出现相应事件行**推导期望值：

| 字段 | 期望值公式 |
| --- | --- |
| `dispatched` | `4`（固定 4 条 `EV_BLOCK`→`BlockBreakEvent`）+（含 `[demo] join ` 行 ? 1 : 0）+（含 `[demo] place ` 行 ? 1 : 0） |
| `listeners` | （含 `[demo] bukkit event=BlockBreakEvent` 行 ? 1 : 0）+（含 `[demo] join ` 行 ? 1 : 0）+（含 `[demo] place ` 行 ? 1 : 0） |
| `cancelled` | （含 `[demo] bukkit ... cancelled=1` 行 ? 1 : 0）+（含 `[demo] place ... cancelled=1` 行 ? 1 : 0） |
| `exceptions` | `0` |

旧 `[bukkit] listeners=... dispatched=... cancelled=... exceptions=...` 行仍校验**存在且四字段齐全**，
但**不冻结数值**（断言语义不变，仅期望值来源改为由事件行推导）。新增事件类型时只需保证相应事件行出现，
无需再改门禁正则。

## 2. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 40 --fast ×2 -> g1/g3a/p5a/p5b 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6a.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6a.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6a.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 900
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1` 与 `build-java-rt.ps1`；此时断言 1 以
  `build/native/msvc-x64-debug/mcchajian_host.exe` 存在**且** `java/rt/build/classes` 下存在 `.class` 为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **900**）：脚本整体墙钟预算（含构建与回归链）。超过则即使 7 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ... >= MaxTotalSec ...`。默认 900s 覆盖 p5a、p5b（两者皆自带嵌套前序门禁）
  的串行回归链。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`40 --fast` 以仓库根为工作目录运行。
- 回归步骤以 `-SkipBuild` 串行调用 `verify-g1/g3a/p5a/p5b`；其中 p5a、p5b 自身又嵌套前序门禁，串行耗时较长。

## 3. 判据表

脚本按下列顺序执行并按 **1 → 7** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在） | C++ 宿主与 Java 转接口均可编译 |
| 2 | bukkit | 旧 `[bukkit]` 行存在且四字段齐全；`[bukkit.json]` 四字段 == 由事件行推导的期望值（见 §1「推导规则」）；exit = 0 | 结构化计数与推导期望一致（不冻结数值） |
| 3 | demo-join | 输出含 `[demo] join player=\S+ event=PlayerJoinEvent` | `PlayerJoinEvent` 已合成并派发到插件 |
| 4 | hold | 输出含 `[hold] getType ns_per_op=<x>` 且 `x <= 50` | 真实句柄 `getType` 命中缓存 `Material`，性能达标 |
| 5 | baseline | 输出含 `[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1`、`[demo] revert ... prev=20802 ok=1`、`[world] tickcommit ... raw=12345 ... ok=1` | 既有 P4/P5a 事件/回写/世界提交行数值未被 P6a 改动 |
| 6 | determinism | 两次 `40 --fast` 的 bukkit / join / hold / events / revert / tickcommit **6 行**归一化（去 `base=`/`ns_per_op=`）后逐字节一致 | 真实句柄与 join 事件派发可复现、无竞态抖动 |
| 7 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p5a` 7/7、`verify-p5b` 8/8（均 `-SkipBuild`） | 未回归既有门禁 |

### 断言 2 捕获“事件类型未过滤”回归（重要）

断言 2 冻结 `exceptions=0`。**P6a 的真实 bug 形态之一**：`SimplePluginManager` 在派发时丢失了
“只把 `Event` 子类投递给 `@EventHandler` 参数类型匹配的方法”这一过滤逻辑。此时代发器会把
`PlayerJoinEvent` 也投给只接受 `BlockBreakEvent` 的处理器（或反之），方法参数类型不符触发
`ClassCastException`/`IllegalArgumentException`，被 `SimplePluginManager` 捕获并计入 `exceptions`，
于是出现 `exceptions=5`（历史实测值）。因此只要断言 2 要求 `exceptions=0` 且 `dispatched` 与推导期望一致，
即可捕获该回归。

### 断言 6 的“归一化”语义

- 归一化仅替换抖动字段：`base=<x>`、`ns_per_op=<x>`，其余字节原样保留。
- 比较对象为断言 2~5 涉及的 6 条冻结行（bukkit / join / hold / events / revert / tickcommit），
  不对整段输出做逐字节比较，避免地址/性能抖动误报。

## 4. 排查指南

### 4.1 `exceptions>0`（断言 2）

- 现象：`[bukkit] ... exceptions=N`（N>0），历史曾出现 `exceptions=5`。
- 根因：**`SimplePluginManager` 丢失事件类型过滤**——派发器未按 `@EventHandler` 方法参数的
  `Event` 子类做类型匹配即投递，导致监听器被喂入不兼容事件类型而抛异常。
- 修复方向：恢复 `SimplePluginManager.dispatch` 中对处理器参数类型的 `isAssignableFrom` 判断
  （仅派发参数类型匹配的事件），并确保 `PlayerJoinEvent`/`BlockBreakEvent` 各自只到匹配的处理器。

### 4.2 `dispatched` 偏离推导值（断言 2）

- 现象：`[bukkit] ... dispatched=4 ...` 或 `dispatched=6 ...`。
- 排查：**`PlayerJoinEvent` 未合成或未计入**——`Bootstrap` 在 join 阶段未构造并 `call`
  `PlayerJoinEvent`（则少 1 次）；或同一次 join 被重复派发（多计）。确认 join 路径只派发一次且计入
  `dispatched`。

### 4.3 `listeners` 偏离推导值（断言 2）

- 现象：`[bukkit] listeners=1 ...`。
- 排查：**`DemoPlugin` 的 `onJoin` 未注册**——插件未新增 `@EventHandler` 的 `onJoin` 方法，或方法非
  public / 参数不是单个 `Event` 子类，导致 `registerEvents` 扫描不到。

### 4.4 `[hold]` 缺失或 `ns_per_op>50`（断言 4）

- 现象：输出无 `[hold] getType ...` 行，或 `ns_per_op` 达数百/上千 ns。
- 排查：**`McBlock` 仍走代理/反射或未缓存 `Material`**——`getType()` 每次都会穿过动态代理或反射查找
  `Material`；应对真实句柄在构造/首次访问时缓存 `Material` 枚举值，使后续 `getType` 为本地字段读取。

### 4.5 既有行变化（断言 5）

- 现象：`[events]` / `[demo] revert` / `[world] tickcommit` 任一数值或字段不再匹配。
- 排查：**动了 C++ 事件协议（不允许）**——P6a 不应改变事件环计数、回写 `prevState`、世界提交 `raw`
  的语义。检查是否在 native 侧改动了事件类型编号 / 派发次数 / 提交字段。

### 4.6 确定性失败（断言 6）

- 现象：两次运行 6 行之一归一化后不一致。
- 排查：**未初始化/竞态**——`dispatched/cancelled` 计数、`prevState` 回写或 `ns_per_op` 计算存在竞态；
  确认两次均为全新 JVM 进程（脚本每次 `Invoke-HostRun` 都新起进程）。

### 4.7 回归失败（断言 7）

- 现象：某 `verify-*` 未打印 `RESULT: PASS (n/n`。
- 排查：单独运行该门禁定位：
  `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-<x>.ps1 -SkipBuild`。
  p5a/p5b 自身嵌套前序门禁，若内部子门禁失败会连带失败，需逐层定位。

## 5. 已知限制

- **依赖只读 fixture 与宿主产物**：若 `build/native/msvc-x64-debug/mcchajian_host.exe` 缺失或
  `java/rt/build/classes` 无 `.class`，`-SkipBuild` 下断言 1 失败；脚本不会自行构建（除非去掉 `-SkipBuild`）。
- **`ns_per_op` 为性能阈值而非精确值**：断言 4 只要求 `<=50ns`，实际机器/负载会影响绝对值；
  若 CI 抖动穿越阈值需结合 `[hold]` 行人工复核，不宜盲目放宽阈值。
- **确定性仅比较 6 条目标行**：断言 6 只比较 bukkit / join / hold / events / revert / tickcommit，
  并对 `base=`/`ns_per_op=` 归一化；不对整段输出逐字节比较，以避免地址/性能抖动误报。
- **回归为串行嵌套**：断言 7 依次以 `-SkipBuild` 调用 g1/g3a/p5a/p5b，其中 p5a、p5b 又嵌套前序门禁，
  整体耗时明显高于单门禁；`-MaxTotalSec` 默认 900s 覆盖该串行链。
- **宿主 stderr 非空属正常**：`[host] classpath += N dep jar(s)` 写入 stderr，PowerShell 报 NativeCommandError，
  但 exit=0；脚本合并 stdout+stderr 只看文本，不据 stderr 是否为空判定失败。
