# P3c Paper 侧探针结果（WorldHashProbe）

- 平台：Paper 1.21.11 build 132 (MC 1.21.11)，Java 21（F:\JDK21\jdk-21.0.3+9）
- 插件：`plugins/WorldHashProbe`（package `com.mcchajian.whash`，profile `paper121`，paper-api provided）
- 部署：`_testserver/plugins/WorldHashProbe.jar`（跑前将 DemoPlugin.jar / DemoGradle.jar 移入 `_off`，跑完已还原）

## 实测输出（server logs/latest.log）

```
[03:15:24] [Server thread/INFO]: [WorldHashProbe] Enabling WorldHashProbe v1.0.0
[03:15:24] [Server thread/INFO]: [WorldHashProbe] [whash] blocks=262144 fnv=0x993B81BCC9028257
[03:15:24] [Server thread/INFO]: [WorldHashProbe] [whash] sample: minecraft:bedrock | minecraft:dirt | minecraft:grass_block[snowy=false] | minecraft:dirt_path | minecraft:air
[03:15:24] [Server thread/INFO]: [WorldHashProbe] Disabling WorldHashProbe v1.0.0
```

第二次运行结果完全一致：`blocks=262144 fnv=0x993B81BCC9028257`（确定性验证通过）。

## 关键数字

| 项 | 值 |
| --- | --- |
| blocks | 262144 (=64×64×64) |
| fnv | `0x993B81BCC9028257` |
| 遍历顺序 | wy 最慢 → wz → wx 最快（index 升序） |
| 采样（前 5 个不同字符串） | bedrock / dirt / grass_block[snowy=false] / dirt_path / air |

## 备注

- `BlockData#getAsString()` 实际输出 `minecraft:grass_block[snowy=false]`，与契约样例格式一致（含命名空间、方括号、键=值、小写）。
- 世界中除平整层外还出现 `minecraft:dirt_path`（超平坦 + 结构/村庄生成），哈希按实际世界数据计算。
- 插件仅调用 `getBlockAt(...).getBlockData().getAsString()`，只读且在 4×4 区块 / y∈[-64,-1] 范围内。
- 服务器自行 `Bukkit.shutdown()`，进程退出码 0（耗时约 12–20s）。
