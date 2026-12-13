# P6d 自动验收规格（句柄统一：McWorld / McPlayer）

> 依据：P6d 任务（Bootstrap 接线 `McWorld` / `McPlayer` 句柄，`McEntity` 注入 world，`McPlayer` 位置常量）
> 验收脚本：`scripts/verify-p6d.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）

## 0. 目标一句话

把「世界 / 玩家 / 实体句柄在宿主默认 `40 --fast` 下统一接线」变成可重复门禁：
新增的 `[world] handle=...` 与 `[player] handle=...` 两行逐字成立、`[player]` 的 `world=` 与
`[world]` 的 `name=` **指向同一个句柄**（都是 `world`）、`loc=` 精确 `(3.5,5.0,5.5)`，
同时 **P6c 的既有全部行为与计数原样不变**（`[bukkit.json]` 5/10/3/0、`[entity.json]` 2/4/2/1/1），
且两次运行逐字节稳定、七道既有门禁全 PASS。

## 1. 不可变基线

默认命令 `mcchajian_host.exe 40 --fast`（宿主 `[host] classpath += N dep jar(s)` 打到 **stderr**，
PowerShell 显示为 NativeCommandError，但 exit=0；脚本合并 stdout+stderr 后按文本断言）。

P6d 新增（逐字冻结）：

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[world] handle` | `handle=McWorld name=world min=-64 max=320` | 世界句柄统一：`McWorld` 包装 `world`，高度范围 -64..320 |
| `[player] handle` | `handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)` | 玩家句柄统一：`McPlayer` 绑定 `world`，位置常量 `(3.5,5.0,5.5)` |

结构化计数（与 **P6c 完全相同** → 证明 P6d **未新增任何事件**）：

| 行 | 值 |
| --- | --- |
| `[bukkit.json]` | `{"listeners":5,"dispatched":10,"cancelled":3,"exceptions":0}` |
| `[entity.json]` | `{"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}` |

既有基线（P4/P5a/P5b/P6a/P6b/P6c，P6d 不得改动）：

| 行 | 值 |
| --- | --- |
| `[events]` | `tick=40 block=4 consumed=44 dropped=0 cancelled=1` |
| `[demo] revert` | `index=20802 state=20802 prev=20802 ok=1` |
| `[demo] join` | `player=McPlayer event=PlayerJoinEvent` |
| `[demo] bukkit` | `event=BlockBreakEvent priority=HIGH cancelled=1` |
| `[demo] place` | `event=BlockPlaceEvent cancelled=1` |
| `[demo] place-revert` | `coord=3,5,5 ok=1` |
| `[world] tickcommit` | `... raw=12345 ... ok=1` |
| `[hold]` | `getType ns_per_op=<x> ops=1000000`，`x <= 50` |
| 实体五行（P6c） | `[entity] spawned=2 e1=20 e2=20` / `[demo] damage entity=E1 amount=10.0 cancelled=1 health=20` / `[demo] damage entity=E2 amount=10.0 cancelled=0 health=10` / `[demo] death entity=E2 health=0` / `[entity] final e1=20 e2=0 dead=1` |

## 2. 句柄一致性的实测语义（P6d，关键）

断言 6 不是分别校验两行“看起来对”，而是**跨行一致性**：

| 关系 | 判据 | 含义 |
| --- | --- | --- |
| `[player].world=` == `[world].name=` | 两值 `-ceq` 相等，且都 == `world` | 玩家所在的 world 句柄与世界句柄是**同一个实体**（名字一致），排除 `null` / 不一致注入 |
| `[player].loc=` | 精确 == `(3.5,5.0,5.5)` | 玩家位置常量未被改动 |

这样设计使「两行各自写死却能通过」失效：若 `McEntity` 未注入 world，`[player]` 的 `world=` 会是
`null` 或缺失，`world=` == `name=` 立即失败；若位置常量被改，`loc=` 精确比对失败。

## 3. 判据表

脚本按 1 → 7 顺序执行并打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在） | C++ 宿主与 Java 转接口均可编译 |
| 2 | handles | 两条新行**逐字**出现：`[world] handle=McWorld name=world min=-64 max=320`、`[player] handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)`；exit = 0 | Bootstrap 已接线 `McWorld`/`McPlayer` |
| 3 | counters | `[bukkit.json]` == `{"listeners":5,"dispatched":10,"cancelled":3,"exceptions":0}` **且** `[entity.json]` == `2/4/2/1/1`（逐字 + 字段解析双重校验） | 与 P6c 完全相同 → P6d 未新增事件 |
| 4 | baseline | 既有八行不变（events / revert `prev=20802 ok=1` / join / demo-bukkit / place / place-revert / tickcommit `raw=12345 ok=1` / hold `ns_per_op<=50`）**且**实体五行逐字 | 既有 P4/P5a/P5b/P6a/P6b/P6c 行为未被 P6d 改动 |
| 5 | determinism | 两次 `40 --fast` 的 **18 条目标行**归一化（去 `base=`/`ns_per_op=`）后逐字节一致 | 句柄接线 / 计数 / 既有行均可复现、无竞态抖动 |
| 6 | consistency | `[player].world=` == `[world].name=`（均为 `world`），且 `[player].loc=` 精确 `(3.5,5.0,5.5)` | 句柄统一真实成立，位置常量正确 |
| 7 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p5a` 7/7、`verify-p5b` 8/8、`verify-p6a` 7/7、`verify-p6b` 7/7、`verify-p6c` 7/7（均 `-SkipBuild -NoRegress`） | 未回归既有门禁 |

### 断言 5 的「归一化」与「18 条目标行」语义

- 归一化仅替换抖动字段：`base=<x>`、`ns_per_op=<x>`，其余字节原样保留。
- 18 条目标行：world-handle / player-handle / bukkit / entity.json / bukkit.json / events / revert /
  join / demo-bukkit / place / place-revert / tickcommit / hold / entity-spawned / damage-E1 /
  damage-E2 / death / entity-final。
- `[hold] ns_per_op` 属性能抖动项，归一化后参与一致性比较；其**阈值**（`<=50`）由断言 4 覆盖。

## 4. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 40 --fast ×2 -> 七道既有门禁回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6d.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6d.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6d.ps1 `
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
- 回归步骤以 `-SkipBuild -NoRegress` 串行调用 `verify-g1/g3a/p5a/p5b/p6a/p6b/p6c`。

## 5. 排查指南

### 5.1 新行缺失（断言 2）

- 现象：`[world] handle=...` 或 `[player] handle=...` 不出现。
- 根因优先查：**Bootstrap 未接线 `McWorld` / `McPlayer`**。
  检查宿主启动阶段（Bootstrap）是否创建/注册了 `McWorld` 与 `McPlayer` 句柄并打印对应行；
  若探针未在世界/玩家初始化后执行，或被 `--fast` 提前收束跳过，该行整体缺失。

### 5.2 `world=` 为 null（断言 6）

- 现象：`[player] ... world=null`，或 `world=` 缺失，或与 `[world].name=` 不一致。
- 根因优先查：**`McEntity` 未注入 world**。
  检查 `McPlayer`（继承自实体）在构造 / 绑定时是否拿到有效的 world 句柄；若 world 指针为空、
  未回填或指向了不同的世界对象，`world=` 会为 `null` 或与 `name=` 不等。

### 5.3 计数变化（断言 3）

- 现象：`[bukkit.json]` 或 `[entity.json]` 任一字段偏离冻结值（5/10/3/0 或 2/4/2/1/1）。
- 根因优先查：**有人新增了事件**。
  P6d **不允许**新增任何事件——句柄统一不得改变事件派发计数。若 `listeners`/`dispatched`/`cancelled`
  变大，说明新增了监听器或派发点；若变小，说明事件路径被改断。逐项对比 P6c 基线定位。

### 5.4 `loc=` 不匹配（断言 6）

- 现象：`[player]` 的 `loc=` 不等于 `(3.5,5.0,5.5)`。
- 根因优先查：**`McPlayer` 位置常量被改**。
  检查玩家初始化时写入的位置常量（x=3.5, y=5.0, z=5.5）是否被改动或格式变化（精度、分隔符）。

### 5.5 既有行变（断言 4）

- 现象：events / revert / join / demo-bukkit / place / place-revert / tickcommit / hold / 实体五行任一不再匹配。
- 根因优先查：**动了不该动的行为**。
  P6d 只应“接线句柄”，不应改动事件环计数（`[events]`）、世界提交、HIGH 取消路径、实体流程或
  句柄缓存性能（`[hold] ns_per_op<=50`，若超标说明走了反射/代理而非缓存读）。

### 5.6 断言 7 回归失败

- 现象：七道既有门禁之一不再 `RESULT: PASS`。
- 根因：P6d 改动破坏了 g1/g3a/p5a/p5b/p6a/p6b/p6c 的既有判据。
  按失败子门禁的 `MISS n.` 行定位；子门禁以 `-SkipBuild -NoRegress` 运行，输出已由其自身打印尾部 40 行。
