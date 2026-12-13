# P8b-1 自动验收规格（C++ store 内存写入 + 读回 + 哈希自证）

> 依据：P8b-1 任务（在 **C++ store** 侧补上单格写入 `mc_store_set`：装载 fixture 后
> 对 `(5,-59,5)` 写 `state=10`，读回即得，且 `storehash` 自证"写真的落地了"）
> 契约：`docs/contracts/store-set-v1.md` §3
> 验收脚本：`scripts/verify-p8b.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「store 内存写入」变成可重复门禁：对已装载区块内 `(5,-59,5)` 写 `state=10` 必须
`ok=1 readback=10` **且 `storehash` 必然变化**；越界写（`y=320`）与写回空气（`state=0`）
必须 `ok=0` / 哈希**回到基线**（不写、不分配）；五道既有门禁（p3a/p3b/p3c/p4a/p8a）不回退。

## 1. 四条被测运行与不可变基线

所有运行都以仓库根为工作目录、stdout+stderr 合并后按行断言。**每条运行都是"重新装载
一份全新鲜 store"**，因此 `[storehash]` 是否变化 == 内存树是否被写动。

```
mcchajian_host.exe --store-load fixtures\world-20261209\region --store-area 4 [--store-set <x> <y> <z> <state>] --store-hash
```

### 1.1 关键实现事实：`--store-set` 必须与 `--store-load` 同行

`native/src/host/main.cpp` 的写入探针嵌在装载分支内：

```cpp
if (!opt.store_load.empty()) {
    ... mc_store_load_region(...);
    if (opt.store_set) { ok = mc_store_set(...); printf("[storeset] ..."); }
    if (opt.store_hash) { printf("[storehash] ..."); }
}
```

⇒ **`--store-set` 单独出现时既不装载也不写**，只会退化成"空 store 哈希"
（`0xCBF29CE484222325`，即 FNV-1a64 offset basis）而**假绿**。
脚本因此把四条运行统一构造为 `--store-set <4 参数> + --store-load + --store-area 4 + --store-hash`，
并在断言 2 显式要求基线哈希 **≠ offset basis**（防止"根本没装载"的空过）。

### 1.2 R0 基线（未写）

```
[store] chunks=16 sections=16 bytes=131072 blocks=20606 unresolved=0
[storehash] fnv=0x054AFADE1715A722
```

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[store]` | `chunks=16 sections=16` | fixture 装载了 16 个区块、16 个段（与 `--store-area 4` 的 4×4 区块一致） |
| `[storehash]` | `0x054AFADE1715A722` | **冻结基线**：fixture 与 store 布局未变时必须逐字如此 |

### 1.3 R1 写入 `(5,-59,5)=10`

```
[storeset] x=5 y=-59 z=5 state=10 ok=1 readback=10
[storehash] fnv=0xE8C3DFB4E3901D24
```

| 字段 | 值 | 含义 |
| --- | --- | --- |
| `ok` | `1` | 写入成功（坐标在域内且在已装载区块内） |
| `readback` | `10` | 写后 `mc_store_get` 立即可见（读己之写） |
| `[storehash]` | `0xE8C3DFB4E3901D24` | **必须 ≠ 基线**（哈希覆盖段内 u16 ⇒ 写真的落地了） |

坐标口径：超平坦地形 `y=-60` 为草、`y=-59` 起为空气 ⇒ 写前该格 `state=0`，
写 `10` 后从"全 air 段未分配"变成"分配段并写值"，哈希因此必然变化。

### 1.4 R2 越界 `y=320`

```
[storeset] x=5 y=320 z=5 state=10 ok=0 readback=0
[storehash] fnv=0x054AFADE1715A722
```

`y=320` 是 y 域 `[-64,319]` 的紧邻越界值。`ok=0`、`readback=0`（未写，读到空气），
且哈希 **必须 == 基线**（一格未写、一段未分配）。

### 1.5 R3 写回空气 `state=0`

```
[storeset] x=5 y=-59 z=5 state=0 ok=1 readback=0
[storehash] fnv=0x054AFADE1715A722
```

契约语义：写入值本就是 0 时"语义等价于空气"，**直接返回 1 而不分配段**。
因此哈希 **必须 == 基线**——这条同时是"幂等"判据和"段分配不污染统计/偏移"判据：
若实现为了写 0 而先分配段（或把 0 写到错偏移），哈希就会偏离基线。

## 2. 为什么哈希能当"写没写"的判据

`mc_store_hash`（`native/src/bridge/store.cpp`）把**每个已分配段**的 u16 按
`(cz,cx) → 段 Y 升序 → z → y → x` 顺序做 FNV-1a64。两个性质被本脚本利用：

1. **写值必变**：改 u16 ⇒ 哈希变（断言 3）；
2. **分配也必变**：段表/段数量进入遍历范围 ⇒ 即使写 0 但"顺手分配了段"也会变（断言 5 因此能抓）；
3. **不写必不变**：越界写不碰任何段 ⇒ 哈希逐字回基线（断言 4）。

脚本只做**十六进制串的 Ordinal 比较**（统一大写，16 位），不复算 FNV：
复算哈希需要重实现索引公式，那等于把被测实现抄一遍，无法独立校验。

## 3. 判据表

脚本按 1 → 6 顺序执行并打印 `[P8b] n/6 <名称> PASS/FAIL`；失败时打印断言明细、
排查提示，以及相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` exit = 0（`-SkipBuild` 时以 `build/native/msvc-x64-debug/mcchajian_host.exe` 存在为准） | 宿主可编译；只判 native（本步四条运行不涉 Java，避免无谓耗时） |
| 2 | baseline | R0 exit = 0、`[store] chunks=16 sections=16`、`[storehash] fnv=0x054AFADE1715A722` **逐字** + 字段；且哈希 ≠ FNV offset basis | 基线可复现：fixture 与 store 布局未被改动，且确实装载了 |
| 3 | write | R1 exit = 0、`[storeset] x=5 y=-59 z=5 state=10 ok=1 readback=10` **逐字** + 六个字段（x/y/z/state/ok/readback）独立复核，**且哈希 ≠ 基线** | 写入真的落地（不是 stub、不是写到副本），且读回即所得 |
| 4 | bounds | R2 exit = 0、`[storeset] x=5 y=320 z=5 state=10 ok=0 readback=0` **逐字** + 字段（`ok=0`、`readback=0`、`y=320`），**且哈希 == 基线** | 边界判定存在，且越界不写、不分配 |
| 5 | idempotent | R3 exit = 0、`[storeset] x=5 y=-59 z=5 state=0 ok=1 readback=0` **逐字** + 字段，**且哈希 == 基线** | 写回空气是 no-op：0 值不分配段、不污染哈希 |
| 6 | regression | `verify-p3a` 7/7、`verify-p3b` 8/8、`verify-p3c` 7/7、`verify-p4a` 9/9、`verify-p8a` 8/8（均 `-SkipBuild -NoRegress`） | 未回归既有门禁（含 P8a 的 store 镜像写门禁） |

### 3.1 逐字 + 字段双判据（防"输出自证"）

断言 3/4/5 对 `[storeset]` 行**同时**要求：整行逐字（Ordinal 相等）**和**按正则解析出的
六个字段各自成立。只做其中一样都可以被"字段自洽但格式漂移"或"格式对但数值错"绕过：

- 只判字段：`y=05`、追加杂项字段之类的格式漂移不会被发现；
- 只判逐字：`ok` / `readback` 的含义没有被独立表达，改格式时无法定位。

### 3.2 断言 3 的"哈希必然变化"是硬判据

`ok=1 readback=10` 仍可能是**空心**的：实现完全可以写到一个副本、或只维护一个
"上次写入值"缓存让 `get` 回显。哈希覆盖段内全部 u16、且 R1 与 R0 都是**独立进程**
重新装载同一 fixture，所以"哈希不变"只能解释为**没落到 store 里**。

## 4. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native -> 基线 -> 写入 -> 越界 -> 写回空气 -> 五道既有门禁回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b.ps1

# 只验证已有产物，不重新构建（断言 1 退化为"产物存在性"检查；日常门禁用法）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p8b.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 400
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1`；此时断言 1 以宿主 exe 存在为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **400**）：脚本整体墙钟预算（含构建与回归链）。超过则即使 6 条断言
  全绿也判 FAIL，并打印 `GATE total elapsed ... >= MaxTotalSec ...`。
- `-NoRegress`：跳过断言 6（仅用于调试本脚本）。回归以 `-NoRegress` 调用子门禁，
  避免嵌套重复前序链。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。
末行固定为 `RESULT: PASS (6/6, Xs)` 或 `RESULT: FAIL (...)`，便于上层门禁 grep。

实测（本机 debug 预设）：`-SkipBuild` 约 **23 s**、含 `build-native` 约 **26 s**，远低于 400 s 预算。

### 4.1 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：四条运行均以仓库根为工作目录，fixture 传相对路径。
- 参数以 `ProcessStartInfo.Arguments` 传字符串；stdout/stderr 用异步 `ReadToEndAsync`
  读取以避免管道死锁，超时 `Kill()`。
- 回归步骤串行调用 `verify-p3a/p3b/p3c/p4a/p8a`（`-SkipBuild -NoRegress`）。

## 5. 排查指南

### 5.1 基线哈希变了（断言 2）→ 有人改了 store 布局或 fixture

- 现象：`hash=0x............` 与 `expected=0x054AFADE1715A722` 不等（但 `ok`/装载行都正常）。
- 根因优先查：
  - **fixture 被改动**（`fixtures/world-20261209/region` 下 `.mca` 时间戳/大小变化）——
    脚本对 fixture 只读，但别的任务可能动过；
  - **store 段布局改动**：段内 u16 索引公式（`y+64` 基准、`section` 序）、
    `mc_store_hash` 的遍历顺序（`(cz,cx) → 段 Y → z → y → x`）、FNV 初值/乘子；
  - **装载口径改动**：`--store-area 4` 的区块范围（4×4）、全 air 段是否分配（
    分配策略变 ⇒ 遍历的段集合变 ⇒ 哈希变）。
- 排查顺序：先 `git status fixtures/` 确认 fixture 未动 → 再看
  `native/src/bridge/store.cpp` 的装载/哈希两处是否被 P8b-1 顺手改动 →
  用 `[store] chunks=16 sections=16` 确认装载规模没变。
- **不要**为了让门禁变绿而改脚本里的冻结值——基线值就是"布局未变"的证据。

### 5.2 写入后哈希未变（断言 3）→ `mc_store_set` 未落地（仍在用 stub）

- 现象：`[storeset] ... ok=1 readback=10` 看起来正常，但 `hash == baseline`
  （明细里 `changed=False`）。
- 根因优先查：
  - `mc_store_set` 仍是桩（直接 `return 1;`，或只把值写进一个 side buffer，
    `mc_store_get` 从 side buffer 回显 ⇒ 读回"正确"但 store 树没动）；
  - 写到了**副本**（宿主 `mc_store_load_region` 后复制了一份数组再写副本）；
  - 写入坐标落在**未分配段**但实现走了"分配后不写值"的早退分支；
  - 哈希算在写之前（`printf` 顺序被改：`[storehash]` 在 `[storeset]` 之前）。
- 排查：确认 `mc_store_set` 里真的走到"段内 u16 = state"那一行；确认
  `[storehash]` 打印在 `[storeset]` 之后（脚本只按内容断言，不按行序——行序错时
  会出现"写没生效"的假象，请一并核对）。
- 注意：**`readback` 不能自证**。它和写入走同一条实现路径，桩实现能同时伪造两者；
  唯一的第三方证据是哈希。

### 5.3 越界 `ok=1`（断言 4）→ 边界判定缺失

- 现象：R2 输出 `[storeset] ... y=320 ... ok=1`（甚至 `readback=10`），哈希偏离基线。
- 根因优先查：
  - y 域判定写错方向或边界（应为 `y ∈ [-64,319]`，`y=320` 必须拒绝）；
   注意 `y+64` 若算成 `unsigned` 会回绕，`320+64=384` 可能落进"看似合法"的范围；
  - 段索引计算先截断再判域（先 `(y+64)>>4` 落到合法 section，再没检查余数）；
  - 未装载区块与越界共用同一分支时，只判了"区块已装载"而没判 y。
- 排查：把 `y=320` 与 `y=319`（合法上界）各跑一次对照；再 `y=-65`/`y=-64` 对照下界。
- 本脚本只覆盖 **y 越界**（`y=320`）。x/z 落在装载范围外（未装载区块）属另一条分支，
  见 §6 已知限制。

### 5.4 写回 0 哈希不回基线（断言 5）→ 段分配污染统计或写入了错偏移

- 现象：`[storeset] x=5 y=-59 z=5 state=0 ok=1 readback=0` 但 `hash != baseline`。
- 根因优先查：
  - **写了 0 却顺手分配了段**：契约要求"值本就是 0 ⇒ 直接返回 1，不分配"。
    分配会让该段进入 `mc_store_hash` 的遍历集合（内容全 0 也参与 FNV 累积）⇒ 哈希变；
  - **段分配计数/统计被污染**（`sections_allocated` 增长改变了遍历规模或段序）；
  - **写到了错偏移**：`y=-59` 的段内索引算错，实际改了 `y=-59±k` 或相邻 `(x,z)` 的格子
    （用 R1 与 R3 交替跑可看出：R3 的哈希应等于基线，若等于 R1 的哈希说明落到了同一格）；
  - **写 0 走了"删段"路径**：把已分配的段回收，段集合变化 ⇒ 哈希偏离。
- 排查：先在 `mc_store_set` 里打印"是否分配段"的决定；再对齐 `(x,y,z) → u16 偏移`
  与 `mc_store_get` 的同一公式（两处不一致是最常见的错偏移来源）。

### 5.5 断言 6 回归失败

- 现象：五道既有门禁之一不再 `RESULT: PASS`。
- 根因：P8b-1 的改动破坏了既有判据，最常见是**装载语义被顺手改动**
  （`--store-area` 的区块范围、全 air 段是否分配、`[store]` 统计行字段）——
  p8a 的 `attached=1 chunks=16 bytes=3145728`、`crosscheck diffs=0` 直接依赖装载结果；
  p3a/p3b/p3c/p4a 依赖 anvil/registry 侧基线，通常不受影响，若红说明改动外溢。
- 定位：按失败子门禁的 `MISS n.` 行看；子门禁以 `-SkipBuild -NoRegress` 运行，
  已自行打印尾部 40 行。

## 6. 已知限制

- **只断言打印行，不复算内容**：脚本不重算 FNV、不复算 u16 偏移，也不 dump 段内容。
  写入正确性由"`readback` + 哈希变化"两者交叉覆盖；哈希**数值本身**被冻结，
  但"哈希为什么是这个值"不由本脚本证明。
- **只覆盖 y 越界**：契约 §3 还提了 `x=-1` / 未装载区块，本步只测 `y=320`（最贴边的
  上界越界）。x/z 越界需要另一组 `--store-set` 坐标与另一份 `--store-area` 对照，
  留待 P8b 后续步（事件迁移会带新的坐标语义基线）。
- **不覆盖退化调用**：`--store-set` 不带 `--store-load`（不装载、不写）这类 CLI 误用
  不在门禁内；脚本只保证正常路径。
- **不覆盖持久化**：契约明确"不写回 `.mca`"（持久化属 P8b 后续步）。因此
  "进程退出后重装载看到写入值"**必须**为假，也不做断言。
- **不覆盖统计字段**：`[store] bytes=/blocks=/unresolved=` 只记录不硬判（`chunks`/`sections`
  判 16）。若这些统计口径调整，本门禁不会拦；它们由 p8a 的字节数判据间接兜住。
- **写入值硬编码 `state=10`**：与 P8a 不同，本步直接对 `DIRT` 的 defaultState 数值比对
  （契约 §3 写死 `state=10`）。若 `BlockRegistry` 调整 DIRT 的 defaultState，
  本脚本与契约需同步改（这是有意的：P8b-1 的判据就是"写 10 读 10"）。
- **单次运行、不做进程间确定性重复**：哈希的确定性由"基线值冻结"兜住（同一 fixture
  两次装载若哈希不同，断言 2/4/5 会以不同方式红）。

## 7. 反证（确认断言不是空过）

把判据改坏后跑 `-SkipBuild -NoRegress`（脚本副本放 `/tmp`，仓库内文件不动），
每条只红**对应的那一条**断言，退出码 1：

| 改坏的点 | 结果 | 说明 |
| --- | --- | --- |
| `$BaselineHashExpected` 改成 `0x0000...` | 5/6 FAIL，**仅 2 红** | 断言 2 真的在比基线值 |
| `$WriteSetLine` 改成 `state=99 ... readback=99` | 5/6 FAIL，**仅 3 红** | 断言 3 的逐字判据生效（字段仍自洽也不放过） |
| `$OobY` 改成 `-59`（合法坐标） | 5/6 FAIL，**仅 4 红** | 断言 4 真的在判越界（`ok` 变 1、哈希脱离了基线） |
| `$AirState` 改成 `10`（不再是空气） | 5/6 FAIL，**仅 5 红** | 断言 5 真的在判"写回 0 是 no-op" |