# P4b 自动验收规格（事件桥 EventRing + 方块实体 blockentities）

> 依据：`docs/contracts/events-v1.md`（事件环）、`docs/contracts/blockentity-v1.md`（方块实体）
> 验收脚本：`scripts/verify-p4b.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「Java 插件经事件环（EventRing）向 C++ 宿主推送 tick/block 事件」「宿主消费计数与丢弃计数」「方块实体装载探针」
变成**可重复、可复现**的门禁：同一命令的 `[events]` 行必须逐字节稳定，事件计数与冻结基线一致，
方块实体探针可返回统计（允许全 0），且不回归既有五道 + P4a 门禁。

## 1. 不可变基线

| 项 | 值 | 产生方 | 含义 |
| --- | --- | --- | --- |
| `[events]` | `tick=40 block=4 consumed=44 dropped=0` | `mcchajian_host.exe 40 --fast` | 40 次 tick 事件、4 次 block 事件、共消费 44、无丢弃 |
| `[be]` | `total=0 with_items=0 with_text=0` | `--store-load <fixture> --store-area 4 --blockentities` | 该区域方块实体统计（当前 fixture 为 0，允许 0） |

说明：

- `consumed = tick + block = 44`：宿主实际从事件环取走的事件总数；`dropped` 必须为 0。
- `[be] total=` 只要求**出现该字段**且进程 exit=0；`total=0` 属正常（当前 fixture 该区域无方块实体）。

## 2. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> events×2 -> blockentities -> g1/g3a/p3a/p3b/p3c/p4a 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4b.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4b.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4b.ps1 `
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
- **宿主工作目录 = 仓库根**：`--store-load` 使用相对路径 `fixtures/world-20261209/region`。
- 回归步骤以 `-SkipBuild` 调用 `verify-g1/g3a/p3a/p3b/p3c/p4a`（p3c、p4a 自身还会嵌套调用前序门禁，串行耗时较长）。

## 3. 判据表

脚本按下列顺序执行并按 **1 → 7** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在） | C++ 宿主与 Java 转接口均可编译 |
| 2 | events | `mcchajian_host.exe 40 --fast` 输出含 `[events] tick=40 block=4 consumed=44 dropped=0`，exit = 0 | Java 侧 EventRing 已初始化并正确推送/消费事件 |
| 3 | determinism | 连续两次 `40 --fast` 的 `[events]` 行**逐字节一致** | 事件计数可复现、无未初始化/竞态抖动 |
| 4 | blockentities | `--store-load <fixture> --store-area 4 --blockentities` 含 `[be] total=`（允许 `total=0`），exit = 0 | 方块实体装载/统计路径已落地 |
| 5 | regress-g1 | `verify-g1.ps1 -SkipBuild` 含 `RESULT: PASS (9/9` | G1 门禁未回归 |
| 6 | regress-g3a | `verify-g3a.ps1 -SkipBuild` 含 `RESULT: PASS (8/8` | G3a 门禁未回归 |
| 7 | regression | `verify-p3a` 7/7、`verify-p3b` 8/8、`verify-p3c` 7/7、`verify-p4a` 9/9（均 `-SkipBuild`） | 未回归 P3a/P3b/P3c/P4a 门禁 |

## 4. 排查指南

### 4.1 `[events]` 行缺失（断言 2）

- 现象：`40 --fast` 输出中找不到 `[events] ...` 行。
- 排查：
  1. **Java 侧 EventRing 未初始化**：确认 JVM 起服后插件（DemoPlugin）已加载、事件环头（header）已由宿主发布。
  2. **header 偏移不符**：C++ 与 Java 对 EventRing header 的字段偏移/结构体布局不一致 → 宿主读到的指针/容量错误，导致整行未打印。
  3. 对照 `[java] pluginTicks=... nativeReadTicks=...` 行确认 Java 端 tick 循环是否确实运行。

### 4.2 tick 数不是 40（断言 2）

- 现象：`[events] tick=NN` 且 `NN != 40`（常见为 80 = 40×2）。
- 排查：
  1. **EV_TICK 重复推送**：`begin_tick` 与 host 各自都向事件环推了一次 tick → 双写。
  2. 确认一次逻辑 tick 只产生一条 EV_TICK；检查插件/宿主两条路径是否都调用了 `push_tick`。

### 4.3 block 不是 4（断言 2）

- 现象：`[events] block=NN` 且 `NN != 4`。
- 排查：
  1. **DemoPlugin 写入次数不符**：确认演示逻辑每次 tick 阶段确写入固定次数（基线 4 次 block 事件）。
  2. **覆盖层提交未产生事件**：block 写入走了 `set_block` 直改但未触发事件，或覆盖层提交路径未接入 EventRing 推送。

### 4.4 dropped > 0（断言 2）

- 现象：`[events] dropped=NN` 且 `NN > 0`。
- 排查：
  1. **环容量不足**：EventRing 容量小于单帧事件量 → 生产者覆盖未消费槽位。
  2. **consumed 未推进**：宿主未及时 drain 事件环，导致积压溢出；检查 consume 循环是否每帧执行。

### 4.5 `[be]` 缺失（断言 4）

- 现象：`--blockentities` 输出中无 `[be] total=`。
- 排查：
  1. **blockentity 未落地**：方块实体解析/注册表未接入 store 装载路径，或 `--blockentities` 探针未触发统计打印。
  2. 确认 `--store-load` 指向同一 fixture 目录且 `--store-area 4` 生效（应同时看到 `[store] chunks=16 ...`）。
  3. `total=0` 属正常（该区域无方块实体）；断言只要求字段存在。

### 4.6 回归失败（断言 5/6/7）

- 现象：某 `verify-*` 未打印 `RESULT: PASS (n/n`。
- 排查：
  1. 单独运行该门禁定位：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-<x>.ps1 -SkipBuild`。
  2. 确认产物为最新（完整跑一次带构建的 `verify-p4b.ps1`，或不带 `-SkipBuild`）。
  3. p3c、p4a 自身会嵌套调用前序门禁；若其内部任一子门禁失败会连带失败，需逐层定位。

## 5. 已知限制

- **依赖只读 fixture**：若 `fixtures/world-20261209/region` 缺失或损坏，断言 4 会失败；脚本不会自行生成 fixture。
- **`[be] total=0` 是当前 fixture 的正常值**：断言 4 只校验字段存在与 exit=0，不硬编码非零值，避免 fixture 变化误报。
- **回归为串行嵌套**：断言 5/6/7 依次以 `-SkipBuild` 调用 g1/g3a/p3a/p3b/p3c/p4a，其中 p3c、p4a 自身又嵌套前序门禁，
  整体耗时明显高于单门禁；`-MaxTotalSec` 默认 300s 覆盖该串行链。
- **事件计数依赖 DemoPlugin 固定行为**：`block=4` 为演示插件当前写死次数；若演示逻辑调整需同步更新基线。
