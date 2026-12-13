# P5b 自动验收规格（Bukkit 事件映射 / 取消闭环 + 生成器白名单）

> 依据：`docs/contracts/bukkit-event-subset-v1.md`（手写 Bukkit 事件子集 + 生成器跳过手写 FQN）
> 验收脚本：`scripts/verify-p5b.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「C++ `EV_BLOCK` → Java 解包为 `BlockBreakEvent` → `SimplePluginManager` 按 `@EventHandler`
派发 → 插件取消并回写 `prevState`」这条 Bukkit 事件映射闭环变成可重复门禁：`[bukkit.json]` 的
`listeners` / `dispatched` / `cancelled` / `exceptions` 四字段与**由实际事件行推导的期望值**一致
（不再硬编码基线），且既有 `[events]` / `[demo] revert` 行数值不变、两次运行逐字节稳定；同时确认
生成器**不再生成**手写运行时类（否则会重复类/覆盖手写实现）。

## 1. 不可变基线

默认命令 `mcchajian_host.exe 40 --fast`（宿主 `[host] classpath += N dep jar(s)` 打到 **stderr**，
PowerShell 显示为 NativeCommandError，但 exit=0；脚本合并 stdout+stderr 后按文本断言）。

| 项 | 值 | 含义 |
| --- | --- | --- |
| `[bukkit]` | 存在且四字段齐全（不冻结数值） | 兼容旧格式：只要求 `listeners=<n> dispatched=<n> cancelled=<n> exceptions=<n>` 行存在 |
| `[bukkit.json]` | `{"listeners":L,"dispatched":D,"cancelled":C,"exceptions":E}`，L/D/C/E 由事件行推导 | 结构化计数行；四字段期望值见下方「推导规则」 |
| `[demo] bukkit` | `event=BlockBreakEvent priority=HIGH cancelled=1` | 插件的 HIGH 优先级 `@EventHandler` 命中并取消 |
| `[events]` | `tick=40 block=4 consumed=44 dropped=0 cancelled=1` | 既有事件环计数（P5a 基线，须不变） |
| `[demo] revert` | `index=20802 state=20802 prev=20802 ok=1` | 既有回写闭环（P5a 基线，须不变） |
| `G1-OK` | 出现 | G1 全链路仍成立 |

说明：

- **`dispatched` 的基础 `4`**：4 次 `EV_BLOCK`（tick 0/10/20/30 各 1 次写）逐条构造 `BlockBreakEvent` 并
  `call`，故固定贡献 4 次派发；与 `[events] block=4` 一致。
- **`exceptions=0`**：监听器内部不抛错（异常会被 `SimplePluginManager` 捕获并计数，不中断派发）。
- **`listeners` 的基础 `1`**：`DemoPlugin` 实现 `org.bukkit.event.Listener` 且其 `@EventHandler` 注解方法被扫描到。

### `[bukkit.json]` 期望值推导规则（P7b，关键）

门禁**不再硬编码** `listeners` / `dispatched` / `cancelled` 的具体数值，而是解析 `[bukkit.json]` 四字段，
并从**当次 `40 --fast` 实际输出中是否出现相应事件行**推导期望值：

| 字段 | 期望值公式 |
| --- | --- |
| `dispatched` | `4`（固定 4 条 `EV_BLOCK`→`BlockBreakEvent`）+（含 `[demo] join ` 行 ? 1 : 0）+（含 `[demo] place ` 行 ? 1 : 0） |
| `listeners` | （含 `[demo] bukkit event=BlockBreakEvent` 行 ? 1 : 0）+（含 `[demo] join ` 行 ? 1 : 0）+（含 `[demo] place ` 行 ? 1 : 0） |
| `cancelled` | （含 `[demo] bukkit ... cancelled=1` 行 ? 1 : 0）+（含 `[demo] place ... cancelled=1` 行 ? 1 : 0） |
| `exceptions` | `0` |

旧 `[bukkit] listeners=... dispatched=... cancelled=... exceptions=...` 行仍校验**存在且四字段齐全**，
但**不冻结数值**（断言语义不变，仅期望值来源从"硬编码基线"改为"由事件行推导"）。新增事件类型时，
只需保证相应事件行出现，无需再改门禁正则。

## 2. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 40 --fast ×2 -> 白名单 -> g1/g3a/p5a/p4b 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5b.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5b.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5b.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 420
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1` 与 `build-java-rt.ps1`；此时断言 1 以
  `build/native/msvc-x64-debug/mcchajian_host.exe` 存在**且** `java/rt/build/classes` 下存在 `.class` 为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **420**）：脚本整体墙钟预算（含构建与回归链）。超过则即使 8 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ... >= MaxTotalSec ...`。默认 420s 覆盖 p5a（自带 7 门禁嵌套）+ p4b（自带 6 门禁嵌套）
  的串行回归链。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`40 --fast` 以仓库根为工作目录运行。
- 回归步骤以 `-SkipBuild` 串行调用 `verify-g1/g3a/p5a/p4b`；其中 p5a、p4b 自身又嵌套前序门禁，串行耗时较长。

## 3. 判据表

脚本按下列顺序执行并按 **1 → 8** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在） | C++ 宿主与 Java 转接口均可编译 |
| 2 | bukkit | 旧 `[bukkit]` 行存在且四字段齐全；`[bukkit.json]` 四字段 == 由事件行推导的期望值（见 §1「推导规则」）；exit = 0 | 结构化计数与推导期望一致（不冻结数值） |
| 3 | demo-event | 输出含 `[demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1` | 插件 HIGH 优先级处理器命中并取消 |
| 4 | baseline | 输出含 `[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1` 且 `[demo] revert ... prev=20802 ok=1` | 既有 P5a 事件/回写行数值未被 P5b 改动 |
| 5 | determinism | 两次 `40 --fast` 的 bukkit / demo-event / events / revert **4 行**逐字节一致（忽略 `base=`/`ns_per_op`） | 事件映射闭环可复现、无竞态抖动 |
| 6 | whitelist | `tools/codegen/gen-api` 下不存在 `skip-runtime.txt` 所列手写 FQN 的 `.java`；`java/rt/build/classes/org/bukkit/event/Event.class` 存在；若 gen-api 仍生成 `SimplePluginManager.java`，则其手写 `.class` 必须未被生成物覆盖（SHA-256 不同） | 生成器不生成手写运行时类，手写实现不被覆盖 |
| 7 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p5a` 7/7（均 `-SkipBuild`） | 未回归既有门禁 |
| 8 | p4b-compat | `verify-p4b.ps1 -SkipBuild` 7/7 | `[events]` 行与 P4b 门禁兼容 |

### 断言 6 的白名单语义（重要）

冻结契约 `docs/contracts/bukkit-event-subset-v1.md §6` 的手写白名单为 11 个 FQN，落在
`tools/codegen/skip-runtime.txt`（一行一个 FQN，`gen-api.ps1` 通过 `--skip-list` 传给生成器）：

```
org.bukkit.Server
org.bukkit.block.Block
org.bukkit.event.Event
org.bukkit.event.Cancellable
org.bukkit.event.Listener
org.bukkit.event.EventHandler
org.bukkit.event.EventPriority
org.bukkit.event.block.BlockEvent
org.bukkit.event.block.BlockBreakEvent
org.bukkit.plugin.Plugin
org.bukkit.plugin.PluginManager
```

脚本**动态读取** `skip-runtime.txt`，对其中每个 FQN 检查 `tools/codegen/gen-api/<FQN>.java` **不存在**。

> 注：`org.bukkit.plugin.SimplePluginManager` 是 P5b 手写实现（task-32），但**不在**上述冻结白名单内，
> 因此生成器仍会生成 `gen-api/org/bukkit/plugin/SimplePluginManager.java`。这本身不致命：
> `scripts/build-java-rt.ps1` 合并生成物时使用 `if (-not (Test-Path $dst))`，**不覆盖手写类**，
> 所以运行时用的是手写 `SimplePluginManager`。断言 6 因此额外校验：若该 `.java` 仍被生成，
> 则 `java/rt/build/classes/.../SimplePluginManager.class` 必须与 `gen-api-classes` 版本字节不同
> （证明手写实现未被生成桩覆盖）。若后续把 `SimplePluginManager` 加入 `skip-runtime.txt`，
> 该分支自动转为“未生成”并通过。

## 4. 排查指南

### 4.1 `[bukkit]` / `[bukkit.json]` 行缺失（断言 2）

- 现象：`40 --fast` 输出找不到 `[bukkit] listeners=...` 行，或找不到 `[bukkit.json] {...}` 行。
- 排查：**Bootstrap 未接 `SimplePluginManager` / 未打印结构化行**——`Bootstrap.start` 未创建插件管理器、
  最后一 tick 未打印汇总行，或 `Bootstrap.printBukkit()` 未在旧行之后追加 `[bukkit.json]` 行。

### 4.2 `dispatched=0`（断言 2）

- 现象：`[bukkit] listeners=1 dispatched=0 ...`。
- 排查：**`EV_BLOCK` 未映射**——`Bootstrap` drain 到 type=2 时未构造 `BlockBreakEvent`；或事件类不可实例化（构造抛错）。

### 4.3 `cancelled=0`（断言 2/3）

- 现象：`cancelled=0` 或缺 `[demo] bukkit event=...`。
- 排查：**`@EventHandler` 未命中**——坐标/状态条件不符（需 `x==2 && y==5 && z==5` 且 state==101），
  或 `EventPriority.HIGH` 注册/排序问题，或 `ignoreCancelled` 误配。

### 4.4 `listeners=0`（断言 2）

- 现象：`[bukkit] listeners=0 ...`。
- 排查：插件未 `implements org.bukkit.event.Listener`，或其 `@EventHandler` 方法未被 `SimplePluginManager.registerEvents` 扫描到
  （方法须 public、恰 1 个 `Event` 子类参数）。

### 4.5 `exceptions>0`（断言 2）

- 现象：`[bukkit] ... exceptions=N`（N>0）。
- 排查：**监听器内部抛错**——`SimplePluginManager` 捕获异常并计数；多半是动态代理 `Block` 的 `getType()` 映射或 `WorldView` 读取空指针/越界。

### 4.6 白名单未生效（断言 6）

- 现象：`skip-runtime.txt` 中某 FQN 的 `.java` 出现在 `gen-api` 下（`generatedPresent` 非空）；
  或 `Event.class` 缺失；或 `SimplePluginManager` 手写 `.class` 与生成桩字节相同（被覆盖）。
- 排查：
  1. **生成器会生成 stub 覆盖手写类**——确认 `gen-api.ps1` 正确传入 `--skip-list tools/codegen/skip-runtime.txt`，
     且该文件包含全部手写 FQN；生成后 `tools/codegen/gen-api` 应无这些 FQN 的 `.java`。
  2. `Event.class` 缺失说明 `java/rt/src/org/bukkit/event/Event.java` 手写类未编译进去，检查 `build-java-rt.ps1`。
  3. `SimplePluginManager` 被覆盖：检查 `build-java-rt.ps1` 的合并步骤仍为“不覆盖已存在文件”。

### 4.7 确定性失败（断言 5）

- 现象：两次运行 4 行之一不一致。
- 排查：**未初始化/竞态**——`dispatched/cancelled` 计数或 `prevState` 回写存在竞态；确认两次均为全新 JVM 进程。

### 4.8 回归失败（断言 7/8）

- 现象：某 `verify-*` 未打印 `RESULT: PASS (n/n`。
- 排查：单独运行该门禁定位：
  `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-<x>.ps1 -SkipBuild`。
  p5a/p4b 自身嵌套前序门禁，若内部子门禁失败会连带失败，需逐层定位。

## 5. 已知限制

- **依赖只读 fixture 与宿主产物**：若 `build/native/msvc-x64-debug/mcchajian_host.exe` 缺失或
  `java/rt/build/classes` 无 `.class`，`-SkipBuild` 下断言 1 失败；脚本不会自行构建（除非去掉 `-SkipBuild`）。
- **白名单以 `skip-runtime.txt` 为准**：断言 6 动态读取该文件。`SimplePluginManager` 目前不在冻结 §6 白名单内，
  故 gen-api 仍生成其 `.java`，脚本以“手写类未被覆盖”而非“未生成”来判定安全（见 §3 断言 6 说明）。
- **回归为串行嵌套**：断言 7/8 依次以 `-SkipBuild` 调用 g1/g3a/p5a/p4b，其中 p5a、p4b 又嵌套前序门禁，
  整体耗时明显高于单门禁；`-MaxTotalSec` 默认 420s 覆盖该串行链。
- **确定性仅比较 4 条目标行**：断言 5 只比较 bukkit / demo-event / events / revert 四行（并归一化 `base=`/`ns_per_op=`），
  不对整段输出做逐字节比较，以避免地址/性能抖动误报。
- **宿主 stderr 非空属正常**：`[host] classpath += N dep jar(s)` 写入 stderr，PowerShell 报 NativeCommandError，
  但 exit=0；脚本合并 stdout+stderr 只看文本，不据 stderr 是否为空判定失败。
