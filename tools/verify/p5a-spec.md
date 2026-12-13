# P5a 自动验收规格（事件双向闭环 / 回写不震荡）

> 依据：`docs/contracts/events-v1.md`（事件环，含 `cancelled` 计数扩展）
> 验收脚本：`scripts/verify-p5a.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「Java 插件经事件环向宿主推送 tick/block 事件」**以及**「Java 插件监听宿主的 block 事件、
读回旧值并回写修正（revert）」这条**双向闭环**变成可重复、可复现的门禁：回写必须命中正确前值
（`prev=20802`，来自 `world_init` 而非硬编码 0/1）、只发生一次（`cancelled=1`，回写不触发二次取消震荡）、
`block=4`（3 次普通写 + 1 次回写）、无丢弃（`dropped=0`），且同一命令的 `[events]` 与 `[demo] revert`
两行逐字节稳定，同时不回归既有全部门禁。

## 1. 不可变基线

| 项 | 值 | 产生方 | 含义 |
| --- | --- | --- | --- |
| `[demo] revert` | `index=20802 state=20802 prev=20802 ok=1` | `mcchajian_host.exe 40 --fast` | 插件读回旧值 20802 并成功回写修正 |
| `[events]` | `tick=40 block=4 consumed=44 dropped=0 cancelled=1` | `mcchajian_host.exe 40 --fast` | 40 tick + 4 block = 44 消费；0 丢弃；1 次取消（回写不震荡） |

说明：

- **`prev=20802` 的来源**：`world_init` 模式 `x + z*64 + y*4096`，坐标 `(x=2, y=5, z=5)` →
  `2 + 5*64 + 5*4096 = 2 + 320 + 20480 = 20802`。前值必须由事件携带（`world_init` 写入的真实旧值），
  因此断言要求 `prev=20802`；若出现 `prev=0` 或 `prev=1`，说明前值被硬编码而非从事件读取。
- **`block=4` 的构成**：演示逻辑每次 tick 阶段 3 次普通写 + 1 次回写 = 4 次 block 事件。若 `block≠4`，
  说明写次数发生变化（回写未发生或多写/少写）。
- **`cancelled=1` 的语义**：回写本身会再产生一次 block 事件；插件监听条件应识别「已是目标 state」而不再二次取消，
  故取消恰好发生 1 次。`cancelled=0` 表示监听条件不符（`state==101` 未命中）；`cancelled>1` 表示回写又触发取消（震荡）。
- **`consumed = tick + block = 44`**：宿主从事件环取走的事件总数；`dropped` 必须为 0。

## 2. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 40 --fast ×2 -> g1/g3a/p3a/p3b/p3c/p4a/p4b 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5a.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5a.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p5a.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1` 与 `build-java-rt.ps1`；此时断言 1 以
  `build/native/msvc-x64-debug/mcchajian_host.exe` 存在**且** `java/rt/build/classes` 下存在 `.class` 为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **300**）：脚本整体墙钟预算（含构建与回归链）。超过则即使 7 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ... >= MaxTotalSec ...`。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`40 --fast` 以仓库根为工作目录运行。
- 回归步骤以 `-SkipBuild` 串行调用 `verify-g1/g3a/p3a/p3b/p3c/p4a/p4b`（p3c、p4a、p4b 自身还会嵌套调用前序门禁，
  串行耗时较长，实测约 120s 量级）。

## 3. 判据表

脚本按下列顺序执行并按 **1 → 7** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在） | C++ 宿主与 Java 转接口均可编译 |
| 2 | events | `mcchajian_host.exe 40 --fast` 输出含 `[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1`，exit = 0 | 事件环消费计数、丢弃计数、取消计数均与冻结基线一致 |
| 3 | revert | 输出含 `[demo] revert ... prev=20802 ... ok=1` | 插件读回真实旧值 20802 并成功回写（前值来自事件，非硬编码 0/1） |
| 4 | consistency | 事件行自洽：`cancelled=1` 且 `block=4`，且 revert 行 `prev=20802` 与之相符 | 回写只发生一次（不震荡）、写次数为 3 普通 + 1 回写，闭环前后计数一致 |
| 5 | determinism | 连续两次 `40 --fast` 的 `[events]` 与 `[demo] revert` 两行**逐字节一致**（忽略 `base=`/`ns_per_op` 抖动） | 双向闭环结果可复现、无未初始化/竞态抖动 |
| 6 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p3a` 7/7、`verify-p3b` 8/8、`verify-p3c` 7/7、`verify-p4a` 9/9、`verify-p4b` 7/7（均 `-SkipBuild`） | 未回归既有全部门禁 |
| 7 | no-drop | 事件行不含 `dropped=[1-9]`（即 `dropped=0`） | 事件环无溢出丢事件 |

## 4. 排查指南

### 4.1 `[demo] revert` 缺失（断言 3）

- 现象：`40 --fast` 输出中找不到 `[demo] revert ...` 行。
- 排查：
  1. **DemoPlugin 未注册监听**：插件未订阅宿主的 block 事件，或监听注册表未在 `world_init` 之后建立。
  2. **tick3 未执行**：回写逻辑挂在第 3 个 tick（`tick3`）上，若 tick 循环未跑到该步则整行不打印。
  3. 对照 `[java] demo tick=...` 与 `[world] tickcommit ...` 行确认 tick 阶段是否确实推进。

### 4.2 `prev=0` / `prev=1`（断言 3）

- 现象：`[demo] revert ... prev=0` 或 `prev=1`。
- 排查：
  1. **前值被硬编码**：插件把 prev 写死为 0/1 而非从事件中读取旧值。正确前值应为 `20802`，
     即 `world_init` 模式 `x + z*64 + y*4096` 在坐标 `(2,5,5)` 的值。
  2. 确认 `world_init` 已按该模式写入，且事件 payload 携带了真实旧值（而非默认 0）。

### 4.3 `cancelled=0`（断言 4）

- 现象：`[events] ... cancelled=0`。
- 排查：
  1. **监听条件不符**：插件取消/回写的触发条件（如 `state==101`）未命中，导致从未触发回写取消。
  2. 核对宿主推送的 block 事件 state 字段与插件监听谓词是否一致。

### 4.4 `cancelled>1`（断言 4）

- 现象：`[events] ... cancelled=2` 或更大。
- 排查：
  1. **回写又触发取消（震荡）**：回写自身再次产生 block 事件并被同一监听器再次取消，形成循环。
  2. 监听器需幂等：识别「目标 state 已达成」后不再回写/取消。

### 4.5 `block≠4`（断言 4）

- 现象：`[events] block=NN` 且 `NN != 4`。
- 排查：
  1. **写次数变化**：基线为 3 次普通写 + 1 次回写 = 4。若为 3，说明回写未发生；若 >4，说明多写或回写重复。
  2. 确认演示逻辑每次 tick 阶段写入次数固定，且覆盖层提交路径正确产生 block 事件。

### 4.6 `dropped > 0`（断言 7）

- 现象：`[events] ... dropped=NN` 且 `NN > 0`。
- 排查：
  1. **环容量不足**：EventRing 容量小于单帧事件量 → 生产者覆盖未消费槽位。
  2. **consumed 未推进**：宿主未及时 drain，导致积压溢出；检查 consume 循环是否每帧执行。

### 4.7 确定性失败（断言 5）

- 现象：两次运行 `[events]` 或 `[demo] revert` 行不完全一致。
- 排查：
  1. **未初始化/竞态**：tick/block 计数或 prev 读回存在竞态，导致偶发不同值。
  2. 确认 `base=`/`ns_per_op` 抖动已被忽略（脚本仅比较两条目标行，并对其中的 `base=`/`ns_per_op=` 做归一化）。

### 4.8 回归失败（断言 6）

- 现象：某 `verify-*` 未打印 `RESULT: PASS (n/n`。
- 排查：
  1. 单独运行该门禁定位：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-<x>.ps1 -SkipBuild`。
  2. 确认产物为最新（完整跑一次带构建的 `verify-p5a.ps1`，或不带 `-SkipBuild`）。
  3. p3c、p4a、p4b 自身会嵌套调用前序门禁；若其内部任一子门禁失败会连带失败，需逐层定位。

## 5. 已知限制

- **依赖只读 fixture 与宿主产物**：若 `build/native/msvc-x64-debug/mcchajian_host.exe` 缺失或
  `java/rt/build/classes` 无 `.class`，`-SkipBuild` 下断言 1 失败；脚本不会自行构建（除非去掉 `-SkipBuild`）。
- **回写逻辑耦合 DemoPlugin 固定行为**：`prev=20802`、`block=4`、`cancelled=1` 均为当前演示插件与
  `world_init` 坐标的固定结果；若演示逻辑或初始化坐标调整，需同步更新基线。
- **回归为串行嵌套**：断言 6 依次以 `-SkipBuild` 调用 g1/g3a/p3a/p3b/p3c/p4a/p4b，其中 p3c、p4a、p4b
  自身又嵌套前序门禁，整体耗时明显高于单门禁（实测约 120s 量级）；`-MaxTotalSec` 默认 300s 覆盖该串行链。
- **确定性仅比较两条目标行**：断言 5 只比较 `[events]` 与 `[demo] revert` 两行（并归一化 `base=`/`ns_per_op=`），
  不对整段输出做逐字节比较，以避免地址/性能抖动误报。
