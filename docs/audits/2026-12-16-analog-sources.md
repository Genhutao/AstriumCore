# 比较器的方块状态读数（task-203，2026-12-16）

本轮接入 43 种方块的 407 个状态。独立 DLL 探针 **1817/1817**，回环 PLAY 协议 **10/10**，既有红石 round2 **50/50**、round3 含陷阱箱 **48/48**。没有改 Java、GUI、共享内存或 C ABI。

## 缺口与依据

原先 `comparator_input_signal` 两次只调用 `container_analog_signal`；既有容器、比较/减法、侧输入、两刻调度和信号缓存均可复用。仅靠普通六邻居更新，源和比较器之间的石块没有变化时不会继续向比较器传播。此次将状态型和容器型读数接到同一个输入入口，状态源读数发生变化或移除时，复用水平四向的比较器调度逻辑；只对状态源查询结果不同的写入执行该额外通知。

参考为只读的 Paper 1.21.11 反编译源码，以下路径相对 `J:/MC-chajian/build/tmp/decompiled/net/minecraft/world/level/`。没有以旧宿主输出倒推公式，也未另起 Paper 做全矩阵差分。

| 来源 | 状态与期望 | 依据（`block/` 下） |
| --- | --- | --- |
| 炼药锅 | 空 0；水/细雪读 `level` 1..3；熔岩 3 | `AbstractCauldronBlock.java:74–76`、`CauldronBlock.java:15`、`state/BlockBehaviour.java:329–331`、`LayeredCauldronBlock.java:157–159`、`LavaCauldronBlock.java:59–61`、`Blocks.java:2600–2612` |
| 堆肥桶 | `level` 0..8，含就绪态 8 | `ComposterBlock.java:386–388` |
| 蛋糕 | `(7 - bites) * 2`，0..6 口对应 14..2；17 种蜡烛蛋糕不分 lit 均为 14 | `CakeBlock.java:39,150–155`、`CandleCakeBlock.java:132–134` |
| 重生锚 | `floor(charges × 15 / 4)` → 0、3、7、11、15 | `RespawnAnchorBlock.java:221–231`、`state/properties/BlockStateProperties.java:121–123` |
| 蜂巢、蜂箱 | `honey_level` 0..5 | `BeehiveBlock.java:89–91`、`Blocks.java:5825–5832` |
| 末地传送门框 | `eye` 为真时 15，否则 0 | `EndPortalFrameBlock.java:66–68` |
| 铜灯各氧化及涂蜡变体 | `lit` 为真时 15，否则 0；不取 `powered` | `CopperBulbBlock.java:71–73` |
| 铜傀儡雕像各变体 | `copper_golem_pose` standing/sitting/running/star → 1/2/3/4；与朝向、含水无关 | `CopperGolemStatueBlock.java:52–54,148–150,187–191`、`Blocks.java:6518–6560` |

- `block/ComparatorBlock.java:79–125,155–165`：直接读数包括 0 在内都覆盖普通输入；只有第一格无读数、普通输入小于 15 且第一格导电，才允许读取第二格。侧输入大于主输入时输出 0；相等时 compare 保留原值、subtract 为 0。使用原有 2 tick 调度，右键切模式仍走既有交互队列。
- `Level.java:992–996,1742–1755`：水平四向通知，直邻或隔一个导体。宿主空闲时仍调用 tick pump，却跳过空队列的 updates tick（`native/src/host/main.cpp:969–982,2695–2702`），故状态通知取两者较新时刻，避免在空闲后的首刻提前生效。移除旧源也重算，防止隔石残留旧功率。
- `block/Blocks.java:626–638,2027,2153,2718,3265,4440,4490,6120,6399,6438,7034,7052`：FULL 面不能单独证明导电，比较器读数与通知共同排除玻璃、树叶、冰、萤石、海晶灯、信标、侦测器及铜格栅/铜灯。其他普通红石元件的导电判定未改。

## 实现边界与检查

目标 C++20：`native/CMakeLists.txt:18–20`，实际 `build/native/msvc-x64-rel.staging/build.ninja:117` 是 `-std:c++20 /W4 /utf-8`。改动范围限 `native/src/world/redstone.cpp`、头文件注释、独立探针和本记录。功能检查未发现新增 P0；原先缺失状态源及跨导体通知作为一个玩法缺口处理，不声称性能提升。

| 检查点 | 为什么 / 反例 → 采用做法 | 证据（`redstone.cpp`，C++20） |
| --- | --- | --- |
| 所有权 | 表不持有世界或注册表字符串，避免悬空引用；裸分配 → `std::array` 静态值 | 327–333 |
| 移动/视图 | 属性只在安装时借阅，避免跨作用域持有临时字符串；复制字符串 → 局部 `string_view` | 3247–3250,3283–3286 |
| 错误处理 | 缺属性或无法解码不能视为合法 0；忽略错误 → 既有安装失败返回值 | 3272–3301,3941 |
| 时间与内存 | 不逐刻字符串解析；固定 u16 索引表占 65536 字节，查询 O(1)，只有读数变化才额外查水平四邻，最多向外两格 | 329–332,3701–3703,3851–3867 |
| 容器与算法 | 不按单一默认态或硬编码 ID 取值；安装时检查布局往返及区间，再逐状态填表 | 3245–3304 |
| 并发 | 连接线程不直接排刻；安装期构表、tick 线程复用通知和既有缓存 | 3696–3703,3851–3867,4112 |
| 模板与编译期 | 用固定的 u16 状态域确定数组大小，不用运行期变长数组 | 329 |
| 标准边界 | 仅用 C++20 及以下标准库，如 `string_view::ends_with`，无编译器扩展 | 3253–3269 |
| 类型和 ABI | 有效 0 与无读数 -1 不混淆；坐标先做 64 位加法，再按 `get_state` 越界为空气的契约窄化；接口只改注释 | 1345–1373,3851–3867；`redstone.h:22–27,42–43` |

## 复现和实测

在工作树根目录按下面的 PowerShell 命令复现。并行开发时先协调全局构建锁，`$d` 使用未占用的新目录。仅复制只读夹具；Java 复用现成的 runtime 和 demo class，不运行 javac。`--host` 可省略以仅执行原生探针。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
$d = 'build/analog8-repro'
New-Item -ItemType Directory -Path "$d/after", "$d/world" -Force | Out-Null
Copy-Item build/native/msvc-x64-rel/*.dll,build/native/msvc-x64-rel/*.exe "$d/after/"
Copy-Item J:/MC-chajian/fixtures/world-20261209/region,J:/MC-chajian/fixtures/world-20261209/data,J:/MC-chajian/fixtures/world-20261209/level.dat "$d/world/" -Recurse
Copy-Item java/rt/build/classes "$d/classes" -Recurse
Copy-Item java/demo/build/classes/com/mcchajian/demo "$d/classes/com/mcchajian/" -Recurse
python -B -X utf8 tools/server-bench/analog_sources_probe.py --dll "$d/after/mcchajian_bridge.dll" --region "$d/world/region" --host "$d/after/mcchajian_host.exe" --classes "$d/classes"
python -B -X utf8 tools/server-bench/redstone_round2_probe.py --dll "$d/after/mcchajian_bridge.dll" --region "$d/world/region"
Copy-Item build/redstone-oracle/run-round3/oracle-world/region "$d/trapped-region" -Recurse
python -B -X utf8 tools/server-bench/redstone_round3_probe.py --dll "$d/after/mcchajian_bridge.dll" --region "$d/world/region" --trapped-region "$d/trapped-region"
git -c core.whitespace=cr-at-eol diff --check -- native/src/world/redstone.cpp native/src/world/redstone.h
```

- 同一探针、同一复制的 region，变更前留存 DLL（SHA-256 前 12 位 `c52292539dbe`）275 过、1542 失败，exit 1；本轮 DLL（`14c64549d81c`）1817 过、0 失败，exit 0，`comparator_writes=286 wire_writes=3618`。两份 DLL 是并行工作树构建快照，不作为纯性能对照。
- 枚举注册表 43 种、407 个不同 state。每种在直邻、隔石两路只改源，逐次检查 +1 仍为上一读数，+2 比较器 powered 和两格线功率正确（相同期望间插入反向读数）。补测非导体、两格阻隔、普通 15 优先级、同 tick 多次修改、移除、50 tick 空闲、减法及比较等值、级联侧输入和交互切模式。实际走 store、规则、调度和写回，不调用内部读数函数。
- 隔离宿主 `build/analog-play-x8ed66ct/host.log`：回环连接协议 774，`/setblock` 只改 x=2，x=3 石，x=4 比较器，客户端解析 x=5、6 的 0x08/0x52 下游更新而非命令回复。首格依次 1、2、3、0、8、14、4、7、15、0；第二格读数按 1 衰减，首例未变化不要求发包。10/10，宿主自然退出 0。试跑中先补齐缺少的 demo class 副本，再移除对可选 `/cmdstate` 插件的依赖；最终验证不需要额外插件。
- `build/analog8/round2.log` 50/50，`build/analog8/trapped.log` 48/48，含 Paper 旧夹具陷阱箱线功率 10。构建成功，原有 `piston_is_pushable` 的 x、z 两处 C4100 未改。上述两个原生文件在索引和工作区均为 CRLF，保留现有换行；`git -c core.whitespace=cr-at-eol diff --check` 通过。

限制：只读既有状态，不实现充能、进食、堆肥成熟、铜灯翻转等产生状态的交互；未增加依赖实体/NBT 的特殊源或比较器输出持久化，不保证所有复杂形状的逐态导电性。未跑 sanitizer、压力测试或新的 Paper 实机对照。
