# Astrium 多版本适配

以 Mojang Java Edition 的正式发布为范围。读取清单时最新正式版是 26.4，从 1.12.2 起共有 53 个版本，包含所有正式补丁版。每一版独立校验客户端和服务端。 [Mojang 发布清单](https://piston-meta.mojang.com/mc/game/version_manifest_v2.json)

## 固定测试输入

使用 Python 3.11 或更新版本。以下命令建立完整版本清单，下载两端对照 JAR，并再次独立校验本地文件。每个版本的 launcher JSON 按官方 SHA-1 校验。下载和复核均核对官方长度与 SHA-1，复核工具还读取 JAR 内置的协议号与数据版本。也可以用重复的 `--version` 按需暂存。 [清单工具](catalog.py) · [复核工具](verify_references.py)

```powershell
python -B tools/minecraft-versions/catalog.py `
    --all --stage build/tmp/minecraft-versions/references `
    --output build/tmp/minecraft-versions/staged-release-catalog.json
python -B tools/minecraft-versions/verify_references.py `
    --catalog build/tmp/minecraft-versions/staged-release-catalog.json `
    --references build/tmp/minecraft-versions/references `
    --output build/tmp/minecraft-versions/reference-verification.json
```

53 个版本均保留已校验的官方 JAR 和版本元数据；这不等于每版均已运行 PLAY 验收。对已经执行的联机用例，按各用例报告记录 Java、实际使用的 Astrium 制品和存档校验信息。复测游戏行为时使用独立副本，不写入源存档；1.13 方块状态扁平化、1.18 高度扩展和 1.20.2 登录后配置阶段须分别保留同版本输入和证据。测试端点使用本机回环地址。

## 1.13 / protocol 393 ViaProxy 探针（预备）

`play393.py` 是独立的线协议诊断工具，不修改现有 340 探针。实现以 [ViaVersion 1.13 chunk serializer](https://raw.githubusercontent.com/ViaVersion/ViaVersion/deab6a0caca366c447be35a25f2b1b84703593d1/api/src/main/java/com/viaversion/viaversion/api/type/types/chunk/ChunkType1_13.java)、[1.13 section serializer](https://raw.githubusercontent.com/ViaVersion/ViaVersion/deab6a0caca366c447be35a25f2b1b84703593d1/api/src/main/java/com/viaversion/viaversion/api/type/types/chunk/ChunkSectionType1_13.java) 与 [393 protocol history](https://c4k3.github.io/wiki.vg/Protocol_History.html#1.10.1#1) 为参考；1.13 chunk 格式不含后续版本的 heightmap。运行前需要已启动两个不同回环端口的 ViaProxy 3.5.0 前端：两个前端均以 offline/no-auth 模式连接各自的 1.21.11 / 774 后端，其中一端是 Mojang 控制后端，另一端是 Astrium。先检查两端隔离副本与后端启动记录；本工具不会替你启动代理或服务端。Mojang 1.13 JAR 在本流程中用于核验固定身份，不会由该命令运行；官方 1.13 GUI 验收另列。

```powershell
$batch = 'build/tmp/minecraft-versions'
python -B tools/minecraft-versions/play393.py `
    --mojang-frontend 27891 --astrium-frontend 27892 --timeout 90 `
    --output "$batch/translated-393-wire-retest.json" `
    --via-jar 'J:/MC-chajian/build/minecraft-versions/translation/v3.5.0/1.21.11/ViaProxy-3.5.0.jar' `
    --java 'F:/JDK21/jdk-21.0.3+9/bin/java.exe' `
    --mojang-113-client-jar 'J:/MC-chajian/build/tmp/minecraft-versions/references/1.13/client.jar' `
    --mojang-113-server-jar 'J:/MC-chajian/build/tmp/minecraft-versions/references/1.13/server.jar'
```

报告的 evidence scope 是 `protocol-393 LOGIN+PLAY wire probe; not official GUI`。离线测试只使用 transcript 与构造帧，不能证明真实后端登录；双端运行脚本从指定的既有测试后端副本再复制隔离实例，将所有服务绑定到 `127.0.0.1`，启动 Mojang 1.21.11 控制端、Astrium、两个独立 ViaProxy，再并行探测。它保存制品哈希、源目录/世界清单、运行日志与探针 JSON，运行后停止临时进程；源目录保持不变才算安全完成。PLAY 判据要求 Join Game、teleport confirm、full chunk 的 1.13 方块状态解析、Keep Alive 往返以及发出移动后仍收到后续 Keep Alive；单凭该后续帧不证明服务端接受了坐标移动。此线协议验收不替代官方客户端 GUI 验收。

批量自动化双端验收示例（结果目录必须不存在；会完整复制两个指定的后端目录）：

```powershell
$batch = 'build/tmp/minecraft-versions'
python -B tools/minecraft-versions/run_play393_dual.py `
    --mojang-backend-source "$batch/translated-340-02/mojang_control/backend" `
    --astrium-backend-source "$batch/translated-340-02/astrium/backend" `
    --mojang-server-jar 'J:/MC-chajian/_testserver/cache/mojang_1.21.11.jar' `
    --java 'F:/JDK21/jdk-21.0.3+9/bin/java.exe' `
    --via-jar 'J:/MC-chajian/build/minecraft-versions/translation/v3.5.0/1.21.11/ViaProxy-3.5.0.jar' `
    --mojang-113-client-jar 'J:/MC-chajian/build/tmp/minecraft-versions/references/1.13/client.jar' `
    --mojang-113-server-jar 'J:/MC-chajian/build/tmp/minecraft-versions/references/1.13/server.jar' `
    --output-dir "$batch/translated-393-dual-01"
```

`run-report.json` 汇总服务构建哈希、源目录与源世界前后摘要、临时副本摘要、端口、进程清理和探针退出码；`probe-report.json` 保存两端逐包验证结果，`logs/` 保存启动日志。终端成功条件为两端 LOGIN/PLAY 探针返回成功且源内容未改变。该脚本运行本地 C++ Astrium 和 Mojang 1.21.11 服务端的副本，**不会运行官方 1.13 服务端/客户端**。

运行离线测试（不连接网络服务端）：

```powershell
python -B -m unittest discover -s tools/minecraft-versions -p 'test_play393.py'
python -B -m unittest discover -s tools/minecraft-versions -p 'test_viaproxy.py'
```

## 验收记录

| 记录项 | 验证内容 |
| --- | --- |
| 原版制品 | 官方版本元数据和两端 JAR 校验，核对目标 Java 版本 |
| AstriumClient 前置 | 官方客户端实际启动，模组加载、游戏刻回调及版本支持的 API 由测试模组验证 |
| 兼容联机 | 官方客户端经固定版本的协议转换端连接 AstriumCore，验证登录、实际地形、移动、心跳及交互 |
| 原生服务端 | 官方客户端直连同协议的 C++ 宿主，验证编码、世界行为、插件、写回及重启 |
| 原版差异 | 保存官方对照与 Astrium 的原始双向帧，分别记录语义与严格编码验证 |

## 批次验收进度

| 范围 | 已验证能力 | 证据 |
| --- | --- | --- |
| 1.12.2 至 26.4，53 个正式版 | 106 个官方 JAR 共 3,771,263,934 字节，长度和 SHA-1 全部通过 | [制品复核](../../build/tmp/minecraft-versions/reference-verification.json) |
| 同一批 53 个官方客户端 | 根据确切客户端制品选择启动和 tick 映射，逐版检查实际字节码调用链和前置转换 | [发布制品](<../../dist/agent.jar>) · [钩子矩阵](<../../build/tmp/minecraft-versions/client-hook-audit/lifecycle-hooks.csv>) · [前置回归](<../../tests/astrium-releases/run.py>) |
| 1.21.11 AstriumClient 共装 | Fabric 0.18.4、Forge 61.2.4、NeoForge 21.11.48 各自的正式加载器均完成前窗口检查；每条路径验证 11 个钩子及共享 API 类身份，在线联机和 HUD 渲染另行验收 | [共装验收与复现](<../../docs/AstriumClient-共装验收.md>) |
| 53 个正式版经 ViaProxy 到 1.21.11 | 涵盖 41 个协议号。逐协议实测状态和 Pong，后端保持同一 AstriumCore 774 实例 | [状态验收](../../build/tmp/minecraft-versions/release-status-01/report.json) |
| 1.12.2 原生 340 | 原版 GUI 与外部模组直连 C++ 监听器，核对旁观模式、真实存档区块、位置确认、心跳和存档哈希 | [GUI 验收](../../build/tmp/minecraft-versions/native-340-gui-05/result.json) · [协议探针](../../build/tmp/minecraft-versions/native-340-wire-02/result.json) |
| 1.12.2 经 ViaProxy 到 1.21.11 | 340 协议探针在 Mojang、Astrium 两端均完成登录、区块接收、位置确认和心跳 | [配对报告](../../build/tmp/minecraft-versions/translated-340-02/report.json) |
| 1.13 / protocol 393 探针 | 已新增独立的 LOGIN/PLAY 线协议探针、393 区块解析及离线 transcript 测试；这只证明解析器和测试替身的预期行为，不表示真实代理/后端或官方 GUI 验收已通过。探针还会校验 Mojang 1.13 JAR 与 ViaProxy 3.5.0 身份，并从 pin 制品确认 1.13→393 映射 | [探针与离线测试](play393.py) · [测试](test_play393.py) |
| 1.21.11 原生 774 | 保留官方客户端到 Astrium、Paper、CraftBukkit 的双向帧及回声记录；用支持 778 的同一构建复验双客户端 PLAY、区块与玩家保存，默认监听仍拒绝 340/778 登录 | [三端验收](<../../docs/10轮三端流量验收记录.md>) · [回声验收](<../../tests/astrium-echo/README.md>) · [同构建 774 对照](<../../build/tmp/server-play-bench/native-778-774-regression-01/summary.json>) · [默认端口分流](<../../build/tmp/server-play-bench/native-778-774-gate-01/astrium/result.json>) |
| 26.4 官方客户端对 Mojang | Java 25 原版客户端加载外部模组后加入 Mojang；C++ 登录、配置、PLAY 与地形编码各有原版编解码器复核 | [Mojang GUI](../../build/tmp/minecraft-versions/official-26-4-gui-04/result.json) · [778 登录](../../native/tests/modern778_verify.py) · [778 配置](../../native/tests/modern778_config_verify.py) · [778 PLAY](../../native/tests/modern778_play_verify.py) |
| 26.4 原生 778，超平坦 | 官方客户端不经 ViaProxy 直连，实读 5×5 存档区块；旁观、移动、心跳、正常退出及全部 29 个源世界文件哈希验证通过 | [GUI 验收](<../../build/tmp/minecraft-versions/native-778-direct-02/result.json>) · [宿主退出](<../../build/tmp/minecraft-versions/native-778-direct-host-02/result.json>) · [普通地形版构建的超平坦回归](<../../build/tmp/minecraft-versions/native-778-flat-regression-03/result.json>) |
| 26.4 原生 778，普通主世界 | 官方客户端直连，实读出生点 5×5；逐格对照 25 个实发区块，核对方块状态、逐格群系、高度图、光照和两种方块实体；30 个源存档文件哈希不变 | [GUI 验收](<../../build/tmp/minecraft-versions/native-778-direct-natural-01/result.json>) · [原版逐格对照](<../../build/tmp/minecraft-versions/natural-778-stock-verify/native-778-natural-wire-01.txt#L3-L29>) · [关服与存档哈希](<../../build/tmp/minecraft-versions/native-778-direct-natural-01-host/result.json>) |
| 26.4 原生 778，有界动态窗口 | 显式开启后只加载、卸载视野差集。28 次线协议切换及往返通过；现已用官方 GUI 测试夹具完成半径 5 的出程、回程、七个批次确认及干净退出 | [线协议往返](<../../build/tmp/minecraft-versions/native-778-roam-wire-A02/result.json#L5089-L5108>) · [原版区块对照](<../../build/tmp/minecraft-versions/native-778-roam-wire-A02/stock-comparison.log#L131>) · [官方 GUI 往返](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/result.json>) · [宿主退出和 30 个存档哈希](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03-host/result.json>) · [客户端键控事件](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/control/input.txt>) · [鼠标隔离校验](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/mouse-proof.json>) |
| 26.4 原生 778，独立只读旁观会话 | 默认仍为 1；显式开启可同时接入最多 4 路。双会话分别控制移动和区块批次，满员拒绝、断开补位及共享缓存均有线协议证据 | [双会话隔离](<../../build/tmp/minecraft-versions/native-778-sessions-test-cap2-01/result.json>) · [四会话上限](<../../build/tmp/minecraft-versions/native-778-preview-r24-cap4-01/result.json>) |

1.12.2 的原生 C++ 入口当前是回环地址上的单人只读旁观预览。它要求存档有完整的出生点区块范围，源世界保持原样。1.12.2 的一次原始抓包记录了约 `0.512` 格客户端输入位移和匹配心跳。另一轮完整退出的抓包证明登录、区块和心跳，记录位移为 `0.0`。 [有位移抓包](../../build/tmp/minecraft-versions/native-340-gui-03/frames.jsonl) · [完整退出抓包](../../build/tmp/minecraft-versions/native-340-gui-05/result.json)

26.4 的状态探针已通过。首次官方 GUI 经 ViaProxy 连接 AstriumCore 时，1.21.11 后端在客户端未命中核心包的情况下只发了 3 个注册表，导致客户端配置失败。修复后后端在 `core=no` 分支发送 23 个注册表 / 371 个带完整 NBT 的条目与 602 个标签；相同路线复测已进 PLAY，服务端接受客户端位置和心跳，客户端插件收到 `CLIENT_START` 和 `CLIENT_TICK`，源世界哈希未变。这是协议转换接入，不是原生 26.4 或完整玩法验收。 [首次失败日志](../../build/tmp/minecraft-versions/translated-778-gui-01/client.log#L136) · [修复后注册表日志](../../build/tmp/minecraft-versions/translated-778-gui-02/server.log#L79) · [复测结果](../../build/tmp/minecraft-versions/translated-778-gui-02/result.json)

## 26.4 原生只读旁观预览

使用 `DataVersion=5136`、仅启用 `vanilla` 数据包的 26.4 主世界存档。支持已验证的超平坦预设，以及 `minecraft:noise` / `minecraft:overworld` 默认主世界预设。出生点周围必须有完整、已点亮的 5×5 区块。不能读取的区块或不支持的数据会在监听前拒绝启动，不用空气或默认群系代填。两种模式都需要由固定 Mojang 制品生成的 [CONFIG 注册表](<../../native/tests/modern778_registry_reference.md>)；普通地形还要求同目录下的 `terrain-778.tsv`，使用 [状态表生成器](<../../native/tests/modern778_terrain_registry_generate.py>) 生成，含 37,840 个方块状态、68 个群系，启动时校验长度和 SHA-256。超平坦不需要这张表。

在 Bash（Windows 可用 Git Bash）中启动，直接把宿主的标准输出和错误输出写入同一个日志，供 GUI 验收脚本读取：

```bash
batch=build/tmp/minecraft-versions
build/native/msvc-x64-rel/mcchajian_host.exe \
    --modern-world "$batch/official-26-4-gui-04/server/world" \
    --modern-registry "$batch/registry-778" \
    --net-port 26937 --hold-seconds 120 > "$batch/native-778-preview.log" 2>&1
```

监听固定在 `127.0.0.1`，只允许一个离线旁观会话。保持监听运行，在另一个终端执行以下命令；输出目录名须未使用，测试会启动官方 GUI 并向该窗口发一次短按键。协议回归会自行启动另一监听，不需要 GUI。

```powershell
$batch = 'build/tmp/minecraft-versions'
$world = "$batch/official-26-4-gui-04/server/world"
python -B tools/minecraft-versions/native_778_client.py --port 26937 `
    --output native-778-direct-retest --native-log "$batch/native-778-preview.log" --world $world
python -B tools/minecraft-versions/test_native_778.py `
    --host build/native/msvc-x64-rel/mcchajian_host.exe --world $world `
    --registry "$batch/registry-778" --output "$batch/native-778-wire-retest" --port 26939
```

- **官方客户端直连：** 首轮客户端确认了区块批次、传送及心跳，但没有识别为旁观者。[原版客户端字节码](<../../build/tmp/minecraft-versions/native-778-direct-01/client-bytecode.txt#L29-L49>) 表明本地玩家从 Player Info 查询模式，仅设置 PLAY Login 不够。补发与 Login Success 同一 UUID 的旁观者条目后，未放宽验收条件：[复测](<../../build/tmp/minecraft-versions/native-778-direct-02/result.json>) 实读 25 个区块，检查移动前后的基岩、泥土、草方块和空气，实际移动 `0.276589` 格，客户端坐标与宿主接受值相同，心跳 `id=1` 匹配。客户端和宿主均正常退出，[29 个存档文件哈希不变](<../../build/tmp/minecraft-versions/native-778-direct-host-02/result.json>)。
- **协议与启动回归：** [同一宿主和 DLL 的记录](<../../build/tmp/minecraft-versions/native-778-wire-02/result.json>) 证明精确匹配核心包的 `74,796 B` 和不匹配时完整 NBT 的 `274,824 B` 都与固定参考逐字节一致，两路都发送真实 5×5 区块及本地玩家信息。另验证状态/Pong、340/774 登录拒绝、第二连接拒绝、断线释放名额，以及监听前拒绝非回环绑定、开启在线认证、世界写入选项与等长损坏的注册表。
- **普通主世界：** 原版 Mojang 26.4 生成的种子 `1234567890` 存档，关闭结构生成，出生点 `(0, 71, 0)`。对监听器实发的 25 个区块帧（共 `1,952,868 B`），原版编解码器逐格核对了 600 个区段、`2,457,600` 个方块状态、`2,457,600` 个逐格群系、`19,200` 个高度值和 `5,324,800` 个光照值。核对宝箱无初始同步标签，刷怪笼保留 `SpawnData` 和计时字段但不发送存档专用字段。此处比较的是光照值，不要求掩码字节相同。官方客户端直连后读到了同一个旧版 4×4×4 采样格里的 `lush_caves` 与 `jungle`，还核对了横放橡木原木、宝箱和刷怪笼。实际移动 `0.276756914` 格，坐标与宿主一致，心跳 `id=1` 匹配，关服前后 30 个存档文件哈希一致。[原版夹具](<../../build/tmp/minecraft-versions/official-26-4-natural-04/generation.json>) · [协议回归与帧哈希](<../../build/tmp/minecraft-versions/native-778-natural-wire-01/result.json>) · [逐区块对照](<../../build/tmp/minecraft-versions/natural-778-stock-verify/native-778-natural-wire-01.txt>) · [直连观测](<../../build/tmp/minecraft-versions/native-778-direct-natural-01/result.json>) · [关服哈希](<../../build/tmp/minecraft-versions/native-778-direct-natural-01-host/result.json>)
- **同构建回归：** 超平坦官方客户端仍可直连，29 个存档文件哈希不变；同一超平坦区块在普通区域文件和偏移 36 MiB 的区域文件中编码结果逐字节相同。774 两端各有两名官方客户端，每人完成两次跨区，区块范围、地形及玩家保存通过，母本未变。默认 774 监听器仍拒绝 340、778 登录；独立 778 预览仍拒绝 340、774 登录。[超平坦复验](<../../build/tmp/minecraft-versions/native-778-direct-flat-03-host/result.json>) · [超平坦独立测试](<../../native/tests/modern778_world_verify.py>) · [774 双客户端配对](<../../build/tmp/server-play-bench/native-778-natural-774-regression-01/summary.json>) · [构建指纹与默认端口分流](<../../build/tmp/minecraft-versions/native-778-natural-774-gate-01/result.json>)
- **适用范围：** 默认仍为回环地址上的单会话离线只读旁观预览。普通地形仅验证 26.4 默认主世界存档，方块实体仅支持已对照的宝箱和刷怪笼。不同会话共用地形，不同步玩家实体；区块生成、实体模拟、生存玩法、存档写回和插件不在此模式内。预览不进入默认 774 的玩家注册、世界保存或插件生命周期。

### 并发只读旁观会话（显式启用）

在 26.4 预览启动命令后加 `--modern-preview-sessions 2`。接受 `1..4`，缺省为 `1`；如果还指定普通 `max-players`，生效值必须与预览上限一致，普通人数配置不会单独开启并发。LOGIN/CONFIG 预留名额，首批区块发完才计入 STATUS 在线数；STATUS 与 PLAY Login 都报告同一上限。每个连接的坐标、区块窗口、心跳和批次确认独立，断开只释放自己的名额。仍只绑定 `127.0.0.1`，不启用在线认证、存档写入、模组或插件。

- **默认不回退：** LOGIN、CONFIG、PLAY 期间的满员拒绝和 PLAY Login 完整帧与改动前逐字节一致。默认单会话的 30 个不同区块帧、60 次收件及 14 个原版对照控制帧均通过。[旧宿主基线](<../../build/tmp/minecraft-versions/native-778-sessions-test-baseline-02/result.json>) · [新宿主默认回归](<../../build/tmp/minecraft-versions/native-778-sessions-test-candidate-single-01/result.json>)
- **双会话隔离：** 在线人数随两路进入 PLAY 从 0 到 1、2；额满拒绝第三路，失败的 CONFIG 和带未确认批次的断开都能回收名额。A 或补位会话 C 的确认不能推进 B 的批次。112 次区块收件中有 57 个不同帧，55 次重复发送逐字节相同；57 个区块和 45 个控制帧通过 Mojang 26.4 对照。[双会话记录](<../../build/tmp/minecraft-versions/native-778-sessions-test-cap2-01/result.json>) · [原版对照](<../../build/tmp/minecraft-versions/native-778-sessions-test-cap2-01/stock-comparison.log>)
- **四会话上限与共享：** 五路近同时发起登录，四路成功进入 PLAY，第五路收到满员断开，退出后可补位。五次入场共收到 125 个首屏区块帧，与已对照的 25 个区块逐字节一致。半径 5 下，1、2、4 会话上限的宿主都记录同一份 225 区块缓存，保留编码帧和索引容量 `18,403,963 B`；这不是整进程 RSS、提交量或最终压测结果。各次会话验收正常关服，源存档及副本各 30 个文件 SHA-256 不变。[四会话与缓存记录](<../../build/tmp/minecraft-versions/native-778-preview-r24-cap4-01/result.json>) · [四会话复验脚本](<../../build/tmp/minecraft-versions/run_778_preview_cap4_r24_01.py>)
- **同构建回归：** 非法上限、缺少预览参数、冲突配置、非回环绑定、在线认证和插件选项均被拒绝；固定或漫游模式的超平坦首屏 25 帧与旧构建一致。默认路径复验 28 次区块窗口切换与 122 个区块；超时探针在 `15.141 s` 断开未确认批次，随后能正常重连。默认 1.21.11 监听的状态、Pong、340/778 登录拒绝保持不变。[构建指纹](<../../build/tmp/minecraft-versions/native-778-preview-r24-candidate-01/candidate.sha256>) · [启动回归](<../../build/tmp/minecraft-versions/native-778-preview-r24-startup-01/result.json>) · [完整漫游回归](<../../build/tmp/minecraft-versions/native-778-preview-r24-roam-01/result.json>) · [批次超时](<../../build/tmp/minecraft-versions/native-778-preview-r24-deadline-01/result.json>) · [默认 774 协议门禁](<../../build/tmp/minecraft-versions/native-778-preview-r24-774-gate-01/result.json>)

复现使用已校验的官方存档、空闲回环端口和新输出目录；`single` 不传并发开关。并发本轮由线协议探针验证，未验证多个图形客户端或玩家彼此可见。

```powershell
$batch = 'build/tmp/minecraft-versions'
$hostExe = "$batch/native-778-preview-r24-candidate-01/mcchajian_host.exe"
$sha = '5acd2149b3ade0fc42a01162f9c033d38ca6d799de3d153b81a6827664efea17'
python -B tools/minecraft-versions/test_native_778_sessions.py `
    --scenario single --host $hostExe --expect-host-sha256 $sha --port 45681 `
    --output "$batch/native-778-sessions-test-single-retest"
python -B tools/minecraft-versions/test_native_778_sessions.py `
    --scenario cap2 --host $hostExe --expect-host-sha256 $sha --port 45680 `
    --output "$batch/native-778-sessions-test-cap2-retest"
```

### 有界动态区块窗口（显式启用）

在预览启动命令上加 `--modern-roam-radius 5`。参数为 `0..5` 个区块，缺省或 `0` 保留固定窗口。视野始终是以当前中心为基准的 5×5，中心最多在出生区块周围 `±R` 移动，启动时必须能读取完整的 `(2×(R+2)+1)²` 个区块。缺少外围区块会在监听前报出坐标，不会读空块或悄悄降级。启动时编码并共享不可变帧，联机时不读盘；跨相邻中心只发送差集，轴向新增/卸载各 5 个，斜向各 9 个。一次只等待一个批次确认；越界或跳过相邻中心时校正回上一次接受的位置。

- **线协议：** 28 次窗口切换，覆盖正负坐标、斜向、往返、确认限流、越界校正和重连。243 个中心/卸载控制帧与 Mojang 编码逐字节一致；122 个真实区块经原版解码，核对 `11,993,088` 个方块状态及同样数量的逐格群系，并验证高度、光照和方块实体。另一次实测客户端照常回心跳、但不确认跨区批次，服务端在 `15.015 s` 后断开连接，随后重连、跨区均成功，没有继承旧会话积压的移动。各次线协议验收后 30 个源存档文件哈希不变。[线协议结果](<../../build/tmp/minecraft-versions/native-778-roam-wire-A02/result.json>) · [原版逐区块对照](<../../build/tmp/minecraft-versions/native-778-roam-wire-A02/stock-comparison.log#L131>) · [批次超时和重连](<../../build/tmp/minecraft-versions/native-778-roam-deadline-01/result.json#L1-L11>)
- **官方客户端：** 已用库存 26.4 游戏刻及 `KeyMapping` 输入完成 `(0,0) → (0,1) → (0,2) → (0,3) → (0,2) → (0,1) → (0,0)` 的实际出程和回程；七个窗口均完成批次确认，每站库存缓存都是 25 个区块，路线外 `(0,16,48)` 的花岗岩与繁茂洞穴群系同存档相符。宿主确认的 206 个移动位置均与官方追踪对应；原版客户端和宿主均正常退出，30 个源世界文件哈希保持不变。此轮的驱动 tick 均在窗口 active 时记录；尚未声称已完成后台失焦条件的 GUI 测试。[完整 GUI 结果](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/result.json>) · [宿主退出与存档哈希](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03-host/result.json>) · [输入阶段记录](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/control/input.txt>) · [早期真实按键出程记录](<../../build/tmp/minecraft-versions/native-778-direct-roam-01/outbound-replay.json#L349-L382>)
- **缓存与回归：** 半径 5 的参考世界缓存 225 个区块，保留的编码帧和索引容量约 `17.6 MiB`，上限 `32 MiB`（不含独立 Anvil 缓存和进程其他内存，不是 RSS 或整服压测结果）。缺块副本仍可启动固定模式，超平坦的 25 个首屏帧与上一轮逐字节一致。同一 Release 的默认 774 状态/Pong 正常，仍拒绝 340、778 登录。[启动和超平坦回归](<../../build/tmp/minecraft-versions/native-778-roam-startup-01/result.json>) · [构建指纹和 774 分流](<../../build/tmp/minecraft-versions/native-778-roam-774-gate-01/result.json>)

线协议可独立复验，无需 GUI。普通真实按键路径仍要求测试桌面保持前台；脚本化回程使用官方 26.4 `KeyMapping` 送入逐刻正常移动路径，不调用 Win32 键盘输入，并对固定官方 `MouseHandler` 鼠标转向调用做测试专用、逐字节校验的局部隔离。两个 GUI 命令均使用新输出目录和空闲回环端口：

```powershell
$batch = 'build/tmp/minecraft-versions'
$hostExe = 'build/native/msvc-x64-rel/mcchajian_host.exe'
$world = "$batch/official-26-4-natural-04/server/world"
$registry = "$batch/native-778-natural-wire-01/registry"
python -B tools/minecraft-versions/test_native_778_roam.py `
    --host $hostExe --world $world --registry $registry `
    --output "$batch/native-778-roam-wire-retest" --port 27183 --fixed-port 27184
# 测试专用焦点独立脚本键控；输出目录与端口应使用新的空值
python -B tools/minecraft-versions/run_native_778_client.py `
    --host $hostExe --world $world --registry $registry `
    --port 27187 --output native-778-direct-roam-script-retest --natural --roam --scripted-roam

# 或者保留原始真实键盘路径（需桌面前台）
python -B tools/minecraft-versions/run_native_778_client.py `
    --host $hostExe --world $world --registry $registry `
    --port 26979 --output native-778-direct-roam-04 --natural --roam
```

### 固定窗口的普通地形复现

已有经过校验的 26.4 参考 JAR、注册表和存档；输出目录名需未使用。

```powershell
$batch = 'build/tmp/minecraft-versions'
$hostExe = 'build/native/msvc-x64-rel/mcchajian_host.exe'
$world = "$batch/official-26-4-natural-04/server/world"
$wire = "$batch/native-778-natural-wire-retest"
python -B native/tests/modern778_terrain_registry_generate.py
python -B tools/minecraft-versions/test_native_778.py `
    --host $hostExe --world $world --registry "$batch/registry-778" `
    --terrain-table "$batch/terrain-registry-778/terrain-778.tsv" `
    --output $wire --port 26953 --capture-chunks
python -B native/tests/modern778_natural_verify.py "$wire/frames"
python -B tools/minecraft-versions/run_native_778_client.py `
    --host $hostExe --world $world --registry "$wire/registry" `
    --port 26954 --output native-778-direct-natural-retest --natural
```

版本钩子审计及前置回归：

```powershell
$batch = 'build/tmp/minecraft-versions'
python -B tools/minecraft-versions/lifecycle_audit.py `
    --catalog "$batch/staged-release-catalog.json" --references "$batch/references" `
    --javap "$batch/runtime-25/bin/javap.exe" --output "$batch/client-hook-audit"
python -B tests/astrium-releases/run.py `
    --references "$batch/references" --audit "$batch/client-hook-audit/lifecycle-hooks.json" `
    --asm _env/apache-maven-3.10.2/lib/asm-9.11.1.jar
```

```powershell
build/native/msvc-x64-rel/mcchajian_host.exe `
    --legacy-world <1.12.2存档目录> --net-port 25572 --hold-seconds 120
```
