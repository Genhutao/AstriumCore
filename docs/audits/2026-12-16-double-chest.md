# task-207：普通/陷阱双箱菜单（1.21.11 / PLAY 774）

范围：已有正确 `left/right` 的箱子。`native/CMakeLists.txt:18–20` 与 `build/native/msvc-x64-rel.staging/build.ninja:117` 确认 C++20、无扩展、MSVC /W4。原版 `ChestBlock.java:92–120,148–154,199–202`、`DoubleBlockCombiner.java:30–59`：LEFT 顺时针找 RIGHT，RIGHT 逆时针找 LEFT，菜单总是 RIGHT 在前；`MenuType.java:12–17` 六行类型 5。

| 检查点 | 原风险 → 实现（C++20） |
|---|---|
| 所有权、移动、异常 | 拼成 54 格 BE 会破坏槽号；`blockentity.h:214–232` 保留两个独立 27 格快照。`blockentity.cpp` 的 `commit_chest` 只分区事务暂存编辑，复用候选 NBT 全部校验后才移动发布，空编辑半也参与校验。 |
| 容量、类型和边界 | `container_slots` 原已支持 54；`acceptor.cpp` 将菜单编辑、组件、光标身份和出包容量分离为 54、54、55 和 90，静态断言两个半箱总槽数。无 Java/C ABI 变更。 |
| 并发与接口 | 原先只看命中点和当前连接 state；改为记录配对、两个 incarnation 和 revision。两半在仓库同锁读取、同锁 CAS；锁外编码和发包。点击和轮询都会检查两半；变更刷新、换代或断对关窗。 |

复验命令（工作树根目录）：

```text
powershell.exe -NoProfile -ExecutionPolicy Bypass -File scripts/build-native.ps1 -Preset msvc-x64-rel -LockTimeoutSec 900
python -B -u tools/server-bench/double_chest_probe.py
```

两次构建退出 0；首轮既有 `redstone.cpp:1936` 两条 C4100，改动单元无警告；`git diff --check` 通过。探针仅在 `build/chests8/play-zngod1aj` 私有副本写入，复制 exe、DLL、两份 Java 类和世界；用真实 store 构造预置世界，启动两个先后运行的独立宿主，经实际 774 PLAY 验证，两次宿主和探针均退出 0。

- `host1.log:131,145,177,231`：四朝向、普通/陷阱、两入口共 8 次双窗，type 5、90 格、两个方块动作（200/468）；10 次负例（single、异向、跨类、同侧、错位）均 type 2、63 格。
- `host1.log:234–246`：跨 x=-1/0 两 region，单次 shift 62+60+6 → 64+64，三槽变化，另一玩家自动同步，拒绝 state 1/2；药水组件 52→25、右键拆分 26→28、53↔89 交换、非法 90，逐操作验证库存及光标守恒。
- `host1.log:296` 与 `host2.log:148–170`：重启后逐槽及药水 NBT 一致。破坏另一半，两窗口均收 0x11，光标只退一次，旧窗口点击不生效，幸存半以 27+36 打开。未做进程崩溃时跨 region 文件事务或 sanitizer 验证。

**交接边界**：未改玩家放置时自动形成左右标记或拆除时重写邻块为 `single`。`host2.log:167` 证实拆除后幸存半仍为 3789，已按邻块不存在退回单箱菜单。后续入口为 `acceptor.cpp` 的 `previewManagedPlacement`、`managed_placement_drain`、`apply_managed_placement` 和 `apply_managed_break`，应保留 Java 按回调成功与否扣物品的契约，并在仓库锁下校验邻块和回滚失败写入。