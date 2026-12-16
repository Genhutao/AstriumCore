# 铜灯：红石翻转、保持和光照（task-205）

原先只按 `lit` 提供比较器读数，未接供电响应。8 种变体现在都在无电→有电时翻转亮灭，有电→无电只清 `powered`，持续供电或重复通知不写回。旧 DLL（SHA-256 前 12 位 `14c64549d81c`）同探针 145 过、175 失败；本次 `354407b62001` 为 **320/320**。未改 Java、光照引擎、协议、共享 ABI 或默认启动参数。

## 依据和实现

只读 1.21.11 反编译目录 `J:/MC-chajian/build/tmp/decompiled/net/minecraft/world/level/`：`block/CopperBulbBlock.java:28–57,65–73`（不同方块的 onPlace、neighborChanged、checkAndFlip、读数），`SignalGetter.java:65–78`（六向邻居及导电），`block/Blocks.java:6430–6465`（非导体，正常/斑驳/锈蚀/氧化及对应涂蜡），`block/WeatheringCopperBulbBlock.java:11,25–32`（继承），`block/ComparatorBlock.java:79–125,156–164`（输入及延迟）。不是新跑的 Paper 实机差分。

- `native/src/world/redstone.cpp:284–296,424–435,3272–3343`：在已有比较器安装循环中按注册表属性名校验 8 个变体，用方块下标查固定描述表。六面 FULL 不是导体证明，铜灯不能把拉杆强信号传给另一侧的线。
- `rule_lamp:2600–2620` 复用六向供电，比较 `powered` 后一次性返回最终状态；`on_world_change_impl:3736–3752` 在新放入且供电不符时补一次本格更新。引擎下一次处理到期队列时重读真实世界，不直接重入写、不新增时钟/常驻坐标扫描。`lit` 改变走既有比较器调度和宿主 observer；`native/src/host/main.cpp:934–959` 写成功才广播并标光照。`redstone.h` 只补注释。
- C++20：`native/CMakeLists.txt:18–20` 与 `build/native/msvc-x64-rel.staging/build.ninja:117` 的 `-std:c++20 /W4` 一致。审查：静态值持有，无手工分配/移动；只借用安装期名称、运行期只读布局；无效槽位或布尔域拒绝安装；固定 `array` 和边界检查替代按位置建表；单 tick 线程沿用引擎写入，接口/统计结构不变。无性能增益或 sanitizer 结论。

## 三层实测

| 层 | 结果 |
| --- | --- |
| 注册表/光学元数据 | 8 种各 4 个不同状态，默认两项均 false；亮起、断电保持、再次通电熄灭、再次断电对应 `mc_light_state_changes` 为 1/0/1/0。 |
| 原生 store、规则和光照 | 真实 `mc_redstone_interact` 拉杆驱动。每次变化铜灯仅写一次，T 与 T+1 两路输出不变，T+2 直连和隔石比较器下游线均为 15 或 0。`mc_light_domain_build/get` 从已提交世界全量计算：铜灯/邻格空气 15/14、12/11、8/7、4/3，涂蜡同值，断电保持，熄灭均 0/0。另测六面、单刻脉冲、多电源、红石线输入、带电放置、非导体对照。200 个空闲 tick 前后 notified/applied/scheduled/dropped/pending 均为 1409/129/41/0/0。 |
| 客户端实际收包 | 隔离宿主，回环 PLAY 774，`/setblock` 只切拉杆，检查 0x08/0x52 铜灯和下游线。32 次变更中有 16 次亮灭，逐次解析 **0x2F** 的区块、四个掩码和 2048 字节光照数组，读 `(5,200,6)`、`(5,200,5)` 两点，与上行一致。空段标志才代表清零，未携带该段不算 0。断电保持另外观察 180 ms，目标段无方块光更新、下游线未变。宿主正常退出 0。 |

## 复跑

工作树根目录，预先在 `build/bulb8/` 准备独立 `world/region`（复制夹具 `world-20261209` 的 region、level.dat、data）和 `after/` 子目录；`build/analog8/classes` 为原有 `java/rt/build/classes` 与 `java/demo/build/classes` 的合并副本；`build/analog8/trapped/region` 为既有 round3 Paper 夹具副本。共享构建按锁排队，执行用副本。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
Copy-Item build/native/msvc-x64-rel/mcchajian_bridge.dll,build/native/msvc-x64-rel/mcchajian_host.exe build/bulb8/after/
$a = @('--dll','build/bulb8/after/mcchajian_bridge.dll','--region','build/bulb8/world/region')
python -B -X utf8 tools/server-bench/copper_bulb_probe.py @a --host build/bulb8/after/mcchajian_host.exe --classes build/analog8/classes
python -B -X utf8 tools/server-bench/analog_sources_probe.py @a
python -B -X utf8 tools/server-bench/redstone_round2_probe.py @a
python -B -X utf8 tools/server-bench/redstone_round3_probe.py @a --trapped-region build/analog8/trapped/region
git -c core.whitespace=cr-at-eol diff --check -- native/src/world/redstone.cpp native/src/world/redstone.h
```

原生构建成功；原有活塞函数 x/z 两处 C4100，脚本因 Java classes 比源码旧跳过可选 CDS。既有 analog **1817/1817**、round2 **50/50**、round3 含陷阱箱 **48/48**。本次日志在 `build/bulb8/`（`build.log`、`original-final.log`、`retest.log`、`round2.log`、`round3.log`）。试跑发现命令回复可早于放置状态包，最终探针等待初始状态包再切换拉杆。限制：不含翻转音效、自然氧化或 Bukkit 事件；同一位置在单次队列处理前连续写入的短脉冲仍受既有邻居去重语义约束。
