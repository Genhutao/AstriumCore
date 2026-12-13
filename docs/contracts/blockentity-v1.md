# 方块实体 v1（P4b-2）

> 状态：**冻结** · 2026-12-09 · 数据源：区块 NBT `block_entities`（1.18+；兼容旧字段 `TileEntities`）

---

## 1. 读取内容

| 字段 | 来源 | 说明 |
| --- | --- | --- |
| `id` | `block_entities[i].id` | 如 `minecraft:chest`、`minecraft:sign` |
| 坐标 | `x/y/z`（int） | 世界坐标 |
| 物品数 | 容器类 `Items` 列表长度；非容器 0 | 仅计数，v1 不展开物品 |
| 文本行数 | 告示牌 `front_text.messages` 长度；无则 0 | 仅计数 |

缺失/未知类型按 0 处理，不报错。

## 2. C 接口（`native/src/bridge/blockentity.h`，冻结）

```c
typedef struct mc_be_info {
    char     id[64];      // "minecraft:chest"
    int32_t  x, y, z;
    uint32_t item_count;  // 容器物品数
    uint32_t line_count;  // 告示牌文本行数
} mc_be_info;

typedef struct mc_be_stats {
    uint64_t total;
    uint64_t with_items;
    uint64_t with_text;
    char     error[256];
} mc_be_stats;

// 为 store 内已装载区块补读方块实体（与 store 使用同一 region 目录）
int mc_be_load(struct mc_chunk_store* s, const char* region_dir, mc_be_stats* out);
uint64_t mc_be_count(const struct mc_chunk_store* s);
int      mc_be_at(const struct mc_chunk_store* s, uint64_t i, mc_be_info* out);
```

## 3. 宿主 CLI

```
mcchajian_host.exe --store-load <region> --store-area 4 --blockentities
[be] total=<n> with_items=<n> with_text=<n>
[be] sample <id> x=<x> y=<y> z=<z> items=<n> lines=<n>
```

## 4. 验收（P4b-2）

| # | 判据 |
| --- | --- |
| 1 | fixture 4×4 区域：`total >= 0`（该超平坦存档可能为 0，允许 0 但有统计输出） |
| 2 | 若 `total > 0`：至少一条 sample，坐标在 `[0,64)` 范围内 |
| 3 | 重复运行统计一致 |
| 4 | 未装载区块不影响统计（不崩） |
| 5 | `/W4` 零 error；既有门禁不回退 |

> 说明：本 fixture 为超平坦+村庄，方块实体可能很少。若 `total == 0`，判据 1 仍通过（有输出即算），但需在报告中写明"fixture 无方块实体"，并在后续用含容器/告示牌的存档补测。