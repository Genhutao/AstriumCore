# 动态区块池 v1（P4a）

> 状态：**冻结** · 2026-12-09 · 与 `world-layout-v1` **并存**（不替换 64³ 测试世界，避免回退 G3a/P3b/P3c）

---

## 1. 形态

| 项 | 规则 |
| --- | --- |
| 坐标域 | 世界方块坐标 `x,z ∈ [-2^20, 2^20)`；`y ∈ [-64, 319]` |
| 区块 | 16×16，段 16 高（y -64..319 → 24 段） |
| 状态存储 | **u16**（stateId < 29,671，安全） |
| 空段 | 不分配（全 air 段 `sections[i] == nullptr`） |
| 分配 | 装载时按需分配；单段 8 KB |
| 上限 | 默认最多 4096 区块（可配置），超出返回错误而非崩溃 |
| 缓存 | 每个 store 维护 `last_chunk` 指针与坐标，命中 O(1) |

## 2. C 接口（`native/src/bridge/store.h`，冻结）

```c
typedef struct mc_chunk_store mc_chunk_store;

typedef struct mc_store_stats {
    uint64_t chunks_loaded;
    uint64_t sections_allocated;
    uint64_t bytes_allocated;
    uint64_t blocks_written;
    uint64_t palette_unresolved;
    char     error[256];
} mc_store_stats;

mc_chunk_store* mc_store_create(void);
void            mc_store_destroy(mc_chunk_store* s);

// 装载 region 目录下覆盖 [cx0,cx1)×[cz0,cz1) 的区块；不存在的区块跳过
int  mc_store_load_region(mc_chunk_store* s, const char* region_dir,
                          int cx0, int cz0, int cx1, int cz1, mc_store_stats* out);

uint32_t mc_store_get(const mc_chunk_store* s, int x, int y, int z);  // 越界/未装载 -> 0(air)
uint64_t mc_store_hash(const mc_chunk_store* s);                      // 按 (chunk, section, local) 规范顺序
int      mc_store_has_chunk(const mc_chunk_store* s, int cx, int cz);
```

## 3. 哈希（store 专用）

顺序：按 **区块字典序 (cz 外层, cx 内层) → 段 Y 升序 → z → y → x** 遍历已装载区块，
对每个 u32（由 u16 状态扩展）按小端 4 字节参与 FNV-1a64（初值 `0xcbf29ce484222325`，素数 `0x100000001b3`）。
未装载区块**不参与**（与"air 也算"不同，这是 store 的语义）。

## 4. 宿主 CLI

```
mcchajian_host.exe --store-load <region_dir> --store-area <n> [--store-hash]
```

- `--store-area n`：装载 `[0,n)×[0,n)` 区块（默认 4）
- 输出：
```
[store] chunks=<n> sections=<n> bytes=<n> blocks=<n> unresolved=<n>
[storehash] fnv=0x<16 位大写>
```

## 5. 验收（P4a-1）

| # | 判据 |
| --- | --- |
| 1 | `--store-area 4` 在 fixture 上装载 16 区块、`unresolved=0` |
| 2 | 同一区域 `mc_store_get` 与 `world-layout-v1` 的 `WorldView` 值**逐块一致**（64×64×64 = **262,144** 个方块，0 差异） |
| 3 | 哈希两次一致 |
| 4 | `--store-area 8` 装载 64 区块，内存 `bytes_allocated` 与段数吻合（sections×8KB） |
| 5 | 越界/未装载区块查询返回 0，进程不崩 |
| 6 | 单次 `get` 开销 ≤ 10 ns（1M 次随机查询基准） |
---

## 6. 修订记录

- **v1.1（2026-12-09）**：修正 §5#2 的算术错误。4×4 区块 = 64×64 列，×64 高 = **262,144** 格（原文误写 4×4×64=65,536）。crosscheck 口径为全量 262,144 格。

---

## 附录 A：只读段访问器（v1.1，2026-12-09）

```c
const uint16_t* mc_store_section_ptr(const mc_chunk_store* s, int cx, int cz, int section);
```

- 未装载区块 / 段未分配 / 参数越界 → `nullptr`
- 返回指向 8 KB 段的只读指针（4096 × u16），布局 `local=(ly*16+lz)*16+lx`
- **纯只读**：不修改 store、不动 `last_chunk` 缓存
- 用途：`storeview.cpp` 按段 `memcpy` 摊平镜像（替代逐格 `mc_store_get`，实测 ≈276×），且与逐格结果逐字节等价
