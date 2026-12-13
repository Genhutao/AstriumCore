# Anvil 写回 v1（第 11 轮，持久化）

> 状态：**冻结** · 2026-12-09 · 目标：把 store 的内存状态写回 `.mca`，**往返可验证**

---

## 1. 为什么是现在

到此为止所有世界改动都在内存（store + 指针表视图），**进程退出即丢**。这是本项目"能不能真跑起来"的最后一道分界。

## 2. 关键约束

| 约束 | 理由 |
| --- | --- |
| **绝不写 fixture 原件** | `fixtures/world-20261209/` 是冻结基线，P3c 门禁逐块校验其哈希 |
| **只替换 `block_states`，保留其它所有 tag** | 高度图/群系/方块实体等我们尚未完全实现，重生成会丢数据 |
| 输出必须是**合法 region 文件**（8 KiB 头 + 4 KiB 时间戳 + 压缩 chunk） | 真实 Paper 要能读 |

## 3. 实现形态：NBT 外科手术

```
读原 chunk（解压）→ 解析成 NBT 树
   → 定位 sections[i].block_states（palette + data）
   → 用 store 的 state 重算 palette 与 packed longs，替换该 tag
   → 其余 tag 原样保留
→ 序列化 → zlib 压缩 → 写回 region（重算偏移表）
```

### 3.1 必须先有通用 NBT 树

现有 `anvil.cpp` 是**只读提取**（直接跳到目标 tag），写回需要可修改的树：

```c
typedef struct mc_nbt_tag mc_nbt_tag;      // kind + name + payload + children
mc_nbt_tag* mc_nbt_parse(const uint8_t* buf, size_t len);   // 深拷贝树
size_t      mc_nbt_serialize(const mc_nbt_tag* root, uint8_t* out, size_t cap);
void        mc_nbt_free(mc_nbt_tag* root);
mc_nbt_tag* mc_nbt_find(mc_nbt_tag* parent, const char* name);
int         mc_nbt_remove(mc_nbt_tag* parent, const char* name);
```

支持类型：`Byte/Short/Int/Long/Float/Double/String/ByteArray/List/Compound/LongArray/IntArray`

### 3.2 写回 API

```c
typedef struct mc_region_write_stats {
    uint64_t chunks_written;
    uint64_t sections_replaced;
    uint64_t bytes_out;
    char     error[256];
} mc_region_write_stats;

// 把 store 内容写回 region 目录（文件名 r.<cx>.<cz>.mca，从 store 的装载范围推导）
int mc_region_write_from_store(mc_chunk_store* s, const char* region_dir,
                               mc_region_write_stats* out);
```

### 3.3 宿主 CLI

```
mcchajian_host.exe --store-load <src_region> --store-area 4 --store-set 5 -59 5 10 \
                   --region-write <dst_dir>
[regionwrite] chunks=16 sections=<n> bytes=<n>
```

`dst_dir` 由脚本建临时目录；**不允许指向 fixture 原件**（CLI 侧拒绝包含 `world-20261209` 的路径）。

## 4. 判据（往返证明）

| # | 判据 |
| --- | --- |
| 1 | 写出的 region 可被**我们自己的 reader** 重新装载 |
| 2 | 重装载后的 `--store-hash` == 写入前的 store 哈希（**逐块相等**） |
| 3 | 重装载后的 world 状态/字符串哈希与「预期值」相等（改了 1 格 → 预期哈希 = 原哈希 + 该格改动） |
| 4 | **fixture 原件哈希不变**（写前写后对照） |
| 5 | 非 `block_states` 的 tag 保留（抽验 `Heightmaps`、`biomes` 存在且长度不变） |
| 6 | 23 道门禁全绿（既有行为零影响） |

## 5. 不做

- 不写方块实体、不写实体/玩家数据
- 不支持新建区块（只重写已装载的）
- 不改 fixture、不改 P3c 门禁
