# 方块注册表 v1（P3）

> 状态：**冻结** · 2026-12-09 · 数据源：`reference/mcdata/blocks.json`（1.21.11）
> 产物：**生成代码**（C++ 表 + Java 表），不是运行期解析 JSON。

---

## 1. 规模

| 项 | 值 |
| --- | --- |
| 方块数 | **1,166** |
| 状态数（stateId 0..N-1） | **29,671** |
| 每个方块的状态区间 | `[minStateId, maxStateId]` 连续 |

## 2. C++ 侧（`native/gen/block_registry.gen.cpp`）

导出 C 接口（新头 `native/include/mcchajian/registry/api.h`，**不修改** `bridge/abi.h`、`bridge/natives.h`）：

```c
uint32_t    mc_reg_block_count(void);                 // 1166
uint32_t    mc_reg_state_count(void);                 // 29671
const char* mc_reg_block_name(uint32_t block_index);  // 越界 -> ""
int32_t     mc_reg_find_block(const char* name);      // -1 = 未找到（二分查找，表已按名字排序）
uint32_t    mc_reg_block_min_state(uint32_t block_index);
uint32_t    mc_reg_block_max_state(uint32_t block_index);
uint32_t    mc_reg_block_default_state(uint32_t block_index);
uint32_t    mc_reg_block_of_state(uint32_t state_id); // 越界 -> air 的块索引（名字序下为 19）
uint32_t    mc_reg_flags(uint32_t block_index);       // bit0 transparent, bit1 solid(diggable 取反不适用), bit2 diggable
uint32_t    mc_reg_light_emit(uint32_t block_index);
uint32_t    mc_reg_filter_light(uint32_t block_index);
```

内存布局（只读、编译期常量）：

| 表 | 大小 |
| --- | --- |
| `names[]`（const char*） | 1166 × 8 B |
| `ranges[]`（min/max/default，u32×3） | 1166 × 12 B |
| `attrs[]`（flags/emit/filter/hardness 位） | 1166 × 12 B |
| `state_to_block[]`（u16） | 29,671 × 2 B ≈ 58 KB |
| 字符串池 | ≈ 20 KB |

`state_to_block` 由生成器按区间展开，**运行期不做区间查找**。

## 3. Java 侧（`java/rt/gen/com/mcchajian/rt/BlockRegistry.java`）

```java
public final class BlockRegistry {
    public static final int BLOCK_COUNT = 1166;
    public static final int STATE_COUNT = 29671;
    public static int    blockOfState(int state);     // 二分 ranges（11 步）
    public static String nameOfState(int state);
    public static String blockName(int blockIndex);
    public static int    findBlock(String name);      // HashMap，-1 未找到
    public static int    defaultState(int blockIndex);
    public static int    minState(int blockIndex);
    public static int    maxState(int blockIndex);
    public static boolean isTransparent(int blockIndex);
}
```

- **不新增 JNI**：Java 表是独立生成的镜像（同一数据源、同一排序），避免 29k 元素跨边界传输。
- 热路径（每 tick 数万次）仍然走 C++；Java 侧只服务 API 展示与事件参数。

## 4. 生成器

`tools/regigen/gen_registry.py`（**构建期工具，不进入产品运行时**）：

- 输入：`reference/mcdata/blocks.json`、`--out-cpp`、`--out-java`
- 确定性：按方块名排序后输出；两次运行字节一致
- 输出头注释带数据源与哈希

> 说明：这里用 Python 只是构建期脚本，产品运行时栈仍然只有 C++ 与 Java。

## 5. 验收（P3a-1）

| # | 判据 |
| --- | --- |
| 1 | 生成器两次运行，C++ 与 Java 产物逐字节一致 |
| 2 | `mc_reg_state_count()==29671`、`mc_reg_block_count()==1166` |
| 3 | 全量遍历 29,671 个 state：`block_of_state` 落入对应区间，且 `min<=default<=max`；越界输入返回的块名必须为 `air`（v1.1 修订：不再要求字面返回 0，因为名字排序后 air 索引为 19） |
| 4 | `find_block("stone")>=0`、`find_block("no_such_block")==-1` |
| 5 | 交叉校验：C++ 与 Java 对 200 个随机 state 的 `blockOfState/name` 结果一致 |
| 6 | 编译零 error（C++ /W4；Java javac） |