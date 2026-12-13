# P6b 自动验收规格（BlockPlaceEvent 闭环 + 真实 Location + 写前动态读）

> 依据：P6b 任务（`BlockPlaceEvent` 合成/派发 + 真实 `Location` + 写前动态读回滚校验）
> 验收脚本：`scripts/verify-p6b.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）
> 被测插件源：`java/demo/src/com/mcchajian/demo/DemoPlugin.java`（`onPlace` / `onTick`）

## 0. 目标一句话

把「`McBlock.setType` 合成 `BlockPlaceEvent` 并同步派发、插件可在 `HIGH` 优先级取消写入、
取消后世界保持不变（`place-revert ok=1`），且该 `ok` 来自 **写前动态 `rawState` 读**而非硬编码」
变成可重复门禁：`[demo] place event=BlockPlaceEvent cancelled=1`、`[demo] place-revert coord=3,5,5 ok=1` 成立，
且 `[bukkit.json]` 四字段与**由事件行推导的期望值**一致（不再硬编码基线），既有
`[events]` / `[demo] revert` / `[demo] join` / `[demo] bukkit`（BlockBreakEvent）/ `[world] tickcommit` / `[hold]`
六行不变、两次运行逐字节稳定。

## 1. 不可变基线

默认命令 `mcchajian_host.exe 40 --fast`（宿主 `[host] classpath += N dep jar(s)` 打到 **stderr**，
PowerShell 显示为 NativeCommandError，但 exit=0；脚本合并 stdout+stderr 后按文本断言）。

| 项 | 值 | 含义 |
| --- | --- | --- |
| `[bukkit]` | 存在且四字段齐全（不冻结数值） | 兼容旧格式：只要求 `listeners=<n> dispatched=<n> cancelled=<n> exceptions=<n>` 行存在 |
| `[bukkit.json]` | `{"listeners":L,"dispatched":D,"cancelled":C,"exceptions":E}`，L/D/C/E 由事件行推导 | 结构化计数行；四字段期望值见下方「推导规则」 |
| `[demo] place` | `event=BlockPlaceEvent cancelled=1` | `setType` 合成 `BlockPlaceEvent`，`onPlace` 在 (3,5,5) 命中并取消 |
| `[demo] place-revert` | `coord=3,5,5 ok=1` | 取消生效：tick6 的世界 rawState 等于 tick5 写前动态读值 |
| `[hold]` | `getType ns_per_op=<x> ops=1000000`，`x <= 50` | 真实句柄 `getType` 命中本地缓存 `Material`（非代理/反射） |
| `[demo] join` | `player=McPlayer event=PlayerJoinEvent` | 既有 `PlayerJoinEvent` 派发（P6a 基线，须不变） |
| `[demo] bukkit` | `event=BlockBreakEvent priority=HIGH cancelled=1` | 既有 HIGH 处理器命中并取消（P5b 基线，须不变） |
| `[events]` | `tick=40 block=4 consumed=44 dropped=0 cancelled=1` | 既有事件环计数（P5a 基线，须不变） |
| `[demo] revert` | `index=20802 state=20802 prev=20802 ok=1` | 既有回写闭环（P5a 基线，须不变） |
| `[world] tickcommit` | `... raw=12345 expect=12345 ok=1` | 既有世界提交闭环（P4 基线，须不变） |
| `G1-OK` | 出现 | G1 全链路仍成立 |

说明：

- **`listeners` 的基础 3**：`DemoPlugin` 的 `@EventHandler` 处理器共 3 个——`onBreak`（`BlockBreakEvent`，HIGH）、
  `onJoin`（`PlayerJoinEvent`，MONITOR）、`onPlace`（`BlockPlaceEvent`，HIGH）。
- **`dispatched` 的基础 `4`**：4 次 `EV_BLOCK`（tick 0/10/20/30 各 1 次写）构造 `BlockBreakEvent`；
  再叠加实际出现的 join / place 事件行各 +1（见下方推导规则）。
- **`cancelled`**：来自 `[demo] bukkit ... cancelled=1` 与 `[demo] place ... cancelled=1` 两类取消行各 +1。
- **`exceptions=0`**：监听器内部不抛错。若 `Location` 仍是抛异常的生成壳，`onPlace` 内
  `player.getLocation()` 会被插件管理器计为异常，`exceptions>0` —— 见 §4.5。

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
- **`place-revert ok=1`**：`onTick` 在 **tick5** 先 `placePrev = WorldView.rawState(3,5,5)`（写前动态读），
  再 `placeBlock.setType(Material.DIRT)`；`onPlace` 取消使写入不落盘。**tick6** 重新
  `raw = WorldView.rawState(3,5,5)`，`ok = (raw == placePrev) ? 1 : 0`。因此 `ok=1` 表示
  **取消真正阻断了写入，且 world 未变**；`prev` 来自真实动态读，非常量。

## 2. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 40 --fast ×2 -> g1/g3a/p5a/p5b/p6a 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6b.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6b.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6b.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1` 与 `build-java-rt.ps1`；此时断言 1 以
  `build/native/msvc-x64-debug/mcchajian_host.exe` 存在**且** `java/rt/build/classes` 下存在 `.class` 为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **300**）：脚本整体墙钟预算（含构建与回归链）。超过则即使 7 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ... >= MaxTotalSec ...`。回归以 `-NoRegress` 调用子门禁，避免嵌套重复前序链。
- `-NoRegress`：跳过断言 7（仅用于调试本脚本）。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`40 --fast` 以仓库根为工作目录运行。
- 回归步骤以 `-SkipBuild -NoRegress` 串行调用 `verify-g1/g3a/p5a/p5b/p6a`。

## 3. 判据表

脚本按下列顺序执行并按 **1 → 7** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在） | C++ 宿主与 Java 转接口均可编译 |
| 2 | bukkit | 旧 `[bukkit]` 行存在且四字段齐全；`[bukkit.json]` 四字段 == 由事件行推导的期望值（见 §1「推导规则」）；exit = 0 | 结构化计数与推导期望一致（不冻结数值） |
| 3 | place | 输出含 `[demo] place event=BlockPlaceEvent cancelled=1` **且** `[demo] place-revert coord=3,5,5 ok=1` | 放置事件被合成/取消，取消后世界未变 |
| 4 | baseline | 输出含 `[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1`、`[demo] revert ... prev=20802 ok=1`、`[demo] join player=\S+ event=PlayerJoinEvent`、`[demo] bukkit event=BlockBreakEvent priority=HIGH cancelled=1`、`[world] tickcommit ... raw=12345 ... ok=1`、`[hold] getType ns_per_op=<x>` 且 `x<=50` | 既有 P4/P5a/P5b/P6a 六行数值未被 P6b 改动 |
| 5 | determinism | 两次 `40 --fast` 的 **8 条目标行**（bukkit / place / place-revert / join / demo-bukkit / events / revert / tickcommit）归一化（去 `base=`/`ns_per_op=`）后逐字节一致 | 放置事件/取消/回滚可复现、无竞态抖动 |
| 6 | semantics | `[demo] place-revert ... ok=1` **且**同帧 `[hold] ns_per_op<=50` **且** `[demo] place ... cancelled=1` | 写前值来自动态 `rawState` 读；取消真正阻断写入（排除“取消又写了再回滚”） |
| 7 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p5a` 7/7、`verify-p5b` 8/8、`verify-p6a` 7/7（均 `-SkipBuild -NoRegress`） | 未回归既有门禁 |

### 断言 5 的“归一化”与“8 条目标行”语义

- 归一化仅替换抖动字段：`base=<x>`、`ns_per_op=<x>`，其余字节原样保留。
- 比较对象为 **8 条目标行**：bukkit / place / place-revert / join / demo-bukkit / events / revert / tickcommit。
- `[hold]` 行因 `ns_per_op` 属性能抖动项，**不纳入逐字节确定性比较**，改由断言 4（`<=50ns` 阈值）与断言 6
  （同帧语义）覆盖；`Normalize-Line` 仍统一剥离 `base=`/`ns_per_op=` 以便潜在纳入时不受抖动影响。

## 4. 排查指南

### 4.1 `[bukkit.json]` 计数偏离推导值（断言 2）

- 现象：`listeners` / `dispatched` / `cancelled` / `exceptions` 任一偏离**由事件行推导的期望值**。
- 根因优先查：
  - **listener 数**：`DemoPlugin` 的 `@EventHandler` 方法数（`onBreak`/`onJoin`/`onPlace`）应为 3；
    新增/漏注册处理器会改变 `listeners`，进而偏离推导值。
  - **事件合成次数**：`dispatched` 期望 = 4×`BlockBreakEvent`(EV_BLOCK) + join 行?1:0 + place 行?1:0。
    若 `setType` 未合成放置事件或 `PlayerJoinEvent` 未派发，`dispatched` 偏移。
  - **cancelled**：见 §4.3。**exceptions**：见 §4.5。

### 4.2 `place-revert ok=0`（断言 3 / 6）

- 现象：`[demo] place-revert coord=3,5,5 ok=0`。
- 根因（二选一）：
  - **`setType` 未走事件**：`McBlock.setType` 未合成/未派发 `BlockPlaceEvent`，`onPlace` 无法取消，
    写入落盘 → tick6 `raw != placePrev` → `ok=0`。
  - **取消后又写了**：`onPlace` 已 `setCancelled(true)`，但 `setType` 在事件返回后仍执行了写入
    （取消未短路），同样使 `raw != placePrev` → `ok=0`。
- 修复方向：确保 `setType` 先读 `prev`、合成事件并 `call`，仅在 `event.isCancelled()==false` 时才写入覆盖层。

### 4.3 `cancelled` 偏离推导值（断言 2）

- 现象：`[bukkit] ... cancelled=1 ...`（或 `3`）。
- 根因：**Place 取消未生效**——`onPlace` 未对 (3,5,5) 命中（坐标/玩家 `Location` 判定不符）或未调用
  `event.setCancelled(true)`，导致放置事件未计入 `cancelled`；`cancelled=3` 则说明某本不该取消的事件被取消。
- 校验：确认 `onPlace` 命中条件 `placed.getX/Y/Z()==3/5/5` 成立，且 `HIGH` 优先级在派发前执行。

### 4.4 `[hold]` 慢（断言 4 / 6）

- 现象：`[hold] getType ns_per_op` 达数百/上千 ns，或缺失。
- 根因：**`McBlock.getType` 回退到代理/反射**——未缓存 `Material`。应对真实句柄在构造/首次访问时缓存
  `Material` 枚举值，使后续 `getType` 为本地字段读取；同时 `rawState` 路径应为 0-JNI 直读。
- 影响：`hold` 慢会同时拖垮断言 4（阈值）与断言 6（同帧语义佐证）。

### 4.5 `exceptions > 0`（断言 2）

- 现象：`[bukkit] ... exceptions=N`（N>0）。
- 根因：**事件类型未过滤**或 **`Location` 为抛异常生成壳**——`onPlace` 内 `player.getLocation()`
  若走未实现的生成壳会抛异常并被计为 listener 异常；或 `SimplePluginManager` 把不匹配事件类型投给处理器。
- 修复方向：实现真实 `Location`（`getBlockX/Y/Z` 返回真实坐标）；恢复处理器参数类型的 `isAssignableFrom` 过滤。

### 4.6 既有行变化（断言 4）

- 现象：`[events]` / `[demo] revert` / `[demo] join` / `[demo] bukkit` / `[world] tickcommit` 任一不再匹配。
- 根因：**动了 C++ 事件协议（不允许）**——P6b 不应改变事件环计数、回写 `prevState`、join 派发、
  HIGH 处理器或世界提交 `raw` 的语义。检查 native 侧事件类型编号/派发次数/提交字段是否被改动。

### 4.7 确定性失败（断言 5）

- 现象：两次运行 8 行之一归一化后不一致。
- 根因：**未初始化/竞态**——`dispatched/cancelled`、`placePrev` 或 `prevState` 回写存在竞态；
  确认每次 `Invoke-HostRun` 都是全新 JVM 进程（脚本已保证）。

### 4.8 回归失败（断言 7）

- 现象：某 `verify-*` 未打印 `RESULT: PASS (n/n`。
- 排查：单独运行该门禁定位：
  `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-<x>.ps1 -SkipBuild -NoRegress`。

## 5. 已知限制

- **依赖只读 fixture 与宿主产物**：若 `build/native/msvc-x64-debug/mcchajian_host.exe` 缺失或
  `java/rt/build/classes` 无 `.class`，`-SkipBuild` 下断言 1 失败；脚本不会自行构建（除非去掉 `-SkipBuild`）。
- **`ns_per_op` 为性能阈值而非精确值**：断言 4/6 只要求 `<=50ns`，实际机器/负载会影响绝对值；
  若 CI 抖动穿越阈值需结合 `[hold]` 行人工复核，不宜盲目放宽阈值。
- **确定性仅比较 8 条目标行**：断言 5 不含 `[hold]`（性能抖动项），对 `base=`/`ns_per_op=` 归一化；
  不对整段输出逐字节比较，以避免地址/性能抖动误报。
- **`place-revert` 语义依赖源码契约**：脚本只断言 `ok=1` 及同帧佐证；`prev` 是否真为“写前动态读”
  需按 §6 人工/源码核验（自动脚本无法证明常量替换的存在性）。
- **回归为串行调用**：断言 7 依次以 `-SkipBuild -NoRegress` 调用 g1/g3a/p5a/p5b/p6a；
  `-MaxTotalSec` 默认 300s 覆盖该链。
- **宿主 stderr 非空属正常**：`[host] classpath += N dep jar(s)` 写入 stderr，PowerShell 报 NativeCommandError，
  但 exit=0；脚本合并 stdout+stderr 只看文本，不据 stderr 是否为空判定失败。

## 6. 如何人工核验 `place-revert ok=1` 非硬编码（断言 6）

自动断言只能确认 `ok=1` 与同帧 `[hold]<=50`；要证明 `prev` 来自**写前动态读**而非硬编码常量，
按以下步骤人工/源码核验（源文件 `java/demo/src/com/mcchajian/demo/DemoPlugin.java`）：

1. **源码路径核对（写前读先于写）**：`onTick` 的 `tick==5` 分支中，顺序必须是
   `placePrev = WorldView.rawState(PLACE_X, PLACE_Y, PLACE_Z)` **先于** `placeBlock.setType(...)`。
   `placePrev` 是从世界 `(3,5,5)` 的真实 `rawState` 动态读取，不是字面常量（见源码 `placePrev` 注释“写前值”）。
2. **比较逻辑核对（ok 由实际比较得出）**：`tick==6` 分支中 `ok = (raw == placePrev) ? 1 : 0`，
   `raw = WorldView.rawState(3,5,5)` 为写后重新读；打印行使用计算出的 `raw`/`ok`，不存在 `ok=1` 字面量。
3. **变更前置状态复测（关键反证）**：临时在 tick5 之前把 `(3,5,5)` 预置为**与基线不同的已知状态**
   （例如在 scratch/调试构建于 tick4 追加 `WorldView.setState(3,5,5,<另一值>)`，或使用预置该坐标非零的
   fixture 变体），重新运行。预期 `place-revert` 仍为 `ok=1` 且回滚到那个**新的**写前值——若代码把
   `prev` 硬编码为常量，则预置改变后 `raw != 常量`，会打印 `ok=0`。这一“换输入仍 ok=1”是动态读的判据。
   （注：默认 fixture 为只读，此步需在隔离的临时构建/副本上做，不改仓库 fixture。）
4. **同帧佐证**：`[hold] getType ns_per_op<=50` 证明 `getType/rawState` 走真实本地缓存读（非桩返回常量）；
   叠加 `[demo] place ... cancelled=1` 证明那次写入确实被取消，从而排除“取消了又写、再回滚到旧值”被误判为
   `ok=1` 的情形（若真发生，tick6 `raw` 会是被写后的值 → `ok=0`）。

综上，`place event cancelled=1` + `place-revert ok=1` + 源码写前动态读 + 步骤 3 的变更前置状态复测
共同保证 `ok=1` 源自真实写前动态读，而非硬编码。
