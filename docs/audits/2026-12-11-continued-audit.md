# AstriumCore 代码、兼容与性能续审

本轮使用 Windows Release 宿主、JDK 21.0.3+9 与 Minecraft 1.21.11（协议 774）。宿主和 bridge 指纹、启动环境、真实客户端版本与样例 JAR 指纹均随证据归档。玩法测试在复制的平地存档上运行，玩家数据用例分别复制 Paper 提供的原始存档。本轮新增的是审计报告和隔离探针。上轮 Java 和 native Release 编译及 CTest 1/1 作为既有构建证据，本轮复用这些产物。[Release 指纹](../../build/tmp/audit-continued/perf.json#L2) · [兼容产物指纹](../../build/tmp/audit-continued/compat/artifacts.sha256) · [前轮审计](../../build/tmp/full-code-audit/REPORT.md)

## 已复现的代码错误

| 问题 | 观测 | 代码和证据 |
| --- | --- | --- |
| `mc_playerdata_write` 报成功却丢失更新 | 传入健康 19、选中快捷栏 1，从原文件复制的样本重新读取仍为 20、0，返回 `0`。同一原始文件的会话式写入对照把快捷栏从 0 保存为 1。 | 函数复制调用方入参后用现有文件重新加载到同一结构，加载函数清零并覆盖字段。[写入入口](../../native/src/world/playerdata.cpp#L2293) · [读取覆盖](../../native/src/world/playerdata.cpp#L863) · [复现结果](../../build/tmp/audit-continued/playerdata.json) |
| 读取兼容的玩家存档在写回时失败 | 从 Paper 存档移除 `SelectedItemSlot` 后能读取并建立会话。选中快捷栏 1 后保存返回 `-5`，报该字段缺失。原版默认读取 0，保存时写出该字段。 | NBT 修改仅处理已有字段，校验时要求字段存在。[原版读写](../../build/tmp/decompiled/net/minecraft/world/entity/player/Player.java#L683) · [NBT 更新](../../native/src/world/playerdata.cpp#L1285) · [复现结果](../../build/tmp/audit-continued/playerdata.json#L16) |
| 影子层激活失败后，模组能力继续标记为 `active` | 同一组合配置的正对照成功。把影子类路径指向不存在的目录后，Fabric 的 `SERVER_STARTED` 和 tick 绑定失败，摘要仍为 `initialized=3 failed=0`。 | 能力按依赖拓扑排序，但启动循环未检查依赖是否激活成功。[激活循环](../../java/rt/src/com/mcchajian/rt/capability/CapabilityRegistry.java#L115) · [实际失败](../../build/tmp/audit-continued/compat/invalid-shadow/stdout.log#L84) |
| Bukkit 硬依赖构造失败时仍启用依赖者 | 缺少 `BrokenProvider` JAR 时依赖者被拒绝。加入可扫描但主类不存在的提供者后，宿主报提供者失败，仍加载并启用依赖者，最终摘要为 `loaded=1 enabled=1 failed=1`。 | 加载阶段未传播提供者失败状态。[加载循环](../../java/rt/src/com/mcchajian/rt/plugin/PluginLoader.java#L291) · [故障组](../../build/tmp/audit-continued/compat/bukkit-failed-dep/stdout.log#L12) · [控制组](../../build/tmp/audit-continued/compat/bukkit-missing-dep/stdout.log#L11) |
| AstriumClient 单次进服触发两次 `onJoin` | 两次真实 1.21.11 启动均观测到单个 Play Login 包触发两个回调，分别发生在 Netty 和渲染线程。 | 注入点位于原版线程切换之前。复核了代理会话和原版 JAR 的反汇编。[注入点](../../java/client/astrium/AstriumTransformer.java#L133) · [官方字节码](../../build/tmp/audit-continued/vanilla-client-listener.txt#L355) · [包和回调](../../build/tmp/audit-continued/compat/live-client/result.json#L4) |
| AppCDS 按路径文本决定 JDK 是否变化 | 同一 JDK 目录用反斜杠时 6/6 命中归档，使用正斜杠时 6/6 误报 `JDK changed since archive build` 并回退。 | 宿主拼出路径后按大小写不敏感的文本比较，未统一分隔符。[路径构造](../../native/src/host/jvm_host.cpp#L83) · [归档判断](../../native/src/host/jvm_host.cpp#L860) · [反斜杠组](../../build/tmp/audit-continued/perf.json) · [正斜杠组](../../build/tmp/audit-continued/perf-forward-slash.json) |

上一轮仍有四项打开记录。Scheduler 的 `cancelTask`、`cancelTasks` 和 `shutdown` 会留下未完成的 `Future`。AstriumClient Networking 的映射保留已发载荷的强引用。SLP 状态回包会漏掉有效的 CLI MOTD 和玩家上限。原 JDK 自带 CRT 下的独立 JVM 加载 Release bridge 会在 `ShadowMemory.nAlloc` 触发访问异常，Debug 与使用 VC143 14.44.35112 CRT 的复制 JDK 均通过 37/37。这四项使用上轮探针与对照数据。[既有缺陷](../../build/tmp/full-code-audit/REPORT.md#L5)

## 玩法与兼容边界

- 真实协议探针在平地副本上通过 29 项断言，覆盖创造模式放块、火把与拉杆方向、距离拒绝、方块增量包、箱子开关、熔炉 39 槽和工作台 46 槽。箱子、熔炉和工作台均回滚尝试的槽位操作。当前箱子槽无物品持久化，熔炉缺少输入、燃料和烧炼进度，工作台合成结果链路尚不可用。既有 GUI 探针使用临时高端口，宿主日志显示监听 `0.0.0.0`，客户端连接来自本机。[断言与结果](../../build/tmp/audit-continued/gui-result.utf8.log) · [熔炉服务端记录](../../build/tmp/audit-continued/gui/server.log#L302) · [工作台点击](../../build/tmp/audit-continued/gui/server.log#L356)
- 同一个 Release 宿主正常启用一个 Bukkit 插件及 Fabric、Forge、NeoForge 各一个样例。实测记录到 Fabric `SERVER_STARTED`/tick、Forge 和 NeoForge 初始化事件及 `enqueueWork`、各层清理退出。默认与 Bukkit-only 未绑定影子能力，模组配置增加影子绑定与 ASM 依赖。这里的覆盖单位为样例与生命周期入口。[运行矩阵](../../build/tmp/audit-continued/compat/REPORT.md#L15)
- Paper-only JAR 的 `paper-plugin.yml` 未被发现。Fabric 嵌套依赖只随外层 JAR 打包时解析失败，将同一字节的子 JAR 放在外层目录后成功。Forge/NeoForge 的 `DeferredRegister` supplier 实际执行，样例注册条目进入计数和日志，宿主玩法注册表尚未接入。Paper 的描述符支持依据本地上游源码，Fabric 与 Forge 契约见各自规范。[兼容缺口和上游依据](../../build/tmp/audit-continued/compat/REPORT.md#L34)
- 官方客户端的 `astrium:probe` 载荷 21 字节到达宿主后被忽略。Bukkit Messenger 入口也显式抛出不支持异常。示例 `astrium:selftest` 接收日志来自客户端内部回环。双向插件通道、独立 AstriumClient 模组 JAR 接入、正常登出和重连仍待验收。真实会话确认发包后由脚本终止。[抓包字段](../../build/tmp/audit-continued/compat/live-client/result.json#L120) · [服务端收包](../../build/tmp/audit-continued/compat/live-client/host.log#L491) · [客户端 API 覆盖](../../build/tmp/audit-continued/compat/REPORT.md#L39)
- 已有 Paper/AstriumCore 门交互会话复核通过。修复前四次点击共发出 5,444 字节的压缩整区块帧，只下发单半门状态。修复后和 Paper 均给出双半门状态且未为这四次点击重发区块。既有玩家进程崩溃的触发原因仍未确定。[门交互报告](2026-12-11-door-interaction.md) · [抓包离线复放](../../build/tmp/audit-continued/gates/door-replay.log)

## Release 实测和未闭合指标

| 项目 | 本轮结果 | 对照与判定 |
| --- | --- | --- |
| 默认启动，六次 | AppCDS 命中，最小/中位/最大 `0.440 / 0.466 / 0.521 s`，峰值 RSS 中位 `83.92 MiB`，线程数 23。两个无基准模式均为 43 行 stdout。 | 启动上限 `0.4515 s`，最小值满足，中位数超出约 3.1%。本轮有波动，尚缺匹配环境的旧产物 A/B。默认 CPU 样本 `8.7–33.2%`，采样前后未发现编译进程。[原始样本](../../build/tmp/audit-continued/perf.json) |
| AppCDS 禁用与路径回退，各六次 | 禁用中位 `0.626 s / 95.40 MiB`，正斜杠自动回退中位 `0.631 s / 95.40 MiB`。 | 匹配路径的启动与峰值 RSS 分别比禁用组中位低约 25.6% 和 12.0%。横向 RSS 变化仍需同工作负载旧产物对照。[禁用样本](../../build/tmp/audit-continued/perf.json#L24) · [回退组](../../build/tmp/audit-continued/perf-forward-slash.json) |
| 连续战斗，六次 | 最小 `13.91 ns`，中位 `13.985 ns`。玩家查找最小/中位 `9.6 / 10.25 ns`，hold getType `5.00 / 5.19 ns`。 | 战斗低于 `14.04 ns` 基线。其余两项为特定探针数据。[战斗样本示例](../../build/tmp/audit-continued/perf-microbench-1.stdout) |
| 区块编码，六次 | `6.159 / 6.057 / 5.962 / 6.038 / 5.560 / 5.839 µs`，中位 `6.000 µs`。当前 Release bridge 配用历史区块探针及相同平地 fixture。 | 六次均低于 `6.05 µs × 1.05`，探针退出 0。样本 CPU `8.9–39.6%`。样本由历史探针的内部 25 区块 × 20 次统计得到。[样本与 DLL 指纹](../../build/tmp/audit-continued/chunk-bench/samples.json) |
| 单区块光照，六次 | 既有 Release 探针报告 `(0,0)` 每轮最快 `0.797 / 0.699 / 0.665 / 0.673 / 0.631 / 0.666 ms`，中位 `0.6695 ms`。 | 六项均超 `0.267 ms × 1.05`。同一探针与存档交替运行旧、新 Release DLL 各六次，最小值 `0.251 → 0.634 ms`，中位数 `0.279 → 0.6565 ms`，约慢至原来的 **2.35 倍**。两组均通过现有探针，尚未定位到具体改动。当前探针在其他区块同时报告 18 处天空光差异和 14 处边界方块光差异，现有容差均接受。[光照样本](../../build/tmp/audit-continued/light.json) · [修复阶段的三方复测（含同一审计前后二进制）](../../build/tmp/repair/lighting-three-way/samples.json) · [逐格对照](../../build/tmp/audit-continued/light-6.log#L23) · [历史 Release 记录](../性能基线-Release.md#L92) |
| 多核存档装载 | 1、4、12 线程各三次进程运行，每次六轮加载同一区域。各进程的首末轮与末次输出 hash 均为 `0xC301AB67D610E4AD`。各组进程内均值的中位数分别为 `5.088 / 1.819 / 1.137 ms`。 | 覆盖暖态加载和 hash 一致性。多人并发 tick 扩展、网络背压、长跑和跨平台扩展尚待实测。[日志样本汇总](../../build/tmp/audit-continued/pool.json) |

消息发包指标依赖实际加载 `MessageProbe` 并提供在线玩家句柄，给空宿主加 `MCCHAJIAN_MSGP_BENCH=1` 无采样。本轮尚无同口径 `sendPlayPacket`、`sendMessage` 测量。放置探针常用的 `avg_dispatch_ns` 只计插件派发，放块 `avg_broadcast` 仍需按文档定义复测。1000 活跃方块刻、15 格红石、实体追踪、零监听器派发、在线登录与加密、真正发光方块的光照网络增量和多人尾延迟也仍缺本轮测量。[消息探针](../../build/tmp/msg-system/probe/MessageProbe.java#L207) · [放块历史计时](2026-12-11-hotpath-log.md#L35) · [性能守门指标](../性能守门.md#L13)

## CI 与十轮流量验收

- Windows G1 历史日志记录 Java 构建失败后仍 `PASS (9/9)`。复跑原断言块，错误数值前缀、额外 70 行和 native 构建失败状态也通过。后者采用模拟宿主输出及返回值。Windows CI 未接入完整归一化 stdout、Release 性能预算及当前 CTest，Linux 当前工作流覆盖 Debug 构建和部分 G2，未启动嵌入 JVM。静态缺口检查退出 0，记录四条警告。[G1 独立复核](../../build/tmp/audit-continued/g1-review.log#L38) · [CI 矩阵](../../build/tmp/audit-continued/gates/REPORT.md#L20)
- 两组隔离夹具复现了流量比对器的遗漏。坏行被丢弃，次连接 STATUS 差异未进入比对，第三端缺失和解码失败时仍退出 0。401 个不同的包只给出 `packets_with_diff=400`。代理产出的 `wire.bin` 以解帧 payload 为主，外层 VarInt 与原始压缩字节未逐字节留档。[独立复核](../../build/tmp/audit-continued/traffic-review.log) · [流量工具范围](../../build/tmp/audit-continued/gates/REPORT.md#L32)
- 默认存档目录保留 R1–R7 和 R9。R1、R6 有名为 Bukkit 的 diff，实际复用 Paper JAR。其他多轮缺对应动作包，R9 各端只见一条连接。R8、R10 缺档。因此三端十轮验收尚未完成。后续验收需要不同实现的第三端、按轮执行且明确断言的动作、所有连接的双向原始帧和可核对的完成条件。[既有流量普查](../../build/tmp/audit-continued/traffic-review.log#L12) · [十轮计划](../10轮流量比对验收计划.md)

优先处理玩家数据写回及加载依赖状态，再完成已有玩法和载荷的端到端行为。光照计算的 A/B 已复现性能回退。后续定位需要拆分单区块计算和网络发送成本。修复时应补上对应 G1 和流量门禁，避免用进程正常退出代替功能判定。容器持久化、工作台、熔炉、独立模组加载、真实模组跨命名区、商人逻辑、多人并发和 Linux 实机结果仍在验收范围外。[兼容续审](../../build/tmp/audit-continued/compat/REPORT.md) · [门禁续审](../../build/tmp/audit-continued/gates/REPORT.md)
