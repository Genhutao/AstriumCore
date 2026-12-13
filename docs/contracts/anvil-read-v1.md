# Anvil 只读 v1（P3）

> 状态：**冻结** · 2026-12-09 · 目标：从真实 `.mca` 读出区块方块，映射到注册表 stateId
> 依赖：`registry-v1`（stateId 语义）、`third_party/miniz`（MIT，zlib/gzip inflate）

---

## 1. 容器格式（`.mca`）

| 区域 | 偏移 | 内容 |
| --- | --- | --- |
| 位置表 | 0 | 1024 × 4B 大端：`sectorOffset(3B) << 8 \| sectorCount(1B)` |
| 时间戳表 | 4096 | 1024 × 4B（忽略） |
| 数据区 | 8192 | 扇区（4096B）拼接 |

区块下标：`idx = (cx & 31) + ((cz & 31) << 5)`

区块数据（`sectorOffset * 4096` 起）：

| 偏移 | 类型 | 含义 |
| --- | --- | --- |
| 0 | u32 BE | 负载长度（不含这 4 字节） |
| 4 | u8 | 压缩类型：1=gzip，2=zlib，3=无压缩 |
| 5 | … | 压缩后的 NBT |

解压用 miniz：
- gzip → `tinfl_decompress_mem_to_heap` / `mz_uncompress`（按 gzip 头处理）
- zlib → `mz_uncompress`
- 3 → 直接用

## 2. NBT → 方块（1.18+ 区块格式）

```
root(compound)
└── "sections": list<compound>
     ├── "Y": byte        // 段索引，世界 y = Y*16 .. Y*16+15
     └── "block_states": compound
          ├── "palette": list<compound>   // [{Name:"minecraft:stone", Properties:{...}}, ...]
          └── "data": long[]              // 可选；单元素 palette 时缺省
```

解码：

```
bits   = max(4, ceil(log2(paletteCount)))
perLong = 64 / bits
idx    = (y*16 + z)*16 + x      // 段内局部坐标
value  = (data[idx / perLong] >> ((idx % perLong) * bits)) & ((1<<bits)-1)
state  = palette[value] 中的方块 -> 取该方块的 defaultState（v1 忽略 Properties）
```

段内缺 `data` → 全段都是 `palette[0]`。

## 3. C 接口（新增，`native/src/bridge/anvil.h` 私有头即可）

```c
typedef struct {
    uint64_t chunks_total;      // 位置表里非零项
    uint64_t chunks_read;       // 成功解析
    uint64_t sections;          // 解码的 section 数
    uint64_t blocks;            // 解码方块总数
    uint64_t palette_unresolved;// 名字在注册表里找不到的调色板项数
    uint32_t max_state;         // 观测到的最大 stateId
    uint32_t bedrock_ok;        // overworld y∈[-64,-60] 全为基岩 -> 1
    char     error[256];        // 首个错误
} mc_anvil_stats;

int mc_anvil_probe(const char* path, mc_anvil_stats* out);
```

- `mc_anvil_probe` 打开文件、遍历位置表、解压+解析每个区块、累积统计；遇到错误记录到 `error` 并返回非 0。
- 只读，不修改文件。
- 不引入新 JNI 导出。

## 4. 验收（P3a-2）

| # | 判据 |
| --- | --- |
| 1 | 对 `_testserver/world/region/r.0.0.mca` 返回 0，`chunks_read > 0` |
| 2 | `palette_unresolved == 0`（1.21.11 原版方块名应全部命中注册表） |
| 3 | `max_state < mc_reg_state_count()`（29,671） |
| 4 | `bedrock_ok == 1`：**对含 bedrock 的底部段（Y=-4），世界 y=-64 整层 256 格全为 bedrock** |
| 5 | 重复运行结果一致（同一文件同一统计） |
| 6 | MSVC /W4 零 error；G1/G3a 不回退 |

> 说明：`bedrock_ok` 是**语义正确性**的关键证据——只有 palette 索引、位宽、`perLong`、坐标序全部正确，基岩层才可能完整。这是在没有第二实现可对比时的最强自证。
>
> **v1.1 修订（2026-12-09）**：实测 `_testserver/world/region/r.0.0.mca` 为**超平坦**存档（y=-64 整层基岩，y=-63..-61 泥土，y=-60 草方块，其余空气），原判据"y∈[-64,-60] 全为基岩"在该文件上不成立。判据改为"底部段世界 y=-64 整层 256 格全为 bedrock"，自证力度不变（y 序/位宽/坐标序任一错误都会破坏整层一致性）。