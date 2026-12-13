# C++ store 写入 v1（P8b-1）

> 状态：**冻结** · 2026-12-09 · 范围：**只做 store 内存写入 + 读回**，不写回 `.mca`、不发事件

---

## 1. 接口（`native/src/bridge/store.h` 追加，冻结）

```c
// 写一个方块；坐标越界或区块未装载返回 0（不写）
int      mc_store_set(mc_chunk_store* s, int x, int y, int z, uint32_t state);
```

- 语义：直接改 store 段内 u16；已装载区块内任意 `y∈[-64,319]`
- 未装载区块：返回 0（不分配——分配属 P9 动态池）
- 写入后 `mc_store_hash` 必然变化（用于自证）

## 2. 宿主 CLI

```
mcchajian_host.exe --store-set <x> <y> <z> <state> --store-load <region> --store-area 4 [--store-hash]
```

- `--store-set` 接受 4 个参数（坐标 + state）
- 先装载、再写、再算哈希
- 输出：
```
[storeset] x=<x> y=<y> z=<z> state=<s> ok=<0|1> readback=<v>
[storehash] fnv=0x...
```

## 3. 验收（P8b-1）

| # | 判据 |
| --- | --- |
| 1 | 对 `(5,-59,5)` 写 `state=10`：`ok=1`、`readback=10`、`prev=0` |
| 2 | 写前/写后 `storehash` **不同** |
| 3 | 写同一格同样值：`ok=1` 且哈希回到写后值（幂等） |
| 4 | 越界（`y=320`、`x=-1`）或未装载区块：`ok=0`，哈希不变 |
| 5 | 非 `--store-set` 运行完全不变（既有门禁全绿） |

## 4. 不做

- 不写回 region 文件（持久化=P8b 后续步）
- 不发 EV_BLOCK（事件迁移=P8b 第 2/3 步）
- 不分配未装载区块（动态池=P9）