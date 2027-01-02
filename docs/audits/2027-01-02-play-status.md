# 可玩性与验收范围

本页记录默认 Java 1.21.11 服务端在 `protocol-393-play-verifier` 分支上的验证结果。玩家行为由独立 TCP 客户端产生，测试需要同时核对玩家看到的包、当前世界状态和重新加载后的结果。整段旅程、专用场地测试、协议重放各自检验不同的问题。

## 生存角色走到了哪里

[空背包路线与启动参数](2027-01-01-survival-route.md)记录了种子、初始状态、允许的操作、每段存档和失败记录。测试角色没有管理员权限。该角色从空背包取得木头和矿石，制作镐、炉子和点火工具，修复传送门，去下界取得烈焰棒和末影珍珠，合成末影之眼，前往要塞并启动末地门。击龙之后取回首杀的 12,000 点经验，通过出口回家，打开原来的炉子。

- 在一份拆过水晶的存档里，龙头命中 69 次，共造成 345 点伤害。战斗中水晶为龙恢复了 145 点生命值。角色拿走祭坛上的墙火把，跟踪龙蛋的实际落点，用火把收蛋。回家后核对原箱子的九组共 26 件物品，包括已损耗的木镐。这次从已有十眼存档继续。另一次穿铁甲的测试从新的空背包角色出发，分两段完成 30 个阶段，第二段没有重试。合计约 3,497 秒，收齐首杀经验和龙蛋，回到原箱子核对八组共 32 件物品。
- 独立的补给场景覆盖扩矿、两块煤烧十五块粗铁、合成和穿戴铁胸甲与铁护腿。再次进服后，末影人的一次 7 点攻击让生命值从 20 降到 15.1，两件护甲各损耗一点耐久。
- 这是固定种子、经过地形预查并允许分段重启的路线。进度报告区分全新角色、从检查点继续、出现死亡后的重试。单独测试的装备和战斗条件不能自动合并为一次不间断通关。

## 各项机制的核对方法

| 范围 | 验收依据 |
| --- | --- |
| 采集与建造 | `field_tool_checks.py`、`mining_tool_checks.py`、`placement_receipt_checks.py` 观察工具等级、耐久、放置回执与同时修改同一格时的物品总量。[方块掉落与经验](2027-01-02-block-drops.md)另列出插件查询、自然破坏、掉落空间不足和跨维度存档测试。 |
| 昼夜、天气与刷怪 | [自然刷怪](2027-01-01-mob-spawn.md)按已加载的群系、地形和光照选择地点。实服覆盖白天、夜间、牧场、插拔火把与多人距离。 |
| 敌对生物 | `blaze_fireball_checks.py`、`creeper_checks.py`、`skeleton_checks.py`、`enderman_checks.py` 和 `sunlight_checks.py` 覆盖射击、点燃、躲避、视线、头盔与重启。 |
| 维度与末地 | [末影之眼](2027-01-01-ender-eyes.md)、[末影龙](2027-01-01-dragon.md)以及 `end_crystal_probe.py`、`end_gateway_probe.py` 和 `end_return_checks.py` 检查战斗、重召、折跃门、出生点和物品保留。 |
| 钓鱼与酿造 | `fishing_checks.py` 检查抛竿、咬钩、水域、实体牵引与收线。[药水](2027-01-01-potions.md)覆盖普通玩家放置酿造台、装瓶、燃料、酿造、喷溅、滞留、伤害归属与存档。[生物药效与重启](2027-01-02-mob-effects.md)记录了生物效果的适用范围。 |
| 商人 | [交易菜单测试](2027-01-02-merchant.md)核对插件创建的商人、交易价格、存量、经验球、并发查看及物品归还。 |
| 多人观察 | `tracking_stream_checks.py` 从生成、相对移动、绝对校正、朝向和移除包重建四名玩家彼此看到的状态。旧构建有两名观察者在第 32 步偏了 1,024 个定点单位，等于 0.25 格。修复后压缩 160 步、无压缩 104 步均通过，超距离开和再进入只产生一次移除与重建。参见[128 人与 256 人移动实测](2027-01-02-multiplayer.md)。 |

## 版本与兼容边界

`231823c` 覆盖 Java 1.17 至 26.4 共 35 个发行版、24 个协议的可写世界直连矩阵。210 次换版登录覆盖背包、合成、共享箱和重启。`64f2a8b` 另在 1.17 至 1.19.2 的八个发行版分别用空背包非管理员角色生存开局，进下界并返回。现已在[同一构建的 35 个独立生存存档](2027-01-01-survival-route.md)中复核这段往返。14 次加做下界采矿，其余 21 次验证基本路线，各版本的原版解码器共读取 1,308,985 帧。混合客户端回放还核对了弹射物、状态效果、告示牌和命令树。每次测试有独立的版本选择与执行结果，见[版本工具和范围](../../tools/minecraft-versions/README.md)。

客户端没有的状态效果不会被伪装成另一种效果。缺少必要物品、组件或地形映射时可能拒绝同步。不同版本的原版类能够解码指定报文，仍需要在图形客户端中检查画面、操作手感和模组界面。原生可写、只读预览和代理转接分别计数。

## 本地复核

从仓库根目录执行。构建时使用同一次生成的注册表、Java 类和原生桥。模组验收还需要成套的本地影子类和 `shadow_dispatch_table.h`、`shadow_dispatch_table.cpp`、`shadow_layout.h`。核对分发表与 Java 侧指纹，缺表构建可以运行普通协议测试，但不能据此报告模组可用。升级前请备份三个维度的世界文件、玩家档案和 `mobs.dat`。

```powershell
./scripts/build-java-rt.ps1
./scripts/build-native.ps1 -Preset msvc-x64-rel
python -B tools/server-bench/teleport_order_checks.py
python -B tools/server-bench/tracking_stream_checks.py --steps 160
python -B tools/server-bench/tracking_stream_checks.py --steps 104 --compression -1
python -B tools/server-bench/potion_checks.py
python -B tools/server-bench/mob_effect_checks.py
python -B tools/server-bench/natural_break_checks.py
python -B tools/server-bench/survival_route_self_test.py
bash tools/server-bench/run_rel.sh --with-worldgen --with-screen
```

发布脚本中的生存场景只验证开局和资源阶段。整次远征请另按[路线文档](2027-01-01-survival-route.md)运行 `--journey`，同时保存构建信息和分段文件。大型模组测试单独运行 `heavy_join_probe.py --all --strict`，并设置宿主和两套影子目录。已进入 PLAY 或已同步模组数据的记录不能证明模组的所有玩法均有效。
