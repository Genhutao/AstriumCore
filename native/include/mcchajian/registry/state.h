// ============================================================================
//  属性 → stateId（冻结接口；实现由 native/src/bridge/regstate.cpp 提供）
//  契约：docs/contracts/registry-state-v1.md
// ============================================================================
#pragma once

#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_reg_prop_desc {
    const char* name;
    uint32_t    num_values;
} mc_reg_prop_desc;

uint32_t    mc_reg_state_of(uint32_t block_index,
                            const char* const* keys,
                            const char* const* vals,
                            uint32_t n);

/* 反向：stateId -> 规范字符串 "namespace:name[key=value,...]"。
 * 无属性时输出 "minecraft:stone"；未知 state 输出 "minecraft:air"。
 * 返回写入的字节数（不含 NUL）；cap 不足返回所需大小（调用方可重试）；参数非法返回 -1。
 * 实现：按 mc_reg_state_of 的混合基数编码逐位反解（idx = idx*num_values + v）。 */
int         mc_reg_state_string(uint32_t state, char* out, size_t cap);

uint32_t    mc_reg_prop_count(uint32_t block_index);
int         mc_reg_prop_at(uint32_t block_index, uint32_t i, mc_reg_prop_desc* out);
const char* mc_reg_prop_value_name(uint32_t block_index, uint32_t prop_index, uint32_t value_index);

// P9a：反向映射（stateId → 方块索引 / 属性名值对）
// 注意：越界返回 **air 的块索引**（名字序下为 19），不是字面 0 —— 名字排序下 kNames[0]=acacia_button
uint32_t    mc_reg_block_of_state_exact(uint32_t state_id);
uint32_t    mc_reg_state_props(uint32_t state_id,
                               const char** keys_out,
                               const char** vals_out,
                               uint32_t max);

// 第4轮（A-1/A-2 整改）：state → blockIndex 的只读 u16 表，供 Java 侧 0 JNI 直读
const uint16_t* mc_reg_state_table(void);
const uint16_t* mc_reg_default_state_table(void);   // 1166 项：blockIndex → default state
uint32_t        mc_reg_default_state_table_len(void);
uint32_t        mc_reg_state_table_len(void);

// 全覆盖自一致性检查（笛卡尔积覆盖区间）；成功返回 0 并写摘要
int         mc_reg_state_selftest(char* msg, unsigned long long n);

#ifdef __cplusplus
}
#endif