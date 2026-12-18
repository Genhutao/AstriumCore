// ============================================================================
//  native/src/net/dimension_bridge.h —— Java → native 维度切换请求（B2）
//  Java `/execute in <dimension> run tp <target> <x> <y> <z>` 在 tick 线程调用；
//  acceptor 写入目标连接 PlaySlot 的 pending 字段，连接线程 ≤200ms 内完成
//  Respawn + 全量新区块 + Sync Position 切换。返回 1 = 已登记；0 = 拒绝。
// ============================================================================
#pragma once

#ifdef __cplusplus
extern "C" {
#endif

int mc_play_request_dimension_tp(int entity_id, int dimension, double x, double y,
                                 double z);
// 查询在线玩家当前维度（0/1/2）；不在线/非法返回 -1。
int mc_play_player_dimension(int entity_id);

#ifdef __cplusplus
}
#endif
