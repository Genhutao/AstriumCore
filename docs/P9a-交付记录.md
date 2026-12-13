# P9a 交付记录 · 注册表反向映射 + 本轮铁律审计（FAIL → 修 1 项）

> 日期：2026-12-09 · P9a：`state → (名字, 属性)` 全量往返自洽
> **本轮起铁律生效**：每轮必须有独立审计智能体，审「语言归属 + 算法最优性」

---

## 1. P9a 结果

```
[regrev] total=29671 roundtrip_ok=29671 mismatches=0 withprops=29282
[regrev] sample state=0  -> air props=0
[regrev] sample state=10 -> dirt props=0
[regrev] sample state=8  -> grass_block props=1 snowy=true
[regrev] oob block=19 props=0 name=air
```

| 判据 | 结果 |
| --- | --- |
| 全量往返 | ✅ **29,671 / 29,671**，mismatches 0 |
| 含属性样本 | ✅ `grass_block props=1 snowy=true` |
| 越界语义 | ✅ `block=19 name=air`（不是字面 0） |
| 正向自检不回退 | ✅ `states_checked=29671 air=19` |

**为什么这是写回 `.mca` 的前置**：重建调色板需要 `state → (name, props)`。没有反向映射，我们只能写回"默认态"，方块属性会全丢。

### 一处契约歧义（同一类问题第二次出现）

契约写"越界返回 0（air）"，但注册表按**名字排序**：`kNames[0] = acacia_button`、air 在 **19**。

"返回 0"与"返回 air"在数值上不是一回事。本轮统一裁决为 **air 的块索引**，与 P3b 的 `mc_reg_block_of_state` 一致；契约升 v1.1，头注释同步。

---

## 2. 本轮铁律审计结果：**FAIL**

```
AUDIT RESULT: FAIL (A=4 B=4 C=19 algoA=4 ratio=14498:10422:12595)
```

| 维度 | 结果 |
| --- | --- |
| 代码占比 | C++ 38.6% ∖ Java 27.8% ∖ 其它 33.6%（C++ 中生成码 8,490 行占 58.6%） |
| **§6.3 门禁** | **红灯**：分母 C+++Java 时 Java = **41.8%**（>30% 阻断线） |
| 语言归属 | A=4（必须搬）B=4（书面豁免）C=19（合理） |
| 算法最优性 | **algoA=4**（存在可证明的更优算法） |

### 2.1 A 级语言违规（4 条）

| # | 位置 | 问题 |
| --- | --- | --- |
| A-1/A-2 | `BlockRegistry.java`（1,810 行） | 注册表查表在 Java 侧做了副本；C++ 已有 O(1) 展开表 |
| A-3 | `storeview.cpp` 镜像 3.0 MiB | 逐格 `mc_store_get` 摊平（1,572,864 次），可改段指针表零拷贝 |
| A-4 | `McEntity.java:160-184` | **战斗计算在 Java**（§6.2 绝对禁令） |

### 2.2 algoA 级（4 条，含量化）

| # | 热路径 | 现状 | 更优方案 | 预期收益 |
| --- | --- | --- | --- | --- |
| 8 | 世界装载 | 逐格 `mc_reg_state_of` + canonical 字符串（每格 6–10 次堆分配） | 按 palette 项**记忆化** | 0.40 s → 0.10–0.12 s（**3–4×**） |
| 4 | 镜像摊平 | 逐格 `mc_store_get`（10.18 ns × 1.57M ≈ 16 ms） | 按段 `memcpy` | ≈0.3–0.5 ms（**~40×**） |
| 2 | 写路径 | 每次写 1 次 JNI（≈30 ns），且**返回值被丢弃** | 复用 0-JNI 环 + 检查返回值 | 正确性 + 10 万写/tick 省 3 ms |
| 7 | 事件派发 | 每事件 `toArray`+`Arrays.sort`+每监听器克隆参数类型 | 注册期排序 + 缓存 `MethodHandle` | **3–10×**，0 分配/事件 |

### 2.3 本轮已修（A-级唯一正确性缺陷）

**A-级 algo #2 的"静默丢写"**：`McBlock.setType` 忽略 `storeSet` 返回值；覆盖层满（1024）时 C++ 没接住，而 Java 仍写镜像 → **镜像与 store 永久分叉**。

修法：

```java
final int queued = NativeBridge.storeSet(x, y, z, state);
if (queued == 0) { StoreView.noteDrop(); return; }   // 不再只写镜像
StoreView.setState(x, y, z, state);
```

并新增 `StoreView.drops()` 计数。两套运行验证：非挂载与 attach 的全部既有行不变。

### 2.4 书面豁免（B 级 4 条）

| 项 | 豁免理由 |
| --- | --- |
| `BukkitBridge.state→Material` 记忆化 | 纯函数、只服务 API 展示；真正热路径在 C++ |
| `WorldView.probeCommit/probeResetInitial` | 探针专用，唯一调用方 `WorldProbe` |
| `Bootstrap.runStoreCrosscheck` | **刻意的双实现互证**（新视图 vs 已验证旧视图），不是冗余 |
| 两份事件派发状态机（自定义总线 + Bukkit 总线） | 过渡期双路径；P10 合并 |

---

## 3. 审计给出的后续优先级（P9b/P10 草案）

| 序 | 事项 | 收益 | 风险 |
| --- | --- | --- | --- |
| 1 | 世界装载按 palette 记忆化 | 3–4× | 低（输出逐字节不变） |
| 2 | 镜像摊平改按段 memcpy | ~40× | 低 |
| 3 | 事件派发注册期排序 + MethodHandle 缓存 | 3–10× | 中 |
| 4 | 写路径改 0-JNI 环 | 省 3 ms/10万写 | 中 |
| 5 | 删 Java 注册表副本（A-1/A-2） | Java 行数 −1,810 | 中（需 C++ 侧补齐 API 展示路径） |
| 6 | 战斗计算搬 C++（A-4） | 合规 | 高（涉及事件语义） |
| 7 | 镜像改段指针表（A-3） | 省 768 MiB（4096 区块） | 高 |

---

## 4. 门禁现状

- 23 道门禁全绿（本轮修复后复跑）
- 新增铁律：**审计 FAIL 不阻塞交付记录，但阻塞"本轮完成"的认定** —— 本轮 A=4、algoA=4，故记为 **P9a 功能完成 / 合规未完成**，上述 7 项进入下一轮任务池

---

## 5. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe --reg-reverse
.\build\native\msvc-x64-debug\mcchajian_host.exe --reg-selftest
powershell -File scripts/ci-local.ps1     # 23/23
type docs/audits/2026-12-09-cpp-priority.md | Select-Object -Last 1
```