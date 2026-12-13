# P3c 自动验收规格（差分哈希门禁：C++ vs Paper）

> 依据：`docs/contracts/blockstring-v1.md`、`plugins/WorldHashProbe/`、`fixtures/world-20261209/`
> 验收脚本：`scripts/verify-p3c.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`

## 0. 目标一句话

把「C++ 侧解码出的世界 == Paper 插件看到的世界」变成**可重复、不可被服务器改写**的门禁：
同一份**只读世界快照**上，两侧**规范化方块字符串的 FNV-1a 64 哈希必须逐位相等**。

## 1. 不可变基线（fixtures/world-20261209/）

`_testserver/world` 会被每次起服/停服**改写**（Paper 保存区块、生成结构），因此 P3b 记录的状态哈希
会随服务器运行而失效。为保证门禁可重复，世界已快照为**只读 fixture**，验收一律指向这里。

`fixtures/world-20261209/baseline.txt`：

| 键 | 值 | 产生方 | 含义 |
| --- | --- | --- | --- |
| `paper_whash`   | `0x993B81BCC9028257` | Paper `WorldHashProbe` | 插件遍历同一区域得到的规范化字符串 FNV |
| `cpp_state_hash`| `0x1194D730C7995FD2` | C++ `--world-hash`     | 区块池 `state_id` 数组的 FNV |
| `cpp_str_hash`  | `0x993B81BCC9028257` | C++ `--world-strhash`  | C++ 规范化字符串 FNV |
| `chunks`        | `16`                 | C++ `--load-world`      | 装载区块数（4×4） |
| `blocks`        | `262144`             | C++ / Paper            | 64×64×64 方块总数 |

> `cpp_str_hash == paper_whash` 是「我们的世界解码 == 插件看到的世界」的**外部实现证明**。

## 2. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native -> load-world -> world-hash -> world-strhash
#           -> 确定性双跑 + fixture 未改动校验 -> g1/g3a/p3a/p3b 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3c.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3c.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3c.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 300

# 可选：真跑一次 Paper 服务器做端到端比对（默认关闭，见 §4）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p3c.ps1 -SkipBuild -RunPaper
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1`；此时断言 1 以 `build/native/msvc-x64-debug/mcchajian_host.exe` 是否存在为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程（`--load-world` / `--world-hash` / `--world-strhash`）
  超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **300**）：脚本整体墙钟预算（含构建与回归）。超过则即使 7 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ... >= MaxTotalSec ...`。
- `-RunPaper`（默认**关闭**）：可选端到端 Paper 比对，见 §4。CI 默认不依赖服务器。

退出码：**0 = PASS**，**1 = FAIL**（任一断言或总耗时预算失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`--load-world` 使用相对路径 `fixtures\world-20261209\region`。
- `--load-world` / `--world-hash` / `--world-strhash` 为纯原生路径，不加载 JVM。
- 回归步骤以 `-SkipBuild` 调用 `verify-g1/g3a/p3a/p3b`。
- **fixture 只读**：脚本对 `fixtures/**` 只读，绝不写入。断言 6 会在运行前后各抓一次
  `region/*.mca` 的「文件名 + 字节大小」清单并比对，作为“世界未被改写”的证据。

## 3. 判据表

脚本按下列顺序执行并按 **1 → 7** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build-native    | `scripts/build-native.ps1` exit = 0（`-SkipBuild` 时 `mcchajian_host.exe` 存在） | C++ 宿主可编译 |
| 2 | load-world      | `--load-world fixtures\world-20261209\region` 输出 `chunks=16`、`blocks=262144`、`fallbacks=0`，exit = 0 | 只读 fixture 装载：4×4 区块、每区块 262144、0 回退 |
| 3 | world-state-hash| `--world-hash` 的 `[hash] fnv` == baseline `cpp_state_hash`（`0x1194D730C7995FD2`） | `state_id` 数组哈希与冻结基线一致 |
| 4 | world-str-hash  | `--world-strhash` 的 `[strhash] fnv` == baseline `cpp_str_hash`（`0x993B81BCC9028257`） | 规范化字符串哈希与冻结基线一致 |
| 5 | **diff-core**   | **`cpp_str_hash == paper_whash`（字符串比较，逐字符相等）** | **差分核心：C++ 字符串哈希 == Paper 插件哈希（外部实现证明）** |
| 6 | determinism     | `--world-strhash` 连续两次 `fnv` 完全一致；且 fixture `region/*.mca` 的「文件名+大小」清单运行前后一致 | 可复现；世界快照未被任何一侧改写 |
| 7 | regression      | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p3a` 7/7、`verify-p3b` 8/8 | 未回归既有四道门禁 |

> 7 条全部命中 **且** 总耗时 < `-MaxTotalSec` → 打印 `RESULT: PASS (7/7, X.Xs)`，exit 0；
> 否则打印 `RESULT: FAIL (m/7, X.Xs)`，并附：
> - 未命中断言明细（`MISS  n. name  (detail)`），detail 内含各子条件命中情况；
> - 失败断言相关命令输出**尾部 40 行**。

### 实测参考输出（PASS）

宿主 `--load-world fixtures\world-20261209\region`：
```
[wload] chunks=16 blocks=262144 fallbacks=0
```

宿主 `--load-world ... --world-hash --world-strhash`：
```
[wload] chunks=16 blocks=262144 fallbacks=0
[hash] fnv=0x1194D730C7995FD2
[strhash] fnv=0x993B81BCC9028257 blocks=262144
```

Paper `WorldHashProbe`（历史实测，见 `plugins/WorldHashProbe/RESULT.md`）：
```
[WorldHashProbe] [whash] blocks=262144 fnv=0x993B81BCC9028257
```

验收脚本输出样例：
```
[P3c] 1/7 build-native       PASS
[P3c] 2/7 load-world         PASS
[P3c] 3/7 world-state-hash   PASS
[P3c] 4/7 world-str-hash     PASS
[P3c] 5/7 diff-core          PASS
[P3c] 6/7 determinism        PASS
[P3c] 7/7 regression         PASS

[P3c] RESULT: PASS (7/7, 14.0s)
```

## 4. 可选 `-RunPaper`（默认关闭）

默认关闭，避免 CI 依赖服务器。开启后，脚本会：

1. 前置检查 `java`、`_testserver\paper.jar`、`_testserver\plugins\WorldHashProbe.jar`；
   任一缺失则打印 `paper-probe: skipped (...)`，**不判 FAIL**（可选步骤）。
2. **备份** `_testserver\world` 到 `_testserver\world_p3c_bak_<时间戳>`。
3. 把 `fixtures\world-20261209\region\*.mca` 复制进 `_testserver\world\region`（覆盖同名）。
4. 起服跑 `WorldHashProbe`（探针自身 `Bukkit.shutdown()` 停服），抓 `[whash] fnv`。
5. **在 `finally` 中无条件还原**：删除本次生成的 `world`，把备份移回原位——保证不破坏现有世界。
6. 断言 5 追加要求：live `[whash] fnv == paper_whash`（否则判 FAIL）。

> 限制：本模式不会挪开 `plugins/` 里的其它插件（如 `DemoPlugin`），它们会一并加载；
> 若其会改写世界，则 live 比对可能不稳定。需要完全隔离时请手动把非探针 jar 移入 `_off` 后再跑。

## 5. 失败排查手册（哈希不等时的定位顺序）

先看脚本末尾 `MISS` 明细与“失败断言相关命令输出尾部 40 行”。当断言 3/4/5 失败（哈希不等）时，
**严格按以下顺序逐层定位**——每一层都能把差异缩小一个数量级：

### 5.1 先看样例字符串差异（最快定位）

- **做法**：在 `WorldHashProbe` 的 `[whash] sample:` 与 C++ 侧同位置采样的前若干个字符串逐字符比对。
- **含义**：若首个不同字符串就是形态差异（例如 `minecraft:grass_block[snowy=false]` vs
  `minecraft:grass_block`），问题出在字符串生成，而非哈希算法本身。
- **修复**：确认两侧都先 `getBlockData().getAsString()` / 等价规范化，输出完整属性集合。

### 5.2 属性顺序（同一属性的多值展开顺序）

- **症状**：样例字符串内容相同但 `[...]` 内属性先后顺序不同。
- **含义**：`getAsString()` 的属性序列与 C++ 的属性枚举顺序不一致。
- **修复**：C++ 侧按注册表 `registry-v1` 的属性声明顺序拼串；确认与 Paper `BlockData#getAsString()`
  的属性顺序一致（通常是属性名字典序/声明序）。**键值对内部顺序错会整体改变哈希。**

### 5.3 命名空间前缀

- **症状**：`grass_block` vs `minecraft:grass_block`；或缺前缀、或多前缀。
- **含义**：方块 id 是否带 `minecraft:` 命名空间不一致。
- **修复**：统一保留完整命名空间 `minecraft:<name>`；自定/mod 方块按各自命名空间，不得裁剪。

### 5.4 区块范围

- **症状**：`blocks` 数量不一致（非 262144），或哈希差异随区块数变化。
- **含义**：两侧遍历的区块集合/范围不同（4×4 区块、y∈[-64,-1] 共 64 层）。
- **修复**：核对 `--load-world` 装入的区块数（应为 16）与探针遍历的区块坐标集合完全一致；
  确认 fixture 与探针指向**同一份** `region`。

### 5.5 索引顺序（遍历顺序）

- **症状**：范围/内容相同，但哈希仍不同。
- **含义**：遍历顺序不一致。契约要求 `index = wx | (wz << 6) | (wy << 12)` 升序，
  即 **wy 最慢、wz 次之、wx 最快**。
- **修复**：核对 C++ 与 Java 三重循环的嵌套顺序与 `index` 计算；确保按 `index` 严格升序累加。

### 5.6 `0x00` 分隔

- **症状**：以上都对，仍有稳定的小差异。
- **含义**：每个方块字符串之后是否**追加一个 `0x00` 字节**再参与 FNV，两侧约定不一致。
- **修复**：契约规定「字符串 UTF-8 字节逐个 FNV，随后 `h = (h ^ 0x00) * FNV_PRIME`」，
  见 `plugins/WorldHashProbe/.../WorldHashProbe.java`。确认 C++ 侧对**每个**方块（含最后一个）都追加分隔。

### 5.7 通用

- **产物缺失**：`missing artifact: build\native\msvc-x64-debug\mcchajian_host.exe`——先去掉 `-SkipBuild` 完整构建。
- **fixture 被改动**：断言 6 报清单不一致——检查是否有其它脚本/服务器写了 `fixtures/**`；
  该目录必须只读，若有改动应从版本库恢复。
- **回归失败**：单独跑 `verify-g1/g3a/p3a/p3b -SkipBuild` 查看各自失败明细，修复后重跑本脚本。
