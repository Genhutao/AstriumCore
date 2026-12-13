# 世界快照 fixture · 2026-12-09

## 来源

从 `_testserver/world/region` 复制，快照时间 **2026-12-09 03:15**（Paper 1.21.11 停服保存后的状态）。

## 为什么冻结

`_testserver/world` 会被**每次起服/停服改写**（Paper 保存区块、生成结构）。
P3b 记录的状态哈希 `0xC32E7F27E4FB2325` 就是因此在 Paper 探针跑完后失效的。
**验收基线必须建立在不可变数据上**，所以快照至此目录，后续脚本一律指向这里。

## 基线（本快照）

| 指标 | 值 | 产生方 |
| --- | --- | --- |
| `--load-world` | `chunks=16 blocks=262144 fallbacks=0` | C++ `mc_world_load` |
| `--world-hash`（stateId FNV） | `0x1194D730C7995FD2` | C++ |
| `--world-strhash`（规范化字符串 FNV） | `0x993B81BCC9028257` | C++ |
| Paper `[whash]`（同区域同算法） | `0x993B81BCC9028257` | Bukkit 插件 `WorldHashProbe` |

> **两侧字符串哈希相等**，这是"我们的世界解码 == 插件看到的世界"的外部实现证明（P3c 门禁）。

## 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe --load-world "fixtures\world-20261209\region" --world-hash --world-strhash
```

Paper 侧复现（可选，需把 fixture 放回 `_testserver/world/region` 后起服）：

```
[whash] blocks=262144 fnv=0x993B81BCC9028257
[whash] sample: minecraft:bedrock | minecraft:dirt | minecraft:grass_block[snowy=false] | minecraft:dirt_path | minecraft:air
```

## 注意

- 这是**只读基线**，任何脚本都不得写入该目录。
- 若将来升级 MC 版本，另建 `world-<版本>-<日期>` 快照，不要原地覆盖。