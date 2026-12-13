// ============================================================================
//  方块注册表 C 接口（冻结）—— 实现由 native/gen/block_registry.gen.cpp 生成
//  契约：docs/contracts/registry-v1.md
// ============================================================================
#pragma once

#include <cstdint>

#ifdef __cplusplus
extern "C" {
#endif

uint32_t    mc_reg_block_count(void);
uint32_t    mc_reg_state_count(void);
const char* mc_reg_block_name(uint32_t block_index);
int32_t     mc_reg_find_block(const char* name);
uint32_t    mc_reg_block_min_state(uint32_t block_index);
uint32_t    mc_reg_block_max_state(uint32_t block_index);
uint32_t    mc_reg_block_default_state(uint32_t block_index);
uint32_t    mc_reg_block_of_state(uint32_t state_id);
uint32_t    mc_reg_flags(uint32_t block_index);
uint32_t    mc_reg_light_emit(uint32_t block_index);
uint32_t    mc_reg_filter_light(uint32_t block_index);

enum : uint32_t {
    MC_REG_FLAG_TRANSPARENT = 1u << 0,
    MC_REG_FLAG_SOLID       = 1u << 1,
    MC_REG_FLAG_DIGGABLE    = 1u << 2,
};

/* ---------------------------------------------------------------------------
 *  方块属性表直读（2026-12-10，A 类接线 task-120）
 *
 *  kAttrs[] 已在 native/gen/block_registry.gen.cpp 生成（1166 项全覆盖），
 *  此前只能经 mc_reg_flags/light 逐项取；破坏速度硬度（hardness）**连访问器都
 *  没有**。这里把同一条 12 B 记录（flags | light | hardness_bits）以只读结构体
 *  暴露出来，供：
 *    - C++ 侧 mc_reg_hardness()（regstate.cpp 用 memcpy 还原 IEEE754 float）；
 *    - Java 侧 0 JNI 直读（宿主在 JVM 创建前把本表地址写进环境变量
 *      MCCHAJIAN_REG_ATTRS，与 MCCHAJIAN_REG_TABLE 同风格）。
 *
 *  **布局冻结**（与生成器 tools/regigen/gen_registry.py 的 Attrs 逐字节一致，
 *  小端）：+0 u32 flags、+4 u32 light（emit 低 8 位 / filter 位 8..15）、
 *  +8 u32 hardness_bits（IEEE-754 float32 原始位）。表项数 = mc_reg_block_count()。
 * ------------------------------------------------------------------------- */
typedef struct mc_reg_attrs {
    uint32_t flags;          /* MC_REG_FLAG_* 位集 */
    uint32_t light;          /* emit(低 8) | filter(高 8) */
    uint32_t hardness_bits;  /* IEEE-754 float32 原始位（如 stone=1.5f=0x3FC00000） */
} mc_reg_attrs;

/* 属性表只读基址（1166 项 × 12 B，进程内稳定，永不释放；供 env 导出/Java 直读）。 */
const mc_reg_attrs* mc_reg_attrs_table(void);

/* 方块破坏硬度（=耗散时间/硬度，IEEE-754 float32）；越界回 0（=air 语义）。
 * 实现：regstate.cpp 读 mc_reg_gen_attrs() 的 hardness_bits 后 memcpy 还原 float。 */
float       mc_reg_hardness(uint32_t block_index);

#ifdef __cplusplus
}
#endif