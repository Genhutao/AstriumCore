# P3b 自动验收规格（区块池 + 属性状态）

> 依据：`docs/contracts/registry-v1.md`、`docs/contracts/anvil-v1.md`
> 验收脚本：`scripts/verify-p3b.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`

## 1. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native -> 宿主 state-selftest/load-world/world-hash
#           -> 确定性双跑 -> 空 region 基线 -> g1/g3a/p3a 回归 -> gen-registry -Verify）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3b.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3b.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3b.ps1 `
    -TimeoutSec 300 -MaxTotalSec 240
```

- `-SkipBuild`：跳过 `build-native.ps1`；此时断言 1 以 `build/native/msvc-x64-debug/mcchajian_host.exe`
  是否存在为准。
- `-TimeoutSec`（默认 300）：单次宿主进程（`--state-selftest` / `--load-world` / `--world-hash`）
  超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 240）：脚本整体墙钟预算（含构建与回归）。超过则即使 8 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ...`。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完脚本执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`--load-world` 使用相对路径 `_testserver\world\region`。
- `--state-selftest` / `--load-world` / `--world-hash` 为纯原生路径，**不加载 JVM**；
  回归步骤 `verify-g1/g3a/p3a` 会自行处理 JVM 环境。
- 回归步骤以 `-SkipBuild` 调用 `verify-g1.ps1` / `verify-g3a.ps1` / `verify-p3a.ps1`，
  因为构建已由断言 1 完成。
- 断言 6 会在 `build/tmp/empty-region` 临时创建（必要时清空）空目录作为空 region 基线，
  仅影响 `build/**` 构建产物区，不触碰源码与存档。

## 2. 判据表

脚本按下列顺序执行并按 **1 → 8** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build-native       | `scripts/build-native.ps1` exit = 0（`-SkipBuild` 时 `mcchajian_host.exe` 存在） | C++ 宿主（含区块池 / 属性状态）可编译 |
| 2 | state-selftest     | 输出含 `[regstate] SELFTEST PASS`、`covered=29671`、`holes=0`、`dup=0`、`range_ok=1166/1166`、`default_ok=1166/1166`，且 exit = 0 | 属性状态自检：全部方块状态覆盖、无空洞/重复、范围与默认组合全通过 |
| 3 | load-world         | `--load-world _testserver\world\region` 解析 `chunks=N` 且 **N >= 9**、`blocks=262144`、`fallbacks=0`，exit = 0 | 真实存档装载：区块池装入 ≥9 区块、每区块 262144 方块、0 回退 |
| 4 | world-hash         | `--load-world ... --world-hash` 输出匹配 `\[hash\] fnv=0x[0-9A-Fa-f]{16}`，exit = 0 | 世界内容哈希可计算，格式为 64-bit FNV 十六进制 |
| 5 | determinism        | `--state-selftest` 连续两次输出**逐字节一致**；`--world-hash` 两次 `fnv` 值**完全一致** | 装载 / 状态解析可复现（无未清零内存、无顺序抖动） |
| 6 | empty-region       | 在 `build/tmp/empty-region` 建空目录后 `--load-world` 得 `chunks=0`、`blocks=262144`，exit = 0、不崩 | 空 region 基线：0 区块仍不崩溃、方块总量恒定 |
| 7 | regression         | `verify-g1.ps1` 含 `RESULT: PASS (9/9`；`verify-g3a.ps1` 含 `PASS (8/8`；`verify-p3a.ps1` 含 `PASS (7/7` | 未回归既有 G1 / G3a / P3a 门禁 |
| 8 | regen-determinism  | `scripts/gen-registry.ps1 -Verify` exit = 0，输出含 **≥ 2 处** `diff=0`（cpp 与 java 各一） | 注册表生成器确定性（两次生成 SHA-256 相同） |

> 8 条全部命中 **且** 总耗时 < `-MaxTotalSec` → 打印 `RESULT: PASS (8/8, X.Xs)`，exit 0；
> 否则打印 `RESULT: FAIL (m/8, X.Xs)`，并附：
> - 未命中断言明细（`MISS  n. name  (detail)`），detail 内含各子条件的命中情况；
> - 失败断言相关命令输出的**尾部 40 行**（如 `build-native`、`state-selftest#1/#2`、
>   `load-world#1`、`world-hash#1/#2`、`empty-region`、`verify-g1/g3a/p3a`、`gen-registry`），
>   便于直接定位。

### 实测参考输出（PASS）

宿主 `--state-selftest`：
```
[regstate] SELFTEST PASS
blocks=1166/1166 states=29671/29671 covered=29671 holes=0 dup=0 range_ok=1166/1166 default_ok=1166/1166 spot=3/3 errors=0
```

宿主 `--load-world _testserver\world\region`：
```
[wload] chunks=16 blocks=262144 fallbacks=0
```

宿主 `--load-world _testserver\world\region --world-hash`：
```
[wload] chunks=16 blocks=262144 fallbacks=0
[hash] fnv=0xC32E7F27E4FB2325
```

宿主 `--load-world build\tmp\empty-region`（空目录基线）：
```
[wload] chunks=0 blocks=262144 fallbacks=0
```

`gen-registry.ps1 -Verify`（关键行）：
```
[gen-registry] diff=0 block_registry.gen.cpp sha256=2A2559F7...2966
[gen-registry] diff=0 BlockRegistry.java      sha256=2B55D588...3977
[gen-registry] ok
```

验收脚本输出样例：
```
[P3b] 1/8 build-native       PASS
[P3b] 2/8 state-selftest     PASS
[P3b] 3/8 load-world         PASS
[P3b] 4/8 world-hash         PASS
[P3b] 5/8 determinism        PASS
[P3b] 6/8 empty-region       PASS
[P3b] 7/8 regression         PASS
[P3b] 8/8 regen-determinism  PASS

[P3b] RESULT: PASS (8/8, 8.8s)
```

## 3. 失败排查手册

先看脚本末尾的 `MISS` 明细与“失败断言相关命令输出尾部 40 行”，按“症状 → 定位 → 修复”排查。

### 3.1 断言 2 `state-selftest`：`holes` / `dup` 非 0 —— 属性位权或声明顺序错

- **症状**：`holes=<n>` 或 `dup=<n>` 中 n > 0，或 `blocks=`/`states=` 分子不足、缺 `SELFTEST PASS`。
- **定位**：`holes` 表示按 `state_id` 顺序扫描时出现未覆盖的 id（状态表有洞穴）；
  `dup` 表示同一 `state_id` 被多个方块状态重复占用。二者都指向**属性位权（每个属性占多少 bit）
  或状态的声明顺序**与生成表不一致。
- **修复**：核对 `docs/contracts/registry-v1.md` 中属性枚举顺序与位宽；确认
  `tools/regigen/gen_registry.py` 按同一顺序展开状态并分配连续 `state_id`；
  重跑 `scripts/gen-registry.ps1` 后重新 `build-native.ps1`。

### 3.2 断言 2 `state-selftest`：`default_ok < 1166` —— 默认组合解码错

- **症状**：`default_ok=1165/1166` 之类，分子小于方块数。
- **定位**：每个方块的“默认属性组合”（缺省值）应解码回其默认状态 id。`default_ok` 少于方块数，
  说明默认值解码路径错误：常见为默认值索引计算用了错误的位权 / 偏移，或默认属性顺序与声明顺序不一致。
- **修复**：核对默认状态 id 的计算（`sum(default[i] << bitOffset[i])`）与属性声明顺序、
  `bits` 位宽一致；核对生成表中每个方块 `default_state` 字段。

### 3.3 断言 3 `load-world`：`fallbacks > 0` —— 属性名/值未命中（bool 值序、前缀）

- **症状**：`[wload] ... fallbacks=<n>` 中 n > 0。
- **定位**：`fallbacks` 表示存档中的方块状态（名字 + 属性集合）在注册表里查不到而走了回退。
  常见原因：
  - **bool 属性值序**错误（`true`/`false` 与位值 1/0 的映射反了）；
  - **名字前缀**未规范化（`minecraft:` 前缀缺失/多余）；
  - 属性名大小写或下划线形式不一致。
- **修复**：核对 `anvil-v1.md` 的方块状态字符串解析与属性值归一化逻辑；确认 bool 属性
  `true→1 / false→0`；确认 `minecraft:` 前缀处理与生成表键名一致。

### 3.4 断言 5 两次哈希不一致 —— 装载非确定性（未清零 / memset 顺序）

- **症状**：`hash-identical=False`（两次 `fnv` 值不同）或 `selftest byte-identical=False`。
- **定位**：世界哈希覆盖整个区块池内存。两次不一致通常来自**区块池未清零**（未 `memset` 或清零顺序
  与写入交错，读取到上一轮残留）或遍历顺序不稳定（依赖未排序的 map/set）。
- **修复**：在装载前对区块池缓冲区统一 `memset(0)`；确认区块写入顺序固定（按 region 坐标排序）；
  确认哈希遍历顺序确定（按区块索引而非指针）；必要时对比两次二进制转储定位脏字节。

### 3.5 断言 3 `load-world`：`chunks` 偏小 —— 区块池范围或 region 文件名映射错

- **症状**：`chunks` 解析到但数量小于 9（真实存档应得 16）。
- **定位**：`chunks` 偏小说明部分 region 文件未被加载或区块坐标映射错误：常见为
  **region 文件名映射**（`r.<x>.<z>.mca` 的负数/正数解析、文件名到坐标的换算）错误，
  或**区块池容量范围**（池大小/索引上限）不足以容纳全部区块，导致溢出丢弃。
- **修复**：核对 region 文件名 `r.X.Z.mca` 的解析（含负坐标 `r.-1.-1.mca`）；
  确认区块池容量 ≥ 存档区块总数（此处 16）；确认 `--load-world` 会遍历目录下全部 `.mca`。

### 3.6 断言 6 `empty-region` FAIL —— 空目录崩溃或总量异常

- **症状**：`chunks=0` 未命中、`blocks` 非 262144、或 exit 非 0 / 超时。
- **定位**：空 region 目录应加载 0 区块但方块总量仍为 262144（池按满量分配），且不得崩溃。
  失败通常是空目录路径处理未判空、池未初始化即读取、或对 0 文件循环的解引用错误。
- **修复**：确认 `--load-world` 对空目录 `readdir` 无文件时正常返回；确认区块池按容量清零分配；
  检查 `build/tmp/empty-region` 是否真为空（脚本会先清空重建）。

### 3.7 断言 7 `regression` FAIL —— 既有门禁回归

- **症状**：`g1 9/9` / `g3a 8/8` / `p3a 7/7` 任一为 False。
- **定位**：P3b 改动破坏了既有 ABI/JVM/世界解析或注册表能力。
- **修复**：单独运行对应脚本定位（`verify-g1.ps1 -SkipBuild` 等），查看其失败明细；
  修复后重跑本脚本。三脚本均以 `-SkipBuild` 调用，构建由断言 1 承担。

### 3.8 断言 8 `regen-determinism` FAIL —— 生成不一致或 `-Verify` 失败

- **症状**：`diff=0` 命中不足 2 次，或 `gen-registry.ps1 -Verify` 非 0 退出。
- **定位**：`-Verify` 生成主产物后再生成一份到临时目录并用 SHA-256 比对 cpp 与 java。
  报 `确定性校验失败` 说明两次生成字节不同（排序/时间戳/随机盐等非确定源）；
  抛 `缺少输入`/`生成器失败` 多为 `python` 不可用或 `blocks.json` 缺失。
- **修复**：确认 `python` 在 PATH、`reference/mcdata/blocks.json` 存在；确保生成器按 `name`
  稳定排序、头注释不含时间戳。

### 3.9 通用：产物缺失 / 宿主无法运行

- **症状**：`missing artifact: build\native\msvc-x64-debug\mcchajian_host.exe`，或宿主输出为空。
- **定位**：`-SkipBuild` 下未先构建；或构建失败导致 exe/dll 缺失（`mcchajian_bridge.dll` 与宿主同目录）。
- **修复**：去掉 `-SkipBuild` 先完整构建；查看 `build-native` 输出尾部 40 行；
  确认 MSVC/Ninja 环境（`scripts/env-cpp.ps1`）可用。
