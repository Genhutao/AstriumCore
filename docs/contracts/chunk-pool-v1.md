# 区块池装载 v1（P3b）

> 状态：**冻结** · 2026-12-09 · 依赖：`anvil-read-v1`、`registry-v1`、`world-layout-v1`

---

## 1. 映射规则

| 项 | 规则 |
| --- | --- |
| 世界范围 | 64×64×64（`world-layout-v1`） |
| 区块范围 | 区块 `(cx, cz)` ∈ `[0,4)×[0,4)` → 方块 `x = cx*16 + lx`、`z = cz*16 + lz` |
| 段映射 | 段 `Y` ∈ `[-4,-1)` → 世界 `y = (Y + 4) * 16 + ly`（即 y 0..63） |
| 缺失区块 | 整块 air（state 0） |
| 段缺失 / 无 `block_states` | air |
| 越界段 | 忽略 |
| 方块状态 | `mc_reg_state_of(block, props)`（见 `registry-state-v1`）；属性解析失败 → 该方块 defaultState |

> 只装载 `[0,4)×[0,4)` 的区块，其它区块忽略——这是**固定池**，P4 再改动态。

## 2. C 接口（声明冻结，实现在 `native/src/bridge/worldload.cpp`）

```c
typedef struct mc_world_stats {
    uint64_t chunks_loaded;   // 成功装载的区块数（<= 16）
    uint64_t blocks_written;  // 写入的方块数（<= 262144）
    uint64_t state_fallbacks; // 属性解析失败回退 defaultState 的次数
    char     error[256];
} mc_world_stats;

// region_dir 例如 "J:\\MC-chajian\\_testserver\\world\\region"
int mc_world_load(mc_bridge* b, const char* region_dir, mc_world_stats* out);
```

- 装载前先把世界清零（全 air）
- 返回 0 表示成功（允许部分区块缺失）

## 3. 世界哈希（差分的前置）

```c
// FNV-1a 64：对 64³ 个 u32 stateId 按 index = x | (z<<6) | (y<<12) 顺序累乘
uint64_t mc_world_hash(const mc_bridge* b);
```

- 初值 `0xcbf29ce484222325`，素数 `0x100000001b3`
- 对每个 stateId 取 4 字节小端参与哈希
- 结果必须**确定性**：同一 region → 同一哈希

## 4. 宿主 CLI

```
mcchajian_host.exe --load-world <region_dir> [--world-hash]
```

输出：

```
[wload] chunks=<n> blocks=<n> fallbacks=<n>
[hash] fnv=0x<16 位十六进制>
```

失败时打印 `[wload] error: ...` 并 exit 7。

## 5. 验收（P3b-1）

| # | 判据 |
| --- | --- |
| 1 | 对 `_testserver/world/region` 返回 0，`chunks_loaded >= 9`（实测该存档有 9 个地形区块） |
| 2 | `blocks_written == 262144`（整池写满，含 air） |
| 3 | 装载后 `--world-hash` 两次运行哈希一致 |
| 4 | **地形覆盖区**（该存档为 3×3 区块 = 48×48）世界 `y=0` 整层为 bedrock；无地形区块为 air（v1.1 修订：原"整 64×64"与"缺失区块→air"不可同时成立） |
| 5 | 对同一 region 反复装载，哈希不变（幂等） |
| 6 | 缺失区块（如 r.9.9）装载不崩、哈希为 air 基线 |