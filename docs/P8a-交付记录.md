# P8a 交付记录 · store 镜像写入（读己之写）

> 日期：2026-12-09 · 门禁：**P8a 通过 8/8** · CI 扩为 **20 步（3m24s）**

---

## 1. 结论

```
[storeview] write coord=(5,-59,5) prev=0 state=10 ok=1 readback=10
```

| 判据 | 结果 |
| --- | --- |
| 写入生效 | ✅ `state=10, readback=10` |
| **非空心断言** | ✅ `prev=0 ≠ state=10`（原本是空气） |
| 读己之写（同 tick） | ✅ `getType()==DIRT` |
| **先校验后写** | ✅ `crosscheck` 行号 11 < `write` 行号 12 |
| 非挂载完全不变 | ✅ 输出逐字节一致（除 ASLR/ns） |
| 回归 | ✅ 六道门禁全绿 |

---

## 2. 一个"测试假通过"被抓住

实现方最初把写入坐标选在 `(5,-63,5)`。这格**本来就是 DIRT**，所以：

```
prev=10  state=10  readback=10  ok=1   ← 全绿，但什么都没证明
```

智能体自己发现了它，用临时探针才真正验证了写通路。我随后把坐标改到地表之上的空气格 `(5,-59,5)`，并把 `ok` 的判定**从"读回等于写入值"升级为"读回等于写入值 **且** 写入值不等于前值"**：

```java
final int ok = (block.getType() == Material.DIRT && readback == state && prev != state) ? 1 : 0;
```

验收脚本也把 `prev == state` 直接判 FAIL——**不看 `ok=` 的自我申报**。它还做了反向自测：构造 `prev==state`、`readback!=state`、`ok=0`、顺序颠倒、非挂载混入写行，全部能被判 FAIL。

> 这是本项目到目前为止最有价值的一次"自我否定"：**全绿的测试如果判据空心，比红灯更危险。**

---

## 3. 一处必要的 demo 收窄

`DemoPlugin.onPlace` 原来用"玩家所在格"作为命中条件，而玩家固定在 (3,5,5) → **任何坐标的放置事件都会被取消**，P8a 的 (5,-59,5) 根本走不到。

改为"以被放置方块自身坐标为准，玩家格仅作后备"。这是**语义收窄**，已记录；(3,5,5) 的取消语义不变。

---

## 4. 边界（刻意不做）

| 不做 | 原因 |
| --- | --- |
| 写回 C++ store | 镜像在独立内存，进程退出即丢；持久化属 P8b+ |
| 迁移 EV_BLOCK 坐标 | 会让 g3a/p5a/p5b/p6a–p6d 的坐标基线全部移位 |
| 退役 64³ 世界 | 同上，需要一次集中迁移 |
| 新分配区块 | 只写已装载区块内的格子 |

---

## 5. 智能体分工

| 智能体 | 任务 | 结果 |
| --- | --- | --- |
| `store-write` | StoreView.setState + McBlock 路由 + `prev` 诊断 | ✅ 自曝空心断言 |
| `p8a-verifier` | 8 条断言（含 `prev != state` 硬判据、顺序断言、反向自测） | ✅ 8/8（20.4s） |

集成方：改坐标到空气格、把 `ok` 升级为三条件、契约 v1.1、接 CI 第 20 步。

---

## 6. 现在的"两套世界"矛盾（P8b 必须解决）

| 操作 | 挂载时实际作用 |
| --- | --- |
| `McBlock.getType()` | store 镜像（真实存档） |
| `McBlock.setType()` | store 镜像（P8a 起） |
| `WorldView.setState` / EV_BLOCK / Break/Place 事件 | **仍是 64³ 假世界** |

所以 attach 运行时：**读和写在真实存档，事件却还在假世界坐标上**。这已经不是"再加功能"能绕过的，必须一次迁移。

P8b 计划：
1. store 增加 C++ 侧写 + 持久化（`mc_store_set` / 写回 region）
2. EV_BLOCK 坐标迁移到真实世界（`x | z<<6 | (y+64)<<12`，Java 解码掩码同步）
3. 退役 64³ 世界（降级为纯 C++ 自检工具）
4. **集中迁移** g3a/p5a/p5b/p6a–p6d 的坐标基线

---

## 7. 复现

```powershell
$H = ".\build\native\msvc-x64-debug\mcchajian_host.exe"
& $H --store-attach "fixtures\world-20261209\region" --store-area 4 5 --fast | Select-String 'storeview'
& $H 40 --fast | Select-String 'storeview'
powershell -File scripts/verify-p8a.ps1 -SkipBuild   # 8/8（20.4s）
powershell -File scripts/ci-local.ps1                # 20/20（3m24s）
```