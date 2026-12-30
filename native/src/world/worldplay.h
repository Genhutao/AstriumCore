// ============================================================================
//  worldplay —— 世界模拟模块（流体 / 重力方块 / 随机刻 / 方块刻规则）
//
//  设计边界（诚实声明，详见 docs/audits/2026-12-15-worldsim.md）：
//    * 水流按本仓库约定的简化规则实现（水源 level=0；下落水 level=8, falling=true；
//      水平扩散 level+1，level 7 停止；下落水只下落不水平扩散；已存在水被相邻更低
//      level 水更新，失去供给则干涸）。不是 vanilla 的完整 FlowingFluid 复刻
//      （无含水方块/海带/气泡柱/无限水源/流动方向属性等）。
//    * 重力方块（sand/gravel/red_sand/*_concrete_powder）做"即时落地"：向下扫描到
//      首个非空气/非流体/非可替代方块，落到其上方。不做掉落实体（无 fall damage、
//      无 entity 同步）；实现为两阶段规则写：当前格先变空气，下一 tick 落点写入。
//    * 随机刻：按已装载区块/段均匀采样（默认每段 1 个位置，可用
//      MCCHAJIAN_WORLDSIM_FAST / MCCHAJIAN_WORLDSIM_SAMPLE 调整），另外维护一个
//      有界"最近被方块更新触及的可随机刻方块"热点表（watch），让稀疏的测试方块
//      也能被随机刻公平覆盖（等价于 vanilla 按区块随机选格的加速近似）。
//    * 所有世界写入（水/重力/随机刻）都经 blockupdates 规则回调返回新 state，
//      由引擎经 iface->set_state 落盘并触发 observer 广播；本模块不直接写 store。
//      （规则只读 store，用 mc_store_get。）
//    * 单线程：仅允许在 blockupdates tick 线程调用。规则回调与 tick 同线程。
// ============================================================================
#pragma once

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

struct mc_chunk_store;

// 绑定 store 并安装规则（水/重力/随机刻写回）。需在 mc_world_updates_init 之后调用
// （宿主在 host_world_tick_wiring_init 末尾、红石规则安装之后调用）。
// 幂等：同一 store 重复调用只重置内部队列。
// 返回 0 成功；-1 参数非法 / 规则槽位不足 / 注册表缺少必要方块。
int mc_worldplay_init(struct mc_chunk_store* store);

// 推进一个世界模拟 tick（宿主在 host_blockupdates_tick 之后调用）：
//   - 处理随机刻（watch 热点表 + 已装载段均匀采样），把要写的结果排成下一 tick 的
//     方块刻（kind 103），由 blockupdates 规则回调落盘；
//   - 清理过期 pending；
//   - 不直接写 store。
void mc_worldplay_tick(uint64_t tick_index, struct mc_chunk_store* store);

// 释放内部状态（幂等）。规则回调此后均为 no-op；规则槽本身由 blockupdates 管理。
void mc_worldplay_shutdown(void);

// 自检探针：在 store 的一个已装载区块高处搭建临时场景（水/沙/砾石/小麦/树苗/
// 树叶/火），推进约 65 tick 验证并恢复原方块。打印 [worldplay-probe] PASS/FAIL。
// 返回 0 = 全部通过；非 0 = 有失败项（或场景无法搭建）。
int mc_worldplay_probe_run(struct mc_chunk_store* store);

// 1.21.11 fire_spread_radius_around_player (tick thread). -1 = always, 0 =
// paused, positive = strict 3D proximity to a non-spectator in this dimension.
// Pending checks continue while paused so existing fire can resume in place.
int  mc_worldplay_set_fire_spread_radius(int blocks); // 0 success, -1 invalid
int  mc_worldplay_fire_spread_radius(void);
void mc_worldplay_set_do_fire_tick(int enable); // legacy projection: true -> 128
int  mc_worldplay_do_fire_tick(void);

// randomTickSpeed 门控（round 132）：随机刻每段每 tick 均匀采样数，范围 0..4096，
// 默认 3（与生产默认 sample_per_section=3 及 vanilla 默认一致）。
//   - 0：完全关闭随机刻（watch 热点表 + 均匀采样都不执行；草蔓延/树叶腐烂/作物生长/
//     树苗生长等全部停止）；水/重力/火方块刻（kind=106）等排程刻不受影响；
//   - N>0：均匀采样每段 N 个，并恢复 watch（若 FAST/探针模式启用）；
//   - 返回 0 成功；-1 范围非法（<0 或 >4096）。
// 说明：环境变量 MCCHAJIAN_WORLDSIM_FAST / MCCHAJIAN_WORLDSIM_SAMPLE 仍用于探针加速，
// 显式调用 set 后以 set 值为准（getter 返回 gamerule 值）。仅 tick 线程调用。
int  mc_worldplay_set_random_tick_speed(int speed);
int  mc_worldplay_random_tick_speed(void);   // 当前 gamerule 值（默认 3）

#ifdef __cplusplus
}

#include <span>

namespace mc::world {
// 可选启动快照：按 blockIndex 交错排列的 ignite/burn。仅宿主 tick 线程在 init 前调用，
// 不保存 Java 指针，不写入存档；shutdown 清空。尺寸或属性校验失败时不发布半张表。
bool set_fire_odds(std::span<const int16_t> pairs) noexcept;
}
#endif
