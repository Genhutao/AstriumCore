# 取消人为小上限：掉落物 128→4096、实体池 64→512、玩家注册 64→512（check26）

**已保留的改动：** 不再把掉落物硬截断在 128 个、把非掉落物实体或玩家硬截断在 64 个，也不再把掉落物组件补丁限制在 128 B。为避免 OOM 仍保留防资源耗尽硬上限：掉落物 4096 槽、组件补丁 4096 B、实体池 512 槽、玩家注册 512 人、方块更新队列/延迟堆 65536 项。它们远高于 1 GiB 目标机器的正常可玩负载，但不是数学意义上的无限。

所有测试仍是 Windows x64 代理环境（Windows Job Object、4 个逻辑核、2 个工作线程、20 个回环 PLAY 客户端、4×4 预载区域、一次性世界副本）。未覆盖 ARM64 真机、64 GB eMMC、100 个大型模组、完整 AI 或 sanitizer。

## 改动

| 项目 | 旧值 | 新值 | 说明 |
|---|---:|---:|---|
| 掉落物侧车容量 | 128 | **4096** | [`itemdrop.h`](../../native/src/bridge/itemdrop.h)；`MC_ITEMDROP_CAPACITY`，ABI 2→3 |
| 每掉落物组件补丁 | 1024 B（Java 端另限 128 B） | **4096 B** | `MC_ITEMDROP_NBT_STRIDE`；[`McItem.java`](../../java/rt/src/com/mcchajian/rt/entity/McItem.java) 移除 128 B 常量，改按 header 的 `NBT_STRIDE` 校验 |
| 非掉落物实体池 | 64 | **512** | [`entitypool.h`](../../native/src/bridge/entitypool.h) `MC_ENTITY_POOL_CAPACITY`；战斗/ ext 侧车偏移同步，战斗 ABI 1→2 |
| 玩家注册表 / 主机玩家上限 | 64 | **512** | [`login.h`](../../native/src/net/login.h)、[`host.cpp`](../../native/src/astrium/host.cpp) |
| 方块更新 FIFO / 延迟堆 | 4096 | **65536** | [`main.cpp`](../../native/src/host/main.cpp) 三处初始化；减少大面积红石/流体事件在 4096 处被丢弃的概率 |

- 掉落物合并算法原先只支持 128 位候选位图；现改为按容量分词的位图工作区，并保持“先低位槽、先登记任务”的合并顺序。200 个同点物品合并为 4 个槽；128 个满栈之后的第 129+ 槽部分栈也能继续合并。
- `ItemDropBlock` 变为 `128 + 4096×(48+64+4096) = 17,236,096 B`（约 16.44 MiB）静态 BSS；只用到的槽页才提交。基准的整块快照改放堆上，避免 17 MiB 栈对象导致 `0xC00000FD` 栈溢出；默认路径不触发该快照。
- 实体池 + 战斗 + ext 新布局：池 `512×48 = 24,576 B`；战斗侧车 `128 + 512×80 = 41,088 B`；ext 偏移变为 `65,664 B`。`McEntity`、`CombatState`、`McPlayer` 的布局常量同步更新，Java 运行时已重建。旧 64 槽 Java 运行时会因战斗 ABI=2 / capacity=512 明确报版本不匹配，不会静默错读。
- 默认玩法、发包顺序、光照算法和共享世界数据格式未变；只有布局版本和容量变化。

## 验证

### 掉落物与实体容量

- [原生容量/合并测试](../../tools/server-bench/test_itemdrop_capacity.py)：`capacity=4096`；200 个单件同点物品 5 tick 后合并为 4 槽（64/64/64/8）；先在 0..127 填满 64 栈、再在 128.. 之后放 40/30/20 三次部分栈，正确合并 40+20=60、保留 30；`mc_itemdrop_set_nbt` 接受 128、1024、4096 B 并逐字节读回，4097 B 返回 `-4` 且保留旧数据。
- **1024 个掉落物 + 300 个额外实体**（20 玩家、60 路单端红石、400 tick、1 GiB）：生成/保持通过，`errors=0`；年龄样本 408,555（验收下限 `1024×398=407,552`；理想满存活 408,576，少 21 个，原因未单独逐槽统计）；300 个实体每 tick 重置/伤害共 120,000 次；状态摘要 `d877d89d922a88e5`、方块流 `1fd8955a…` 与既有 128 掉落物高频基准一致；20 个光照包。峰值提交 **227.64 MiB**，工作 P50/P95/P99/最大 = 5.9156/11.2844/22.2749/**288.5644 ms**，超 50 ms 2/400；最慢帧是 tick 100 首次向 20 人发送全部掉落物快照，网络阶段 281.15 ms。
- **512 个掉落物 + 300 个额外实体、256 MiB 限额**：400 tick、`errors=0`，年龄样本 `204,288 = 512×399`，120,000 次实体更新，状态 `d877…`；峰值提交 **229.07 MiB < 256 MiB**，P99 16.4199 ms、最大 151.2363 ms（tick 100 网络 144.64 ms）、超 50 ms 2/400。
- 槽位统计：`capacity=512 online=20 mapped=20 player_slots=42 other_slots=1 free=469`，确认 300 个额外实体确实使用了 64 之后的槽位，而不是被静默截断。

### 红石/光照回归

- 76 灯压力（60 路红石 + 16 盏屋顶灯，400 tick、6,384 次灯状态、640 次供电边）：`errors=0`，状态 `7f7689b782060c35`，方块包 6,504，488 个光照包，屋顶检查 `[6384, 640]`；1 GiB 峰值 226.09 MiB，P99 56.1588 ms、最大 73.2682 ms、超 50 ms 20/400（最慢帧 tick 101，flush 70.83 ms，为首次亮灯，不是扩容引入）。
- 默认与 Lite 启动各 7/7；两种模式 JNI 拾取均返回 `pickup rc=2 ok=1`，自测进程不再发生栈溢出；`test-wire-replay.ps1` 通过；check26 104 次光照导出共 11,075,584 字节与旧全量路径一致；60 域缓存回放保存 38、命中 18，边界/并发检查通过。
- Java 运行时已从修改后的源码重建；`McEntity`/`CombatState`/`McPlayer` 使用 512 槽布局并通过启动与自测。当前只验证 20 玩家和 300 个额外实体；**未单独验证 64 名以上真实玩家同时登录**，也未把 4096 个掉落物同时填满测试。

## 仍保留的限制与风险

- 4096 个掉落物、4096 B/组件补丁、512 槽实体/玩家、65536 项方块更新仍是硬上限。它们用于限制内存与异常输入，不是原版数值；若目标变为“无上限”，需要改为动态分段存储、内存配额和背压策略，而不是继续加大静态数组。
- 1024 掉落物首帧广播 20 人产生 288 ms 单 tick 尖峰；512 掉落物在 256 MiB 下为 151 ms。取消 128 限制后，这个尖峰在正常 1 GiB 目标下仍会触发，后续应分批/增量同步首屏掉落物，而不是一次性发包。
- 未取消：物品最大堆叠 64、每载具 4 个乘客、乘客槽 64、效果槽 1024、预览会话 1 项限制，以及红石递归保护 8。是否属于“正常版本没有的限制”需按服务端安全与 ABI 约束逐项评估。
- 未覆盖 ARM64、64 GB eMMC、100 个大型模组、完整 AI、sanitizer、延迟堆满、真实慢客户端；峰值提交约 226–229 MiB 仅是代理负载结果。长组件补丁只验证了原生 set/get 的 4096 B 路径；Java 已移除 128 B 常量并按 `NBT_STRIDE` 校验并通过编译与拾取自测，但未构造 >128 B 的 Java `ItemStack` 端到端用例。

## 原始证据与复现

[lite-capacity-limits.json](lite-capacity-limits.json) 记录源码/二进制哈希、原生容量测试、1 GiB 1024 掉落物、256 MiB 512 掉落物、76 灯压力、104 光照差分和启动自测目录。旧测试插件保存为 `build/mixed-pre-capacity.dll`；新插件的 60×60 掉落物网格 / 32×16 实体网格让 1024 个掉落物全部落在已预载的 4×4 区域内，并保持原有状态摘要与方块流。

```text
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-java-rt.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -ShadowDispatchTableDir J:/MC-chajian/tools/codegen/gen-nms/out/cpp -ShadowDispatchBuildDir build/lite-host/check26
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-mixed-tick.ps1 -NativeDir build/lite-host/check26/final
python -B tools/server-bench/test_itemdrop_capacity.py build/lite-host/check26/final/mcchajian_bridge.dll
python -B tools/server-bench/mixed_tick.py --host build/lite-host/check26/final/mcchajian_host.exe --region REGION --single --lanes 60 --length 15 --players 20 --mobs 300 --drops 1024 --sync --fixed-moves 80 --move-stride 72 --seconds 23 --phases --light-profile --cores 4 --memory 1024
```

运行完整测试前请设置 `ASTRIUM_LITE=1` 与 `ASTRIUM_LITE_WIRE_DEDUP=1`；未操作正式服，未推送。
