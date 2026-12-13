# 世界附加数据 v1（P4a-2）

> 状态：**冻结** · 2026-12-09 · 依赖：`chunk-store-v1`、`anvil-read-v1`
> 目标：从区块 NBT 读出 **生物群系 / 高度图 / 光照**，并可通过 store 查询。

---

## 1. 数据来源（1.18+ 区块 NBT）

| 数据 | NBT 位置 | 说明 |
| --- | --- | --- |
| 生物群系 | `sections[i].biomes`（调色板 + long[]） | 每段 4×4×4 单元，段内索引 `(y*4+z)*4+x` |
| 高度图 | 根 `Heightmaps.WORLD_SURFACE`（long[]，9 位、256 项） | 最高非空气方块 y+1 |
| 方块光 | `sections[i].BlockLight`（byte[2048]，4 位×4096） | 段内 `(y*16+z)*16+x` |
| 天空光 | `sections[i].SkyLight`（byte[2048]） | 同上 |

缺失字段按 0 处理（v1 不做推导）。

## 2. C 接口（`native/src/bridge/attrs.h`，冻结）

```c
typedef struct mc_attrs_stats {
    uint64_t chunks_with_biomes;
    uint64_t chunks_with_heightmap;
    uint64_t sections_with_light;
    char     error[256];
} mc_attrs_stats;

// 为 store 内已装载区块补读附加数据（需与 store 使用同一 region 目录）
int mc_attrs_load(struct mc_chunk_store* s, const char* region_dir, struct mc_attrs_stats* out);

uint32_t mc_attrs_biome(const struct mc_chunk_store* s, int x, int y, int z);   // 0 = 未知/未装载
int      mc_attrs_height(const struct mc_chunk_store* s, int x, int z);          // -1 = 未知
uint32_t mc_attrs_light_block(const struct mc_chunk_store* s, int x, int y, int z);
uint32_t mc_attrs_light_sky(const struct mc_chunk_store* s, int x, int y, int z);
```

## 3. 宿主 CLI

```
mcchajian_host.exe --store-load <region> --store-area 4 --attrs
[attrs] biomes=<n> heights=<n> lights=<n>
[attrs] sample biome(0,0,0)=<id> height(0,0)=<h> sky(0,0,0)=<v> block(0,0,0)=<v>
```

## 4. 验收（P4a-2）

| # | 判据 |
| --- | --- |
| 1 | fixture 4×4 区域：`biomes > 0`、`heights > 0`、`lights > 0` |
| 2 | 无植被列 `height == -60`；含树木列更高（`WORLD_SURFACE` 取最高**非空气**方块，含树干/树叶）。实测 4×4 区域 1024 列中 81 列位于 chunk(3,3) 且有橡树（-59/-58/-56） |
| 3 | 天空光：`y=-64`（地下）`== 0`；`y=63`（高空）`== 15`；实测列 (0,0)：`y=-64..-60` 为 0、`y=-59..63` 为 15 |
| 4 | 方块光：地表以上 `== 0` |
| 5 | 生物群系：4×4 区域内所有列取值相同（超平坦单群系） |
| 6 | 未装载区块查询返回 0/-1，不崩 |
| 7 | 重复运行统计一致 |
---

## 5. 修订记录

- **v1.1（2026-12-09）**：§4#2 原写"任意列 height == -60"过于理想。`WORLD_SURFACE` 语义是"最高**非空气**方块 +1"，含树木，故 chunk(3,3) 有 81 列为 -59/-58/-56。判据改为"无植被列 == -60，含树列更高"，实现保持忠实读取。
