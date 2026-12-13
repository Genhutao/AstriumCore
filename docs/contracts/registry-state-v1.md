# 属性 → stateId 计算 v1（P3b）

> 状态：**冻结** · 2026-12-09 · 数据源：`reference/mcdata/blocks.json`（`states` 数组 + `minStateId`/`maxStateId`/`defaultState`）

---

## 1. 规则

`blocks.json` 每个方块含 `states: [{name, type, num_values, values}]`，stateId 在 `[minStateId, maxStateId]` 连续。

**索引公式**（按 `states` 声明顺序，先声明的为高位）：

```
idx = 0
for prop in states:                 // 声明顺序
    v = 属性值在该 prop.num_values 中的序号（缺失 → 0，即 default）
    idx = idx * prop.num_values + v
stateId = minStateId + idx
```

`state_to_block` 已保证区间连续；`idx` 必须 < `(maxStateId - minStateId + 1)`，否则视为非法。

## 2. C 接口（新头 `native/include/mcchajian/registry/state.h`，冻结）

```c
// keys/vals 为 UTF-8 字符串数组，n 为属性个数；顺序无关（内部按 blocks.json 声明顺序匹配）
// 成功返回 stateId；未知方块返回 0（air）；未知属性名/值忽略（按 default 计）
uint32_t mc_reg_state_of(uint32_t block_index,
                         const char* const* keys,
                         const char* const* vals,
                         uint32_t n);

// 方块属性描述（供校验/调试）
typedef struct {
    const char* name;        // 属性名（blocks.json 里的小写名）
    uint32_t num_values;
} mc_reg_prop_desc;

uint32_t mc_reg_prop_count(uint32_t block_index);
int      mc_reg_prop_at(uint32_t block_index, uint32_t i, mc_reg_prop_desc* out);
// 返回属性值名；非法索引返回 NULL
const char* mc_reg_prop_value_name(uint32_t block_index, uint32_t prop_index, uint32_t value_index);
```

## 3. 自一致性要求（强证据）

对 **全部 1,166 个方块 × 其全部状态**做一次全覆盖：

1. 遍历 `states` 的所有取值组合（笛卡尔积），计算 `stateId`，必须**恰好覆盖** `[minStateId, maxStateId]` 且不重复；
2. 全默认组合算出的 `stateId` 必须等于 `defaultState`；
3. 覆盖总数之和必须等于 **29,671**。

> 这三条同时成立，才能证明"顺序 + 位权 + 偏移"三者都对。任一处错，笛卡尔积会出现空洞或重复。

## 4. 验收（P3b-2）

| # | 判据 |
| --- | --- |
| 1 | 全覆盖检查通过：无空洞、无重复、总数 29,671、默认组合命中 defaultState |
| 2 | `grass_block[snowy=false]` → 该方块 defaultState；`[snowy=true]` → default−1（v1.1 修订：该方块 defaultState 恰为区间最大值，+1 越界） |
| 3 | 未知属性名/值不改变 stateId（按 default 计） |
| 4 | 未知方块返回 0（air） |
| 5 | 装载 `_testserver/world/region` 时 `state_fallbacks == 0`（该存档各 palette 项都能解析） |
| 6 | `/W4` 零 error；G1/G3a/P3a 不回退 |