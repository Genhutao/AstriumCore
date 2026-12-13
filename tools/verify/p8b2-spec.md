# P8b-2 自动验收规格（store 事件 emit + 打包反解 + set 行为不变 + 确定性）

> 依据：P8b-2 任务（store 事件迁移：`--store-emit` 从覆盖层提交事件、按位打包成 `a`，
> 并把 `reserved` 透传到 Java 侧；同时不得回退 P8b-1 的单格写入行为）
> 验收脚本：`scripts/verify-p8b2.ps1`（本步）
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「store 事件 emit」变成可重复门禁：挂载 fixture 后 `--store-emit 5` 必须
`committed=3` 且逐字产出三条 `[storeemit] ev` 行；三条事件的打包值 `a` 必须能按
`x=a&63 / z=(a>>6)&63 / y=((a>>12)&511)-64` **反解**回 seeds `(1,-64,1)/(5,-59,5)/(63,63,63)`；
`reserved` 字段必须原样透传（`85/0/0`，历史 bug 已修，全 0 即回退）；
`--store-set` 的基线哈希 / 写入哈希变化 / 越界回基线三条行为不得变化；
两次 emit 运行结果必须确定一致；六道既有门禁（p8b/p8a/p3a/p3b/p3c/p4a）不得回退。

## 1. 被测挂载运行

以仓库根为工作目录，stdout+stderr 合并后按行断言：

```
mcchajian_host.exe --store-attach "fixtures\world-20261209\region" --store-area 4 --store-emit 5 --fast
```

实测输出（节选，本步相关行）：

```
[storeemit] committed=3
[storeemit] ev k=0 type=3 a=65     b=85 reserved=85
[storeemit] ev k=1 type=3 a=20805  b=10 reserved=0
[storeemit] ev k=2 type=3 a=524287 b=7  reserved=0
```

> 说明：`--store-emit 5` 的 `5` 是 emit 触发点/刻度（沿用挂载命令原样），
> 实际产出 **3** 条提交事件（`committed=3`）。脚本按内容断言，不依赖 `5` 的语义。

### 1.1 打包公式（`a` 是 x/z/y 的位打包产物）

```
x = a & 63                 (低 6 位)
z = (a >> 6) & 63          (中 6 位)
y = ((a >> 12) & 511) - 64 (高 9 位，基准 -64)
```

三条事件的 `a` 反解后必须分别等于 seeds：

| k | a | a 反解 (x,y,z) | seed |
| --- | --- | --- | --- |
| 0 | 65 | `(1,-64,1)` | `(1,-64,1)` |
| 1 | 20805 | `(5,-59,5)` | `(5,-59,5)` |
| 2 | 524287 | `(63,63,63)` | `(63,63,63)` |

脚本做的是**反解而非复算**：只从 `a` 里拆出 x/z/y 再与 seeds 比对；不重实现打包公式、
也不复算 `a`。这样打包位移一旦写错（x 6 位 / z 6 位 / y+64 9 位任一处），反解就会落到错误坐标。

### 1.2 `--store-set` 关键行为（与 P8b-1 一致）

本步不改变 set 语义，故复用 `verify-p8b.ps1` 的三条关键运行：

```
R0 基线   --store-load <fx> --store-area 4 --store-hash
          [storehash] fnv=0x054AFADE1715A722      <- 冻结基线，逐字
R1 写入   --store-set 5 -59 5 10 + 装载 + hash
          [storeset] x=5 y=-59 z=5 state=10 ok=1 readback=10
          [storehash] must != 基线                 <- 写落地
R2 越界   --store-set 5 320 5 10 + 装载 + hash
          [storeset] x=5 y=320 z=5 state=10 ok=0 readback=0
          [storehash] must == 基线                 <- 未写、未分配
```

## 2. 判据表

脚本按 1 → 7 顺序执行并打印 `[P8b2] n/7 <名称> PASS/FAIL`；失败时打印断言明细、
排查提示，以及相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` exit = 0（`-SkipBuild` 时以 `build/native/msvc-x64-debug/mcchajian_host.exe` 存在为准） | 宿主可编译；只判 native（emit 运行不涉 Java 编译产物） |
| 2 | committed | E 运行 exit = 0，且 `[storeemit] committed=3` **逐字** + 字段解析 == 3 | 覆盖层提交了正好 3 条事件（不是 0/背压截断/被 set 过滤） |
| 3 | ev-lines | 三条 `[storeemit] ev` 行**逐字**（Ordinal），且解析字段 `type`=`3/3/3`、`a`=`65/20805/524287`、`b`=`85/10/7`、`reserved`=`85/0/0` | 事件内容与顺序完全正确；`reserved` 原样透传 |
| 4 | unpack | 由三条 `a` 反解 `x=a&63`、`z=(a>>6)&63`、`y=((a>>12)&511)-64`，分别 == `(1,-64,1)/(5,-59,5)/(63,63,63)` | 打包位移自洽（反解而非复算） |
| 5 | store-set | R0 基线哈希 == `0x054AFADE1715A722`（逐字 + 字段）；R1 写入哈希 != 基线且 `ok=1 readback=10`；R2 越界哈希 == 基线且 `ok=0 readback=0`；三条运行均 exit=0 | P8b-1 单格写入行为未回退 |
| 6 | determinism | 再跑一次 emit，`[storeemit]` 目标行（committed + 三条 ev，共 4 行）与第一次**逐字一致**；两次目标 ev 行均逐字出现 | emit 结果确定，无随机/未初始化差异 |
| 7 | regression | `verify-p8b` 6/6、`verify-p8a` 8/8、`verify-p3a` 7/7、`verify-p3b` 8/8、`verify-p3c` 7/7、`verify-p4a` 9/9（均 `-SkipBuild -NoRegress`） | 未回归既有门禁（含 P8b-1 的 store 写入门禁） |

### 2.1 逐字 + 字段双判据（防"输出自证"）

断言 2/3 对 `[storeemit]` 行**同时**要求：整行逐字（Ordinal 相等）**和**按正则解析出的
字段各自成立。只做其中一样都可以被"字段自洽但格式漂移"或"格式对但数值错"绕过：

- 只判字段：`a=065`、追加杂项字段之类的格式漂移不会被发现；
- 只判逐字：`type/a/b/reserved` 的含义没有被独立表达，改格式时无法定位。

### 2.2 断言 6 的确定性判据

两次 emit 是**两个独立进程**、各自重新挂载同一 fixture。若两次 `[storeemit]` 目标行不一致
（例如一次 committed=2、或 `reserved` 某次全 0、或事件顺序漂移），说明 emit 依赖了
非确定状态（未初始化内存、遍历顺序不稳定、背压随机截断）。脚本把两次的
committed + 三条 ev 行按顺序拼成文本做 Ordinal 比较。

## 3. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native -> emit#1 -> committed/ev/unpack -> set 三条 -> emit#2 确定性 -> 六道门禁回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b2.ps1

# 只验证已有产物，不重新构建（断言 1 退化为"产物存在性"检查；日常门禁用法）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b2.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b2.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 400
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1`；此时断言 1 以宿主 exe 存在为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **400**）：脚本整体墙钟预算（含构建与回归链）。超过则即使 7 条断言
  全绿也判 FAIL，并打印 `GATE total elapsed ... >= MaxTotalSec ...`。
- `-NoRegress`：跳过断言 7（仅用于调试本脚本）。回归以 `-NoRegress` 调用子门禁，
  避免嵌套重复前序链。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。
末行固定为 `RESULT: PASS (7/7, Xs)` 或 `RESULT: FAIL (...)`，便于上层门禁 grep。

### 3.1 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：emit 与 set 运行均以仓库根为工作目录，fixture 传相对路径。
- 参数以 `ProcessStartInfo.Arguments` 传字符串；stdout/stderr 用异步 `ReadToEndAsync`
  读取以避免管道死锁，超时 `Kill()`。
- 回归步骤串行调用 `verify-p8b/p8a/p3a/p3b/p3c/p4a`（`-SkipBuild -NoRegress`）。

## 4. 排查指南

### 4.1 `reserved` 全 0（断言 3）→ `mc_bridge_push_event` 丢了 reserved 透传

- 现象：`[storeemit] ev ... reserved=0`（全三条为 0，而 k=0 应为 85）。
- 根因：**历史 bug**——bridge 侧 push_event 的入参结构体新增了 `reserved` 字段，但
  透传路径（C++ → Java JNI 结构/字段映射）漏拷 `reserved`，导致事件里的保留位恒为 0。
  该 bug 已在 P8b-2 修复；若重现说明修复被回退或被新代码覆盖。
- 排查：核对 `mc_bridge_push_event` 的签名与实现、Java 侧事件结构字段顺序/偏移，
  确认 `reserved` 被写入而非默认 0。

### 4.2 `a` 值不对（断言 3/4）→ 打包位移错

- 现象：`a` 不等于 `65/20805/524287`，或反解出的 x/z/y 不落在 seeds。
- 根因：位打包/解包的位移或掩码写错。正确口径：
  **x 占低 6 位、z 占中 6 位、y+64 占高 9 位**：
  ```
  a = (x & 63) | ((z & 63) << 6) | (((y + 64) & 511) << 12)
  ```
- 校验：逐事件手工反解 `x=a&63`、`z=(a>>6)&63`、`y=((a>>12)&511)-64`，与
  `(1,-64,1)/(5,-59,5)/(63,63,63)` 对照。错位最典型是 z 用了 `>>4`、y 用 `>>8`、
  或 y 忘了 `-64` 基准。

### 4.3 `committed != 3`（断言 2）→ 覆盖层背压或 set 过滤

- 现象：`committed=0/1/2/4`。
- 根因优先查：
  - **覆盖层背压**：emit 队列/环形缓冲容量不足，提交被丢弃或部分提交；
  - **set 过滤**：写回空气（`state=0`）等 no-op 被误当事件提交、或反之把应提交的事件过滤掉；
  - emit 触发点（`--store-emit 5` 的刻度）与提交计数口径不一致。
- 排查：先看覆盖层提交路径的 drop/backpressure 分支是否命中；再看 set 过滤条件是否
  把 `type=3` 的事件误删。

### 4.4 `--store-set` 哈希不再变化（断言 5）→ 覆盖层提交未生效

- 现象：`[storeset] ... ok=1 readback=10` 但 `hash == baseline`（明细 `changed=False`）；
  或越界写后 hash 偏离基线。
- 根因：`mc_store_set` 写到副本/side buffer、`[storehash]` 打印在写入之前、
  或边界判定缺失导致越界也写落地。
- 排查：确认写入真的落到 store 段内 u16（非副本）；确认 `[storehash]` 在 `[storeset]` 之后；
  对照 `y=319`（合法）与 `y=320`（越界）。详见 `tools/verify/p8b-spec.md` §5。

### 4.5 断言 7 回归失败

- 现象：六道既有门禁之一不再 `RESULT: PASS`。
- 根因：P8b-2 的 emit/reserved 改动破坏了既有判据，常见是 `mc_bridge_push_event`
  结构体变更外溢到别的 bridge ABI 消费者，或覆盖层提交改变了 set 路径。
- 定位：按失败子门禁的 `MISS n.` 行看；子门禁以 `-SkipBuild -NoRegress` 运行，
  已自行打印尾部 40 行。

## 5. 已知限制

- **只反解不复算**：断言 4 从 `a` 拆出 x/z/y 与 seeds 比对，不重实现打包公式、
  不复算 `a`；"为什么 `a` 正好是这个值"不由本脚本证明（打包实现的正确性由反解 + 逐字双重覆盖）。
- **只断言打印行**：脚本不 dump 事件内存布局、不校验 Java 侧事件对象字段（只校验 bridge 打印的 `reserved`）。
  `reserved` 是否真被 Java 侧消费需由 Java 单测/端到端另行覆盖。
- **emit 事件数硬编码 3**：与 fixture 和 `--store-area 4` 的覆盖层提交规模绑定；若 fixture 或
  挂载范围调整，`committed` 与三条事件基线需同步更新（这是有意的：本步判据就是"3 条特定事件"）。
- **只测一条 emit 触发点**（`--store-emit 5`）：其他刻度/多次 emit 的事件累积不在本门禁内。
- **只覆盖 y 方向打包**：seeds 覆盖 `y=-64/-59/63` 三点，未穷举 y 全域；x/z 取 1/5/63 覆盖低位边界。
- **不覆盖持久化**：契约明确不写回 `.mca`，本步不涉及。
- **`--store-set` 只复用 P8b-1 三条关键行为**：完整的 set 幂等/边界矩阵仍由 `verify-p8b.ps1` 覆盖，
  本步只做"未回退"抽检。

## 6. 反证（确认断言不是空过）

把判据改坏后跑 `-SkipBuild -NoRegress`（脚本副本放 `/tmp`，仓库内文件不动），
每条只红**对应的那一条**断言，退出码 1：

| 改坏的点 | 结果 | 说明 |
| --- | --- | --- |
| `$CommittedLine` 改成 `committed=4` | 6/7 FAIL，**仅 2 红** | 断言 2 真的在比 committed 值 |
| `$EmitLines[0]` 的 `reserved=85` 改成 `reserved=0` | 6/7 FAIL，**仅 3 红** | 断言 3 的 reserved 透传判据生效（同时会触断言 4/6 相关行，见下） |
| `$ExpA[2]` 改成 `524286` | 6/7 FAIL，**仅 3 红** | 断言 3 的 a 值判据生效 |
| `Unpack-A` 的 `-shr 12` 改成 `-shr 8` | 6/7 FAIL，**仅 4 红** | 断言 4 的反解与 seeds 不符（打包位移判据生效） |
| `$BaselineHashExpected` 改成 `0000000000000000` | 6/7 FAIL，**仅 5 红** | 断言 5 真的在比基线哈希 |
| 断言 6 强制第二次 emit 的 `-OutKey` 复用脏输出 / 改期望行 | 6/7 FAIL，**仅 6 红** | 断言 6 真的在比两次输出一致性 |

> 注：断言 6 的确定性判据与断言 3 共享同一组逐字行，故改坏 emit 行时 3 与 6 会同时红——
> 这是设计使然（确定性以"目标行逐字"为基准）。独立性反证请单改 `Get-EmitLines` 的比较或用
> 两次不同刻度触发对照。
