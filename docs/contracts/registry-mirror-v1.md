# 注册表镜像 v1（第 4 轮，A-1/A-2 整改）

> 状态：**冻结** · 2026-12-09 · 目标：删掉 Java 侧 1,810 行注册表副本，改为**一张只读 u16 表 + 0 JNI 直读**

---

## 1. 现状（审计 A-1/A-2）

`BlockRegistry.java` 持有 8 张表（名字、state 区间、属性、二分等）与 Java 侧二分反解 —— 这是**第二套世界数据**，与 C++ 注册表有漂移风险，且占了 Java 行数的大头。

## 2. 目标形态

```
C++ 启动时构造：stateTable[29671] : u16   （state → blockIndex，O(1)）
                    ↓ 地址经环境变量交给 JVM（与 store 镜像同一手法）
Java: Unsafe.getShort(tableBase + state*2) → blockIndex
      blockIndex → Material（一次性建 Material[] 数组，L2 壳，允许）
```

- **读路径 0 JNI**
- Java 侧不再有：名字表、区间表、属性表、二分、HashMap
- `Material` 枚举本身仍由生成器产出（L2 API 壳），但 `blockIndex → Material` 只建**一次**数组

## 3. C 接口（`native/include/mcchajian/registry/state.h` 追加，冻结）

```c
// 返回 state→blockIndex 表指针（29671 项 × u16），进程内稳定；未初始化返回 nullptr
const uint16_t* mc_reg_state_table(void);
uint32_t        mc_reg_state_table_len(void);
```

## 4. 交付与判据

| # | 判据 |
| --- | --- |
| 1 | C++ `--reg-table` 打印 `len=29671` + 表内容 FNV（供 Java 侧对照），非空 |
| 2 | Java `BlockRegistry` 行数从 ~1,810 降到 **≤ 400** |
| 3 | `McBlock.getType()` 结果与改前**逐字节一致**（两套运行输出 diff 为空） |
| 4 | Java 侧不再出现二分查找/邻接表（`grep` 可证） |
| 5 | 全部 23 道门禁绿；`[bukkit.json]`/`[entity.json]`/`[events2]` 逐字不变 |
| 6 | 读性能不回退：`[hold] getType ns_per_op` ≤ 50（当前 3.5–6.1） |

## 5. 不做

- 不改 `Material` 枚举生成
- 不动 `mc_reg_find_block` 等 C++ 正向 API
- 不动非挂载路径
---

## 6. v1.1 修订（2026-12-09）

### 6.1 新增发布表：default state

```c
const uint16_t* mc_reg_default_state_table(void);   // 1166 项：blockIndex → default state
uint32_t        mc_reg_default_state_table_len(void);
```

- 宿主在 `JVM_Create` **之前**把地址写入环境变量 `MCCHAJIAN_DEFAULT_STATE`（十进制）
- **`min_state ≠ default_state`**：1166 个方块中 **626 个**两者不同（如 `grass_block` min=8、default=9）。
  v1.0 时期 Java 侧曾用 `minState` 冒充 `defaultState`，是全量错值，已在第 5 轮修正。
- Java 侧 `defaultState(i)` 必须直读该表；表缺失时**抛清晰异常**，不得回退为 `minState`。

### 6.2 发布头

两张表（`state→blockIndex`、`blockIndex→default`）均由宿主以"基址 + 长度"形式发布；
Java 侧必须校验 `len` 与编译期常量一致，不一致即视为 ABI 不匹配并拒绝启动。

### 6.3 允许的 L2 派生结构（上限 16 KiB）

Java 侧**允许**由 C++ 表 + `Material` 枚举派生的紧凑结构，但必须满足：

| 约束 | 说明 |
| --- | --- |
| 总量 ≤ 16 KiB | 当前的 `MATERIALS`(4,664 B) + `ORD_TO_BLOCK`(2,332 B) ≈ **7 KiB** |
| 不得是"第二套世界数据" | 只能由 C++ 表派生，不得内嵌名字/区间/属性表 |
| 禁止 `HashMap` 承载名字索引 | 名字→方块用 `Material.valueOf` + `ORD_TO_BLOCK[]`（O(1)、无常驻表） |
| **禁止 state→Material 常驻缓存** | 见下，实测直读更快 |

#### 为什么禁止 state→Material 缓存（第 7 轮实测结论）

| 形态 | 常驻 | `materialOfState` |
| --- | --- | --- |
| `Material[]`（第 5 轮） | 118 KiB | 1.27 ns |
| 无缓存（第 7 轮定稿） | **0 B** | **0.609 ns** ← 最快 |
| `short[]` 惰性缓存（第 7 轮中间版） | 59 KiB | 0.718–0.959 ns |

惰性缓存反而更慢：多一个 `!= 0` 分支，且第三个数组与热数据争 cache line。**"缓存一定更快"是错的**——
必须实测，不能推断。

> 第 5–7 轮教训：这一层曾连续越界——A-5（用 min 冒充 default）、A-6（名字 `HashMap` 140 KiB）、
> B-1 删缓存后误判"读路径回退"、B-5（基准探针遗留 118 KiB `REF_CACHE` + 启动 +82 ms）。
> 定稿形态 = **不缓存 + 类加载期 fail-fast 校验**，热路径两条依赖 load、单分支、0 分配。
