# task-211：原生堆肥桶（Minecraft 1.21.11 / PLAY 774）

本轮限玩家非潜行主手、生存/创造。依据 `ComposterBlock.java:247–377`；不需要加载 Fabric 模组。未改共享 ABI、Java、CMake 或其他玩法。`native/CMakeLists.txt:18–20,65` 要求 C++20、自动收集 world 源码。

## 数据与事务

- `tools/server-bench/gen_compost_data.py` 从既有 `ShadowCompost.java` 和 Tiny 映射解析 jar 中的 115 个登记项；全量交叉检查 `ItemRegistryIds.java` 与 `furnace_data.gen.cpp` 的 1505 个名称/ID。`Items.java:272–273` 两个字段 `DRY_SHORT_GRASS` / `DRY_TALL_GRASS` 实际注册为 `short_dry_grass` / `tall_dry_grass`（209/210）。30%、50%、65%、85%、100% 各 45、11、46、11、2 种；生成时逐项验证 float 位级回转，核对种子、苹果、面包、蛋糕、南瓜派及负例等。运行时只用 `compost_data.inc`，按物品 ID 二分。
- `acceptor.cpp` 在命中校验后、普通放置前处理。手持预览不是扣物依据；原有 `InventoryBridge.java:988–1010` 在背包锁内复核玩家、模式、选中槽、数量与种类，调用一次性 token。只有 `containers::apply_block` 在仓库锁下验证原状态/版本并 CAS 成功才扣料；创造不扣。概率未中也做同值 CAS，但不广播虚假的状态变更。成功投料发 1500 事件、操作者序号 ACK，生存同步所属槽。
- `compost.cpp` 先为 6→7 预留截止刻，再提交；连接线程和世界刻共享受互斥量保护的坐标表。世界刻到期严格执行 `7→8` CAS，无条件写回会覆盖刚换入的方块。`worldplay.cpp` 首次访问已装载区块（包括懒加载）时以原子读检查已分配段，兼容存档中的满桶。8→0 先预留一份骨粉，CAS 败者由 `mc_itemdrop_batch` 析构释放，胜者无分配发布。真实变化登记存档脏块、方块更新和现有 tick 线程邻居/红石通知，未引入新 JNI 方法。

## 复验

```text
python -B tools/server-bench/gen_compost_data.py --check
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
python -B tools/server-bench/composter_probe.py
```

实测构建和双客户端探针均退出 0；构建日志 `build/compost-world/native-lazy.log`，结果 `build/compost-world/probe-full.log`，两个私有宿主日志 `build/compost-world/play-w6q0icma/host1.log`、`host2.log`。探针复制宿主、DLL、classes、世界，在私有目录运行，未调用共享 Java 构建。只用 ctypes 准备初始区块和停服后复读；玩家操作通过真实 PLAY 连接。两端均看到 0→7、事件 1500、比较器亮灭和 8→0；创造投料及潜行/副手负例未消耗后续生存栈，7 不扣。小麦种子首层必升，第二次未升仍扣（32→30）。三桶分别为 tick 54→74、76→96、41→61，含按需加载区块。另一个 7 级桶在熟成前拆掉，存档中仍为空气。两个玩家同时空手领取只见同一份骨粉元数据。第一次停服复读区域与玩家 NBT，重启核对首屏库存、领取此前存下的 8 级桶并重新投料，第二次正常停服复读通过。

## 边界

存档只持久化等级，载入 7 级时重新等待 20 刻，不保存跨重启剩余刻数。未实现漏斗投料、Bukkit 堆肥事件/成就统计、单独的熟成及清空音效。不声称重现 Java 随机种子序列。未做崩溃中途的跨文件事务、满掉落池故障注入、长期并发压力或性能基准；首访扫描成本与已分配区块段数成正比，访问集合随本次宿主装载的区块数增长。
