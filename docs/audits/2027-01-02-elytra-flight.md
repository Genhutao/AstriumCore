# 鞘翅返航后的实飞与烟花助推

2027-01-02，协议 774，原版 1.21.11。第一段沿用[末地船远征](2027-01-02-end-ship.md)的归家角色和物品。第二段使用独立的 Paper 场景，可控制发射和爆炸事件。普通玩家航线没有领取烟花、脚手架或鞘翅。

## 原角色滑翔

`city_glide_route.py` 先核对首杀、末地城、两枚壳、展示框及开箱合成的记录和快照，再复制完整的归家存档。只有独立的停服账号拥有 OP，角色退出后才用它发送一次 `/stop`。沿用 Normal 生存角色 `TrailWalker`，升级宿主需要显式 `--upgrade`。此前的生存远征使用分段续档，本次是原记录的延续。

- 从物品栏 24 格把鞘翅换到快捷栏，再用数字键与胸甲位互换。原炉顶 (38.5, 68, -13.5) 起跳，朝东平视。第七帧进入下落，发送一次本实体的 `START_FALL_FLYING`。
- 客户端用水平、无助推的滑翔公式推进 28 帧。每一步用收到的区块核对空间和落点，并核对服务端的飞行、站立两次状态切换。沙滩落在 (47.90750479111, 65, -13.5)，使用 1 点耐久，再换回原铁胸甲。
- 比较关闭后的背包和服务器实际同步的物品槽，保留龙蛋、展示框、潜影盒、其他所有物品及组件、9.22 点生命和 12,241 点经验。记录校验会拒绝错误的穿戴槽、缺失或伪造的姿态、提前起飞、变更过的位移以及额外指令。
- 初次探针读取飞行姿态过早，原始包在第 11 帧送达。改为至多等 3 秒取得第 11 帧前后已发出的姿态确认，期间不发送后续移动，回读仍校验顺序。独立运行两次成功，分别由原版 JAR 解码 949 和 824 帧，各有 49 个区块、1,176 个区段和 35 次位移。后台实体和时间更新可改变总帧数。

最终记录 SHA-256 为 `da7116f1b0abdc70cedcccd6889bc6997a0aacf17114723a80619eaf61345cc8`，原版 JAR SHA-1 为 `64bb6d763bed0a9f1d632ec347938594144943ed`。构建使用 `becf0c5` 加烟花助推变更的隔离原生与 Java 增量，功能随后合并到 `513fe99`。每次运行的 `results.json` 另存宿主、桥、Java 和演示类的实际散列。

```powershell
$sourceArgs = @('--resume',$egg,'--city',$city,'--tower',$tower,'--wings',$wingRun,'--tables',$tables)
python -B tools/server-bench/city_glide_route.py @sourceArgs --upgrade --out $out
python -B tools/server-bench/city_glide_route.py @sourceArgs --readback $flight --references $references --java $java --out $audit
python -B -m unittest discover -s tools/server-bench -p 'test_city_glide_route.py'
```

`$wingRun` 指包含 `ship` 和 `home` 的远征目录，`$flight` 指新输出下的 `flight` 目录。其余来源和原版解码器参数与末地船脚本一致。需要指定构建时可额外传入 `--host`、`--classes`、`--demo` 和 `--world-dir`。

## 三人烟花协议专项

`rocket_flight_probe.py` 进入 `run_rel.sh` 的 Paper 检查列表。插件仅链接公开 Paper API，在专用测试世界准备纸、火药和未装备的鞘翅。玩家实际摆放配方、取出结果、正常停服并重连，验证以下行为。

- 2×2 物品栏和 3×3 工作台均支持 1 张纸配 1、2 或 3 格火药，分别得到一至三级烟花。连续合成两份得到六发。另查少纸、缺火药、重复纸、星形图案和超过三格火药等五种拒绝条件及 NBT 保存。
- 主手和副手右键都要求有效滑翔。先预留实体编号，再派发 `PlayerElytraBoostEvent` 和 `ProjectileLaunchEvent`，回调后复查玩家、世界、手槽与鞘翅。覆盖取消、回调移除实体、免消耗、重入、修改外观、换手槽、原版时长与 `FireworkExplodeEvent` 取消。API 的两个直接发射入口不会扣除手上物品。
- 每名观察者收到同一实体 UUID、火箭物品、附着实体与角度字段。晚加入、隐藏与显示玩家、离开再进入视野都按观察关系同步。跨维度移除不会产生爆炸。检查世界 UUID、实体类和包围盒查询。
- 实际 774 客户端收到附着元数据后自行计算每刻速度。服务端采纳既有移动通道的坐标，不再叠加第二次速度包。此专项核实附着、寿命、扣减、可见性和事件，未用游戏客户端测量加速度。另跑 `player_death_probe.py --glide` 原有双启八组，包括悬空校验、姿态否决、装备更换和 20 刻磨损。

当前限定为普通、无烟火之星的附着火箭，手物品若带无法复现的其他组件则拒绝并保留。支持飞行时长值 0 至 255，普通配方使用 1 至 3。每人同时最多 16 发，宿主最多 4,096 发；未完成的发射不会留下飞行物。该实现不包含对地独立发射、图案和爆炸伤害，活动助推不会跨断线或停服保存。

```powershell
python -B tools/server-bench/rocket_flight_probe.py
python -B tools/server-bench/player_death_probe.py --glide
```
