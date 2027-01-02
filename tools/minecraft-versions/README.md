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

53 个版本均保留已校验的官方 JAR 和版本元数据。下文分别记录制品核验、经 ViaProxy 的逐版线协议进服和原生直连预览。Python 探针使用指定 Java 版的协议号和包格式，实际客户端 GUI 证据单独列出。每次运行使用独立存档副本，测试端点只绑定本机回环地址。

## 1.13 / protocol 393 双后端 ViaProxy 探针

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
python -B -m unittest discover -s tools/minecraft-versions -p 'test_release_play.py'
```

## 1.12.2 至 26.4 逐版 PLAY 矩阵

`run_release_play.py` 启动隔离的 AstriumCore 774 和 ViaProxy 3.5.0。每个版本都新建一次 STATUS/Pong 连接和一次 LOGIN/PLAY 连接。同协议的补丁版也各有独立用户名、连接编号、双向记录和玩家存档。1.20.2 起只在 CONFIG 发送客户端设置。测试要求解析出生点附近的完整地形、确认传送、移动、回发两个不同的心跳，再收到本人的 `/list` 回复。断开后核对宿主统计、玩家 UUID 和玩家数据根级 Pos。探针支持已验证的 774 超平坦固定世界，出生点须在旧版视野内。

```powershell
$batch = 'build/tmp/minecraft-versions'
$out = "$batch/release-play-01"
$java = 'F:/JDK21/jdk-21.0.3+9/bin/java.exe'
$via = 'J:/MC-chajian/build/minecraft-versions/translation/v3.5.0/1.21.11/ViaProxy-3.5.0.jar'
python -B tools/minecraft-versions/run_release_play.py `
    --catalog "$batch/staged-release-catalog.json" --references "$batch/references" `
    --java $java --via-jar $via --world "$batch/translated-340-02/astrium/backend/world" `
    --native-views --out $out
python -B tools/minecraft-versions/replay_release_play.py `
    --catalog "$batch/staged-release-catalog.json" --java $java --via-jar $via `
    --run $out --all --native-views --output "$out/replay.json"
```

首次运行提供 `--references`，检查全量 JAR。开发复测可改用 `--reference-report <已核验的 reference-verification.json>`，报告会标记复用记录。重复 `--release 1.13 --release 1.13.1` 只跑选定条目，离线重放子集时省略 `--all`。`--native-views` 额外直连同一 774 宿主，核对 CONFIG 前后发送、最后值生效、距离上下限、重连回退、PLAY 视距变化的逐区块加载与卸载集合。完整记录见[版本覆盖审计](../../docs/audits/2026-12-29-version-coverage.md)。

## 普通可写世界的直连矩阵

普通宿主默认仍只接受 1.21.11（774）。下面的脚本只在回环地址启动隔离的离线服务，复制输入的 774 超平坦世界，在副本上实际保存玩家、方块和箱子。每一份适配表都有独立摘要，不能跨协议复用。运行前准备表中涉及的各版本原版服务端 JAR 和 26.x 客户端 JAR，放入本机 `references/<版本>/` 下。脚本不下载依赖。

```powershell
$batch = 'build/tmp/minecraft-versions'
$tools = 'tools/minecraft-versions'
$exe = 'build/native/msvc-x64-rel/mcchajian_host.exe'
$java = 'F:/JDK21/jdk-21.0.3+9/bin/java.exe'
$java25 = "$batch/runtime-25/bin/java.exe"
$world = "$batch/translated-340-02/astrium/backend/world"
$common = @('--java', $java, '--java25', $java25, '--references', "$batch/references")
$run = "$batch/direct-matrix"
python -u -B "$tools/run_native_matrix.py" @common --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --world $world --out $run --minimum 755 --full
python -u -B "$tools/run_native_matrix.py" @common --replay $run --out "$batch/direct-replay" --minimum 755 --full
```

- `--minimum 755` 选择 1.17 到 26.4 的 35 个发行版，横跨 24 个协议。测试会给前 27 个账号分配一个共享箱，再为剩余账号放置第二个箱子。每个账号存入不同数量的下界之星，重启后改用其他协议取回。检查包括箱内所有邻近槽位、区块文件和每位玩家的背包。
- `--minimum 756` 从 1.17.1 开始，共 34 版。使用 `--minimum 757` 可验证从 1.18 开始的 33 个版本。
- `--minimum 758` 从 1.18.2 开始，共 31 版。
- `--minimum 759` 从 1.19 开始，共 30 版。
- `--minimum 760` 从 1.19.1 开始，共 29 版。
- `--minimum 761` 从 1.19.3 开始，共 27 版。`--minimum 762` 从 1.19.4 开始，共 26 版。`--minimum 763` 从 1.20 开始，共 25 版。省略该参数会覆盖当前所有可写适配器。
- `--minimum 764` 选择 1.20.2 到 26.4，共 23 个发行版。`--minimum 765` 选择 1.20.3 到 26.4，共 22 个发行版。`--minimum 766` 选择 1.20.5 到 26.4，共 20 个发行版。`--minimum 767` 选择 1.21 到 26.4，共 18 个发行版。`--minimum 768` 可复现 16 版报告，`--minimum 769` 可复现 14 版报告，`--minimum 773` 可复现最先接入的九个版本。
- 初次运行生成 `$run/tables/native<协议>-tables`。之后可用 `--tables "$run/tables"` 复用。每次使用新输出目录。脚本串行运行 JVM，先验证拒绝危险存档，再做两轮各版本背包合成、停服、切换协议和重登。第二轮还检查可疑炖菜组件在存档和网络中的效果与持续时间。
- `--full` 追加工作台和共享箱实测、各协议的启动拒绝、三轮世界读写与三人同时在线。`--replay` 不启动宿主，只读取已完成的 PLAY 转录和存档，复核原始 JAR 的包编解码。每个适配发行版独立读取对应原版类库，普通 774 对照使用协议脚本复核。现场拒绝启动用例只在实机阶段执行。
- 如使用不同构建目录，可增加 `--deps-cp <依赖清单>`，并替换示例中的宿主、Java 类目录和未改动测试世界。切勿把先前运行的 `server/world` 副本用作下一次的输入。

## 1.16 至 1.16.5 的专用 256 格世界

协议 735、736、751、753、754 的主世界只有 16 节，无法无损表示普通 774 主世界的 24 节。专用入口另建可写的四层平坦世界，方块范围是 Y=0 到 255，出生点为 (8.5, 4, 8.5)。它使用 AstriumCore 自有的带标记存档格式，不导入现有原版 1.16 存档，也不裁掉现代世界的任何一节。它不参与上面的普通世界矩阵。

将 1.16、1.16.1、1.16.2、1.16.3、1.16.4、1.16.5、1.21.11 的本地原版服务端 JAR 放到 `$refs/<版本>/server.jar`，用 JDK 21 生成固定表。每个表目录和测试输出目录都应使用新路径。

```powershell
$tables = "$run/tables"
foreach ($p in 735, 736, 751, 753, 754) {
    python tools/minecraft-versions/generate_native773.py --protocol $p --references $refs --java $java21 --out "$tables/native$p-tables"
}
$classic = 'tools/minecraft-versions/run_classic754.py'
$fixture = @('--host',$hostExe,'--classes',$classes,'--demo',$demo,'--deps-cp',$deps,'--references',$refs,'--java',$java21)
python $classic @fixture --family $tables --out $result
python $classic @fixture --family $tables --events --out $resultWithPlugin
python $classic @fixture --tables "$tables/native754-tables" --out $single754
```

手工启动示例使用 `--net-port 25565 --bind-ip 127.0.0.1 --hold-seconds 300 --compat-735 <735表目录> --compat-736 <736表目录> --compat-751 <751表目录> --compat-753 <753表目录> --compat-754 <754表目录> --new-world-754 <新目录>`。再次启动把 `--new-world-754` 改为 `--open-world-754` 并使用同一路径。目录参数沿用最初的存档格式名，五个 `--compat-` 选项可任选一个或组合。只接受本地离线的已启用协议，不能同时打开普通世界、其他协议、模组或替换注册表的数据包。普通 Paper 插件使用现有 `--plugins` 参数。

宿主在创建或打开世界前分别校验各协议适配表，然后独占一次 `.astrium-flat-754`，检查 level.dat、区块坐标、16 节的编号、方块实体和计划刻高度。标记缺失或存档结构不符会拒绝启动。六个发行版均有 859 条配方，其中 785 条有对应的 774 配方展示。未映射物品或世界状态仍可导致拒绝。未验证其他地形、维度或全部生存流程。

1.16 及 1.16.1 在登录时发送四条维度定义，单独按资源名指定维度。区块使用 1,024 个整数表示群系，由原版的 79 种静态群系校验。其适配表覆盖 17,104 个可逆方块状态、144 个标签和 43 个参数解析器。铁链只能竖直，灯笼与灵魂灯笼不能含水。1.16.2 至 1.16.5 使用 83 个动态条目、17,112 个可逆方块状态、147 个标签和 44 个参数解析器。

2027-01-02 复验用两名协议机器人在七份独立新世界各运行两次。分别验证单协议开服、双协议同服、全五协议启用，以及同一玩家由 1.16 换用 1.16.2、由 1.16.1 换用 1.16.4 等存档交接。每轮共 14 次启动、28 次入服、17 种错误启动、14 次并发占用拒绝、83 次未启用协议登录拒绝。

客户端核对区块和光照、传送确认、心跳、其他玩家的 UUID、相对移动和主副手挥动。创造模式实测放置和破坏、等值堆栈换位、16 位交易号回绕、重复交易拒绝、跨端箱子读写和重启后找回 3 颗钻石。生存模式用木镐挖石头，先检查没有开始就结束及过早结束均失败，再等足破坏时间，确认双方看到空气并且耐久损耗从 0 变成 1。Y=0、255 可写，Y=-1、256 越界编辑被拒。两位玩家在 Y=-1 与 270 保存位置，重启后保留原坐标并回到出生点。插件场景另核对 Java 高度、方块和群系更新、拒绝越界事件与出生点改写。 1.16 和 1.16.1 的配方设置一次上传四组布尔值，服务端下发只含前两组。每个玩家设置不同的值，测试验证存盘八个标志和重启后客户端读到的相应字段。

| 运行 | 1.16 帧 | 1.16.1 帧 | 1.16.2 帧 | 1.16.3 帧 | 1.16.4 帧 | 1.16.5 帧 | 区块 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| [五协议](../../build/tmp/continuation/versions/acceptance-735/dedicated/report.json) | 1,441 | 1,319 | 1,238 | 1,138 | 631 | 633 | 1,372 |
| [五协议和 Paper 高度探针](../../build/tmp/continuation/versions/acceptance-735/events/report.json) | 1,481 | 1,349 | 1,272 | 1,163 | 646 | 640 | 1,387 |

六个发行版的原版服务端编解码器分别逐包复读，核对区块状态、标签成员、命令树和进度条件。1.16 服务端不含客户端专用区块节读取器，节调色板由测试按原版方块注册表逐格核对。同批另测六版 24 次丢弃确认、36 次交易成交、14 次信标选择和包含锁及插件数据的潜影盒跨版读写。上述额外录制中，五组合法操作原版共复读 6,701 帧，另有 42 次非法创造写入均核实原槽保留，不把这些非法包计入原版复读。

## 1.16.2 至 26.4 的原生交易

使用前一节已生成的 `native735-tables`、`native736-tables`、`native751-tables`、`native753-tables`、`native754-tables` 和普通世界矩阵的其余适配表，统一放到 `$run/tables`。录制使用原生协议机器人、公开 Paper API 测试插件和本机回环宿主。1.16.x 各发行版共用独立低高度世界，755 至 778 共用普通世界副本。输入世界、宿主和 JDK 的路径沿用上面的普通世界矩阵示例。

```powershell
$test = 'tools/server-bench/merchant_compat_probe.py'
python -B -u $test @common --all-releases --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --world $world --deps-cp tools/codegen/deps-cp.txt `
    --tables "$run/tables" --out "$batch/merchant-live"
python -B -u $test @common --all-releases --readback "$batch/merchant-live" --out "$batch/merchant-stock"
```

每个客户端先打开普通交易菜单，再用副手与在场图书管理员交易。另一位玩家尝试抢占同一村民，插件检查交易者身份。玩家用绿宝石和普通书换取修补 I 附魔书，再买入带有 17 点损伤的锋利 II 钻石剑并将它卖回。普通菜单前两笔分别收取 8 和 4 颗绿宝石，村庄英雄状态下分别收取 6 和 3 颗。测试逐笔核对报价、付款、取消后恢复、库存耗尽、交易次数及村民经验。停服后检查每份玩家存档，确认剩余 7 颗绿宝石、2 本书、2 颗钻石及 1 本修补 I 附魔书。

2027-01-02 完整验收覆盖 39 个发行版、27 个协议。两组各自核对村民网络身份和持久化 UUID，共 234 次成交、224 次取消或拒绝、39 次争用。39 份玩家存档均通过核对。对应版本的原版服务端 JAR 逐包复读 11,166 帧、1,911 个区块和 44,296 个区段。755 至 769 有 218 次点击预测的变更槽位映射在原版写回时发生排序变化，相同槽位的原始字节、头部与光标数据均相等。1.16.x 另有 212 次旧包重编码差异，按对应包的区块、注册表、命令等语义校验。

751、753、754 使用带交易号的确认包，已验证取消、断货为负确认且成交为正确认。756 起另测过期窗口版本。751 至 769 的受测协议实测 250 次非空点击预测，涵盖普通堆栈、附魔和损伤。旧版的完整预测没有可移植的组件哈希，适配器只读取受支持的类型和长度，按服务端状态重新计算。未识别的附加数据仍可导致拒绝。创意物品写入继续执行各协议原有规则。此次验收不覆盖任意插件配方、完整交易生态或图形界面。

## 1.16.2 至 26.4 的信标菜单

```powershell
$beacon = 'tools/server-bench/beacon_compat_probe.py'
python -B -u $beacon @common --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --world $world --deps-cp tools/codegen/deps-cp.txt `
    --tables "$run/tables" --out "$batch/beacon"
python -B -u $beacon @common --readback "$batch/beacon" --out "$batch/beacon-replay"
```

使用与交易探针相同的协议表。1.16.x 使用独立的 256 格高世界，其他版本使用普通世界副本。每组由同一 UUID 的生存模式管理员搭建跨四个区块的四层金字塔，通过测试插件取得一颗钻石。机器人打开信标并快速移入付款物，插件第一次取消选择，核对钻石仍在付款槽、效果未变。第二次确认后扣款，轮换选择速度 II、急迫 I 和力量加生命恢复。每次换版重新登录和每组最后的冷启动都检查初始区块里的效果、玩家位置与空物品栏。

[2027-01-02 信标实测](../../build/tmp/continuation/versions/acceptance-beacon/all/report.json)覆盖 39 个发行版、27 个协议、41 次会话、82 次选择，包含 5 次 1.16.x 交易号确认。原版服务端 JAR 复读 6,651 帧、2,009 个区块和 46,256 个区段。1.16.x 同时检查更新包的外层坐标和方块实体 NBT 坐标，原版键排序差异按有类型的完整 NBT 比较。1.20.2 之前的初始区块和更新包使用数字效果 ID，1.20.2 起使用名字。所有版本都限制下发的信标状态字段，避免暴露插件数据。本项未验证图形界面或无管理员权限的自然建造流程。

## 1.16.2 至 26.4 的潜影盒物品跨版读写

沿用前面的 JDK、宿主、原版参考 JAR、普通超平坦输入世界和适配表。脚本为两组分别启动回环宿主。四个 1.16.x 发行版在专用 256 格世界使用同一份玩家存档。1.17 至 26.4 的 35 个发行版使用独立的普通世界副本。每组首次登录时，Paper 插件向空背包交付红、蓝两盒。以后各版使用同一 UUID，收到原有背包后才请求插件核对。每版依次拿起两盒并放到相邻空槽，退服核对存档，最后用组内首版冷启动再做一遍。

```powershell
$test = 'tools/server-bench/box_compat_probe.py'
python -B -u $test --java $java --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --world $world --deps-cp tools/codegen/deps-cp.txt `
    --tables "$run/tables" --out "$batch/boxes-live"
python -B -u $test @common --readback "$batch/boxes-live" --out "$batch/boxes-stock"
```

红盒最后一格是 7 个石头，蓝盒的最后一件在第 6 格。两者均保留首格钻石、空的第二格、带损伤与锋利 II 的剑、修补 I 附魔书、喷溅型治疗药水和已装箭的弩。测试同时检查空槽位置、尾部空槽省略、每次点击后的光标、槽位和物品数量。1.16.x 必须收到与实际成交状态一致的带编号回执，包括拿起物品引发全背包同步时的正确认。1.20.4 及更早版本使用稀疏 `BlockEntityTag.Items`，1.20.5 起使用容器组件，26.x 的槽位采用可选 `ItemStackTemplate`，弩内箭也改为先写物品编号再写数量。

2027-01-02 实测 39 个发行版、27 个协议、41 次登录含 2 次冷重启、164 次背包点击。原版服务端 JAR 共复读 5,182 帧、2,009 个区块和 46,256 个区段。另测 774 至 778 实际普通箭与光灵箭多重射击、同场观察和五个原版 JAR 的 4,480 帧。盒子验证覆盖生存背包、玩家存档和换版，不含创造模式写入、在世界中放置、采集或任意自定义组件。

### 创造模式、箱锁和插件数据

`--mode creative` 使用上面的红蓝两盒，逐版通过 Set Creative Mode Slot 写入新槽、清空旧槽，随后用插件和玩家存档核实原物品。原版协议允许成功写入后沿用客户端预测，因此探针另行请求一次背包同步核对。每次换版都先检查刚登录时收到的原有物品。以下命令沿用前文的 PowerShell 变量，三个模式各使用新目录。

```powershell
$boxes = @('--host', $exe, '--classes', 'java/rt/build/classes', '--demo', 'java/demo/build/classes',
           '--world', $world, '--deps-cp', 'tools/codegen/deps-cp.txt', '--tables', "$run/tables")
foreach ($mode in 'creative', 'state') {
    python -u -B $test @boxes @common --mode $mode --out "$batch/box-$mode"
    if ($LASTEXITCODE) { throw "$mode failed" }
}
python -u -B $test @boxes --java $java --mode reject --out "$batch/box-reject"
```

| 本地回环场景 | 2027-01-02 的验证结果 |
|---|---|
| [创造写入](../../build/tmp/continuation/versions/acceptance-creative/creative/report.json) | 39 个发行版共 164 次写入或清空，39 份原版 JAR 完整复读 5,820 帧。 |
| [独立箱体状态](../../build/tmp/continuation/versions/acceptance-creative/state/report.json) | 82 次普通点击、82 次创造写入或清空。物品和箱体在同一插件键下分别保存 73 和 71，另核实盒名、钥匙名和第 27 格的 3 颗钻石。39 份原版 JAR 完整复读 5,148 帧。 |
| [拒绝写入](../../build/tmp/continuation/versions/acceptance-creative/reject/report.json) | 325 次非法输入均要求收到原槽物品、完整菜单重同步和插件复核。随后完成 164 次合法点击。畸形包不交给原版复读。 |

每个场景分别启动 256 格专用世界和普通超平坦世界，各自换版后再冷启动一次，共 41 次登录。两项原版回读各含 2,009 个区块、46,256 个区段。可用 `@common --mode state --readback "$batch/box-state" --out "$batch/box-state-replay"` 在新目录复读同一批帧。原版可将纯文本复合标签缩写为字符串。仅状态探针允许容器、槽位和装备包内指定的两个字面量做这种等价转换，其他字节仍须匹配。

线缆上，1.16.2 至 1.20.4 的旧物品 NBT 只还原已验证可往返的字段。1.20.5 至 1.21.8 的箱体数据在 NBT 内携带方块实体名称，1.21.9 起改为前置注册表编号。1.21.1 及更早版本只能表示单一钥匙名。1.21.2 至 1.21.4 的锁条件内部使用 JSON 文本字符串，1.21.5 起使用 NBT 文本。旧客户端无法表达的额外锁条件不会被简化成无锁物品。

创造写入先验证字段计数、长度和实际消耗，再检查背包与存盘往返。单件提交的组件补丁最多 32 KiB，NBT 限深 32、共 16,384 个标签。潜影盒最多 27 格，不允许嵌套潜影盒。未支持、会丢数据或畸形的输入不得用空白物品替代。独立 Java 测试 `CreativeStackCodecTest` 另覆盖 8 KiB 插件数据、相邻字段错位、中文、补充字符与空字符等 34 项。这组探针只验证物品、菜单和玩家存档，地面放置和采集另测。

## 1.17 至 1.21.10 原生接入可写的 1.21.11 世界

| 普通宿主参数 | 可接入版本 | 动态注册表 | 主要差异 |
|---|---|---:|---|
| `--compat-755 <表目录>` | 1.17 | 2 张 85 项 | 分发区块与光照，单独同步光标，按窗口核对上次成功下发的版本号，逐实体删除 |
| `--compat-756 <表目录>` | 1.17.1 | 2 张 85 项 | 分发区块与光照，旧版方块实体坐标和类型标签，菜单点击自带版本号 |
| `--compat-757 <表目录>` | 1.18、1.18.1 | 2 张 65 项 | 仅玩家名登录，维度类型直接编码，5 组标签，状态效果编号使用单字节，破坏按位置和动作回执 |
| `--compat-758 <表目录>` | 1.18.2 | 2 张 65 项 | 仅玩家名登录，维度类型嵌入具名 NBT，生物和物体分包生成，破坏按位置和动作回执 |
| `--compat-759 <表目录>` | 1.19 | 3 张 75 项 | 登录无 UUID 字段，独立的聊天类型表、玩家消息与系统消息格式 |
| `--compat-760 <表目录>` | 1.19.1、1.19.2 | 3 张 74 项 | Join 后直接发标签，无实验开关包，按资源名重排群系和聊天，旧式玩家列表及未签名聊天 |
| `--compat-761 <表目录>` | 1.19.3 | 3 张 74 项 | 11 组标签，无包捆绑，受击反馈使用实体状态和旧式动画，传送增加下马标志 |
| `--compat-762 <表目录>` | 1.19.4 | 6 张 116 项 | 登录直接进入 PLAY，单面告示牌，区块光照与多方块更新含边界标记，无传送门冷却字段 |
| `--compat-763 <表目录>` | 1.20、1.20.1 | 6 张 145 项 | 登录直接进入 PLAY，Join 内嵌注册表，双面告示牌，无区块批次回执 |
| `--compat-764 <表目录>` | 1.20.2 | 6 张 145 项 | JSON 文本、旧 NBT 物品、1,174 条具名配方，工作台菜单编号 11 |
| `--compat-765 <表目录>` | 1.20.3、1.20.4 | 6 张 145 项 | 单包注册表、旧 NBT 物品、1,174 条具名配方，无已知数据包协商 |
| `--compat-766 <表目录>` | 1.20.5、1.20.6 | 8 张 196 项 | 旧属性修饰符 UUID、静态附魔编号、1,175 条具名配方，屏蔽实验内容 |
| `--compat-767 <表目录>` | 1.21、1.21.1 | 11 张 313 项 | 整包同步 1,290 条具名配方，旧传送、时间和窗口格式 |
| `--compat-768 <表目录>` | 1.21.2、1.21.3 | 12 张 323 项 | 群系直接调色板 6 位，不发送 Player Loaded，旧式点击预测 |
| `--compat-769 <表目录>` | 1.21.4 | 12 张 325 项 | NBT 高度图、带长度的调色板、旧式点击预测、锻造模板显示 |
| `--compat-770 <表目录>` | 1.21.5 | 20 张 357 项 | 仅 64 种 PLAY 入站包，独立的物品、方块、指令参数表 |
| `--compat-771 <表目录>` | 1.21.6 | 21 张 361 项 | 不包含 1.21.7 的新画作和唱片 |
| `--compat-772 <表目录>` | 1.21.7、1.21.8 | 21 张 363 项 | 测试两种核心包协商，速度使用定点值 |
| `--compat-773 <表目录>` | 1.21.9、1.21.10 | 21 张 363 项 | 方块状态与 774 一致，仍需转换物品和部分实体编号 |

单协议脚本均接受 `--protocol <协议号>`。示例使用 773，改成其他版本时为四条命令加相同的参数，使用不同的表目录和新的报告目录。直连早期版本须使用 `online-mode=false`，无法表达的真实物品、区块状态和未支持的组件会中止对应连接。1.20.5 至 1.21.4 的窗口点击目前只接收无组件的预测栈，服务端仍可下发和持久化已支持的组件。

762 的原版默认数据包有 1,089 条具名配方，其中 1,031 个键可对应 774。适配器双向映射 21,798 个方块状态，排除仅由实验特性开启的 72 种物品、65 种方块（1,927 个状态）及两种实体，也不转换槽位布局不同的旧锻造台。763 的两份发行版都用自己的原版 JAR 校验，24,135 个状态可双向映射，1,174 条配方中可对应 1,160 个键。缺失的注册项不会以任意相近方块覆盖存档。

761 的 1,089 条具名配方中有 1,031 个可对应 774。1.19.3 开启默认特性后，双向映射 21,798 个方块状态，禁用 30 种物品、39 种方块的 1,434 个状态、一种实体、两种方块实体和旧锻造台。客户端没有伤害注册表，能区分溺水、燃烧、荆棘、甜浆果丛、冻伤和通用受击，受击包本身无法携带攻击者和命中点。命令树保留 1.19.3 的零起点时间参数。

760 的两份官方服务端各自导出 159 个 PLAY 包绑定、21,448 个可双向映射的方块状态、11 组 327 个标签及 1,089 条配方。其中 1,031 个配方名可对应 774。旧锻造台无法表达新版槽位，适配器拒绝转换。1.19.1 和 1.19.2 的登录数据可携带公钥和 UUID，离线宿主仍按玩家名确定身份。此路径仅接收无签名、无预览、无历史记录的聊天与命令。游戏模式参数使用一个单词，进度参数使用资源标识符，补全由服务端提供。

757 的 1.18 和 1.18.1 分别从原版服务端导出并核对了相同的 152 个 PLAY 包绑定、113 类实体、44 个命令参数类型和 20,342 个可双向映射的方块状态。两版都使用 5 组标签、217 项、2,716 个引用，1,058 条具名配方中 1,000 个键能对应 774。1.18.x 在加入和切换维度时发送完整的维度类型。757 直接从动态注册表读取，758 使用原版的 Holder 编解码。

758 的 1.18.2 官方服务端包含 152 个 PLAY 包绑定、113 类实体、46 个命令参数类型和 20,342 个可双向映射的方块状态。6 组标签共 260 项、2,974 个引用。1,058 条具名配方中 1,000 个键能对应 774。客户端以一条聊天包提交普通消息和斜杠命令。维度切换时，755 至 760 的保留属性字段为布尔值，761 起使用位掩码。旧版不支持深暗之域等新群系，仍拒绝发送无法表示的区块。

759 的 1.19 官方服务端有 155 个 PLAY 包绑定和 8 种聊天类型。可双向映射 21,448 个方块状态，使用 11 组 327 个标签、1,089 条配方，其中 1,031 个键可对应 774。登录仅携带玩家名和可选公钥。此版本没有聊天历史回执，适配器只接受无签名、无预览的命令与聊天，按该版格式写入发言者、普通文本与可选的服务端展示内容。旧锻造台仍拒绝转换。

1.17 和 1.17.1 各自使用 151 个 PLAY 包绑定、113 类实体、44 种命令参数、1,100 种物品和 20,342 个可双向映射的方块状态。各有 5 组 201 项标签，分别引用 2,510 和 2,542 个条目。两版原版配方各有 1,058 条，其中 1,000 个键能对应 774。

1.17.x 的原版维度编解码器可读取自定义世界高度。导出器将主世界及其洞穴变体设为 `min_y=-64`、`height=384`，同步修改登录及切换维度时附带的主世界类型，再用相应原版类复读。主世界保留 24 个区段和 1,536 个群系采样，下界及末地各为 16 段和 1,024 个采样。区块和光照逐对发送，方块实体的类型、绝对坐标存入具名 NBT。原版群系编号在 0 至 175 间有间隙，只使用原始注册条目，并根据 1.18 的更名记录恢复旧名。774 的 65 种群系可表达 55 种，缺少深暗之域、樱花树林等 10 种，包含这些内容的区块会拒绝发送。

1.17 的点击包没有菜单版本号。适配器给随身背包和打开的容器分别保留最近一次成功下发的版本，一次点击只能使用一次。同批提前到达且没有可用版本的点击按过期请求重同步，关闭容器会清除菜单记录。整窗内容与手中物品分两个包发送。实服探针用越界的预测槽位触发拒绝并检查完整回滚，1.17.1 开始按原版包格式传递版本号并测试过期点击。

1.16.4 与 1.16.5（754）使用前述独立专用存档。两版原版客户端的 `brx.b(int)` 均将 `y < 0` 或 `y >= 256` 判为越界，`cgh` 只分配 16 个区段。该版本的 `logical_height` 无法改变这个限制，因此没有让 754 直接写入 384 格高的普通主世界。

以下记录来自本机隔离副本。协议客户端直连回环宿主，原版 JAR 复读录制的帧。未测试图形客户端或对外监听。本机 `build/tmp/continuation/versions/` 下的证据文件不随仓库分发。

| 755 和 756 接入后的核验 | 结果 |
|---|---|
| [1.17 至 1.19.2 八版生存往返](../../build/tmp/continuation/versions/acceptance-755/survival/summary.json) | 使用 [旧版生存探针](../server-bench/survival_route_legacy.py)，每版在独立生成的世界从非管理员、46 格全空开始，伐木、制作工具、挖铁、熔炼、采燧石、点亮自然生成的门框、进入下界并返回主世界，校验退服存档。各自发行版的服务端编解码器合计读回 395,079 帧、1,456 个区块、5,024 次移动及 984 份完整菜单。探针另校验了 398 个按坐标与操作配对的旧版挖掘回执、364 个分包光照和 114 个单发光标。已对新世界采用目标协议对应的结构生成限制。此路线终点是下界返回后的主世界，未进入末地。 |
| 1.17 与 1.17.1 | 两版各通过 12 个启动拒绝用例（[755](../../build/tmp/continuation/versions/acceptance-755/guard755-arena33ca.json)、[756](../../build/tmp/continuation/versions/acceptance-755/guard756-arena33ca.json)）及三轮 10 次登录与存档（[755](../../build/tmp/continuation/versions/acceptance-755/755-arena33ca.json)、[756](../../build/tmp/continuation/versions/acceptance-755/756-arena33ba.json)）。[1.17](../../build/tmp/continuation/versions/acceptance-755/755-arena33ca-stock1.json) 与 [1.17.1 原版复读](../../build/tmp/continuation/versions/acceptance-755/756-arena33ba-stock1.json)分别为 1,693 和 1,683 帧，各 702 个区块。 |
| 与 774、778 同服 | [755 组](../../build/tmp/continuation/versions/acceptance-755/mix755-arena33ca.json)和[756 组](../../build/tmp/continuation/versions/acceptance-755/mix756-arena33ba.json)各 5 次会话，含实体、姿态、聊天、建造、他人破坏与重登。[755 组](../../build/tmp/continuation/versions/acceptance-755/mix755-arena33ca-stock1.json)与[756 组原版复读](../../build/tmp/continuation/versions/acceptance-755/mix756-arena33ba-stock1.json)分别为 833 和 831 帧，各 351 个区块。 |
| 旧版逐块破坏回执 | [1.17](../../build/tmp/continuation/versions/acceptance-755/legacy-actions-l_3kdydg.json) 和 [1.17.1](../../build/tmp/continuation/versions/acceptance-755/legacy-actions-ol8jg3mh.json)分别核对 23 条回执，含延迟取消、恢复、重复操作、排队与创造模式单击破坏，原版复读分别为 475 和 464 帧。 |
| 35 个发行版重启换版 | [背包](../../build/tmp/continuation/versions/acceptance-755/wood755-arena33cb.json)、[可疑炖菜](../../build/tmp/continuation/versions/acceptance-755/stew755-arena33cb.json)、[工作台和共享箱](../../build/tmp/continuation/versions/acceptance-755/stations755-arena33cb.json)合计 210 次会话。34 个适配发行版[前两轮](../../build/tmp/continuation/versions/acceptance-755/wood755-arena33cb-stock1.json)及[第三轮](../../build/tmp/continuation/versions/acceptance-755/stations755-arena33cb-stock1.json)共 204 份原版复读、40,298 帧、23,868 个区块和 1,088 份物品栏。 |
| 24 个协议的投射物 | [非管理员射手与 774 观察端](../../build/tmp/continuation/versions/acceptance-755/projectile-compat-ovazrqd_.json)验证 264 个投射物，[原版复读](../../build/tmp/continuation/versions/acceptance-755/projectile-compat-ovazrqd_-stock1.json)共 72,369 帧、1,309 个区块。 |
| 24 个协议的状态效果 | [施加并清除](../../build/tmp/continuation/versions/acceptance-755/effects-kve54myr.json)共 264 组，其中 175 组有图标、89 组对应客户端不提供图标。所有连接都能继续执行在线列表查询。[原版复读](../../build/tmp/continuation/versions/acceptance-755/effects755-stock1.json)共 3,259 帧。 |
| 跨维度同场 | [24 个协议的 25 个观察端](../../build/tmp/continuation/versions/acceptance-755/end-compat-lnyi19s8.json)含 774 两种核心包选择，验证下界门往返、恶魂火球破坏玻璃、末地传送门、十根晶柱、龙战及折跃门。[原版复读](../../build/tmp/continuation/versions/acceptance-755/end-compat-lnyi19s8-stock1.json)共 65,752 帧、7,934 个区块。 |
| 告示牌和管理员 | 755、756、757、774、778 的[告示牌编辑与重登](../../build/tmp/continuation/versions/acceptance-755/signs-arena33cp2.json)覆盖 11 次会话、8 个无效用例，[原版复读](../../build/tmp/continuation/versions/acceptance-755/signs-arena33cp2-stock.json)共 2,227 帧。[管理员命令树](../../build/tmp/continuation/versions/acceptance-755/operators-arena33cp2.json)每版 221 个节点，[复读](../../build/tmp/continuation/versions/acceptance-755/operators-arena33cp2-stock.json)共 1,174 帧。 |

原版复读为每份双向记录保留每帧 2 MiB 上限。为支持完整生存路线，单份记录最多读取 262,144 帧，同时限制解压后的总计 256 MiB（含帧头）。

| 757 接入后的核验 | 结果 |
|---|---|
| 1.18 与 1.18.1 登录和存档 | [12 个启动拒绝用例](../../build/tmp/continuation/versions/acceptance-757/guard757-arena31ba.json)和[三轮 11 次登录](../../build/tmp/continuation/versions/acceptance-757/757-arena31ba.json)均通过。两份原版服务端分别[复读](../../build/tmp/continuation/versions/acceptance-757/757-arena31ba-stock1.json)，合计 1,152 帧、819 个区块。 |
| 757、774、778 同服 | [5 次会话](../../build/tmp/continuation/versions/acceptance-757/mix757-arena31ba.json)包含姿态、聊天、放置、另一版本破坏、背包同步和重登。[原版复读](../../build/tmp/continuation/versions/acceptance-757/mix757-arena31ba-stock1.json)共 599 帧、351 个区块。 |
| 1.18.x 逐块破坏回执 | [1.18](../../build/tmp/continuation/versions/acceptance-757/legacy-actions-50us185e.json)和[1.18.1](../../build/tmp/continuation/versions/acceptance-757/legacy-actions-u2solhwk.json)分别验证延迟取消、恢复、重复操作、排队成功与取消、创造模式一击破坏箱子。每版 23 条回执，原版复读各 391 帧。 |
| 33 个发行版重启换版 | [背包](../../build/tmp/continuation/versions/acceptance-757/wood757-arena31ba.json)、[炖菜](../../build/tmp/continuation/versions/acceptance-757/stew757-arena31ba.json)和[工作台及共享箱](../../build/tmp/continuation/versions/acceptance-757/stations757-arena31ba.json)共 198 次会话。32 个适配发行版[前两轮](../../build/tmp/continuation/versions/acceptance-757/wood757-arena31ba-stock1.json)及[第三轮](../../build/tmp/continuation/versions/acceptance-757/stations757-arena31ba-stock1.json)原版复读共 36,818 帧、22,464 个区块、1,024 份物品栏。 |
| 22 个协议的状态效果 | 管理员对非管理员[施加并清除 11 种效果](../../build/tmp/continuation/versions/acceptance-757/effects-esy6c0m2.json)，合计 242 组。169 组核对图标和移除通知，73 组旧版无图标，所有玩家最后执行在线列表查询。[原版复读](../../build/tmp/continuation/versions/acceptance-757/effects757-stock1.json)共 2,968 帧。 |
| 22 个协议的投射物 | [非管理员射手与同服 774 观察端](../../build/tmp/continuation/versions/acceptance-757/projectile-compat-_eqy1z0n.json)核对 242 枚投射物。[原版复读](../../build/tmp/continuation/versions/acceptance-757/projectile-compat-_eqy1z0n-stock1.json)共 57,396 帧、1,183 个区块、242 份物品栏。 |
| 22 个协议跨维度 | [23 个观察端](../../build/tmp/continuation/versions/acceptance-757/end-compat-4p61rsyb.json)含两种 774 配置，实测下界门往返、恶魂爆炸、激活末地门、龙战、折跃门和各维度天空光。[原版复读](../../build/tmp/continuation/versions/acceptance-757/end-compat-4p61rsyb-stock1.json)共 58,419 帧、7,330 个区块、138 次移动。 |

[22 个协议的告示牌编辑与重启](../../build/tmp/continuation/versions/acceptance-757/signs-arena31call.json)包含 45 次会话，额外核验 12 种无效输入。使用 1.18 和 1.18.1 的原版类库重复生成 757 协议表，两次结果均为 283,605 字节，SHA-256 为 `c7570b358e8fa569b8e2ed755b50c6ceb1e5333650feafa3b76c3cdfa76fa8f0`。

| 758 接入后的核验 | 结果 |
|---|---|
| 1.18.2 启动与存档 | [12 个启动拒绝用例](../../build/tmp/continuation/versions/acceptance-758/guard758-arena29ca.json)和[三轮 10 次登录](../../build/tmp/continuation/versions/acceptance-758/758-arena29cb.json)通过。与 774 互换存取后，[原版服务端类库](../../build/tmp/continuation/versions/acceptance-758/758-arena29cb-stock1.json)复读 984 帧、702 个区块。 |
| 758、774、778 同场 | [5 次会话](../../build/tmp/continuation/versions/acceptance-758/mix758-arena29ca.json)验证姿态、聊天、放置、异版破坏、物品同步和同 UUID 重登。[两端原版](../../build/tmp/continuation/versions/acceptance-758/mix758-arena29ca-stock1.json)共复读 599 帧。 |
| 1.18.2 实际破坏回执 | [6 组用例](../../build/tmp/continuation/versions/acceptance-758/legacy-actions-pivuwu3g.json)核验 23 条位置回执和 391 帧原版复读。覆盖超距放置和破坏、取消、过早完成、插件慢回调、恢复相同状态、禁掉落、与 774 同位置交错操作和创造模式破坏箱子。 |
| 31 个发行版重启换版 | [背包](../../build/tmp/continuation/versions/acceptance-758/wood758-arena29fa.json)、[可疑炖菜](../../build/tmp/continuation/versions/acceptance-758/stew758-arena29fa.json)和[工作台及共享箱](../../build/tmp/continuation/versions/acceptance-758/stations758-arena29fa.json)共 186 次会话。30 个适配发行版的[前两轮](../../build/tmp/continuation/versions/acceptance-758/wood758-arena29fa-stock1.json)及[第三轮](../../build/tmp/continuation/versions/acceptance-758/stations758-arena29fa-stock1.json)原版复读共 34,774 帧、21,060 个区块、960 份物品栏。 |
| 21 个协议的投射物 | [非管理员射手与 774 观察者](../../build/tmp/continuation/versions/acceptance-758/projectile-compat-inol8shw.json)核对 231 枚投射物，[原版复读](../../build/tmp/continuation/versions/acceptance-758/projectile-compat-inol8shw-stock1.json)共 54,577 帧、1,120 个区块。 |

这轮的[告示牌编辑与重登](../../build/tmp/continuation/versions/acceptance-758/signs-arena30aall.json)覆盖 43 次会话和 12 个无效编辑用例。21 个协议的[原版复读](../../build/tmp/continuation/versions/acceptance-758/signs-arena30aall-stock.json)共 7,696 帧。[管理员命令测试](../../build/tmp/continuation/versions/acceptance-758/operators-arena30aall.json)逐版解析 221 节点的命令树，[原版复读](../../build/tmp/continuation/versions/acceptance-758/operators-arena30aall-stock.json)共 4,043 帧。1.18.2 的原版命令树重编码会合并等价终结节点，核对时按根节点可达的参数、标志、子边及重定向比较，拒绝无效引用。

[跨维度同场试验](../../build/tmp/continuation/versions/acceptance-758/end-compat-u1pcwpds.json)使用 21 个协议的 22 个观察端，含两种 774 配置。实际走过下界往返、恶魂火球和玻璃破坏、末地门、龙战及折跃门。[原版复读](../../build/tmp/continuation/versions/acceptance-758/end-compat-u1pcwpds-stock1.json)共 55,068 帧、7,028 个区块。1.18.2 的维度持有者在重编码时可能调整 NBT 键顺序，检查时比较完整标签值和其余包体，另对照原版导出的三个维度摘要。

| 759 接入后的核验 | 结果 |
|---|---|
| 1.19 单独接入 | [12 个启动拒绝用例](../../build/tmp/continuation/versions/acceptance-759/guard759-arena25ga.json)和[三轮世界读写](../../build/tmp/continuation/versions/acceptance-759/759-arena25fa.json)通过。[原版复读](../../build/tmp/continuation/versions/acceptance-759/759-arena25fa-stock2.json)共 993 帧、702 个区块。 |
| 759、774、778 同服 | [连续 5 轮的最后一轮](../../build/tmp/continuation/versions/acceptance-759/mix759-arena25ge.json)核对身份、姿态、聊天、方块放置后由其他玩家立即破坏、物品同步及同 UUID 重登。[两端复读](../../build/tmp/continuation/versions/acceptance-759/mix759-arena25ge-stock1.json)共 602 帧、351 个区块。 |
| 30 个发行版重启换版 | [背包](../../build/tmp/continuation/versions/acceptance-759/wood759-arena25ga.json)、[炖菜](../../build/tmp/continuation/versions/acceptance-759/stew759-arena25ga.json)和[工作站与双箱](../../build/tmp/continuation/versions/acceptance-759/stations759-arena25ga.json)合计 180 次登录。29 个适配发行版复读[合成和炖菜](../../build/tmp/continuation/versions/acceptance-759/wood759-arena25ga-stock1.json)及[工作站](../../build/tmp/continuation/versions/acceptance-759/stations759-arena25ga-stock1.json)共 33,766 帧、928 次背包内容。 |
| 20 个协议的告示牌与命令 | [告示牌编辑和重启](../../build/tmp/continuation/versions/acceptance-759/signs-arena25gall-stock.json)共 7,380 帧。[管理员命令](../../build/tmp/continuation/versions/acceptance-759/operators-arena25gall-stock.json)共 3,872 帧，每个协议读取 221 个命令节点。759、760 另验 `/gamemode sur` 的补全。 |
| 20 个协议同场跨维度 | [21 个观察端](../../build/tmp/continuation/versions/acceptance-759/end-compat-jyco3ocp.json)含两种 774 配置，经历双向下界门、恶魂充能与玻璃破坏、末地门、龙战及折跃门。[原版复读](../../build/tmp/continuation/versions/acceptance-759/end-compat-jyco3ocp-stock1.json)共 51,730 帧、6,726 个区块、126 次移动。 |
| 20 个协议的投射物 | [非管理员射手与 774 观察者](../../build/tmp/continuation/versions/acceptance-759/projectile-compat-_i0ukmj2.json)核对 220 枚投射物，包括三发弩箭、光灵箭、经验瓶、末影珍珠、雪球及鸡蛋。[原版复读](../../build/tmp/continuation/versions/acceptance-759/projectile-compat-_i0ukmj2-stock1.json)共 49,043 帧、1,064 个区块、220 次背包内容。 |

| 760 接入后的核验 | 结果 |
|---|---|
| 新增两版 | [12 个启动拒绝用例](../../build/tmp/continuation/versions/acceptance-760/guard760-arena24ba.json)和[三轮世界读写](../../build/tmp/continuation/versions/acceptance-760/760-arena23ea.json)通过。第一轮含一次 1.19.1 登录，1.19.2 放置和存入，1.21.11 破坏和取回，1.19.2 再读。[两版原版复读](../../build/tmp/continuation/versions/acceptance-760/760-arena23ea-stock1.json)分别为 169 和 993 帧，合计 819 个区块。 |
| 760、774、778 同服 | [三方同场](../../build/tmp/continuation/versions/acceptance-760/mix760-arena23ea.json)核对玩家列表、姿态、聊天、方块和物品同步及同 UUID 重登。[两个适配端复读](../../build/tmp/continuation/versions/acceptance-760/mix760-arena23ea-stock1.json)共 600 帧、351 个区块。 |
| 29 个发行版重启换版 | [背包](../../build/tmp/continuation/versions/acceptance-760/wood760-arena23ea.json)、[炖菜](../../build/tmp/continuation/versions/acceptance-760/stew760-arena23ea.json)和[工作站与双箱](../../build/tmp/continuation/versions/acceptance-760/stations760-arena23ea.json)合计 174 次登录。28 个适配发行版复读[合成和炖菜](../../build/tmp/continuation/versions/acceptance-760/wood760-arena23ea-stock1.json)及[工作站](../../build/tmp/continuation/versions/acceptance-760/stations760-arena23ea-stock1.json)共 32,748 帧、896 次背包内容。 |
| 19 个协议的告示牌与命令 | [告示牌编辑和重启](../../build/tmp/continuation/versions/acceptance-760/signs-arena24ball-stock.json)共 7,061 帧。[管理员命令](../../build/tmp/continuation/versions/acceptance-760/operators-arena24ball-stock.json)共 3,699 帧，每个协议读取 221 个命令节点，并核对补全和方块修改。760 另验 `/gamemode sur` 的返回值。 |
| 19 个协议同场跨维度 | [20 个观察端](../../build/tmp/continuation/versions/acceptance-760/end-compat-k1fneqj7.json)含两种 774 配置，经历双向下界门、恶魂充能与玻璃破坏、末地门、龙战及折跃门。760 的爆心为三项单精度数值，761 起为双精度。[原版复读](../../build/tmp/continuation/versions/acceptance-760/end-compat-k1fneqj7-stock1.json)共 48,987 帧、6,424 个区块、120 次移动。 |
| 19 个协议的投射物 | [非管理员射手与 774 观察者](../../build/tmp/continuation/versions/acceptance-760/projectile-compat-9zrc4wmd.json)核对 209 枚投射物，包括三发弩箭、光灵箭、经验瓶、末影珍珠、雪球及鸡蛋。[原版复读](../../build/tmp/continuation/versions/acceptance-760/projectile-compat-9zrc4wmd-stock1.json)共 44,217 帧、1,008 个区块、209 次背包内容。 |

| 761 接入后的核验 | 结果 |
|---|---|
| 启动与存档 | [12 个启动拒绝用例](../../build/tmp/continuation/versions/acceptance-761/guard761-arena20a.json)和[三轮 10 次登录](../../build/tmp/continuation/versions/acceptance-761/761-arena20b.json)通过。1.19.3 放置和存入，1.21.11 破坏和取回，1.19.3 再读。[1.19.3 原版](../../build/tmp/continuation/versions/acceptance-761/761-arena20b-stock1.json)复读 999 帧、702 个区块。 |
| 761、774、778 同场 | [混合会话](../../build/tmp/continuation/versions/acceptance-761/mix761-arena20a.json)核对玩家实体、姿态、聊天、方块、物品和同 UUID 重登。[两端原版](../../build/tmp/continuation/versions/acceptance-761/mix761-arena20a-stock1.json)合计复读 602 帧、351 个区块。 |
| 27 个发行版切换协议 | [背包](../../build/tmp/continuation/versions/acceptance-761/wood761-arena20a.json)、[炖菜](../../build/tmp/continuation/versions/acceptance-761/stew761-arena20a.json)、[工作站](../../build/tmp/continuation/versions/acceptance-761/stations761-arena20a.json)各 27 个账户，重启后更换版本，共 162 次登录。26 个适配发行版原版复读[合成与炖菜](../../build/tmp/continuation/versions/acceptance-761/wood761-arena20a-stock1.json)和[工作站](../../build/tmp/continuation/versions/acceptance-761/stations761-arena20a-stock1.json)共 30,677 帧、832 次背包内容。 |
| 18 个协议同场跨维度 | [19 个观察端](../../build/tmp/continuation/versions/acceptance-761/end-compat-gies7xr7.json)包含两种 774 配置。实测下界出门、等待冷却、重新进门、恶魂爆炸、开门、龙战、折跃门和按维度区分的天空光。[原版复读](../../build/tmp/continuation/versions/acceptance-761/end-compat-gies7xr7-stock2.json)合计 47,887 帧、6,122 个区块和 114 次移动。 |
| 18 个协议的投射物 | [非管理员与同服 774 观察端](../../build/tmp/continuation/versions/acceptance-761/projectile-compat-l4q0cbwt.json)核对 198 个投射物，包含普通和光灵箭三连弩、经验瓶、末影珍珠传送与冷却、雪球、鸡蛋。[18 份原版复读](../../build/tmp/continuation/versions/acceptance-761/projectile-compat-l4q0cbwt-stock1.json)共 40,000 帧、952 个区块、198 次背包内容。 |
| 761 告示牌与管理员 | [单面编辑与重启](../../build/tmp/continuation/versions/acceptance-761/signs-arena20a-stock.json)和[独立管理员的 221 节点命令树、三种补全与方块修改](../../build/tmp/continuation/versions/acceptance-761/operators-arena20a-stock.json)分别通过 321 帧和 175 帧原版复读。 |

跨维度、投射物、旧版破坏回执和状态效果试验使用 `fixtures/world-20261209` 独立副本。以下命令复用矩阵生成的表，每次运行使用尚不存在的输出目录。实服命令依次运行。复读时脚本还会比较录制的双向数据和游戏结果。

```powershell
$play = @('--host', $exe, '--classes', 'java/rt/build/classes', '--demo', 'java/demo/build/classes',
          '--tables', "$run/tables", '--world-dir', 'fixtures/world-20261209')
foreach ($protocol in @(755, 756)) {
    python -u -B "$tools/legacy_action_probe.py" @play --protocol $protocol --references "$batch/references" --java $java --out "$batch/actions-$protocol"
    if ($LASTEXITCODE) { throw "Break receipts failed on protocol $protocol" }
}
foreach ($release in @('1.18', '1.18.1')) {
    python -u -B "$tools/legacy_action_probe.py" @play --protocol 757 --release $release --references "$batch/references" --java $java --out "$batch/actions-$release"
    if ($LASTEXITCODE) { throw "Break receipts failed on $release" }
}
python -u -B "$tools/legacy_action_probe.py" @play --protocol 758 --references "$batch/references" --java $java --out "$batch/actions"
if ($LASTEXITCODE) { throw 'Legacy break receipts failed' }
python -u -B "$tools/effect_compat_probe.py" @play @common --out "$batch/effects" --stock-out "$batch/effects-stock"
if ($LASTEXITCODE) { throw 'Effect indicators failed' }
$shots = 'tools/server-bench/projectile_compat_probe.py'
python -u -B $shots @play --out "$batch/projectiles"
if ($LASTEXITCODE) { throw 'Projectile session failed' }
$trace = (Get-ChildItem "$batch/projectiles" -Directory -Filter 'projectile-compat-*' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
python -u -B $shots @play @common --replay $trace --stock-out "$batch/projectiles-stock"
if ($LASTEXITCODE) { throw 'Projectile replay failed' }
python -u -B "$tools/end_compat_probe.py" @play --out "$batch/dimensions" --ghast --portals
if ($LASTEXITCODE) { throw 'Dimension session failed' }
$trace = (Get-ChildItem "$batch/dimensions" -Directory -Filter 'end-compat-*' | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
python -u -B "$tools/end_compat_probe.py" @play @common --replay $trace --stock-out "$batch/dimensions-stock"
```

适配器只会略去旧客户端没有的状态效果图标及移除提示。755 至 758 缺少黑暗，755 至 765 缺少试炼之兆、袭击之兆、蓄风、盘丝、渗浆和寄生，755 至 773 缺少鹦鹉螺之息。服务端仍负责施加和清除，不能映射的物品栈不允许写入。755 至 765 的原版等级字段保留低 8 位，超过 127 的等级在这些客户端可能按负数显示。755 至 758 的倒计时最多显示 32,767 刻。759 至 761 将无限时长显示为 2,147,483,647 刻，762 起按原版传输 `-1`。

755 至 767 只能接收物品编号的冷却提示。服务端仍处理自定义冷却组，没有对应物品的组不会生成旧版提示。766 起，多重射击的额外箭使用原版 `intangible_projectile` 空 NBT 复合标签。旧客户端通过装填箭列表显示，是否可以回收由服务端决定。末地的 `has_skylight` 在 773 改为开启。755 至 772 只在末地移除天空光掩码和数组，保留方块光及主世界天空光。原版复读使用各协议的一个代表发行版，同协议的其它补丁版不计入这一组。

以下是此前 762 接入后的独立回环验收记录。

| 验收范围 | 实测结果与本机证据 |
|---|---|
| 启动与三次读写 | [12 个拒绝用例](../../build/tmp/continuation/versions/acceptance-762/guard762-arena16a.json)，[10 次会话](../../build/tmp/continuation/versions/acceptance-762/762-arena16ba.json)含两次重启、移动、放置、破坏、箱子存取和重读。[1.19.4 原版](../../build/tmp/continuation/versions/acceptance-762/762-arena16ba-stock1.json)复读 1,000 帧、702 个区块。 |
| 762、774、778 同场 | [混合会话](../../build/tmp/continuation/versions/acceptance-762/mix762-arena16ba.json)核对实体移动、姿态、聊天、建造、物品和同 UUID 重登。[两端原版](../../build/tmp/continuation/versions/acceptance-762/mix762-arena16ba-stock1.json)复读 357 帧和 245 帧。 |
| 26 个发行版切换协议 | [背包](../../build/tmp/continuation/versions/acceptance-762/wood762-arena16ba.json)、[炖菜](../../build/tmp/continuation/versions/acceptance-762/stew762-arena16ba.json)与[工作站](../../build/tmp/continuation/versions/acceptance-762/stations762-arena16ba.json)各 26 个账户，重启后切换版本，共 156 次登录。25 个适配版的原版 JAR 合计复读 [19,364 帧](../../build/tmp/continuation/versions/acceptance-762/wood762-arena16ba-stock1.json)与 [10,273 帧](../../build/tmp/continuation/versions/acceptance-762/stations762-arena16ba-stock1.json)，共 800 次背包内容。 |
| 17 个协议跨维度 | [18 个观察会话](../../build/tmp/continuation/versions/acceptance-762/end-compat-pw4_10ms.json)含 774 选择 core 和不选择两种配置，覆盖恶魂爆炸、下界返程、末地十晶、龙战及折跃门。[原版复读](../../build/tmp/continuation/versions/acceptance-762/end-compat-pw4_10ms-stock1.json)合计 44,233 帧。 |
| 17 个协议的告示牌 | [写入与重启](../../build/tmp/continuation/versions/acceptance-762/signs-arena19c.json)覆盖 33 个面、中文、补充字符、引号、反斜线和空行。四种非法输入分别在 762、774、778 拒绝。[原版复读](../../build/tmp/continuation/versions/acceptance-762/signs-arena19c-stock.json)共 6,425 帧、3,978 个区块。 |
| 三人编辑授权 | [762、774 与 778 同服](../../build/tmp/continuation/versions/acceptance-762/authority-arena19a.json)验证生存放置立式与壁挂告示牌、对端同步、未获授权、抢占、重复提交、错面、拆后重放和离线再授权。[原版复读](../../build/tmp/continuation/versions/acceptance-762/authority-arena19a-stock.json)共 709 帧、351 个区块。 |
| 17 个协议的管理员 | [独立登录](../../build/tmp/continuation/versions/acceptance-762/operators-arena19c.json)逐版解析 221 个命令节点、参数注册表和补全提供者，验证三种 Tab 补全，以及 `/setblock` 放置石头和恢复空气。[原版复读](../../build/tmp/continuation/versions/acceptance-762/operators-arena19c-stock.json)共 3,357 帧、1,989 个区块。 |

要单独复跑以上三项，请先用矩阵命令生成适配表。每次运行用新输出目录。将 `--replay` 加入同一条探针命令并换一个空的 `--stock-out` 目录，可从录制帧重新验证。

```powershell
$direct = @('--host', $exe, '--classes', 'java/rt/build/classes', '--demo', 'java/demo/build/classes',
            '--tables', "$run/tables", '--world', $world)
foreach ($name in 'sign_compat_probe', 'sign_authority_probe', 'operator_compat_probe') {
    python -u -B "$tools/$name.py" @common @direct --out "$batch/$name" --stock-out "$batch/$name-stock"
    if ($LASTEXITCODE) { throw "$name failed" }
}
```

普通文本告示牌仅接受已获授权的位置和面，755 至 762 只能编辑正面。客户端的普通编辑不会覆盖上蜡、带样式或暂不支持的数据。26.4 的命令节点为单词、引号字符串和贪婪字符串分配不同的类型编号，并使用新的时间上下界、三维坐标居中标志及补全注册表。管理员探针直接核对这些字段。

764 使用 1.20.2 和 1.21.11 两份原版服务端 JAR 生成独立适配表。它将后端文本转换成旧版 JSON，支持文本、翻译、按键、追加内容与基础样式。未覆盖的交互事件和无法转写的文本会拒绝发送。仅允许正常的 20 Hz 计时及零步进。普通服的在线认证和非回环监听仍不能启用适配。详见[1.20.2 实服与 23 版重登](../../docs/audits/2026-12-29-version-coverage.md#q189-原生-764-和-23-版重登)。

765 表由 [JAR 导出器](../../native/tests/registry_765_mojang.java)读取各版的实际包分发表。两版都验证包编号、完整注册表、12 组标签和可用内容。24,276 个状态可双向转换，另 2,368 个实验状态不开放。1,160 个配方键可以对应后端。旧 NBT 物品可以按常规槽位、原版默认耐久和可疑炖菜效果显示。创造栏写入只接受无标签或单一合法损伤值，窗口预测只接受无标签或默认零损伤。装填弩的箭仅用于显示，服务端保留多重射击的回收限制。未知标签、重复字段和无法恢复的组件不能写回。详见[双版本实服与跨版重登](../../docs/audits/2026-12-29-version-coverage.md#q183-原生-765-和-22-版背包切换)。

766 的两份原版 JAR 不导出 `packets.json`。本地脚本从各自的网络编解码器读取完整的包编号，并按原版功能开关排除仅开启实验特性时可用的物品、方块、实体和附魔。24,276 个可用方块状态可双向转换，另 2,408 个实验状态不能写入。创造模式交互距离使用对应原版的两个 UUID，使用物品时采用服务器已确认的朝向。配方书可与后端匹配 1,161 个配方键。

767 使用旧式配方键。脚本从本地 1.21、1.21.1 原版服务端加载资料包并用各版官方类编码完整配方，在 [774 显示捕获](../codegen/data/recipe_displays_capture.bin) 中核实 1,276 个对应键。配方书支持对这些键的增删与已读消息。重命名的铁链保留旧键，缺少唯一对应关系的提示不会解锁成其他配方。未映射的物品、旧版模糊船只类型和没有确定配方键的辅助放置提示不能转换。

普通宿主默认只接受 774。在普通启动命令中显式添加 `--compat-773 <表目录> --bind-ip 127.0.0.1 --net-port <端口>` 后，同一监听器可直接接受 773 和 774。必须使用经过校验的原版注册表，不能与 `--legacy-world` 或 `--modern-world` 同用。**此模式实际读写普通世界、箱子和玩家文件**。建议先用独立副本。上面的跨版 ViaProxy 方案和下文的只读预览都可单独运行。

以下命令基于三个本地官方服务端 JAR 生成仅供本机使用的表，执行 11 个启动拒绝场景，再对全新超平坦存档副本做三轮直连和两次重启。将宿主和 Java 类目录替换为同一轮构建的路径。验证脚本允许省略运行目录中的 `server` 子目录，保留各轮抓包、日志、玩家文件、原点区域文件与报告即可复核。

```powershell
$batch = 'build/tmp/minecraft-versions'
$java = 'F:/JDK21/jdk-21.0.3+9/bin/java.exe'
$tools = 'tools/minecraft-versions'
$exe = 'build/native/msvc-x64-rel/mcchajian_host.exe'
$tables = "$batch/native773-tables"
$run = "$batch/native773-run"
python -B "$tools/generate_native773.py" --references "$batch/references" --java $java --out $tables
python -B "$tools/guard_native773.py" --host $exe --tables $tables --out "$batch/native773-guards"
python -B "$tools/run_native773.py" --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --tables $tables --world "$batch/translated-340-02/astrium/backend/world" --out $run
python -B "$tools/verify_native773.py" --run $run --tables $tables --java $java `
    --references "$batch/references" --out "$batch/native773-replay"
```

实测覆盖两条 CONFIG 路径、区块、传送、移动、心跳、创造放置与破坏、背包和箱子跨协议重登。1.21.9 使用完整网络注册表，1.21.10 还检查内置包命中。物品、实体、音效等编号在连接边界换算。客户端无法表示的真实物品不会替换为空气或另一件物品，遇到不支持的组件或包时会终止该条连接。仅配方提示会省去旧版缺少的物品。当前不支持 774 的骑乘菜单、交易列表、爆炸及 PLAY 阶段动态标签包。此项仍处于回环试验阶段，未验证所有玩法、桌面客户端或在线认证。详见[原生可写实测](../../docs/audits/2026-12-29-version-coverage.md#q113-原生-773-与-774-共用可写世界)。

## 26.1 至 26.4 原生接入可写的 1.21.11 世界

普通宿主增加 `--compat-778 <表目录> --bind-ip 127.0.0.1 --net-port <端口>` 后可直接接收 26.4 的离线连接。使用普通 774 存档副本和 `online-mode=false`。**此模式会写入玩家文件、箱子和世界。** 不能与原生预览参数同用。26.4 原版存档的只读预览仍使用下文的 `--modern-world`。

准备已校验的 `1.21.11/server.jar`、`26.4/server.jar` 和 `26.4/client.jar`，表生成器会自动生成注册表与地形标志并逐个校验固定摘要。表目录必须是一个新路径。宿主使用 JDK 21，26.4 的导出和重放使用 JDK 25。若已有 26.4 原生地形测试的 `registry-778-full-nbt.bin`、`registry-778-matching-core.bin` 和 `terrain-778.tsv`，可以传 `--registry <目录>` 复用。

```powershell
$batch = 'build/tmp/minecraft-versions'
$tools = 'tools/minecraft-versions'
$exe = 'build/native/msvc-x64-rel/mcchajian_host.exe'
$java = 'F:/JDK21/jdk-21.0.3+9/bin/java.exe'
$java25 = "$batch/runtime-25/bin/java.exe"
$tables = "$batch/native778-tables"
$run = "$batch/native778-run"
python -B "$tools/generate_native778.py" --references "$batch/references" --java $java `
    --java25 $java25 --out $tables
python -B "$tools/guard_native773.py" --protocol 778 --host $exe --tables $tables --out "$batch/native778-guards"
python -B "$tools/run_native773.py" --protocol 778 --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --tables $tables --world "$batch/translated-340-02/astrium/backend/world" --out $run
python -B "$tools/verify_native773.py" --protocol 778 --run $run --tables $tables --java $java25 `
    --references "$batch/references" --out "$batch/native778-replay"
```

运行器沿用 773 脚本名，省略 `--protocol` 时选择 773。用 26.4 存下界之星、放置石头，重启后用 1.21.11 取出并破坏，再重启后用 26.4 检查同一账号的快捷栏、箱子和区块。重放以真实 CONFIG 包载入 34 个网络注册表，官方编解码器还会逐格读取区块并校验流体。仅对有明确对应项的物品和组件提供转换。未知物品会拒绝，未适配的爆炸、交易、坐骑菜单和动态标签包会中止相应连接。见[实测范围](../../docs/audits/2026-12-29-version-coverage.md#q124-原生-778-与-774-共用可写世界)。

26.1 至 26.3 使用同一套工具。提供固定版本的本地 `server.jar` 和 `client.jar`，不传 `--registry` 时生成器会在本机重建注册表与地形标志，使用原版客户端的注册表加载器核对注册表编号和标签内容。26.3 也可传入 [26.3 投影生成器](generate_modern777.py) 已校验的注册表目录。

| 普通宿主参数 | 可接入版本 | 动态注册表 | 群系样点每节 | 全局方块状态位宽 |
|---|---|---:|---:|---:|
| `--compat-775 <表目录>` | 26.1、26.1.1、26.1.2 | 28 张 382 项 | 64 | 15 |
| `--compat-776 <表目录>` | 26.2 | 29 张 397 项 | 64 | 15 |
| `--compat-777 <表目录>` | 26.3 | 32 张 432 项 | 64 | 16 |
| `--compat-778 <表目录>` | 26.4 | 34 张 601 项 | 4096 | 16 |

```powershell
foreach ($protocol in 775, 776, 777) {
    $tables = "$batch/native$protocol-tables"
    $run = "$batch/native$protocol-run"
    python -B "$tools/generate_native778.py" --protocol $protocol --references "$batch/references" `
        --java $java --java25 $java25 --out $tables
    if ($LASTEXITCODE) { throw "protocol $protocol table build failed" }
    python -B "$tools/guard_native773.py" --protocol $protocol --host $exe --tables $tables `
        --out "$batch/native$protocol-guards"
    if ($LASTEXITCODE) { throw "protocol $protocol startup guard failed" }
    python -B "$tools/run_native773.py" --protocol $protocol --host $exe --classes java/rt/build/classes `
        --demo java/demo/build/classes --tables $tables --world "$batch/translated-340-02/astrium/backend/world" --out $run
    if ($LASTEXITCODE) { throw "protocol $protocol live test failed" }
    python -B "$tools/verify_native773.py" --protocol $protocol --run $run --tables $tables --java $java25 `
        --references "$batch/references" --out "$batch/native$protocol-replay"
    if ($LASTEXITCODE) { throw "protocol $protocol stock replay failed" }
}
```

775 只提供 26.1.2 核心包。26.1 和 26.1.1 的测试连接拒绝该包，使用完整 NBT 后各自移动、保存和重放。每个协议使用独立目录和固定摘要，不可混用。详见 [26.1 与 26.2](../../docs/audits/2026-12-29-version-coverage.md#q139-和-q140-原生-775776-可写世界) 和 [26.3](../../docs/audits/2026-12-29-version-coverage.md#q131-原生-777-与-774-共用可写世界) 的实测记录。

### 降版时拒绝不能表示的背包

774 玩家已有 773 不能表示的木矛时，适配器会在压缩与 Login Success 之前拒绝 773 登录。本测试也在副本中生成未知物品与损坏存档，逐字节核对登录遭拒前后的文件，最后换回 774 验证木矛及账号仍可使用。

```powershell
$options = @('--tables', "$batch/native773-tables", '--out', "$batch/native-guard-inventory")
python -B "$tools/guard_native_inventory.py" @options --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --world "$batch/translated-340-02/astrium/backend/world"
python -B "$tools/guard_native_inventory.py" @options --replay
```

### 三人同时在线的原生普通服测试

先按上文生成 773 和 778 两份表，再执行以下命令。`--replay` 仅需报告、宿主日志、玩家文件和双向转录，可移除运行目录中的 `server` 子目录。复核不会启动宿主。要换成 26.1.2、26.2 或 26.3，请同步更换 `--modern-protocol`、`--modern-tables` 和新输出路径。

旧版参数可改用 `--old-protocol 764 --old-tables <764 表目录>`。运行时加 `--controls` 会让两名玩家分别蹲下、起立、疾跑和停止，另外两端各自核对。764 到 767 还会在重新登录后核对旧版配方书的界面设置与已读键。回放会按原报告选择同样的检查。

```powershell
$room = "$batch/direct-mixed"
$opts = @('--tables773', "$batch/native773-tables", '--modern-tables', "$batch/native778-tables",
          '--modern-protocol', '778', '--out', $room)
python -B "$tools/run_native_mixed.py" @opts --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --world "$batch/translated-340-02/astrium/backend/world"
python -B "$tools/run_native_mixed.py" @opts --replay --java $java --java25 $java25 `
    --references "$batch/references" --stock-out "$batch/direct-mixed-verify"
```

普通 774 控制账户负责解锁配方。两个其他协议的账户直接发送移动、聊天、创造物品栏、放置和破坏包。三方分别核对玩家列表、实体坐标、金块状态和聊天发送者。最后构造 774 无对应项的物品，确认只拒绝该连接，随后以相同 UUID 和 774 协议重登，核对位置与物品数量。[三人测试证据](../../docs/audits/2026-12-29-version-coverage.md#q131-普通服三人同时在线)

### 工作台合成与共享箱重登

在已生成的本地适配表上运行 `--stations`。它使用同一张真实工作台和一个 27 格箱子。每人批量合成 68 块橡木板、检查过期点击与光标，再按玩家编号存入不同数量的下界之星。服务重启后以另一发行版和同一 UUID 进入并取回原物。验证会重新读取两份区域快照、每个玩家文件和双向包记录。

```powershell
$grid = @()
foreach ($p in 764..778) {
    if ($p -ne 774) { $grid += @("--tables$p", "$run/tables/native$($p)-tables") }
}
$stations = "$batch/stations"
python -B "$tools/run_native_pocket.py" @grid --stations --out $stations --host $exe `
    --classes java/rt/build/classes --demo java/demo/build/classes --world $world
python -B "$tools/run_native_pocket.py" @grid --stations --out $stations --replay @common `
    --stock-out "$batch/stations-stock"
```

[本轮报告](../../docs/audits/2026-12-29-version-coverage.md#q183-工作台与实体箱跨版本存取)单列原版重编码时改变槽位顺序的次数。回放只允许映射表键的先后顺序改变，逐格比对物品字节，并完整比对窗口编号、状态、点击方式、光标和余下字节。

### 九个发行版的 2×2 背包合成和跨协议重登

在上文五份适配表齐备后执行。第一轮用九个不同的账号依次进入同一个后端，实测原木合成、混合木板合成、过期修订回滚及逐槽背包更新。重启后所有账号使用不同的协议重登。复核检查两轮玩家文件和合成结果，对适配版本额外执行 8 个原版 JAR 的双向包回放。可逐个追加 `--tables764` 到 `--tables772` 及各自表目录。给两条命令都添加 `--stew` 并使用新输出路径，则改测可疑炖菜和组件跨版本持久化。详见[九版合成](../../docs/audits/2026-12-29-version-coverage.md#q140-九个发行版背包合成与重登)及[十二版组件验证](../../docs/audits/2026-12-29-version-coverage.md#q146-和-q148-十二版背包与组件存档)。

```powershell
$pocket = @('--out', "$batch/pocket")
foreach ($protocol in 773, 775, 776, 777, 778) {
    $pocket += @("--tables$protocol", "$batch/native$protocol-tables")
}
python -B "$tools/run_native_pocket.py" @pocket --host $exe --classes java/rt/build/classes `
    --demo java/demo/build/classes --world "$batch/translated-340-02/astrium/backend/world"
python -B "$tools/run_native_pocket.py" @pocket --replay --java $java --java25 $java25 `
    --references "$batch/references" --stock-out "$batch/pocket-verify"
```

复核同一宿主构建和原始世界生成的两份存档时，可在木料用例的 `--replay` 命令上添加 `--paired-stew <炖菜运行目录>`，并为 `--stock-out` 另选新目录。这样每个适配发行版只需启动一次原版 JVM。每条会话仍单独执行注册表加载、包解码、重编码与区块段检查。两组所用表的清单、宿主和世界摘要必须一致。

## ViaProxy 创造模式与跨进程存档

同一份 774 超平坦输入还可以用 [玩法探针](run_release_gameplay.py) 做三轮测试。要求出生点 `(8.5, 5, 8.5)` 周围是空地，草方块在 Y=4，新玩家第一格有 64 个石头。工具为每个标签分配独立的普通玩家、石头数量和测试坐标。第一轮用创造物品栏包写入快捷栏，向草方块上表面放置石头。关服重启后从区块和玩家菜单读取方块与数量，再修改数量并破坏同一块石头。第二次重启后逐个检查该位置为空气和快捷栏数量。每轮都核对服务端操作统计、退出保存的玩家 NBT、命令响应和客户端数据，全部写入只发生在新的运行目录中。

```powershell
$game = "$batch/release-gameplay-01"
python -B tools/minecraft-versions/run_release_gameplay.py `
    --catalog "$batch/staged-release-catalog.json" --references "$batch/references" `
    --java $java --via-jar $via --world "$batch/translated-340-02/astrium/backend/world" `
    --out $game
if ($LASTEXITCODE -ne 0) { throw 'Translated gameplay failed' }
python -B tools/minecraft-versions/replay_release_gameplay.py `
    --catalog "$batch/staged-release-catalog.json" --java $java --via-jar $via `
    --run $game --all --output "$game/replay.json"
```

开发时可以沿用上一节的 `--reference-report` 和 `--release`。离线复核需要保留运行目录中的原生程序、Java 类和副本世界。重放时可追加 `--archive "$game/offline-replay.zip"`，将复核所需文件写入新压缩包。解压至空目录后将 `--run` 指向该目录，使用相同清单、Java 和 ViaProxy 即可再次核对。该测试覆盖真实回环协议交互，不启动桌面客户端，未覆盖生存挖掘用时、任意物品组件或任意地形。

同一组命令在运行和重放时加 `--cross-release`，会在第二轮为每个账号匹配另一个协议的客户端。第三轮仍使用该账号原来的协议。保持用户名和离线 UUID 不变。子集也必须能逐一配对，不能只选协议号相同的补丁版。

### 箱子存取和拒绝失效操作

`--containers` 把三轮操作改成存入、取出和复查。独立的普通玩家先直连本机 774，用物品栏和放置包准备箱子。每个发行标签操作自己的格子，开箱时比对整整 27 格和玩家持有量。首次关服前存入，第一次重启后取回，第二次重启后检查箱中已空且玩家持有量正确。

1.12.2 至 1.16.5 使用两次左键，跟踪中间光标和最终清空。1.17 起使用数字键交换。固定 ViaProxy 内的 ViaBackwards 会为早于 1.17 的客户端把 `PICKUP` 以外的点击标为状态号 -1。原生 774 继续拒绝未匹配的菜单状态。可在运行和重放两端再加 `--reject-stale`，验证无效操作被拒、整箱未改变，随后仍能正常操作。1.17 本身没有状态号且使用新版点击格式，不计入该拒绝用例。

```powershell
$chests = "$batch/release-chests-01"
python -B tools/minecraft-versions/run_release_gameplay.py `
    --catalog "$batch/staged-release-catalog.json" --references "$batch/references" `
    --java $java --via-jar $via --world "$batch/translated-340-02/astrium/backend/world" `
    --containers --cross-release --out $chests
if ($LASTEXITCODE -ne 0) { throw 'Translated chest test failed' }
python -B tools/minecraft-versions/replay_release_gameplay.py `
    --catalog "$batch/staged-release-catalog.json" --java $java --via-jar $via `
    --run $chests --all --containers --cross-release --output "$chests/replay.json"
```

## 原生只读预览与导航

两种原生预览都在本机回环地址上离线运行。进入旁观模式后输入 `/preview` 查看帮助。用 `/preview where` 查看当前位置和区块，`/preview mark` 标记当前坐标和朝向，`/preview back` 返回标记，`/preview spawn` 返回出生点，`/preview clear` 删除标记。每个世界最多保留 128 个离线 UUID 的标记，每个 UUID 一处，写入一小时后过期。重连可取回，关服即清空。离线身份按用户名生成，未经过账号验证。

`--legacy-world` 始终读取 1.12.2 的 DataVersion 1343 存档。缺省选用协议 340，显式传入 `--legacy-protocol` 选择其他线协议。每个监听端口只接受选定协议，普通 774 监听器行为保持不变。

预览端的区块编码缓存默认 8 MiB，上限 256 项。可在 `--server-properties` 指定的文件中设置 `legacy-preview-cache-mib=0` 关闭，合法范围为 0 到 32。下次读取区块时检查区域文件身份。已经发送给在线客户端的区块不会主动撤回。下方的缓存回归只会在新建副本上替换区域文件，测试保留文件长度和修改时间的情况下能否正确识别外圈和出生点缺口。

| 客户端协议版本 | 可选协议号（依补丁顺序） | 地形范围 |
| --- | --- | --- |
| 1.12.2 | 340 | 原有 1.12.2 存档读取器 |
| 1.13 至 1.13.2 | 393、401、404 | 扁平化方块状态和 256 个整数群系 |
| 1.14 至 1.14.4 | 477、480、485、490、498 | 高度图、独立光照更新、区块缓存中心和半径 |
| 1.15 至 1.15.2 | 573、575、578 | 三维群系，每区块 4×4×64 个采样 |
| 1.16 至 1.16.5 | 735、736、751、753、754、754 | 单一主世界的维度和群系注册表，带填充位的高度图 |
| 1.17 与 1.17.1 | 755、756 | 按存档声明 Y=0..255，位集掩码，带长度的光照数组 |
| 1.18 至 1.18.2 | 757、757、758 | 16 段区块与内嵌群系、光照，显式模拟距离 |
| 1.19 至 1.19.4 | 759、760、760、761、762 | 命令与系统消息分离，按版本选择聊天与伤害注册表 |
| 1.20 与 1.20.1 | 763、763 | 传送门冷却、区块光照格式变更 |
| 1.20.2 至 1.20.4 | 764、765、765 | 登录确认、配置阶段、区块批次与回执，1.20.3 起使用二进制文本组件 |
| 1.20.5 至 1.21.1 | 766、766、767、767 | 已知数据包协商、按表发送注册信息和完整条目 |
| 1.21.2 至 1.21.4 | 768、768、769 | 传送速度、移动标志，1.21.4 起等待 Player Loaded |
| 1.21.5 至 1.21.8 | 770、771、772、772 | 三张带类型编号的高度图、隐式区块容器长度 |
| 1.21.9 至 1.21.11 | 773、773、774 | 出生点维度和朝向，1.21.11 环境属性与静态时间线 |
| 26.1 至 26.1.2 | 775、775、775 | 主世界时钟、独立流体计数和新版变体定义 |
| 26.2 与 26.3 | 776、777 | 独立登录会话 ID、按方块直接引用的永久燃烧集合，26.3 的小端字节光照掩码和带坐标的传送确认 |

1.13 起的预览限定经典超平坦样本，要求平原群系和空气、基岩、泥土、普通草方块。遇到未验证状态或方块实体时拒绝投影该区块。1.14 起还要求从底部连续存有区块段，避免猜测中间缺失部分的光照。出生点必需的 3×3 区块不满足条件时，宿主拒绝启动。无法读取的外围区块不下发，移动到缺口会退回之前的位置。这里没有新版本存档读取、世界生成和可写玩法。

默认不压缩。用 `--server-properties` 指定属性文件并写入 `network-compression-threshold=256` 可开启压缩。支持 `-1` 至 `2097152`，`-1` 禁用，`0` 压缩协商结束后的所有包。错误协议、无效用户名和满员连接都在压缩协商之前拒绝。自动验收同时记录两个方向的原始 Minecraft 帧和解压后包体，逐包检查阈值、zlib 结束位置与还原字节。

```powershell
$hostExe = 'build/native/msvc-x64-rel/mcchajian_host.exe'
$batch = 'build/tmp/minecraft-versions'
$legacy = "$batch/vanilla-1.12.2-spawn2/world"
& $hostExe --legacy-world $legacy --legacy-protocol 393 --net-port 26941 --hold-seconds 120
```

[自动导航验收](run_preview_navigation.py) 另起隔离宿主副本与自动分配的端口。下例使用固定 1.12.2 存档、26.4 普通地形以及此前由 Mojang 26.4 编解码器核对的参考帧。[重放工具](verify_legacy_preview.py) 在每个对应的官方服务端 JAR 内检查方块与群系注册表，用官方包编解码器逐帧校验双向记录。1.18 起的合包会先按内嵌清单校验服务器和依赖 JAR 再加载。1.x 使用 Java 21，26.x 使用 Java 25，输出目录均为新目录。

使用 `--legacy-release` 按发行标签单独运行，或用 `--legacy-protocol` 选择协议。共享协议的补丁版都看到该组最新版本名，各自开独立宿主和连接，各用自身的原版 JAR 检查。单版工具省略 `--legacy-threshold` 可重测无压缩的默认模式。1.20.2 起登录和配置期间占用容量，首屏 PLAY 成功发出后才计入 STATUS 在线人数。验收另测配置握手顺序、异常断开后的容量回收和在线计数。

[批量工具](run_preview_matrix.py) 按清单运行 52 个投影标签和 40 个协议。默认压缩阈值为 256，每次只运行一个原版 JVM。可设置 `--hosts 2` 并行运行两个轻量宿主，或重复 `--release 1.20.5 --release 1.20.6` 指定子集。输出包含 `summary.json`、`stock/result.json` 和仅包含证据的 `evidence.zip`。26.4 保留单独的官方普通地形预览入口。常规 1.21.11 宿主无需开启任何预览开关。

1.12.2 存档预览以 `view-distance` 为每个连接的上限，配置文件允许的预览范围为 2 到 8，默认 4。未发送客户端设置时使用该上限。1.20.2 起，配置阶段的最后一次有效设置决定初始视距。进入游戏后可以调整客户端视距，低于 2 时按 2 处理。已发送的重叠区块保留，缺失的存档区块不会生成。此设置只控制地形传输，旁观预览不运行实体模拟。

[视距测试](run_preview_views.py) 使用同一个 1.12.2 出生点样本。省略 `--protocol` 时依次验证 40 个协议，每次只启动一个回环宿主。测试检查半径变更、坐标越过负边界、批次确认、相同 UUID 重连和非法设置断开。使用 `--server-view 2` 时只检查服务端限幅、重连和非法设置。把 `--hold` 调大可在低速磁盘上延长每个宿主的存活时间。

[发送节奏测试](run_preview_pacing.py) 等待空闲客户端的心跳，并在支持批次确认的协议中通告每刻 0.5 块，延迟第二个批次的确认。加 `--timeout` 时还会故意漏掉最后一个确认，持续应答心跳，核对断开原因。复核时保持相同的测试选项，将 `--host` 换成 `--replay` 并指定已有结果目录。复核以录制的帧时间为准。仅测旧构建时使用 `--baseline`，该选项关闭速率断言。

```powershell
$java25 = "$batch/runtime-25/bin/java.exe"
python -B tools/minecraft-versions/run_preview_matrix.py --host $hostExe `
    --legacy-world $legacy --references "$batch/references" --java $java --java25 $java25 `
    --out "$batch/navigation-all"
if ($LASTEXITCODE -ne 0) { throw 'Preview matrix failed' }
python -B tools/minecraft-versions/run_preview_navigation.py --host $hostExe `
    --legacy-world $legacy --legacy-release 1.13 --out "$batch/navigation-1.13"
python -B tools/minecraft-versions/run_preview_cache.py --host $hostExe `
    --legacy-world $legacy --legacy-protocol 777 --hold 40 --repeats 8 `
    --out "$batch/preview-cache-777"
python -B tools/minecraft-versions/run_preview_views.py --host $hostExe `
    --legacy-world $legacy --protocol 340 477 764 777 --server-view 4 `
    --out "$batch/preview-views"
if ($LASTEXITCODE -ne 0) { throw 'Preview view test failed' }
python -B tools/minecraft-versions/replay_preview_views.py --legacy-world $legacy `
    --run "$batch/preview-views" --protocol 340 477 764 777 --server-view 4 `
    --output "$batch/preview-views/replay.json" --archive "$batch/preview-views/evidence.zip"
python -B tools/minecraft-versions/run_preview_pacing.py --host $hostExe `
    --legacy-world $legacy --idle --timeout --out "$batch/preview-paced"
python -B tools/minecraft-versions/verify_legacy_preview.py --java $java `
    --references "$batch/references" --run "$batch/navigation-1.13" --out "$batch/navigation-stock"
python -B tools/minecraft-versions/run_preview_navigation.py --host $hostExe `
    --modern-world "$batch/official-26-4-natural-04/server/world" `
    --registry "$batch/native-778-natural-wire-01/registry" `
    --oracle "$batch/native-778-roam-wire-A02" --out "$batch/navigation-778"
```

## 原生跨版本建造

`--legacy-world` 默认单席、只读。指定 `--legacy-preview-room <独立目录>` 可直接启动四席混合建造房间。同一块 1.12.2 平地支持清单 53 个发行版本、41 种协议。常规 1.21.11 和自然 26.4 预览仍使用各自独立的入口。房间绑定 `127.0.0.1`，使用离线身份，只应允许本机可信玩家接入。

```powershell
$hostExe = 'build/native/msvc-x64-rel/mcchajian_host.exe'
$batch = 'build/tmp/minecraft-versions'
$legacy = "$batch/vanilla-1.12.2-spawn2/world"
& $hostExe --legacy-world $legacy --legacy-preview-room "$batch/flat-creative" `
    --net-port 26941 --hold-seconds 300
```

- 使用 `--legacy-preview-sessions 2` 或 `3` 可以缩小房间。1.18 及以后的玩家需在客户端允许列表显示，队友才能看到其角色。更早的版本没有该选项。距离不超过 24 格时显示角色，超过 28 格时仅保留列表项。断开后释放角色与名字，姓名大小写不同也不能同时登录。
- 同一视野内可以看到对方手中材料、数量变化和挥手动作。26.3 起客户端不再单独上报挥手，服务器在成功建造或破坏时生成相应动作。对同一玩家最多每 100 毫秒展示一次，旧动作不会在重新进入视野时补播。
- 要保留原来的独立视角，改用 `--legacy-preview-build <独立目录>`。默认单席且仅接受选定协议，可用 `--legacy-preview-sessions 2` 至 `4` 增加席位，附加 `--legacy-preview-mixed` 允许根据握手协议选择版本。
- 建造限定带种子的 DataVersion 1343 经典平原。可读取空气、草方块、泥土和基岩，拒绝方块实体。默认固定出生点 3×3 区块。26.4 的此入口仍显示 256 格高的旧版平地。
- 可在启动时增加 `--legacy-preview-radius 2` 至 `6`，读取 5×5 至 13×13 范围内已保存的区块。每个玩家的 3×3 窗口随位置移动，窗口外的玩家实体会被移除。未分配槽位会保留为空，移入时纠正位置。出生点 3×3 需要完整。已分配区块若损坏或无法投影，宿主拒绝启动。请为不同半径使用独立目录。所有协议共享 `legacy-preview-cache-mib` 设置的缓存预算，默认 8 MiB，设为 0 可不保留已编码的区块。
- 在启用互见的房间可用 `/preview say <内容>` 发送消息。消息显示为带离线名字的系统文本，支持中文与表情，限 192 个 UTF-8 字节。只向允许列表显示、已启用完整聊天且无需内容过滤的同房玩家投递。每人间隔至少 500 毫秒，每位收件人最多排队 8 条，5 秒后过期。房间不保存聊天记录。测试脚本保留自己发送的消息及网络证据。
- 初始为 64 个石头。可使用石头、花岗岩、闪长岩、安山岩及后三者的磨制变种，限无额外数据的普通堆叠。可放置在完整支撑块旁的空气格中，不能占用出生位或其他玩家所在位置。只能破坏房间新增的方块。最长触及距离为 5 格，每位玩家每秒最多补充 20 次修改额度，突发上限 16 次。
- 从 1.21.4 至 26.4 的 14 个发行标签支持中键选取房间内的七种石材。优先选中已有快捷栏格，其次从主背包移到快捷栏，缺少材料时创建普通堆叠。超距、携带额外数据及选取不在清单中的地形会被拒绝，并发回服务端当前选择。
- 独立目录须在源存档外，末级目录可由宿主创建。锁与增量文件名为 `preview.lock` 和 `preview.dat`。确认写入后才向其他玩家发送变化。房间最多保留 4,096 个方块和 64 份非默认物品栏。每份物品栏包含 9 格快捷栏、27 格主背包和副手。支持切换手持栏位、按 F 交换双手物品并用副手建造。穿戴、合成、掉落和源世界容器未开放。以原种子、坐标、半径和地形重新启动时，可按离线 UUID 跨协议恢复物品。主背包、副手或房间共享箱有内容时保存为扩展记录，旧版宿主会拒绝读取。清空这些格子后，下一次正常保存自动恢复原格式。源世界、原版玩家 NBT、常规 774 的保存路径不变。
- 1.12.2 至 26.4 的建造玩家可用 `/preview chest` 打开房间共用的 27 格虚拟箱。支持左右键拿取、拆分、放入空格或合并同类堆叠，Shift 点击快速移动，数字键 1 至 9 交换快捷栏。物品限同样的七种石材。拖拽、丢弃、克隆和任意组件不在支持范围内。第一次拿取只对操作者显示鼠标上的堆叠，放入时才原子保存来源和目标。关窗、断线或另一人先提交会取消未完成的选择。客户端状态过期或预测不符时，宿主发回完整内容。
- 1.17.1 及以上玩家可以同时打开共享箱。更早版本没有窗口状态号，需要在其他玩家关窗后独占箱子，关窗、断开或空闲 60 秒自动释放。1.12.2 至 1.16.5 额外使用旧版交易号和拒绝确认。1.17 则核对每个更改槽位及光标。所有版本使用同一份房间数据，轮流取放时无需重启。
- [单席测试](run_legacy_build.py) 在 53 个独立宿主进程间传递同一建造目录，每个版本分别完成建造、另一 UUID 读取和原 UUID 重连。[混合房间测试](run_legacy_shared.py) 在同一宿主同时接入不同协议玩家，核对跨版本放置与破坏、空间占用、满员、重复身份和被动断开。两项都实际等待心跳并留存双向网络记录。使用 `--no-heartbeat` 仅能做快速诊断，不能通过全量验收。
- 第一项使用[固定包号](legacy_build_packets.json)，也可追加 `--java $java --via-jar $via` 从对应 ViaProxy 3.5.0 枚举重新提取并比对哈希。两项实测都直接连接 AstriumCore，运行时不需要代理。离线验收读取固定官方 JAR，检查 26.4 延后到登录确认后的压缩切换、注册表和双向逐包重编码。未指定 Java 时仅执行 Python 帧重放。

```powershell
$java = (Get-Command java -CommandType Application).Source  # Java 21
$java25 = "$batch/runtime-25/bin/java.exe"
foreach ($kind in @('build', 'shared')) {
    $capture = "$batch/flat-$kind"
    $extra = @('--inventory')
    if ($kind -eq 'shared') { $extra += @('--room', '--chat', '--hands', '--radius', '6') }
    python -B "tools/minecraft-versions/run_legacy_$kind.py" --host $hostExe `
        --world $legacy --out $capture @extra
    if ($LASTEXITCODE -ne 0) { throw "Direct $kind run failed" }
    python -B "tools/minecraft-versions/verify_legacy_$kind.py" --run $capture --full --archive `
        --out "$capture/verified" --java $java --java25 $java25 --references "$batch/references" `
        --stock-cache "$capture/receipts" @extra
    if ($LASTEXITCODE -ne 0) { throw "Direct $kind replay failed" }
}

# 仅在新建的工作副本注入缺块与损坏。复核原始世界未改变、重启能恢复数据。
python -B tools/minecraft-versions/run_legacy_frozen.py --host $hostExe --world $legacy `
    --out "$batch/flat-frozen" --archive
if ($LASTEXITCODE -ne 0) { throw 'Frozen room isolation failed' }

$pick = "$batch/flat-pick"
python -B tools/minecraft-versions/run_legacy_build.py --host $hostExe --world $legacy --out $pick --pick
if ($LASTEXITCODE -ne 0) { throw 'Direct pick test failed' }
python -B tools/minecraft-versions/verify_legacy_build.py --run $pick --out "$pick/verified" `
    --pick --all-picks --archive --java $java --java25 $java25 --references "$batch/references"
if ($LASTEXITCODE -ne 0) { throw 'Direct pick replay failed' }

$chest = "$batch/flat-chest"
python -B tools/minecraft-versions/run_legacy_shared.py --host $hostExe --world $legacy `
    --out $chest --room --hands --chest --hold 365
if ($LASTEXITCODE -ne 0) { throw 'Direct chest test failed' }
python -B tools/minecraft-versions/verify_legacy_shared.py --run $chest --out "$chest/verified" `
    --room --hands --inventory --chest --old-chests --all-chests --full --archive --stock-cache "$chest/receipts" `
    --java $java --java25 $java25 --references "$batch/references"
if ($LASTEXITCODE -ne 0) { throw 'Direct chest replay failed' }
```

每次实测使用新目录。复核时可将 `evidence.zip` 解压到空目录后传给 `--run`，官方 JAR 由本地 `--references` 提供。缓存按发行标签、报告哈希、编解码适配器和固定制品标识分开，仍会重新核对原始网络数据与存档样本。要强制重新调用所有官方编解码器，换用新缓存目录。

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
| 1.13 / protocol 393 探针 | 已通过两套独立 ViaProxy 连接 Mojang 与 Astrium 1.21.11 后端，逐端验证进服、区块、传送与心跳 | [双端工具](run_play393_dual.py) · [本地实测](../../build/tmp/continuation/versions/393-dual03/run-report.json) |
| 53 个正式版经 ViaProxy 到 774 的 PLAY | 53 次独立登录，覆盖 41 个协议，各自解码 117 个不同区块并验证移动、命令和玩家保存。只覆盖线协议路径 | [实测](../../build/tmp/continuation/versions/matrix-confirm03/report.json) · [重放](../../build/tmp/continuation/versions/matrix-confirm03/replay.json) |
| 1.12.2 至 1.21.11 原生投影预览 | 47 个发行标签、37 个协议，六批合计 188 个完整会话、19,443 个双向包体的原版编解码对照 | [版本范围和边界](../../docs/audits/2026-12-29-version-coverage.md#原生只读预览的版本对照) |
| 1.21.11 原生 774 | 保留官方客户端到 Astrium、Paper、CraftBukkit 的双向帧及回声记录；用支持 778 的同一构建复验双客户端 PLAY、区块与玩家保存，默认监听仍拒绝 340/778 登录 | [三端验收](<../../docs/10轮三端流量验收记录.md>) · [回声验收](<../../tests/astrium-echo/README.md>) · [同构建 774 对照](<../../build/tmp/server-play-bench/native-778-774-regression-01/summary.json>) · [默认端口分流](<../../build/tmp/server-play-bench/native-778-774-gate-01/astrium/result.json>) |
| 26.4 官方客户端对 Mojang | Java 25 原版客户端加载外部模组后加入 Mojang；C++ 登录、配置、PLAY 与地形编码各有原版编解码器复核 | [Mojang GUI](../../build/tmp/minecraft-versions/official-26-4-gui-04/result.json) · [778 登录](../../native/tests/modern778_verify.py) · [778 配置](../../native/tests/modern778_config_verify.py) · [778 PLAY](../../native/tests/modern778_play_verify.py) |
| 26.4 原生 778，超平坦 | 官方客户端不经 ViaProxy 直连，实读 5×5 存档区块；旁观、移动、心跳、正常退出及全部 29 个源世界文件哈希验证通过 | [GUI 验收](<../../build/tmp/minecraft-versions/native-778-direct-02/result.json>) · [宿主退出](<../../build/tmp/minecraft-versions/native-778-direct-host-02/result.json>) · [普通地形版构建的超平坦回归](<../../build/tmp/minecraft-versions/native-778-flat-regression-03/result.json>) |
| 26.4 原生 778，普通主世界 | 官方客户端直连，实读出生点 5×5；逐格对照 25 个实发区块，核对方块状态、逐格群系、高度图、光照和两种方块实体；30 个源存档文件哈希不变 | [GUI 验收](<../../build/tmp/minecraft-versions/native-778-direct-natural-01/result.json>) · [原版逐格对照](<../../build/tmp/minecraft-versions/natural-778-stock-verify/native-778-natural-wire-01.txt#L3-L29>) · [关服与存档哈希](<../../build/tmp/minecraft-versions/native-778-direct-natural-01-host/result.json>) |
| 26.4 原生 778，有界动态窗口 | 显式开启后只加载、卸载视野差集。28 次线协议切换及往返通过；现已用官方 GUI 测试夹具完成半径 5 的出程、回程、七个批次确认及干净退出 | [线协议往返](<../../build/tmp/minecraft-versions/native-778-roam-wire-A02/result.json#L5089-L5108>) · [原版区块对照](<../../build/tmp/minecraft-versions/native-778-roam-wire-A02/stock-comparison.log#L131>) · [官方 GUI 往返](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/result.json>) · [宿主退出和 30 个存档哈希](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03-host/result.json>) · [客户端键控事件](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/control/input.txt>) · [鼠标隔离校验](<../../build/tmp/minecraft-versions/native-778-direct-roam-script-r30-03/mouse-proof.json>) |
| 26.4 原生 778，独立只读旁观会话 | 默认仍为 1；显式开启可同时接入最多 4 路。双会话分别控制移动和区块批次，满员拒绝、断开补位及共享缓存均有线协议证据 | [双会话隔离](<../../build/tmp/minecraft-versions/native-778-sessions-test-cap2-01/result.json>) · [四会话上限](<../../build/tmp/minecraft-versions/native-778-preview-r24-cap4-01/result.json>) |

1.12.2 的原生 C++ 入口默认在回环地址上提供单人只读旁观预览。它要求存档有完整的出生点区块范围，源世界保持原样。1.12.2 的一次原始抓包记录了约 `0.512` 格客户端输入位移和匹配心跳。另一轮完整退出的抓包证明登录、区块和心跳，记录位移为 `0.0`。另可显式开启[原生跨版本建造](#原生跨版本建造)。 [有位移抓包](../../build/tmp/minecraft-versions/native-340-gui-03/frames.jsonl) · [完整退出抓包](../../build/tmp/minecraft-versions/native-340-gui-05/result.json)

26.4 的状态探针已通过。首次官方 GUI 经 ViaProxy 连接 AstriumCore 时，1.21.11 后端在客户端未命中核心包的情况下只发了 3 个注册表，导致客户端配置失败。修复后后端在 `core=no` 分支发送 23 个注册表 / 371 个带完整 NBT 的条目与 602 个标签；相同路线复测已进 PLAY，服务端接受客户端位置和心跳，客户端插件收到 `CLIENT_START` 和 `CLIENT_TICK`，源世界哈希未变。这是协议转换接入，不是原生 26.4 或完整玩法验收。 [首次失败日志](../../build/tmp/minecraft-versions/translated-778-gui-01/client.log#L136) · [修复后注册表日志](../../build/tmp/minecraft-versions/translated-778-gui-02/server.log#L79) · [复测结果](../../build/tmp/minecraft-versions/translated-778-gui-02/result.json)

## 26.4 原生预览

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
- 默认使用本机回环地址和单会话离线只读旁观预览。普通地形仅验证 26.4 默认主世界存档，方块实体仅支持已对照的宝箱和刷怪笼。多个会话可共用地形，玩家互见需另行开启。预览不生成区块、不运行生存玩法，也不进入常规 774 的玩家注册、世界保存或插件生命周期。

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

### 26.4 旁观者互见（显式启用）

在支持此功能的新构建中，同时传入 `--modern-preview-sessions 2` 至 `4` 和 `--modern-preview-presence`。默认关闭互见。启用后，客户端需要在 CONFIG 或 PLAY 中允许列名。未提供设置或禁止列名的连接仍可查看已同意列名的玩家，其他人看不到该连接的名称和实体。在线人数统计仍包含隐藏连接。同一预览内拒绝重复的离线身份和仅大小写不同的重名。

旁观者完成自身区块、载入和传送确认后进入玩家列表。只有对方位于接收者的 5×5 区块窗口内时才下发玩家实体与移动姿态。超出窗口时只保留列表项。窗口切换中的未确认位姿不会提前公开。断开连接或撤回列名许可后，其他观察者会依次移除玩家实体和列表项。该功能没有玩家碰撞、攻击、皮肤下载或跨世界同步。

使用新构建运行[多人探针](run_preview_presence.py)，再用[回放工具](verify_preview_presence.py)核对收发记录。加上本地 Java 25 和固定发行包路径可进一步逐帧调用 26.4 官方客户端和服务端编解码器。探针不启动游戏窗口。

```powershell
$room = "$batch/preview-rooms"
python -B tools/minecraft-versions/run_preview_presence.py --host $hostExe `
    --modern-world "$batch/official-26-4-natural-04/server/world" `
    --registry "$batch/native-778-natural-wire-01/registry" `
    --oracle "$batch/native-778-roam-wire-A02" --second-room --timeout --out $room
if ($LASTEXITCODE -ne 0) { throw 'Spectator presence test failed' }
python -B tools/minecraft-versions/verify_preview_presence.py --run $room --out "$room/verified" `
    --full --archive --java "$batch/runtime-25/bin/java.exe" --references "$batch/references"
```

### 26.4 多人创造建造（显式启用）

默认预览继续只读。需要共同建造时，给直接监听回环地址的 778 入口同时传入 `--modern-preview-sessions 2` 至 `4`、`--modern-preview-presence` 和 `--modern-preview-build <独立目录>`。该目录须在存档和注册表目录之外，父目录已存在，末级目录可留空或由宿主新建。请使用固定的源世界、种子和漫游半径重开同一目录。房间会比对预读区块的完整 SHA-256 指纹，遇到文件损坏、来源不符或目录已被另一宿主占用时拒绝启动。

每位离线玩家初始持有一组石头。九格快捷栏、27 格主背包和副手接受石头、花岗岩、闪长岩、安山岩，以及后三者的磨制变种，每格最多 64 个，限无额外组件的普通堆叠。玩家可以在已有完整支撑块的相邻空气处放置材料，并破坏本房间玩家所放的方块。同一视野内可以看到其他玩家的手持物品和挥手。越距操作、重复序号、未确认区块以及破坏原地形的请求不会修改存档。下次进入会恢复该离线 UUID 的物品栏。离线身份不提供账户认证，此入口只适合本机可信玩家。

一个房间最多保留 4,096 个新增方块和 64 份非默认物品栏。输入 `/preview chest` 可以使用同一建造目录中的 27 格共享箱。每次操作先写入独立目录的 `preview.dat`，原子替换成功后才向其他玩家同步。MCA、玩家 NBT 和注册表保持只读。各客户端在传送与区块确认后收到可见范围内的改动。当前没有生存掉落、源存档容器交互、动态光照重算或物理模拟。使用常规 774 入口的原版存档不会看到这些增量。

下例使用固定自然世界的草地区域。它运行三个独立宿主进程，核验两位玩家切换区块、断线重入、放置、破坏和快捷栏存取，最后独立解析持久文件与双向 TCP 记录。每次运行选择新的输出目录。

```powershell
$room = "$batch/preview-build"
python -B tools/minecraft-versions/run_preview_build.py --host $hostExe `
    --modern-world "$batch/official-26-4-natural-04/server/world" `
    --registry "$batch/native-778-natural-wire-01/registry" `
    --oracle "$batch/native-778-roam-wire-A02" --out $room
if ($LASTEXITCODE -ne 0) { throw 'Creative preview test failed' }
python -B tools/minecraft-versions/verify_preview_build.py --run $room --out "$room/verified" `
    --hands --archive --java "$batch/runtime-25/bin/java.exe" --references "$batch/references"
```

### 26.3 与 26.4 共用天然世界

给 `--modern-world` 增加 `--modern-preview-26-3 <目录>` 后，26.3 与 26.4 的客户端可直接进入同一份 26.4 主世界。默认仅限旁观。开启多人互见和建造时，共享同一组席位、离线身份、物品栏、方块增量及持久文件。常规 774 监听器不受此参数影响。未指定时，天然世界仍只接受 26.4。

此入口只读取指定范围内已生成的 26.4 标准噪声地形。每种协议各自保留一份只读区块缓存，各限 32 MiB。状态按完整方块名称、属性和空气与流体标记匹配。遇到 26.3 无法表示的方块或群系，宿主在打开建造目录前拒绝启动并报告区块坐标。26.4 每个方块存储一个群系，26.3 每 4×4×4 格只有一个采样点。旧版视图读取各立方体内偏移 (2,2,2) 的值，颜色与群系边界可能不同。宿主不会把采样数据回写到源地图。

下例在新目录中生成并检查注册表，然后依次启动七个独立宿主进程，验证两种协议共同旁观、双人建造、共享箱存取和五次建造重启。去掉 `--chest` 可跳过最后三轮。重放读取双方实际 TCP 数据。官方客户端与服务端 JAR 分别检查双向包，并用原版区块编解码器和磁盘 NBT 核对两种视图。需要本地 26.3、26.4 官方制品和 Java 25。不给脚本传入外部地址。

```powershell
$natural = "$batch/official-26-4-natural-04/server/world"
$registry = "$batch/native-778-natural-wire-01/registry"
$run = "$batch/projected-natural"
python -B tools/minecraft-versions/run_modern_projection.py --host $hostExe --modern-world $natural `
    --registry $registry --oracle "$batch/native-778-roam-wire-A02" --out $run --chest `
    --java "$batch/runtime-25/bin/java.exe" --references "$batch/references"
if ($LASTEXITCODE -ne 0) { throw 'Projected natural terrain check failed' }

# 只在新目录中修改专用副本，验证默认门禁、制品校验和无法映射的 26.4 地形。
python -B tools/minecraft-versions/run_projection_guards.py --host $hostExe --modern-world $natural `
    --registry $registry --registry-777 "$run/generated-777" --out "$batch/projected-guards"
if ($LASTEXITCODE -ne 0) { throw 'Projected terrain guard failed' }

& $hostExe --modern-world $natural --modern-registry $registry `
    --modern-preview-26-3 "$run/generated-777" --modern-roam-radius 3 `
    --modern-preview-sessions 2 --modern-preview-presence --modern-preview-build "$batch/projected-room" `
    --bind-ip 127.0.0.1 --net-port 26942 --hold-seconds 300
```

已有注册表时给实测脚本增加 `--registry-777 <目录>` 可以复用。只生成注册表时使用 [generate_modern777.py](generate_modern777.py)，传入 `--java`、`--references`、`--registry` 和新建的 `--out`。轻量复核可将证据包解压到空目录后运行 `verify_modern_projection.py --run <解压目录> --out <新目录>`。官方 JAR 逐格复核还需要原始运行目录中的世界和区块样本。

[启动保护测试](run_projection_guards.py) 使用该样本的 (0,0) 区块，将专用副本中的一处石头换成雪砖，另一轮把一个丛林群系换成冰洞。两个副本先分别通过 26.4 单版本启动，再要求 26.3 投影在打开建造目录和监听端口前准确报出坐标。另有三次单独修改注册表或转换表的校验测试，以及重复参数、缺失参数、空目录名和建造目录嵌套检查。运行时保留原始输入、每次启动日志和摘要，结束时复核副本已还原。使用现成注册表时将示例中的 `"$run/generated-777"` 换成实际目录。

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
