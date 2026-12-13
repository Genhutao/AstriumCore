# 实体池 v1（第 9 轮，A-4 整改）

> 状态：**冻结** · 2026-12-09 · 把 `health/damage/dead` 计算从 Java 搬入 C++（准则 §6.2 禁令项）

---

## 1. 现状（审计 A-4，连续 8 轮未动）

`McEntity.java:150-186` 在 Java 里做血量计算：

```java
setHealth(h) { this.health = max(0, h); if (<=0) dead = true; }
damage(a)    { if (a>0 && !dead) { health -= a; if (<=0) { health=0; dead=true; } } }
```

这是**玩法状态计算**，准则明令禁止留在 Java。

## 2. 目标：C++ 实体池 + 0 JNI 读

### 2.1 池布局（冻结）

```
池基址 + slot * 48
+0   u32 id          （0 = 空槽）
+4   u32 type        （0=PLAYER, 1=ZOMBIE）
+8   f64 x
+16  f64 y
+24  f64 z
+32  f64 health
+40  u32 dead        （0/1）
+44  u32 reserved    （0）
= 48 B/实体，容量 64 → 3,072 B
```

- 宿主在 `JVM_Create` 前把池基址写入环境变量 **`MCCHAJIAN_ENTITY_POOL`**（十进制）
- Java 用 `UnsafeAccess.getDouble(base + slot*48 + 32)` / `getInt(base + slot*48 + 40)` 直读，**0 JNI**

### 2.2 C API（冻结）

```c
void*    mc_entity_pool(void);                                  // 池基址（进程内稳定）
uint32_t mc_entity_pool_capacity(void);                         // 64
int      mc_entity_spawn(uint32_t type, double x, double y, double z, double health);  // 返回 slot，-1 = 满
void     mc_entity_despawn(int slot);
int      mc_entity_damage(int slot, double amount);              // 1 = 已死亡, 0 = 存活, -1 = 无效 slot
void     mc_entity_set_health(int slot, double health);
double   mc_entity_health(int slot);                             // Java 侧测试/校验用；热路径仍走池直读
```

三种写接口（spawn/damage/setHealth）都是 **1 次 JNI**，低频可接受。

## 3. Java 侧改造

- `McEntity`：字段改为 `int slot`（+ 池基址静态），`getHealth()/isDead()` 读池（0 JNI），`setHealth()/damage()` 走 JNI
- `EntityProbe`：E1/E2 改为 `mc_entity_spawn(...)` 取 slot
- **输出行逐字不变**（`[entity] spawned=2 e1=20 e2=20` … `[entity] final e1=20 e2=0 dead=1`）

## 4. 判据

| # | 判据 |
| --- | --- |
| 1 | `grep -n "this.health\|health -=" McEntity.java` 无命中（Java 不再持有血量） |
| 2 | `getHealth()/isDead()` 实现里只有 `UnsafeAccess` 直读，无 native 调用 |
| 3 | 实体六行输出逐字不变 |
| 4 | `[entity.json] {"spawned":2,"dispatched":4,"listeners":2,"cancelled":1,"dead":1}` 不变 |
| 5 | 两套运行（非挂载 / attach）既有行逐字不变 |
| 6 | 23 道门禁全绿 |

## 5. 不做

- 不做实体 AI/碰撞/寻路/持久化（仍只是最小状态池）
- 不改事件协议
