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

/* ---------------------------------------------------------------------------
 * 运行时方块表（模组在 Java 注册表登记的方块）
 *
 * 生成表 native/gen/block_registry.gen.cpp 把 kBlockCount=1166 冻结成编译期常量，
 * mc_reg_* 是只读的 extern "C" 强定义。模组方块因此进不了世界层（/setblock 放不下、
 * 客户端看不见）—— 诊断见 docs/audits/2026-12-17-content-layer-diagnosis.md。
 *
 * 本组接口补上运行时那一段，实现见 native/src/bridge/regstate_runtime.cpp。
 * 索引空间：>= mc_reg_block_count() 且 < mc_reg_runtime_block_limit()（当前 2048，
 * 由 worldplay.cpp 的 flammable[2048]/passable_extra[2048] 定长表决定）。
 *
 * 调用点约定：**先查生成表，未命中再查运行时表**，保证原版 id 行为逐字不变。
 * --------------------------------------------------------------------------- */

/* 运行时方块可用的 block_index 上界（不含）。 */
uint32_t    mc_reg_runtime_block_limit(void);

/* 已注册的运行时方块数。 */
uint32_t    mc_reg_runtime_block_count(void);

/* 注册一个运行时方块。name 必须是带命名空间的完整 id（"ns:path"）。
 * 成功返回其 block_index（>= mc_reg_block_count()），失败返回 0 并在 out_reason
 * 写入原因（可为 NULL）：空名、缺命名空间、重名、索引空间耗尽、光照越界。
 * 失败是显式拒绝，不做静默截断 —— 截断会让方块「注册成功但行为错乱」。 */
uint32_t    mc_reg_runtime_register_block(const char* name, uint32_t flags,
                                          uint32_t light_emit, uint32_t light_filter,
                                          const char** out_reason);

/* 按完整 id 查运行时方块；未注册返回 -1。 */
int32_t     mc_reg_runtime_find_block(const char* name);

/* 运行时方块名；越界或属于生成表返回 NULL。 */
const char* mc_reg_runtime_block_name(uint32_t block_index);

uint32_t    mc_reg_runtime_flags(uint32_t block_index);
uint32_t    mc_reg_runtime_light_emit(uint32_t block_index);
uint32_t    mc_reg_runtime_light_filter(uint32_t block_index);
uint32_t    mc_reg_runtime_default_state(uint32_t block_index);

/* 运行时 state -> block_index；不是运行时 state 返回 -1。 */
int32_t     mc_reg_runtime_block_of_state(uint32_t state_id);

/* 清空运行时表（测试/重启用）。 */
void        mc_reg_runtime_reset(void);

#ifdef __cplusplus
}
#endif