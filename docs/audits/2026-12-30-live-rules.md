# 游戏规则、注册表与世界模拟

这轮沿用 1.21.11 / 协议 774 的目标。测试插件单独用 Paper API 编译，服务器启动时只加载 Astrium 的 API 实现。注册表、规则默认值、运行中取值和实际可写行为按四项验证，避免把能查到的常量误算为完整玩法。

## 已验证的接口

- `org.bukkit.GameRules` 提供 59 个带类型的现行条目，`GameRule` 保留 60 个旧常量。等价旧名复用同一对象。旧版的关闭移动检测、关闭鞘翅检测和关闭袭击是取反视图。两个火焰布尔规则由同一整数半径投影。
- `Registry.GAME_RULE`、`Bukkit.getRegistry`、`RegistryAccess.registryAccess()` 的类和键两种查询返回同一注册表。首次读取按表构建不可变的有序索引。Material 排除旧版材料，EntityType 排除 UNKNOWN，群系注册表支持运行期追加后重建。
- 16 个注册表逐项检查正查、反查、Adventure Key、迭代、去重与数量。覆盖游戏规则、材料、实体类型、画、群系、附魔、属性、粒子、状态效果、药水、盔甲纹饰材料和图案、伤害类型、统计、旗帜图案与唱片。群系支持现有 68 个展开后的标签。其他未接通的注册表和其他种类的标签另计。
- 类型、默认值、命名空间和翻译键按本地 1.21.11 Paper API 及同版服务端元数据校准。首次加载顺序分别为 GameRules、GameRule、Registry 的三个独立 JVM 均完成 2,497 项正反查。矿车速度需要 minecart_improvements 特性，普通测试世界未开启。

## 规则在运行中的行为

| 功能 | 接线与验证 |
| --- | --- |
| 游戏规则命令 | 命令和两套 World API 共用规则名、类型和存储键。旧名与规范名可交叉读写，未知名和无执行器的写入有明确结果。数值上限在世界写入前校验。执行结果保留负数，布尔值返回 0 或 1。 |
| 火焰 | 半径 -1 无距离限制，0 暂停，正值要求本维度非旁观玩家与方块坐标的三维距离严格小于半径。每个实际有火刻的 tick 只采集一次玩家位置。暂停的火焰保留下一次检查。 |
| 环境 | 原生摔落、溺水、火焰和冰冻伤害受对应规则限制。头部入水才消耗空气。粉雪累积 140 tick 达到冻结，充分冻结后每 40 tick 伤害 1 点，离开或穿皮革防具后每 tick 消退 2。仅在相关玩家需要判定时查询装备。 |
| 传送门 | 下界入口开关阻止进入，返回主世界仍然允许。创造和生存的等待时间独立设置，支持停留期间调低等待值。旁观者不走生存传送门逻辑。 |
| 流体和生物 | 两侧源方块且下方有支撑时按 water_source_conversion 和 lava_source_conversion 分别判断。岩浆延迟更新提交时重新读取邻居与开关。spawn_monsters 额外约束已有自然敌对生物生成逻辑。 |
| 持久化 | 新旧两代规则并存时优先使用当前 game_rules。新增规则按脏位写入现有 level.dat 事务，写回后逐项核验。异步保存期间出现的更新不会被旧快照清掉。原 mc_leveldat、mc_ws_leveldat_patch、共享内存布局保持不变。 |

可读取注册规则的默认值或已保存值。写入只开放有实际执行路径的规则。随机刻速率仍有本项目的 4096 上限。火焰概率、流体、刷怪和冻结属于当前模拟器的实现，整体与原版逐 tick 等价尚未验证。

## 实测与复现

在独立世界副本和本地环回接口运行。下面的路径可通过选项切换到实际构建目录。短时命令壳测试不能替代冷启动、原生 C 接口和真实协议探针。

```powershell
python -B -X utf8 tools/server-bench/gamerule_probe.py --world-dir J:/MC-chajian/fixtures/world-20261209
python -B -X utf8 tools/server-bench/dimension_probe.py --region J:/MC-chajian/fixtures/world-20261209/region --seconds 48
python -B -X utf8 tools/server-bench/worldsim_probe.py build/native/msvc-x64-rel/mcchajian_bridge.dll J:/MC-chajian/fixtures/world-20261209/region
python -B -X utf8 tools/server-bench/fluids_round2_probe.py --dll build/native/msvc-x64-rel/mcchajian_bridge.dll
python -B -X utf8 tools/server-bench/player_death_probe.py --world-dir J:/MC-chajian/fixtures/world-20261209 --damage-rules
```

Windows x64 独立快照 snapshot15 + java-q7 的阶段性记录如下。

- 游戏规则插件三次启动通过。独立解析保存后的 NBT，World.save 后检查 -1，第一次正常停服后检查 17，再次启动检查 17。混入旧版冲突值后仍然按新值恢复。其后连续两次关停保留 -1。
- 原生世界模拟与流体复核通过，第二组流体探针 12/12。单独测试了水和岩浆各两种开关的真实方块液位、皮革保暖、去掉装备后的冻伤和旁观者附近的火焰。
- 维度探针 45/45，包含创造模式入口禁用、两种等待时间以及原有的重启读档。玩家伤害专项复核 12 个伤害标签成员，生存原有探针 17/17。
