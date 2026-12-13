# P4a 交付记录 · 动态区块池 + 世界附加数据

> 日期：2026-12-09 · 门禁：**P4a 通过 9/9** · CI 扩为 **11 步（2m05s）**
> 执行方式：2 实现智能体并行 + 1 验收智能体 + 集成复跑

---

## 1. 结论

| P4a 判据 | 结果 | 实测 |
| --- | --- | --- |
| 稀疏区块池装载 | ✅ | `chunks=16 sections=16 bytes=131072 unresolved=0` |
| **与 64³ 世界逐块一致** | ✅ | `diff=0 total=262144` |
| 哈希确定性 | ✅ | `0x054AFADE1715A722`（两次一致） |
| 扩容正确 | ✅ | `area8 → chunks=64 sections=36 bytes=294912`（=36×8192） |
| 查询开销 | ✅ | **8.5–9.1 ns/op**（门禁 ≤10） |
| 生物群系 | ✅ | `biomes=16`，4×4 区域单群系（id=1） |
| 高度图 | ✅ | `height(0,0)=-60` |
| 光照 | ✅ | `sky(0,0,0)=15`、`block(0,0,0)=0`，`lights=32` 段 |
| 回归 | ✅ | g1/g3a/p3a/p3b/p3c 全绿 |

---

## 2. 区块池设计（与 64³ 世界并存，不回退既有门禁）

| 项 | 取值 |
| --- | --- |
| 结构 | 范围线性表 grid + 每区块 24 段指针（段 8 KB = 4096×u16） |
| 状态宽度 | **u16**（stateId < 29,671，安全） |
| 空段 | 不分配（全 air 段 `nullptr`）——这是"最优占用"的直接体现 |
| 缓存 | `last_chunk` 命中 O(1) |
| 上限 | 4096 区块；超界返回错误而非崩溃 |
| 实测占用 | area4：16 段 = **131 KB**；area8：36 段 = **294 KB**（非空段才分配） |

**为什么不替换 64³ 世界**：换掉会让 G3a/P3b/P3c 三条门禁同时失效。并存 → 新能力上线、旧证明保留，且有 `crosscheck` 把两者**逐块钉死**（262,144 格 0 差异）。这是"可回退"的直接落地。

`ns/op 8.5–9.1` 对 64³ 的 3–4 ns 是退步，但换来"任意坐标、稀疏、可扩展"——这是 P4 必须付的代价。后续可加"当前区块指针 + 段内偏移"进一步压到 5 ns 级。

---

## 3. 附加数据

| 数据 | 解析 | 实测 |
| --- | --- | --- |
| 生物群系 | `sections[i].biomes`（调色板 + long[]，4×4×4 单元） | 16 区块全有；区域单群系 |
| 高度图 | `Heightmaps.WORLD_SURFACE`（9 位 × 256 列） | 无植被列 -60 |
| 天空光 | `sections[i].SkyLight`（byte[2048]，4 位） | 地下 0、地表以上 15 |
| 方块光 | `sections[i].BlockLight` | 地表 0 |

`attrs.cpp` 自带轻量 NBT 遍历，**未改 anvil.cpp**，与 store 通过 `mc_store_has_chunk` 解耦。

---

## 4. 契约 v1.1 修订（两处，均由实测/算术暴露）

| 契约 | 原文 | 实际 | 修订 |
| --- | --- | --- | --- |
| chunk-store §5#2 | "4×4×64 = 65,536 格" | 4×4 区块 = 64×64 列 ×64 高 = **262,144** | 口径改为全量 262,144 |
| world-attrs §4#2 | "任意列 height == -60" | chunk(3,3) 有橡树，`WORLD_SURFACE` 取最高**非空气**方块 → 81 列更高 | 改为"无植被列 -60，含树列更高" |

第一处是**我写错的算术**，由实现方在开工前指出——这类错误如果留到验收，会被"通过"掩盖（因为断言写的是 65536，实现也会照着实现）。

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `chunk-store` | 稀疏池 + 交叉校验 + 基准 | `store.cpp`、`anvil.cpp`（仅追加） | ✅ 262,144 格 0 差异，9 ns/op |
| `world-attrs` | 生物群系/高度/光照 | `attrs.cpp` | ✅ 16/16/32，单群系 |
| `p4a-verifier` | 9 条断言 | `scripts/verify-p4a.ps1`、`tools/verify` | ✅ 9/9 |

---

## 6. 尚未覆盖

| 缺口 | 影响 | 下一步 |
| --- | --- | --- |
| 事件桥接真实世界 | tick 事件仍为空壳 | P4b：事件产出 + 参数编码 |
| 方块实体（容器/告示牌） | 未读取 | P4c |
| 区块池 → Java 视图 | `WorldView` 仍读 64³ | P4b/P5 |
| 区块卸载/动态加载 | 只装载不淘汰 | P5 |

---

## 7. 复现

```powershell
$H = ".\build\native\msvc-x64-debug\mcchajian_host.exe"
& $H --store-load "fixtures\world-20261209\region" --store-area 4 --store-crosscheck
& $H --store-load "fixtures\world-20261209\region" --store-area 4 --attrs
powershell -File scripts/verify-p4a.ps1     # 9/9
powershell -File scripts/ci-local.ps1       # 11/11（2m05s）
```