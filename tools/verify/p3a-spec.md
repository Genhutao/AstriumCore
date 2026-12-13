# P3a 自动验收规格（注册表 + Anvil 世界解析）

> 依据：`docs/contracts/registry-v1.md`、`docs/contracts/anvil-v1.md`
> 验收脚本：`scripts/verify-p3a.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`

## 1. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native -> build-java-rt -> 宿主 --reg-selftest/--anvil
#           -> 确定性双跑 -> gen-registry -Verify -> g1/g3a 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3a.ps1

# 只验证已有产物，不重新构建（断言 1/6 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3a.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3a.ps1 `
    -TimeoutSec 300 -MaxTotalSec 180
```

- `-SkipBuild`：跳过 `build-native.ps1` / `build-java-rt.ps1`；此时断言 1 以
  `build/native/msvc-x64-debug/mcchajian_host.exe` 是否存在为准，断言 6 以
  `java/rt/build/classes` 是否存在为准。
- `-TimeoutSec`（默认 300）：单次宿主进程（`--reg-selftest` / `--anvil`）超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 180）：脚本整体墙钟预算（含构建）。超过则即使 7 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ...`。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完脚本执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`--anvil` 使用相对存档路径 `_testserver\world\region\r.0.0.mca`。
- `--reg-selftest` 与 `--anvil` 为纯原生路径，**不加载 JVM**，因此无需 `JAVA_HOME`/`jvm.dll`；
  回归步骤 `verify-g1/g3a` 会自行处理 JVM 环境。
- 回归步骤以 `-SkipBuild` 调用 `verify-g1.ps1` / `verify-g3a.ps1`，因为构建已由断言 1/6 完成。

## 2. 判据表

脚本按下列顺序执行并按 **1 → 7** 打印断言结果。第 2/3 条为字符串/数值断言，
第 4 条为两次运行的一致性比对，第 5 条为生成器确定性，第 7 条为既有门禁回归。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build-native       | `scripts/build-native.ps1` exit = 0（`-SkipBuild` 时 `mcchajian_host.exe` 存在） | C++ 宿主（含注册表生成物）可编译 |
| 2 | reg-selftest       | 输出含 `[reg] SELFTEST PASS`、`blocks=1166/1166`、`states=29671/29671`、`errors=0`，且 exit = 0 | 注册表自检：全部方块/状态解析成功、0 错误 |
| 3 | anvil-parse        | 输出含 `ANVIL-OK`；解析 `read=N` 且 **N > 0**；`unresolved=0`；`max_state=M` 且 **M < 29671**；`bedrock_ok=1`；exit = 0 | 真实存档解析：区块被读取、无未解析方块、状态 id 合法、基岩层正确 |
| 4 | determinism        | `--reg-selftest` 连续两次输出**逐字节一致**；`--anvil` 两次的 `[anvil] ...` 行**完全一致** | 解析/生成结果可复现 |
| 5 | regen-determinism  | `scripts/gen-registry.ps1 -Verify` exit = 0，且输出含 **≥ 2 处** `diff=0`（cpp 与 java 各一） | 注册表生成器确定性（两次生成 SHA-256 相同） |
| 6 | build-java-rt      | `scripts/build-java-rt.ps1` exit = 0（`-SkipBuild` 时 `java/rt/build/classes` 存在） | Java 镜像 `BlockRegistry.java` 可编译 |
| 7 | regression         | `verify-g1.ps1` 输出含 `RESULT: PASS (9/9`；`verify-g3a.ps1` 含 `RESULT: PASS (8/8` | 未回归既有 G1 / G3a 门禁 |

> 7 条全部命中 **且** 总耗时 < `-MaxTotalSec` → 打印 `RESULT: PASS (7/7, X.Xs)`，exit 0；
> 否则打印 `RESULT: FAIL (m/7, X.Xs)`，并附：
> - 未命中断言明细（`MISS  n. name  (detail)`），detail 内含各子条件的命中情况；
> - 失败断言相关命令输出的**尾部 40 行**（如 `build-native`、`reg-selftest#1`、
>   `anvil#1/#2`、`gen-registry`、`verify-g1/g3a`），便于直接定位。

### 实测参考输出（PASS）

宿主 `--reg-selftest`：
```
[reg] SELFTEST PASS
blocks=1166/1166 states=29671/29671 blocks_checked=1166 states_checked=29671 range_total=29671 stone=954 air=19 errors=0
```

宿主 `--anvil _testserver\world\region\r.0.0.mca`：
```
[anvil] chunks=144 read=144 sections=3456 blocks=14155776 unresolved=0 max_state=85 bedrock_ok=1
ANVIL-OK
```

`gen-registry.ps1 -Verify`（关键行）：
```
[gen-registry] diff=0 block_registry.gen.cpp sha256=B8CE316B...5616
[gen-registry] diff=0 BlockRegistry.java      sha256=2B55D588...3977
[gen-registry] ok
```

验收脚本输出样例：
```
[P3a] 1/7 build-native       PASS
[P3a] 2/7 reg-selftest       PASS
[P3a] 3/7 anvil-parse        PASS
[P3a] 4/7 determinism        PASS
[P3a] 5/7 regen-determinism  PASS
[P3a] 6/7 build-java-rt      PASS
[P3a] 7/7 regression         PASS
[P3a] RESULT: PASS (7/7, 6.6s)
```

## 3. 失败排查手册

先看脚本末尾的 `MISS` 明细与“失败断言相关命令输出尾部 40 行”，按“症状 → 定位 → 修复”排查。

### 3.1 断言 2 `reg-selftest` FAIL —— 注册表生成物与 api.h 不一致

- **症状**：`blocks=.../1166` 或 `states=.../29671` 分子不足、`errors=` 非 0，或缺 `[reg] SELFTEST PASS`。
- **定位**：`native/gen/block_registry.gen.cpp`（C++ 表）与 `java/rt/.../BlockRegistry.java`（Java 镜像）
  由同一 `reference/mcdata/blocks.json` 经 `tools/regigen/gen_registry.py` 生成；若生成物与
  `native/src/.../api.h`/契约 `registry-v1.md` 定义的数量/状态映射不一致（例如某方块漏项、
  state id 段错误），自检即报错。
- **修复**：重跑 `powershell -File scripts/gen-registry.ps1` 重新生成两产物；
  核对 `api.h` 中 `block_count`/`state_count` 常量与生成物表头计数一致；确认 `blocks.json` 未被截断/改动。

### 3.2 断言 3 `unresolved>0` —— 名字前缀处理或注册表缺项

- **症状**：`[anvil] ... unresolved=<n>` 中 n > 0。
- **定位**：存档中出现的方块名在注册表查不到。常见原因：
  - 名字前缀未规范化（`minecraft:` 前缀缺失/多余、`namespace:path` 拆分错误）；
  - `blocks.json` 缺项或该版本方块尚未纳入注册表（如新增方块）。
- **修复**：检查 `gen_registry.py` 的命名/前缀归一化逻辑与宿主查表时的前缀处理是否一致；
  补齐 `blocks.json` 缺项后重新生成注册表；确认 `unresolved` 涉及的方块名。

### 3.3 断言 3 `bedrock_ok=0` —— 位宽 / perLong / Y 序 / 坐标序错误

- **症状**：`bedrock_ok=0`（或缺少 `bedrock_ok=1`）。
- **定位**：Anvil 区块 `sections[].block_states` 用 **packed long** 存储：位宽 `bits = max(4, ceil(log2(state_count)))`，
  每 64-bit long 打包多个索引（`perLong = 64 / bits`），且 packed 数组**跨 long 边界不拆分**。
  基岩层（y=0 且为基岩）读错说明：
  - `bits` 计算错误（位宽不足/过大）；
  - `perLong` 或索引跨 long 的解包偏移错误；
  - **Y 序**错误（`sections` 数组顺序或 `y` 索引反了）；
  - **坐标序**错误（X/Z 与索引映射次序错，`i = (y*16 + z)*16 + x` 之类）。
- **修复**：以 `docs/contracts/anvil-v1.md` 的 packed 布局为唯一权威，核对解包公式与
  `section.y` 排序；用已知基岩层存档验证 y=0 的读回值。

### 3.4 断言 4 两次输出不一致 —— 生成器非确定性或未排序

- **症状**：`selftest byte-identical=False` 或 `anvil-line-identical=False`。
- **定位**：
  - 生成器输出顺序不稳定（未按 `name` 排序，或依赖 `dict`/`set` 遍历顺序、时间戳、随机盐）；
  - 宿主统计输出中混入非确定字段（耗时、地址、指针值），导致两次逐字节不同。
- **修复**：确保 `gen_registry.py` 按 `name` 稳定排序输出、头注释不含时间戳（或使用固定内容哈希）；
  宿主统计行只输出确定性计数字段；必要时重跑确认是否偶发抖动。

### 3.5 断言 5 `regen-determinism` FAIL —— 生成不一致或 `-Verify` 失败

- **症状**：`diff=0` 命中不足 2 次，或 `gen-registry.ps1 -Verify` 非 0 退出。
- **定位**：`-Verify` 会生成主产物后，再生成一份到临时目录并用 SHA-256 比对 cpp 与 java。
  若报 `确定性校验失败`，说明两次生成字节不同（即 3.4 的非确定性问题）；若脚本抛
  `缺少输入`/`生成器失败`，多为 `python` 不可用或 `blocks.json` 缺失。
- **修复**：确认 `python` 在 PATH、`reference/mcdata/blocks.json` 存在；
  排查生成器排序/时间戳等非确定源（见 3.4）。

### 3.6 断言 6 `build-java-rt` FAIL —— 生成物与 build-java-rt 目录不一致

- **症状**：`javac` 编译 `java/rt` 失败，常见 `cannot find symbol` / 类缺失。
- **定位**：`build-java-rt.ps1` 把 `java/rt/src` 全量编译到 `java/rt/build/classes`。
  若 `BlockRegistry.java` 生成到与 `build-java-rt` 期望不一致的目录（例如 `gen-registry.ps1`
  的 `-OutJava` 与 `java/rt/src/com/mcchajian/rt/` 不匹配），或生成物引用了未生成的辅助类，则编译失败。
- **修复**：核对 `gen-registry.ps1` 的 `$OutJava`、`build-java-rt.ps1` 的 `$rtSrc`/`$rtOut`
  路径一致；确认 `java/rt` 源文件齐全、`--release 21` 与 JDK21 一致。

### 3.7 通用：产物缺失 / 宿主无法运行

- **症状**：`missing artifact: build\native\msvc-x64-debug\mcchajian_host.exe`，或宿主输出为空。
- **定位**：`-SkipBuild` 下未先构建；或构建失败导致 exe/dll 缺失（`mcchajian_bridge.dll` 与宿主同目录）。
- **修复**：去掉 `-SkipBuild` 先完整构建；查看 `build-native` 输出尾部 40 行；
  确认 MSVC/Ninja 环境（`scripts/env-cpp.ps1`）可用。
