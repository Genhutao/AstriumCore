# P8b-3 自动验收规格（双解码与真实坐标：events2 环形消费 BLOCK2 + sample 坐标复算）

> 依据：P8b-3 任务（`[events2]` 第二解码通道：从 store emit 的 `type=3(BLOCK2)` 事件里
> 消费真实方块坐标并取样；同时不得把该路径污染到非挂载基线）
> 验收脚本：`scripts/verify-p8b3.ps1`（本步）
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）
> 口径来源：契约 v1.1（`dispatched` 的口径已在 v1.1 修正为 `5 + 3`）

## 0. 目标一句话

把「双解码 + 真实坐标」变成可重复门禁：挂载 fixture 后 `[events2]` 必须给出
`bl2=3 consumed=11 sample=(1,-64,1);(5,-59,5);(63,63,63)`（3 条 BLOCK2 全部进环、被 drain 消费、
且携带真实坐标）；把这三组坐标按 `a = x | (z<<6) | ((y+64)<<12)` **复算**回
`65 / 20805 / 524287`（与 P8b-2 的「由 `a` 反解坐标」互为反方向）；非挂载运行必须仍是
`bl2=0 consumed=44 sample=`（**空 sample 必须被显式断言**，不能被"少打印一个字段"混过去）；
挂载 `[bukkit.json]` 的 `dispatched` 必须是 `8`（5 次 tick 触发的 block/join/place + 3 次 BLOCK2）；
两次挂载 / 两次非挂载的目标行必须逐字一致；12 道既有门禁不得回退。

## 1. 被测两套运行

以仓库根为工作目录，stdout+stderr 合并后按行断言。

### A) 挂载 + emit

```
mcchajian_host.exe --store-attach "fixtures\\world-20261209\\region" --store-area 4 --store-emit 5 --fast
```

实测输出（节选，本步相关行；行尾为 CRLF）：

```
[storeemit] committed=3
[storeemit] ev k=0 type=3 a=65 b=85 reserved=85
[storeemit] ev k=1 type=3 a=20805 b=10 reserved=0
[storeemit] ev k=2 type=3 a=524287 b=7 reserved=0
[events] tick=5 block=3 consumed=8 dropped=0 cancelled=1
[events2] bl2=3 consumed=11 sample=(1,-64,1);(5,-59,5);(63,63,63)
[bukkit] listeners=5 dispatched=8 cancelled=0 exceptions=0
[bukkit.json] {"listeners":5,"dispatched":8,"cancelled":0,"exceptions":0}
```

### B) 非挂载（纯基线）

```
mcchajian_host.exe 40 --fast
```

```
[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1
[events2] bl2=0 consumed=44 sample=
[bukkit] listeners=5 dispatched=10 cancelled=3 exceptions=0
[bukkit.json] {"listeners":5,"dispatched":10,"cancelled":3,"exceptions":0}
```

> `sample=` 后面**没有任何字符**（不是空格、不是 `()`、不是 `n/a`）——断言 2 对此有显式判据。

### 1.1 `[events2]` 字段口径

```
[events2] bl2=<n> consumed=<n> sample=<c1>;<c2>;<c3>
```

| 字段 | 含义 | 挂载 | 非挂载 |
| --- | --- | --- | --- |
| `bl2` | 本轮从环里消费到的 `type=3`(BLOCK2) 事件数 | 3 | 0 |
| `consumed` | 该解码通道消费总数（= `[events] consumed` + `bl2`） | 11（8+3） | 44（44+0） |
| `sample` | 前 3 条 BLOCK2 事件的真实坐标 `(x,y,z)`，`;` 分隔 | `(1,-64,1);(5,-59,5);(63,63,63)` | **空串** |

`sample` 的三组坐标与 P8b-2 冻结的 seeds 一致（`(1,-64,1)`/`(5,-59,5)`/`(63,63,63)`）。

### 1.2 打包公式与两个方向

```
a = (x & 63) | ((z & 63) << 6) | (((y + 64) & 511) << 12)
x = a & 63;  z = (a >> 6) & 63;  y = ((a >> 12) & 511) - 64
```

- **P8b-2（反解）**：给 `a`，反算 `x/y/z`，与 seeds 比对 —— 抓"打包写入端位移错"。
- **P8b-3（复算，本步断言 5）**：给 `sample` 的真实坐标，复算 `a`，与冻结值比对 —— 抓
  "解码/取样端位移错"。两个方向互为反证：只做其中一个方向时，解码端与编码端同时写错
  （例如双方都用 `>>4`）仍能自洽通过。

脚本**不做字符串抄写**：断言 5 先从 `sample=` 里用正则解析出三组整数坐标，再用 `Pack-A`
复算；期望值 `65/20805/524287` 是冻结常量，不来自同一次运行的 `sample` 文本。

## 2. 判据表

脚本按 1 → 7 顺序执行并打印 `[P8b3] n/7 <名称> PASS/FAIL`；失败时打印断言明细、排查提示，
以及相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时判产物：宿主 exe 存在 + `java/rt/build/classes` 与 `java/demo/build/classes` 的 `.class` 计数 > 0） | 宿主与 Java 转接口都可构建；双解码运行依赖两侧产物 |
| 2 | nonmount | 非挂载运行 exit = 0；`[events] tick=40 block=4 consumed=44 dropped=0 cancelled=1` **逐字** + 字段 40/4/44/0/1；`[events2] bl2=0 consumed=44 sample=` **逐字**，且 **`sample` 为空被显式断言**（字段 == `''` **且** 整行不含任何 `(x,y,z)` 三元组）；`[bukkit.json]` == `listeners=5 dispatched=10 cancelled=3 exceptions=0` | 非挂载基线未被 BLOCK2 路径污染（分支判断正确、旧路径干净） |
| 3 | mount-events2 | 挂载运行 exit = 0；`[events2] bl2=3 consumed=11 sample=(1,-64,1);(5,-59,5);(63,63,63)` **逐字**；字段 `bl2=3`、`consumed=11`；`sample` 非空且恰为 3 组坐标，逐组 == `(1,-64,1)/(5,-59,5)/(63,63,63)` | 3 条 BLOCK2 事件进环并被 drain 消费，携带真实坐标 |
| 4 | mount-dispatch | 挂载 `[events]` 逐字 == `tick=5 block=3 consumed=8 dropped=0 cancelled=1` + 字段 5/3/8/0/1；`[bukkit.json]` == `listeners=5 dispatched=8 cancelled=0 exceptions=0`，其中 `dispatched` == **8** | 挂载路径的 dispatch 口径 = 5（tick 的 block/join/place）+ 3（BLOCK2） |
| 5 | repack | 由挂载 `sample` 解析出的三组坐标按 `x \| (z<<6) \| ((y+64)<<12)` 复算，必须分别 == `65 / 20805 / 524287` | 解码端位移自洽（复算方向，与 P8b-2 反解互为反证） |
| 6 | determinism | 两次挂载 emit、两次非挂载运行，各自的目标行（`[events]`/`[events2]`/`[bukkit]`/`[bukkit.json]`，共 4 行）**逐字一致**（Ordinal）；两次运行均 exit = 0 | BLOCK2 取样/背压不依赖非确定状态（未初始化内存、遍历顺序、随机截断） |
| 7 | regression | `verify-g1` 9/9、`g3a` 8/8、`p5a` 7/7、`p5b` 8/8、`p6a` 7/7、`p6b` 7/7、`p6c` 7/7、`p6d` 7/7、`p7c` 8/8、`p8a` 8/8、`p8b` 6/6、`p8b2` 7/7（均 `-SkipBuild -NoRegress`，且子进程 exit = 0） | 未回归既有门禁（含 P8b-1 的 store 写入门禁与 P8b-2 的 emit/反解门禁） |

### 2.1 逐字 + 字段双判据（防"输出自证"）

断言 2/3/4 对 `[events]`/`[events2]` 行**同时**要求：整行逐字（Ordinal 相等）**和**按正则解析出的
字段各自成立。只做其中一样都能被绕过：只判字段时 `sample=` 里追加杂项/格式漂移不会被发现；
只判逐字时数值含义没有被独立表达（改格式时无法定位）。

`[bukkit.json]` 用**字段级**判据（`"key":<n>` 逐个正则取数），不判键序 —— JSON 键序不属于契约。

### 2.2 空 `sample` 的显式断言（断言 2）

"sample 为空"极易被"字段根本没打印/解析失败/被别的文本占位"冒充。脚本要求三者同时成立：

1. `[events2]` 行**逐字**等于 `[events2] bl2=0 consumed=44 sample=`；
2. 正则捕获的 `sample` 值为**空串**（长度为 0）；
3. 整行**不含**任何 `(x,y,z)` 坐标三元组（`\(\s*-?\d+...` 不匹配）。

只判 1 会被"同一行多打一个空格/别的字符"绕过（逐字比较以 `TrimEnd` 归一化行尾）；
只判 2 会被解析失败（行缺失时同样得到空串）绕过；3 保证"空"是真正的空而不是占位符。

### 2.3 `dispatched` 口径（断言 4）

`dispatched` 是**监听器调用次数**，不是环消费数：挂载时 = 5 次 tick 触发的
`block/join/place` + 3 次 BLOCK2 事件 = **8**；非挂载时 = 10（无 BLOCK2）。
它与 `[events] consumed`（8）/`[events2] consumed`（11）**不是同一个计数器**，脚本不在这三者
之间做算术推导，`8` 是契约 v1.1 的冻结值。

## 3. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 非挂载#1[2] -> 挂载#1[3/4/5]
#           -> 挂载#2 + 非挂载#2[6] -> 12 道门禁回归[7]）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b3.ps1

# 只验证已有产物，不重新构建（断言 1 退化为产物存在性检查；日常门禁用法）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b3.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b3.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 500
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1` / `build-java-rt.ps1`；此时断言 1 以产物为准
  （宿主 exe + java/rt 与 java/demo 的 `.class` 计数 > 0）。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **500**）：脚本整体墙钟预算（含两次构建、4 次宿主运行与 12 道回归）。
  超过则即使 7 条断言全绿也判 FAIL，并打印 `GATE total elapsed ... >= MaxTotalSec ...`。
- `-NoRegress`：跳过断言 7（仅用于调试本脚本）。回归以 `-NoRegress` 调用子门禁，
  避免嵌套重复前序链。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。
末行固定为 `RESULT: PASS (7/7, Xs)` 或 `RESULT: FAIL (...)`，便于上层门禁 grep。

### 3.1 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：4 次运行均以仓库根为工作目录，fixture 传相对路径。
- 参数以 `ProcessStartInfo.Arguments` 传字符串；stdout/stderr 用异步 `ReadToEndAsync`
  读取以避免管道死锁，超时 `Kill()`。
- 回归串行调用 12 道门禁（`-SkipBuild -NoRegress`），任一子进程 exit ≠ 0 或末行不含
  期望的 `RESULT: PASS (n/n` 即判 FAIL。

## 4. 排查指南

### 4.1 `bl2=0`（挂载却没消费到 BLOCK2，断言 3）

- 现象：挂载运行仍打印 `[events2] bl2=0 consumed=8 sample=`。
- 根因优先查：
  - **emit 的 3 条事件未进环**：`type=3` 事件在 push 时被过滤（类型映射漏 `BLOCK2`）、
    或入环前被 set/overlay 路径吞掉；
  - **drain 未处理 `type=3`**：第二解码循环缺少 `case 3` 分支，或分支里没有把事件计到 `bl2`。
- 排查：先看 `[storeemit] committed=3` 是否仍在（事件是否产生），再看环侧 push 的类型判定，
  最后看 drain 的 switch 是否有 `type=3`。

### 4.2 `sample=` 非空（非挂载，断言 2）

- 现象：非挂载运行 `[events2] ... sample=(...)`，或 `sample=` 后面有占位符/空格。
- 根因：**分支判断错** —— 挂载标志位（store attached）判断反了、取样条件没用"本轮是否挂载"，
  或 `sample` 缓冲区未在新进程/新轮次清零（旧路径被污染、静态缓冲区残留）。
- 排查：确认 `sample` 的取样点被 `store attached` 与 `bl2 > 0` 双重保护；确认缓冲区每次
  取样前清零。

### 4.3 `dispatched` ≠ 8（挂载，断言 4）

- 现象：`[bukkit.json] dispatched=9/10/11/…`（非 8）。
- 根因：**口径错**。契约 v1.1 口径 = 5 次 tick 触发的 `block/join/place` + 3 次 BLOCK2 = 8。
  常见偏差：把 BLOCK2 的 3 次重复计到普通 dispatch（→11）、把 `[events] consumed`（8）当成
  dispatched（原本巧合相等，但 BLOCK2 计数改动后立刻暴露）、或漏计 BLOCK2（→5）。
- 排查：核对 dispatch 计数点（监听器调用处）与 BLOCK2 分支各自的 `++`，确认只加一次。

### 4.4 复算 ≠ 65 / 20805 / 524287（断言 5）

- 现象：`k0/k1/k2` 复算值与冻结值不符（明细逐条打印坐标 → a → expect）。
- 根因：**解码位移错**。正确口径 `x` 低 6 位、`z` 中 6 位、`y+64` 高 9 位：
  `a = (x&63) | ((z&63)<<6) | (((y+64)&511)<<12)`。典型错法：`z` 用 `<<4`、`y` 用 `<<8`、
  忘了 `-64` 基准（`y` 直接用负数）。
- 排查：逐事件手算 `(1,-64,1) → 1|(1<<6)|(0<<12)=65`；
  `(5,-59,5) → 5|(5<<6)|(5<<12)=5+320+20480=20805`；
  `(63,63,63) → 63|(63<<6)|(127<<12)=63+4032+520192=524287`。
- 注意：此断言与 P8b-2 断言 4 方向相反，**两端同时错位**时两边都会红；只有本步（复算）
  能定位"解码端"错位。

### 4.5 `consumed` ≠ 11（挂载，断言 3）

- 现象：`[events2] consumed=8`（= `[events] consumed`，说明 BLOCK2 完全没计入）
  或 `consumed=14/…`（重复计数）。
- 根因：`type=3` **未计入**第二通道的 consumed（drain 计数漏加），或同一事件被两个通道各计一次。
- 排查：核对 `consumed = 基础通道消费数 + bl2` 的累加点，确认每事件只计一次。

### 4.6 断言 6 确定性失败

- 现象：两次挂载（或两次非挂载）的 4 行目标行不一致。
- 根因：`sample` 取样依赖未初始化内存/遍历顺序不稳定；环容量不足导致随机截断
  （`dropped` 变化）；`bl2` 累计未在进程启动时清零。
- 定位：明细里直接打印了两次的 4 行，逐行 diff 即可。

### 4.7 断言 7 回归失败

- 现象：12 道既有门禁之一不再 `RESULT: PASS`。
- 根因：双解码改动外溢到普通事件路径（`[events]` 计数/dispatch 口径变了），或 store 环结构变更
  破坏了 P8b-1/P8b-2 的判据。
- 定位：按失败子门禁的 `MISS n.` 行看；子门禁以 `-SkipBuild -NoRegress` 运行，已自行打印尾部 40 行。

## 5. 已知限制

- **只断言打印行**：脚本不 dump 环内存布局、不校验 Java 侧事件对象字段；只校验宿主导出的
  `[events]`/`[events2]`/`[bukkit.json]` 行。
- **`sample` 只取前 3 条**：`sample` 的语义就是"前 3 条 BLOCK2"，更多事件的坐标不在本门禁内。
- **事件数/坐标硬编码**：`bl2=3`、三条坐标、`dispatched=8` 与 fixture 及 `--store-area 4`
  的覆盖层提交规模绑定；若 fixture 或挂载范围调整，基线需同步更新（这是有意的：
  本步判据就是"这 3 条特定事件、这 3 组坐标"）。
- **只测一组挂载参数**（`--store-emit 5`）：其他刻度/多次 emit 的累积不在本门禁内。
- **只覆盖 y 方向打包**：坐标为 `y=-64/-59/63` 三点，未穷举 y 全域；`x/z` 取 `1/5/63`
  覆盖低位与上边界。
- **不覆盖持久化**：契约明确不写回 `.mca`，本步不涉及。
- **断言 4 与断言 6 有耦合**：`dispatched` 同时出现在 `[bukkit.json]` 目标行里，若实现改了
  dispatch 数，4 与 6 会同时红（6 以"两次一致"为基准，不等于"等于期望值"）。

## 6. 反证（确认断言不是空过）

把判据改坏后跑 `-SkipBuild -NoRegress`（脚本副本放系统临时目录，仓库内文件不动；
副本把 `$Root` 固定为仓库绝对路径），每次只红**对应的那一条**，退出码 1：

| 改坏的点 | 结果 | 说明 |
| --- | --- | --- |
| `$MountDispatchedExpect = 8` → `7` | 6/7 FAIL，**仅 4 红** | 断言 4 真的在比 `dispatched` 口径 |
| `$ExpA[2]` `524287` → `524286` | 6/7 FAIL，**仅 5 红** | 断言 5 真的在比复算值（k2 才红） |
| `Pack-A` 的 `-shl 6` → `-shl 4` | 6/7 FAIL，**仅 5 红**，三条全错 | 断言 5 抓解码位移错（`65/20805/524287` → `17/20565/521215`） |
| `$NonMountArgs` 换成挂载参数 | 6/7 FAIL，**仅 2 红**，明细 `sampleEmpty=False` | 断言 2 的"空 sample"确实在判（不是只看行是否出现）；同时逐字行缺失 |
| `$NonEventsLine` 的 `consumed=44` → `43` | 6/7 FAIL，**仅 2 红**，`eventsExact=False` 而字段判据仍 True | 断言 2 的逐字判据独立于字段判据 |
| `$MountEvents2Line` 的 `bl2=3` → `bl2=2` | 6/7 FAIL，**仅 3 红**，`exact=False` 而字段 True | 断言 3 的逐字判据生效 |
| `$SeedX` 的 `1` → `2` | 6/7 FAIL，**仅 3 红**，`exact=True` 而 `coords` 判据 False | 断言 3 的坐标级复核独立于逐字字符串 |
| 非挂载 #2 换成挂载参数 | 6/7 FAIL，**仅 6 红**，明细打印两次 4 行 | 断言 6 真的在比两次输出一致性 |
| `$DemoClassRel` 指向不存在的目录（`-SkipBuild`） | 6/7 FAIL，**仅 1 红**，明细 `.class=0` | 断言 1 的产物判据真的在检查 Java 侧产物 |

> 注：断言 6 的确定性判据与断言 2/3 共享同一组目标行，故实现改坏时会同时红——
> 这是设计使然（确定性以"目标行"为基准）。独立性反证如上表"非挂载 #2 换成挂载参数"一行。