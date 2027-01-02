# 潜影盒携带、采集与存档

## 已验证的玩家流程

在协议 774 的独立服务器上，普通玩家放置带名的红色潜影盒，第二名玩家拾取、下线、重连，用副手横向放到相邻区块。目标位置跨过 X 轴的 15 与 16。每一端各自解码背包和掉落实体。停服后另行检查 `.mca`、`playerdata` 和 `item-drops.dat`。插件检查在运行时外部用 Paper API 单独编译。

| 入口 | 检查内容 |
| --- | --- |
| `shulker_craft_probe.py` | 在独立世界给原料。通过工作台先合箱子再合潜影盒。横排、单枚壳和过期点击不能取物。 |
| `container_round2_probe.py` | 重启后的无色盒在第 0 格装有 3 块石头。手挖只生成 1 个带容器组件的掉落实体。对照木桶分开掉桶和内容物。 |
| `shulker_checks.py` | 三端观察同一个掉落实体。核对第 0、8、26 格和中间空格、耐久与插件数据。另测插件取消、同色换物、修改库存后拒绝旧破坏、两种方向的箱盖碰撞、漏斗双向输送、嵌套拒绝、创造空盒和非空盒、禁止掉落、满 4,096 个掉落槽后的回滚。 |
| `shulker_state_checks.py` | 17 种颜色含原色，`BlockStateMeta` 返回独立的未放置快照。设置、清除和重新赋值后核对原物品。放置与重启后测试同名钥匙和空手。方块与物品用同一插件键存不同值，采集后检查两份值和锁仍分别存在。 |
| `shulker_payload_checks.py` | 五次启动。每格放 1 至 27 块石头并写入不同的 2,048 字节插件数据。对照网络、方块和玩家存档、地面掉落物与拾取后的 27 份原始字节，组件补丁共 56,677 字节。 |
| `classic_drop_receipt_probe.py` | 1.16.2、1.16.3、1.16.4、1.16.5 的个人背包空槽、单件、整组和重复丢弃。每次先核对物品数量和游标，再判定事务回执，共 16 次。 |
| `join_footing_probe.py` | 五名玩家在保存位置重连，首次挖掘不发移动包。实心地面、半砖和跨区块踩边挖石头需 6 刻，悬空与完全踏出边缘需 29 刻。取消后原方块和背包保持不变。 |

`ContainerContentsSelfTest` 在 JVM 内单独验收正常与非法组件、深拷贝、已装填的弩、药水、附魔书、装备槽、物品字节与配置映射。协议 774 的 `minecraft:container` 使用带空位的连续槽，磁盘条目显式记录 `slot`。物品自带数据使用 `minecraft:custom_data`，方块插件数据使用 `minecraft:block_entity_data`，锁使用 `minecraft:lock`。

## 验证与限制

```powershell
python -B tools/server-bench/shulker_craft_probe.py
python -B tools/server-bench/shulker_checks.py
python -B tools/server-bench/shulker_state_checks.py
python -B tools/server-bench/shulker_payload_checks.py
python -B tools/server-bench/join_footing_probe.py
```

以上脚本分别创建临时世界。内容物换版读回见[协议矩阵](../../tools/minecraft-versions/README.md)。跨版本的内容物、钥匙、创造写入应分别验证。工作台原料由插件准备，末地城取得壳的生存路径单独记录。

放置时先准备完整的方块实体，校验手里的物品、方块和库存修订号。破坏时先预留一个能完整表达原物品的掉落槽，再核对修订号并提交移除。容器有 27 格。共享内存仍有 4,096 个槽。每个槽内联 4,096 字节。更大的补丁按需分配，单个补丁最多 1 MiB，所有存活槽和正在预留的槽合计最多使用 64 MiB 扩展数据。网络观察者可暂时保留旧值的只读引用。总预算不包含引用暂留、解码、文件缓冲和 JVM 堆。超出容量或遇到无法转换的方块实体字段时，玩家正常采集会被拒绝，原有物品留在方块中。插件明确关闭掉落或关闭 `doTileDrops` 时遵循禁用掉落的规则。

### 大组件与回执

共享布局保持 ITEMDROP v4。读取者若发现 `nbt_len` 超过步长，需要使用 `mc_itemdrop_nbt`，不能直接读后续物品的槽。原有 `mc_itemdrop_set_nbt` 仅接受内联长度，4,097 字节仍返回 -4。较大的补丁保存在原来的 `item-drops.dat` 变长字段，重启时先核对 CRC、逐项解码并预留全批空间。旧版程序不支持读取含超长条目的文件。回退前应在新版收回超长掉落物并备份世界。

在 `native` 目录执行 `cmake --build --preset msvc-x64-rel --target check_itemdrop_payload` 可检查 1 MiB 与 64 MiB 边界、满额后的整批回滚、释放与复用、过期实体 ID、相同长度替换以及差一个字节时的合并行为。实服额外核对菜单、Q 键、自然破坏、插件替换、自定义数据和重启。跨版本创造写入、整包背包和单个掉落物使用各自的大小检查。

在 1.16.2 上，修复前的单件丢弃已经扣除了物品，服务端仍发送否定回执。修复后玩家物品扣除成功、需要主动同步菜单时，连接线程只发送一次权威内容并肯定交易。插件否决与空槽操作仍否定交易。菜单实服检查通过 318 项。经典协议测试通过 `classic_drop_receipt_probe.py --help` 查看主机、类路径和协议表参数。
