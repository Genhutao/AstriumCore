# P3c 交付记录 · 与 Paper 的差分哈希（G3 收口）

> 日期：2026-12-09 · 门禁：**P3c 通过 7/7** · CI 扩为 **10 步（1m31s）**
> 执行方式：2 实现智能体并行 + 1 验收智能体 + 集成复跑

---

## 1. 结论：外部实现证明成立

```
C++ mc_world_string_hash   → 0x993B81BCC9028257
Bukkit BlockData.getAsString() 同算法 → 0x993B81BCC9028257
```

**两侧完全相等**。这不是自证——是"我们的世界解码"与"插件通过 Bukkit API 看到的世界"在 262,144 个方块上逐块聚合后的一致。

| 判据 | 结果 |
| --- | --- |
| C++ strhash 确定性 | ✅ 两次一致 |
| Paper 侧确定性 | ✅ 两次起服一致 |
| 两侧相等 | ✅ `0x993B81BCC9028257` |
| 样例字符串 | ✅ `bedrock / dirt / grass_block[snowy=false] / dirt_path / air` |
| 只读探针 | ✅ 仅 `getBlockAt`，范围 4×4×64 |
| 回归 | ✅ g1/g3a/p3a/p3b 全绿 |

---

## 2. 算法与实现

| 侧 | 实现 | 关键点 |
| --- | --- | --- |
| C++ | `mc_world_string_hash` | 装载时把每格 canonical 字符串 **intern 成 id**（64³×u32 旁表），装载后按 `index = x\|(z<<6)\|(y<<12)` **严格升序**二次遍历；FNV-1a64，每方块后追加 `0x00` |
| Paper | `WorldHashProbe` 插件 | 三层循环 `wy→wz→wx` 与 index 升序等价；`getAsString()` 逐字节 + `0x00` |

**为什么必须二次遍历**：`anvil_visit_chunk` 的回调顺序由 NBT 内 section 顺序与区块循环决定，**不保证** index 升序。哈希对顺序敏感，任何"看起来只是遍历"的假设都会让两侧对不上。

**字符串池规模**：262,144 格去重后只有 **27 个 canonical 字符串**（含 air）——世界是超平坦，这反而说明去重池设计有效。

---

## 3. 一个必须记下来的环境事故：共享世界被改写

Paper 探针跑完停服时，Paper 自己执行了 `Saving worlds` —— **原地重写了 `_testserver/world/region`**，导致：

| 项 | 旧基线（P3b 记录） | 事故后 |
| --- | --- | --- |
| 区块数 | 144 | 225 |
| 段数 | 3,456 | 5,400 |
| 方块 | 14,155,776 | 22,118,400 |
| state 哈希 | `0xC32E7F27E4FB2325` | `0x1194D730C7995FD2` |

**处置**：
1. 把事故后的 region 快照为 **只读 fixture** `fixtures/world-20261209/`（含 `baseline.txt`、`README.md`），后续所有验收指向它；
2. P3b 文档中的 `0xC32E…` 标注为"旧快照基线"；
3. P3c 门禁同时校验 fixture **未被改写**（比对 `region/*.mca` 文件名+大小清单）。

> 教训：**验收数据必须不可变**。任何"跑一下就改数据"的测试环境，都会在某次运行后让历史基线静默失效。

---

## 4. 新基线（fixture 上）

| 指标 | 值 |
| --- | --- |
| `chunks` / `blocks` / `fallbacks` | 16 / 262,144 / 0 |
| `--world-hash`（stateId FNV） | `0x1194D730C7995FD2` |
| `--world-strhash`（字符串 FNV） | `0x993B81BCC9028257` |
| Paper `[whash]` | `0x993B81BCC9028257` |

---

## 5. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `strhash-cpp` | C++ 字符串哈希 + 去重池 | `worldload.cpp` | ✅ 27 字符串池、哈希稳定 |
| `paper-probe` | Bukkit 探针插件 + 实跑 | `plugins/WorldHashProbe`、`_testserver/plugins` | ✅ 两次一致、自动停服 |
| `p3c-verifier` | 差分门禁 7 条 | `scripts/verify-p3c.ps1`、`tools/verify` | ✅ 7/7 |

## 6. 交付物

| 文件 | 说明 |
| --- | --- |
| `docs/contracts/blockstring-v1.md` | canonical 字符串 + 哈希算法契约 |
| `plugins/WorldHashProbe/` | Bukkit 侧探针（Maven 工程 + RESULT.md） |
| `fixtures/world-20261209/` | 只读世界快照 + 基线清单（region 已 gitignore） |
| `scripts/verify-p3c.ps1` | 差分门禁（含 fixture 未被改写校验、可选 `-RunPaper`） |

---

## 7. G3 状态

| G3 组成 | 状态 |
| --- | --- |
| 真实存档加载 | ✅ P3a/P3b |
| A/B 原语 + tick 提交 | ✅ G3a |
| **与 Paper 差分比对** | ✅ **P3c** |

**G3 收口完成。** 下一步进入 P4：动态区块池、亮度/生物群系/高度图、方块实体，以及把事件桥接上真正的世界。

---

## 8. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe --load-world "fixtures\world-20261209\region" --world-hash --world-strhash
powershell -File scripts/verify-p3c.ps1     # 7/7（含差分核心断言）
powershell -File scripts/ci-local.ps1       # 10/10（1m31s）
```