# P6d 交付记录 · 句柄统一（McWorld + McPlayer）

> 日期：2026-12-09 · 门禁：**P6d 通过 7/7** · CI 扩为 **18 步（2m55s）**

---

## 1. 结论

```
[world] handle=McWorld name=world min=-64 max=320
[player] handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)
```

| 判据 | 结果 |
| --- | --- |
| `McWorld` 真实类 | ✅ `World` 接口 **419 个方法全覆盖**（306 自身 + 继承） |
| `McPlayer extends McEntity implements Player` | ✅ 576 个方法安全默认 |
| `Location.getWorld()` 非 null | ✅ 与注入的 `McWorld` **同一实例** |
| 事件计数不变 | ✅ `[bukkit.json]` 5/10/3/0、`[entity.json]` 2/4/2/1/1 |
| 既有行逐字不变 | ✅ 相对基线**只有 2 行新增**（`14a15`、`15a17`） |
| 回归 | ✅ 七道门禁全绿（3 秒级） |

---

## 2. 三个"安全默认"原则

| 类 | 方法数 | 策略 |
| --- | --- | --- |
| `McWorld` | 419 | 全部实现；核心 7 个真实（name/uid/spawn/minHeight/maxHeight/seaLevel/getBlockAt），其余 null/0/false/空集合 |
| `McPlayer` | 576 | 核心 4 个真实（name/isOnline/world/location），其余安全默认 |
| `McEntity` | 369（154 抽象 + 215 default） | 核心 12 个真实，其余安全默认 |

**共同铁律：一处都不抛异常**。抛异常等于把"未实现"变成插件崩溃，而安全默认只是"功能不可用"。

---

## 3. 一个必须改的签名冲突

`McEntity.damage(double)` 原本返回 `double`，但 `Player#damage(double)` 返回 `void` → `McPlayer` 无法同时满足两者。

处理：把 `McEntity.damage` 改为 `void`（唯一调用方 DemoPlugin 不使用返回值）。这是继承体系逼出来的约束——**在真实 Bukkit 里，`Entity.damage(double)` 也是 void**。

---

## 4. 智能体分工

| 智能体 | 任务 | 写域 | 结果 |
| --- | --- | --- | --- |
| `world-handle` | `McWorld`（419 方法） | 单文件 | ✅ 100% 覆盖 |
| `handle-wire` | `McPlayer` + 删除代理 + 接线 | `com/mcchajian/rt`、`java/demo` | ✅ 2 行新增、0 行改动 |
| `p6d-verifier` | 7 条断言（含句柄一致性） | `scripts/verify-p6d.ps1` | ✅ 7/7（3.1s） |

`handle-wire` 用 `diff` 证明改动是**纯新增**：

```
14a15 > [world] handle=McWorld name=world min=-64 max=320
15a17 > [player] handle=McPlayer name=McPlayer world=world loc=(3.5,5.0,5.5)
```

并做了**带外独立探针**证明 `Location.getWorld()` 与注入实例是同一个对象（`==` 为 true），而不是"打印出来的字符串恰好对"。

---

## 5. 尚未覆盖

| 缺口 | 影响 | 下一步 |
| --- | --- | --- |
| `McWorld` 未接 `chunk-store` | 世界仍是 64³ 测试世界，真实存档数据未进 Java 视图 | P7c |
| 实体不在 C++ 世界内 | 无 AI/碰撞/寻路/持久化 | P7/P8 |
| `Player` 背包/经验/模式仍默认 | 经济/背包类插件受限 | P7 |
| 事件类型 5 种 | 覆盖面窄 | 持续 |

---

## 6. 复现

```powershell
.\build\native\msvc-x64-debug\mcchajian_host.exe 40 --fast | Select-String 'handle'
powershell -File scripts/verify-p6d.ps1 -NoRegress   # 7/7（3.1s）
powershell -File scripts/ci-local.ps1                # 18/18（2m55s）
```