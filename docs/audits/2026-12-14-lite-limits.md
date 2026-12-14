# AstriumCore Lite：20 人受限测试与大型模组兼容性

2026-12-14 · 本地工作树，未推送；只使用临时世界副本。证据：[14 档逐项汇总、二进制哈希和阶段计时](lite-limit-results.json) · [锁定的 32 个发行文件与加载失败原因](heavy-pack-manifest.json) · [第一阶段混合负载与区域 I/O 对照](2026-12-14-mixed-tick-io.md)。

## 结论与适用范围

Windows x64、JDK 21、MSVC Release 优化构建，Windows Job Object 在进程首次执行前限制提交内存、设置 CPU 亲和性。20 个协议 774 客户端在本机回环进行移动，负载发生器不在 Windows 作业中。世界为预加载的 4×4 区块，客户端聚集，不跑探索开图。实测接近 20 TPS，**不包含大型玩法模组，没有测到 100 个大型模组的 TPS**。这不是整机 1 GiB，也没有模拟 64 GB eMMC 的吞吐、延迟、存储空间和热降频，不能据此估算 ARM 机顶盒能跑多少人。

### 4 个逻辑核心，1,024 MiB 作业提交上限，20 个玩家

60 路双端供电、每路 12 格红石线，每 tick 交替一端供电；20 个额外实体做重置生命值和伤害校验，非完整 AI；128 个真实掉落物推进年龄和物理。3 秒入服窗口不计入带载样本。工作耗时不含等待，TPS 由首末 tick 的开始时间计算。

|构建与时长|TPS|P50 / P95 / P99 / 最大工作耗时 (ms)|超过 50 ms|稳态 RSS 中位 / 峰值 RSS / 作业峰值提交 (MiB)|
|---|---:|---|---:|---|
|check3，300 秒|19.999|9.71 / 20.70 / 29.43 / 57.21|1 / 6,000|169.08 / 187.55 / 200.22|
|check4，300 秒|20.000|9.91 / 19.57 / 28.32 / 56.27|1 / 6,000|172.16 / 181.96 / 199.77|
|check4，768 MiB，60 秒|20.003|9.54 / 18.68 / 29.00 / 53.58|1 / 1,200|173.69 / 187.11 / 200.76|

两轮长测的最长启动间隔分别为 65.39 和 66.57 ms。每轮红石写入 4,859,100 次、求值 9,178,620 次，生命更新 120,000 次，掉落物年龄样本 767,872 次；每个观察者收到 71,992 个方块包，两轮 40 份有序摘要一致 `b5adfcf044bf50b021a178b39a6dd364b151368ea0ffa45a3560d729066cc2e0`，线路状态摘要 `2140dbf75af69cf1`。工作量及包序一致，不代表全部玩法等价。check4 的网络阶段 P50 4.10 ms，广播/刷新 P50 3.87 ms。稳态采样读 0 B、写 367,382 B；这里几乎没有读盘压力，不是存储性能基准。

### 失败边界与短样本

- 修改前，拾取系统为每个玩家重复占用一个位置槽。20 人时再创建 2、12 个实体都无法形成有效负载。Lite 改用本帧坐标快照后，额外 12、20、21 个实体通过，22 和 24 个仍失败（0 有效帧，拒绝计分）。这是特定环境的 64 槽共享池容量边界，不是 CPU 跑不到 20 TPS。原有共享槽大小、偏移和背包路由未改；Lite 不再生成拾取专用影子实体，直接枚举池的扩展可能看到不同的槽号或实体 ID。
- 20 人、20 个额外实体、4 核下，256 / 512 / 768 MiB 各 400 tick 的 P99 分别为 26.38 / 30.29 / 32.66 ms；768 MiB 2 核 P99 22.54 ms。单轮短测不用于推导最佳核心数、长期最低内存或整机容量。对照相同的 400 tick 有序包流、红石状态及掉落物年龄计数。
- 默认与 Lite 各 7 项宿主回归通过（插件、已有小型测试模组、世界读写视图和网络等），两种模式的拾取自测均向真实 Java 背包写入 2 件物品。该自测覆盖共用拾取逻辑，不等于 20 人抢同一物品测试。更改别名后另跑 check4 400 tick，19.991 TPS，P99 29.68 ms，1 次超过 50 ms，同一有序摘要；两轮 300 秒测量均在别名修正之前，未请求模组能力。

## 模组：为什么没有满载成绩

从 [Modrinth](https://modrinth.com/) 下载并复核 121 个同版本候选和 34 个依赖的 SHA-512，另有 3 个依赖未通过初筛。44 个候选不含 Java 类。按主包至少 200 个 class 文件、同一 Fabric / MC 1.21.11 版本、有可解析依赖且无重复 ID 的启发式条件选出 19 个大型候选，另配 13 个依赖；类数仅作筛选，不代表实际 tick 工作量。没有把纯数据、依赖、嵌套模块或重复 jar 作为大型玩法模组凑数。

1 GiB / 4 核单独启动检查，加上嵌套模块发现 110 项，跳过 15，初始化的 20 项全部为非主模组，失败 75 项。核对主 ID 结果 **0 / 19**。修复 Fabric `provides` 别名后，3 个原本误报缺少 `fabric` 的主模组正确指向 `fabric-api`；所有 19 项直接或间接受 Loader 版本约束。宿主声明 0.16.9；核验 [Fabric API 0.139.4](https://modrinth.com/mod/fabric-api/version/RDb9rvBm) 与 [0.141.7](https://modrinth.com/mod/fabric-api/version/aBAd8A8F) 的 1.21.11 正式包均要求至少 0.17.3，部分模组还要求 0.19.x。没有篡改版本、忽略依赖或把启动成功视为玩法可运行。下一步要按实际入口、Mixin、Access Widener 和注册表接口逐项验证兼容性。

## 已实现与未覆盖

- `ASTRIUM_LITE=1` 显式开启。默认 32–256 MiB Java 堆、Serial GC、元空间 128 MiB、代码缓存与直接内存各 64 MiB；若已有 `JAVA_TOOL_OPTIONS` 或 `_JAVA_OPTIONS` 则不附加 Lite JVM 参数。共享布局启动检查默认 256 MiB；线程池受进程允许 CPU 数影响，取一半并限制 1–4，显式 `--threads` 优先。**这些参数并不是全局硬上限**，Windows 测试的硬限制由外部作业对象施加。
- 区域镜像缓存 4 路 / 4 MiB，超额走按记录读取，活跃租约及刷新临时对象另计。复用 4 个重算光照域，保留 16 份发布基线；命令环空轮询不强制分配。沿用 C++ 稀疏索引及 Java 共享视图；未对已发布的可写区块指针做不安全的搬移或回收。
- 未完成：已发布区块的在线调色板压缩和安全淘汰、跨模块动态预算回收、异步持久化与崩溃恢复闭环、完整红石拓扑缓存、全实体空间索引、ARM64 原生构建与真机验收。单端 15 格断电旧用例有丢更新，双端压测不能证明它已修复。中继器、比较器、观察者、活塞等完整原版行为未覆盖。

## 复跑

Windows：仓库根目录，需准备 JDK 21、MSVC、生成的分发表、Java/影子类、依赖路径、4×4 `.mca` 副本、Python `psutil` 和 `pywin32`。变量指向本机已有测试资源，不要用生产目录。

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -ShadowDispatchTableDir $TableDir -ShadowDispatchBuildDir build/lite-replay
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/build-mixed-tick.ps1 -NativeDir build/lite-replay/final
$HostExe='build/lite-replay/final/mcchajian_host.exe'
python -B tools/server-bench/lite_matrix.py --host $HostExe --region $Region --tiers 1024/4/20/20/20 768/4/20/20/60 1024/4/20/20/300
python -B tools/server-bench/fetch_heavy_mods.py replay
python -B tools/server-bench/screen_heavy.py $ShadowClasses $HostExe --pinned
```

模组筛选会执行第三方代码；应在一次性测试环境中运行。启动筛选需逐主 ID 读日志，不能以 Python 返回码推断模组可用。矩阵参数为 MiB/逻辑核心/玩家/额外实体/带载秒数；故意越界的 22、24 档会让矩阵以非零状态退出，数据仍保留。

Linux ARM64：已修正 POSIX Java 类路径分隔符及 `.so` 发现。准备本机构建的宿主、同目录 `libmcchajian_bridge.so`、`build/mixed-plugin/mixed_tick.so`、Java 类和 Linux 绝对依赖路径。使用已设限的 cgroup v2，`memory.max` ≤ 1 GiB，`memory.swap.max=0`，亲和性 ≤ 4 核；脚本不修改系统策略。

```sh
python3 -B tools/server-bench/arm64_lite.py /path/to/mcchajian_host /path/to/test-region
```

ARM 入口共享 cgroup 包括负载发生器，不能直接和 Windows 仅限宿主比较。仅用模拟文件验证限额检查 6/6，本机没有 ARM64 工具链、可运行的 WSL 或实机，未验证 ARM 端构建、ABI、文件系统或运行表现。
