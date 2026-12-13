# P4a 自动验收规格（区块池 + 附加数据）

> 依据：`docs/contracts/chunk-store-v1.md`、`docs/contracts/world-attrs-v1.md`、`fixtures/world-20261209/`
> 验收脚本：`scripts/verify-p4a.ps1`
> 被测产物：`build/native/msvc-x64-debug/mcchajian_host.exe`

## 0. 目标一句话

把「区块池（chunk store）装载 / 哈希 / 与 WorldView 逐块互查（crosscheck）/ 单次查询开销 / 附加数据（biome.height.light）读取」
变成**可重复、不可被服务器改写**的门禁：在**只读世界快照** `fixtures/world-20261209/region` 上，
store 的装载统计、FNV 哈希、crosscheck 差异、bench 开销、attrs 统计都必须与冻结基线一致。

## 1. 不可变基线（fixtures/world-20261209/region）

`_testserver/world` 会被每次起服/停服**改写**，因此验收一律指向**只读 fixture** `fixtures/world-20261209/region`。
脚本对 `fixtures/**` **只读，绝不写入**；运行前后各抓一次 `region/*.mca` 的「文件名 + 字节大小」清单并比对，
作为“世界未被改写”的证据（不一致则整体判 FAIL）。

实测基线（area 默认 4）：

| 项 | 值 | 产生方 | 含义 |
| --- | --- | --- | --- |
| `storehash` | `0x054AFADE1715A722` | `--store-hash` | 已装载区块段数据的 FNV-1a 64（area=4） |
| area=4 `[store]` | `chunks=16 sections=16 bytes=131072 blocks=20606 unresolved=0` | `--store-area 4` | 4×4 区块、16 个非空段、16×8192=131072 字节 |
| area=8 `[store]` | `chunks=64 sections=36 bytes=294912 blocks=46422 unresolved=0` | `--store-area 8` | 8×8 区块、36 个非空段、36×8192=294912 字节 |
| `[crosscheck]` | `PASS`  `diff=0 total=262144` | `--store-crosscheck` | store 与 WorldView 逐块一致（全量 64×64×64=262144 格） |
| `[attrs]` | `biomes=16 heights=16 lights=32` | `--attrs` | 16 区块有 biome、16 区块有 heightmap、32 段有光照 |
| `[attrs] sample` | `biome(0,0,0)=1 height(0,0)=-60 sky(0,0,0)=15 block(0,0,0)=0` | `--attrs` | 列 (0,0) 无植被 → height=-60；高空 sky light=15 |

> `sections` 指**已分配的段数**（非空段），`bytes = sections × 8192`（每段 4096 方块 × 2 字节状态）。
> `--store-hash` 与 `--store-bench`、`--attrs` 均在同一次 `--store-load` 上生效，未指定 `--store-area` 时默认 4。

## 2. 运行方式

```powershell
# 完整流程（ensure-bom -> build-native -> store(area4/hash/crosscheck/area8/bench/attrs)
#           -> 确定性双跑 + fixture 未改动校验 -> g1/g3a/p3a/p3b/p3c 回归）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4a.ps1

# 只验证已有产物，不重新构建（断言 1 退化为“产物存在性”检查）
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4a.ps1 -SkipBuild

# 可调参数
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify-p4a.ps1 `
    -SkipBuild -TimeoutSec 300 -MaxTotalSec 300
```

参数：

- `-SkipBuild`：跳过 `build-native.ps1`；此时断言 1 以 `build/native/msvc-x64-debug/mcchajian_host.exe` 是否存在为准。
- `-TimeoutSec`（默认 **300**）：单次宿主进程超时上限，超时强杀判 FAIL。
- `-MaxTotalSec`（默认 **300**）：脚本整体墙钟预算（含构建与回归）。超过则即使 9 条断言全绿也判 FAIL，
  并打印 `GATE total elapsed ... >= MaxTotalSec ...`。

退出码：**0 = PASS**，**1 = FAIL**（任一断言、总耗时预算或 fixture 只读校验失败）。

### 运行前置（脚本已自动处理）

- **`.ps1` 必须 UTF-8 带 BOM**：PowerShell 5.1 会按 GBK 解析中文注释，缺 BOM 直接语法错。
  写完后执行 `bash scripts/ensure-bom.sh`，确认 `missing=0`（脚本内部也会容错执行一次）。
- **宿主工作目录 = 仓库根**：`--store-load` 使用相对路径 `fixtures\\world-20261209\\region`。
- store / attrs 为纯原生路径，不加载 JVM。
- 回归步骤以 `-SkipBuild` 调用 `verify-g1/g3a/p3a/p3b/p3c`。

## 3. 判据表

脚本按下列顺序执行并按 **1 → 9** 打印断言结果。失败时打印相关命令输出**尾部 40 行**。

| # | 名称 | 判据 | 含义 |
| --- | --- | --- | --- |
| 1 | build-native | `scripts/build-native.ps1` exit = 0（`-SkipBuild` 时 `mcchajian_host.exe` 存在） | C++ 宿主可编译 |
| 2 | store-load   | `--store-load <fixture> --store-area 4` 输出 `chunks=16`、`sections=16`、`unresolved=0`，exit = 0 | 4×4 区块装载、16 非空段、调色板 0 未解析 |
| 3 | store-hash   | `--store-hash` 的 `[storehash] fnv == 0x054AFADE1715A722`，且**两次运行结果一致** | store 段数据哈希与冻结基线逐位相等、可复现 |
| 4 | crosscheck   | `--store-crosscheck` 输出 `[crosscheck] PASS` 且 `diff=0 total=262144`，exit = 0 | store 与 WorldView 逐块一致（全量 262144 格，0 差异） |
| 5 | store-area8  | `--store-area 8` 输出 `chunks=64`，且解析 `sections`/`bytes` 满足 `bytes == sections*8192` | 8×8 区块装载、内存分配与段数吻合 |
| 6 | store-bench  | `--store-bench` 输出 `[storebench] PASS` 且 `ns_per_op ≤ 10` | 单次 get 随机查询开销 ≤ 10 ns（1M 次） |
| 7 | attrs        | `--attrs` 输出 `biomes>0`、`heights>0`、`lights>0`；sample 行含 `height(0,0)=-60`、`sky(0,0,0)=15`；exit = 0 | 附加数据已读取且取值符合超平坦世界预期 |
| 8 | determinism  | 连续两次 `--store-hash` 的 `fnv` 完全一致；连续两次 `--attrs` 的 `biomes/heights/lights` 完全一致 | 哈希与附加数据统计可复现 |
| 9 | regression   | `verify-g1` 9/9、`verify-g3a` 8/8、`verify-p3a` 7/7、`verify-p3b` 8/8、`verify-p3c` 7/7 | 未回归既有五道门禁 |

## 4. 排查指南

### 4.1 store 哈希不一致（断言 3 / 8）

- 现象：`[storehash] fnv` 与基线 `0x054AFADE1715A722` 不同，或两次运行不同。
- 排查：
  1. 确认用的是**只读 fixture** `fixtures/world-20261209/region`，而不是被服务器改写过的 `_testserver/world`。
  2. 确认 `--store-area` 为默认 4（不带 `--store-area`）或显式 `--store-area 4`；area 不同段集合不同，哈希必然不同。
  3. 两次不一致 → 检查是否存在非确定性（未初始化内存、哈希遍历顺序受容器顺序影响）。
- 依据：`mc_store_hash` 按 `(cz, cx) 字典序 → 段 Y 升序 → z → y → x`，未装载区块不参与。

### 4.2 crosscheck 差异（断言 4）

- 现象：`[crosscheck] FAIL` 或 `diff != 0` / `total != 262144`。
- 排查：
  1. `diff>0` 表示 store 的 `mc_store_get` 与 WorldView 在某格取值不同 → 解码/调色板映射 bug。
  2. `total != 262144` 表示遍历口径错误（应覆盖 4×4 区块 × 64 高 = 64×64×64 全量）。
  3. 确认 fixture 未被写入（脚本会比对 region 清单）。

### 4.3 bench 超阈值（断言 6）

- 现象：`ns_per_op > 10` 或 `[storebench] FAIL`。
- 排查：
  1. 确认是 **Debug 构建**下测量（本门禁以 Debug 产物为准；若机器负载高或开启动态调试器会变慢）。
  2. 关掉并行负载重测；偶发抖动可重跑一次。
  3. 若稳定 > 10 ns，检查 `mc_store_get` 是否退化为线性查找（应做常数时间索引）。

### 4.4 attrs 为空（断言 7）

- 现象：`biomes=0` / `heights=0` / `lights=0`，或 sample 行缺失。
- 排查：
  1. 确认 `--attrs` 与 `--store-load` 指向同一 fixture 目录。
  2. `height(0,0)=-60` 是“无植被列”的典型值；若报 `-1` 说明该列未装载 heightmap。
  3. `sky(0,0,0)=15` 表示地表以上天空光满值；若为 0 说明 light 段未解析。
  4. `biomes/heights/lights` 分别统计“有 biome 的区块 / 有 heightmap 的区块 / 有光照的段”。

### 4.5 bytes 与 sections 不匹配（断言 5）

- 现象：`bytes != sections*8192`。
- 排查：
  1. 每段固定 8192 字节（4096 方块 × 2 字节）；`bytes_allocated` 必须等于 `sections_allocated × 8192`。
  2. 若不等，检查段分配器是否按“非空段”计数却按别的步长分配，或存在未释放/重复分配。
  3. 同时确认 `chunks=64`（8×8 区块）——少于 64 说明 region 缺失对应 `.mca`。

## 5. 已知限制

- **依赖只读 fixture**：若 `fixtures/world-20261209/region` 缺失或损坏，断言 2/4/5/7 会直接失败；脚本不会自行生成 fixture。
- **bench 受机器负载影响**：Debug 产物下 `ns_per_op` 会随宿主负载抖动；门禁阈值 10 ns 留有裕量，但极端争用下可能偶发超阈。
- **area=8 的 sections 依赖实际非空段**：36 为当前 fixture 实测值；脚本只校验 `bytes == sections*8192` 与 `chunks=64`，不硬编码 `sections`，避免 fixture 变化时误报。
- **回归为串行嵌套**：断言 9 依次以 `-SkipBuild` 调用 g1/g3a/p3a/p3b/p3c（其中 p3c 自身还会再调用前四者），故整体耗时明显高于单门禁；`-MaxTotalSec` 默认 300s 覆盖该串行链。
