# P3b 交付记录 · 区块池装载 + 属性 stateId

> 日期：2026-12-09 · 门禁：**P3b 通过 8/8** · CI 扩为 **9 步（1m09s）**
>
> ⚠️ **基线修订（P3c 期间）**：本文记录的 `0xC32E7F27E4FB2325` / `chunks=16` 等值属于**旧世界快照**。
> Paper 探针跑完停服时 Paper 自行 `Saving worlds` 原地改写了 `_testserver/world/region`（区块 144→225、方块 14.16M→22.12M），
> 基线随之变为 `0x1194D730C7995FD2`。现所有验收统一以只读 fixture `fixtures/world-20261209/` 为准，见 `docs/P3c-交付记录.md` §3。
> 执行方式：2 实现智能体并行 + 1 验收智能体 + 集成复跑

---

## 1. 结论

| P3b 判据 | 结果 | 实测 |
| --- | --- | --- |
| 属性→stateId 全覆盖 | ✅ | `covered=29671 holes=0 dup=0` |
| 区间正确 | ✅ | `range_ok=1166/1166` |
| 默认组合命中 | ✅ | `default_ok=1166/1166` |
| 真实存档装载 | ✅ | `chunks=16 blocks=262144 fallbacks=0` |
| 世界哈希确定性 | ✅ | `fnv=0xC32E7F27E4FB2325`（两次一致） |
| 空 region 不崩 | ✅ | `chunks=0 blocks=262144` |
| 生成确定性 | ✅ | `diff=0`（C++ 与 Java 各一份） |
| 回归 | ✅ | G1 9/9、G3a 8/8、P3a 7/7 |

---

## 2. 属性表规模（生成物）

| 项 | 数值 |
| --- | --- |
| 方块 | 1,166 |
| 属性记录 | **1,984** |
| 值索引 | **6,433** |
| 去重属性名 / 值串 | 92 / 145 |
| `block_registry.gen.cpp` | 8,490 行（属性段为追加，原表体不变） |

`stateId = minStateId + Σ(按声明顺序的混合进制位权)`，`bool` 值序为 `["true","false"]`（由数据反推：`default_ok=1166/1166` 是唯一能全命中的序）。

---

## 3. 世界装载

```
region 目录 → anvil_visit_chunk(cx,cz) → 回调映射 → mc_reg_state_of → world.blocks
```

| 项 | 数值 |
| --- | --- |
| 区块池范围 | `(cx,cz) ∈ [0,4)×[0,4)` |
| 段映射 | `Y ∈ [-4,-1)` → 世界 `y=(Y+4)*16+ly` |
| 装载区块 | 16（9 个地形 + 7 个空区块） |
| 写入方块 | 262,144（整池，含 air） |
| 属性回退 | **0** |
| 世界哈希 | FNV-1a64 = `0xC32E7F27E4FB2325` |

**关键修复（智能体自己抓到的）**：区域文件名/位置表索引必须按 `region = cx>>5`、`local = cx&31` 计算；否则只有 `(0,0)` 能取到区块。这是"看似能跑、实则只对了第一个"的典型 bug。

---

## 4. 契约 v1.1 修订（两处，均由实测推翻）

| 契约 | 原文 | 实测 | 修订 |
| --- | --- | --- | --- |
| `chunk-pool-v1` §5#4 | 世界 y=0 整层 64×64 全基岩 | 该存档仅 3×3 地形区块 → 48×48 基岩，其余空区块为 air | 改为"地形覆盖区 y=0 整层基岩；无地形区块 air" |
| `registry-state-v1` §4#2 | `grass_block[snowy=true] → default+1` | 该方块 `defaultState` 恰为区间最大值 → +1 越界 | 改为 `snowy=false → defaultState`、`snowy=true → default−1` |

> 两条都属于"契约写得比数据更理想"。记录在案，避免下一个人按旧字面实现。

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `state-calc` | 属性表生成 + `regstate.cpp` | `tools/regigen`、`native/gen`、`regstate.cpp` | ✅ 29671 全覆盖，0 空洞 0 重复 |
| `world-loader` | 区块池 + `anvil_visit_chunk` + 哈希 | `worldload.cpp`、`anvil.cpp`（追加） | ✅ 16 区块 / 262144 方块 / 哈希稳定 |
| `p3b-verifier` | 8 条断言 | `scripts/verify-p3b.ps1`、`tools/verify` | ✅ 8/8 |

集成方：写两份契约、两个 CLI 分支、临时 stub 解死锁、校正契约、把 P3b 接入 CI 第 9 步。

---

## 6. 尚未覆盖

| 缺口 | 影响 | 下一步 |
| --- | --- | --- |
| **与 Paper 的差分对比** | 只有自证（基岩层/自检），无第二实现比对 | P3c：Bukkit 侧哈希插件 + 双跑比对 |
| 区块池固定 4×4 | 无法装载大世界 | P4：动态区块池 |
| 亮度 / 生物群系 / 高度图 | 未读取 | P4 |
| 方块实体（容器/告示牌） | 未读取 | P4 |

---

## 7. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe --state-selftest
.\build\native\msvc-x64-debug\mcchajian_host.exe --load-world "_testserver\world\region" --world-hash
powershell -File scripts/verify-p3b.ps1     # 8/8
powershell -File scripts/ci-local.ps1       # 9/9（1m09s）
```