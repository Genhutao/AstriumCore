# P7c 交付记录 · store 视图接真实存档

> 日期：2026-12-09 · 门禁：**P7c 通过 8/8** · CI 扩为 **19 步（3m07s）**

---

## 1. 结论：插件第一次看见**真实存档**

```
[store-attach] chunks=16 bytes=3145728 base=0x...
[store-attach] world chunks=16 blocks=262144
[storeview] attached=1 chunks=16 bytes=3145728
[storeview] sample (0,-64,0)=BEDROCK (5,-63,0)=DIRT (0,63,0)=AIR
[storeview] crosscheck diffs=0
[world] scan skipped (store attached)
[hold] store-gettype ns_per_op=4.4–5.6
```

| 判据 | 结果 |
| --- | --- |
| 镜像规模自洽 | ✅ `bytes = 16×24×4096×2 = 3,145,728` |
| magic/abi 校验 | ✅ |
| 采样正确 | ✅ BEDROCK / DIRT / AIR（超平坦 fixture） |
| **交叉校验** | ✅ **262,144 格 diffs=0** |
| 读性能 | ✅ **4.4–5.6 ns/op**，0 JNI |
| 不挂载回退 | ✅ `[storeview] attached=0`，`[world] scan diffs=0`，既有行不变 |
| 回归 | ✅ 五道门禁全绿 |

---

## 2. 为什么"交叉校验"是这一步的核心

新视图（store 镜像）如果自己和自己比，永远对。所以判据要求：**在 262,144 格上与已验证过的旧视图（64³ `WorldView`）逐块比对**。

前提是我补上了 `--store-attach` 分支的 `mc_world_load(...)` —— 否则 64³ 世界仍是算术模式，比对必然是几十万差异。这不是"顺手补一行"，而是**让验收有意义的前提**。

顺序也有坑：`WorldProbe` 末尾的 `probeResetInitial()` 会把世界重置回算术模式，所以 crosscheck 必须排在它之前；挂载模式下算术探针直接跳过（打印 `scan skipped`），否则会打印 `diffs=262143` 的误导行。

---

## 3. 内存与性能

| 项 | 数值 |
| --- | --- |
| 镜像大小 | 16 区块 × 24 段 × 4096 × 2B = **3.0 MiB** |
| 上限 | 4096 区块 ≈ **768 MiB**（与 store 上限一致，超出报错不崩） |
| 读路径 | `Unsafe.getShort` + 段内位运算，**0 JNI** |
| 一次读 | 4.4–5.6 ns（含 state→Material 映射与缓存） |

---

## 4. 集成期我修的三处

| # | 问题 | 处置 |
| --- | --- | --- |
| 1 | 头字段 `bytes` 写成整块占用（3,145,984），与 `stats.bytes`（3,145,728）不一致 | 统一为 **payload**，Java 按此校验 |
| 2 | `--store-attach` 未装载 64³ 世界 → crosscheck 无意义 | 补 `mc_world_load`，并打印 `[store-attach] world ...` |
| 3 | 挂载模式下算术探针仍运行，打印 `diffs=262143` | 挂载时跳过，打印 `scan skipped (store attached)` |

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `storeview-native` | 镜像摊平（3MB 内存） | `storeview.cpp` | ✅ bytes/chunks 自洽 |
| `storeview-java` | StoreView + McBlock 路由 + crosscheck | `com/mcchajian/rt` | ✅ diffs=0，5 ns |
| `p7c-verifier` | 8 条断言（含"挂载时不出现算术探针"负断言） | `scripts/verify-p7c.ps1` | ✅ 8/8（14.8s） |

---

## 6. 现在的真实能力边界

| 能做 | 不能做 |
| --- | --- |
| 读真实存档方块（16 区块 / 262,144 格） | 写回存档（只读镜像） |
| 4–6 ns 读一个方块 | 动态加载/卸载区块（固定 4×4） |
| 生物群系/高度/光照（P4a，C++ 侧） | 光照/群系尚未进 Java 视图 |
| 事件（Break/Place/Join/Damage/Death）可取消并影响世界 | 事件尚未与真实存档空间对齐（仍作用于 64³ 假世界坐标） |

**最后一列是下一步的关键矛盾**：事件作用的坐标属于 64³ 测试世界，而 `McBlock.getType()` 现在读的是真实存档。**两套世界并存**，语义会拧。

---

## 7. 下一步（P7d 建议）

**统一世界**：让 `McBlock` 的坐标同时服务读（store）与写（store 的 overlay），并把事件坐标对齐到真实存档空间——即"退役 64³ 测试世界"。

这是把 P4a/P6x/P7c 三条线真正合流的一步，也是第一次会让**既有门禁的坐标语义**变化（需要一次有计划的基线迁移，而不是又改两行正则）。

---

## 8. 复现

```powershell
$H = ".\build\native\msvc-x64-debug\mcchajian_host.exe"
& $H --store-attach "fixtures\world-20261209\region" --store-area 4 5 --fast
& $H 40 --fast
powershell -File scripts/verify-p7c.ps1 -SkipBuild   # 8/8（14.8s）
powershell -File scripts/ci-local.ps1                # 19/19（3m07s）
```