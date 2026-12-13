# P3-06 · 缺口审计与「不回归」门禁（gap-audit）

> 定位：**静态**缺口审计 + 基线对比门禁。只读扫描 `java/rt/src/**` 与 `native/src/**`，
> **不改任何产品代码、不改任何源文件**；产物只有 `build/gap-audit/` 下的报告和可提交的基线。
>
> 背景（`build/tmp/legacy-sweep/INVENTORY.md`）：24 道门禁没有任何一条管「缺口数量」——
> 本轮手写层 UOE 从 836 涨到 935 无人发现；`mcworld-truth` 又把 126 处静默假值转成诚实 UOE，
> UOE 从 1178 涨到 1228（**这是好事**，但数字涨了）。所以需要双向门禁：
> UOE 不能悄悄长回去，静默假值必须归零。

## 0. 文件

| 文件 | 作用 |
| --- | --- |
| `tools/gap-audit/gap_audit.py` | 审计核心：扫描、分类、出报告、生成基线 |
| `tools/gap-audit/baseline.json` | **可提交的基线**（数字 + 每文件 UOE + 债务标记 + history） |
| `tools/gap-audit/allowlist.json` | 允许清单：逐条复核过的「契约默认值 / 语义 no-op」，每条必须有理由 |
| `scripts/verify-gap.ps1` | 门禁：跑审计 → 对比基线 → 分层 PASS/WARN/FAIL（CI 第 25 步） |
| `build/gap-audit/gap-report.json` | 每次扫描的结构化报告（生成物，不入基线） |
| `build/gap-audit/gap-report.md` | 人读报告（生成物） |

## 1. 快速开始

```powershell
# 审计（写 build/gap-audit/gap-report.{json,md}，并打印摘要）
python tools/gap-audit/gap_audit.py scan

# 门禁（CI 用法；当前状态应该 PASS）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gap.ps1

# 只跑 CI 里的第 25 步
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/ci-local.ps1 -Only gap

# 更新基线（必须给理由；理由写进 baseline.json 的 history，可审计）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gap.ps1 -UpdateBaseline -Reason "P1-01 第二批：假值转诚实 UOE，+N 属预期"

# 冻结期硬规则：UOE 抛出点增加 → FAIL（除非 -AllowIncrease -Reason "…"）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-gap.ps1 -StrictUoe
```

依赖：Python 3（stdlib；仓库其它步骤 `gen-registry.ps1` 已依赖 Python），PowerShell 5.1。

## 2. 口径（指标定义）

扫描根：`java/rt/src`（全部 `.java`）与 `native/src`（`.c/.cc/.cpp/.cxx/.h/.hpp/...`）。

| 指标 | 定义 | 门禁角色 |
| --- | --- | --- |
| `uoe_occurrences_raw` | 文本中 `UnsupportedOperationException` 的出现次数，**含注释/文档**；与历史 grep 口径一致（935/1178/1228 都是它） | INFO（历史对照） |
| `uoe_occurrences_code` | 排除注释后的出现次数（字符串内的 JNI 类名仍计入，如 native） | INFO |
| `uoe_sites` | `throw new UnsupportedOperationException(...)` / `return new ...(...)` 的实际抛出点 | **INFO**（涨了不失败，但必须更新基线并写理由） |
| `uoe_sites_honest_strong` | 抛出点文案含「**缺** / missing / 未实现」——明确写了缺什么 | INFO |
| `uoe_sites_honest_context` | 有非空文案但没写「缺什么」（如 `Use BukkitRunnable#runTask(Plugin)`） | INFO |
| `uoe_sites_bare` | **裸 UOE**：`new UnsupportedOperationException()` / 空串 / `null`，调用方拿不到任何原因 | **WARN（涨了要补说明）** |
| `silent_fake_returns_unallowed` | 静默假值：方法体只有一条 `return null/false/0/0L/""/空集合...`，方法体无注释、声明前无紧邻文档注释，且未在 allowlist 登记 | **FAIL（硬红线，必须 0）** |
| `empty_impls_unallowed` | 空实现：方法（非构造器/初始化块）方法体为空、无注释、未在 allowlist 登记 | **WARN**（空实现必须有注释或登记） |
| `debt_markers` | 注释里的 `TODO` / `FIXME` / `XXX` / `HACK` / `未实现` / `后续优化` / `待完善` / `待实现` / `待补` | **WARN（新增项必须看见）** |
| `uoe_by_package` | 按包/子系统聚合：`org.bukkit.*` / `com.mcchajian.rt.*` / `net.minecraftforge.*` / `net.neoforged.*` / `native/src/<子系统>` | 报告维度 |
| `uoe_by_file` | 每文件 `{raw, code, sites}`——门禁用它指出「哪个文件/类涨了」 | 报告维度 |

保守性约定（宁可漏报不要误报）：

* 静默假值只认「方法体恰好是一条 `return <假值>;`」的桩；多语句方法体一律不判（里面大概率是真实分支）。
  方法体/声明前有注释的算「有说明」，不违规。
* 空实现只认方法体为空（或只有注释）的**方法**：构造器、初始化块、abstract/接口声明不计。
  声明前紧邻的 javadoc/行注释算「有注释」。
* UOE/债务标记只统计到**注释外**/注释内的各自一侧：注释里的 UOE 不计入「代码缺口」，
  UOE 文案里的「未实现」不重复计成债务标记。
* native：只纳入 UOE 数量 + 债务标记 + `.cpp/.cc/.cxx/.c` 里的「函数体为空」（排除构造器初始化列表）；
  C++ 的 `return false` 是错误路径惯例，**不做**静默假值判定（误报不可控）。
* `java/rt/src` 里由生成器产出的文件（如 `BlockRegistry.java`）同样纳入扫描——它们是真实运行代码。

## 3. 门禁分层策略（`scripts/verify-gap.ps1`）

```
FAIL（退出码 1，硬中断）
  * 未登记静默假值 > 0 —— 假值比 UOE 危险：插件会基于错值继续跑。
  * 审计失败 / 报告损坏 / 缺基线。

WARN（退出码仍为 0，但在 CI 日志里必须看见）
  * 裸 UOE 增加（无「缺什么」说明）           → 应补说明
  * 未登记空实现增加 / 未登记空实现 > 0       → 必须有注释或登记 allowlist
  * 新增 TODO / FIXME / 未实现 / 后续优化 / 待完善 → 债务不许悄悄长
  * UOE 增长未声明（没 -AllowIncrease / -UpdateBaseline）→ 提示固化基线
  * 基线落后（UOE 减少了）/ allowlist 过期 / allowlist 自基线后被改过

INFO（记录，不影响结论）
  * UOE 抛出点增加（+N）—— 可能是「假值 → 诚实 UOE」的好增加，或新功能边界；
    **绝不是失败**，但必须在基线里登记理由。
  * UOE 减少、债务标记消失、各分类计数……
```

为什么 UOE 增加不 FAIL：`mcworld-truth` 把 126 处静默假值转成诚实 UOE，UOE 涨了 1200+，
但这**降低了**风险。真正的红线是「静默假值」，不是「UOE 数量」。
（历史任务书里"UOE 涨 → FAIL"的硬规则已按此分层调整；数字仍被基线盯住，防悄悄回涨。）

**冻结期可选硬规则**：`verify-gap.ps1 -StrictUoe` 把 UOE 增长按任务书原始口径处理——
UOE 抛出点增加 → **FAIL**（除非同时 `-AllowIncrease -Reason "…"`）。默认关；日常 CI 用分层口径，
需要「UOE 只减不增」冻结时给 CI 加 `-StrictUoe` 即可（静默假值在两种模式下都是硬红线）。

输出示例（末行固定）：

```
GAP RESULT: PASS (FAIL=0, WARN=0, INFO=0)
GAP RESULT: FAIL (FAIL=1)
```

## 4. 数字涨了怎么办（决策树）

| 场景 | 动作 |
| --- | --- |
| 假值 → 诚实 UOE（好事） | 运行 `-UpdateBaseline -Reason "…假值转诚实 UOE，+N 属预期…"`；门禁保持 PASS，history 留痕 |
| 新增功能 → 新的诚实 UOE（中性） | 同上，理由写「新功能边界」；**UOE 文案必须写清缺什么**（否则新增裸 UOE → WARN） |
| 新增裸 UOE | 先补文案（写明缺什么/哪个子系统/哪条数据），再更新基线 |
| 新增静默假值 | **不能靠更新基线绕过**：改成真实实现，或改成诚实 UOE，或（确属契约默认值）登记 allowlist 并写理由 |
| 新增空实现 | 加注释说明为什么是 no-op，或登记 allowlist；否则 WARN |
| 新增 TODO/FIXME | 尽量当批清；确实要留，门禁会 WARN 列出，不允许悄悄长 |
| UOE 减少 | 很好；跑一次 `-UpdateBaseline -Reason "…"` 固化，否则基线数字落后（门禁 WARN 提醒） |
| 只想临时放行 UOE 增长（CI 红→绿，不改基线） | `-AllowIncrease -Reason "…"`（只抑制"未声明"WARN，**不能**放行静默假值） |

`-UpdateBaseline` 的 hard guard：只要存在**未登记静默假值**就拒绝生成基线（必须修代码/登记），
所以基线更新无法用来掩盖硬红线。

## 5. 基线 / 允许清单维护

`baseline.json` 是**可提交**的，由 `gap_audit.py baseline --reason "…"` 生成，包含：

* `metrics`：UOE 三类计数、诚实/裸分类、静默假值/空实现计数、债务标记计数；
* `uoe_by_file` / `uoe_by_package`：用于指出"哪个文件涨了"；
* `debt_markers`：以 `(file, kind, text)` 多重集合做「新增债务标记」判定（行号漂移不影响）；
* `allowlist_sha256`：allowlist 被改过时门禁 WARN（登记项必须人工复核）；
* `history`：每次更新基线的理由（**必须写人话**，这是审计线索）。

`allowlist.json` 格式：

```json
{
  "silent_fake_returns": [
    { "file": "java/rt/src/.../X.java", "method": "getParent", "value": "return null;",
      "justification": "为什么这是真实/契约默认值，而不是对已知数据的伪装" }
  ],
  "empty_impls": [
    { "files": ["java/rt/src/.../McEntity.java"],
      "signatures": ["sendMessage(java.lang.String)", "..."],
      "justification": "为什么这批空实现是语义 no-op" }
  ]
}
```

登记原则：

1. **优先修代码**；只有"返回该值在语义上确实正确（契约默认值/标准 no-op）"才登记；
2. 每条必须有**具体理由**（不能写"历史遗留"这种空话）；
3. 过期条目会 WARN——源码修好后请删除对应条目（门禁会提醒）。
4. `java/**` 是只读任务时，本清单就是"就地注释"的替代载体；等有写域时优先改成方法内注释。

## 6. CI 集成

* `scripts/ci-local.ps1` 的 **第 25 步**（`gap`），串行执行，与既有 24 步同风格；
* 只跑该步：`powershell -File scripts/ci-local.ps1 -Only gap`；
* `-SkipJava` 时仍执行（纯静态审计，不需要 JDK 运行时）；
* 退出码：0 = PASS（可有 WARN）；1 = FAIL；2 = 参数/环境错误（如缺 Python）。

## 7. 历史数字与初始基线

| 时间 | 手写层 UOE（grep 原始口径） | 事件 |
| --- | --- | --- |
| 旧文档 | 836 | `docs/项目状态-2026-12-10.md` 的过时数字 |
| legacy-sweep | **935** | 实测，55 文件；`build/tmp/legacy-sweep/STUB-BASELINE.json` |
| mcworld-truth 之后 | **1178** | 126 处静默假值转诚实 UOE（好事，但数字涨） |
| 任务书（P3-06） | **1228** | 其它并行整改后；1225（java/rt/src）+ 2（native/src）+ 1（java/demo/src catch 引用）= 1228 |
| 本工具首次基线 | **1203** | 并行 P1 UOE 清零批次合入后实测（java 1201 + native 2，仍在变） |

基线口径说明：**扫描根严格按任务书 = `java/rt/src` + `native/src`**，`java/demo/src` 的 1 处
`catch (UnsupportedOperationException ...)` 不在扫描根内，故不计入。基线取**实测值、不预留 +1 松弛**：
有人 +1 个 UOE，门禁就会在 INFO 里点名文件（数字涨本身不失败，但必须被看见并更新基线）。
初始基线（`history[0].reason`）记录了当时的快照时间与并发现场，避免把"某次 parallel 快照"当成最终口径。

## 8. 已知边界

* 静态扫描不做完整 Java/C++ 语法树解析，方法/空实现识别是**保守的启发式**；漏报优先于误报。
* 不做「注释质量」判断：`// no-op` 也能让静默假值变成"有注释"。这是 ADR-6 明确允许的
  "有注释即可"口径；评审时看注释内容即可。
* UOE 的强/弱分类基于文案关键词（缺/missing/未实现），不保证 100% 语义准确，用于洞察与裸 UOE 红线。
* 生成器（`tools/codegen/gen-api` 等）产出的壳不在扫描根内（`java/rt/src` 之外的生成物不计）；
  若将来把生成壳放进扫描根，需要先重新评估误报面。
* 本工具不检查"UOE 文案是否真的对"（例如写"缺 X"但 X 其实有），那是 code review 的职责。
