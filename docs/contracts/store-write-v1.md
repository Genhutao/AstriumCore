# store 写入 v1（P8a）

> 状态：**冻结** · 2026-12-09 · 范围刻意收窄：**只做镜像侧写入**，不碰 C++ store 持久化、不迁移事件坐标

---

## 1. 为什么分两步

P7c 之后存在两套世界：

| 路径 | 数据源 |
| --- | --- |
| `McBlock.getType()`（挂载时） | store 镜像（真实存档） |
| `WorldView.setState()` / EV_BLOCK 事件 | 64³ world 块（假世界） |

一次性统一会让 g3a/p5a/p5b/p6a–p6d 的**坐标语义基线**全部移位。P8a 只把**读路径的写**补上（镜像内读己之写），P8b 再迁移事件坐标、退役 64³ 世界。

## 2. 增量

| 项 | 变化 |
| --- | --- |
| `StoreView.setState(int x,int y,int z,int state)` | 写镜像对应 u16；越界/未装载返回 false |
| `StoreView.getState` | 已存在（读镜像） |
| `McBlock.setType(Material[,boolean])` | **挂载时**先派发 `BlockPlaceEvent`（保持 P6b 语义），未取消则写 `StoreView`；未挂载时仍走 `WorldView`（既有行为不变） |
| 读己之写 | `McBlock.getType()` 挂载时读镜像 → 写入后立即可见 |

## 3. 输出（挂载并显式启用 `--probe`）

```
[storeview] write coord=(5,-59,5) prev=0 state=10 ok=1 readback=10
```

- `prev` 是**写入前**读到的 state（超平坦 y=-59 为 air=0）
- `state` 为 `Material.DIRT` 的 defaultState（经 `BlockRegistry`，不硬编码）
- **`ok=1` 必须同时满足三条件**：`getType()==DIRT`、`readback==state`、**`prev != state`**
  > v1.1 修订：原坐标 `(5,-63,5)` 本来就是 DIRT，`state==readback` 是**空心断言**。改为地表之上空格 `(5,-59,5)`，并强制 `prev != state`。
- 位置：`StoreView.init` 与 crosscheck 之后、WorldProbe 之前

## 4. 验收（P8a）

| # | 判据 |
| --- | --- |
| 1 | 挂载运行出现 `[storeview] write coord=(5,-59,5) prev=0 state=<n> ok=1 readback=<n>`，且 `prev != state` |
| 2 | 写入后 `McBlock.getType()` 立即返回新方块（同一 tick 内可见） |
| 3 | 写入坐标落在 fixture 的已装载区块内（(5,-63,5) 属于超平坦地形） |
| 4 | **crosscheck 不受影响**：写前后 crosscheck 都在**写之前**执行（顺序固定，契约写死） |
| 5 | 非挂载运行**完全不变**（所有既有行逐字一致） |
| 6 | 回归：g1/g3a/p5b/p6c/p6d/p7c 全绿（-NoRegress） |

## 5. 明确不做（P8b）

- 不写回 C++ store（镜像改动不落 store，进程退出即丢）
- 不迁移 EV_BLOCK 的坐标语义
- 不退役 64³ 世界
- 不支持新的区块（只写已装载区块内的格子）