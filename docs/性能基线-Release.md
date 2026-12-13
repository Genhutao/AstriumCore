# 性能基线 · Release（P3-01 / P3-02 / P3-03 / P3-04 收尾）

> 本文是**可入库的权威 Release 性能口径**：P3-01 的统一 Release 基线表、P3-02 高熵写回
> 优化前后的完整证据、P3-03 Linux 分支勘察与结论、P3-04 死代码清理清单。
> 产品运行时、端到端及写回指标使用 `msvc-x64-rel`（CMake `RelWithDebInfo` → MSVC `/O2`）构建的
> host/bridge；纯微基准按行内注明的专用 harness 运行。§6 的 Java dispatch/lookup harness 装载当前 Release bridge；
> 影子字段读使用独立 `/O2` 测试 DLL，**不是产品 bridge**。所有表项均附各自 CPU 负载和采样口径。
> 历史 Debug（`/Od`）数字见 `docs/audits/2026-12-10-round15.md` / `docs/项目状态-2026-12-10.md`
> §三；两者不可混用（同一份代码 Debug 热路径可达 2–8×）。

---

## 0. 口径、构建与可复现性

### 0.1 构建身份（本轮测量所用二进制）

| 项 | 值 |
| --- | --- |
| 预设 | `msvc-x64-rel`（`CMAKE_BUILD_TYPE=RelWithDebInfo`，MSVC `/O2`） |
| 产物 | `build/native/msvc-x64-rel/mcchajian_host.exe`、`.../mcchajian_bridge.dll` |
| 原有统一基线 sha256（host / bridge） | `308cde7f…d74bbc` / `fd22270f…148003`（`build/tmp/p3-final/clean_rel.log` 构建） |
| 本轮 dispatch 复测 sha256（host / bridge） | `f9be27f4d34e325729851da21609dd1871b11d8e9cceb24290c18639419abaa0` / `96bb14d699f0579ad4fa6f9275069ac628f3896eedc2f54a06abcacd3269e68a`（复测前后哈希不变） |
| AppCDS | 归档已生成（`build/native/cds/msvc-x64-rel/app.jsa` 5,636,096 B），但**本轮测量时归档被判 stale**（并发 agent 改了 Java 源文件，`java source file set changed since archive build`）→ 启动数字是**未命中 CDS**口径（见 §0.3-1） |
| 机器 | Intel i5-12400F（6 物理核 / 12 逻辑核），Windows x64，OpenJDK 21.0.3（`-Xmx256m`） |
| 测量窗口 | 原统一基线：2026-12-10 20:5x–21:2x（+08），负载 8–98%；r31-01 补测：2026-12-13 12:09–12:15（+08），各独立 harness 每轮前后采 `psutil.cpu_percent(0.35s)`，补测负载区间见表内说明 |
| 测量二进制 | 原基线微基准/端到端/写回：同源码上一轮 Release；构建/门禁：最终 `-Clean`。dispatch 补测以表内当前 Release host/bridge 哈希为准，运行期间文件哈希未变；Unsafe 字段读是独立 `ShadowMemoryTest` / JNI 测试 DLL，非产品 host/bridge |
| 采样 | 原基线按各项记录；r31-01 补测 `dispatch.getGameTime`：6 个完整通过的独立 host harness 运行、每次 JVM 两个 3M-call 读数（共 12 个时序）；C++ lookup 每次 20M 次；Unsafe 字段读：6 个独立 JVM、每轮 warmup 3×1M 后再计 5×1M，64 个轮转对象，测试 DLL 与当前 `shadowmem.cpp` 哈希记录于 `build/tmp/p3-01/release-shadow-r31-01/result.json` |

### 0.2 读数规则（必须随数字引用）

1. **只认"同窗口 min/median"**：同一二进制在 20% 与 80% 负载下可差 1.5–2.3×（本轮
   `chunk encode`、`combat`、`astrium dispatch` 都实测到）。表里同时给 min 与 median。
2. **Debug 数字不可与 Release 混用**。Debug 热 TU 现已在 `native/CMakeLists.txt`
   对 9 个热 TU 开 `/O2`（perf-r14 的 R1），但宿主/网络/写回等 TU 仍是 `/Od`。
3. 原版汇总基线后补测了 `dispatch.getGameTime`、纯 C++ dispatch lookup 和 0-JNI 影子字段读取（详见 §6）。前两项使用当前 Release bridge DLL，后者是从当前 `shadowmem.cpp` 源码独立构建的 `/O2` 测试 DLL；不要将测试 DLL 数据误读为产品 bridge 测量。

### 0.3 已知限制（影响本表口径）

1. **启动/RSS 是"CDS 未命中"口径**：正式基线构建（`-Clean`，21:12 完成）已生成
   `app.jsa`，但运行期校验发现 Java 源文件集合比归档新（**并发 agent 正在改 `java/**`**），
   宿主按契约回退到无 CDS 的目录 classpath（`[host] cds fallback: java source file set
   changed since archive build`）。因此 §1 启动/RSS 数字**不比生产（CDS 命中）更快**，
   属保守口径；单写者环境下 CDS 命中会再省 50–150 ms（见 `docs/项目状态-2026-12-10.md` §三）。
2. 本机同时运行其它 agent 的 `cl/ninja/javac` 与门禁宿主，负载不可控；微基准的
   `max` 常被单次构建抢占拉高，不作为回归依据。

### 0.4 复现命令（全部在本轮已跑通）

```powershell
# 构建（Release）
powershell -File scripts/build-native.ps1 -Preset msvc-x64-rel

# 全量基线（启动/微基准/端到端；输出 build/tmp/p3-01/measure_release.json）
python build/tmp/p3-01/measure_release.py
# 补充项（[hold] getType / hasPermission / JNI 地板价）
python build/tmp/p3-01/measure_extra.py
# P3-02 高熵写回（最终数字；输出 build/tmp/p3-02/measure_final.json）
python build/tmp/p3-02/measure_final.py
# Release 探针构建（光照 / 区块编码）
powershell -File build/tmp/p3-01/build_rel_probes.ps1
# P3-03 POSIX 分支静态校验（MSVC 语法/类型检查 host.h 的 dlsym 分支）
powershell -File build/tmp/p3-03/run_check.ps1

# P3-01 dispatch + 0-JNI 影子字段复测（新建目录，拒绝覆盖）
# 前置：Windows/MSVC 开发环境、JDK 21、Python psutil；Release 产物、Paper
# 1.21.11/libraries、fixtures/world-20261209/region 和生成树必须已存在。
$env:JAVA_HOME = 'F:\JDK21\jdk-21.0.3+9'
$run = 'build/tmp/p3-01/release-shadow-' + (Get-Date -Format 'yyyyMMdd-HHmmss')
python tools/codegen/gen-nms/test/measure_release_shadow.py `
    --output $run
```

---

## 1. 权威 Release 基线表（P3-01）

> `min` / `median` 单位见列；"负载"= 该组样本的 `cpu_percent` 区间（括号内为样本数 n）。
> 表内 31 项均有实测；第 8 项来自独立 `/O2` 影子内存测试 DLL，详见 §6.2，不把它混同为产品 bridge 指标。

| # | 指标 | 单位 | min | median | n | 负载窗口 | 口径 / 来源 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 启动（`40 --fast`，默认探针） | s | **0.5542** | **0.5854** | 10 | 18–42% | 整进程 wall（最终 CDS 构建但仍未命中归档，见 §0.3-1）；Debug 同命令 0.571/0.629 |
| 2 | 峰值 RSS（同启动场景） | MB | **71.35** | **72.25** | 10 | 18–42% | `peak_wset` 采样；JVM 35–40 + 注册表/枚举/生成壳（Debug 73.08/75.12） |
| 3 | 常驻线程数 | 个 | **23** | **23** | 10 | 18–42% | `num_threads()` 峰值（JVM 基线 + 2 宿主线程） |
| 4 | 方块读（C++，`[world] bench`） | ns/op | **3.34** | **3.585** | 10 | 18–42% | 1,000,000 次 store 读；Debug 同命令 3.19–4.02（Debug 热 TU 已 /O2） |
| 5 | 方块读（Java，`[hold] getType`） | ns/op | **4.17** | **5.14** | 10 | 18–42% | 1,000,000 次 state→Material（含 JNI 地板价） |
| 6 | 影子分发表 lookup（`cpp-lookup-bench`） | ns/lookup | **0.82** | **0.895** | 6 | 8.0–30.9% | 20,000,000 次纯 C++；当前 Release DLL/派发表，r31-01 补测证据见 §6 |
| 7 | `dispatch.getGameTime`（Java→JNI→C++） | ns/op | **26.5** | **27.35** | 12 | 8.0–30.9% | 6 个完整通过运行 × 每次 2 个 3M-call 计时；当前 Release bridge DLL，r31-01 补测证据见 §6 |
| 8 | 影子字段读（0-JNI Unsafe 直读，best） | ns/op | **0.34** | **0.38** | 6 进程 | 5.5–19.9% | 每个 JVM 预热后 3×1M、再计 5×1M；64 个轮转对象、checksum 和 0 JNI 均通过；独立 `/O2` 测试 DLL，avg min/median=0.35/0.415 ns/op，r31-01 证据见 §6 |
| 9 | JNI 往返地板价 | ns/op | **7.51** | **7.55** | 3 | 8–19% | `--world-probe` 的 `jni-floor`（best-of-3） |
| 10 | 原生插件派发（每订阅者边际） | ns/sub | **2.52** | **2.83** | 3 | 37–62% | `--astrium-bench 5M`，1sub=4.37、8sub=18.85 → 边际 |
| 11 | 原生插件派发（跨模块 DLL 每次调用） | ns/call | **1.18** | **2.20** | 3 | 37–62% | 真实 `bench_plugin.dll` 回调（DLL→exe） |
| 12 | 原生 `block_get`（宿主 API 表） | ns/op | **7.66** | **7.74** | 3 | 37–62% | 混合命中/未命中（含 1 次 store 读） |
| 13 | SIMD batch get（连续 16-run，AVX2） | ns/格 | **0.724** | **1.212** | 3 | 37–62% | 1000 次 API 调用 × ~1314 坐标 |
| 14 | SIMD batch get（随机同区块，AVX2） | ns/格 | **1.546** | **1.573** | 3 | 37–62% | 随机坐标无法向量化（标量 1.56 同级，物理事实） |
| 15 | SIMD batch set（direct 写路径） | ns/格 | **2.203** | **2.275** | 3 | 37–62% | 读己之写；不产生 `EV_BLOCK2` |
| 16 | SIMD batch set（commit 事件模式） | ns/格 | **25.58** | **29.29** | 3 | 37–62% | 覆盖层 + 单次 commit 的事件契约成本 |
| 17 | store 单写（`--store-bench`） | ns/op | **3.25** | **3.47** | 3 | 35–73% | 1,000,000 次写（Debug 同口径 8.6–16.5） |
| 18 | 战斗 `mc_combat_attack`（attack_full） | ns | **15.58** | **16.13** | 3 | 53–69% | 2,000,000 次 ×5 轮，`bench_combat.exe` 对 Release DLL |
| 19 | 区块编码（`append_play_chunk_data`，25 区块） | µs/区块 | **4.59** | **5.90** | 3 | 69–93% | `chunk_payload_probe_rel.exe`；含空段扫描 + 数组拷贝 |
| 20 | 光照计算 `mc_light_compute` | ms/区块 | **0.293** | **0.309** | 3 | 63–77% | 18×18 halo、124,416 格；`light_probe_rel.exe` |
| 21 | 掉落物 spawn `mc_itemdrop_spawn` | ns/op | **30.52** | **36.77** | 3 | 33–98% | 200,000 次 ×7 轮（`MCCHAJIAN_ITEMDROP_BENCH`） |
| 22 | 掉落物 tick（100 个下落物） | µs/tick | **5.58** | **6.07** | 3 | 33–98% | 同上（`tick100_falling_us_per_tick`） |
| 23 | 掉落物 tick（100 个落地物） | µs/tick | **4.77** | **5.02** | 3 | 33–98% | 同上（`tick100_grounded_us_per_tick`） |
| 24 | 掉落物 tick（100 个同物品合并） | µs/tick | **4.90** | **6.62** | 3 | 33–98% | 同上（`tick100_same_item_us_per_tick`） |
| 25 | `hasPermission`（命中路径） | ns/op | **30.12** | **31.08** | 3 | 6–28% | `PermissionSelfTest`，10,000,000 次；裸 HashMap 地板 2.2–2.8 |
| 26 | `hasPermission`（默认拒绝路径） | ns/op | **47.35** | **51.88** | 3 | 6–28% | 同上（default-miss） |
| 27 | `hasPermission`（组权限路径） | ns/op | **33.73** | **34.24** | 3 | 6–28% | 同上（group-hit） |
| 28 | `sendMessage` 编码（plain/overlay） | ns/op | **25.41** | **34.64** | 3 | 21–55% | `MessageSelfTest` 2,000,000 次；component(red) 另测 100.7 |
| 29 | 命令分发（`/tp` 等 86 名注册表） | ns/op | **86.8** | **107.6** | 3 | 10–55% | `CommandExecutionSelfTest`，2,000,000 次；lookup 10.8–24.6 ns 单列 |
| 30 | 高熵写回（16 区块 × 384 段，见 §2） | ms/区块 | **19.03** | **19.60** | 3 | 18–34% | `--store-fill 12345 --region-write`，`--threads 1`；P3-02 优化后 |
| 31 | 稀疏写回（fixture 原样，16 区块 16 段） | ms/区块 | **1.07** | **1.18** | 3 | 12–29% | 同上（同一条命令去掉 `--store-fill`） |

**合计表内实测 31 项**；其中 1–7、9–31 为产品 Release host/bridge 或对应 Release harness，#8 为独立 `/O2` 影子内存测试 DLL（§6.2）。

### 1.1 与 Debug `/Od` 口径对照（说明"为什么必须 Release"）

| 指标 | Debug（`/Od`，历史） | Release（本表） | 比值 |
| --- | --- | --- | --- |
| 启动（`40 --fast`） | 0.571 / 0.629 s（本次实测） | **0.554 / 0.585 s** | ~1.03–1.08×（Debug 热 TU 已 /O2，差距缩小） |
| 峰值 RSS | 73.08 / 75.12 MB | **71.35 / 72.25 MB** | ~1.04× |
| `[world] bench` | 3.19–4.02 ns（本次实测）/ 4.4–6.2（历史 /Od 网络 TU） | **3.34–3.585 ns** | ~1.1–1.5× |
| store 单写 | 8.6–16.5 ns | **3.25–3.47 ns** | 2.6–4.8× |
| 战斗 attack_full | 116–120 ns（15:2x 旧构建） | **15.6–16.1 ns** | ~7× |
| 区块编码 | 264 µs/区块（审计 Debug） | **4.6–5.9 µs/区块** | 45–57×（含 R4 实现优化） |
| 高熵写回 | **741 ms/区块**（第 14 轮 Debug） | **19.0 ms/区块** | ~39×（Debug + P3-02 优化叠加） |

> Debug 战斗 116 ns 是 15:2x 旧构建；`native/CMakeLists.txt` 的战斗三 TU 早已 `/O2`，
> 最新 Debug 实测 15.5 ns（perf-r14），与 Release 基本同价。

---

## 2. P3-02：高熵写回（741 ms/区块 → 19 ms/区块）

### 2.1 问题复现与口径

场景：`--store-load fixtures/world-20261209/region --store-area 4 --store-fill 12345 --region-write <dir>`
（16 区块 / 384 段全密实、state 范围 1–29,670、`[storefill] cells=1572864`）。同一 fixture 不加
`--store-fill` 即"稀疏"对照（16 区块 / 16 段）。线程数固定 `--threads 1` 以测量单区块 CPU 成本。

### 2.2 根因分解（先测量后优化）

新增**env 门控分段计时**（`MCCHAJIAN_REGION_PROFILE=1`，默认零成本、输出行不变）：
`[regionwrite:profile] inflate/parse/replace(entry)/serialize/compress/assemble`
（`native/src/bridge/regionwrite.cpp`）。

**改造前（Debug /Od）**：741 ms/区块（第 14 轮，`docs/第14轮-交付记录.md`），穷举结论是
"palette 熵"。

**改造前（Release，level 6 硬编码，16 区块总计，n=3）**：

| 阶段 | 耗时（16 区块） | 占比 | 说明 |
| --- | --- | --- | --- |
| 解压 + NBT 解析源区块 | 1.2 ms | 0.1% | 源 fixture 稀疏，小 |
| `replace`（palette 重建 + 位打包） | **353.7 ms** | **36%** | 其中 **327.5 ms = palette NBT 节点构造**（279,552 项，**1.17 µs/项**） |
| NBT 序列化（≤2 MB/区块） | 64.1 ms | 6.5% | 32.3 MB NBT → 2 MB/区块 |
| zlib 压缩（level 6） | **560.1 ms** | **57%** | 32.3 MB @ 4.08 MB 输出（7.9×） |
| region 装配 + 写盘 | 3.8 ms | 0.4% | **不是瓶颈**（16 区块 4 个 region 文件） |
| **合计** | **阶段合计 ~982.9 ms**；整进程墙钟 **1.062–1.079 s** | 100% | **66.4 / 67.4 ms/区块**（墙钟折算） |

⇒ 直接回答审计的设问"是 anvil zlib 压缩还是 region 重写？"：
**主因是 zlib 压缩（57%）+ palette 项的 NBT 主义构造（33%）；region 重写/装配只占 0.4%**。
"只重写变化的 sector" 对 CPU 无收益（装配 0.24 ms/区块），故未采用（且需要 store 脏页 ABI，见 §2.6）。

### 2.3 优化做了什么（语义/字节不变）

1. **palette 项字节级缓存 + 预序列化子树挂接**（`nbt.h` 新增内部 kind `MC_NBT_RAW_COMPOUND`，
   `mc_nbt_new_raw_compound`）：把 `block_states` 的 Compound **wire 载荷**直接按字节拼出（palette 项
   = `Name` + `Properties` 的 NBT 字节），不再为每一项建一棵 NBT 节点树（每项 5–7 次堆分配）。
   进程级不可变缓存（直索引 + 原子发布，29,671 槽，~4 MB 一次投入）让同一 state 只构造一次；
   279,552 项里约 89.4% 命中（唯一 state 29,671；按总项数扣除首次构造计）。
   **`mc_nbt_parse` 永不产生该 kind、wire 输出同 Compound → 线缆格式零变化。**
2. **段内去重：`unordered_map` → 线程局部直索引 + 代数戳**：每段 4096 格 O(1) 两次数组读，
   零分配、零 hash；位打包改增量 lane 计数（去掉 4096 次除法）。
3. **zlib 级别自适应**（高熵大块用更快级别）：
   - `nbt_size ≤ 256 KiB` → level 6（稀疏/常规区块，**输出与旧实现逐字节相同**）；
   - `nbt_size > 256 KiB` → level 3（高熵大块）；
   - 调参/回归：`MCCHAJIAN_REGION_ZLEVEL=0..9` 强制覆盖。
4. **保留 `[regionwrite]` 行、`[regionwrite:profile]` 只在 env 开时新增到 stderr**；默认 stdout 43 行不变。

### 2.4 优化后数字（Release，最终二进制，n=3）

| 场景 | 16 区块总耗时（min / median） | **ms/区块（min / median）** | 判据 |
| --- | --- | --- | --- |
| **高熵密实（384 段）** | **304.4 / 313.6 ms** | **19.03 / 19.60 ms** | **≤300 ms/区块 ✅（15× 余量）** |
| 高熵密实（默认线程池，12 线程墙钟） | **80.8 / 84.6 ms** | **5.05 / 5.29 ms** | 同上 |
| 稀疏（16 段） | 17.2 / 18.8 ms | 1.07 / 1.18 ms | 与旧实现逐字节相同 |

**前后对比**：**741 ms/区块（Debug 口径）→ 19.03 ms/区块（Release 口径）= 39×**；
同口径（Release、level 6 强制）**66.4 → 42.0 ms/区块 = 1.58×**；叠加自适应压缩级别后到 **19.0 ms/区块**。

优化后阶段分解（高熵、`--threads 1`、低负载 18–34%）：

| 阶段 | 改造后 | 改造前 | 改善 |
| --- | --- | --- | --- |
| `replace`（palette 重建） | **38.7 ms**（其中 entry 31.9） | 353.7 ms（entry 327.5） | **9.1×**（entry 10.3×） |
| `serialize` | **2.11 ms** | 64.1 ms | **30×** |
| `compress`（level 3） | **235.9 ms** | 560.1 ms（level 6） | 2.4× |
| `inflate + parse` | 1.40 ms | 1.20 ms | 不变 |
| `assemble` | 4.16 ms | 3.77 ms | 不变 |
| **合计（profile 覆盖）** | **~282.3 ms**（38.7+2.11+235.9+1.40+4.16） | **~982.9 ms** | **3.5×** |

### 2.5 压缩级别矩阵（同一份 32.3 MB NBT，Release，串行）

| zlib 级别 | ms/区块（min / median） | 16 区块输出体积 | 相对 level 6 体积 |
| --- | --- | --- | --- |
| 6（旧默认） | **42.0 / 48.8** | 4,083,712 B | 基准 |
| **3（新自适应阈值上）** | **17.5 / 17.8** | 4,304,896 B | **+5.4%** |
| 1 | 12.3 / 12.5 | 5,705,728 B | +39.7% |
| 0 | — | 不合法（chunk payload 超 255 sector 上限） | — |

选 3 不选 1：性能已 15× 达标而体积只 +5.4%（level 1 要多占 40% 磁盘，对真实存档不值得）。

### 2.6 正确性证据（"优化不改变语义"）

1. **逐字节不变**：强制 `MCCHAJIAN_REGION_ZLEVEL=6` 时，新实现写出的 `r.0.0.mca` 与改造前二进制
   **225/225 个区块的 NBT 载荷解压后逐字节相同**（高熵密实 2,022,024 B/区块 × 225 与稀疏
   10,680 B/区块 × 225 两种场景全部 `ALL-IDENTICAL`；比较脚本 `build/tmp/p3-02/cmp_mca.py`）。
   *实现细节*：源 `block_states` 子项顺序（fixture 是 `data` 在前、`palette` 在后）被保留，
   否则字节序会变（虽然语义等价）——这是"外科手术式写回"的硬要求。
2. **高熵往返哈希相等**：`[storefill] seed=12345` 内存 store 哈希 `0x22DAF457FA32B2F5`；
   写回后 `--store-load <outdir> --store-hash` **同为 `0x22DAF457FA32B2F5`**（384 段 / 1,572,864 格）。
3. `verify-p11.ps1` **PASS (7/7)**：roundtrip hash/strhash/storehash、fixture 保护、
   改 1 格写回后可读、两次写回确定性——说明写回字节变体（压缩级别变化）不影响可读性与哈希。
4. `build/p22_ws/run_probe.ps1`：**checks=27 failures=0，preserved=209**（未编辑区块未知标签
   逐字节保留不变，NBT 改动未影响保留面）。

### 2.7 未采用的方向（及理由）

- **只重写变化的 sector**：装配+写盘 = 0.24 ms/区块（占 1.4%），无 CPU 收益；真要做还需
  store 脏页表（新 ABI，跨 `store.cpp`/Java 面），超出 P3-02 的性价比。
- **palette 项跨区块复用同一 NBT 节点指针**：需要引用计数/Clone，内存与复杂度都高于
  "缓存字节 + 原样拼接"，且当前 entry 已 10.3× 改善。
- **多线程压缩单区块**：zlib 单流不可切分；并行是按区块（默认线程池已给 3.7× 墙钟）。

---

## 3. P3-03：Linux / 非 Windows 分支

### 3.1 勘察结果（自动清单）

`build/tmp/p3-03/survey_windows_branches.py` 扫描 `native/src` + `native/include`（跳过
`third_party`）：**`_WIN32/_MSC_VER` 预处理块 100 个**（`_WIN32` 字面出现 66 处；块计数含 `_MSC_VER` 与嵌套块），其中
**71 个带非 Windows 分支**、**29 个仅 Windows 实现**。逐文件清单：
`build/tmp/p3-03/windows-branch-survey.md`。分类要点：

| 类 | 例子 | 对 Linux 的影响 |
| --- | --- | --- |
| 有 POSIX 等价分支（71 块） | `net/acceptor.cpp` 的 socket 层（winsock ↔ sys/socket）、`astrium/host.cpp` 的 `dlopen/dlclose/dlsym` 加载器、`bridge/*` 的原子/文件 | 可编译 |
| 仅 Windows、但 Linux 走"明确报不支持"（不是静默假值） | `net/crypt.cpp` 的 RSA/AES/winhttp（`#else err="当前平台不支持（仅 Windows BCrypt 实现）"`、selftest 记 `platform unsupported`） | 可编译；**online-mode/加密在 Linux 不可用（明确拒绝，不降级）** |
| 仅 Windows、且真的只有 Windows 实现 | `host/jvm_host.cpp` 的 `locate_jvm_dir/LoadLibraryEx` + CDS dump（Linux 走直接 `JNI_CreateJavaVM`，CDS 明确 `not supported on this platform`）、`net/acceptor.cpp` 的 WSAStartup/WSACleanup 守卫、`plugin/discovery.cpp`/`world/playerdata.cpp` 的 `windows.h` | 大体可编译；**CDS 仅 Windows**；JVM 动态加载路径仅 Windows（Linux 依赖 `libjvm` 直接链接） |
| `_MSC_VER` 专用（pragma/intrinsics 兼容） | `/EXPORT` 链接指令、`#pragma optimize/runtime_checks` | 无影响 |

**结论性判断**：**Linux 分支"可编译"不等于"已验证"**。本机现状：没有 WSL 发行版
（`wsl -l -v` 报"未安装 Linux 的 Windows 子系统"）、没有 clang/gcc/docker 交叉工具链，
**无法真机验证**。

### 3.2 本轮修了什么（P3-03 必须修项 + 附带）

| 文件 | 改动 | 为什么 |
| --- | --- | --- |
| `native/src/astrium/host.h` | `astrium_host_lookup_player_join/leave/move` 增加 **POSIX 分支**：`dlsym(RTLD_DEFAULT, sym)`，兜底 `dlopen(nullptr)` + `dlsym` + `dlclose`；新增 `ASTRIUM_HOST_EXPORT`（POSIX 下 `visibility("default")`，Windows 下空宏、保留 `/EXPORT`） | 原来只有 Win32 `GetProcAddress`，Linux 下三个符号**未定义** → 网络层编译失败/玩家事件永远不派发 |
| `native/src/astrium/host.h` | 三个玩家事件声明加 `ASTRIUM_HOST_EXPORT` | 让 POSIX 导出可见性由声明统一决定 |
| `native/CMakeLists.txt` | 非 Windows 下 `set_target_properties(mcchajian_host PROPERTIES ENABLE_EXPORTS ON)`（ELF = `-rdynamic`） | 否则 exe 符号不进动态符号表，`dlsym(RTLD_DEFAULT)` 恒 nullptr |
| `native/src/net/acceptor.cpp` | 非 Windows `astrium_player_move` 从**空实现**改为调用 `astrium_player_note_unwired()`（`std::once_flag`，只记一次日志） | L-P3-03：不许静默空实现；现在 Linux 运行会明确报"平台无入口，玩家事件未派发" |

### 3.3 静态验证（无 Linux 机器时的可执行证据）

MSVC 语法+类型检查 POSIX 分支：`build/tmp/p3-03/run_check.ps1`
（先让 CRT 头在 `_WIN32` 下解析，再 `#undef _WIN32` + `#define __linux__` + 本地 `dlfcn.h` stub，
把 `host.h` 的 `#elif (__linux__ …)` 分支真正编译一遍）：

```
$ powershell -File build/tmp/p3-03/run_check.ps1
POSIX-BRANCH-SYNTAX-OK     （0 error / 0 warning）
```

覆盖：`astrium_host_resolve`、三个 `lookup_*` 的类型/返回值、`nullptr` 防御分支。
这是"代码正确"的**编译级证据**，但**不能**替代"Linux 上 dlopen/dlclose 运行时行为"验证。

### 3.4 结论（验证/否决）

- **真机 Linux 验证：否决（需要 Linux 环境）**。理由：
  1. 本机无 WSL 发行版、无 Linux 工具链/容器 → 无法构建、无法跑测；
  2. 仓库 POSIX 面**从未在 CI 跑过**（`.github/` 无 Linux job），"能编译"未被任何机器证明；
  3. 关键子系统有 Windows-only 面（online-mode 加密明确不支持、CDS 仅 Windows、JVM 动态加载路径仅 Windows）；
  4. 要承诺 Linux 生产级（N-06 仍为"否决"）需要：Linux CI 机器 + JDK21 + CMake/Ninja/GCC + 端口权限 +
     崩溃/性能基线长期跑测，成本 ≥2 周且当前唯一用户在 Windows。
- **本轮已做到**：`astrium_host_lookup_*` 的 Linux `dlsym` 分支**代码正确**（编译级验证）+ 导出可见性/链接选项补齐 + move 不再静默。
- **需要 Linux 环境才能继续**：① `cmake --preset` Linux 变体（GCC/Clang）首次全量构建；
  ② `dlsym` 实际解析 exe 符号（验证 `ENABLE_EXPORTS`）；③ 网络/登录/写回 e2e；④ 性能基线。

---

## 4. P3-04：死代码清理清单（12 处确认 + 处置）

方法：对 `native/src`/`native/include` 全树 `grep`（`ops_grep`，134 个文件），
每条符号**先确认"定义 1 次、引用 0 次"**，再排除 JNI 导出/函数指针/生成表引用；
另核对 `scripts/`、`docs/`、`tools/verify/*.md` 无断言依赖。**未误删任何仍在使用的符号**。

| # | 位置 | 符号 | 全仓引用 | 处置 | 理由 |
| --- | --- | --- | --- | --- | --- |
| 1 | `native/src/net/acceptor.cpp` | `inventory_held_item_block_state` | 0 | **删除** | 放块已改走 `inventory_place_held_block`（真实背包事务） |
| 2 | `native/src/net/acceptor.cpp` | `inventory_consume_held_item` | 0 | **删除** | 原子事务已合并进 place |
| 3 | `native/src/net/acceptor.cpp` | `inventory_collect_block_drop` | 0 | **删除** | `..._detailed` 版取代（带落位槽） |
| 4 | `native/src/net/acceptor.cpp` | `inventory_send_container_sync` | **1（`acceptor.cpp:2625`，itemdrop 拾取）** | **保留** | 盘点列为死代码，但 `drop-items` 已新增调用点——**这是本轮唯一的"误判纠正"** |
| 5 | `native/src/bridge/bridge.cpp` + `include/.../bridge_impl.h` | `detail::push_event`（单条版） | 0（store.cpp 只用 `push_events` 批量版） | **删除**（定义 + 声明） | 事件环多生产者改批量预留；单条版无调用 |
| 6 | `native/src/world/light.cpp` | `chunk_delta` | 0 | **删除** | 域坐标偏移辅助，光照重构后无用（`send_play_chunk_delta` 是另一个活符号） |
| 7 | `native/src/net/varint.h` | `zigzag_encode` | 0 | **删除** | MC 协议不用 zigzag；纯整数工具 |
| 8 | 同上 | `zigzag_decode` | 0 | **删除** | 同上 |
| 9 | 同上 | `zigzag_encode64` | 0 | **删除** | 同上 |
| 10 | 同上 | `zigzag_decode64` | 0 | **删除** | 同上 |
| 11 | `native/src/net/buffer.h` | `WriteBuffer::mutable_data` | 0 | **删除** | 可写裸指针出口无调用（唯一写口是 `append_*`/`raw()`） |
| 12 | `native/src/net/play_state.cpp` + `play_state.h` | `play_default_place_state` | 0 | **`#ifdef MCCHAJIAN_SELFTEST` 门控保留** | 有诊断价值（自检里验证"registry stone defaultState"），但**产品构建不再编译/链接**该符号（防止再被误用把放置写死 stone）。CMake 新增 `option(MCCHAJIAN_SELFTEST ... OFF)` |

**验证**：
- 产品 Release DLL 二进制中已搜不到 `play_default_place_state`（`grep -a -c` = **0**）；
- 自检构建仍可编入：`-DMCCHAJIAN_SELFTEST=1` 语法编译 `play_state.cpp` = **0 error / 0 warning**
  （`build/tmp/p3-final/selftest_guard_check.ps1` → `SELFTEST-GUARD-COMPILE: OK`）；
- 清理后 Debug + Release 全量构建 **0 error / 0 warning**（§5）；
- 删除后 5 道门禁 + p11 + p22_ws 全 PASS（§5）——即"零误删"的行为证据。

---

## 5. 本轮验收证据（构建 / 门禁 / 输出不变）

| 判据 | 结果 | 证据 |
| --- | --- | --- |
| 构建 0 error / 0 warning（Debug） | **PASS（61 TU 全量重编）** | `build/tmp/p3-final/clean_dbg2.log`（删 staging 后全量重建；`-Clean` 撞上并发 agent 占用 DLL，改用等价的全量重编） |
| 构建 0 error / 0 warning（Release） | **PASS（`-Clean` 全量 + CDS 归档）** | `build/tmp/p3-final/clean_rel.log` |
| 默认输出 43 行不变 | **PASS（43 行）** | `mcchajian_host.exe 40 --fast` 的 stdout 行数 = 43（Debug 43 / Release 43） |
| 门禁 p5b / p6c / p6d / p8b2 / p8b3 | **PASS（8/8、7/7、7/7、7/7、7/7）** | `build/tmp/p3-final/gates_final.log`（在**最终二进制**上二次复跑） |
| p11 写回往返 | **PASS (7/7)** | 同上（`verify-p11.log`） |
| p22_ws 未知标签保留 | **checks=27 failures=0, preserved=209** | 同上（`p22_ws.log`；`T04 save_all zlib` 行确认 preserved=209 未变） |
| P3-03 POSIX 分支语法检查 | **POSIX-BRANCH-SYNTAX-OK（0/0）** | `build/tmp/p3-03/run_check.ps1` |
| P3-02 字节不变（level 6 强制） | **225/225 区块 ALL-IDENTICAL（密实+稀疏两类）** | `build/tmp/p3-02/cmp_mca.py` |

---

## 6. 补测项、方法与限制（不编造）

### 6.1 Java → JNI → C++ dispatch 与纯 C++ lookup

- r31-01 不覆盖历史证据：把当前 `gen-nms/build/tmp/dispatch/named` 生成树的 227 个 Java 源码（不含 harness driver）编译到新目录，并在同目录编译 `HostShadowDispatch.exe`。导入库只供链接；被执行及由 JVM `System.load` 的 DLL 是从当前 Release bridge 复制的隔离副本。当前生成树指纹与 DLL 指纹一致；host harness **29/29**，两次 Java dispatch driver 各自 **280/280** 断言通过；6 个独立 host 进程用于采样，load 模式另通过 **28/29**（Java **280/280**）。
- r31-01 的 `dispatch.getGameTime` 每进程以 3,000,000 次调用计时两次，共 12 个读数：**min 26.5 / median 27.35 ns/op**。同一进程纯 C++ 表查询为 20,000,000 次一次，6 个读数：**min 0.82 / median 0.895 ns/lookup**。按各 host 进程前后 CPU 读数，合并负载区间为 **8.0–30.9%**。
- 精确复现与原始输出见 `build/tmp/p3-01/release-shadow-r31-01/result.json` 及其 `dispatch-host-*.log` / `dispatch-load.log`。复测脚本为 `tools/codegen/gen-nms/test/measure_release_shadow.py`；输出目录必须是新目录，脚本拒绝复用。

### 6.2 0-JNI Unsafe 影子字段读

- r31-01 用测试 fixture 重新生成并编译 `ShadowMemoryTest`，并以当前 `native/src/bridge/shadowmem.cpp` 源码配合 JNI 测试入口构建独立 `/O2` DLL；**此 DLL 仅用于测试，不是产品 Release bridge**。每个 JVM 为 56/56 断言通过；基线 1,000,000 次 getter 读取和 5,000,000 次 64 对象轮转读取的 JNI 计数差均为 0，checksum 均通过。每个独立 JVM 先 warmup 3×1M，再各计 5×1M。6 个进程 best：**0.36 / 0.37 / 0.40 / 0.39 / 0.34 / 0.39 ns/op**，avg：**0.42 / 0.40 / 0.51 / 0.42 / 0.35 / 0.41 ns/op**；CPU 负载窗口 **5.5–19.9%**。best 的 min/median 为 **0.34 / 0.38 ns/op**，avg 的 min/median 为 **0.35 / 0.415 ns/op**。
- 原始结果和所有独立 JVM 日志见 `build/tmp/p3-01/release-shadow-r31-01/result.json`；其中 `shadowmem_source_sha256=0c989297…` 与当前源码一致，产品 Release host/bridge/lib 在运行前后哈希不变。

### 6.3 其他微基准状态

`PermissionSelfTest` 的既有 1 项 FAIL（53/54）与本轮补测无关；12 核共享负载下
`hasPermission` 命中路径阈值（≤40 ns）临界。本表只取其 ns/op 输出，不将该单测
PASS/FAIL 当作性能门槛；既有 `MessageSelfTest` 57/57 PASS、`CommandExecutionSelfTest` 45/45 PASS。

---

## 7. 附：本轮改动文件一览（全部在授权写域内）

| 文件 | 改动 | 关联 |
| --- | --- | --- |
| `native/src/bridge/regionwrite.cpp` | P3-02：分段计时（env 门控）、字节级 palette 拼装、进程级 palette 项缓存、段内直索引去重、增量位打包、zlib 级别自适应、源 child 顺序保留 | P3-02 |
| `native/src/bridge/nbt.cpp` / `nbt.h` | 新增内部 `MC_NBT_RAW_COMPOUND` + `mc_nbt_new_raw_compound`；序列化时按 Compound 输出 | P3-02 |
| `native/src/astrium/host.h` | POSIX `dlsym` 解析分支 + `ASTRIUM_HOST_EXPORT` | P3-03 |
| `native/CMakeLists.txt` | 非 Windows `ENABLE_EXPORTS`；`option(MCCHAJIAN_SELFTEST)` | P3-03 / P3-04 |
| `native/src/net/acceptor.cpp` | 删 3 个死包装；非 Windows move 记一次"未接线"日志 | P3-04 / P3-03 |
| `native/src/bridge/bridge.cpp` + `include/mcchajian/bridge/impl/bridge_impl.h` | 删 `push_event` 单条版 | P3-04 |
| `native/src/world/light.cpp` | 删 `chunk_delta` | P3-04 |
| `native/src/net/varint.h` | 删 4 个 zigzag | P3-04 |
| `native/src/net/buffer.h` | 删 `mutable_data` | P3-04 |
| `native/src/net/play_state.{h,cpp}` | `play_default_place_state` 加 `#ifdef MCCHAJIAN_SELFTEST` | P3-04 |
