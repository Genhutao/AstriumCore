# G3a 自动验收规格（P2 骨架门禁：世界布局 v1）

> 依据：`docs/contracts/world-layout-v1.md` §4
> 验收脚本：`scripts/verify-g3a.ps1`
> 产物：`build/native/msvc-x64-debug/mcchajian_host.exe`

## 1. 运行方式

```powershell
# 完整流程（ensure-bom -> build-java-rt -> build-native -> 运行宿主 -> 8 条断言）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g3a.ps1

# 只验证已有产物，不重新构建
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g3a.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g3a.ps1 `
    -Ticks 40 -TimeoutSec 60 -MaxTotalSec 60
```

退出码：**0 = PASS**，**1 = FAIL**（任一断言/门禁失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完本脚本后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **JAVA_HOME / jvm.dll**：宿主与桥在**加载期**需要 `jvm.dll`（位于 `<JDK>\bin\server`，默认不在 PATH 上，
  否则报 `0xC0000135 STATUS_DLL_NOT_FOUND`）。脚本优先用现成 `JAVA_HOME`，否则 dot-source `scripts/env.ps1`
  取得 JDK，并把 `<JDK>\bin\server`、`<JDK>\bin` 前置到 PATH。
- **子进程工作目录 = 仓库根**：宿主默认 classpath 为相对路径
  `java/rt/build/classes;java/demo/build/classes`，脚本以仓库根为 exe 的 CWD，避免 `ClassNotFoundException`。
- **构建可选步骤**：`bash scripts/ensure-bom.sh` 容错；`build-java-rt.ps1` / `build-native.ps1` 失败会记录诊断，
  但不阻断后续运行尝试（产物缺失时最终判 FAIL）。

## 2. 判据表

脚本先执行构建，再运行 `mcchajian_host.exe 40 --fast`（超时 60s），对 **stdout+stderr 合并文本**
逐条做正则断言（大小写敏感）。第 4 条带数值阈值，第 8 条为复合门禁（标记 + 退出码 + 总耗时）。

| # | 名称 | 正则 / 条件 | 含义（§4） |
| --- | --- | --- | --- |
| 1 | host-world-header | `\[host\] world abi=1 size=64` | 世界块存在，宿主读到 abi=1、64³ 维度 |
| 2 | world-magic        | `\[world\] magic=ok abi=1 size=64` | 世界头 magic（"MCWLD_01"）/abi/维度正确 |
| 3 | scan-all           | `scan total=262144 diffs=0` | A 类读正确：64³ 全量扫描与生成模式 0 差异 |
| 4 | bench-throughput   | `bench ops=1000000 ns_per_op=<x>` 且 **x ≤ 50** | A 类够快：1,000,000 次读 ≥ 20 M ops/s、0 次 JNI |
| 5 | overlay-readback   | `overlay writes=10000 readback=10000 ok=1` | B 类写 + 读己之写：10000 条写入全部同 tick 读回 |
| 6 | backpressure       | `backpressure reject=(true\|-1)` | 覆盖层写满返回 -1（不覆盖已有记录） |
| 7 | oob-safety         | `oob read=0 write=false` | 越界读返回 0、越界写被拒、进程不崩 |
| 8 | tickcommit-gate    | `tickcommit .*raw=12345 .*ok=1` **且** 出现 `WORLD-PROBE-OK`、`G1-OK`；退出码 0；**总耗时（含构建）< 60s** | tick 边界提交生效（tick0 写 → tick1 提交 → tick2 直读 blocks 得 12345） |

> 全部 8 条命中 → 打印 `RESULT: PASS (8/8, X.Xs)`，exit 0；
> 否则打印 `RESULT: FAIL (m/8, X.Xs)`、未命中项明细（含第 4 条实测 ns/op、第 8 条子条件命中情况）、
> 构建日志尾部 20 行、宿主输出尾部 40 行，exit 1。

### 断言 8 的门禁拆分（便于排障）

| 子条件 | 含义 |
| --- | --- |
| `tickcommit .*raw=12345 .*ok=1` | 下一 tick 后 blocks 直读值与覆盖层写入一致 |
| `WORLD-PROBE-OK` | Java 世界探针整体自检通过（任一子项不合格则不打印） |
| `G1-OK` | 宿主收尾成功（events/commands 计数符合） |
| exit code = 0 | 进程正常退出 |
| 总耗时 < 60s | `-MaxTotalSec`，口径为脚本启动到宿主结束（**含构建**） |

### 输出样例（PASS）

```
[G3a] 1/8 host-world-header    PASS
[G3a] 2/8 world-magic          PASS
[G3a] 3/8 scan-all             PASS
[G3a] 4/8 bench-throughput     PASS
[G3a] 5/8 overlay-readback     PASS
[G3a] 6/8 backpressure         PASS
[G3a] 7/8 oob-safety           PASS
[G3a] 8/8 tickcommit-gate      PASS
[G3a] RESULT: PASS (8/8, 3.4s)
```

## 3. 失败排查手册

先看脚本末尾的“未命中项明细（MISS）”“构建日志尾部 20 行”“宿主输出尾部 40 行”，按“症状 → 定位 → 修复”排查。

### 3.1 `world_offset=0` —— C++ 世界块未建

- **症状**：断言 1 `[host] world abi=1 size=64` 缺失；宿主只打印 `[host] bridge abi=1 ...`，没有 world 行；
  或 Java 侧 `WorldView.dim()` 为 0、`magic` 行异常。
- **定位**：世界块挂在桥区内部，`world_base = bridge_base + *(uint64*)(bridge_base + 96)`（`reserved[0]`）。
  `world_offset=0` 表示**没有世界块**：C++ 侧 `mc_bridge_create` 未创建世界块，或未回填 `reserved[0]`。
- **修复**：检查 `native/src/bridge/world.cpp` 的世界块初始化路径是否被执行、是否把 `world_offset` 写回
  `mc_bridge_header.reserved[0]`；确认桥区总大小包含世界块（约 1.18 MB，`bytes=1179904`）。

### 3.2 `magic=0x... expected ...` —— 布局版本不符

- **症状**：断言 2 `[world] magic=ok ...` 缺失；Java/C++ 报 `magic=0x... expected 0x4D43574C445F3031`。
- **定位**：世界头偏移 0 的 `magic` 必须为 `0x4D43574C445F3031`（"MCWLD_01"），偏移 8 的 `abi` 必须为 1。
  不符说明 C++ 与 Java 对世界布局/版本号的假设不一致（结构体字段顺序、对齐、或 abi 常量化错误）。
- **修复**：以 `docs/contracts/world-layout-v1.md` §2 为唯一权威，核对 `world.h` 的 `#pragma pack`/`offsetof`
  与 `WorldView` 读取偏移；确认 magic 常量与 `abi=1` 一致。

### 3.3 无任何 `[world]` 行 —— 可能被 `-Dmcchajian.probe=0` 关掉

- **症状**：断言 2/3/5-7 全缺，甚至无 `WORLD-PROBE-OK`；但进程正常退出、`G1-OK` 仍在。
- **定位**：世界探针由 `WorldProbe.runOnce()` 在插件加载后执行，系统属性 `-Dmcchajian.probe=0` 会**关闭**探针；
  也可能探针类未加载（`ClassNotFoundException`）或未在 `Bootstrap.start` 调用。
- **修复**：确认宿主 JVM 启动参数未设置 `-Dmcchajian.probe=0`（本验收要求开启，缺省即开启）；确认
  `java/demo/.../Bootstrap` 已调用 `WorldProbe.runOnce()`，且 classpath 含 demo 编译产物。

### 3.4 `ns_per_op` 超阈值 —— UnsafeAccess 退化成反射 / JIT 未预热

- **症状**：断言 4 `bench ops=1000000 ns_per_op=<x>` 命中但 x > 50（达不到 ≥ 20 M ops/s）。
- **定位**：A 类读必须走 `sun.misc.Unsafe` 直读桥内存（0 次 JNI）。若 `Unsafe` 获取失败退回反射/JNI，
  单次读会到数百 ns；`--fast` 若无预热，前若干次读被 JIT 解释执行也会拉高均值。
- **修复**：确认 `WorldView` 通过 `Unsafe.getInt(base + addr)` 直读；检查 `theUnsafe` 是否成功；探针已含 100k
  预热循环，若仍偏高多为 JIT/环境抖动——重跑一次；阈值 `50 ns/op` 见契约 §4（≥ 20 M ops/s）。

### 3.5 `backpressure` 阈值变化 —— `overlay_cap` 被改

- **症状**：断言 6 `backpressure reject=(true|-1)` 缺失；实际输出 `reject=-1` 之外的值（例如一直写不拒绝）。
- **定位**：背压来自 §2.2 写入协议：`seq - overlay_committed >= overlay_cap` 时返回 -1。`overlay_cap` 契约固定
  **4096**（2 的幂）。若 `overlay_cap` 被改大（> 1,000,000），探针 1,000,000 次循环内写不满、永不拒绝。
- **修复**：核对世界头偏移 40 的 `overlay_cap` 是否为 4096、`overlay_off` 是否为 `128 + 64³×4`；恢复契约值。

### 3.6 `scan diffs != 0` / `overlay ok=0` / `oob` 不符

- **症状**：断言 3/5/7 之一缺失。
- **定位**：`scan` 差异 → 方块索引 `index = x | (z<<6) | (y<<12)` 或初始生成模式不一致；`overlay ok=0` →
  读己之写（未提交区间倒序查最新）或 `probeCommit` 滚动提交逻辑错；`oob` 不符 → 越界判空缺失（可能写越界内存）。
- **修复**：对照 §2.1 索引公式与 §2.3 读己之写语义逐项核对。

### 3.7 tick 提交不生效（断言 8 的 tickcommit 子条件缺失）

- **症状**：`tickcommit ... ok=0` 或该行缺失；`raw` 不是 12345。
- **定位**：提交挂在 `mc_bridge_begin_tick`：tick 开始时把 `[committed, pushed)` 应用到 blocks。若提交时机错了
  （如 tick 末），`tick2` 直读 `rawState(5,5,5)` 可能读到旧值 0。
- **修复**：确认 C++ 在每个 tick 开始时 `load_acquire(overlay_pushed)` 并应用覆盖层，再 `store_release` 更新
  `overlay_committed`；确认 Java 侧 tick0 写、tick2 读的时序未被改动。

### 3.8 进程无输出 / 构建失败 / 产物缺失

- **症状**：所有断言缺失、tail 为空；`build-native exit=1`；`missing artifact: build\native\...\mcchajian_host.exe`。
- **定位**：先 `-SkipBuild` 单独跑 exe 看是否立即崩溃；缺 DLL（`mcchajian_bridge.dll`、`jvm.dll`）、
  `JAVA_HOME` 未设、参数 `--fast` 不被识别提前 `usage` 退出、或 CMake/Ninja 环境未注入。
- **修复**：`powershell -NoProfile -File scripts/check-cpp-env.ps1` 自检；单独
  `powershell -NoProfile -File scripts/build-native.ps1` 直到 exit 0；确认 `build/native/msvc-x64-debug`
  下 exe 与 dll 同时存在。

## 4. 已知限制

- 断言基于 **stdout+stderr 合并文本** 的正则检索；不支持跨行拆分匹配。
- `ns_per_op` 为单机单次实测，受 JIT/调度/负载抖动影响；阈值 50 ns/op 严格按契约 §4（≥ 20 M ops/s）。
- 断言 8 的“总耗时 < 60s”口径为**脚本启动到宿主结束（含构建）**（`-MaxTotalSec`）；冷启动做全量 native 构建
  在较慢机器上可能逼近上限，必要时调大 `-MaxTotalSec`（但这会偏离门禁本意，仅用于本地排障）。
- 固定期望值（`size=64`、`total=262144`、`writes=10000`、`raw=12345`、`overlay_cap=4096` 等）来自
  `world-layout-v1` 冻结契约；若契约版本升级（bits/尺寸/容量变化），需同步修改 `$checks` 与 `WorldProbe`。
- 脚本只做端到端行为门禁，不做字节级内存布局反查；布局正确性由 1/2 条（宿主 world 行 + magic）间接覆盖。
- 构建/宿主输出尾部截断为固定行数（20/40 行），完整日志请直接查看构建目录或单独运行 exe。

## 5. 实测证据（2026-12-09，实现已就绪）

`powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-g3a.ps1` 实际运行结果（节选，详见交付输出）：

```
[G3a] build: build-java-rt exit=0
[G3a] build: build-native exit=0
[G3a] 1/8 host-world-header    PASS
[G3a] 2/8 world-magic          PASS
[G3a] 3/8 scan-all             PASS
[G3a] 4/8 bench-throughput     PASS
[G3a] 5/8 overlay-readback     PASS
[G3a] 6/8 backpressure         PASS
[G3a] 7/8 oob-safety           PASS
[G3a] 8/8 tickcommit-gate      PASS
[G3a] RESULT: PASS (8/8, ...)
```

宿主原始关键行：

```
[host] world abi=1 size=64 base=0x...
[world] magic=ok abi=1 size=64
[world] scan total=262144 diffs=0
[world] bench ops=1000000 ns_per_op=3.09
[world] overlay writes=10000 readback=10000 ok=1
[world] backpressure reject=true
[world] oob read=0 write=false
WORLD-PROBE-OK
[world] tickcommit x=5 y=5 z=5 raw=12345 expect=12345 ok=1
G1-OK
```
