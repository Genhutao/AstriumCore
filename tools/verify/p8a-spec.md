# P8a 自动验收规格（store 镜像侧写入 + 读己之写）

> 依据：P8a 任务（在 store 镜像侧补上**写**路径：`McBlock.setType(Material)` 挂载时写镜像、
> 写后同 tick 内 `McBlock.getType()` 立即可见），契约 `docs/contracts/store-write-v1.md` §3
> 验收脚本：`scripts/verify-p8a.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「镜像侧写入 → 读己之写」变成可重复门禁：挂载运行时 `[storeview] write` 行逐字段成立
（坐标 `(5,-59,5)`、`ok=1`、**`prev != state`**、`state == readback`），
`crosscheck` 仍先于 `write` 执行、`diffs=0` 不受写入污染，
**且不挂载时的既有行为原样不变**（`attached=0`、`[world] scan total=262144 diffs=0`、**无写行**），
六道既有门禁（g1/g3a/p5b/p6c/p6d/p7c）不回退。

## 1. 两套运行与不可变基线

### 1.1 B) 不挂载（既有路径，P8a 不得改动）

```
mcchajian_host.exe 40 --fast
```

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[storeview]` | `attached=0` | 未挂载 ⇒ 无镜像可写，**不进入写探针** |
| `[storeview] write` | **必须不出现** | 写探针只在挂载分支调用（分支隔离的判据） |
| `[world] scan` | `total=262144 diffs=0` | 既有算术探针仍逐块扫描 64³ 世界（262144 = 64³），零差异 |

### 1.2 A) 挂载（P8a 新增写行）

```
mcchajian_host.exe --store-attach "fixtures\world-20261209\region" --store-area 4 5 --fast
```

实测基线（stdout+stderr 合并；`base=` 为地址抖动项，脚本允许其尾随；`ns_per_op` 为抖动项，断言 6 归一化）：

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[store-attach] chunks=... bytes=...` | `chunks=16 bytes=3145728 base=0x...` | region 装载的 chunk 数 / 镜像字节数 |
| `[storeview]` | `attached=1 chunks=16 bytes=3145728` | Java 侧读到有效镜像（magic/abi 通过） |
| `[storeview] sample` | `(0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR` | 三处坐标状态映射精确 |
| `[storeview] crosscheck` | `diffs=0` | 新视图 vs 已装 64³ world 逐块一致（**写入之前**执行） |
| `[storeview] write` | `coord=(5,-59,5) prev=0 state=10 ok=1 readback=10` | **P8a 新增**：镜像侧写入 + 读己之写 |
| `[hold]` | `store-gettype ns_per_op=<x> ops=1000000`，`x <= 50` | store 读仍走缓存路径 |
| `[world] scan` | `skipped (store attached)` | 挂载时跳过既有算术探针 |

## 2. 为什么 `prev != state` 是硬判据（"空心断言"检测）

写入坐标 `(5,-59,5)` 属超平坦地形**地表之上的空气格**：

- 超平坦地表 `y=-60` 为草方块，`y=-59` 起为 air ⇒ 写入前 `prev = 0`（air）；
- 写入 `Material.DIRT` ⇒ `state = 10`（`BlockRegistry` 给出的 defaultState，脚本不硬编码该数字）；
- 因此**合法的写行必然 `prev != state`**。

若坐标误选在**本来就是该方块**的格子上（例如 `(5,-63,5)` 本来就是 DIRT），
则 `prev == state == readback`，"读回等于写入值"自动成立，但**什么也没证明**——
这就是空心断言（vacuous pass）。契约 `store-write-v1.md` §3 因此把
`ok=1` 定义为**三条件同时成立**：

```
ok=1  ⇔  getType() == DIRT  ∧  readback == state  ∧  prev != state
```

脚本对写行直接解析 `prev` / `state` / `readback` 三个字段并独立复核：
`prev != state`（断言 3 的核心）与 `state == readback`（写入生效）；
`prev == state` 一律判 **FAIL**，不看 `ok=` 字段的自我申报（避免"输出自证"）。

`state` 与 `readback` 只做**互相**比较、不与字面量 `10` 比对：
本脚本不把 `DIRT` 的 defaultState 数值写死（该值归 `BlockRegistry` / `registry-state-v1` 管），
这样映射表调整不会误判本门禁，而"写入→读回一致"的语义仍被完整锁定。

## 3. 判据表

脚本按 1 → 8 顺序执行并打印 `[P8a] n/8 <名称> PASS/FAIL`；失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 下存在 `.class`） | C++ 宿主与 Java 转接口均可编译 |
| 2 | attach | 挂载运行：`[storeview] attached=1 chunks=16 bytes=3145728`、`[storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR`、`[storeview] crosscheck diffs=0`、`[world] scan skipped (store attached)` **四条逐字** + 字段解析，exit = 0 | 镜像装载、状态映射、交叉校验、探针跳过全部成立（P7c 基线未破） |
| 3 | write | 挂载运行出现 `[storeview] write coord=(5,-59,5) prev=<p> state=<s> ok=1 readback=<r>`，且 **`prev != state`**、`state == readback`、`ok = 1` | 镜像写入生效（读己之写），**且非空心** |
| 4 | faststore | `[hold] store-gettype ns_per_op=<x>` 存在且 `x <= 50` | 写路径未把快读路径拖慢（仍非反射/代理） |
| 5 | nonattach | 不挂载运行：`[storeview] attached=0` 与 `[world] scan total=262144 diffs=0` **逐字** + 字段解析，**且全输出不出现 `[storeview] write`** | 写探针正确隔离在挂载分支内，既有路径未被改动 |
| 6 | determinism | 挂载 ×2、不挂载 ×2；两次挂载的**目标行**归一化后逐字一致、两次不挂载的**目标行**归一化后逐字一致 | 判据行是确定性的（不是随机/地址回显） |
| 7 | order | 挂载输出中 `[storeview] crosscheck` 行的行号 **小于** `[storeview] write` 行的行号 | 先校验后写（契约写死顺序；反序会让写入污染交叉校验） |
| 8 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p5b` 8/8、`verify-p6c` 7/7、`verify-p6d` 7/7、`verify-p7c` 8/8（均 `-SkipBuild -NoRegress`） | 未回归既有门禁（含 P7c 的 store 视图门禁） |

### 3.1 断言 6 的归一化口径

只比较**目标行**（其余行如 `[host] ticks=`、`[java] pluginTicks=` 等运行时行不参与比较）：

| 行 | 归一化 |
| --- | --- |
| `[store-attach] chunks=16 bytes=3145728 base=0x...` | 去掉 `base=0x...`（地址抖动） |
| `[hold] ... ns_per_op=4.66 ...` | `ns_per_op` 数值 → `<n>`（性能抖动） |
| `[storeview] attached=/sample/crosscheck/write` | 原样（必须逐字相同，含 `prev`/`state`/`readback`） |
| `[world] scan skipped (store attached)` / `total=262144 diffs=0` | 原样 |

另外要求签名非空：挂载签名 ≥ 6 行（含写行与 crosscheck 行）、不挂载签名 ≥ 2 行，
防止"两边都空 ⇒ 相等"的假通过。

## 4. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 挂载 ×1 -> 不挂载 ×1 -> 挂载 ×1 -> 不挂载 ×1 -> 六道既有门禁回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8a.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查；日常门禁用法）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8a.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8a.ps1 `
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
- **宿主工作目录 = 仓库根**：四次运行均以仓库根为工作目录（`fixtures\world-20261209\region` 为相对路径）。
- 挂载参数按 `ProcessStartInfo.Arguments` 传字符串，region 路径带双引号以容忍空格。
- 回归步骤以 `-SkipBuild -NoRegress` 串行调用 `verify-g1/g3a/p5b/p6c/p6d/p7c`。

## 5. 排查指南

### 5.1 `prev == state`（断言 3）→ 坐标选错

- 现象：写行形如 `prev=10 state=10 ok=1 readback=10`，字段自洽但断言 3 判 **FAIL**。
- 根因：**写入坐标选到了"本来就是这个方块"的格子**，写入是无操作的自我确认（空心断言）。
  P8a v1.1 修订前的 `(5,-63,5)` 正是这种情况（fixture 里该点本就是 DIRT）；改为地表之上的
  `(5,-59,5)`（air=0 → DIRT=10）后 `prev != state` 才成立。
- 排查顺序：确认 fixture 在 `(x,y,z)` 的真实状态（`[storeview] sample` 同源）→
  确认 `WRITE_X/WRITE_Y/WRITE_Z` 常量 → 确认坐标落在**已装载区块**内（越界写入 `setState` 返回 false，
  读回仍是旧值）。若换了 fixture，必须重选一个"写入前后值不同"的格子，**不要**为了过门禁而放宽断言。

### 5.2 `readback != state`（断言 3）→ 写入未生效或读的地址错

- 现象：`prev=0 state=10 ok=0 readback=0`（写没落地）或 `readback=1` 之类的错值。
- 根因优先查：
  - `StoreView.setState` 未被调用（`McBlock.setType` 挂载分支没接管，仍写 `WorldView`）；
  - `BlockPlaceEvent` 被取消（P6b 语义：先派发事件，取消则**不写**镜像）⇒ 写被吞；
  - 写与读的**地址换算不一致**（`(x,y,z) → u16 偏移` 两处公式不同，尤其 `y` 的 `+64` 基准与
    section 序），表现为写入落到相邻格、读回读到原值；
  - 写入坐标越界/未装载 ⇒ `setState` 返回 false（此时 `ok=0`）。
- 排查：先看 `ok=` 是否 0；再对齐 `setState` 与 `getState` 的偏移函数；再确认事件未被取消。

### 5.3 非挂载运行出现 `[storeview] write`（断言 5）→ 分支判断错

- 现象：`40 --fast` 的输出里出现写行（此时无镜像，写行本身必然 `state != readback`）。
- 根因：**挂载/未挂载未隔离**。写探针（`runStoreWrite`）的调用条件看错了变量
  （例如只看 `--fast`、或只看 world 句柄非空，而不是 `store_attach`/`storeview attached==1`）。
- 排查：在宿主探针分支打印一次判断依据（`store_attach != NULL` / `sv.attached`），
  确认未挂载时该分支整体不进入；同时确认 `McBlock.setType` 未挂载时仍走 `WorldView`（既有行为不变）。

### 5.4 `crosscheck` 出现在 `write` 之后（断言 7）→ 顺序错

- 现象：写行行号小于 crosscheck 行行号。
- 根因：**先写后校验 ⇒ 写入污染交叉校验**（新视图被改了一格，再与 64³ world 比对就会 `diffs>0`，
  或反过来掩盖真实差异）。契约 §3 写死顺序：`crosscheck` → `write` → WorldProbe。
- 排查：核对 `StoreView.init` / `runStoreCrosscheck` / `runStoreWrite` 的调用点顺序，
  不要把写探针提到校验之前"图省事"。

### 5.5 `crosscheck diffs > 0`（断言 2）

- 现象：`[storeview] crosscheck diffs=<非0>`。
- 根因：**镜像索引错**（段内索引公式 / `chunk_index` 遍历顺序 x-z 谁先 / y 轴方向 两处不一致），
  或 world 未装 fixture（`[store-attach] world chunks=16 blocks=262144` 缺失），
  或 P8a 的写路径**改动了填充逻辑**（写探针之前就污染了镜像 ⇒ 顺序也一起看断言 7）。
- 排查：先看 `[store-attach] world` 是否存在；再逐块核两条装载路径的索引公式；最后确认写探针位置在校验之后。

### 5.6 `[hold] store-gettype` 缺失或 `ns_per_op > 50`（断言 4）

- 现象：无 `[hold] store-gettype` 行，或数值超 50。
- 根因：写路径把快读路径拖回反射/代理（每 op 重新校验 magic/abi），或探针在挂载分支未执行。
  该阈值与既有 `[hold] getType` 同口径（debug 构建本机实测约 4–6 ns），超 50 视为明显退化。

### 5.7 断言 8 回归失败

- 现象：六道既有门禁之一不再 `RESULT: PASS`。
- 根因：P8a 改动破坏了 g1/g3a/p5b/p6c/p6d/p7c 的既有判据（最常见是 `McBlock.setType`
  未挂载分支被顺手改动 ⇒ g1/g3a 的既有写语义漂移）。
- 按失败子门禁的 `MISS n.` 行定位；子门禁以 `-SkipBuild -NoRegress` 运行，已自行打印尾部 40 行。

## 6. 已知限制

- **只断言打印行**：写行是 Java 侧探针的输出，脚本不复算镜像内容本身（不复算 u16 偏移）。
  逐块一致性由宿主内 crosscheck 负责；写→读的即时可见性由 `state == readback` 覆盖
  （同一 tick 内读回，故也覆盖了"缓存未失效"这一类缺陷）。
- **不覆盖持久化**：契约明确「镜像改动不落 C++ store，进程退出即丢」；写回 store 属 P8b 以后，
  本门禁不验（也无法验）。
- **`state` 数值不写死**：脚本只断言 `state == readback` 与 `prev != state`，不与字面量 `10` 比对；
  若 `BlockRegistry` 调整 `DIRT` 的 defaultState，本门禁**不应**失败（这是刻意留的口子）。
- **不覆盖取消事件**：`BlockPlaceEvent` 被插件取消时写应被吞（`ok=0`）——该负例需插件侧配合，
  不在本门禁内。
- **fixture 依赖**：断言 2/3/6/7 依赖 `fixtures/world-20261209/region` 存在且内容未变
  （`(5,-59,5)` 必须仍是空气、`(5,-63,0)` 必须仍是 DIRT）。脚本只读，不会写 fixture。
  **换 fixture 必须重选写入坐标**（见 5.1）。
- **性能阈值机器相关**：`ns_per_op <= 50` 沿用 P5/P6/P7 的 hold 口径，极慢机器/杀软扫描下可能抖动；
  若仅断言 4 偶发失败，先确认无并发构建/杀软干扰再判退化。
- **全量构建可能超预算**：完整流程（含 build-native 冷编译）在慢机器上可能逼近
  `-MaxTotalSec 400`；日常门禁请用 `-SkipBuild`（实测约 20 s），全量构建时可按需提高 `-MaxTotalSec`。