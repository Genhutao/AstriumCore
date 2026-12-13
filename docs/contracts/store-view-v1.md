# Store 视图镜像 v1（P7c）

> 状态：**冻结** · 2026-12-09 · 目的：让 Java 侧 `McBlock.getType()` 读到**真实存档方块**，而不是 64³ 测试世界；仍然 **0 JNI**（共享内存 + Unsafe）

---

## 1. 形态

C++ 把 `mc_chunk_store` 里已装载的区块**摊平**成一块连续镜像（64B 对齐），Java 按固定偏移直读。

```
镜像 base
+0    u64 magic   = 0x4D43535456495A31   ("MCSTVIZ1")
+8    u64 abi     = 1
+16   u64 chunks_x
+24   u64 chunks_z
+32   u64 chunk_table_off = 128
+40   u64 sections_off
+48   u64 bytes
+56   u64 reserved
+64..127  保留
+128  chunk table：chunks_x*chunks_z × 8B（u32 cx, u32 cz）
+...   sections：每区块 24 段 × 4096 × u16，按 (cz 外层, cx 内层) → 段 0..23 顺序
```

**段内索引（必须与 store 一致）**：

```
ly = y & 15 ; lz = z & 15 ; lx = x & 15
local = (ly * 16 + lz) * 16 + lx
addr  = sections_off + ((chunk_index * 24 + section) * 4096 + local) * 2
```

`section = (y + 64) >> 4`，`chunk_index = cz_local * chunks_x + cx_local`。

## 2. C 接口（`native/src/bridge/storeview.h`，冻结）

```c
typedef struct mc_store_view_stats {
    uint64_t chunks;
    uint64_t bytes;
    char     error[256];
} mc_store_view_stats;

void* mc_store_view_build(mc_chunk_store* s, int cx0, int cz0, int cx1, int cz1,
                          mc_store_view_stats* out);
```

- 分配独立内存（`VirtualAlloc` / `mmap`），64B 对齐
- 未装载的区块：整块 0（air）
- 未装载段：0（air）

## 3. 宿主 CLI

```
mcchajian_host.exe --store-attach <region_dir> --store-area 4 [--probe 40 --fast]
```

- 创建 store → 装载 → `mc_store_view_build` → 把镜像地址通过 JVM 参数 `-Dmcchajian.storeView=<十进制地址>` 传给 Java
- 打印 `[store-attach] chunks=<n> bytes=<n> base=0x...`

## 4. Java 侧

- `com.mcchajian.rt.store.StoreView`：读 `mcchajian.storeView` 属性 → 校验 magic/abi → `getState(x,y,z)`（0 JNI）
- `McBlock.getType()`：**若 StoreView 已挂载**，走 StoreView；否则回退旧 `WorldView`（64³）
- 输出：
```
[storeview] attached=1 chunks=16 bytes=3145728
[storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR
[hold] store-gettype ns_per_op=<x.xx> ops=1000000
```

## 5. 验收（P7c）

| # | 判据 |
| --- | --- |
| 1 | `[store-attach] chunks=16 bytes=` 与 `16 × 24 × 4096 × 2 = 3,145,728` 一致 |
| 2 | `[storeview] attached=1`，magic/abi 校验通过 |
| 3 | 采样：`(0,-64,0)=BEDROCK`、`(5,-63,0)=DIRT`、`(0,63,0)=AIR`（fixture 为超平坦） |
| 4 | `[hold] store-gettype ns_per_op` ≤ 50 |
| 5 | **交叉校验**：StoreView 在世界坐标 `y∈[-64,-1]` 上映射到 64³ 世界的 `y+64` 后，与 `WorldView` 逐块一致（262,144 格 0 差异） |
| 6 | 既有全部行不变；回归全绿 |

> 判据 5 是关键：它把"新视图"与"已验证过的旧视图"钉死，避免"接了个新数据源但映射错了"。fixture 正是 P3c 差分用过的同一份数据。