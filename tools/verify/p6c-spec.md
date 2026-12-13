# P6c 自动验收规格（实体伤害 / 死亡流程）

> 依据：P6c 任务（实体探针 `EntityProbe` 在 tick7 生成实体 + `DemoPlugin.onDamage` 取消 E1 伤害 + E2 扣血致死）
> 验收脚本：`scripts/verify-p6c.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`
> 只读 fixture：`fixtures/world-20261209/region`（脚本对 `fixtures/**` 只读，绝不写入）
> 被测插件源：`java/demo/src/com/mcchajian/demo/DemoPlugin.java`（`onDamage` / 实体事件派发路径）

## 0. 目标一句话

把「实体事件（伤害 / 死亡）真正进入 Bukkit 事件环、插件可取消 E1 的伤害、E2 扣血致死、
实体侧计数以结构化 `[entity.json]` 实测输出，并叠加进既有 `[bukkit]` / `[bukkit.json]` 计数」
变成可重复门禁：实体五行逐字成立、`[entity.json]` 五字段实测、`[bukkit.json]` ==
**既有推导基础值 + 实体增量**，且既有八行基线不变、两次运行逐字节稳定、六道既有门禁全 PASS。

## 1. 不可变基线

默认命令 `mcchajian_host.exe 40 --fast`（宿主 `[host] classpath += N dep jar(s)` 打到 **stderr**，
PowerShell 显示为 NativeCommandError，但 exit=0；脚本合并 stdout+stderr 后按文本断言）。

P6c 新增（逐字冻结）：

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[entity] spawned` | `spawned=2 e1=20 e2=20` | tick7 实体探针生成 E1/E2，血量各 20 |
| `[demo] damage E1` | `entity=E1 amount=10.0 cancelled=1 health=20` | 插件 `onDamage` 取消 E1 的 10 点伤害，血量不变 |
| `[demo] damage E2` | `entity=E2 amount=10.0 cancelled=0 health=10` | E2 伤害未被取消，血量 20→10 |
| `[demo] death` | `entity=E2 health=0` | E2 血量归零，触发死亡事件 |
| `[entity] final` | `e1=20 e2=0 dead=1` | 终态：E1 满血、E2 死亡 |

结构化计数（`[entity.json]` 五字段，**顺序固定**）：

`[entity.json] {"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}`

既有基线（P4/P5a/P5b/P6a/P6b，P6c 不得改动）：

| 行 | 值 | 含义 |
| --- | --- | --- |
| `[events]` | `tick=40 block=4 consumed=44 dropped=0 cancelled=1` | 事件环计数（P5a 基线） |
| `[demo] revert` | `index=20802 state=20802 prev=20802 ok=1` | 回写闭环（P5a 基线） |
| `[demo] join` | `player=McPlayer event=PlayerJoinEvent` | PlayerJoinEvent（P6a 基线） |
| `[demo] bukkit` | `event=BlockBreakEvent priority=HIGH cancelled=1` | HIGH 处理器取消（P5b 基线） |
| `[demo] place` | `event=BlockPlaceEvent cancelled=1` | BlockPlaceEvent 取消（P6b 基线） |
| `[demo] place-revert` | `coord=3,5,5 ok=1` | 取消阻断写入（P6b 基线） |
| `[world] tickcommit` | `... raw=12345 expect=12345 ok=1` | 世界提交（P4 基线） |
| `[hold]` | `getType ns_per_op=<x> ops=1000000`，`x <= 50` | 真实句柄缓存命中 |
| `G1-OK` | 出现 | G1 全链路仍成立 |

## 2. `[entity.json]` 实测语义（P6c，关键）

`[entity.json]` 由实体侧事件计数**实测**得出，不是写死常量：

| 字段 | 语义 | 推导自洽关系（断言 3 交叉校验） |
| --- | --- | --- |
| `spawned` | 已生成实体数 | == `[entity] spawned=(\d+)` 的数值（=2） |
| `dispatched` | 实体事件派发次数 | == `1 + damage 行数 + death 行数`（= 1+2+1 = 4） |
| `listeners` | 实体监听器数（`onDamage` / `onDeath`） | 固定 2（不随事件行变化） |
| `cancelled` | 被取消的实体事件数 | == `[demo] damage` 行中 `cancelled=1` 的行数（=1） |
| `dead` | 死亡实体数 | == `[demo] death` 行数（=1） |

断言 3 同时要求 **五字段等于冻结值** `{2,4,2,1,1}` **且**上述每一条推导关系成立：
这样就无法用「常量回填」通过——例如把 `cancelled` 写死为 1 而实际没有任何取消，
推导关系 `cancelled == damage 行中 cancelled=1 的行数` 会失败。

## 3. `[bukkit.json]` 期望值推导规则（P6b 推导 + P6c 实体增量）

门禁**不硬编码** `[bukkit.json]` 四字段，而是：

1. 由当次输出中**既有事件行**推导基础值（`Get-DerivedBukkitBase`）：

   | 字段 | 基础值公式 | 期望基础值 |
   | --- | --- | --- |
   | `listeners` | `demo-bukkit 行?1:0 + join 行?1:0 + place 行?1:0` | **3** |
   | `dispatched` | `4`（固定 4 条 `EV_BLOCK`→`BlockBreakEvent`）`+ join?1:0 + place?1:0` | **6** |
   | `cancelled` | `demo-bukkit cancelled=1?1:0 + place cancelled=1?1:0` | **2** |

2. 再由 **`[entity.json]`** 读实体增量 `eL/eD/eC`（缺失按 0 计，向后兼容旧 exe）：

   | 期望字段 | 公式 |
   | --- | --- |
   | `listeners` | `3 + eL` |
   | `dispatched` | `6 + eD` |
   | `cancelled` | `2 + eC` |
   | `exceptions` | `0` |

本机实测 `[entity.json]` 为 `{listeners:2, dispatched:4, cancelled:1}`，
故 `[bukkit.json]` 期望 `5 / 10 / 3 / 0`，与实际
`{"listeners":5,"dispatched":10,"cancelled":3,"exceptions":0}` 一致。

旧 `[bukkit] listeners=... dispatched=... cancelled=... exceptions=...` 行仍校验**存在且四字段齐全**，
但**不冻结数值**（数值语义由 `[bukkit.json]` 推导覆盖）。

## 4. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native + build-java-rt -> 40 --fast ×2 -> 六道既有门禁回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6c.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6c.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p6c.ps1 `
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
- 回归步骤以 `-SkipBuild -NoRegress` 串行调用 `verify-g1/g3a/p5a/p5b/p6a/p6b`。

## 5. 判据表

脚本按下列顺序执行并按 **1 → 7** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build | `scripts/build-native.ps1` 与 `scripts/build-java-rt.ps1` 均 exit = 0（`-SkipBuild` 时 exe 与 `java/rt/build/classes` 存在） | C++ 宿主与 Java 转接口均可编译 |
| 2 | entities | 五条实体行**逐字**出现：`[entity] spawned=2 e1=20 e2=20`、`[demo] damage entity=E1 amount=10.0 cancelled=1 health=20`、`[demo] damage entity=E2 amount=10.0 cancelled=0 health=10`、`[demo] death entity=E2 health=0`、`[entity] final e1=20 e2=0 dead=1`；exit = 0 | 生成 / 取消伤害 / 扣血致死 / 终态全链路成立 |
| 3 | entity-json | `[entity.json]` 五字段 == `{"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}`，且与实体事件行推导自洽（见 §2）；行格式固定、字段顺序固定 | 实体计数为实测，非硬编码 |
| 4 | bukkit-json | `[bukkit.json]` 四字段 == `3+eL / 6+eD / 2+eC / 0`（`eL/eD/eC` 取自 `[entity.json]`）；旧 `[bukkit]` 行存在且四字段齐全 | 门禁推导消费 entity.json；Bootstrap 把实体事件计入 Bukkit 计数 |
| 5 | baseline | 既有八行不变：`[events]`、`[demo] revert ... prev=20802 ok=1`、`[demo] join`、`[demo] bukkit ... cancelled=1`、`[demo] place ... cancelled=1`、`[demo] place-revert coord=3,5,5 ok=1`、`[world] tickcommit ... raw=12345 ... ok=1`、`[hold] getType ns_per_op<=50` | 既有 P4/P5a/P5b/P6a/P6b 基线未被 P6c 改动 |
| 6 | determinism | 两次 `40 --fast` 的 **16 条目标行**归一化（去 `base=`/`ns_per_op=`）后逐字节一致 | 实体生成/伤害/死亡可复现、无竞态抖动 |
| 7 | regression | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p5a` 7/7、`verify-p5b` 8/8、`verify-p6a` 7/7、`verify-p6b` 7/7（均 `-SkipBuild -NoRegress`） | 未回归既有门禁 |

### 断言 6 的“归一化”与“16 条目标行”语义

- 归一化仅替换抖动字段：`base=<x>`、`ns_per_op=<x>`，其余字节原样保留。
- 16 条目标行：bukkit / entity.json / bukkit.json / events / revert / join / demo-bukkit /
  place / place-revert / tickcommit / hold / entity-spawned / damage-E1 / damage-E2 / death / entity-final。
- `[hold] ns_per_op` 属性能抖动项，归一化后参与一致性比较；其**阈值**（`<=50`）由断言 5 覆盖。

## 6. 排查指南

### 6.1 `[entity]` 行缺失（断言 2）

- 现象：`[entity] spawned=...` 或 `[entity] final ...` 不出现。
- 根因优先查：**`EntityProbe` 未在 tick 7 执行**。
  检查宿主 tick 循环里 `EntityProbe` 的调度点是否为 tick7（与世界/事件探针同一命令队列），
  以及命令 drain 是否发生在 `40 --fast` 前段；若探针被排到终局之后或被 `--fast` 提前收束跳过，该行整体缺失。

### 6.2 `[demo] damage ... cancelled=0`（但 E1 应当 =1）（断言 2）

- 现象：`[demo] damage entity=E1 ... cancelled=0`，或 E1 的 `health` 变成 10。
- 根因优先查：**Demo 的 `onDamage` 未命中 E1**。
  典型原因：`onDamage` 的 `@EventHandler` 未注册（`listeners` 会少 1）、优先级/过滤器把 E1 排除、
  实体身份判定用了错误的 id（E1/E2 大小写或 handle 映射错位）、或事件在插件注册前已派发。

### 6.3 `[entity.json]` 字段不符（断言 3）

- 现象：五字段中任一偏离冻结值，或推导关系（§2）不成立。
- 根因优先查：**计数非实测（可能硬编码）**。
  例如 `dispatched` 写死 4 而实际只派发 3 次、`cancelled` 写死 1 但没有任何取消行，
  会在 `cancelled == damage 行中 cancelled=1 的行数` / `dispatched == 1+damage+death` 上暴露。
  另需检查 `spawned` 是否取自 `[entity] spawned` 的实测值，而非配置常量。

### 6.4 `[bukkit.json]` 与推导不符（断言 4）

- 现象：`listeners/dispatched/cancelled` 偏离 `3+eL / 6+eD / 2+eC`，或 `exceptions>0`。
- 根因优先查（两类）：
  1. **门禁推导未消费 `entity.json`**：`Get-DerivedBukkitExpected` 未叠加 `eL/eD/eC`（应按 `[entity.json]` 解析），
     于是 `[bukkit.json]` 多了实体增量而期望值没有同步。
  2. **Bootstrap 未把实体事件计入**：实体事件走了旁路派发，没有经过 Bukkit 事件环的计数点，
     于是 `[bukkit.json]` 只有 `5/10/3` 中的基础 `3/6/2`，缺实体增量。
  另：`exceptions>0` 说明监听器内部抛错（例如实体访问器仍是抛异常的生成壳），会在插件管理器里被计为异常。

### 6.5 `health` 与 `dispatched` 不自洽（断言 2/3 交叉）

- 现象：`dispatched` 计数与血量变化对不上，例如 `[demo] damage entity=E2 ... health=10` 存在，
  但 `dispatched` 仍为 3（少一条伤害事件），或 `health` 变了而没有任何 damage 行。
- 根因优先查：**扣血发生在事件外**。
  即血量修改没有经过 `DamageEvent` 派发路径（`dispatched` 不增加），或先扣血后补发事件。
  正确顺序：合成/派发 `DamageEvent`（计入 `dispatched`）→ 插件处理（可能 `cancelled=1`）→
  未取消才扣血 → 血量归零触发 `DeathEvent`（`dead` / `dispatched` 同步增加）。

### 6.6 断言 5 基线漂移

- 现象：既有八行任一不再匹配。
- 根因：P6c 改动触及事件环计数（`[events]`）、世界提交、或 HIGH 取消路径。
  先确认 `[events] consumed/dropped` 未被实体事件改写（实体事件不应混入 block 环），
  再确认 `[hold] ns_per_op<=50`（若超标，说明新增实体访问走了反射/代理而非缓存读）。

### 6.7 断言 7 回归失败

- 现象：六道既有门禁之一不再 `RESULT: PASS`。
- 根因：P6c 改动破坏了 g1/g3a/p5a/p5b/p6a/p6b 的既有判据。
  按失败子门禁的 `MISS n.` 行定位；子门禁以 `-SkipBuild -NoRegress` 运行，输出已由其自身打印尾部 40 行。