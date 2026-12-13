# P7c 自动验收规格（store 视图接真实存档）

> 依据：P7c 任务（把真实 region 存档装载为 store 视图镜像，镜像地址经环境变量交给 Java，
> Java 侧 `storeview` 探针只读校验 + 与已装 world 交叉校验）
> 验收脚本：`scripts/verify-p7c.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「真实存档 → store 视图镜像 → Java 侧只读复用」变成可重复门禁：
挂载运行时 `[store-attach]`/`[storeview]` 的尺寸、sample 三值、交叉校验 diffs=0 逐字成立，
`[hold] store-gettype` 仍走缓存读（`ns_per_op <= 50`），字节口径自洽，
**且不挂载时的既有算术探针 `[world] scan total=262144 diffs=0` 与全部既有行为原样不变**，
五道既有门禁（g1/g3a/p5b/p6c/p6d）不回退。

## 1. 两套运行与不可变基线

### 1.1 B) 不挂载（既有路径，P7c 不得改动）

```
mcchajian_host.exe 40 --fast
```

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[storeview]` | `attached=0` | 未挂载时 Java 侧不读镜像，走原有路径 |
| `[world] scan` | `total=262144 diffs=0` | 既有算术探针仍逐块扫描 64³ 世界（262144 = 64³），零差异 |

其余既有行（`[events]` / `[demo] revert` / `[hold] getType <= 50` / `[bukkit.json]` 5/10/3/0 等）
由断言 8 的既有门禁（g1/g3a/p5b/p6c/p6d）继续覆盖，P7c 不重复冻结。

### 1.2 A) 挂载（P7c 新增路径）

```
mcchajian_host.exe --store-attach "fixtures\world-20261209\region" --store-area 4 5 --fast
```

实测基线（stdout+stderr 合并；`base=` 为地址抖动项，脚本允许其尾随）：

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[store-attach] chunks=... bytes=...` | `chunks=16 bytes=3145728 base=0x...` | store 从 region 装载的 chunk 数 / 视图镜像字节数 |
| `[store-attach] world` | `chunks=16 blocks=262144` | 同一 region 同步装入 64³ 世界（16 chunk × 16×16×64 = 262144 块），供交叉校验 |
| `[storeview]` | `attached=1 chunks=16 bytes=3145728` | Java 侧读到有效镜像（magic/abi 校验通过） |
| `[storeview] sample` | `(0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR` | 三处坐标的状态映射精确 |
| `[storeview] crosscheck` | `diffs=0` | 新 store 视图 vs 已装 64³ world 逐块一致 |
| `[world] scan` | `skipped (store attached)` | 挂载时跳过既有算术探针（避免重复扫描） |
| `[hold]` | `store-gettype ns_per_op=<x> ops=1000000`，`x <= 50` | store 读走缓存路径，非反射/代理 |

## 2. 字节口径（断言 7 的关键）

`store-area 4 5` ⇒ 4×4 = **16 chunks**；每 chunk `16×384×16 = 98304` 块
= **24 sections × 4096 blocks**；每 block 状态 **2 bytes**（16 位 block state）。

```
bytes = chunks × sections × blocks/section × bytes/block
      = 16 × 24 × 4096 × 2
      = 3145728          (= 3 MiB)
```

断言 7 不是「读死数字」，而是：
1. 从输出解析 `[store-attach]` 与 `[storeview]` 两条 `bytes`；
2. 断言两者都等于脚本内按上式算出的 `$BytesExpected`；
3. 断言两行 `chunks` 一致、`bytes` 一致、且 `$BytesExpected == 3145728`（口径自洽）。

若头字段写成 payload bytes（不含头部/对齐）或 total bytes（含头部），两行之一必与公式不符。

## 3. 判据表

脚本按 1 → 8 顺序执行并打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在 `.class`） | C++ 宿主与 Java 转接口均可编译 |
| 2 | nonattach | 不挂载 `40 --fast`：`[storeview] attached=0` 与 `[world] scan total=262144 diffs=0` **逐字**出现 + 字段解析（attached=0、total=262144、diffs=0）；exit = 0 | 不挂载路径未被 P7c 改动，既有算术探针仍在跑 |
| 3 | attach | 挂载运行：`[store-attach] chunks=16 bytes=3145728`（允许 `base=0x...` 尾随）且 `[storeview] attached=1 chunks=16 bytes=3145728` **逐字**；exit = 0 | 真实 region 被装载为 store 视图，镜像地址成功交给 Java |
| 4 | sample | 挂载 `[storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR` 逐字 + 三值/三元组顺序解析精确 | 状态映射（state→Material）与镜像填充偏移正确 |
| 5 | crosscheck | `[storeview] crosscheck diffs=0` 且 `[world] scan skipped (store attached)` 逐字/字段成立，**且**挂载运行中不出现 `[world] scan total=` | 新视图与已装 world 逐块一致；挂载时算术探针确被跳过 |
| 6 | faststore | `[hold] store-gettype ns_per_op=<x> ops=1000000` 存在且 `x <= 50` | store 读走缓存路径（非反射/代理） |
| 7 | bytes | 解析两行 `bytes`，均 == `16*24*4096*2`（== 3145728），两行 chunks/bytes 互相一致 | 尺寸口径（payload vs total）正确且自洽 |
| 8 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p5b` 8/8、`verify-p6c` 7/7、`verify-p6d` 7/7（均 `-SkipBuild -NoRegress`） | 未回归既有门禁 |

## 4. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 不挂载 ×1 -> 挂载 ×1 -> 五道既有门禁回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p7c.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查；日常门禁用法）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p7c.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p7c.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 400
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1` 与 `build-java-rt.ps1`；此时断言 1 以
  `build/native/msvc-x64-debug/mcchajian_host.exe` 存在**且** `java/rt/build/classes` 下存在 `.class` 为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **400**）：脚本整体墙钟预算（含构建与回归链）。超过则即使 8 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ... >= MaxTotalSec ...`。
- `-NoRegress`：跳过断言 8（仅用于调试本脚本）。回归以 `-NoRegress` 调用子门禁，避免嵌套重复前序链。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：两套运行均以仓库根为工作目录（`fixtures\world-20261209\region` 为相对路径）。
- 挂载参数按 `ProcessStartInfo.Arguments` 传字符串，region 路径带双引号以容忍空格。
- 回归步骤以 `-SkipBuild -NoRegress` 串行调用 `verify-g1/g3a/p5b/p6c/p6d`。

## 5. 排查指南

### 5.1 勾了挂载却 `attached=0`（断言 3 / 5）

- 现象：挂载运行里出现 `[storeview] attached=0`，或 `attached=1` 但缺 `chunks=/bytes=`，或 sample 全 `AIR`。
- 根因优先查：**环境变量 `MCCHAJIAN_STORE_VIEW` 未传 / 被覆盖，或 magic / abi 校验失败**。
  宿主在 `--store-attach` 分支先 `mc_store_view_build`，再 `_putenv_s("MCCHAJIAN_STORE_VIEW", <指针>)`；
  Java 侧读到指针后要先验 **magic** 与 **abi**。任一处不符（指针为 0、环境变量在 JVM 创建前被清、
  magic/abi 常量与冻结头不一致）都会退化成 `attached=0`。
  排查顺序：确认 `[store-attach]` 行先于 `[storeview]` 出现（视图构建成功）→ 确认 `_putenv_s`
  在 `jvm.create` 之前执行 → 确认 Java 侧 magic/abi 校验常量与 `native/src/bridge/storeview.h` 冻结值一致。

### 5.2 `crosscheck diffs > 0`（断言 5）

- 现象：`[storeview] crosscheck diffs=<非0>`。
- 根因优先查：**段内索引公式或 `chunk_index` 顺序错，或 world 未装 fixture（host attach 分支缺 `mc_world_load`）**。
  交叉校验是「新 store 视图」与「同一 region 装进 64³ world 后的旧视图」逐块比对，两个独立路径必须同源：
  - 段内索引公式（section → blocks 的展开顺序、y 轴方向）两处不一致 ⇒ 逐块错位 ⇒ diffs>0；
  - `chunk_index` 的遍历顺序（x/z 谁先、区域边长用 `area` 还是固定 4）不一致 ⇒ chunk 对不上 ⇒ diffs>0；
  - 若 host 的 `--store-attach` 分支漏掉 `mc_world_load`，world 为空 ⇒ 全量 diff（且 `[store-attach] world` 行缺失）。
  排查：先看 `[store-attach] world chunks=16 blocks=262144` 是否存在；再核对两条路径的索引公式与 chunk 顺序。

### 5.3 sample 不对（断言 4）

- 现象：`[storeview] sample` 三值任一不是 `BEDROCK` / `DIRT` / `AIR`（例如 `(0,-64,0)=AIR`，或 `(0,63,0)=DIRT`）。
- 根因优先查：**状态映射（state→Material）或镜像填充偏移错**。
  - state→Material 映射表错：数值读对了但翻译错（BEDROCK 应为 state 0 对应基岩语义）；
  - 镜像填充偏移错：镜像内 block 索引的 `y` 起点/步长算错，读到了相邻方块（常见于把
    `y=-64` 当成 `y=0` 基准，或 section 基址少了 `(y+64)/16` 的偏移）。
  排查：把 sample 三坐标换算成期望的镜像内 block 序号，与 C++ 填充代码逐偏移核对；
  再检查 Java 侧 `state → Material` 映射与 `[world]` 侧同一映射是否一致。

### 5.4 `bytes` 不符（断言 7）

- 现象：`[store-attach]` 或 `[storeview]` 的 `bytes` 不等于 `3145728`，或两行不一致。
- 根因优先查：**头字段口径（payload vs total）**。
  - 统计「payload 字节」还是「total 字节（含头部/对齐/padding）」两处混用，会差一个头部长度；
  - 视图构建返回的 `vs.bytes` 与 Java 侧结构体字段 `bytes` 若一处按 `chunks*24*4096*2`、
    另一处按 `chunks*16*384*16` 的块数口径（乘错/漏乘 2 bytes），数字会对不上；
  - 两行不一致（一 3145728、一 3145728+header）即口径混用。
  排查：把公式写成断言脚本里的 `16*24*4096*2`，与两行同时比对；差值为常数 ⇒ 头字段/对齐；
  成倍数 ⇒ bytes/block 漏乘。

### 5.5 挂载时仍出现 `[world] scan`（断言 5）

- 现象：挂载运行里出现 `[world] scan total=262144 diffs=0`（而不是 `skipped (store attached)`）。
- 根因优先查：**未跳过算术探针**。挂载时 world 已由 store 路径装载，若仍执行既有逐块算术扫描
  就既浪费时间又掩盖视图问题。检查宿主探针分支的判断条件（例如是否只看 `store_attach` 非空，
  还是错误地看了 `fast` 或 world 句柄），确保挂载时直接打印 `skipped` 并跳过扫描。

### 5.6 `[hold] store-gettype` 缺失或 `ns_per_op > 50`（断言 6）

- 现象：无 `[hold] store-gettype` 行，或数值超 50。
- 根因：store 读路径没走缓存（退回反射/代理/每 op 重新校验），或探针未在挂载分支执行。
  该阈值与既有 `[hold] getType` 同口径（debug 构建本机实测约 4 ns），超 50 视为明显退化。

### 5.7 断言 8 回归失败

- 现象：五道既有门禁之一不再 `RESULT: PASS`。
- 根因：P7c 改动破坏了 g1/g3a/p5b/p6c/p6d 的既有判据。按失败子门禁的 `MISS n.` 行定位；
  子门禁以 `-SkipBuild -NoRegress` 运行，输出已由其自身打印尾部 40 行。

## 6. 已知限制

- **只断言打印行**：sample 三值与 crosscheck 是 Java 侧探针的输出，脚本不复算镜像内容本身；
  逐块一致性由宿主内 crosscheck 负责（它同时覆盖两条独立装载路径，故仍是强约束）。
- **fixture 依赖**：断言 2/3/4/5/7 依赖 `fixtures/world-20261209/region` 存在且内容未变
  （r.-1.-1.mca … r.0.0.mca 四个文件）。脚本只读，不会写 fixture。
- **不覆盖异常路径**：region 缺失/损坏（宿主 exit 14/15/16）、`--store-area` 越界、
  环境变量被外部覆盖等负例不在本门禁内，属于 P7c 以外的错误处理验收。
- **性能阈值机器相关**：`ns_per_op <= 50` 沿用 P5/P6 的 hold 口径，极慢机器/杀毒扫描下可能抖动；
  若仅断言 6 偶发失败，先确认无并发构建/杀软干扰再判退化。
- **全量构建可能超预算**：完整流程（含 build-native 冷编译）在慢机器上可能逼近
  `-MaxTotalSec 400`；日常门禁请用 `-SkipBuild`（实测约 15 s），全量构建时可按需提高 `-MaxTotalSec`。