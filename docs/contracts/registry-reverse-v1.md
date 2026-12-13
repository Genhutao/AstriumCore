# 注册表反向映射 v1（P9a）

> 状态：**冻结** · 2026-12-09 · 目的：为写回 `.mca` 铺路——重建调色板需要 `stateId → (方块名, 属性集)`
> 现状：只有正向 `mc_reg_state_of(name, props) → stateId`；反向缺失

---

## 1. 接口（`native/include/mcchajian/registry/state.h` 追加，冻结）

```c
// 由 stateId 反解方块索引；越界返回 **air 的块索引**（名字序下为 19，与 mc_reg_block_of_state 一致）
uint32_t mc_reg_block_of_state_exact(uint32_t state_id);

// 反解属性值：写入 vals_out（最多 max 个属性名/值对），返回属性个数
// 属性名/值均为注册表字符串池中的稳定指针（不得释放、不得修改）
uint32_t mc_reg_state_props(uint32_t state_id,
                            const char** keys_out,
                            const char** vals_out,
                            uint32_t max);
```

- 混合进制反解：`idx = state_id - minStateId`，按 `states` 声明顺序**逆序**取余/整除
- 属性个数超过 `max` → 只写前 `max` 个并返回真实个数（调用方可先查 `mc_reg_prop_count`）
- 字符串指针来自生成的字符串池，**只读**

## 2. 往返判据（强证据）

对全部 **29,671** 个 state：

```
state → (blockIndex, props[]) → mc_reg_state_of(blockIndex, props) → 必须是同一个 state
```

任何一处混合进制顺序错位，往返立刻失败。这是本步的核心验收。

## 3. 宿主 CLI

```
mcchajian_host.exe --reg-reverse
[regrev] total=29671 roundtrip_ok=29671 mismatches=0
[regrev] sample state=0 -> air props=0
[regrev] sample state=10 -> dirt props=0
[regrev] sample state=<某带属性状态> -> <name> props=<n> k=v ...
```

- `roundtrip_ok` 必须等于 `total`
- sample 至少 3 条，其中**必须含一条带属性的方块**（否则属性反解未被真正覆盖）

## 4. 验收（P9a）

| # | 判据 |
| --- | --- |
| 1 | `total=29671`、`roundtrip_ok=29671`、`mismatches=0` |
| 2 | sample 中至少一条 `props>0`，且其 `k=v` 能再正向算出同一 state |
| 3 | 越界 state（如 99999）→ **block = air 的块索引（19）**、`name=air`、props 0、不崩 |
| 4 | `/W4` 零 error；既有门禁不回退 |

## 5. 不做

- 不做 `.mca` 写入（P9b）
- 不改生成器与现有正向 API
- 不改 Java 侧
---

## 6. 修订记录

- **v1.1（2026-12-09）**：越界返回值由"字面 0"改为"air 的块索引（19）"。原因：注册表按名字排序，`kNames[0]="acacia_button"`、air 在 19；
  "返回 0"与"返回 air"在数值上不是一回事。与 P3b 对 `mc_reg_block_of_state` 的既有裁决保持一致。
