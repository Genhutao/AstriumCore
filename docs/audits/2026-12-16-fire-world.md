# Fabric 可燃性 → C++ 世界火刻（2026-12-16）

## 闭环与边界

本次证明的是：真实 Fabric `FlammableBlockRegistry` 对既有原版方块的**启动期**改动，能影响真实宿主已挂载世界中的普通火刻、邻块消耗和空气格蔓延，且变动可通过现有世界保存路径重载。不是客户端测试、整包运行证明或完整原版火焰模拟。

- Java 21，Fabric API `0.141.7+1.21.11`，内部模块 `fabric-content-registries-v0-10.2.15+4fc5413f3e`。探针先按 `screened.json` 校验包 SHA-512。入口与生产均使用已有的真实 intermediary shadow、真实 `FireBlockMixin` 变换和 Fabric 实现类；没有新增仿制注册表或 JNI native 方法。
- `JvmHost::start` 在 `Bootstrap.start` 成功后、仅显式启用模组且挂载 store 时可选调用 `ModLoader.worldFireOdds()` 一次。要求内容注册模块完成初始化且挂钩已绑定。从默认 `Blocks.FIRE` 对应的真实 `getFabric` 读取原版单例；`remove` 的 `(0,0)` 是有效覆盖，`clear` 后缺项才回退到与 Java 钩子共用的 206 个原版赔率，其余默认零。只加载内容模块并初始化这些单例，也会启用这套赔率；无模组依旧走原宿主简化火规则。
- JNI 用有界 `short[]`，长度必须匹配 `2 × blockCount` 且最多 4096；负值折零，超过 32767 的值按已饱和概率钳制。可选入口缺失/异常时清除 JNI 异常，保留宿主默认。C++20（`native/CMakeLists.txt`、MSVC `-std:c++20`）启动时按属性布局预编译 `waterlogged` 与两项赔率到按 state 索引的表，两项各 16 位；局部构建、校验后交换，`shutdown` 释放。未激活时不分配此表，原有 C ABI 不变。火刻不回调 Java、不扫描注册表，也不将表写入存档。
- `Entry.getBurnChance` → `getIgniteOdds`：候选空气格六邻最大值，范围为火源偏移 x/z ±1、y −1..4，按当前难度、年龄和高度算概率。`getSpreadChance` → `getBurnOdds`：六邻直接消耗，水平分母 300、垂直 250。方向依据 1.21.11 `FireBlock`（反编译 SHA-256 `0f45b31f1f46e7bee2e40cda22f1e92101e34170c09794b62b2bc561f2af69da`）和实际 Fabric 字节码，不按字段英文名猜测。仍使用宿主时序、年龄、支撑判断、确定性随机数和延后一刻的写队列；只有模组火写要求目标 state 严格未变。排除水、岩浆、火、空气及含水状态的燃料贡献，按 1.21.11 方块实体族禁止静默直接烧毁，避免遗留 NBT 或绕过库存事务。
- 不支持启动后动态变更、独立火种或自定义方块；未补齐降雨、维度、相关游戏规则、TNT 引燃、特殊掉落等。读的是成功初始化的内容模块维护的最终映射，不追踪其他入口失败前留下的部分注册。对照日志另有 `fabric-data-attachment-api-v1` 验证错误、`fabric-screen-handler-api-v1` 的 `minecraft:menu` 未支持；两者与本测试入口不同，不计为成功。

## 复验

使用现有构建依赖与已准备的真实 shadow、受筛选 Fabric API、JDK 21、`ASTRIUM_MC_LIBRARIES` 或探针约定的库路径。此次 Java 单独编译至 `build/fire-world/classes`（524 个源、补入 1935 个 generated class，6 条既有 Unsafe 警告）；native 用锁构建后将同版 EXE/DLL 复制到 `build/fire-world/bin`。示例命令中可替换为当前已构建的 host、同目录 DLL、classes 和只读 shadow 路径。

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
$hostExe = 'build/fire-world/bin/mcchajian_host.exe'
$shadow = 'build/fabric-r8h/classes-real-intermediary'
$named = 'J:/MC-chajian/tools/codegen/gen-nms/classes-real-named'
$classes = 'build/fire-world/classes'
python -B tools/server-bench/fire_world_probe.py $shadow $hostExe --classes $classes --named-shadow $named
python -B tools/server-bench/fire_world_probe.py $shadow $hostExe --classes $classes --named-shadow $named --lite
python -B tools/server-bench/fire_hooks_probe.py $shadow $hostExe --classes $classes --named-shadow $named --oracle J:/MC-chajian/build/tmp/decompiled/net/minecraft/world/level/block/FireBlock.java
python -B tools/server-bench/worldsim_probe.py build/fire-world/bin/mcchajian_bridge.dll fixtures/world-20261209/region
```

探针在 `build/heavy-pack/fire-world-*` 创建两个子目录、独立复制 `r.0.0.mca`，用同一个真实 Fabric `main` 入口，A 不注册、B 调用 `add/remove/clear`。两次都在 `--store-attach` 的副本布置相同场景（x=6、z=6、y=202 起每 10 格，黑曜石支撑，目标在东侧，检测目标上方的空气格）。布置后不再人工写方块。宿主 `--fast` 只跳过睡眠，未启用世界加速或内建世界探针；625 tick、正常火延迟 30..39，前 30 tick 断言没有提前改变，事件监听只在测试中读 `StoreView`，第 620 tick 与 `NativeBridge.storeGet` 比对。Windows Job 上限每进程 1024 MiB、4 核，无网络客户端。

| 目标（初始 state） | A：无覆盖 | B：真实 API 改动 |
|---|---|---|
| stone (1) | 保持，无蔓延 | 先 `(1,1)` 再 `(20000,300)` → 0，蔓延 |
| oak_planks (15) | → 0 | `remove` 后保持，无蔓延 |
| birch_planks (17) | → 0 | `remove; clear` 后 → 0，与 A 相同 |
| 顶半砖 oak_slab 干/湿 (13129/13128) | 干 → 0 且蔓延，湿保持 | `(20000,300)` 干 → 0 且蔓延，湿保持且无蔓延 |
| granite (2) | 保持，无蔓延 | `(20000,0)` 保持，只有蔓延 |
| cobblestone (14) | 保持，无蔓延 | `(0,300)` → 0，不蔓延 |
| andesite (6) | 保持 | `add; clear` 恢复不燃 |
| chest (3787) | 保持 | `(0,300)` 保持，验证直接消耗保护；未模拟装有物品的箱子 |

**结果**：普通模式 `build/heavy-pack/fire-world-byuerg92/{no,yes}/fire.log`，可选 Lite `build/heavy-pack/fire-world-j3q53amh/{no,yes}/fire.log`。四次均 `G1-OK`，各 1 次 `Fabric fire snapshot blocks=1166`，上表结果一致。即使没有显式保存参数，宿主也会在停机时写脏区块，故必须挂载隔离副本。各副本仅写 `(0,0)`，`dirty=1 written=1`；独立 DLL store 重载后 9 个目标状态均与实测一致。原始 fixture 的 SHA-256 保持 `dc4f371b00e0a9afa691afc55345a7e8aabf0826abfd5ef3a478dbfa9e89abec`。

回归：原 Java 钩子探针 `oracle=206` PASS（`build/heavy-pack/fire-check-gdfkizt_/fire.log`）；不加载 Java 的原 `worldsim_probe` 返回 0 failure，含原有火刻、液体、重力、作物、树叶及关闭后 tick。另以同一套 Java classes 对照改动前后 EXE/DLL，无模组的默认与挂载副本两种 40 tick 启动均 `G1-OK`，两组的 events、events2、Bukkit、entity 和 host 汇总逐行相同，`MCCHAJIAN_CLASSLOG` 确认均未加载 `ModLoader` 与 `FireBlockOdds`（`build/fire-world/nomod-__pcs7b0`）。
