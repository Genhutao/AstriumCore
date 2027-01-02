# 潜影盒携带、采集与存档

## 已验证的玩家流程

在协议 774 的独立服务器上，普通玩家放置带名的红色潜影盒，第二名玩家拾取、下线、重连，用副手横向放到相邻区块。目标位置跨过 X 轴的 15 与 16。每一端各自解码背包和掉落实体。停服后另行检查 `.mca`、`playerdata` 和 `item-drops.dat`。插件检查在运行时外部用 Paper API 单独编译。

| 入口 | 检查内容 |
| --- | --- |
| `shulker_craft_probe.py` | 在独立世界给原料。通过工作台先合箱子再合潜影盒。横排、单枚壳和过期点击不能取物。 |
| `container_round2_probe.py` | 重启后的无色盒在第 0 格装有 3 块石头。手挖只生成 1 个带容器组件的掉落实体。对照木桶分开掉桶和内容物。 |
| `shulker_checks.py` | 三端观察同一个掉落实体。核对第 0、8、26 格和中间空格、耐久与插件数据。另测插件取消、同色换物、修改库存后拒绝旧破坏、两种方向的箱盖碰撞、漏斗双向输送、嵌套拒绝、创造空盒和非空盒、禁止掉落、满 4,096 个掉落槽后的回滚。 |
| `shulker_state_checks.py` | 17 种颜色含原色，`BlockStateMeta` 返回独立的未放置快照。设置、清除和重新赋值后核对原物品。放置与重启后测试同名钥匙和空手。方块与物品用同一插件键存不同值，采集后检查两份值和锁仍分别存在。 |
| `join_footing_probe.py` | 五名玩家在保存位置重连，首次挖掘不发移动包。实心地面、半砖和跨区块踩边挖石头需 6 刻，悬空与完全踏出边缘需 29 刻。取消后原方块和背包保持不变。 |

`ContainerContentsSelfTest` 在 JVM 内单独验收正常与非法组件、深拷贝、已装填的弩、药水、附魔书、装备槽、物品字节与配置映射。协议 774 的 `minecraft:container` 使用带空位的连续槽，磁盘条目显式记录 `slot`。物品自带数据使用 `minecraft:custom_data`，方块插件数据使用 `minecraft:block_entity_data`，锁使用 `minecraft:lock`。

## 验证与限制

```powershell
python -B tools/server-bench/shulker_craft_probe.py
python -B tools/server-bench/shulker_checks.py
python -B tools/server-bench/shulker_state_checks.py
python -B tools/server-bench/join_footing_probe.py
```

以上脚本分别创建临时世界。内容物换版读回见[协议矩阵](../../tools/minecraft-versions/README.md)。跨版本的内容物、钥匙、创造写入应分别验证。工作台原料由插件准备，末地城取得壳的生存路径单独记录。

放置时先准备完整的方块实体，校验手里的物品、方块和库存修订号。破坏时先预留一个能完整表达原物品的掉落槽，再核对修订号并提交移除。容器有 27 格。普通掉落槽的共享内存补丁上限为 4,096 字节。超出当前容量或遇到无法转换的方块实体字段时，玩家正常采集会被拒绝，原有物品留在方块中。插件明确关闭掉落或关闭 `doTileDrops` 时遵循禁用掉落的规则。
