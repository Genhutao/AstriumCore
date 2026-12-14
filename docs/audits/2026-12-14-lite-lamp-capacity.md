# 红石灯延迟熄灭容量边界修复：check21r → check22（2026-12-14）

**修复已保留。** 原红石灯延迟熄灭记录表固定 64 槽，表满后新熄灭请求不再进入延迟队列，导致应熄灭的灯永久保持点亮。check22 在表满时查询延迟堆去重并照常排程，不再因记录表满丢失熄灯任务。正常路径在容量内保持原行为；默认与 Lite 模式共用该修复。未改变公开 C ABI、协议或共享内存布局。

## 缺陷与根因

[`redstone.cpp`](../../native/src/world/redstone.cpp#L598) 的 `kMaxLampPending = 64` 保存“已排关断复核”的灯坐标。`rule_lamp` 只在此表加入成功时调用 `mc_world_updates_schedule_at`；表满时静默跳过排程。旧版 60 路红石灯加 7 盏独立屋顶灯中，供电切换时观察到 `[roof-error] t=29 bit=6 actual=9278 lit=0`，应熄灭的灯仍亮；59 路加 7 盏通过；把隔离诊断副本记录上限临时改为 65 后 60 路加 7 盏通过。根因是记录表满导致未排程，不是光照或发包。

## 修复

- [`blockupdates_internal.h`](../../native/src/world/blockupdates_internal.h) 增加内部 C++ 查询声明 `has_scheduled_tick(x, y, z, kind)`；[`blockupdates.cpp`](../../native/src/world/blockupdates.cpp#L548-L555) 在已有延迟最小堆中查找同坐标、同类型的未执行任务。该接口属于内部实现的 C++ 符号，不进入公开头文件或 C ABI。
- [`rule_lamp`](../../native/src/world/redstone.cpp#L697-L715) 先查 64 槽记录表或延迟堆；两者都无任务才排 `now + 4` 的检查。记录表满时跳过记录写入，但仍调用 `mc_world_updates_schedule_at`。若排程失败（延迟堆满），移除刚占用的记录槽，下一次邻居变化可重试，不留下永久占位。
- 64 槽快路径保留，内存未增加；只有记录表未命中或表满时才扫描延迟堆。返回 `lamp_off_sched` / `lamp_off_dedup` 统计保持原有含义口径：实际排程计数与去重命中计数。

## 验证

使用一次性世界副本，Windows x64 Job Object，4 个逻辑核，自动 2 个工作线程，20 个回环 PLAY 客户端；两个 Lite 实验开关均为 1，默认红石行为不变。所有 1 GiB 运行工作时间不含主动休眠。

### 76 盏灯同时熄灭

[`roof_stress.h`](../../native/tests/roof_stress.h) 的独立测试模式在 60 条 15 格单端红石线之外放置 16 盏固定屋顶灯，每 10 tick 与红石线同步切换供电，断电后 4 tick 熄灭。每轮 400 tick、6,384 次灯状态检查、640 次供电边，逐灯核对；20 名客户端每人收到 6,504 个方块包、80 步移动（1,520 份移动）和 488 个光照包。

| 宿主 | 结果 |
|---|---|
| check21r（修复前） | 在 t=15、bit=4 首次报 `actual=9278 lit=0`，运行中止；`frames=15 errors=396` |
| check22（修复后） | 完成 400 tick，`errors=0`、`dropped=0`、`frames=400`；6,384 次检查全部通过 |
| 512 槽旧记录表参照版 | 完成 400 tick，`errors=0`，6,384 次检查全部通过 |

512 槽参照版由修复前源码仅把 `kMaxLampPending` 从 64 调为 512 构建，用于验证大表旧语义。check22 与参照版的状态摘要 `7f7689b782060c35`、944,160 次线写入、1,195,800 次求值、20 名玩家收包、全部方块流与移动、488 个光照包及玩家统计完全一致。两者仅源码和二进制不同，未把 512 槽参照版作为性能候选。

### 256 MiB 限额

check22 在 256 MiB 限额重复 76 盏灯压力：峰值提交 201.48 MiB，400 tick，6,384 次检查、错误 0，状态摘要和 488 个光照包与 1 GiB 运行相同；工作 P99 54.8039 ms、最大 72.1019 ms、超 50 ms 15/400。峰值提交小于 256 MiB，但未覆盖 ARM64 或完整模组。

### 回归

| 场景 | 结果 |
|---|---|
| 56 路红石 + 7 盏屋顶灯，旧新新旧各 2 轮 400 tick | 状态 `40e5f3f63330ad8c`、881,216 次写入、1,116,080 次求值、6,476 个方块包、557 个光照包与新测试前基准一致；旧版超 50 ms 5/800、P99 47.5656、最大 70.7023 ms；新版超 50 ms 2/800、P99 41.5850、最大 73.0514 ms |
| 60 路红石 + 7 盏屋顶灯（原失败边界） | check22 通过 400 tick，状态 `bbba5b6e2f047dec`、944,160 次写入、1,195,800 次求值；屋顶检查 2,793 次、供电边 230 次 |
| 60 路每 tick 交替高频红石 | 状态 `d877d89d922a88e5`、每名 6,384 个方块包、20 个光照包、3,648 份移动，与既有基准一致；工作 P99 15.7555 ms、最大 67.5061 ms、超 50 ms 1/400 |
| 60 路周期亮灭（10 tick 半周期） | 状态 `7275b30a0a0cf465`、94,800 次写入、122,400 次求值、880 个方块包、800 个光照包，与既有基准一致；最大 66.0626 ms、超 50 ms 2/400 |
| 启动与拾取 | 默认与 Lite 模式各 7/7 启动检查通过；JNI 物品拾取 `pickup rc=2 ok=1`；`scripts/test-wire-replay.ps1` 规则、溢出、递归和关闭保护通过 |
| 光照 | check22 104 次导出共 11,075,584 字节与旧全量路径一致；60 域回放保存 38、重亮命中 18，边界/字典满/竞争检查通过 |

正常 56 路 ABBA 中 P99 略降而最大帧略升；该差异在单机波动范围内，不能据此宣称提速或提速归因于修复。修复新增的延迟堆扫描仅在记录表无该灯或表满时执行，且不增加常驻容量。

## 未完成与限制

- 默认模式（不设置 `ASTRIUM_LITE`）的屋顶压力短测在修复前 check21r 与修复后 check22 均报 `frames=0 errors=98`，同一一次性夹具无法作为默认模式专项验证；默认模式只完成 7/7 启动回归。该失败不是本次修复引入，但默认红石压力仍需另行定位。
- 未做 ARM64 真机、64 GB eMMC、100 个大型模组或完整 AI 联合验收，未做 sanitizer；未注入延迟堆满故障。延迟堆满路径仅从代码逻辑保证移除占位并允许重试，未作为实测通过项。
- 本轮未改变光照源码；工作树中的 `light.cpp` 仍为 check20 实现。

原始证据：[容量对照与回归](lite-lamp-capacity.json)、[旧预检与屋顶边界](lite-probe-evidence.json)、[上一轮屋顶对照](lite-probe-roof.json)。源码与测试哈希见证据文件的 `source_sha256` / `test_sha256` / `binaries`。

## 复现

构建 check22 后，按下列命令运行压力与回归；`--roof-stress` 使用单独编译的 16 灯插件，不会改动默认插件目录。

```text
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -ShadowDispatchTableDir J:/MC-chajian/tools/codegen/gen-nms/out/cpp -ShadowDispatchBuildDir build/lite-host/check22
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-mixed-tick.ps1 -NativeDir build/lite-host/check22/final -RoofStress
set ASTRIUM_LITE=1
set ASTRIUM_LITE_WIRE_DEDUP=1
python -B tools/server-bench/mixed_tick.py --host build/lite-host/check22/final/mcchajian_host.exe --region REGION --single --lanes 60 --length 15 --mobs 20 --players 20 --drops 128 --roof-stress --sync --fixed-moves 80 --move-stride 72 --seconds 23 --phases --light-profile --cores 4 --memory 1024
```
