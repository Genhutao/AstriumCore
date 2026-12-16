// ============================================================================
//  最小可用红石体系（G2）实现 —— 设计边界/否决清单/权威出处见 redstone.h 顶部。
//
//  结构：
//    1) state 映射层：从 BlockRegistry 解出元件的属性布局（混合进制编解码），
//       安装期做"解码→重组 == 原 state"往返自检；不自洽整体拒绝安装；
//    2) 信号求值层：逐条对齐 paper-1.21.11.jar 反汇编
//       （SignalGetter.getSignal / getDirectSignalTo / getBestNeighborSignal、
//       RedStoneWireBlock.getSignal / getConnectionState / getConnectingSide /
//       shouldConnectTo、DefaultRedstoneWireEvaluator.calculateTargetStrength、
//       RedstoneWireEvaluator.getIncomingWireSignal、RedstoneLampBlock、
//       LeverBlock/ButtonBlock、RedstoneTorchBlock、PoweredBlock）；
//    3) 规则层（blockupdates 引擎的多规则表）：
//       wire_rule（红石线：连接形状 + 15 级衰减功率，一次写回）、
//       lamp_rule（红石灯：点亮立即 / 熄灭 4 tick 复核）、
//       button_rule（按钮：到点复位）；
//       拉杆没有邻居规则（开关状态只由玩家交互驱动）——拉杆的**信号**在求值层；
//    4) 交互层：连接线程 mc_redstone_interact + 按下环形 + tick 线程
//       mc_redstone_tick_pump（20 tick 绝对到期刻）；
//    5) 探针：mc_redstone_probe_run（场景状态 + 性能，改过的格子恢复原状）。
// ============================================================================
#include "redstone.h"

#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <limits>
#include <mutex>
#include <span>
#include <string_view>

#include <algorithm>

#include "blockentity.h"  // mc::containers::read（比较器容器读数）
#include "blockupdates.h"
#include "blockupdates_internal.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "store.h"

namespace {

// ---- generated from build/redstone-oracle/block_meta.txt (Paper 1.21.11 meta probe) ----
// Registry order = sorted block names (1166); FNV-1a32 of names (NUL-terminated) = 0x182E5281u.
constexpr uint32_t kMetaNameHash = 0x182E5281u;
constexpr uint32_t kMetaBlocks = 1166u;
// PistonMoveReaction: 0=MOVE 1=BREAK 2=BLOCK 3=PUSH_ONLY 4=IGNORE
inline constexpr char kMetaReact[] = "\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x01\x00\x00\x00\x00\x00\x02\x01\x01\x01\x01\x01\x01\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x02\x00\x00\x02\x00\x00\x01\x01\x01\x01\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x01\x00\x01\x01\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x01\x00\x00\x00\x00\x00\x01\x01\x00\x01\x01\x01\x01\x01\x01\x01\x00\x00\x00\x01\x01\x01\x00\x01\x00\x00\x01\x01\x02\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x02\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x02\x01\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x01\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x01\x00\x00\x01\x00\x00\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x02\x01\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x00\x00\x00\x00\x02\x02\x02\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x01\x01\x01\x00\x01\x01\x01\x01\x00\x00\x00\x00\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x02\x01\x00\x00\x01\x00\x00\x00\x01\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x01\x02\x00\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x01\x00\x00\x01\x01\x01\x00\x01\x00\x01\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x01\x00\x01\x01\x01\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x02\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x00\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x02\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x02\x00\x01\x01\x00\x00\x00\x00\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x01\x00\x00\x01\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x01\x01\x00\x01\x01\x01\x00\x00\x00\x03\x01\x01\x00\x00\x00\x01\x00\x00\x02\x02\x01\x01\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x00\x01\x00\x00\x00\x00\x00\x01\x01\x01\x00\x01\x02\x00\x00\x00\x00\x00\x01\x00\x00\x01\x00\x00\x00\x00\x00\x01\x00\x00\x00\x00\x01\x00\x01\x01\x01\x01\x00\x01\x01\x01\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x01\x01\x00\x00\x01\x01\x01\x00\x00\x00\x01\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x02\x00\x00\x00\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x02\x01\x01\x01\x01\x01\x01\x01\x01\x01\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x01\x01\x01\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x01\x00\x00\x01\x00\x01\x01\x01\x00\x00\x01\x00\x00\x00\x00\x01\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x00\x00\x00\x00\x01\x01\x00\x01\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x01\x00\x00\x01\x01\x01\x01\x00\x01\x01\x01\x00\x00\x00\x03\x01\x00\x00\x00\x00\x00\x01\x01";
inline constexpr char kMetaBe[] = "\x10\x8c\x01\x00\x00\x81\x71\x5a\x20\x18\x1b\x88\xe0\x00\x11\x10\x06\x88\x00\x30\x80\x10\x8c\x15\x00\x00\x00\x16\x0a\x00\x1d\x04\xc3\x00\x03\x11\x10\x8c\x21\x00\x00\x08\x00\x00\x40\x23\x07\x04\x05\x00\x00\x01\xc0\x40\x34\x10\x01\x02\x00\x60\x08\xc6\x00\x90\x81\x68\x20\x02\x03\x11\x03\x11\x08\x8c\x01\x00\x00\x00\x00\x04\x63\x30\x10\x02\x0a\x00\x10\x8c\xe1\x01\x21\x18\x00\x00\x00\x00\x00\x00\x00\x00\x00\xc0\x40\x04\x00\x06\x00\x10\x02\x08\x00\x70\xc0\x21\x00\x20\x10\x08\xc6\x00\x00\x00\x00\x88\x81\xc1\x00\x00\x02\x08\x86\x01\x0a\x80\x02\x80\x02\x40\x01\xa0\x00\x18\x08\xf1\x40\x34";
inline constexpr char kMetaFull[] = "\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x00\x00\x00\x3f\x00\x3f\x3f\x20\x21\x00\x00\x00\x00\x10\x00\x00\x00\x3f\x00\x04\x00\x00\x00\x3f\x20\x21\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x00\x00\x00\x00\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x3f\x20\x21\x00\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x00\x3f\x3f\x00\x3f\x00\x3f\x3f\x3f\x00\x3f\x00\x00\x00\x20\x21\x00\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x00\x3f\x3f\x3f\x00\x3f\x00\x3f\x00\x00\x3f\x00\x00\x3f\x00\x00\x00\x00\x3f\x20\x20\x00\x00\x00\x3f\x3f\x00\x00\x00\x00\x3f\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x00\x00\x3f\x00\x3f\x3f\x3f\x3f\x20\x21\x00\x3f\x20\x21\x00\x00\x00\x3f\x20\x2f\x00\x00\x3f\x3f\x00\x00\x04\x00\x3f\x00\x3f\x00\x20\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x00\x00\x00\x04\x00\x00\x00\x00\x3f\x3f\x3f\x00\x00\x04\x00\x20\x21\x3f\x20\x00\x00\x3f\x3f\x20\x21\x3f\x20\x3f\x20\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x00\x00\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x3f\x20\x21\x20\x00\x3f\x00\x00\x00\x3f\x00\x00\x00\x00\x3f\x00\x00\x00\x3f\x00\x00\x00\x3f\x00\x00\x00\x3f\x20\x21\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x20\x21\x00\x3f\x00\x3f\x3f\x3f\x20\x21\x00\x3f\x20\x3f\x00\x00\x00\x00\x3f\x3f\x3f\x3f\x3f\x20\x00\x00\x20\x00\x3f\x20\x21\x00\x3f\x00\x3f\x3f\x00\x3f\x00\x00\x04\x00\x3f\x00\x20\x3f\x20\x21\x00\x20\x00\x00\x00\x3f\x00\x00\x00\x3f\x00\x10\x00\x00\x3f\x3f\x3f\x3f\x00\x00\x3f\x3f\x3f\x3f\x20\x21\x00\x3f\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x00\x00\x3f\x00\x00\x00\x3f\x00\x00\x3f\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x04\x3f\x20\x3f\x3f\x3f\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x00\x00\x04\x00\x3f\x3f\x00\x00\x00\x00\x00\x20\x00\x00\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x00\x00\x00\x00\x00\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x3f\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x3f\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x3f\x04\x00\x20\x21\x20\x00\x00\x3f\x00\x3f\x00\x3f\x20\x3f\x20\x21\x00\x20\x21\x00\x3f\x00\x3f\x20\x21\x00\x3f\x3f\x3f\x3f\x00\x20\x21\x00\x3f\x3f\x00\x3f\x00\x00\x3f\x3f\x3f\x3f\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x3f\x3f\x3f\x00\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x00\x3f\x00\x3f\x3f\x00\x3f\x00\x00\x04\x00\x3f\x00\x20\x3f\x20\x21\x00\x3f\x3f\x00\x3f\x20\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x3f\x00\x20\x00\x00\x00\x00\x00\x00\x20\x3f\x3f\x3f\x00\x3f\x3f\x00\x3f\x00\x00\x3f\x3f\x01\x00\x00\x00\x00\x3f\x00\x3f\x20\x21\x3f\x3f\x20\x21\x00\x3f\x00\x00\x20\x21\x00\x3f\x20\x21\x00\x3f\x20\x21\x3f\x20\x21\x3f\x20\x21\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x00\x3f\x20\x21\x3f\x20\x21\x00\x3f\x00\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x3f\x3f\x20\x21\x3f\x3f\x3f\x20\x21\x00\x3f\x3f\x3f\x00\x00\x00\x00\x20\x3f\x3f\x3f\x00\x3f\x20\x21\x00\x3f\x3f\x3f\x20\x21\x00\x3f\x3f\x00\x3f\x00\x00\x3f\x3f\x3f\x3f\x00\x00\x00\x3f\x20\x3f\x3f\x20\x21\x00\x3f\x00\x3f\x3f\x00\x3f\x3f\x20\x21\x00\x10\x3f\x3f\x20\x20\x00\x3f\x00\x00\x00\x00\x3f\x3f\x00\x00\x3f\x00\x00\x3f\x3f\x3f\x3f\x20\x21\x3f\x20\x21\x3f\x20\x21\x3f\x20\x00\x20\x3f\x20\x00\x00\x3f\x3f\x00\x00\x3f\x3f\x00\x00\x04\x00\x00\x00\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x00\x00\x3f\x3f\x3f\x20\x21\x00\x3f\x00\x00\x20\x21\x20\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x00\x00\x00\x3f\x3f\x00\x00\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x00\x00\x00\x00\x3f\x00\x00\x00\x3f\x00\x00\x3f\x20\x21\x00\x3f\x20\x21\x00\x00\x00\x00\x3f\x3f\x00\x00\x00\x00\x04\x00\x00\x00\x00\x3f\x3f\x3f\x00\x00\x04\x00\x20\x21\x3f\x20\x00\x00\x3f\x00\x00\x3f\x00\x3f\x3f\x00\x00\x04\x00\x3f\x00\x20\x3f\x20\x21\x3f\x3f\x00\x3f\x00\x00\x04\x00\x3f\x00\x20\x3f\x20\x21\x00\x00\x3f\x3f\x00\x3f\x00\x00\x04\x00\x3f\x00\x20\x3f\x20\x21\x00\x3f\x3f\x00\x3f\x00\x00\x04\x00\x3f\x00\x20\x3f\x20\x21\x00\x3f\x3f\x00\x3f\x00\x00\x04\x00\x3f\x00\x20\x3f\x20\x21\x00\x00\x00\x3f\x00\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x00\x3f\x00\x00\x00\x00\x00\x00\x00\x00\x20\x3f\x3f\x3f\x3f\x3f\x00\x3f\x00\x3f\x00\x00";
inline constexpr char kMetaCenter[] = "\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x00\x00\x00\x3f\x20\x3f\x3f\x20\x21\x30\x30\x00\x00\x30\x00\x00\x00\x3f\x00\x04\x30\x10\x20\x3f\x20\x21\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x00\x3a\x00\x00\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x3f\x20\x21\x30\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x00\x3f\x3f\x30\x3f\x00\x3f\x3f\x3f\x00\x3f\x00\x00\x20\x20\x21\x30\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x00\x3f\x3f\x3f\x30\x3f\x00\x3f\x00\x00\x3f\x00\x00\x3f\x00\x20\x00\x20\x3f\x20\x20\x20\x20\x00\x3f\x3f\x00\x00\x00\x00\x3f\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x20\x30\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x20\x00\x3f\x00\x3f\x3f\x3f\x3f\x20\x21\x30\x3f\x20\x21\x30\x00\x00\x3f\x20\x2f\x00\x30\x3f\x3f\x30\x20\x04\x20\x3f\x20\x3f\x00\x20\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x20\x00\x00\x04\x30\x10\x00\x20\x3f\x3f\x3f\x00\x00\x04\x00\x20\x21\x3f\x20\x30\x00\x3f\x3f\x20\x21\x3f\x20\x3f\x20\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x30\x00\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x3f\x20\x21\x20\x00\x3f\x00\x00\x00\x3f\x00\x00\x00\x00\x3f\x00\x00\x00\x3f\x00\x00\x00\x3f\x00\x00\x30\x3f\x20\x21\x30\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x20\x21\x30\x3f\x00\x3f\x3f\x3f\x20\x21\x30\x3f\x2f\x3f\x30\x20\x00\x20\x3f\x3f\x3f\x3f\x3f\x2f\x00\x00\x2f\x30\x3f\x20\x21\x30\x3f\x20\x3f\x3f\x30\x3f\x30\x20\x04\x20\x3f\x20\x20\x3f\x20\x21\x30\x2f\x00\x00\x00\x3f\x00\x00\x00\x3f\x20\x30\x00\x00\x3f\x3f\x3f\x3f\x30\x00\x3f\x3f\x3f\x3f\x20\x21\x30\x3f\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x00\x00\x3f\x20\x00\x20\x3f\x20\x00\x3f\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x30\x3f\x30\x04\x3f\x20\x3f\x3f\x3f\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x00\x00\x04\x20\x3f\x3f\x20\x00\x00\x00\x00\x20\x00\x00\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x00\x30\x00\x00\x20\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x3f\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x3f\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x3f\x04\x00\x20\x21\x20\x30\x00\x3f\x20\x3f\x00\x3f\x20\x3f\x20\x21\x30\x20\x21\x30\x3f\x00\x3f\x20\x21\x30\x3f\x3f\x3f\x3f\x30\x20\x21\x30\x3f\x3f\x00\x3f\x00\x00\x3f\x3f\x3f\x3f\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x3f\x3f\x3f\x00\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x00\x3f\x00\x3f\x3f\x30\x3f\x30\x20\x04\x20\x3f\x20\x20\x3f\x20\x21\x30\x3f\x3f\x00\x3f\x20\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x3f\x00\x20\x20\x00\x00\x00\x20\x20\x20\x3f\x3f\x3f\x00\x3f\x3f\x30\x3f\x00\x00\x3f\x3f\x01\x20\x00\x20\x00\x3f\x20\x3f\x20\x21\x3f\x3f\x20\x21\x30\x3f\x00\x00\x20\x21\x30\x3f\x20\x21\x30\x3f\x20\x21\x3f\x20\x21\x3f\x20\x21\x30\x00\x00\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x20\x00\x00\x00\x3f\x20\x21\x3f\x20\x21\x30\x3f\x00\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x3f\x3f\x20\x21\x3f\x3f\x3f\x20\x21\x00\x3f\x3f\x3f\x00\x00\x20\x20\x20\x3f\x3f\x3f\x00\x3f\x20\x21\x30\x3f\x3f\x3f\x20\x21\x30\x3f\x3f\x30\x3f\x00\x00\x3f\x3f\x3f\x3f\x00\x00\x00\x3f\x20\x3f\x3f\x20\x21\x30\x3f\x00\x3f\x3f\x00\x3f\x3f\x20\x21\x30\x10\x3f\x3f\x20\x20\x00\x3f\x20\x00\x00\x00\x3f\x3f\x20\x00\x3f\x20\x00\x3f\x3f\x3f\x3f\x20\x21\x3f\x20\x21\x3f\x20\x21\x3f\x20\x30\x20\x3f\x20\x00\x20\x3f\x3f\x00\x00\x3f\x3f\x00\x00\x04\x30\x10\x20\x00\x3f\x3f\x00\x00\x04\x00\x20\x21\x20\x30\x00\x3f\x3f\x3f\x20\x21\x30\x3f\x00\x00\x20\x21\x20\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x3f\x00\x00\x00\x3f\x3f\x00\x00\x00\x00\x3f\x3f\x3f\x3f\x3f\x3f\x00\x00\x00\x20\x3f\x00\x00\x00\x3f\x00\x00\x3f\x20\x21\x30\x3f\x20\x21\x30\x20\x00\x00\x3f\x3f\x00\x00\x00\x00\x04\x30\x10\x00\x20\x3f\x3f\x3f\x00\x00\x04\x00\x20\x21\x3f\x20\x30\x00\x3f\x00\x00\x3f\x30\x3f\x3f\x30\x20\x04\x20\x3f\x20\x20\x3f\x20\x21\x3f\x3f\x30\x3f\x30\x20\x04\x20\x3f\x20\x20\x3f\x20\x21\x30\x30\x3f\x3f\x30\x3f\x30\x20\x04\x20\x3f\x20\x20\x3f\x20\x21\x30\x3f\x3f\x30\x3f\x30\x20\x04\x20\x3f\x20\x20\x3f\x20\x21\x30\x3f\x3f\x30\x3f\x30\x20\x04\x20\x3f\x20\x20\x3f\x20\x21\x30\x00\x00\x3f\x00\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x00\x3f\x00\x00\x20\x00\x00\x00\x20\x20\x20\x3f\x3f\x3f\x3f\x3f\x30\x3f\x00\x3f\x20\x00";
// ---- end generated meta ----

// ---- generated from reference/mcdata/items.json (non-64 max stack sizes, FNV-1a64 of item name) ----
constexpr uint32_t kItemNon64Count = 293u;
constexpr uint64_t kItemNon64Hash[293] = {0x004D31191349EA0BULL, 0x00CEBE2BD34D10AFULL, 0x025B4C53DD2EFDF5ULL, 0x02E33D55E31C5AB0ULL, 0x036C5A74A3EFC676ULL, 0x03A1A8F679760887ULL, 0x06CFC81D9B508E13ULL, 0x06EEB4213675EABDULL, 0x0730B2000696BE75ULL, 0x074FDE58D14BFE49ULL, 0x07656B095CBE9503ULL, 0x07DC3E834531028DULL, 0x0828570FBF1F1472ULL, 0x0A79AAC547ED909BULL, 0x0B1C3F1C9A854319ULL, 0x0BF269E92D71B43AULL, 0x0DC8F1D4B42489A9ULL, 0x0DCC8943E0B22267ULL, 0x0DDE6F217D025D08ULL, 0x0E99BABE04723FA8ULL, 0x0F77D46D03707354ULL, 0x0FC4705430B3A748ULL, 0x101F7DB77883CBB1ULL, 0x10ABF1C45141CEBEULL, 0x10BE680D31995A7EULL, 0x10DFADF0FAFC7C87ULL, 0x12004E71A812769BULL, 0x121DAC2600A1CA3FULL, 0x126127EA7EF988F9ULL, 0x15EB99036761C79DULL, 0x1658891B192C8FE8ULL, 0x176282639CC1CE53ULL, 0x178ADE8C040DAF83ULL, 0x182E2EC5DEF2F93BULL, 0x195066030215A797ULL, 0x19698082B186BA72ULL, 0x19DF32622827E1FBULL, 0x1A97110A50897CF4ULL, 0x1DAC6EB54237C4D9ULL, 0x1E1D09905818092DULL, 0x1F6E49A2CEAA3557ULL, 0x205DE44FA8FEF734ULL, 0x20A7888190A563FDULL, 0x225C477487506CD7ULL, 0x2404B40B2B72A1B4ULL, 0x256B9386678ABE54ULL, 0x259D9B4673F2A943ULL, 0x25DE194AF738FC9EULL, 0x25E4FCB198401377ULL, 0x265E633CB7E22880ULL, 0x271EA10253B4EFD7ULL, 0x27A231E389E4D5C4ULL, 0x27AD3021EB3B0510ULL, 0x27BAEE6B3429C70CULL, 0x283BBC2051C1951AULL, 0x28A577AA8F1878E6ULL, 0x28AF5E68AF0F9FCEULL, 0x290DEFDBB2DD01D1ULL, 0x299C50EDCD532A79ULL, 0x29B65B906DCBFEC3ULL, 0x29EFC93BDAFE7512ULL, 0x2AE90A4238A3EBBFULL, 0x2B3C8FF6B68B3872ULL, 0x2B5D7B3EC04AC2FEULL, 0x2DFB6217F55D30BDULL, 0x2E48D0141E1F2F1BULL, 0x329B74BC1EF625E1ULL, 0x3411D689F90D4BAFULL, 0x3424F1E335FC364AULL, 0x35DF05253B37F137ULL, 0x37BD064FA552087FULL, 0x3BFEC62A1F0220CBULL, 0x3CE209CDF59A70A0ULL, 0x3D376E2351C7FA44ULL, 0x3D87279838C4BB60ULL, 0x3E9A28288A1FE6A9ULL, 0x3EE72DA165B31345ULL, 0x3F4AA33275682607ULL, 0x40343D0261A906CDULL, 0x40E0B287D8A3AA74ULL, 0x4130714F1DD0EF25ULL, 0x415D21CDDC172D03ULL, 0x425888B16E7F274BULL, 0x42A65DE32FDD10EFULL, 0x42A65FE32FDD1455ULL, 0x4414FA113064576BULL, 0x44837A02445F1DA4ULL, 0x451BBDC1D50DE32DULL, 0x46B28AE814D51959ULL, 0x4703ABE250AB93A2ULL, 0x484D80A45165D06DULL, 0x492B4E34EAB56F67ULL, 0x49A6A6762009A8FBULL, 0x49DB4DAAD41BEE0BULL, 0x4A13CCA64AF0F807ULL, 0x4BE43B147C0763BBULL, 0x4CCBD59402ADBCB0ULL, 0x4EBAC1BFFE6758CBULL, 0x51401F26493F4743ULL, 0x521E3BF28B762CB8ULL, 0x5247B6EEEB1EC99FULL, 0x53D0C17CC8372690ULL, 0x54F5929D78F152E8ULL, 0x559A7D3206C74BA9ULL, 0x561E7DE3DA85E15CULL, 0x578D5589E51B580EULL, 0x58E26EA01703396EULL, 0x5921D568B3860219ULL, 0x59A2695C20655A50ULL, 0x5A116A420A774B81ULL, 0x5D77FA440E4E13BBULL, 0x5E55BFB727A6011EULL, 0x5E7C55402EB1152BULL, 0x5EA512DD185F9418ULL, 0x5EB1452FE35D12B6ULL, 0x5EF228BA68BE5471ULL, 0x61629A1B75053AFCULL, 0x616FE1DD29316B27ULL, 0x6282DA1B43CE5A24ULL, 0x638F41011E7882EEULL, 0x64610E7B05EFB114ULL, 0x650306232F608CACULL, 0x6685344DC4DFF5ADULL, 0x6941CAD76EC0EA75ULL, 0x69E400EB985ED269ULL, 0x69ED40D9AEDFAD7DULL, 0x69FCDC9C065521E8ULL, 0x6AB44FE02146D421ULL, 0x6B79E9A784D17718ULL, 0x6C6CD32D003CA1F0ULL, 0x6CA4BE71887E2545ULL, 0x6DFECB2F45F97697ULL, 0x6E61BC9E54CF35A6ULL, 0x6E74C27A8DE11B44ULL, 0x6F2CD599CFA6D7D8ULL, 0x711DC969EE63329BULL, 0x73C9D6A70DCA0ABBULL, 0x7590AF2E6B05FA84ULL, 0x75B2908DAD488C3CULL, 0x75DBFBC58FF6C934ULL, 0x75F3459F2E9066E8ULL, 0x79416CE99E710FD7ULL, 0x79E82E41D8F5ED34ULL, 0x7A28F873622EA6F2ULL, 0x7B6B23A6926B273DULL, 0x7CF48EAC41A05E38ULL, 0x7D9D991C5869A77BULL, 0x7E4F969F1E0C4A1BULL, 0x7E61F7363E287AEDULL, 0x7E7B9E66EF11AD01ULL, 0x80074E3E91BF5EC7ULL, 0x800998E01E8FCBA7ULL, 0x805BEFA5C99A31B1ULL, 0x813380875815FA39ULL, 0x8178C97C4B3FFC87ULL, 0x8183B32D2A2C170EULL, 0x82A7736E320DD232ULL, 0x8357470CC7418EA2ULL, 0x84F064F479084C17ULL, 0x8535E7420D78284CULL, 0x86EAD716BC255177ULL, 0x86FDB33A8795C5A2ULL, 0x87190FE88177F84BULL, 0x8BA6D518A9131360ULL, 0x8D262388035C72C8ULL, 0x8D6A1F7E764A2D5AULL, 0x8D7F3A2C13F823E1ULL, 0x8F7A7B857EBE39EBULL, 0x90DC3C27F04E4564ULL, 0x916AB8BE0C590851ULL, 0x9217FD7610CC462CULL, 0x924FE6939D9DC0A8ULL, 0x92A90CF3ECFB086BULL, 0x92ABD8939DEC078BULL, 0x930E8022D08573C1ULL, 0x9579BC7E10386359ULL, 0x95A719D0705E7186ULL, 0x95D907AB349A9D2EULL, 0x9607412E91EBDD3EULL, 0x9858C7D91D8F135FULL, 0x9B042A724E66A0D4ULL, 0x9EE6BFB539549111ULL, 0x9F27FF6D3CA3F8F7ULL, 0xA0C3F2C325C2704DULL, 0xA1F4BBF1F615AD21ULL, 0xA1FC91A6DC20C711ULL, 0xA4A9B6EF7E5E06E5ULL, 0xA4BBB37F0B369526ULL, 0xA64A75E0968AE9B7ULL, 0xA66CFF790B7B2DD2ULL, 0xA6BB86615D925088ULL, 0xA6E36645FC84318DULL, 0xA7AA66EF02C66932ULL, 0xA8319492880FBD94ULL, 0xAB79DE1F14C72751ULL, 0xACAA5D7F15C066F0ULL, 0xAD345789F07B0823ULL, 0xADAD05DB7EDF293AULL, 0xAF87EF606A21BE5DULL, 0xAF901A3CF3A1B644ULL, 0xAFDA44DEDF8960C8ULL, 0xAFEB4C20447E7AC7ULL, 0xB1E002F43DC0410BULL, 0xB25F669140625404ULL, 0xB2ADF799B2772536ULL, 0xB2BAD3CF9B9AC839ULL, 0xB39A9C65216022A4ULL, 0xB4F8D05B24E4D51BULL, 0xB50C5190E8330A79ULL, 0xB5E51D7704AA0EBFULL, 0xB64936E5C5DC523CULL, 0xB66BB48FB9E4EE4EULL, 0xB9D83C2F7057200BULL, 0xBA53F328A39DB255ULL, 0xBADC42F84A3D90CFULL, 0xBB0F76D9AFAC3DD6ULL, 0xBB3E3A08AD49C377ULL, 0xBDA2019A68D15745ULL, 0xBDA5871A6310F744ULL, 0xBFB7C16499BD6D99ULL, 0xBFDB766BE145B881ULL, 0xC04AFA81F4FF7E95ULL, 0xC0F9B0515FCC50C6ULL, 0xC2D7F218F03EA146ULL, 0xC31BB8F4C080CDE8ULL, 0xC37EFF5405FADEF4ULL, 0xC40982E56EBEBB01ULL, 0xC45B8E14033150DFULL, 0xC46A73B7270D4D50ULL, 0xC496AED0C116EB5EULL, 0xC7B9FE6A0711D5F5ULL, 0xC8928759A5737382ULL, 0xC93CFA84F3611D7CULL, 0xCAABB30BD8C01676ULL, 0xCB7E4696D38D13E3ULL, 0xD04FAD714E753DBDULL, 0xD24645B78BBB262EULL, 0xD4E4D9D8BECD9097ULL, 0xD63BC358136396F3ULL, 0xD8DE27CB14986486ULL, 0xD9A451BB505D1F2AULL, 0xDA57342B1711487CULL, 0xDBAFA0A6FBFA3699ULL, 0xDBC55F3CE2151506ULL, 0xDBFD576523A9FFA1ULL, 0xDD57DE93B8E677D9ULL, 0xDD7AEF56D08CD5A7ULL, 0xE04519F4BF76849BULL, 0xE0DA88E92D1D44C1ULL, 0xE175CB902136231EULL, 0xE249471084675232ULL, 0xE310D5A23AB18635ULL, 0xE3D513935A7ADB77ULL, 0xE3DC73B68FF45C37ULL, 0xE416D6241F8103D1ULL, 0xE4AF320BE77E48EFULL, 0xE5376B33821E8D5EULL, 0xE5B9C43FA8931011ULL, 0xE67D2BCB0F909B53ULL, 0xE6C41CD6127A837DULL, 0xE7E3D5DB7B5AAC69ULL, 0xE86ECADB879500B0ULL, 0xE8B6F2336E5960E5ULL, 0xE8EE3C1F9635B9D9ULL, 0xE9243136E69BB300ULL, 0xEA37005A016CAA12ULL, 0xEE1C19CF63868642ULL, 0xEEBD6E759EC4BAF0ULL, 0xEEF05F936176FACDULL, 0xF0340699D5908F9EULL, 0xF07216C016856642ULL, 0xF08E05C756F0761BULL, 0xF0BA7B701614F56EULL, 0xF18D0DBE8712585BULL, 0xF1CAE6A535C7ADC6ULL, 0xF26C437F51AC68DBULL, 0xF30C74B237CBF841ULL, 0xF374526551524497ULL, 0xF39C4BFAED384589ULL, 0xF68E65A08570F699ULL, 0xF6B9DE0FBB489991ULL, 0xF7B07468AB937F4DULL, 0xF811E13E50BC3718ULL, 0xF992EF41E660C4CAULL, 0xF9B833B053B99656ULL, 0xFA8DA859F9C517F6ULL, 0xFC20687FB8C444DAULL, 0xFC27E3184ACF7FA2ULL, 0xFDA4B258C20C13ECULL, 0xFDB974C32F1CE363ULL, 0xFEC649EF52A5F524ULL, 0xFF5C46860C492DDBULL, 0xFFC1AE17F4846715ULL};
constexpr uint8_t kItemNon64Size[293] = {1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 16, 1, 16, 1, 1, 1, 1, 1, 1, 16, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 16, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 16, 1, 16, 1, 16, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 16, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 16, 1, 16, 1, 1, 1, 1, 1, 1, 16, 1, 16, 1, 1, 16, 1, 1, 16, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 16, 1, 1, 1, 1, 16, 1, 16, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 16, 16, 1, 1, 1, 1, 1, 1, 16, 1, 1, 16, 1, 16, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 16, 1, 16, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 16, 1, 1, 16, 1};
// ---- end generated item table ----


// ---------------------------------------------------------------------------
// 方向（canonical：与协议 Direction.get3DDataValue 一致）
//   0=DOWN(-y) 1=UP(+y) 2=NORTH(-z) 3=SOUTH(+z) 4=WEST(-x) 5=EAST(+x)
// ---------------------------------------------------------------------------
constexpr int kDown = 0, kUp = 1, kNorth = 2, kSouth = 3, kWest = 4, kEast = 5;
constexpr int kDirCount = 6;
constexpr int kDx[kDirCount] = {0, 0, 0, 0, -1, 1};
constexpr int kDy[kDirCount] = {-1, 1, 0, 0, 0, 0};
constexpr int kDz[kDirCount] = {0, 0, -1, 1, 0, 0};
constexpr int kHoriz[4] = {kNorth, kSouth, kWest, kEast};
constexpr int kDirOrder[kDirCount] = {kDown, kUp, kNorth, kSouth, kWest, kEast};
inline int opposite_dir(int d) { return d ^ 1; }  // 0<->1, 2<->3, 4<->5

constexpr uint32_t kNoIndex = 0xFFFFFFFFu;
constexpr int kSideUp = 0;    // RedstoneSide 值名 "up" 的 digit
constexpr int kSideSide = 1;  // "side"
constexpr int kSideNone = 2;  // "none"
constexpr int kMaxProps = 8;

// ---------------------------------------------------------------------------
// 属性布局（混合进制）：idx = min + Σ digit[i] * stride[i]；解码 digit[i] =
// ((state - min) / stride[i]) % nv[i]（与 native/src/bridge/regstate.cpp 同款
// 逆序取余，contract: docs/contracts/registry-state-v1.md）。
// ---------------------------------------------------------------------------
struct PropLayout {
    uint32_t block = 0;
    uint32_t min_state = 0;
    uint32_t pc = 0;
    uint32_t nv[kMaxProps] = {};
    uint32_t stride[kMaxProps] = {};
};

int layout_init(uint32_t block, PropLayout* out) {
    *out = PropLayout{};
    out->block = block;
    out->min_state = mc_reg_block_min_state(block);
    const uint32_t pc = mc_reg_prop_count(block);
    if (pc == 0u || pc > kMaxProps) return -1;
    out->pc = pc;
    for (uint32_t i = 0; i < pc; ++i) {
        mc_reg_prop_desc desc{};
        if (mc_reg_prop_at(block, i, &desc) != 0 || desc.name == nullptr ||
            desc.num_values == 0u) {
            return -1;
        }
        out->nv[i] = desc.num_values;
    }
    uint32_t stride = 1u;
    for (uint32_t i = pc; i-- > 0;) {
        out->stride[i] = stride;
        stride *= out->nv[i];
        if (stride > 65536u) return -1;  // 防御：状态空间不可能超过 u16 域
    }
    // 区间长度必须等于属性笛卡尔积（否则混合进制不成立）。
    const uint32_t span = mc_reg_block_max_state(block) - out->min_state + 1u;
    if (span != stride) return -1;
    return 0;
}

int prop_index(const PropLayout& l, const char* name) {
    for (uint32_t i = 0; i < l.pc; ++i) {
        mc_reg_prop_desc desc{};
        if (mc_reg_prop_at(l.block, i, &desc) == 0 && desc.name != nullptr &&
            std::strcmp(desc.name, name) == 0) {
            return static_cast<int>(i);
        }
    }
    return -1;
}

int value_digit(const PropLayout& l, uint32_t prop_i, const char* name) {
    const uint32_t nv = l.nv[prop_i];
    for (uint32_t v = 0; v < nv; ++v) {
        const char* vn = mc_reg_prop_value_name(l.block, prop_i, v);
        if (vn != nullptr && std::strcmp(vn, name) == 0) return static_cast<int>(v);
    }
    return -1;
}

inline uint32_t digit_of(const PropLayout& l, uint32_t prop_i, uint32_t state) {
    return ((state - l.min_state) / l.stride[prop_i]) % l.nv[prop_i];
}

inline uint32_t compose(const PropLayout& l, const uint32_t* digits) {
    uint32_t state = l.min_state;
    for (uint32_t i = 0; i < l.pc; ++i) state += digits[i] * l.stride[i];
    return state;
}

// 前向声明：daylight/plate 等 round2 helper 在定义前使用（实现见文件后段）。
bool prop_true(const PropLayout& l, int i_prop, uint32_t state);

// ---------------------------------------------------------------------------
// 元件描述
// ---------------------------------------------------------------------------
struct WireDesc {
    PropLayout layout;
    uint32_t block = 0;
    int i_east = -1, i_north = -1, i_south = -1, i_west = -1, i_power = -1;
};

struct SimpleDesc {  // 单布尔属性方块（红石灯 / 立地红石火把）
    PropLayout layout;
    uint32_t block = 0;
    int i_lit = -1;
};

struct TorchWallDesc {  // 墙火把：facing + lit
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_lit = -1;
    int d_north = -1, d_south = -1, d_west = -1, d_east = -1;
};

struct FaceDesc {  // 拉杆 / 按钮：face + facing + powered
    PropLayout layout;
    uint32_t block = 0;
    int i_face = -1, i_facing = -1, i_powered = -1;
    int d_floor = -1, d_wall = -1, d_ceiling = -1;
    int d_north = -1, d_south = -1, d_west = -1, d_east = -1;
    int release_ticks = 20;  // 按钮：stone=20 / wood=30（Blocks.java ButtonBlock 构造参数）
};

struct RepeaterDesc {  // 中继器：delay 1..4 / facing / locked / powered
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_delay = -1, i_locked = -1, i_powered = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};
};

struct ComparatorDesc {  // 比较器：facing / mode / powered
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_mode = -1, i_powered = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};
    int d_compare = -1, d_subtract = -1;
};

struct ObserverDesc {  // 观察者：facing(6 向) / powered
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_powered = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};
};

struct PistonDesc {  // 活塞/粘性活塞：facing(6 向) / extended
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_extended = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};
};

struct HopperDesc {  // 漏斗：facing(6 向) / enabled（enabled = !hasNeighborSignal）
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_enabled = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};
    int d_true = -1, d_false = -1;
};

struct PistonHeadDesc {  // 活塞头：facing / short / type
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_short = -1, i_type = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};
    int d_normal = -1, d_sticky = -1;
};

struct DaylightDesc {  // 阳光传感器（daylight_detector）：inverted + power(0..15)
    PropLayout layout;
    uint32_t block = 0;
    int i_inverted = -1, i_power = -1;
    int d_inv_true = -1, d_inv_false = -1;
};

struct PlateDesc {  // 压力板：powered(bool, 石/木) 或 power(0..15, 轻质/重质)
    PropLayout layout;
    uint32_t block = 0;
    bool weighted = false;
    int i_powered = -1, i_power = -1;
    int d_true = -1, d_false = -1;
    uint32_t max_weight = 15;
};

// round3：绊线（attached/disarmed/east/north/powered/south/west）与绊线钩（attached/facing/powered）
struct TripwireDesc {
    PropLayout layout;
    uint32_t block = 0;
    int i_attached = -1, i_disarmed = -1, i_east = -1, i_north = -1, i_powered = -1,
        i_south = -1, i_west = -1;
};

struct HookDesc {
    PropLayout layout;
    uint32_t block = 0;
    int i_attached = -1, i_facing = -1, i_powered = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};  // horizontal only
};

// 活塞 moving_piston：facing(6 向) + type(normal/sticky)
struct MovingPistonDesc {
    PropLayout layout;
    uint32_t block = 0;
    int i_facing = -1, i_type = -1;
    int d[6] = {-1, -1, -1, -1, -1, -1};
    int d_normal = -1, d_sticky = -1;
};

constexpr uint32_t kMaxButtons = 16;
constexpr uint32_t kButtonSlots = kMaxButtons * 2;
static_assert(kMaxButtons <= UINT8_MAX && (kButtonSlots & (kButtonSlots - 1)) == 0);
constexpr uint32_t kMaxSources = 64;
constexpr uint32_t kMaxPlates = 32;
constexpr uint32_t kMaxPlateTrack = 64;
constexpr int32_t kMaxEntities = 256;
constexpr uint32_t kMaxTorchToggles = 256;
constexpr uint32_t kMaxTripwireTrack = 64;
constexpr uint32_t kMaxAnim = 128;

// 四种氧化程度，含涂蜡对应物。只存注册表布局，开关记忆来自方块自身的 powered。
struct BulbDesc {
    PropLayout layout;
    int lit = -1, powered = -1;
};

struct World {
    bool ready = false;
    mc_chunk_store* store = nullptr;

    WireDesc wire;
    SimpleDesc lamp;
    std::array<BulbDesc, 8> bulbs{};
    uint8_t bulb_slot[kMetaBlocks] = {};  // 0 非铜灯，其余为 bulbs 下标 + 1。
    SimpleDesc torch;      // redstone_torch（立地，lit）
    TorchWallDesc wall_torch;
    FaceDesc lever;
    FaceDesc buttons[kMaxButtons];
    // 安装期构建，之后只读；0 表示空槽，其余为按钮下标 + 1，负载最多一半。
    uint8_t button_slots[kButtonSlots] = {};
    uint32_t button_count = 0;
    uint32_t powered_block = 0;  // redstone_block（PoweredBlock）
    RepeaterDesc repeater;
    ComparatorDesc comparator;
    bool comparator_insulator[kMetaBlocks] = {};  // FULL 支撑面但原版禁止隔块读取
    int64_t pump_tick = 0;
    ObserverDesc observer;
    PistonDesc piston;
    PistonDesc sticky_piston;
    PistonHeadDesc piston_head;
    HopperDesc hopper;
    DaylightDesc daylight;
    PlateDesc plates[kMaxPlates];
    uint32_t plate_count = 0;
    TripwireDesc tripwire;
    HookDesc hook;
    MovingPistonDesc moving;
    int32_t day_time = 0;  // 0..23999（由 mc_redstone_set_day_time 更新）
    uint32_t moving_piston_block = 0;
    uint32_t hopper_block = 0;
    uint32_t slime_block = 0, honey_block = 0;
    uint32_t unpushable[4] = {};  // obsidian / crying_obsidian / respawn_anchor / reinforced_deepslate
    uint8_t trapdoor_bits[256] = {};  // block index -> trapdoor（WireBlock.getConnectingSide 特判）
    bool meta_ok = false;
    uint32_t sources[kMaxSources] = {};
    uint32_t source_count = 0;

    mc_redstone_stats stats{};
};

World g;

// 只在安装期按注册表生成；比较器读数不是红石电源，不加入 g.sources。
// store 的状态域是 u16；-1 表示无状态读数，0 仍须覆盖普通红石输入。
std::array<int8_t, UINT16_MAX + 1u> g_state_analog;

int state_analog_signal(uint32_t state) {
    return state < g_state_analog.size() ? g_state_analog[state] : -1;
}

// ---------------------------------------------------------------------------
// round2 模块内静态表（只在 tick 线程访问；实体表由 set_entities 写、tick 读）
// ---------------------------------------------------------------------------
struct TorchToggle {
    int32_t x = 0, y = 0, z = 0;
    int64_t when = 0;
    bool used = false;
};
TorchToggle g_toggles[kMaxTorchToggles];
uint32_t g_toggle_cursor = 0;

struct PlateTrack {
    int32_t x = 0, y = 0, z = 0;
    bool used = false;
};
PlateTrack g_plate_track[kMaxPlateTrack];
PlateTrack g_tw_track[kMaxTripwireTrack];

// moving_piston 动画：坐标 → 2 tick 后的终态（tick 线程）。
struct AnimEntry {
    int32_t x = 0, y = 0, z = 0;
    uint32_t final_state = 0;
    int64_t due = 0;
    bool used = false;
};
AnimEntry g_anim[kMaxAnim];

struct EntityPos {
    double x = 0.0, y = 0.0, z = 0.0;
};
std::mutex g_entity_mu;
EntityPos g_entities[kMaxEntities];
int g_entity_count = 0;

// ---------------------------------------------------------------------------
// 小工具：安全读（越界坐标按 air，与 store 的契约同口径）
// ---------------------------------------------------------------------------
uint32_t get_state(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    if (store == nullptr) return 0u;
    if (x < std::numeric_limits<int32_t>::min() || x > std::numeric_limits<int32_t>::max() ||
        y < std::numeric_limits<int32_t>::min() || y > std::numeric_limits<int32_t>::max() ||
        z < std::numeric_limits<int32_t>::min() || z > std::numeric_limits<int32_t>::max()) {
        return 0u;
    }
    return mc_store_get(store, static_cast<int>(x), static_cast<int>(y), static_cast<int>(z));
}

inline uint32_t block_of(uint32_t state) { return mc_reg_block_of_state(state & 0xFFFFu); }

inline bool is_block(uint32_t state, uint32_t block) {
    return block != 0u && block_of(state) == block;
}

// ---------------------------------------------------------------------------
// 方块元数据（Paper 探针 build/redstone-oracle/block_meta.txt；默认 state 采样）
//   kDirBit: 0=DOWN 1=UP 2=NORTH 3=SOUTH 4=WEST 5=EAST（与 meta 位序一致）。
//   元数据 hash 校验失败时退回旧的 SOLID 近似（并在 probe 输出 meta=0），不装假语义。
// ---------------------------------------------------------------------------
constexpr uint8_t kDirBit[6] = {32u, 16u, 1u, 4u, 8u, 2u};

inline uint8_t meta_u8(char c) { return static_cast<uint8_t>(static_cast<unsigned char>(c)); }
inline uint8_t meta_full(uint32_t b) {
    return (g.meta_ok && b < kMetaBlocks) ? meta_u8(kMetaFull[b]) : 0u;
}
inline uint8_t meta_center(uint32_t b) {
    return (g.meta_ok && b < kMetaBlocks) ? meta_u8(kMetaCenter[b]) : 0u;
}
inline uint8_t meta_react(uint32_t b) {
    return (g.meta_ok && b < kMetaBlocks) ? meta_u8(kMetaReact[b]) : 0u;
}
inline bool meta_be(uint32_t b) {
    if (!g.meta_ok || b >= kMetaBlocks) return false;
    return ((meta_u8(kMetaBe[b >> 3]) >> (b & 7u)) & 1u) != 0u;
}
inline bool is_trapdoor_block(uint32_t b) {
    return b < 2048u && (g.trapdoor_bits[b >> 3] & (1u << (b & 7u))) != 0u;
}
inline bool is_trapdoor_state(uint32_t state) {
    return state != 0u && is_trapdoor_block(block_of(state));
}

inline const BulbDesc* bulb_for_block(uint32_t block) {
    const uint8_t slot = block < kMetaBlocks ? g.bulb_slot[block] : 0u;
    return slot == 0u ? nullptr : &g.bulbs[slot - 1u];
}

// vanilla isRedstoneConductor 的近似：默认 state 六面 FULL sturdy（≈ 全碰撞立方体）；
// 特判：活塞/粘性活塞、铜灯（Blocks.isRedstoneConductor=never）、TNT。
// 诚实边界：isRedstoneConductor(Blocks::never) 的其它个别方块未穷举，见 redstone.h 遗留 4。
inline bool is_conductor_state(uint32_t state) {
    if (state == 0u) return false;
    const uint32_t b = block_of(state);
    if (b == g.piston.block || b == g.sticky_piston.block || bulb_for_block(b)) return false;
    if (g.meta_ok) {
        static int32_t tnt = -2;
        if (tnt == -2) tnt = mc_reg_find_block("tnt");
        if (tnt >= 0 && b == static_cast<uint32_t>(tnt)) return false;
        return (b < kMetaBlocks ? meta_u8(kMetaFull[b]) : 0u) == 63u;
    }
    return (mc_reg_flags(b) & MC_REG_FLAG_SOLID) != 0u;
}

// vanilla isFaceSturdy(level,pos,dir)（SupportType.FULL）。
inline bool sturdy_full(uint32_t state, int dir) {
    if (state == 0u) return false;
    const uint32_t b = block_of(state);
    if (g.meta_ok) return (b < kMetaBlocks ? meta_u8(kMetaFull[b]) : 0u) & kDirBit[dir];
    return (mc_reg_flags(b) & MC_REG_FLAG_SOLID) != 0u;
}

// vanilla isFaceSturdy(..., SupportType.CENTER)（火把 canSupportCenter）。
inline bool sturdy_center(uint32_t state, int dir) {
    if (state == 0u) return false;
    const uint32_t b = block_of(state);
    if (g.meta_ok) return (b < kMetaBlocks ? meta_u8(kMetaCenter[b]) : 0u) & kDirBit[dir];
    return (mc_reg_flags(b) & MC_REG_FLAG_SOLID) != 0u;
}

// 兼容旧名（其余代码只用于 FULL sturdy 的"整方块"近似场景）。
inline bool face_sturdy_state(uint32_t state) { return sturdy_full(state, kUp); }

// wire 的 POWER（非红石线返回 -1）。
int wire_power(uint32_t state) {
    if (!is_block(state, g.wire.block)) return -1;
    return static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_power),
                                     state));
}

// ---------------------------------------------------------------------------
// 元件识别 + 属性解码
// ---------------------------------------------------------------------------
bool is_wire(uint32_t s) { return is_block(s, g.wire.block); }
bool is_lamp(uint32_t s) { return is_block(s, g.lamp.block); }
bool is_torch(uint32_t s) { return is_block(s, g.torch.block); }
bool is_wall_torch(uint32_t s) { return is_block(s, g.wall_torch.block); }
bool is_lever(uint32_t s) { return is_block(s, g.lever.block); }
bool is_powered_block(uint32_t s) { return s != 0u && block_of(s) == g.powered_block; }
bool is_repeater(uint32_t s) { return is_block(s, g.repeater.block); }
bool is_comparator(uint32_t s) { return is_block(s, g.comparator.block); }
bool is_observer(uint32_t s) { return is_block(s, g.observer.block); }
bool is_piston(uint32_t s) {
    return is_block(s, g.piston.block) || is_block(s, g.sticky_piston.block);
}
bool is_sticky_piston_block(uint32_t s) { return is_block(s, g.sticky_piston.block); }
bool is_hopper(uint32_t s) { return s != 0u && g.hopper.block != 0u && is_block(s, g.hopper.block); }
bool is_piston_base(uint32_t s) { return is_piston(s); }
bool is_piston_head(uint32_t s) { return is_block(s, g.piston_head.block); }
bool is_slime_or_honey(uint32_t s) { return is_block(s, g.slime_block) || is_block(s, g.honey_block); }

// ---- round2：阳光传感器 / 压力板 / 火把烧毁 / 实体辅助 ----
bool prop_true(const PropLayout& l, int i_prop, uint32_t state);  // 定义见下（布尔属性）

bool is_daylight(uint32_t s) {
    return g.daylight.block != 0u && is_block(s, g.daylight.block);
}

const PlateDesc* plate_of(uint32_t s) {
    if (s == 0u || g.plate_count == 0u) return nullptr;
    const uint32_t b = block_of(s);
    for (uint32_t i = 0; i < g.plate_count; ++i) {
        if (g.plates[i].block == b) return &g.plates[i];
    }
    return nullptr;
}

// 原版 DaylightDetector 依赖天空亮度与太阳角；本实现按任务约定的简化真实分段：
// day_time ∈ [0,12000] → power = round((1 - t/12000) * 15)（0=15, 6000=8, 12000=0）；
// [12000,24000) → 0。inverted 取 15 - power。该曲线是近似，不是逐 tick 原版光照采样。
int daylight_curve(int32_t day_time) {
    int32_t t = day_time % 24000;
    if (t < 0) t += 24000;
    if (t >= 12000) return 0;
    return (15 * (12000 - t) + 6000) / 12000;
}

uint32_t daylight_state(const DaylightDesc& d, uint32_t state, int32_t day_time) {
    const bool inverted = prop_true(d.layout, d.i_inverted, state);
    int p = daylight_curve(day_time);
    if (inverted) p = 15 - p;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < d.layout.pc; ++i) digits[i] = digit_of(d.layout, i, state);
    digits[static_cast<uint32_t>(d.i_power)] = static_cast<uint32_t>(p);
    return compose(d.layout, digits);
}

int daylight_power(uint32_t state) {
    return static_cast<int>(digit_of(g.daylight.layout, static_cast<uint32_t>(g.daylight.i_power),
                                     state));
}

int plate_signal_value(const PlateDesc& d, uint32_t state) {
    if (d.weighted) {
        return static_cast<int>(digit_of(d.layout, static_cast<uint32_t>(d.i_power), state));
    }
    return prop_true(d.layout, d.i_powered, state) ? 15 : 0;
}

uint32_t plate_set_signal(const PlateDesc& d, uint32_t state, int signal) {
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < d.layout.pc; ++i) digits[i] = digit_of(d.layout, i, state);
    if (d.weighted) {
        if (signal < 0) signal = 0;
        if (signal > 15) signal = 15;
        digits[static_cast<uint32_t>(d.i_power)] = static_cast<uint32_t>(signal);
    } else {
        digits[static_cast<uint32_t>(d.i_powered)] =
            static_cast<uint32_t>(signal > 0 ? d.d_true : d.d_false);
    }
    return compose(d.layout, digits);
}

void torch_toggles_prune(int64_t now) {
    for (uint32_t i = 0; i < kMaxTorchToggles; ++i) {
        TorchToggle& t = g_toggles[i];
        if (t.used && now - t.when > 60) t.used = false;
    }
}

// 记录一次 off 翻转（vanilla isToggledTooFrequently(..., logToggle=true)）：
// 追加 (pos, now) 后统计同一坐标的条目数，>=8 → true（烧毁）。
bool torch_toggle_record(int x, int y, int z, int64_t now) {
    for (uint32_t i = 0; i < kMaxTorchToggles; ++i) {
        if (!g_toggles[i].used) {
            g_toggles[i] = TorchToggle{x, y, z, now, true};
            break;
        }
        if (i + 1u == kMaxTorchToggles) {
            // 表满：环形覆盖最旧槽（极端情形；容量 256 次翻转 / 60 tick 足够）。
            g_toggles[g_toggle_cursor % kMaxTorchToggles] = TorchToggle{x, y, z, now, true};
            g_toggle_cursor = (g_toggle_cursor + 1u) % kMaxTorchToggles;
        }
    }
    int count = 0;
    for (uint32_t i = 0; i < kMaxTorchToggles; ++i) {
        const TorchToggle& t = g_toggles[i];
        if (t.used && t.x == x && t.y == y && t.z == z) ++count;
    }
    return count >= 8;
}

bool torch_toggled_too_frequently(int x, int y, int z) {
    int count = 0;
    for (uint32_t i = 0; i < kMaxTorchToggles; ++i) {
        const TorchToggle& t = g_toggles[i];
        if (t.used && t.x == x && t.y == y && t.z == z) ++count;
    }
    return count >= 8;
}

// 压力板实体判定（任务约定）：同格水平距块心 < 0.7、脚 y ∈ [块 y, 块 y+0.5)。
// 注：原版 TOUCH_AABB = 14/16 宽 × 4/16 高（按实体包围盒相交）；玩家半宽 0.3
// 使中心可偏离块心约 0.74，故 0.7 是对玩家行为合理的近似。
int entities_count_in_cell(int bx, int by, int bz) {
    std::lock_guard<std::mutex> guard(g_entity_mu);
    int count = 0;
    for (int i = 0; i < g_entity_count; ++i) {
        const EntityPos& e = g_entities[i];
        if (e.x > bx + 0.5 - 0.7 && e.x < bx + 0.5 + 0.7 &&
            e.z > bz + 0.5 - 0.7 && e.z < bz + 0.5 + 0.7 &&
            e.y >= by - 0.01 && e.y < by + 0.5) {
            ++count;
        }
    }
    return count;
}

int plate_desired_signal(const PlateDesc& d, int x, int y, int z) {
    const int n = entities_count_in_cell(x, y, z);
    if (n <= 0) return 0;
    if (!d.weighted) return 15;
    const int m = n < static_cast<int>(d.max_weight) ? n : static_cast<int>(d.max_weight);
    return (m * 15 + static_cast<int>(d.max_weight) - 1) / static_cast<int>(d.max_weight);
}

void plate_track_add(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxPlateTrack; ++i) {
        if (g_plate_track[i].used && g_plate_track[i].x == x && g_plate_track[i].y == y &&
            g_plate_track[i].z == z) {
            return;
        }
    }
    for (uint32_t i = 0; i < kMaxPlateTrack; ++i) {
        if (!g_plate_track[i].used) {
            g_plate_track[i] = PlateTrack{x, y, z, true};
            return;
        }
    }
}

// ---- round3：绊线/绊线钩/移动活塞 基础谓词与状态读写 ----
int dir_of_digits(const int d[6], const PropLayout& layout, int i_prop, uint32_t state);
uint32_t prop_with_bool(const PropLayout& l, int i_prop, uint32_t state, bool value);

bool is_tripwire(uint32_t s) { return g.tripwire.block != 0u && is_block(s, g.tripwire.block); }
bool is_hook(uint32_t s) { return g.hook.block != 0u && is_block(s, g.hook.block); }
bool is_moving_piston(uint32_t s) {
    return g.moving.block != 0u && is_block(s, g.moving.block);
}

bool tripwire_attached(uint32_t s) {
    return prop_true(g.tripwire.layout, g.tripwire.i_attached, s);
}
bool tripwire_powered(uint32_t s) {
    return prop_true(g.tripwire.layout, g.tripwire.i_powered, s);
}
bool tripwire_disarmed(uint32_t s) {
    return prop_true(g.tripwire.layout, g.tripwire.i_disarmed, s);
}
bool hook_attached(uint32_t s) { return prop_true(g.hook.layout, g.hook.i_attached, s); }
bool hook_powered(uint32_t s) { return prop_true(g.hook.layout, g.hook.i_powered, s); }
int hook_facing(uint32_t s) {
    return dir_of_digits(g.hook.d, g.hook.layout, g.hook.i_facing, s);
}

// 绊线/绊线钩布尔属性写入（prop 索引）。
uint32_t tw_bool(const PropLayout& l, int i_prop, uint32_t state, bool v) {
    return prop_with_bool(l, static_cast<uint32_t>(i_prop), state, v);
}

// 绊线钩 state：facing + attached + powered（保留其它位，现仅这 3 个属性）。
uint32_t hook_build(uint32_t state, int facing, bool attached, bool powered) {
    const PropLayout& l = g.hook.layout;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    if (g.hook.i_facing >= 0) {
        const int d = g.hook.d[facing];
        if (d >= 0) digits[static_cast<uint32_t>(g.hook.i_facing)] = static_cast<uint32_t>(d);
    }
    if (g.hook.i_attached >= 0) {
        const int t = value_digit(l, static_cast<uint32_t>(g.hook.i_attached), "true");
        const int f = value_digit(l, static_cast<uint32_t>(g.hook.i_attached), "false");
        if (t >= 0 && f >= 0) {
            digits[static_cast<uint32_t>(g.hook.i_attached)] =
                static_cast<uint32_t>(attached ? t : f);
        }
    }
    if (g.hook.i_powered >= 0) {
        const int t = value_digit(l, static_cast<uint32_t>(g.hook.i_powered), "true");
        const int f = value_digit(l, static_cast<uint32_t>(g.hook.i_powered), "false");
        if (t >= 0 && f >= 0) {
            digits[static_cast<uint32_t>(g.hook.i_powered)] =
                static_cast<uint32_t>(powered ? t : f);
        }
    }
    return compose(l, digits);
}

// moving_piston state：facing(6 向) + type(normal/sticky；dest 位置用 normal)。
uint32_t moving_piston_state(int facing, bool sticky) {
    const PropLayout& l = g.moving.layout;
    if (l.pc == 0u) return 0u;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = 0;  // 默认值：type=normal? 由下覆盖
    if (g.moving.i_facing >= 0) {
        const int d = g.moving.d[facing];
        if (d >= 0) digits[static_cast<uint32_t>(g.moving.i_facing)] = static_cast<uint32_t>(d);
    }
    if (g.moving.i_type >= 0) {
        const int t = sticky ? g.moving.d_sticky : g.moving.d_normal;
        if (t >= 0) digits[static_cast<uint32_t>(g.moving.i_type)] = static_cast<uint32_t>(t);
    }
    return compose(l, digits);
}

// 实体是否在绊线碰撞形状内（近似的 AABB 相交，玩家/生物脚坐标）：
//   attached: shape y∈[1/16, 2.5/16]（取 top=0.16）；未 attached: y∈[0, 8/16]（top=0.5）；
//   水平：线宽满格，实体半宽 0.3 → 中心 x∈(bx-0.3, bx+1.3) 即与方块相交。
int tripwire_entity_count(int bx, int by, int bz, bool attached) {
    std::lock_guard<std::mutex> guard(g_entity_mu);
    const double top = attached ? 0.16 : 0.5;
    int c = 0;
    for (int i = 0; i < g_entity_count; ++i) {
        const EntityPos& e = g_entities[i];
        if (e.x > bx - 0.3 && e.x < bx + 1.3 && e.z > bz - 0.3 && e.z < bz + 1.3 &&
            e.y >= by - 0.01 && e.y < by + top) {
            ++c;
        }
    }
    return c;
}

void tripwire_track_add(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxTripwireTrack; ++i) {
        if (g_tw_track[i].used && g_tw_track[i].x == x && g_tw_track[i].y == y &&
            g_tw_track[i].z == z) {
            return;
        }
    }
    for (uint32_t i = 0; i < kMaxTripwireTrack; ++i) {
        if (!g_tw_track[i].used) {
            g_tw_track[i] = PlateTrack{x, y, z, true};
            return;
        }
    }
}

const FaceDesc* button_of(uint32_t s) {
    const uint32_t block = block_of(s);
    uint32_t slot = block & (kButtonSlots - 1u);
    while (const uint8_t entry = g.button_slots[slot]) {
        const FaceDesc& button = g.buttons[entry - 1u];
        if (button.block == block) return &button;
        slot = (slot + 1u) & (kButtonSlots - 1u);
    }
    return nullptr;
}

int bool_digit(const PropLayout& l, int i_prop, const char* wanted, uint32_t state) {
    const int idx = value_digit(l, static_cast<uint32_t>(i_prop), wanted);
    if (idx < 0) return -1;
    return static_cast<int>(digit_of(l, static_cast<uint32_t>(i_prop), state)) == idx ? 1 : 0;
}

// 属性 lit/powered 的布尔值：value "true" 的 digit == 0（注册表 bool 值序 =
// [true, false]，与 mcdata state id 实测一致；见 tools/regigen 说明）。
bool prop_true(const PropLayout& l, int i_prop, uint32_t state) {
    const int t = value_digit(l, static_cast<uint32_t>(i_prop), "true");
    if (t < 0) return false;
    return static_cast<int>(digit_of(l, static_cast<uint32_t>(i_prop), state)) == t;
}

uint32_t prop_with_bool(const PropLayout& l, int i_prop, uint32_t state, bool value) {
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    const int t = value_digit(l, static_cast<uint32_t>(i_prop), "true");
    const int f = value_digit(l, static_cast<uint32_t>(i_prop), "false");
    if (t < 0 || f < 0) return state;  // 不自洽：不动（安装期已拒绝这种类型）
    digits[i_prop] = static_cast<uint32_t>(value ? t : f);
    return compose(l, digits);
}

// 拉杆/按钮的连接朝向：AttachFace → floor=UP / ceiling=DOWN / wall=FACING
// （FaceAttachedHorizontalDirectionalBlock.getConnectedDirection）。
int face_connected_dir(const FaceDesc& d, uint32_t state) {
    const int face = static_cast<int>(digit_of(d.layout, static_cast<uint32_t>(d.i_face), state));
    if (face == d.d_floor) return kUp;
    if (face == d.d_ceiling) return kDown;
    const int facing = static_cast<int>(digit_of(d.layout, static_cast<uint32_t>(d.i_facing), state));
    if (facing == d.d_north) return kNorth;
    if (facing == d.d_south) return kSouth;
    if (facing == d.d_west) return kWest;
    if (facing == d.d_east) return kEast;
    return -1;
}

int dir_of_digits(const int d[6], const PropLayout& layout, int i_prop, uint32_t state) {
    if (i_prop < 0) return -1;
    const int digit = static_cast<int>(digit_of(layout, static_cast<uint32_t>(i_prop), state));
    for (int dir = 0; dir < 6; ++dir) {
        if (d[dir] == digit) return dir;
    }
    return -1;
}

int wall_torch_facing_dir(uint32_t state) {
    const int facing = static_cast<int>(
        digit_of(g.wall_torch.layout, static_cast<uint32_t>(g.wall_torch.i_facing), state));
    if (facing == g.wall_torch.d_north) return kNorth;
    if (facing == g.wall_torch.d_south) return kSouth;
    if (facing == g.wall_torch.d_west) return kWest;
    if (facing == g.wall_torch.d_east) return kEast;
    return -1;
}

bool is_signal_source_block(uint32_t block) {
    // 含"红石线自身"？不：wire 在 should_connect_to 里先行判定。
    for (uint32_t i = 0; i < g.source_count; ++i) {
        if (g.sources[i] == block) return true;
    }
    return false;
}

// vanilla RedStoneWireBlock.shouldConnectTo(BlockState, Direction)：
//   wire → true；repeater → (facing==dir || facing==dir.getOpposite())；
//   observer → (facing==dir)；其它 → isSignalSource() && dir != null。
// 1-arg 版本（dir 缺省）：只有 wire 为 true。这里用 dir<0 表示"无方向"。
bool should_connect_to(uint32_t state, int dir) {
    if (state == 0u) return false;  // air
    const uint32_t b = block_of(state);
    if (b == g.wire.block) return true;
    if (b == g.repeater.block) {
        if (dir < 0) return false;
        const int f = dir_of_digits(g.repeater.d, g.repeater.layout, g.repeater.i_facing, state);
        return f >= 0 && (f == dir || f == opposite_dir(dir));
    }
    if (b == g.observer.block) {
        if (dir < 0) return false;
        const int f = dir_of_digits(g.observer.d, g.observer.layout, g.observer.i_facing, state);
        return f == dir;
    }
    if (dir < 0) return false;
    return is_signal_source_block(b);
}

// ---------------------------------------------------------------------------
// 红石线形状：RedStoneWireBlock.getConnectingSide（4-arg）
//   返回 RedstoneSide 的 digit（up/side/none）。
//   边界：canSurviveOn 用 SOLID 近似 isFaceSturdy(UP)；isFaceSturdy(dir) 同样用
//   SOLID 近似（全方块）。红石线是**不落地的悬空方块也照样工作**（本工程不校验
//   支撑，vanilla canSurvive 的支撑丢失未实现，见 redstone.h 否决 8）。
// ---------------------------------------------------------------------------
// vanilla RedStoneWireBlock.canSurviveOn：isFaceSturdy(UP) || state.is(HOPPER)
bool wire_can_survive_on(uint32_t support) {
    if (support == 0u) return false;
    return sturdy_full(support, kUp) || is_block(support, g.hopper_block);
}

int connecting_side(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, int dir,
                    bool above_open) {
    const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
    const uint32_t ns = get_state(store, nx, ny, nz);
    if (above_open) {
        // 上坡分支（getConnectingSide 4-arg）：flag = TrapDoor || canSurviveOn；
        // 上方是红石线时，邻块朝本侧的面 sturdy → UP，否则 SIDE。
        const bool flag = is_trapdoor_state(ns) || wire_can_survive_on(ns);
        if (flag && should_connect_to(get_state(store, nx, ny + 1, nz), -1)) {
            return sturdy_full(ns, opposite_dir(dir)) ? kSideUp : kSideSide;
        }
    }
    if (should_connect_to(ns, dir)) return kSideSide;
    if (!is_conductor_state(ns)) {
        const uint32_t below_ns = get_state(store, nx, ny - 1, nz);
        if (should_connect_to(below_ns, -1)) return kSideSide;
    }
    return kSideNone;
}

// RedStoneWireBlock.getConnectionState 的等价实现：
//   1) 以当前 state 为底（POWER 不影响形状），对四个水平方向：
//        - 已连接（stored digit != none）的侧保留（vanilla getMissingConnections
//          只补缺失侧）；
//        - 缺失侧用 getConnectingSide 计算补齐；
//   2) 若原 state 是 dot 且补齐后仍是 dot → 返回 dot（保持点状）；
//   3) vanilla 拐角补桩：无南北连接 → 东西补 SIDE；无东西连接 → 南北补 SIDE
//      （用补齐后的连接布尔量判断，且两个方向同时补）。
// 输出：side_digit[4]（顺序 north,south,west,east）。
// 返回 true = 形状算出来了。
bool wire_shape(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t cur_state,
                int out_side[4]) {
    if (g.wire.i_east < 0) return false;
    // 当前存储形状
    int cur[4];
    cur[0] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_north), cur_state));
    cur[1] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_south), cur_state));
    cur[2] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_west), cur_state));
    cur[3] = static_cast<int>(digit_of(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), cur_state));
    const bool was_dot = cur[0] == kSideNone && cur[1] == kSideNone && cur[2] == kSideNone &&
                         cur[3] == kSideNone;
    const bool above_open = !is_conductor_state(get_state(store, x, y + 1, z));
    // getConnectionState 从 defaultBlockState（全 none）重新推导四侧；已连接侧仅在
    // updateShape 的"连接性未变且非 cross"分支保留（由规则入口的快速路径近似）。
    for (int i = 0; i < 4; ++i) {
        cur[i] = connecting_side(store, x, y, z, kHoriz[i], above_open);
    }
    const bool is_dot = cur[0] == kSideNone && cur[1] == kSideNone && cur[2] == kSideNone &&
                        cur[3] == kSideNone;
    if (was_dot && is_dot) {
        for (int i = 0; i < 4; ++i) out_side[i] = kSideNone;
        return true;
    }
    // 拐角补桩（RedStoneWireBlock.getConnectionState 末尾）
    const bool n_c = cur[0] != kSideNone;
    const bool s_c = cur[1] != kSideNone;
    const bool w_c = cur[2] != kSideNone;
    const bool e_c = cur[3] != kSideNone;
    const bool ns_missing = (!n_c && !s_c);
    const bool ew_missing = (!e_c && !w_c);
    if (!w_c && ns_missing) cur[2] = kSideSide;
    if (!e_c && ns_missing) cur[3] = kSideSide;
    if (!n_c && ew_missing) cur[0] = kSideSide;
    if (!s_c && ew_missing) cur[1] = kSideSide;
    for (int i = 0; i < 4; ++i) out_side[i] = cur[i];
    return true;
}

uint32_t wire_state_from_shape(int side[4], int power) {
    uint32_t digits[kMaxProps] = {};
    const PropLayout& l = g.wire.layout;
    digits[static_cast<uint32_t>(g.wire.i_north)] = static_cast<uint32_t>(side[0]);
    digits[static_cast<uint32_t>(g.wire.i_south)] = static_cast<uint32_t>(side[1]);
    digits[static_cast<uint32_t>(g.wire.i_west)] = static_cast<uint32_t>(side[2]);
    digits[static_cast<uint32_t>(g.wire.i_east)] = static_cast<uint32_t>(side[3]);
    digits[static_cast<uint32_t>(g.wire.i_power)] = static_cast<uint32_t>(power);
    return compose(l, digits);
}

// ---------------------------------------------------------------------------
// 信号求值层（逐条对齐 SignalGetter / 各方块 getSignal / getDirectSignal）
//
//  allow_wire 对应 vanilla RedStoneWireBlock.shouldSignal 这个"开关"：
//    - 计算红石线自身功率时（getBlockSignal → Level.getBestNeighborSignal）vanilla
//      把 shouldSignal 置 false，此时**任何红石线**的 getSignal/getDirectSignal 都
//      返回 0（所以"线→线"只能走 getIncomingWireSignal 的衰减路径）；
//    - 其它查询（灯/方块）shouldSignal 为 true。
// ---------------------------------------------------------------------------
int weak_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state,
                int dir, bool allow_wire);

// 新元件朝向/输出访问器（中继器/比较器/观察者；定义见下方"元件状态机辅助"）。
int repeater_facing(uint32_t s);
int comparator_facing(uint32_t s);
bool repeater_locked(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state);
int observer_facing(uint32_t s);
bool repeater_powered(uint32_t s);
bool comparator_powered(uint32_t s);
bool observer_powered(uint32_t s);
int comparator_output_cached(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                             uint32_t state);
int diode_signal_toward(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                        uint32_t state, int dir);

// 红石线 getSignal：DOWN → 0；UP → power；水平方向仅该侧连接时给 power。
int wire_signal(uint32_t state, mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                int dir, bool allow_wire) {
    if (!allow_wire) return 0;
    if (!is_wire(state)) return 0;
    if (dir == kDown) return 0;
    const int power = wire_power(state);
    if (power <= 0) return 0;
    if (dir == kUp) return power;
    int side[4];
    if (!wire_shape(store, x, y, z, state, side)) return 0;
    // PROPERTY_BY_DIRECTION.get(direction.getOpposite())：查询侧是 dir 的反侧
    int prop_dir = opposite_dir(dir);
    int idx = -1;
    if (prop_dir == kNorth) idx = 0;
    else if (prop_dir == kSouth) idx = 1;
    else if (prop_dir == kWest) idx = 2;
    else if (prop_dir == kEast) idx = 3;
    if (idx < 0) return 0;
    return side[idx] != kSideNone ? power : 0;
}

int weak_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state,
                int dir, bool allow_wire) {
    if (state == 0u) return 0;
    const uint32_t b = block_of(state);
    if (b == g.wire.block) return wire_signal(state, store, x, y, z, dir, allow_wire);
    if (b == g.lever.block) {
        return prop_true(g.lever.layout, g.lever.i_powered, state) ? 15 : 0;
    }
    if (const FaceDesc* btn = button_of(state)) {
        return prop_true(btn->layout, btn->i_powered, state) ? 15 : 0;
    }
    if (b == g.torch.block) {
        return (prop_true(g.torch.layout, g.torch.i_lit, state) && dir != kUp) ? 15 : 0;
    }
    if (b == g.wall_torch.block) {
        const bool lit = prop_true(g.wall_torch.layout, g.wall_torch.i_lit, state);
        const int facing = wall_torch_facing_dir(state);
        return (lit && dir != facing) ? 15 : 0;
    }
    if (b == g.powered_block) return 15;
    if (b == g.repeater.block) {
        // DiodeBlock.getSignal：powered && FACING == side → 15（side = 查询块→本块方向）。
        return (repeater_powered(state) && repeater_facing(state) == dir) ? 15 : 0;
    }
    if (b == g.comparator.block) {
        return (comparator_powered(state) && comparator_facing(state) == dir)
                   ? comparator_output_cached(store, x, y, z, state)
                   : 0;
    }
    if (b == g.observer.block) {
        // ObserverBlock.getSignal：powered && FACING == side → 15。
        return (observer_powered(state) && observer_facing(state) == dir) ? 15 : 0;
    }
    if (is_daylight(state)) {
        // DaylightDetectorBlock.getSignal：state POWER（与方向无关）。
        return daylight_power(state);
    }
    if (const PlateDesc* plate = plate_of(state)) {
        // BasePressurePlateBlock.getSignal：getSignalForState（与方向无关）。
        return plate_signal_value(*plate, state);
    }
    if (is_hook(state)) {
        // TripWireHookBlock.getSignal：POWERED ? 15 : 0（与方向无关）。
        return hook_powered(state) ? 15 : 0;
    }
    // 仍未实现的信号源（探测铁轨/标靶/避雷针/陷阱箱 analog 由比较器处理等）：返回 0。
    return 0;
}

// getDirectSignal（强信号）
int direct_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state,
                  int dir, bool allow_wire) {
    if (state == 0u) return 0;
    const uint32_t b = block_of(state);
    if (b == g.wire.block) return wire_signal(state, store, x, y, z, dir, allow_wire);
    if (b == g.lever.block) {
        return (prop_true(g.lever.layout, g.lever.i_powered, state) &&
                face_connected_dir(g.lever, state) == dir)
                   ? 15
                   : 0;
    }
    if (const FaceDesc* btn = button_of(state)) {
        return (prop_true(btn->layout, btn->i_powered, state) &&
                face_connected_dir(*btn, state) == dir)
                   ? 15
                   : 0;
    }
    if (b == g.torch.block) {
        // RedstoneTorchBlock.getDirectSignal：只有 DOWN 方向给 getSignal(DOWN)
        return (dir == kDown && prop_true(g.torch.layout, g.torch.i_lit, state)) ? 15 : 0;
    }
    if (b == g.wall_torch.block) {
        // 继承 RedstoneTorchBlock.getDirectSignal（墙火把未覆写）：同样只有 DOWN
        return (dir == kDown && prop_true(g.wall_torch.layout, g.wall_torch.i_lit, state)) ? 15
                                                                                          : 0;
    }
    if (b == g.repeater.block || b == g.comparator.block || b == g.observer.block) {
        // DiodeBlock.getDirectSignal = getSignal；ObserverBlock.getDirectSignal = getSignal。
        return weak_signal(store, x, y, z, state, dir, allow_wire);
    }
    if (const PlateDesc* plate = plate_of(state)) {
        // BasePressurePlateBlock.getDirectSignal：side == UP → getSignalForState，其余 0。
        return dir == kUp ? plate_signal_value(*plate, state) : 0;
    }
    if (is_hook(state)) {
        // TripWireHookBlock.getDirectSignal：POWERED && FACING == side → 15。
        return (hook_powered(state) && hook_facing(state) == dir) ? 15 : 0;
    }
    // 红石块（PoweredBlock）只覆写 getSignal；阳光传感器/标靶等未覆写
    // getDirectSignal（Block 默认 0）。红石块之外不再猜测。
    return 0;
}

// SignalGetter.getDirectSignalTo(pos)：6 邻居的强信号取 max。
int direct_signal_to(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, bool allow_wire) {
    int best = 0;
    for (int di = 0; di < kDirCount; ++di) {
        const int dir = kDirOrder[di];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        const uint32_t ns = get_state(store, nx, ny, nz);
        const int s = direct_signal(store, nx, ny, nz, ns, dir, allow_wire);
        if (s > best) best = s;
    }
    return best;
}

// SignalGetter.getSignal(pos, dir)：方块弱信号；若该方块是 redstone conductor，
// 再叠加 getDirectSignalTo(pos)（强信号穿导体）。
int level_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, int dir,
                 bool allow_wire) {
    const uint32_t state = get_state(store, x, y, z);
    int s = weak_signal(store, x, y, z, state, dir, allow_wire);
    if (is_conductor_state(state)) {
        const int direct = direct_signal_to(store, x, y, z, allow_wire);
        if (direct > s) s = direct;
    }
    return s;
}

// SignalGetter.getBestNeighborSignal：15 短路。
int best_neighbor_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                         bool allow_wire) {
    int best = 0;
    for (int di = 0; di < kDirCount; ++di) {
        const int dir = kDirOrder[di];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        const int s = level_signal(store, nx, ny, nz, dir, allow_wire);
        if (s >= 15) return 15;
        if (s > best) best = s;
    }
    return best;
}

bool has_neighbor_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    for (int di = 0; di < kDirCount; ++di) {
        const int dir = kDirOrder[di];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        if (level_signal(store, nx, ny, nz, dir, /*allow_wire=*/true) > 0) return true;
    }
    return false;
}

// RedstoneWireEvaluator.getIncomingWireSignal：四个水平邻居的红石线 POWER 的
// "上坡/下坡可见性"取 max，再 max(0, max-1)。
int incoming_wire_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    const bool above_open = !is_conductor_state(get_state(store, x, y + 1, z));
    int best = 0;
    for (int i = 0; i < 4; ++i) {
        const int dir = kHoriz[i];
        const int64_t nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        const uint32_t ns = get_state(store, nx, ny, nz);
        int p = wire_power(ns);
        if (p > best) best = p;
        if (is_conductor_state(ns)) {
            if (above_open) {
                p = wire_power(get_state(store, nx, ny + 1, nz));
                if (p > best) best = p;
            }
        } else {
            p = wire_power(get_state(store, nx, ny - 1, nz));
            if (p > best) best = p;
        }
    }
    const int decayed = best - 1;
    return decayed > 0 ? decayed : 0;
}

// DefaultRedstoneWireEvaluator.calculateTargetStrength
int wire_target_strength(mc_chunk_store* store, int64_t x, int64_t y, int64_t z) {
    const int block_signal = best_neighbor_signal(store, x, y, z, /*allow_wire=*/false);
    if (block_signal >= 15) return 15;
    const int incoming = incoming_wire_signal(store, x, y, z);
    return block_signal > incoming ? block_signal : incoming;
}

// ===========================================================================
//  新元件辅助：朝向/供电/比较器输出缓存/二极管输入/活塞计划
// ===========================================================================
int repeater_facing(uint32_t s) {
    return dir_of_digits(g.repeater.d, g.repeater.layout, g.repeater.i_facing, s);
}
int comparator_facing(uint32_t s) {
    return dir_of_digits(g.comparator.d, g.comparator.layout, g.comparator.i_facing, s);
}
int observer_facing(uint32_t s) {
    return dir_of_digits(g.observer.d, g.observer.layout, g.observer.i_facing, s);
}
bool repeater_powered(uint32_t s) {
    return prop_true(g.repeater.layout, g.repeater.i_powered, s);
}
bool comparator_powered(uint32_t s) {
    return prop_true(g.comparator.layout, g.comparator.i_powered, s);
}
bool observer_powered(uint32_t s) {
    return prop_true(g.observer.layout, g.observer.i_powered, s);
}

// 顺时针/逆时针（水平方向；对应 Direction.getClockWise / getCounterClockWise）：
//   N(2)->E(5), E(5)->S(3), S(3)->W(4), W(4)->N(2)
inline int cw_dir(int d) {
    switch (d) {
        case kNorth: return kEast;
        case kEast: return kSouth;
        case kSouth: return kWest;
        case kWest: return kNorth;
        default: return -1;
    }
}
inline int ccw_dir(int d) {
    switch (d) {
        case kNorth: return kWest;
        case kWest: return kSouth;
        case kSouth: return kEast;
        case kEast: return kNorth;
        default: return -1;
    }
}

// ---- 比较器输出信号缓存（原版存在 ComparatorBlockEntity；本工程 state-only + 进程内表）----
// 开放寻址；表满/未命中时由调用方按输入即时重算（见 comparator_output_cached）。
constexpr uint32_t kCompTableSize = 4096u;  // 2 的幂
struct CompSlot {
    int32_t x = 0, y = 0, z = 0;
    int16_t out = -1;  // -1 = 空/无效
    uint16_t pad = 0;
};
CompSlot g_comp[kCompTableSize];

inline uint32_t coord_hash(int x, int y, int z) {
    uint32_t h = 0x811C9DC5u;
    h = (h ^ static_cast<uint32_t>(x)) * 0x01000193u;
    h = (h ^ static_cast<uint32_t>(y)) * 0x01000193u;
    h = (h ^ static_cast<uint32_t>(z)) * 0x01000193u;
    h ^= h >> 15;
    h *= 0x2C1B3C6Du;
    h ^= h >> 12;
    return h;
}
int comp_cache_get(int x, int y, int z) {
    uint32_t idx = coord_hash(x, y, z) & (kCompTableSize - 1u);
    for (uint32_t probe = 0; probe < kCompTableSize; ++probe) {
        const CompSlot& slot = g_comp[idx];
        if (slot.out < 0) return -1;
        if (slot.x == x && slot.y == y && slot.z == z) return slot.out;
        idx = (idx + 1u) & (kCompTableSize - 1u);
    }
    return -1;
}
void comp_cache_set(int x, int y, int z, int out) {
    uint32_t idx = coord_hash(x, y, z) & (kCompTableSize - 1u);
    for (uint32_t probe = 0; probe < kCompTableSize; ++probe) {
        CompSlot& slot = g_comp[idx];
        if (slot.out < 0 || (slot.x == x && slot.y == y && slot.z == z)) {
            slot.x = x;
            slot.y = y;
            slot.z = z;
            slot.out = static_cast<int16_t>(out);
            return;
        }
        idx = (idx + 1u) & (kCompTableSize - 1u);
    }
    // 表满（>4096 个比较器）：覆盖哈希首槽，调用方仍有即时重算兜底。
    CompSlot& slot = g_comp[coord_hash(x, y, z) & (kCompTableSize - 1u)];
    slot.x = x;
    slot.y = y;
    slot.z = z;
    slot.out = static_cast<int16_t>(out);
}
void comp_cache_forget(int x, int y, int z) {
    uint32_t idx = coord_hash(x, y, z) & (kCompTableSize - 1u);
    for (uint32_t probe = 0; probe < kCompTableSize; ++probe) {
        CompSlot& slot = g_comp[idx];
        if (slot.out < 0) return;
        if (slot.x == x && slot.y == y && slot.z == z) {
            slot.out = -1;  // 墓碑：不破坏后续探测链（开放寻址查找遇 -1 会提前停，故不真正删除，
                            // 仅置 -1 有风险 → 保守起见改为 0 输出并保留键）。
            slot.out = 0;
            return;
        }
        idx = (idx + 1u) & (kCompTableSize - 1u);
    }
}

// 容器读数所需物品最大堆叠：非 64 物品表（reference/mcdata/items.json 生成）。
int item_max_stack(const char* id) {
    if (id == nullptr) return 64;
    if (std::strncmp(id, "minecraft:", 10) == 0) id += 10;
    uint64_t h = 0xCBF29CE484222325ULL;
    for (const unsigned char* p = reinterpret_cast<const unsigned char*>(id); *p; ++p) {
        h = (h ^ *p) * 0x100000001B3ULL;
    }
    uint32_t lo = 0, hi = kItemNon64Count;
    while (lo < hi) {
        const uint32_t mid = lo + (hi - lo) / 2u;
        if (kItemNon64Hash[mid] < h) lo = mid + 1u;
        else hi = mid;
    }
    if (lo < kItemNon64Count && kItemNon64Hash[lo] == h) return kItemNon64Size[lo];
    return 64;
}

// AbstractContainerMenu.getRedstoneSignalFromContainer（含 1.21.11 公式）：
//   f = Σ count/min(64, itemMaxStack)；floor(f / slot_count * 14) + (f > 0 ? 1 : 0)
int container_analog_signal(mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    const mc::containers::Kind kind = mc::containers::kind_of_state(state);
    if (kind == mc::containers::Kind::none) return -1;  // 无 analog 输出语义
    mc::containers::Snapshot snap;
    const auto st = mc::containers::read(store, {x, y, z}, kind, snap);
    if (st != mc::containers::Status::ok || snap.slot_count <= 0) return 0;  // 空/无 BE → 0
    float f = 0.0F;
    for (int i = 0; i < snap.slot_count && i < mc::containers::kMaxSlots; ++i) {
        const mc::containers::Stack& stack = snap.slots[static_cast<std::size_t>(i)];
        if (stack.count <= 0) continue;
        const int max_stack = std::min(64, item_max_stack(stack.id.c_str()));
        if (max_stack <= 0) continue;
        f += static_cast<float>(std::min(stack.count, max_stack)) / static_cast<float>(max_stack);
    }
    if (f <= 0.0F) return 0;
    const int sig = static_cast<int>(f / static_cast<float>(snap.slot_count) * 14.0F) + 1;
    return sig > 15 ? 15 : sig;
}

// ---- 二极管输入/侧输入（DiodeBlock.getInputSignal / getAlternateSignal / getControlInputSignal）----
int diode_input_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, int facing) {
    if (facing < 0) return 0;
    // DiodeBlock.getInputSignal (Paper 1.21.11, decompiled DiodeBlock.java:134-136):
    //   Direction direction = state.getValue(FACING);
    //   BlockPos blockPos = pos.relative(direction);
    //   level.getSignal(blockPos, direction);
    // i.e. in 1.21.11 `facing` names the INPUT side: the source is at pos.relative(FACING)
    // and the output is emitted toward the opposite side (getSignal returns 15 when
    // FACING == side).  Verified against the real Paper oracle:
    // build/redstone-oracle/scenario-direction.txt (facing=west + lever west -> powered;
    // facing=east + lever west -> stays unpowered).
    const int64_t nx = x + kDx[facing], ny = y + kDy[facing], nz = z + kDz[facing];
    const uint32_t ns = get_state(store, nx, ny, nz);
    int signal = level_signal(store, nx, ny, nz, facing, /*allow_wire=*/true);
    if (signal >= 15) return signal;
    if (is_wire(ns)) {
        const int p = wire_power(ns);
        if (p > signal) signal = p;
    }
    return signal;
}

// SignalGetter.getControlInputSignal(pos, dir, diodesOnly)。
int control_input_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, int dir,
                         bool diodes_only) {
    const uint32_t s = get_state(store, x, y, z);
    if (s == 0u) return 0;
    if (diodes_only) {
        if (!is_repeater(s) && !is_comparator(s)) return 0;
        return diode_signal_toward(store, x, y, z, s, dir);
    }
    if (is_powered_block(s)) return 15;
    if (is_wire(s)) return wire_power(s);
    if (is_signal_source_block(block_of(s))) {
        return direct_signal(store, x, y, z, s, dir, /*allow_wire=*/true);
    }
    return 0;
}

// DiodeBlock.getAlternateSignal：facing 的顺/逆时针两侧 getControlInputSignal 取 max。
int diode_alternate_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, int facing,
                           bool diodes_only) {
    if (facing < 0) return 0;
    const int cw = cw_dir(facing);
    const int ccw = ccw_dir(facing);
    int best = 0;
    if (cw >= 0) {
        const int s = control_input_signal(store, x + kDx[cw], y + kDy[cw], z + kDz[cw], cw,
                                           diodes_only);
        if (s > best) best = s;
    }
    if (ccw >= 0) {
        const int s = control_input_signal(store, x + kDx[ccw], y + kDy[ccw], z + kDz[ccw], ccw,
                                           diodes_only);
        if (s > best) best = s;
    }
    return best;
}

int analog_signal(mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    const int signal = state_analog_signal(state);
    return signal >= 0 ? signal : container_analog_signal(store, x, y, z, state);
}

bool comparator_conductor(uint32_t state) {
    const uint32_t block = block_of(state);
    return !(block < kMetaBlocks && g.comparator_insulator[block]) && is_conductor_state(state);
}

// 比较器输入（ComparatorBlock.getInputSignal）：先普通输入；back 方块的 analog 输出优先；
// back 为导体且普通输入 <15 时，再取 back 后方一格（第 2 格）的 analog 输出（物品展示框未接）。
int comparator_input_signal(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                            int facing) {
    if (facing < 0) return 0;
    int i = diode_input_signal(store, x, y, z, facing);
    const int64_t bx = x + kDx[facing], by = y + kDy[facing], bz = z + kDz[facing];
    const uint32_t bs = get_state(store, bx, by, bz);
    const int analog = analog_signal(store, static_cast<int>(bx), static_cast<int>(by),
                                     static_cast<int>(bz), bs);
    if (analog >= 0) return analog;
    if (i < 15 && comparator_conductor(bs)) {
        const int64_t cx = bx + kDx[facing], cy = by + kDy[facing], cz = bz + kDz[facing];
        const uint32_t cs = get_state(store, cx, cy, cz);
        const int analog2 = analog_signal(store, static_cast<int>(cx), static_cast<int>(cy),
                                          static_cast<int>(cz), cs);
        if (analog2 >= 0) i = analog2;
    }
    return i;
}

// ComparatorBlock.calculateOutputSignal（纯输入函数；不含 BlockEntity 缓存）。
int comparator_calculate_output(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                                uint32_t state) {
    const int facing = comparator_facing(state);
    if (facing < 0) return 0;
    const int input = comparator_input_signal(store, x, y, z, facing);
    if (input <= 0) return 0;
    const int alt = diode_alternate_signal(store, x, y, z, facing, /*diodes_only=*/false);
    if (alt > input) return 0;
    const int mode_digit = static_cast<int>(
        digit_of(g.comparator.layout, static_cast<uint32_t>(g.comparator.i_mode), state));
    return mode_digit == g.comparator.d_subtract ? input - alt : input;
}

// ComparatorBlock.getOutputSignal：有缓存用缓存（= BlockEntity 输出信号）；无缓存按输入即时
// 重算（读档/首次），带递归深度保护（比较器成环时防栈溢出）。
int comparator_output_cached(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                             uint32_t state) {
    if (!comparator_powered(state)) return 0;
    const int cached = comp_cache_get(static_cast<int>(x), static_cast<int>(y), static_cast<int>(z));
    if (cached >= 0) return cached;
    static thread_local int depth = 0;
    if (depth >= 8) return 0;
    ++depth;
    const int out = comparator_calculate_output(store, x, y, z, state);
    --depth;
    return out;
}

// DiodeBlock.getSignal/getDirectSignal：powered && FACING == side → 输出值。
int diode_signal_toward(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state,
                        int dir) {
    if (is_repeater(state)) {
        return (repeater_powered(state) && repeater_facing(state) == dir) ? 15 : 0;
    }
    if (is_comparator(state)) {
        return (comparator_powered(state) && comparator_facing(state) == dir)
                   ? comparator_output_cached(store, x, y, z, state)
                   : 0;
    }
    return 0;
}

// 中继器锁定（RepeaterBlock.isLocked：sideInputDiodesOnly=true）。
bool repeater_locked(mc_chunk_store* store, int64_t x, int64_t y, int64_t z, uint32_t state) {
    const int facing = repeater_facing(state);
    if (facing < 0) return false;
    return diode_alternate_signal(store, x, y, z, facing, /*diodes_only=*/true) > 0;
}

// 中继器 shouldTurnOn（DiodeBlock.shouldTurnOn：getInputSignal > 0）。
bool repeater_should_turn_on(mc_chunk_store* store, int64_t x, int64_t y, int64_t z,
                             uint32_t state) {
    const int facing = repeater_facing(state);
    return facing >= 0 && diode_input_signal(store, x, y, z, facing) > 0;
}

// 中继器 delay = 属性 digit + 1（1..4 红石刻），tick 延迟 = delay * 2。
int repeater_delay_ticks(uint32_t state) {
    if (g.repeater.i_delay < 0) return 2;
    return static_cast<int>(digit_of(g.repeater.layout, static_cast<uint32_t>(g.repeater.i_delay),
                                     state)) + 1;
}
uint32_t repeater_set(uint32_t state, int locked, int powered, int delay) {
    const PropLayout& l = g.repeater.layout;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    if (g.repeater.i_locked >= 0) {
        const int t = value_digit(l, static_cast<uint32_t>(g.repeater.i_locked), "true");
        const int f = value_digit(l, static_cast<uint32_t>(g.repeater.i_locked), "false");
        if (t >= 0 && f >= 0) digits[static_cast<uint32_t>(g.repeater.i_locked)] = static_cast<uint32_t>(locked ? t : f);
    }
    if (g.repeater.i_powered >= 0) {
        const int t = value_digit(l, static_cast<uint32_t>(g.repeater.i_powered), "true");
        const int f = value_digit(l, static_cast<uint32_t>(g.repeater.i_powered), "false");
        if (t >= 0 && f >= 0) digits[static_cast<uint32_t>(g.repeater.i_powered)] = static_cast<uint32_t>(powered ? t : f);
    }
    if (g.repeater.i_delay >= 0 && delay >= 1 && delay <= 4) {
        digits[static_cast<uint32_t>(g.repeater.i_delay)] = static_cast<uint32_t>(delay - 1);
    }
    return compose(l, digits);
}
// 漏斗 enabled 属性写入（HopperBlock.checkPoweredState：enabled = !hasNeighborSignal）。
uint32_t hopper_set_enabled(uint32_t state, bool enabled) {
    const PropLayout& l = g.hopper.layout;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    const int d = enabled ? g.hopper.d_true : g.hopper.d_false;
    if (g.hopper.i_enabled >= 0 && d >= 0) {
        digits[static_cast<uint32_t>(g.hopper.i_enabled)] = static_cast<uint32_t>(d);
    }
    return compose(l, digits);
}

uint32_t comparator_set_mode(uint32_t state, int mode_digit) {
    const PropLayout& l = g.comparator.layout;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    if (g.comparator.i_mode >= 0) digits[static_cast<uint32_t>(g.comparator.i_mode)] = static_cast<uint32_t>(mode_digit);
    return compose(l, digits);
}

// ---------------------------------------------------------------------------
// 延迟刻辅助（关断复核 dedupe 表；只在 tick 线程访问）
// ---------------------------------------------------------------------------
constexpr uint32_t kMaxLampPending = 64;

struct LampPending {
    int x = 0, y = 0, z = 0;
    int64_t due = 0;
    bool used = false;
};
LampPending g_lamp_pending[kMaxLampPending];

void lamp_pending_prune(int64_t now) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        if (g_lamp_pending[i].used && g_lamp_pending[i].due < now) g_lamp_pending[i].used = false;
    }
}

bool lamp_pending_contains(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        const LampPending& p = g_lamp_pending[i];
        if (p.used && p.x == x && p.y == y && p.z == z) return true;
    }
    return false;
}

bool lamp_pending_add(int x, int y, int z, int64_t due) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        if (!g_lamp_pending[i].used) {
            g_lamp_pending[i].used = true;
            g_lamp_pending[i].x = x;
            g_lamp_pending[i].y = y;
            g_lamp_pending[i].z = z;
            g_lamp_pending[i].due = due;
            return true;
        }
    }
    return false;
}

void lamp_pending_remove(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxLampPending; ++i) {
        LampPending& p = g_lamp_pending[i];
        if (p.used && p.x == x && p.y == y && p.z == z) p.used = false;
    }
}

// ---------------------------------------------------------------------------
// 元件状态机辅助：活塞计划表 / 观察者 front 缓存 / 已知活塞表 / 活塞 resolver
// ---------------------------------------------------------------------------
int64_t current_tick64() {
    int has = 0;
    const uint64_t t = mc_world_updates_current_tick(&has);
    return has ? static_cast<int64_t>(t) : 0;
}

// 诊断开关（默认关闭、零输出）：MCCHAJIAN_REDSTONE_DBG=1 时打印活塞计划/延迟刻轨迹。
bool redstone_dbg() {
    static const bool on = [] {
        const char* v = std::getenv("MCCHAJIAN_REDSTONE_DBG");
        return v != nullptr && v[0] != '\0' && std::strcmp(v, "0") != 0;
    }();
    return on;
}

// moving_piston 动画开关：默认开启（对齐 Paper oracle：扩展/收回后 base/head/推动目标
// 先写 moving_piston，2 tick 后落终态）。MCCHAJIAN_PISTON_ANIM=0 时退回旧的即时结算
// （同 tick 写终态；仅用于对照旧时序，不改变终态）。
bool piston_anim_enabled() {
    static const bool on = [] {
        const char* v = std::getenv("MCCHAJIAN_PISTON_ANIM");
        if (v == nullptr) return true;
        return !(v[0] == '0' || v[0] == '\0' || std::strcmp(v, "false") == 0);
    }();
    return on;
}

// moving_piston 动画表：记录 (x,y,z) 的终态与到期 tick；终态由 PISTON_ANIM_FINAL 刻写回。
bool anim_record(int x, int y, int z, uint32_t final_state, int64_t due) {
    for (uint32_t i = 0; i < kMaxAnim; ++i) {
        AnimEntry& e = g_anim[i];
        if (e.used && e.x == x && e.y == y && e.z == z) {
            e.final_state = final_state;
            e.due = due;
            return true;
        }
    }
    for (uint32_t i = 0; i < kMaxAnim; ++i) {
        AnimEntry& e = g_anim[i];
        if (!e.used) {
            e = AnimEntry{x, y, z, final_state, due, true};
            return true;
        }
    }
    return false;
}

int anim_free_slots() {
    int free = 0;
    for (uint32_t i = 0; i < kMaxAnim; ++i) {
        if (!g_anim[i].used) ++free;
    }
    return free;
}

bool anim_take(int x, int y, int z, int64_t now, uint32_t* final_state) {
    for (uint32_t i = 0; i < kMaxAnim; ++i) {
        AnimEntry& e = g_anim[i];
        if (e.used && e.x == x && e.y == y && e.z == z && e.due <= now) {
            if (final_state != nullptr) *final_state = e.final_state;
            e.used = false;
            return true;
        }
    }
    return false;
}

void anim_forget(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxAnim; ++i) {
        AnimEntry& e = g_anim[i];
        if (e.used && e.x == x && e.y == y && e.z == z) e.used = false;
    }
}

// 中继器延迟刻的 TickPriority 次序（vanilla DiodeBlock.checkTickOnNeighbor）：
//   shouldPrioritize（前方是朝侧向的二极管）→ EXTREMELY_HIGH；正在关断 → VERY_HIGH；
//   其余 → HIGH。引擎延迟堆只按 (due, seq) 排序，不携带优先级；这里记录本模块排出的
//   中继器延迟刻 due，供 handle_repeater_rule 在"同 tick 的锁定侧中继器（EXTREMELY_HIGH）
//   必须先于主中继器（HIGH）执行"这一唯一会影响结果的情形下让主中继器自排队到本 tick
//   末尾（新 seq 最大 → 锁定侧先跑）。这与 oracle RP_LOCK 场景一致
//   （build/redstone-oracle/scenario-components.txt：main 最终 locked=true, powered=false）。
constexpr uint32_t kMaxSchedNotes = 256u;
struct SchedNote {
    int32_t x = 0, y = 0, z = 0;
    int64_t due = 0;
    uint32_t kind = 0;
    uint8_t used = 0;
    uint8_t pad[3] = {0, 0, 0};
};
SchedNote g_sched_notes[kMaxSchedNotes];

void sched_note(int x, int y, int z, uint32_t kind, int64_t due) {
    for (uint32_t i = 0; i < kMaxSchedNotes; ++i) {
        SchedNote& n = g_sched_notes[i];
        if (n.used && n.kind == kind && n.x == x && n.y == y && n.z == z) {
            n.due = due;
            return;
        }
    }
    for (uint32_t i = 0; i < kMaxSchedNotes; ++i) {
        SchedNote& n = g_sched_notes[i];
        if (!n.used) {
            n.used = 1;
            n.x = x;
            n.y = y;
            n.z = z;
            n.kind = kind;
            n.due = due;
            return;
        }
    }
}
void sched_note_clear(int x, int y, int z, uint32_t kind) {
    for (uint32_t i = 0; i < kMaxSchedNotes; ++i) {
        SchedNote& n = g_sched_notes[i];
        if (n.used && n.kind == kind && n.x == x && n.y == y && n.z == z) {
            n.used = 0;
            return;
        }
    }
}
int64_t sched_note_due(int x, int y, int z, uint32_t kind) {
    for (uint32_t i = 0; i < kMaxSchedNotes; ++i) {
        const SchedNote& n = g_sched_notes[i];
        if (n.used && n.kind == kind && n.x == x && n.y == y && n.z == z) return n.due;
    }
    return std::numeric_limits<int64_t>::min();
}
void sched_notes_reset() {
    for (uint32_t i = 0; i < kMaxSchedNotes; ++i) g_sched_notes[i].used = 0;
}

// 排本模块的延迟刻并登记 (x,y,z,kind,due)。所有红石延迟刻必须走这里，这样
// effective_kind 才能区分"真正的到点延迟刻"与"引擎传播给邻居的 kind"。
bool redstone_schedule(int x, int y, int z, int64_t due, uint32_t kind) {
    if (mc_world_updates_schedule_at(x, y, z, due, kind) != 0) return false;
    sched_note(x, y, z, kind, due);
    return true;
}

// 引擎的 process_one 会把当前条目的 kind 传播给它写入后登记的 6 邻居
// （`enqueue_neighbors(x,y,z, old, new, kind)`）。对规则而言，非 0 kind 只在
// "本坐标确实有一条已到期的延迟刻"时才是事件；否则它只是邻居传播，应按
// neighborChanged（kind=0）处理。否则观察者 tick 写回后会把 kind=5 传给电线，
// 电线再传回观察者，观察者把邻居更新误当 tick 而反复翻转（探针曾观测到 8 连翻）。
// 判定：sched_note 里有 (x,y,z,kind) 且 due <= now → 认领并清除；否则按 0 处理。
constexpr uint32_t kind_bit(uint32_t k) { return 1u << k; }
constexpr uint32_t kLampKinds = kind_bit(MC_REDSTONE_KIND_LAMP_OFF_CHECK) |
                                kind_bit(MC_REDSTONE_KIND_LAMP_ON_CHECK);
constexpr uint32_t kComponentKinds = kind_bit(MC_REDSTONE_KIND_BUTTON_RELEASE) |
                                     kind_bit(MC_REDSTONE_KIND_REPEATER_TICK) |
                                     kind_bit(MC_REDSTONE_KIND_COMPARATOR_TICK) |
                                     kind_bit(MC_REDSTONE_KIND_OBSERVER_TICK) |
                                     kind_bit(MC_REDSTONE_KIND_PISTON_CHECK) |
                                     kind_bit(MC_REDSTONE_KIND_HOPPER_CHECK) |
                                     kind_bit(MC_REDSTONE_KIND_TORCH_TICK) |
                                     kind_bit(MC_REDSTONE_KIND_DAYLIGHT_TICK) |
                                     kind_bit(MC_REDSTONE_KIND_PLATE_TICK) |
                                     kind_bit(MC_REDSTONE_KIND_TORCH_RECOVER) |
                                     kind_bit(MC_REDSTONE_KIND_TRIPWIRE_TICK);
uint32_t effective_kind(int x, int y, int z, uint32_t kind, int64_t now, uint32_t allowed) {
    if (kind == 0u || kind > MC_REDSTONE_KIND_PISTON_ANIM_FINAL) return 0u;
    if ((allowed & kind_bit(kind)) == 0u) return 0u;  // 不属于本规则的延迟刻 → 邻居传播
    for (uint32_t i = 0; i < kMaxSchedNotes; ++i) {
        SchedNote& n = g_sched_notes[i];
        if (n.used && n.kind == kind && n.x == x && n.y == y && n.z == z) {
            if (n.due > now) return 0u;  // 尚未到期：是邻居传播（真实 tick 在堆里排队）
            n.used = 0;
            return kind;
        }
    }
    return 0u;
}

// DiodeBlock.shouldPrioritize（RepeaterBlock 继承）：前方（opposite(facing)）是二极管且
// 其 FACING 不等于该方向 → EXTREMELY_HIGH。
bool repeater_should_prioritize(mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    const int facing = repeater_facing(state);
    if (facing < 0) return false;
    const int front = opposite_dir(facing);
    const uint32_t fs = get_state(store, x + kDx[front], y + kDy[front], z + kDz[front]);
    int f2 = -1;
    if (is_repeater(fs)) f2 = repeater_facing(fs);
    else if (is_comparator(fs)) f2 = comparator_facing(fs);
    if (f2 < 0) return false;
    return f2 != front;
}

// 二极管/观察者输出变化时等价于 updateNeighborsInFront：
//   1) notify 本块 → 入队本块 6 邻居（含 front 自身）；
//   2) notify front 块 → 入队 front 的 6 邻居（强信号穿导体的下一格）。
void notify_front_around(int x, int y, int z, int facing, uint32_t old_state,
                         uint32_t new_state) {
    if (facing < 0 || mc_world_updates_ready() == 0) return;
    (void)mc_world_updates_notify(x, y, z, old_state, new_state);
    const int front = opposite_dir(facing);
    (void)mc_world_updates_notify(x + kDx[front], y + kDy[front], z + kDz[front], old_state,
                                  new_state);
}

// 观察者 front 状态缓存（ObserverBlock.updateShape 只在"它盯着的那个邻居"变化时起振；
// 引擎规则回调不携带变化邻居方向，故用 front 邻居的 last-seen state 判定）。
constexpr uint32_t kObsTableSize = 2048u;
struct ObsSlot {
    int32_t x = 0, y = 0, z = 0;
    uint32_t front = 0;
    uint8_t used = 0;
    uint8_t pad[3] = {0, 0, 0};
};
ObsSlot g_obs[kObsTableSize];

bool obs_cache_get(int x, int y, int z, uint32_t* out) {
    uint32_t idx = coord_hash(x, y, z) & (kObsTableSize - 1u);
    for (uint32_t probe = 0; probe < kObsTableSize; ++probe) {
        const ObsSlot& slot = g_obs[idx];
        if (!slot.used) return false;
        if (slot.x == x && slot.y == y && slot.z == z) {
            if (out != nullptr) *out = slot.front;
            return true;
        }
        idx = (idx + 1u) & (kObsTableSize - 1u);
    }
    return false;
}
void obs_cache_set(int x, int y, int z, uint32_t front) {
    uint32_t idx = coord_hash(x, y, z) & (kObsTableSize - 1u);
    for (uint32_t probe = 0; probe < kObsTableSize; ++probe) {
        ObsSlot& slot = g_obs[idx];
        if (!slot.used || (slot.x == x && slot.y == y && slot.z == z)) {
            slot.used = 1;
            slot.x = x;
            slot.y = y;
            slot.z = z;
            slot.front = front;
            return;
        }
        idx = (idx + 1u) & (kObsTableSize - 1u);
    }
    // 表满（>2048 个观察者）：覆盖哈希首槽；后续按 cause 判定的兜底仍可工作。
    ObsSlot& slot = g_obs[coord_hash(x, y, z) & (kObsTableSize - 1u)];
    slot.used = 1;
    slot.x = x;
    slot.y = y;
    slot.z = z;
    slot.front = front;
}

// 活塞移动计划（规则一次只能返回本坐标的新 state；其余格由计划表在链式更新里落盘）。
struct PlanItem {
    int x, y, z;
    uint32_t state;
};
constexpr uint32_t kPlanCap = 64u;
struct PlanEntry {
    int32_t x = 0, y = 0, z = 0;
    uint32_t state = 0;
    uint8_t used = 0;
    uint8_t pad[3] = {0, 0, 0};
};
PlanEntry g_plan[kPlanCap];
uint32_t g_plan_count = 0;

bool plan_take(int x, int y, int z, uint32_t* out) {
    if (g_plan_count == 0u) return false;
    for (uint32_t k = 0; k < kPlanCap; ++k) {
        PlanEntry& e = g_plan[k];
        if (e.used && e.x == x && e.y == y && e.z == z) {
            *out = e.state;
            e.used = 0;
            if (g_plan_count > 0u) --g_plan_count;
            if (redstone_dbg()) {
                std::fprintf(stderr, "[rs-dbg] plan_take (%d,%d,%d) -> %u\n", x, y, z,
                             e.state);
            }
            return true;
        }
    }
    return false;
}

// 计划构造（局部数组；重复坐标后者覆盖）；返回新 n，溢出返回 -1。
int plan_add(PlanItem* items, int n, int x, int y, int z, uint32_t state) {
    for (int i = 0; i < n; ++i) {
        if (items[i].x == x && items[i].y == y && items[i].z == z) {
            items[i].state = state;
            return n;
        }
    }
    if (n >= static_cast<int>(kPlanCap)) return -1;
    items[n].x = x;
    items[n].y = y;
    items[n].z = z;
    items[n].state = state;
    return n + 1;
}

void plan_commit(const PlanItem* items, int n, int64_t now) {
    if (n <= 0) return;
    for (int i = 0; i < n; ++i) {
        const PlanItem& it = items[i];
        bool placed = false;
        for (uint32_t k = 0; k < kPlanCap; ++k) {
            PlanEntry& e = g_plan[k];
            if (e.used && e.x == it.x && e.y == it.y && e.z == it.z) {
                e.state = it.state;
                placed = true;
                break;
            }
        }
        if (!placed) {
            for (uint32_t k = 0; k < kPlanCap; ++k) {
                PlanEntry& e = g_plan[k];
                if (!e.used) {
                    e.used = 1;
                    e.x = it.x;
                    e.y = it.y;
                    e.z = it.z;
                    e.state = it.state;
                    ++g_plan_count;
                    placed = true;
                    break;
                }
            }
        }
        if (!placed) continue;  // 表满：链式 6 邻接通知仍会送达相邻计划格（退化路径）
        if (mc_world_updates_ready() != 0 &&
            !mc::world::has_scheduled_tick(it.x, it.y, it.z, MC_REDSTONE_KIND_PISTON_WRITE)) {
            const int rc = redstone_schedule(it.x, it.y, it.z, now,
                                             MC_REDSTONE_KIND_PISTON_WRITE) ? 0 : -2;
            if (redstone_dbg()) {
                std::fprintf(stderr,
                             "[rs-dbg] plan_commit item=(%d,%d,%d) state=%u due=%lld rc=%d\n",
                             it.x, it.y, it.z, it.state, static_cast<long long>(now), rc);
            }
        }
    }
}

// 已知活塞表（QC：非相邻方块变化也要让活塞重算；见 piston_affected）。
constexpr uint32_t kMaxPistons = 256u;
struct PistonPos {
    int32_t x = 0, y = 0, z = 0;
    uint8_t used = 0;
    uint8_t pad[3] = {0, 0, 0};
};
PistonPos g_pistons[kMaxPistons];
uint32_t g_piston_count = 0;

void piston_register(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxPistons; ++i) {
        if (g_pistons[i].used) {
            if (g_pistons[i].x == x && g_pistons[i].y == y && g_pistons[i].z == z) return;
        } else {
            g_pistons[i].used = 1;
            g_pistons[i].x = x;
            g_pistons[i].y = y;
            g_pistons[i].z = z;
            ++g_piston_count;
            return;
        }
    }
    // 表满（>256 个活塞）：忽略新活塞的 QC 跟踪（相邻更新仍工作），不崩。
}
void piston_unregister(int x, int y, int z) {
    for (uint32_t i = 0; i < kMaxPistons; ++i) {
        PistonPos& p = g_pistons[i];
        if (p.used && p.x == x && p.y == y && p.z == z) {
            p.used = 0;
            if (g_piston_count > 0u) --g_piston_count;
            return;
        }
    }
}

// 方块变化 C 是否可能改变活塞 P 的 checkIfExtend 结果：
//   - 距 P 曼哈顿 ≤2：P 的邻居（hasSignal）或其邻居的邻居（强信号穿导体/线形状依赖）；
//   - 距 P 的 QC 源（P+2UP、P+UP±x、P+UP±z）曼哈顿 ≤1：QC 源自身及其邻居。
bool piston_affected_by(int px, int py, int pz, int cx, int cy, int cz) {
    const int dx = cx - px, dy = cy - py, dz = cz - pz;
    const int man = (dx < 0 ? -dx : dx) + (dy < 0 ? -dy : dy) + (dz < 0 ? -dz : dz);
    if (man <= 2) return true;
    static const int qc[5][3] = {{0, 2, 0}, {0, 1, -1}, {0, 1, 1}, {-1, 1, 0}, {1, 1, 0}};
    for (int i = 0; i < 5; ++i) {
        const int ex = dx - qc[i][0], ey = dy - qc[i][1], ez = dz - qc[i][2];
        const int m = (ex < 0 ? -ex : ex) + (ey < 0 ? -ey : ey) + (ez < 0 ? -ez : ez);
        if (m <= 1) return true;
    }
    return false;
}

// ---- 活塞结构 resolver（PistonStructureResolver 逐条移植；state-only + store 读取）----
constexpr int kPistonMinY = -64;
constexpr int kPistonMaxY = 319;

// PistonBaseBlock.isPushable(state, level, pos, movementDirection, allowDestroy, pistonFacing)
bool piston_is_pushable(mc_chunk_store* store, uint32_t state, int x, int y, int z,
                        int movement_dir, bool allow_destroy, int piston_facing) {
    (void)store;
    if (y < kPistonMinY || y > kPistonMaxY) return false;
    if (state == 0u) return true;
    const uint32_t b = block_of(state);
    for (int i = 0; i < 4; ++i) {
        if (g.unpushable[i] != 0u && b == g.unpushable[i]) return false;
    }
    if (movement_dir == kDown && y == kPistonMinY) return false;
    if (movement_dir == kUp && y == kPistonMaxY) return false;
    if (b != g.piston.block && b != g.sticky_piston.block) {
        if (mc_reg_hardness(b) == -1.0F) return false;
        const uint8_t react = meta_react(b);
        if (react == 1u) return allow_destroy;       // BREAK/DESTROY
        if (react == 2u) return false;               // BLOCK
        if (react == 3u) return movement_dir == piston_facing;  // PUSH_ONLY
    } else {
        const PistonDesc& pd = (b == g.sticky_piston.block) ? g.sticky_piston : g.piston;
        if (prop_true(pd.layout, pd.i_extended, state)) return false;
    }
    return !meta_be(b);  // 原版：block entity 不可推
}

struct PistonResolver {
    mc_chunk_store* store = nullptr;
    int px = 0, py = 0, pz = 0;
    int facing = 0;
    bool extending = true;
    int push_dir = 0;
    int sx = 0, sy = 0, sz = 0;
    int push_x[16] = {}, push_y[16] = {}, push_z[16] = {};
    int push_n = 0;
    int destroy_x[16] = {}, destroy_y[16] = {}, destroy_z[16] = {};
    int destroy_n = 0;

    uint32_t state_at(int x, int y, int z) const {
        // 收回时 P+facing 的活塞头在 resolve 前已被移除（原版 setBlock AIR）→ 视为空气。
        if (!extending && x == px + kDx[facing] && y == py + kDy[facing] &&
            z == pz + kDz[facing]) {
            return 0u;
        }
        return get_state(store, x, y, z);
    }
    int index_of_push(int x, int y, int z) const {
        for (int i = 0; i < push_n; ++i) {
            if (push_x[i] == x && push_y[i] == y && push_z[i] == z) return i;
        }
        return -1;
    }
    bool push_add(int x, int y, int z) {
        if (push_n >= 16) return false;
        push_x[push_n] = x;
        push_y[push_n] = y;
        push_z[push_n] = z;
        ++push_n;
        return true;
    }
    bool destroy_add(int x, int y, int z) {
        if (destroy_n >= 16) return false;
        destroy_x[destroy_n] = x;
        destroy_y[destroy_n] = y;
        destroy_z[destroy_n] = z;
        ++destroy_n;
        return true;
    }
    void reorder_at_collision(int offsets, int index) {
        int list[16], list1[16], list2[16];
        int n = 0, n1 = 0, n2 = 0;
        for (int i = 0; i < index; ++i) list[n++] = i;
        for (int i = push_n - offsets; i < push_n; ++i) list1[n1++] = i;
        for (int i = index; i < push_n - offsets; ++i) list2[n2++] = i;
        int tmp_x[16], tmp_y[16], tmp_z[16];
        int m = 0;
        for (int i = 0; i < n; ++i) {
            tmp_x[m] = push_x[list[i]]; tmp_y[m] = push_y[list[i]]; tmp_z[m] = push_z[list[i]]; ++m;
        }
        for (int i = 0; i < n1; ++i) {
            tmp_x[m] = push_x[list1[i]]; tmp_y[m] = push_y[list1[i]]; tmp_z[m] = push_z[list1[i]]; ++m;
        }
        for (int i = 0; i < n2; ++i) {
            tmp_x[m] = push_x[list2[i]]; tmp_y[m] = push_y[list2[i]]; tmp_z[m] = push_z[list2[i]]; ++m;
        }
        for (int i = 0; i < m; ++i) {
            push_x[i] = tmp_x[i]; push_y[i] = tmp_y[i]; push_z[i] = tmp_z[i];
        }
    }
    bool add_branching(int fx, int fy, int fz) {
        const uint32_t from_state = state_at(fx, fy, fz);
        for (int dir = 0; dir < 6; ++dir) {
            if ((dir >> 1) == (push_dir >> 1)) continue;  // 只垂直于推动轴的分支
            const int nx = fx + kDx[dir], ny = fy + kDy[dir], nz = fz + kDz[dir];
            const uint32_t ns = state_at(nx, ny, nz);
            if (can_stick_to_each_other(ns, from_state) && !add_block_line(nx, ny, nz, dir)) {
                return false;
            }
        }
        return true;
    }
    static bool is_sticky(uint32_t state) {
        return is_block(state, g.slime_block) || is_block(state, g.honey_block);
    }
    static bool can_stick_to_each_other(uint32_t a, uint32_t b) {
        return !(is_block(a, g.honey_block) && is_block(b, g.slime_block)) &&
               !(is_block(a, g.slime_block) && is_block(b, g.honey_block)) &&
               (is_sticky(a) || is_sticky(b));
    }
    bool add_block_line(int ox, int oy, int oz, int direction) {
        uint32_t state = state_at(ox, oy, oz);
        if (state == 0u) return true;
        if (!piston_is_pushable(store, state, ox, oy, oz, push_dir, false, direction)) return true;
        if (ox == px && oy == py && oz == pz) return true;
        if (index_of_push(ox, oy, oz) >= 0) return true;
        int i = 1;
        if (i + push_n > 12) return false;
        while (is_sticky(state)) {
            const int bx = ox - kDx[push_dir] * i;
            const int by = oy - kDy[push_dir] * i;
            const int bz = oz - kDz[push_dir] * i;
            const uint32_t prev = state;
            state = state_at(bx, by, bz);
            if (state == 0u || !can_stick_to_each_other(prev, state) ||
                !piston_is_pushable(store, state, bx, by, bz, push_dir, false,
                                    opposite_dir(push_dir)) ||
                (bx == px && by == py && bz == pz)) {
                break;
            }
            if (++i + push_n > 12) return false;
        }
        int i1 = 0;
        for (int i2 = i - 1; i2 >= 0; --i2) {
            if (!push_add(ox - kDx[push_dir] * i2, oy - kDy[push_dir] * i2,
                          oz - kDz[push_dir] * i2)) {
                return false;
            }
            ++i1;
        }
        int i2 = 1;
        for (;;) {
            const int nx = ox + kDx[push_dir] * i2;
            const int ny = oy + kDy[push_dir] * i2;
            const int nz = oz + kDz[push_dir] * i2;
            const int index = index_of_push(nx, ny, nz);
            if (index > -1) {
                reorder_at_collision(i1, index);
                for (int i3 = 0; i3 <= index + i1; ++i3) {
                    if (is_sticky(state_at(push_x[i3], push_y[i3], push_z[i3])) &&
                        !add_branching(push_x[i3], push_y[i3], push_z[i3])) {
                        return false;
                    }
                }
                return true;
            }
            state = state_at(nx, ny, nz);
            if (state == 0u) return true;
            if (!piston_is_pushable(store, state, nx, ny, nz, push_dir, true, push_dir) ||
                (nx == px && ny == py && nz == pz)) {
                return false;
            }
            if (meta_react(block_of(state)) == 1u) {  // DESTROY：进入 toDestroy 并终止该线
                if (!destroy_add(nx, ny, nz)) return false;
                return true;
            }
            if (push_n >= 12) return false;
            if (!push_add(nx, ny, nz)) return false;
            ++i1;
            ++i2;
        }
    }
    bool resolve() {
        push_n = 0;
        destroy_n = 0;
        push_dir = extending ? facing : opposite_dir(facing);
        // PistonStructureResolver ctor (Paper 1.21.11):
        //   extending  -> startPos = pistonPos.relative(pistonDirection)
        //   retracting -> startPos = pistonPos.relative(pistonDirection, 2)
        // (start is always measured along the piston's FACING, not push_dir).
        sx = px + kDx[facing] * (extending ? 1 : 2);
        sy = py + kDy[facing] * (extending ? 1 : 2);
        sz = pz + kDz[facing] * (extending ? 1 : 2);
        const uint32_t start_state = state_at(sx, sy, sz);
        if (!piston_is_pushable(store, start_state, sx, sy, sz, push_dir, false, facing)) {
            if (extending && meta_react(block_of(start_state)) == 1u) {
                return destroy_add(sx, sy, sz);
            }
            return false;
        }
        if (!add_block_line(sx, sy, sz, push_dir)) return false;
        for (int i = 0; i < push_n; ++i) {
            if (is_sticky(state_at(push_x[i], push_y[i], push_z[i])) &&
                !add_branching(push_x[i], push_y[i], push_z[i])) {
                return false;
            }
        }
        return true;
    }
    // 构造计划（扩展/收回共用）：dest = pos + move；源位置若未被别的 dest 占用则清空。
    int build_plan(PlanItem* items, int n, int move_dir, int head_x, int head_y, int head_z,
                   bool place_head, uint32_t head_state, bool remove_front_head) {
        // 1) 被 DESTROY 的方块 → 空气
        for (int i = 0; i < destroy_n; ++i) {
            n = plan_add(items, n, destroy_x[i], destroy_y[i], destroy_z[i], 0u);
            if (n < 0) return -1;
        }
        if (remove_front_head) {
            n = plan_add(items, n, head_x, head_y, head_z, 0u);
            if (n < 0) return -1;
        }
        // 2) 收集 dest（pos + move_dir）
        int dx[16], dy[16], dz[16];
        uint32_t ds[16];
        for (int i = 0; i < push_n; ++i) {
            const int tx = push_x[i] + kDx[move_dir];
            const int ty = push_y[i] + kDy[move_dir];
            const int tz = push_z[i] + kDz[move_dir];
            dx[i] = tx; dy[i] = ty; dz[i] = tz;
            ds[i] = state_at(push_x[i], push_y[i], push_z[i]);
        }
        // 3) 源位置：不是任何 dest 的点 → 空气
        for (int i = 0; i < push_n; ++i) {
            bool is_dest = false;
            for (int j = 0; j < push_n; ++j) {
                if (dx[j] == push_x[i] && dy[j] == push_y[i] && dz[j] == push_z[i]) {
                    is_dest = true;
                    break;
                }
            }
            if (!is_dest) {
                n = plan_add(items, n, push_x[i], push_y[i], push_z[i], 0u);
                if (n < 0) return -1;
            }
        }
        // 4) dest 落位
        for (int i = 0; i < push_n; ++i) {
            n = plan_add(items, n, dx[i], dy[i], dz[i], ds[i]);
            if (n < 0) return -1;
        }
        // 5) 伸出时活塞头覆盖 front（若 front 是 DESTROY/被清空位置）
        if (place_head) {
            n = plan_add(items, n, head_x, head_y, head_z, head_state);
            if (n < 0) return -1;
        }
        return n;
    }
};

// ===========================================================================
// round3：绊线 / 绊线钩（TripWireBlock / TripWireHookBlock 的状态级移植）
//   线属性：attached / disarmed / east,north,south,west / powered
//   钩属性：attached / facing / powered
//   连接：shouldConnectTo(neighbor, dir) = neighbor 是绊线，或 neighbor 是 facing==opposite(dir) 的钩。
//   钩的 FACING 指向线（支撑块在 opposite(FACING)）；calculateState 从钩沿 FACING 扫描至对端钩。
// ===========================================================================
bool tripwire_should_connect(mc_chunk_store* store, int nx, int ny, int nz, int dir) {
    const uint32_t s = get_state(store, nx, ny, nz);
    if (is_tripwire(s)) return true;
    if (is_hook(s)) return hook_facing(s) == opposite_dir(dir);
    return false;
}

// getStateForPlacement / updateShape：水平四侧连接形状（attached/powered 不变）。
uint32_t tripwire_sides_state(mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    const PropLayout& l = g.tripwire.layout;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    const int idx[4] = {g.tripwire.i_north, g.tripwire.i_east, g.tripwire.i_south,
                        g.tripwire.i_west};
    const int dirs[4] = {kNorth, kEast, kSouth, kWest};
    const int t = value_digit(l, static_cast<uint32_t>(g.tripwire.i_north), "true");
    const int f = value_digit(l, static_cast<uint32_t>(g.tripwire.i_north), "false");
    if (t < 0 || f < 0) return state;
    for (int i = 0; i < 4; ++i) {
        if (idx[i] < 0) continue;
        const int nx = x + kDx[dirs[i]], ny = y + kDy[dirs[i]], nz = z + kDz[dirs[i]];
        const bool c = tripwire_should_connect(store, nx, ny, nz, dirs[i]);
        digits[static_cast<uint32_t>(idx[i])] = static_cast<uint32_t>(c ? t : f);
    }
    return compose(l, digits);
}

// TripWireHookBlock.calculateState（状态级；改动写入 plan 表，由 PISTON_WRITE 同 tick 落盘）。
//   search_range: -1 = 无 override；>=1 = 该位置的线用 override_state（放置/破坏/实体触发时传入）。
void tripwire_calculate(mc_chunk_store* store, int hx, int hy, int hz, uint32_t hook_state,
                        bool attaching, int search_range, bool has_override,
                        uint32_t override_state, int64_t now, PlanItem* items, int* n_out,
                        bool* schedule_hook_tick) {
    if (n_out != nullptr) *n_out = 0;
    if (schedule_hook_tick != nullptr) *schedule_hook_tick = false;
    const int dir = hook_facing(hook_state);
    if (dir < 0 || items == nullptr) return;
    const bool flag = hook_attached(hook_state);
    (void)now;
    bool flag2 = !attaching;
    bool flag3 = false;
    int i = 0;
    uint32_t wire_state[42] = {};
    bool wire_valid[42] = {};
    for (int i1 = 1; i1 < 42; ++i1) {
        const int px = hx + kDx[dir] * i1;
        const int py = hy + kDy[dir] * i1;
        const int pz = hz + kDz[dir] * i1;
        const uint32_t bs = get_state(store, px, py, pz);
        if (is_hook(bs)) {
            if (hook_facing(bs) == opposite_dir(dir)) i = i1;
            break;
        }
        if (!is_tripwire(bs) && i1 != search_range) {
            wire_valid[i1] = false;
            flag2 = false;
            continue;
        }
        uint32_t cur = bs;
        if (i1 == search_range && has_override) cur = override_state;
        const bool disarmed = tripwire_disarmed(cur);
        const bool pw = tripwire_powered(cur);
        if (!disarmed && pw) flag3 = true;
        wire_state[i1] = cur;
        wire_valid[i1] = true;
        if (i1 == search_range) {
            flag2 = flag2 && !disarmed;
            if (schedule_hook_tick != nullptr) *schedule_hook_tick = true;
        }
    }
    flag2 = flag2 && i > 1;
    flag3 = flag3 && flag2;
    int n = 0;
    if (i > 0) {
        const int ox = hx + kDx[dir] * i;
        const int oy = hy + kDy[dir] * i;
        const int oz = hz + kDz[dir] * i;
        const uint32_t os = get_state(store, ox, oy, oz);
        if (is_hook(os)) {
            const uint32_t ns = hook_build(os, opposite_dir(dir), flag2, flag3);
            if (ns != os) n = plan_add(items, n, ox, oy, oz, ns);
        }
    }
    if (!attaching) {
        const uint32_t ns = hook_build(hook_state, dir, flag2, flag3);
        if (ns != hook_state) n = plan_add(items, n, hx, hy, hz, ns);
    }
    if (flag != flag2) {
        for (int i2 = 1; i2 < i; ++i2) {
            if (!wire_valid[i2]) continue;
            const int px = hx + kDx[dir] * i2;
            const int py = hy + kDy[dir] * i2;
            const int pz = hz + kDz[dir] * i2;
            const uint32_t cs = get_state(store, px, py, pz);
            if (!is_tripwire(cs)) continue;
            const uint32_t ns =
                tw_bool(g.tripwire.layout, g.tripwire.i_attached, wire_state[i2], flag2);
            if (ns != cs) n = plan_add(items, n, px, py, pz, ns);
        }
    }
    if (n_out != nullptr) *n_out = n;
}

// TripWireBlock.updateSource：从线/钩坐标向南、向西找"面向本线"的钩，再跑 calculateState。
void tripwire_update_source(mc_chunk_store* store, int x, int y, int z, uint32_t state,
                            int64_t now, PlanItem* items, int* n_out, bool* sched_hook,
                            int* sched_x, int* sched_y, int* sched_z) {
    int total = 0;
    if (sched_hook != nullptr) *sched_hook = false;
    static const int kScanDirs[2] = {kSouth, kWest};
    for (int si = 0; si < 2; ++si) {
        const int dir = kScanDirs[si];
        for (int i = 1; i < 42; ++i) {
            const int px = x + kDx[dir] * i;
            const int py = y + kDy[dir] * i;
            const int pz = z + kDz[dir] * i;
            const uint32_t bs = get_state(store, px, py, pz);
            if (is_hook(bs)) {
                if (hook_facing(bs) == opposite_dir(dir)) {
                    PlanItem tmp[kPlanCap];
                    int n = 0;
                    bool sh = false;
                    tripwire_calculate(store, px, py, pz, bs, /*attaching=*/false, i,
                                       /*has_override=*/true, state, now, tmp, &n, &sh);
                    for (int j = 0; j < n && total < static_cast<int>(kPlanCap); ++j) {
                        items[total++] = tmp[j];
                    }
                    if (sh && sched_hook != nullptr && !*sched_hook) {
                        *sched_hook = true;
                        if (sched_x != nullptr) *sched_x = px;
                        if (sched_y != nullptr) *sched_y = py;
                        if (sched_z != nullptr) *sched_z = pz;
                    }
                }
                break;
            }
            if (!is_tripwire(bs)) break;
        }
    }
    if (n_out != nullptr) *n_out = total;
}

// 计划提交后由规则链落盘；这里只做"计划 + 返回 base 新 state"的规划。
uint32_t piston_head_state(int facing, bool sticky) {
    const PropLayout& l = g.piston_head.layout;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = 0;
    const int fi = g.piston_head.i_facing;
    if (fi >= 0) {
        for (int dir = 0; dir < 6; ++dir) {
            if (g.piston_head.d[dir] >= 0) {
                // 仅当 digit 名与方向匹配（d[dir] 即该方向的 digit）
                if (dir == facing) digits[static_cast<uint32_t>(fi)] = static_cast<uint32_t>(g.piston_head.d[dir]);
            }
        }
    }
    if (g.piston_head.i_type >= 0) {
        const int t = sticky ? g.piston_head.d_sticky : g.piston_head.d_normal;
        if (t >= 0) digits[static_cast<uint32_t>(g.piston_head.i_type)] = static_cast<uint32_t>(t);
    }
    if (g.piston_head.i_short >= 0) {
        const int f = value_digit(l, static_cast<uint32_t>(g.piston_head.i_short), "false");
        if (f >= 0) digits[static_cast<uint32_t>(g.piston_head.i_short)] = static_cast<uint32_t>(f);
    }
    return compose(l, digits);
}

// PistonBaseBlock.checkIfExtend + moveBlocks 的即时结算版本：返回 base 新 state。
uint32_t piston_update(mc_chunk_store* store, int x, int y, int z, uint32_t cur_state,
                       bool* moved_out) {
    *moved_out = false;
    const bool sticky = is_sticky_piston_block(cur_state);
    const PistonDesc& pd = sticky ? g.sticky_piston : g.piston;
    const int facing = dir_of_digits(pd.d, pd.layout, pd.i_facing, cur_state);
    if (facing < 0) return cur_state;
    const bool extended = prop_true(pd.layout, pd.i_extended, cur_state);

    // PistonBaseBlock.getNeighborSignal（含准连接 QC）：
    //   1) 除 facing 外的 5 个邻居：hasSignal(neighbor, dir)；
    //   2) hasSignal(pos, DOWN) = 强信号直入活塞（getDirectSignalTo）；
    //   3) QC：above = pos.above()；above 的 5 个非 DOWN 邻居的 hasSignal(..., dir2)。
    bool signal = false;
    for (int dir = 0; dir < 6 && !signal; ++dir) {
        if (dir == facing) continue;
        const int nx = x + kDx[dir], ny = y + kDy[dir], nz = z + kDz[dir];
        if (level_signal(store, nx, ny, nz, dir, /*allow_wire=*/true) > 0) signal = true;
    }
    if (!signal) {
        // hasSignal(pos, DOWN) = getSignal(pos, DOWN)：活塞自身弱信号 0 + 导体强信号直入。
        if (level_signal(store, x, y, z, kDown, /*allow_wire=*/true) > 0) signal = true;
    }
    if (!signal) {
        const int ax = x + kDx[kUp], ay = y + kDy[kUp], az = z + kDz[kUp];
        for (int dir = 0; dir < 6 && !signal; ++dir) {
            if (dir == kDown) continue;
            const int nx = ax + kDx[dir], ny = ay + kDy[dir], nz = az + kDz[dir];
            if (level_signal(store, nx, ny, nz, dir, /*allow_wire=*/true) > 0) signal = true;
        }
    }

    if (redstone_dbg()) {
        std::fprintf(stderr,
                     "[rs-dbg] piston_update (%d,%d,%d) facing=%d extended=%d signal=%d "
                     "sticky=%d tick=%lld\n",
                     x, y, z, facing, extended ? 1 : 0, signal ? 1 : 0, sticky ? 1 : 0,
                     static_cast<long long>(current_tick64()));
    }
    if (signal && !extended) {
        PistonResolver r;
        r.store = store;
        r.px = x; r.py = y; r.pz = z;
        r.facing = facing;
        r.extending = true;
        if (!r.resolve()) {
            if (redstone_dbg()) std::fprintf(stderr, "[rs-dbg] piston resolve(extend) FAILED\n");
            return cur_state;
        }
        PlanItem items[kPlanCap];
        int n = 0;
        const int hx = x + kDx[facing], hy = y + kDy[facing], hz = z + kDz[facing];
        const uint32_t hs = piston_head_state(facing, sticky);
        n = r.build_plan(items, n, facing, hx, hy, hz, /*place_head=*/true, hs,
                         /*remove_front_head=*/false);
        if (redstone_dbg()) {
            std::fprintf(stderr, "[rs-dbg] piston extend plan n=%d push_n=%d destroy_n=%d\n",
                         n, r.push_n, r.destroy_n);
            for (int pi = 0; pi < n; ++pi) {
                std::fprintf(stderr, "[rs-dbg]   item[%d]=(%d,%d,%d) state=%u\n", pi,
                             items[pi].x, items[pi].y, items[pi].z, items[pi].state);
            }
        }
        if (n < 0) return cur_state;
        const int64_t now = current_tick64();
        // moving_piston 中间态（默认开启；MCCHAJIAN_PISTON_ANIM=0 关闭）：
        //   base 立即 extended=true（与 vanilla moveBlocks 返回后一致）；
        //   活塞头位置 → moving_piston[facing, type=sticky?]（终态 piston_head）；
        //   被推动方块的目标位置 → moving_piston[facing, type=normal]（终态=方块原 state）；
        //   源位置/被破坏位置 → air（同 tick）；2 tick 后 PISTON_ANIM_FINAL 落终态。
        if (piston_anim_enabled() && g.moving.block != 0u && anim_free_slots() >= n) {
            const uint32_t mh = moving_piston_state(facing, sticky);
            const uint32_t md = moving_piston_state(facing, false);
            if (mh != 0u && md != 0u) {
                int anim_idx[kPlanCap];
                int anim_n = 0;
                for (int pi = 0; pi < n; ++pi) {
                    PlanItem& it = items[pi];
                    if (it.x == hx && it.y == hy && it.z == hz && it.state == hs) {
                        if (anim_record(it.x, it.y, it.z, hs, now + 2)) {
                            it.state = mh;
                            anim_idx[anim_n++] = pi;
                        }
                    } else if (it.state != 0u) {
                        if (anim_record(it.x, it.y, it.z, it.state, now + 2)) {
                            it.state = md;
                            anim_idx[anim_n++] = pi;
                        }
                    }
                }
                g.stats.piston_anim_moves += static_cast<uint64_t>(anim_n);
                for (int ai = 0; ai < anim_n; ++ai) {
                    const PlanItem& it = items[anim_idx[ai]];
                    if (!mc::world::has_scheduled_tick(it.x, it.y, it.z,
                                                       MC_REDSTONE_KIND_PISTON_ANIM_FINAL)) {
                        (void)redstone_schedule(it.x, it.y, it.z, now + 2,
                                                MC_REDSTONE_KIND_PISTON_ANIM_FINAL);
                    }
                }
            }
        }
        plan_commit(items, n, now);
        ++g.stats.piston_extend;
        *moved_out = true;
        uint32_t digits[kMaxProps] = {};
        for (uint32_t i = 0; i < pd.layout.pc; ++i) digits[i] = digit_of(pd.layout, i, cur_state);
        const int t = value_digit(pd.layout, static_cast<uint32_t>(pd.i_extended), "true");
        if (t >= 0) digits[static_cast<uint32_t>(pd.i_extended)] = static_cast<uint32_t>(t);
        return compose(pd.layout, digits);
    }
    if (!signal && extended) {
        if (redstone_dbg()) std::fprintf(stderr, "[rs-dbg] piston retract branch\n");
        // 收回：移除头；粘性活塞尝试拉回 P+2*facing 的方块（原版 triggerEvent id=1 逻辑）。
        const int hx = x + kDx[facing], hy = y + kDy[facing], hz = z + kDz[facing];
        const int p2x = x + kDx[facing] * 2, p2y = y + kDy[facing] * 2, p2z = z + kDz[facing] * 2;
        PlanItem items[kPlanCap];
        int n = 0;
        uint32_t head_now = get_state(store, hx, hy, hz);
        const bool have_head = is_piston_head(head_now);
        if (sticky) {
            const uint32_t s2 = get_state(store, p2x, p2y, p2z);
            const bool can_pull =
                s2 != 0u &&
                piston_is_pushable(store, s2, p2x, p2y, p2z, opposite_dir(facing), false,
                                   facing) &&
                !(meta_react(block_of(s2)) == 1u || meta_react(block_of(s2)) == 3u) &&
                (meta_react(block_of(s2)) == 0u || is_block(s2, g.piston.block) ||
                 is_block(s2, g.sticky_piston.block));
            if (can_pull) {
                PistonResolver r;
                r.store = store;
                r.px = x; r.py = y; r.pz = z;
                r.facing = facing;
                r.extending = false;
                if (r.resolve()) {
                    n = r.build_plan(items, n, opposite_dir(facing), hx, hy, hz,
                                     /*place_head=*/false, 0u, /*remove_front_head=*/true);
                }
            }
        }
        if (n == 0 && have_head) {
            n = plan_add(items, n, hx, hy, hz, 0u);
        }
        const int64_t now = current_tick64();
        uint32_t digits[kMaxProps] = {};
        for (uint32_t i = 0; i < pd.layout.pc; ++i) digits[i] = digit_of(pd.layout, i, cur_state);
        const int f = value_digit(pd.layout, static_cast<uint32_t>(pd.i_extended), "false");
        if (f >= 0) digits[static_cast<uint32_t>(pd.i_extended)] = static_cast<uint32_t>(f);
        const uint32_t base_final = compose(pd.layout, digits);
        uint32_t base_out = base_final;
        // moving_piston 中间态（收回）：base → moving_piston[facing, type]（终态 piston
        // extended=false）；粘性拉回的目标位置 → moving_piston[facing]（终态=被拉方块）；
        // 头/源位置 air 同 tick；2 tick 后落终态。对齐 oracle-piston-retract.log。
        if (piston_anim_enabled() && g.moving.block != 0u && anim_free_slots() >= n + 1) {
            const uint32_t mb = moving_piston_state(facing, sticky);
            const uint32_t md = moving_piston_state(facing, false);
            if (mb != 0u && md != 0u) {
                int anim_idx[kPlanCap];
                int anim_n = 0;
                for (int pi = 0; pi < n; ++pi) {
                    PlanItem& it = items[pi];
                    if (it.state == 0u) continue;
                    if (anim_record(it.x, it.y, it.z, it.state, now + 2)) {
                        it.state = md;
                        anim_idx[anim_n++] = pi;
                    }
                }
                if (anim_record(x, y, z, base_final, now + 2)) {
                    base_out = mb;
                    g.stats.piston_anim_moves += static_cast<uint64_t>(anim_n + 1);
                    if (!mc::world::has_scheduled_tick(x, y, z,
                                                       MC_REDSTONE_KIND_PISTON_ANIM_FINAL)) {
                        (void)redstone_schedule(x, y, z, now + 2,
                                                MC_REDSTONE_KIND_PISTON_ANIM_FINAL);
                    }
                    for (int ai = 0; ai < anim_n; ++ai) {
                        const PlanItem& it = items[anim_idx[ai]];
                        if (!mc::world::has_scheduled_tick(
                                it.x, it.y, it.z, MC_REDSTONE_KIND_PISTON_ANIM_FINAL)) {
                            (void)redstone_schedule(it.x, it.y, it.z, now + 2,
                                                    MC_REDSTONE_KIND_PISTON_ANIM_FINAL);
                        }
                    }
                }
            }
        }
        if (n > 0) plan_commit(items, n, now);
        ++g.stats.piston_retract;
        *moved_out = true;
        return base_out;
    }
    return cur_state;
}

// ---------------------------------------------------------------------------
// 规则：红石线（形状 + 功率一次写回）
// ---------------------------------------------------------------------------
uint32_t rule_wire(void* ctx, int x, int y, int z, uint32_t cur_state, uint32_t cause_old,
                   uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    // 活塞移动计划优先：任意坐标/任意 kind 先查计划表（一次只能写回本坐标）。
    if (g_plan_count != 0u) {
        uint32_t planned = 0;
        if (plan_take(x, y, z, &planned)) {
            sched_note_clear(x, y, z, MC_REDSTONE_KIND_PISTON_WRITE);
            if (is_hook(planned)) ++g.stats.hook_writes;
            else if (is_tripwire(planned)) ++g.stats.tripwire_writes;
            return planned;
        }
    }
    // moving_piston 动画终态：到期（或同 tick 被邻居传播提前带到且已到期）时写回终态。
    if (kind == MC_REDSTONE_KIND_PISTON_ANIM_FINAL) {
        uint32_t fin = 0u;
        if (anim_take(x, y, z, current_tick64(), &fin)) {
            sched_note_clear(x, y, z, MC_REDSTONE_KIND_PISTON_ANIM_FINAL);
            ++g.stats.piston_anim_finalize;
            return fin;
        }
        return cur_state;
    }
    if (!is_wire(cur_state)) return cur_state;  // 快速拒绝：非红石线
    // 支撑：RedStoneWireBlock.canSurviveOn（sturdy UP 或 hopper）；失去支撑 → 空气。
    if (!wire_can_survive_on(get_state(g.store, x, y - 1, z))) {
        ++g.stats.support_drops;
        return 0u;
    }
    ++g.stats.wire_evals;
    int side[4];
    if (!wire_shape(g.store, x, y, z, cur_state, side)) return cur_state;
    const int power = wire_target_strength(g.store, x, y, z);
    const uint32_t target = wire_state_from_shape(side, power);
    if (target != cur_state) {
        ++g.stats.wire_writes;
        return target;
    }
    return cur_state;
}

// ---------------------------------------------------------------------------
// 规则：红石灯（点亮立即 / 熄灭 4 tick 复核）
// ---------------------------------------------------------------------------
uint32_t rule_lamp(void* ctx, int x, int y, int z, uint32_t cur_state, uint32_t cause_old,
                   uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    (void)cause_old;
    (void)cause_new;
    const int64_t now = current_tick64();
    kind = effective_kind(x, y, z, kind, now, kLampKinds);
    if (cur_state == 0u) return cur_state;
    const uint32_t block = block_of(cur_state);
    if (block != g.lamp.block) {
        if (const BulbDesc* bulb = bulb_for_block(block); bulb && kind == 0u) {
            // CopperBulbBlock.checkAndFlip：只在上升沿翻转；下降沿仅复位 powered。
            // 同时返回两个属性的最终状态，避免中间态触发二次翻转或额外的光照更新。
            const bool power = has_neighbor_signal(g.store, x, y, z);
            const auto& l = bulb->layout;
            if (power == prop_true(l, bulb->powered, cur_state)) return cur_state;
            const bool lit = prop_true(l, bulb->lit, cur_state);
            const uint32_t next = power ? prop_with_bool(l, bulb->lit, cur_state, !lit) : cur_state;
            return prop_with_bool(l, bulb->powered, next, power);
        }
        return cur_state;
    }
    if (kind != 0u && kind != MC_REDSTONE_KIND_LAMP_OFF_CHECK &&
        kind != MC_REDSTONE_KIND_LAMP_ON_CHECK) {
        return cur_state;
    }
    const bool lit = prop_true(g.lamp.layout, g.lamp.i_lit, cur_state);
    if (kind == MC_REDSTONE_KIND_LAMP_OFF_CHECK) {
        lamp_pending_remove(x, y, z);
        if (lit && !has_neighbor_signal(g.store, x, y, z)) {
            ++g.stats.lamp_writes;
            return prop_with_bool(g.lamp.layout, g.lamp.i_lit, cur_state, false);
        }
        return cur_state;
    }
    const bool powered = has_neighbor_signal(g.store, x, y, z);
    if (!lit && powered) {
        ++g.stats.lamp_writes;
        return prop_with_bool(g.lamp.layout, g.lamp.i_lit, cur_state, true);
    }
    if (lit && !powered) {
        // vanilla RedstoneLampBlock.neighborChanged：lit 且失去信号 → scheduleTick(4)
        // （4 tick 后 tick() 复核仍无信号才灭）。这里排**绝对到期**刻，tick+4。
        lamp_pending_prune(now);
        if (lamp_pending_contains(x, y, z) ||
            mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_LAMP_OFF_CHECK)) {
            ++g.stats.lamp_off_dedup;
        } else if (lamp_pending_add(x, y, z, now + 4)) {
            ++g.stats.lamp_off_sched;
            if (!redstone_schedule(x, y, z, now + 4, MC_REDSTONE_KIND_LAMP_OFF_CHECK)) {
                // 排程堆满时不留占位，下一次邻居变化仍可重试。
                lamp_pending_remove(x, y, z);
            }
        } else {
            // 64 槽记录表满：延迟堆本身已经去重，仍排入任务；不因记录表满丢灯。
            ++g.stats.lamp_off_sched;
            (void)redstone_schedule(x, y, z, now + 4, MC_REDSTONE_KIND_LAMP_OFF_CHECK);
        }
    }
    return cur_state;
}

// ---------------------------------------------------------------------------
// 规则：按钮/拉杆/火把支撑 + 中继器/比较器/观察者/活塞（第二规则槽，原 button 槽复用）
//   说明：引擎 4 条规则槽保持不动（wire/lamp/components/torch），各规则按方块类型快速拒绝；
//   同一坐标只会命中一种元件，不会互相抢占。
// ---------------------------------------------------------------------------
bool face_attached_supported(mc_chunk_store* store, const FaceDesc& d, int x, int y, int z,
                             uint32_t state) {
    const int connected = face_connected_dir(d, state);
    if (connected < 0) return false;
    const int back = opposite_dir(connected);
    const uint32_t support =
        get_state(store, x + kDx[back], y + kDy[back], z + kDz[back]);
    return sturdy_full(support, connected);
}

bool wall_torch_supported(mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    const int facing = wall_torch_facing_dir(state);
    if (facing < 0) return false;
    const int back = opposite_dir(facing);
    const uint32_t support =
        get_state(store, x + kDx[back], y + kDy[back], z + kDz[back]);
    return sturdy_full(support, facing);
}

bool standing_redstone_torch_supported(mc_chunk_store* store, int x, int y, int z) {
    return sturdy_center(get_state(store, x, y - 1, z), kUp);
}

// 排中继器延迟刻并登记 due（供 TickPriority 次序补偿；已排则去重）。
void schedule_repeater_tick(int x, int y, int z, int64_t due) {
    if (mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_REPEATER_TICK)) return;
    (void)redstone_schedule(x, y, z, due, MC_REDSTONE_KIND_REPEATER_TICK);
}

uint32_t handle_repeater_rule(mc_chunk_store* store, int x, int y, int z, uint32_t cur_state,
                              uint32_t kind, int64_t now) {
    const int face = repeater_facing(cur_state);
    if (face < 0) return cur_state;
    const int delay = repeater_delay_ticks(cur_state);
    const bool powered = repeater_powered(cur_state);
    const bool locked_now = prop_true(g.repeater.layout, static_cast<uint32_t>(g.repeater.i_locked),
                                      cur_state);
    const bool locked = repeater_locked(store, x, y, z, cur_state);

    if (kind == MC_REDSTONE_KIND_REPEATER_TICK) {
        // TickPriority 次序补偿（见 sched_note 注释）：本中继器是 HIGH（未供电、非
        // EXTREMELY_HIGH），而锁定侧的中继器是 EXTREMELY_HIGH 且其延迟刻在本 tick
        // 到期（尚未执行）→ 把自己重排到本 tick 末尾，让锁定侧先跑（与 vanilla
        // EXTREMELY_HIGH < HIGH 的顺序一致；否则 RP_LOCK 会先通电再被锁）。
        if (!locked && !powered && !repeater_should_prioritize(store, x, y, z, cur_state)) {
            const int sides[2] = {cw_dir(face), ccw_dir(face)};
            bool defer = false;
            for (int si = 0; si < 2 && !defer; ++si) {
                const int sd = sides[si];
                if (sd < 0) continue;
                const int lx = x + kDx[sd], ly = y + kDy[sd], lz = z + kDz[sd];
                const uint32_t ls = get_state(store, lx, ly, lz);
                if (!is_repeater(ls) || repeater_powered(ls)) continue;
                if (repeater_locked(store, lx, ly, lz, ls)) continue;
                if (!repeater_should_turn_on(store, lx, ly, lz, ls)) continue;
                if (!repeater_should_prioritize(store, lx, ly, lz, ls)) continue;
                const int64_t ldue = sched_note_due(lx, ly, lz,
                                                    MC_REDSTONE_KIND_REPEATER_TICK);
                if (ldue == std::numeric_limits<int64_t>::min() || ldue > now) continue;
                defer = true;
            }
            if (defer) {
                // 新 seq 最大 → 同一 due 下排在锁定侧之后；不会丢 tick（最多延后 1 tick，
                // 若锁定侧因故未通电，下一次 tick 仍会按当前输入收敛）。
                (void)redstone_schedule(x, y, z, now + 1, MC_REDSTONE_KIND_REPEATER_TICK);
                return cur_state;
            }
        }
        // DiodeBlock.tick：lock 时不动；解锁后按当前输入收敛（含短脉冲展宽的补偿排刻）。
        if (locked) {
            if (locked_now != locked) {
                ++g.stats.repeater_writes;
                return repeater_set(cur_state, 1, powered ? 1 : 0, delay);
            }
            return cur_state;
        }
        uint32_t st = cur_state;
        if (locked_now) st = repeater_set(st, 0, powered ? 1 : 0, delay);
        const bool should = repeater_should_turn_on(store, x, y, z, cur_state);
        if (powered && !should) {
            st = repeater_set(st, 0, 0, delay);
            ++g.stats.repeater_writes;
            notify_front_around(x, y, z, face, cur_state, st);
            return st;
        }
        if (!powered) {
            st = repeater_set(st, 0, 1, delay);
            if (!should) {
                // DiodeBlock.tick 的补偿排刻：短脉冲被展宽为 delay*2 tick。
                schedule_repeater_tick(x, y, z, now + delay * 2);
            }
            ++g.stats.repeater_writes;
            notify_front_around(x, y, z, face, cur_state, st);
            return st;
        }
        if (st != cur_state) ++g.stats.repeater_writes;
        return st;
    }
    if (kind != 0u) return cur_state;
    // neighborChanged → updateShape(LOCKED) + checkTickOnNeighbor。
    uint32_t st = cur_state;
    if (locked_now != locked) st = repeater_set(cur_state, locked ? 1 : 0, powered ? 1 : 0, delay);
    if (!locked) {
        const bool should = repeater_should_turn_on(store, x, y, z, cur_state);
        if (powered != should) schedule_repeater_tick(x, y, z, now + delay * 2);
    }
    if (st != cur_state) ++g.stats.repeater_writes;
    return st;
}

// ComparatorBlock.checkTickOnNeighbor：输出缓存或 powered 将变化且本 tick 未排过刻 →
// 排 now+2 的 COMPARATOR_TICK。neighborChanged 与容器内容变化通知共用。
void comparator_schedule_if_needed(mc_chunk_store* store, int x, int y, int z,
                                   uint32_t state, int64_t now) {
    const int out_sig = comparator_calculate_output(store, x, y, z, state);
    int cached = comp_cache_get(x, y, z);
    if (cached < 0) cached = 0;
    const bool should = out_sig > 0;
    if (out_sig != cached || comparator_powered(state) != should) {
        if (!mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_COMPARATOR_TICK)) {
            (void)redstone_schedule(x, y, z, now + 2, MC_REDSTONE_KIND_COMPARATOR_TICK);
        }
    }
}

uint32_t handle_comparator_rule(mc_chunk_store* store, int x, int y, int z, uint32_t cur_state,
                                uint32_t kind, int64_t now) {
    const int face = comparator_facing(cur_state);
    if (face < 0) return cur_state;
    const bool powered = comparator_powered(cur_state);
    const int out_sig = comparator_calculate_output(store, x, y, z, cur_state);
    if (kind == MC_REDSTONE_KIND_COMPARATOR_TICK) {
        // ComparatorBlock.refreshOutputState：更新输出缓存 + powered，并通知 front 一带。
        const int old_out = comp_cache_get(x, y, z);
        comp_cache_set(x, y, z, out_sig);
        const bool should = out_sig > 0;
        uint32_t st = cur_state;
        if (powered != should) {
            st = prop_with_bool(g.comparator.layout, g.comparator.i_powered, cur_state, should);
            ++g.stats.comparator_writes;
        }
        if (old_out != out_sig || powered != should) {
            notify_front_around(x, y, z, face, cur_state, st);
        }
        return st;
    }
    if (kind == 0u) {
        // checkTickOnNeighbor：输出缓存或 powered 将变化 → 排 2 tick 刻。
        comparator_schedule_if_needed(store, x, y, z, cur_state, now);
    }
    return cur_state;
}

uint32_t handle_observer_rule(mc_chunk_store* store, int x, int y, int z, uint32_t cur_state,
                              uint32_t kind, uint32_t cause_old, uint32_t cause_new,
                              int64_t now) {
    const int face = observer_facing(cur_state);
    if (redstone_dbg()) {
        static int obs_enter_left = 40;
        if (obs_enter_left > 0) {
            --obs_enter_left;
            std::fprintf(stderr, "[rs-dbg] observer enter (%d,%d,%d) kind=%u face=%d cur=%u\n",
                         x, y, z, kind, face, cur_state);
        }
    }
    if (face < 0) return cur_state;
    if (kind == MC_REDSTONE_KIND_OBSERVER_TICK) {
        // ObserverBlock.tick：powered→false；否则 powered=true 并排 2 tick 后的灭脉冲。
        const bool powered = observer_powered(cur_state);
        if (redstone_dbg()) {
            static int obs_tick_dbg_left = 24;
            if (obs_tick_dbg_left > 0) {
                --obs_tick_dbg_left;
                std::fprintf(stderr,
                             "[rs-dbg] observer tick (%d,%d,%d) powered=%d cur=%u now=%lld "
                             "has_sched=%d\n",
                             x, y, z, powered ? 1 : 0, cur_state,
                             static_cast<long long>(now),
                             mc::world::has_scheduled_tick(x, y, z,
                                                           MC_REDSTONE_KIND_OBSERVER_TICK) ? 1 : 0);
            }
        }
        if (powered) {
            ++g.stats.observer_writes;
            return prop_with_bool(g.observer.layout, g.observer.i_powered, cur_state, false);
        }
        if (!mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_OBSERVER_TICK)) {
            (void)redstone_schedule(x, y, z, now + 2, MC_REDSTONE_KIND_OBSERVER_TICK);
        }
        ++g.stats.observer_writes;
        return prop_with_bool(g.observer.layout, g.observer.i_powered, cur_state, true);
    }
    if (kind != 0u) return cur_state;
    // updateShape：只在 front 邻居（FACING 方向）变化且 !powered 时 startSignal。
    const int fx = x + kDx[face], fy = y + kDy[face], fz = z + kDz[face];
    const uint32_t fs = get_state(store, fx, fy, fz);
    uint32_t cached = 0;
    const bool has = obs_cache_get(x, y, z, &cached);
    bool front_changed = false;
    if (has) {
        front_changed = cached != fs;
    } else {
        // 读档/首次见到：用 cause（本次更新的源方块 old/new）判定是否正是 front 变化。
        front_changed = cause_new == fs && cause_old != cause_new;
    }
    obs_cache_set(x, y, z, fs);
    if (redstone_dbg()) {
        static int obs_dbg_left = 24;
        if (obs_dbg_left > 0) {
            --obs_dbg_left;
            std::fprintf(stderr,
                         "[rs-dbg] observer nbr (%d,%d,%d) kind=%u has=%d cached=%u fs=%u "
                         "front_changed=%d powered=%d co=%u cn=%u now=%lld\n",
                         x, y, z, kind, has ? 1 : 0, cached, fs, front_changed ? 1 : 0,
                         observer_powered(cur_state) ? 1 : 0, cause_old, cause_new,
                         static_cast<long long>(now));
        }
    }
    if (front_changed && !observer_powered(cur_state) &&
        !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_OBSERVER_TICK)) {
        (void)redstone_schedule(x, y, z, now + 2, MC_REDSTONE_KIND_OBSERVER_TICK);
    }
    return cur_state;
}

// ---------------------------------------------------------------------------
// round2 规则：红石火把 lit 反相 + 8/60 tick 烧毁；阳光传感器；压力板
//   RedstoneTorchBlock（Paper 1.21.11 反编译，见 RedstoneTorchBlock.java）：
//     neighborChanged: lit == hasNeighborSignal && !willTickThisTick → scheduleTick(2)
//     tick: lit && hasNeighborSignal → set lit=false；若 isToggledTooFrequently(true)
//           （60 tick 内同一火把 >=8 次）→ 排 160 tick 恢复刻（期间保持熄灭）。
//           !lit && !hasNeighborSignal && !isToggledTooFrequently(false) → lit=true。
//     hasNeighborSignal：立地 = level.hasSignal(pos.below(), DOWN)；
//       墙火把 = level.hasSignal(pos.relative(facing.getOpposite()), facing.getOpposite())。
// ---------------------------------------------------------------------------
// 红石火把 hasNeighborSignal（立地/墙火把各自的取信号位置，见 RedstoneTorchBlock）。
bool torch_has_signal(mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    if (is_torch(state)) {
        // level.hasSignal(pos.below(), DOWN)：下方方块（含导体强信号）在 DOWN 方向 > 0。
        return level_signal(store, x, y - 1, z, kDown, /*allow_wire=*/true) > 0;
    }
    const int facing = wall_torch_facing_dir(state);
    if (facing < 0) return false;
    const int back = opposite_dir(facing);
    return level_signal(store, x + kDx[back], y + kDy[back], z + kDz[back], back,
                        /*allow_wire=*/true) > 0;
}

uint32_t handle_torch_rule(mc_chunk_store* store, int x, int y, int z, uint32_t cur_state,
                           uint32_t kind, int64_t now) {
    const bool standing = is_torch(cur_state);
    const PropLayout& l = standing ? g.torch.layout : g.wall_torch.layout;
    const int i_lit = standing ? g.torch.i_lit : g.wall_torch.i_lit;
    const bool lit = prop_true(l, i_lit, cur_state);
    const bool has_sig = torch_has_signal(store, x, y, z, cur_state);
    if (kind != MC_REDSTONE_KIND_TORCH_TICK && kind != MC_REDSTONE_KIND_TORCH_RECOVER) {
        // neighborChanged：仅当"该翻"且本 tick 未排刻时排 2 tick 延迟刻。
        if (lit == has_sig &&
            !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_TORCH_TICK)) {
            (void)redstone_schedule(x, y, z, now + 2, MC_REDSTONE_KIND_TORCH_TICK);
        }
        return cur_state;
    }
    // tick（含 160 tick 烧毁恢复刻：此时旧翻转已 prune，!lit && !hasSig → 重新点亮）
    torch_toggles_prune(now);
    if (lit) {
        if (has_sig) {
            const bool burned = torch_toggle_record(x, y, z, now);
            ++g.stats.torch_toggles;
            if (burned) {
                ++g.stats.torch_burnouts;
                if (redstone_dbg()) {
                    std::fprintf(stderr, "[redstone] torch burnout (%d,%d,%d) t=%lld\n", x, y, z,
                                 static_cast<long long>(now));
                }
                // 160 tick 后用独立 kind 恢复，避免被期间邻居更新排的 2 tick 刻误认领/清 note。
                (void)redstone_schedule(x, y, z, now + 160,
                                        MC_REDSTONE_KIND_TORCH_RECOVER);
            }
            return prop_with_bool(l, i_lit, cur_state, false);
        }
    } else if (!has_sig && !torch_toggled_too_frequently(x, y, z)) {
        ++g.stats.torch_toggles;
        return prop_with_bool(l, i_lit, cur_state, true);
    }
    return cur_state;
}

// 阳光传感器：每 20 tick（gameTime % 20 == 0 的节拍）按 day_time 更新 power。
// 邻居更新/放置只负责补排下一次节拍；inverted 由交互立即切换并重算。
uint32_t handle_daylight_rule(int x, int y, int z, uint32_t cur_state, uint32_t kind,
                              int64_t now) {
    if (kind != 0u && kind != MC_REDSTONE_KIND_DAYLIGHT_TICK) return cur_state;
    if (kind == 0u) {
        if (!mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_DAYLIGHT_TICK)) {
            const int64_t rem = now % 20;
            const int64_t next = now + (rem == 0 ? 20 : 20 - rem);
            (void)redstone_schedule(x, y, z, next, MC_REDSTONE_KIND_DAYLIGHT_TICK);
        }
        return cur_state;
    }
    const uint32_t target = daylight_state(g.daylight, cur_state, g.day_time);
    (void)redstone_schedule(x, y, z, now + 20, MC_REDSTONE_KIND_DAYLIGHT_TICK);
    if (target != cur_state) {
        ++g.stats.daylight_writes;
        return target;
    }
    return cur_state;
}

// 压力板：规则被触发（邻居更新或 tick_pump 排的 PLATE_TICK）时按实体表重算信号。
uint32_t handle_plate_rule(mc_chunk_store* store, int x, int y, int z, uint32_t cur_state,
                           uint32_t kind, const PlateDesc& plate, int64_t now) {
    (void)now;
    if (kind != 0u && kind != MC_REDSTONE_KIND_PLATE_TICK) return cur_state;
    if (kind == 0u) {
        // BasePressurePlateBlock.canSurvive：下方可支撑（canSupportRigidBlock || canSupportCenter）。
        const uint32_t below = get_state(store, x, y - 1, z);
        if (!sturdy_full(below, kUp) && !sturdy_center(below, kUp)) {
            ++g.stats.support_drops;
            return 0u;
        }
    }
    const int desired = plate_desired_signal(plate, x, y, z);
    if (desired == plate_signal_value(plate, cur_state)) return cur_state;
    ++g.stats.plate_writes;
    return plate_set_signal(plate, cur_state, desired);
}

// ---------------------------------------------------------------------------
// round3 规则：绊线 / 绊线钩
//   绊线：邻居更新只重算四侧连接；TRIPWIRE_TICK（放置/实体进入/10 tick 复核）：
//     实体在碰撞形状内 → powered=true + updateSource + 排 10 tick 复核；
//     实体离开后的复核刻 → powered=false + updateSource；attached 由钩的 calculateState 写入。
//   绊线钩：放置/复核刻 → calculateState；失去支撑掉落；信号 weak=powered?15:0、direct=朝向侧。
// ---------------------------------------------------------------------------
uint32_t handle_tripwire_rule(mc_chunk_store* store, int x, int y, int z, uint32_t cur_state,
                              uint32_t kind, int64_t now) {
    if (kind != 0u && kind != MC_REDSTONE_KIND_TRIPWIRE_TICK) return cur_state;
    if (kind == 0u) {
        const uint32_t ns = tripwire_sides_state(store, x, y, z, cur_state);
        if (ns != cur_state) ++g.stats.tripwire_writes;
        return ns;
    }
    // TRIPWIRE_TICK：先重算四侧；实体检测；更新 powered；updateSource 同步钩/线 attached。
    uint32_t base = tripwire_sides_state(store, x, y, z, cur_state);
    const bool attached = tripwire_attached(cur_state) || tripwire_attached(base);
    const bool inside = tripwire_entity_count(x, y, z, attached) > 0;
    const bool powered = tripwire_powered(cur_state);
    if (inside != powered) {
        base = tw_bool(g.tripwire.layout, g.tripwire.i_powered, base, inside);
    }
    PlanItem items[kPlanCap];
    int n = 0;
    bool sched = false;
    int sx = 0, sy = 0, sz = 0;
    tripwire_update_source(store, x, y, z, base, now, items, &n, &sched, &sx, &sy, &sz);
    // 当前线自身可能出现在计划里（attached 变化）：取出作为返回值，避免二次写。
    bool changed = (base != cur_state);
    int m = 0;
    for (int i = 0; i < n; ++i) {
        if (items[i].x == x && items[i].y == y && items[i].z == z) {
            if (items[i].state != base) {
                base = items[i].state;
                changed = true;
            }
        } else {
            items[m++] = items[i];
        }
    }
    n = m;
    if (n > 0) plan_commit(items, n, now);
    if (changed && base != cur_state) ++g.stats.tripwire_writes;
    // 有实体 → 原版 TripWire.checkPressed 排 10 tick 复核刻（期间离开则在复核刻释放）。
    if (inside && !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
        (void)redstone_schedule(x, y, z, now + 10, MC_REDSTONE_KIND_TRIPWIRE_TICK);
    }
    if (sched && !mc::world::has_scheduled_tick(sx, sy, sz, MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
        (void)redstone_schedule(sx, sy, sz, now + 10, MC_REDSTONE_KIND_TRIPWIRE_TICK);
    }
    return base != cur_state ? base : cur_state;
}

uint32_t handle_tripwire_hook_rule(mc_chunk_store* store, int x, int y, int z,
                                   uint32_t cur_state, uint32_t kind, int64_t now) {
    if (kind != 0u && kind != MC_REDSTONE_KIND_TRIPWIRE_TICK) return cur_state;
    const int facing = hook_facing(cur_state);
    if (facing < 0) return cur_state;
    const int back = opposite_dir(facing);
    const uint32_t support =
        get_state(store, x + kDx[back], y + kDy[back], z + kDz[back]);
    if (!sturdy_full(support, facing)) {
        ++g.stats.support_drops;
        return 0u;
    }
    if (kind == 0u) return cur_state;
    // TRIPWIRE_TICK：放置/复核 → calculateState(attaching=false, searchRange=-1)。
    PlanItem items[kPlanCap];
    int n = 0;
    bool sched = false;
    tripwire_calculate(store, x, y, z, cur_state, /*attaching=*/false, /*search_range=*/-1,
                       /*has_override=*/false, 0u, now, items, &n, &sched);
    uint32_t base = cur_state;
    bool changed = false;
    int m = 0;
    for (int i = 0; i < n; ++i) {
        if (items[i].x == x && items[i].y == y && items[i].z == z) {
            base = items[i].state;
            changed = true;
        } else {
            items[m++] = items[i];
        }
    }
    n = m;
    if (n > 0) plan_commit(items, n, now);
    if (changed) ++g.stats.hook_writes;
    if (sched && !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
        (void)redstone_schedule(x, y, z, now + 10, MC_REDSTONE_KIND_TRIPWIRE_TICK);
    }
    return base;
}

uint32_t rule_button(void* ctx, int x, int y, int z, uint32_t cur_state, uint32_t cause_old,
                     uint32_t cause_new, uint32_t kind) {
    (void)ctx;
    mc_chunk_store* store = g.store;
    const int64_t now = current_tick64();
    // 只有真正到期的本模块延迟刻才算事件；引擎传播给邻居的非 0 kind 按邻居更新处理
    // （见 effective_kind 注释）。
    kind = effective_kind(x, y, z, kind, now, kComponentKinds);

    if (is_tripwire(cur_state)) return handle_tripwire_rule(store, x, y, z, cur_state, kind, now);
    if (is_hook(cur_state)) return handle_tripwire_hook_rule(store, x, y, z, cur_state, kind, now);

    // ---- 按钮到点复位 ----
    if (const FaceDesc* btn = button_of(cur_state)) {
        if (kind != MC_REDSTONE_KIND_BUTTON_RELEASE && kind != 0u) return cur_state;
        if (kind == MC_REDSTONE_KIND_BUTTON_RELEASE) {
            if (!prop_true(btn->layout, btn->i_powered, cur_state)) return cur_state;
            ++g.stats.button_releases;
            return prop_with_bool(btn->layout, btn->i_powered, cur_state, false);
        }
        // neighborChanged → FaceAttached updateShape：失去支撑掉落。
        if (!face_attached_supported(store, *btn, x, y, z, cur_state)) {
            ++g.stats.support_drops;
            return 0u;
        }
        return cur_state;
    }
    if (is_lever(cur_state)) {
        if (kind != 0u) return cur_state;
        if (!face_attached_supported(store, g.lever, x, y, z, cur_state)) {
            ++g.stats.support_drops;
            return 0u;
        }
        return cur_state;
    }
    if (is_wall_torch(cur_state) || is_torch(cur_state)) {
        if (kind != 0u && kind != MC_REDSTONE_KIND_TORCH_TICK &&
            kind != MC_REDSTONE_KIND_TORCH_RECOVER) {
            return cur_state;
        }
        if (is_wall_torch(cur_state)) {
            if (!wall_torch_supported(store, x, y, z, cur_state)) {
                ++g.stats.support_drops;
                return 0u;
            }
        } else if (!standing_redstone_torch_supported(store, x, y, z)) {
            ++g.stats.support_drops;
            return 0u;
        }
        return handle_torch_rule(store, x, y, z, cur_state, kind, now);
    }
    if (is_daylight(cur_state)) return handle_daylight_rule(x, y, z, cur_state, kind, now);
    if (const PlateDesc* plate = plate_of(cur_state)) {
        return handle_plate_rule(store, x, y, z, cur_state, kind, *plate, now);
    }
    if (is_repeater(cur_state)) return handle_repeater_rule(store, x, y, z, cur_state, kind, now);
    if (is_comparator(cur_state)) {
        return handle_comparator_rule(store, x, y, z, cur_state, kind, now);
    }
    if (is_observer(cur_state)) {
        return handle_observer_rule(store, x, y, z, cur_state, kind, cause_old, cause_new, now);
    }
    if (is_hopper(cur_state)) {
        if (kind != 0u && kind != MC_REDSTONE_KIND_HOPPER_CHECK) return cur_state;
        // HopperBlock.checkPoweredState：enabled = !hasNeighborSignal。
        const bool enabled_now = prop_true(g.hopper.layout, g.hopper.i_enabled, cur_state);
        const bool enabled_new = !has_neighbor_signal(store, x, y, z);
        if (enabled_now == enabled_new) return cur_state;
        return hopper_set_enabled(cur_state, enabled_new);
    }
    if (is_piston_head(cur_state)) {
        if (kind != 0u && kind != MC_REDSTONE_KIND_PISTON_CHECK) return cur_state;
        const int facing = dir_of_digits(g.piston_head.d, g.piston_head.layout,
                                         g.piston_head.i_facing, cur_state);
        if (facing < 0) return cur_state;
        const int bx = x - kDx[facing], by = y - kDy[facing], bz = z - kDz[facing];
        const uint32_t base = get_state(store, bx, by, bz);
        if (!is_piston(base)) {
            ++g.stats.support_drops;
            return 0u;
        }
        const PistonDesc& pd = is_sticky_piston_block(base) ? g.sticky_piston : g.piston;
        const int bf = dir_of_digits(pd.d, pd.layout, pd.i_facing, base);
        if (bf != facing || !prop_true(pd.layout, pd.i_extended, base)) {
            ++g.stats.support_drops;
            return 0u;
        }
        return cur_state;
    }
    if (is_piston(cur_state)) {
        if (kind != 0u && kind != MC_REDSTONE_KIND_PISTON_CHECK) return cur_state;
        if (redstone_dbg()) {
            std::fprintf(stderr, "[rs-dbg] rule_button piston (%d,%d,%d) kind=%u state=%u\n",
                         x, y, z, kind, cur_state);
        }
        if (!g.meta_ok || store == nullptr) return cur_state;  // 元数据未校验：不执行活塞
        bool moved = false;
        return piston_update(store, x, y, z, cur_state, &moved);
    }
    return cur_state;
}

// ---------------------------------------------------------------------------
// 交互：按下登记环（连接线程 push / tick 线程 pump）
// ---------------------------------------------------------------------------
constexpr uint32_t kPressRingCap = 256;

struct PressRing {
    std::mutex mu;
    int x[kPressRingCap] = {};
    int y[kPressRingCap] = {};
    int z[kPressRingCap] = {};
    uint16_t delay[kPressRingCap] = {};
    uint32_t head = 0, tail = 0;  // 环形（tail-head 为使用量）
    uint64_t dropped = 0;
};
PressRing g_press;

void press_push(int x, int y, int z, int release_ticks) {
    std::lock_guard<std::mutex> guard(g_press.mu);
    if (g_press.tail - g_press.head >= kPressRingCap) {
        ++g_press.dropped;  // 极端情况：登记丢失（按钮已按下，靠交互重按补救）
        return;
    }
    const uint32_t slot = g_press.tail & (kPressRingCap - 1u);
    g_press.x[slot] = x;
    g_press.y[slot] = y;
    g_press.z[slot] = z;
    g_press.delay[slot] = static_cast<uint16_t>(release_ticks);
    ++g_press.tail;
}

// 比较器切模式等"同 tick 立即 refreshOutputState"的登记环（连接线程 push / tick 线程 pump）。
constexpr uint32_t kRefreshRingCap = 64u;
struct RefreshRing {
    std::mutex mu;
    int x[kRefreshRingCap] = {};
    int y[kRefreshRingCap] = {};
    int z[kRefreshRingCap] = {};
    uint32_t head = 0, tail = 0;
    uint64_t dropped = 0;
};
RefreshRing g_refresh;

void refresh_push(int x, int y, int z) {
    std::lock_guard<std::mutex> guard(g_refresh.mu);
    if (g_refresh.tail - g_refresh.head >= kRefreshRingCap) {
        ++g_refresh.dropped;
        return;
    }
    const uint32_t slot = g_refresh.tail & (kRefreshRingCap - 1u);
    g_refresh.x[slot] = x;
    g_refresh.y[slot] = y;
    g_refresh.z[slot] = z;
    ++g_refresh.tail;
}

// ---------------------------------------------------------------------------
// 安装期自检：解码→重组 往返 == 原 state；默认状态和边界状态各抽查。
// ---------------------------------------------------------------------------
bool roundtrip_ok(const PropLayout& l) {
    const uint32_t span = mc_reg_block_max_state(l.block) - l.min_state + 1u;
    const uint32_t sample = span > 64u ? 64u : span;
    uint32_t digits[kMaxProps] = {};
    for (uint32_t s = 0; s < sample; ++s) {
        const uint32_t state = l.min_state + (s * (span / sample));
        for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
        uint32_t back = l.min_state;
        for (uint32_t i = 0; i < l.pc; ++i) back += digits[i] * l.stride[i];
        if (back != state) return false;
        // 属性名/值名可读
        for (uint32_t i = 0; i < l.pc; ++i) {
            if (mc_reg_prop_value_name(l.block, i, digits[i]) == nullptr) return false;
        }
    }
    // 默认状态可解且重组一致
    const uint32_t def = mc_reg_block_default_state(l.block);
    if (def < l.min_state || def > mc_reg_block_max_state(l.block)) return false;
    return true;
}

// 1.21.11 各 Block.getAnalogOutputSignal。按属性名和值名建表，不假设 level 从 0
// 起算，也不把 facing、waterlogged、powered 等无关属性混入读数。
bool init_state_analog() {
    g_state_analog.fill(-1);
    uint32_t bulb_count = 0;
    for (uint32_t b = 0; b < mc_reg_block_count(); ++b) {
        const char* raw = mc_reg_block_name(b);
        if (raw == nullptr) return false;
        const std::string_view name(raw);
        // Blocks.java 的 isRedstoneConductor(Blocks::never) 优先于默认态 FULL 近似。
        if (b < kMetaBlocks) {
            g.comparator_insulator[b] = name == "glass" || name.ends_with("_glass") ||
                name.ends_with("_leaves") || name == "ice" || name == "frosted_ice" ||
                name == "glowstone" || name == "sea_lantern" || name == "beacon" ||
                name == "observer" || name.ends_with("copper_grate");
        }
        const char* property = nullptr;
        int constant = -1;
        if (name == "cauldron") constant = 0;
        else if (name == "lava_cauldron") constant = 3;
        else if (name.ends_with("candle_cake")) constant = 14;
        else if (name == "water_cauldron" || name == "powder_snow_cauldron" || name == "composter") property = "level";
        else if (name == "cake") property = "bites";
        else if (name == "respawn_anchor") property = "charges";
        else if (name == "bee_nest" || name == "beehive") property = "honey_level";
        else if (name == "end_portal_frame") property = "eye";
        else if (name.ends_with("copper_bulb")) property = "lit";
        else if (name.ends_with("copper_golem_statue")) property = "copper_golem_pose";
        else continue;

        const uint32_t first = mc_reg_block_min_state(b), last = mc_reg_block_max_state(b);
        if (first > last || last >= g_state_analog.size()) return false;
        if (property == nullptr) {
            std::fill_n(g_state_analog.data() + first, last - first + 1u, static_cast<int8_t>(constant));
            continue;
        }
        PropLayout layout;
        if (layout_init(b, &layout) != 0 || !roundtrip_ok(layout)) return false;
        const int index = prop_index(layout, property);
        if (index < 0) return false;
        const auto prop = static_cast<uint32_t>(index);
        if (name.ends_with("copper_bulb")) {
            // 复用比较器的 lit 布局，另校验 powered；不依赖状态 ID 的排列或布尔值顺序。
            const int power = prop_index(layout, "powered");
            if (b >= kMetaBlocks || bulb_count >= g.bulbs.size() || power < 0) return false;
            for (const int i : {index, power}) {
                const auto p = static_cast<uint32_t>(i);
                if (layout.nv[p] != 2u || value_digit(layout, p, "true") < 0 ||
                    value_digit(layout, p, "false") < 0) return false;
            }
            g.bulbs[bulb_count++] = {layout, index, power};
            g.bulb_slot[b] = static_cast<uint8_t>(bulb_count);
        }
        for (uint32_t state = first; state <= last; ++state) {
            const char* label = mc_reg_prop_value_name(b, prop, digit_of(layout, prop, state));
            if (label == nullptr) return false;
            const std::string_view value(label);
            int signal = -1;
            if (value == "true" || value == "false") signal = value == "true" ? 15 : 0;
            else if (value == "standing") signal = 1;
            else if (value == "sitting") signal = 2;
            else if (value == "running") signal = 3;
            else if (value == "star") signal = 4;
            else if (value.size() == 1 && value[0] >= '0' && value[0] <= '8') {
                const int n = value[0] - '0';
                if (name == "cake") signal = (7 - n) * 2;
                else if (name == "respawn_anchor") signal = n * 15 / 4;
                else signal = n;
            }
            if (signal < 0 || signal > 15) return false;
            g_state_analog[state] = static_cast<int8_t>(signal);
        }
    }
    return bulb_count == g.bulbs.size();
}

bool init_wire(const char* name) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    g.wire.block = static_cast<uint32_t>(b);
    if (layout_init(g.wire.block, &g.wire.layout) != 0) return false;
    g.wire.i_east = prop_index(g.wire.layout, "east");
    g.wire.i_north = prop_index(g.wire.layout, "north");
    g.wire.i_south = prop_index(g.wire.layout, "south");
    g.wire.i_west = prop_index(g.wire.layout, "west");
    g.wire.i_power = prop_index(g.wire.layout, "power");
    if (g.wire.i_east < 0 || g.wire.i_north < 0 || g.wire.i_south < 0 || g.wire.i_west < 0 ||
        g.wire.i_power < 0)
        return false;
    if (g.wire.layout.nv[static_cast<uint32_t>(g.wire.i_power)] != 16u) return false;
    // RedstoneSide 值名必须是 up/side/none（按 blocks.json 值序 0/1/2）
    if (value_digit(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), "up") < 0 ||
        value_digit(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), "side") < 0 ||
        value_digit(g.wire.layout, static_cast<uint32_t>(g.wire.i_east), "none") < 0)
        return false;
    return roundtrip_ok(g.wire.layout);
}

bool init_simple(const char* name, SimpleDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_lit = prop_index(out->layout, "lit");
    if (out->i_lit < 0) return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_lit), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_lit), "false") < 0)
        return false;
    return roundtrip_ok(out->layout);
}

bool init_torch_wall(const char* name, TorchWallDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_lit = prop_index(out->layout, "lit");
    if (out->i_facing < 0 || out->i_lit < 0) return false;
    out->d_north = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "north");
    out->d_south = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "south");
    out->d_west = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "west");
    out->d_east = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "east");
    if (out->d_north < 0 || out->d_south < 0 || out->d_west < 0 || out->d_east < 0) return false;
    return roundtrip_ok(out->layout);
}

bool init_face(const char* name, FaceDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_face = prop_index(out->layout, "face");
    out->i_facing = prop_index(out->layout, "facing");
    out->i_powered = prop_index(out->layout, "powered");
    if (out->i_face < 0 || out->i_facing < 0 || out->i_powered < 0) return false;
    out->d_floor = value_digit(out->layout, static_cast<uint32_t>(out->i_face), "floor");
    out->d_wall = value_digit(out->layout, static_cast<uint32_t>(out->i_face), "wall");
    out->d_ceiling = value_digit(out->layout, static_cast<uint32_t>(out->i_face), "ceiling");
    out->d_north = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "north");
    out->d_south = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "south");
    out->d_west = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "west");
    out->d_east = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), "east");
    if (out->d_floor < 0 || out->d_north < 0 || out->d_south < 0 || out->d_west < 0 ||
        out->d_east < 0 || out->d_ceiling < 0)
        return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "false") < 0)
        return false;
    return roundtrip_ok(out->layout);
}

const char* kDirNames[6] = {"down", "up", "north", "south", "west", "east"};

// 填充 digit→dir 表；horizontal=true 时只填 4 个水平方向（down/up 保持 -1）。
bool fill_dir_digits(const PropLayout& l, int i_facing, bool horizontal, int d[6]) {
    for (int dir = 0; dir < 6; ++dir) d[dir] = -1;
    for (int dir = 0; dir < 6; ++dir) {
        if (horizontal && (dir == kDown || dir == kUp)) continue;
        const int digit = value_digit(l, static_cast<uint32_t>(i_facing), kDirNames[dir]);
        if (digit < 0) return false;
        d[dir] = digit;
    }
    return true;
}

bool init_repeater(const char* name, RepeaterDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_delay = prop_index(out->layout, "delay");
    out->i_locked = prop_index(out->layout, "locked");
    out->i_powered = prop_index(out->layout, "powered");
    if (out->i_facing < 0 || out->i_delay < 0 || out->i_locked < 0 || out->i_powered < 0) {
        return false;
    }
    if (!fill_dir_digits(out->layout, out->i_facing, /*horizontal=*/true, out->d)) return false;
    if (out->layout.nv[static_cast<uint32_t>(out->i_delay)] != 4u) return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_locked), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_locked), "false") < 0) {
        return false;
    }
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "false") < 0) {
        return false;
    }
    return roundtrip_ok(out->layout);
}

bool init_comparator(const char* name, ComparatorDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_mode = prop_index(out->layout, "mode");
    out->i_powered = prop_index(out->layout, "powered");
    if (out->i_facing < 0 || out->i_mode < 0 || out->i_powered < 0) return false;
    if (!fill_dir_digits(out->layout, out->i_facing, /*horizontal=*/true, out->d)) return false;
    out->d_compare = value_digit(out->layout, static_cast<uint32_t>(out->i_mode), "compare");
    out->d_subtract = value_digit(out->layout, static_cast<uint32_t>(out->i_mode), "subtract");
    if (out->d_compare < 0 || out->d_subtract < 0) return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "false") < 0) {
        return false;
    }
    return roundtrip_ok(out->layout);
}

bool init_observer(const char* name, ObserverDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_powered = prop_index(out->layout, "powered");
    if (out->i_facing < 0 || out->i_powered < 0) return false;
    if (!fill_dir_digits(out->layout, out->i_facing, /*horizontal=*/false, out->d)) return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "false") < 0) {
        return false;
    }
    return roundtrip_ok(out->layout);
}

bool init_piston(const char* name, PistonDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_extended = prop_index(out->layout, "extended");
    if (out->i_facing < 0 || out->i_extended < 0) return false;
    if (!fill_dir_digits(out->layout, out->i_facing, /*horizontal=*/false, out->d)) return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_extended), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_extended), "false") < 0) {
        return false;
    }
    return roundtrip_ok(out->layout);
}

bool init_piston_head(const char* name, PistonHeadDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_short = prop_index(out->layout, "short");
    out->i_type = prop_index(out->layout, "type");
    if (out->i_facing < 0 || out->i_short < 0 || out->i_type < 0) return false;
    if (!fill_dir_digits(out->layout, out->i_facing, /*horizontal=*/false, out->d)) return false;
    out->d_normal = value_digit(out->layout, static_cast<uint32_t>(out->i_type), "normal");
    out->d_sticky = value_digit(out->layout, static_cast<uint32_t>(out->i_type), "sticky");
    if (out->d_normal < 0 || out->d_sticky < 0) return false;
    if (value_digit(out->layout, static_cast<uint32_t>(out->i_short), "true") < 0 ||
        value_digit(out->layout, static_cast<uint32_t>(out->i_short), "false") < 0) {
        return false;
    }
    return roundtrip_ok(out->layout);
}

bool init_hopper(const char* name, HopperDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_enabled = prop_index(out->layout, "enabled");
    if (out->i_facing < 0 || out->i_enabled < 0) return false;
    // 漏斗 facing 只有 5 个方向（down/north/south/west/east，无 up）——逐方向填存在的 digit。
    for (int dir = 0; dir < 6; ++dir) {
        out->d[dir] = value_digit(out->layout, static_cast<uint32_t>(out->i_facing), kDirNames[dir]);
    }
    if (out->d[kDown] < 0) return false;
    out->d_true = value_digit(out->layout, static_cast<uint32_t>(out->i_enabled), "true");
    out->d_false = value_digit(out->layout, static_cast<uint32_t>(out->i_enabled), "false");
    if (out->d_true < 0 || out->d_false < 0) return false;
    return roundtrip_ok(out->layout);
}

bool init_daylight(const char* name, DaylightDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_inverted = prop_index(out->layout, "inverted");
    out->i_power = prop_index(out->layout, "power");
    if (out->i_inverted < 0 || out->i_power < 0) return false;
    out->d_inv_true = value_digit(out->layout, static_cast<uint32_t>(out->i_inverted), "true");
    out->d_inv_false = value_digit(out->layout, static_cast<uint32_t>(out->i_inverted), "false");
    if (out->d_inv_true < 0 || out->d_inv_false < 0) return false;
    if (out->layout.nv[static_cast<uint32_t>(out->i_power)] != 16u) return false;
    return roundtrip_ok(out->layout);
}

bool init_plate(const char* name, PlateDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_powered = prop_index(out->layout, "powered");
    out->i_power = prop_index(out->layout, "power");
    if (out->i_power >= 0) {
        if (out->layout.nv[static_cast<uint32_t>(out->i_power)] != 16u) return false;
        out->weighted = true;
        out->max_weight =
            std::strcmp(name, "light_weighted_pressure_plate") == 0 ? 15u : 150u;
    } else if (out->i_powered >= 0) {
        out->weighted = false;
        out->d_true = value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "true");
        out->d_false = value_digit(out->layout, static_cast<uint32_t>(out->i_powered), "false");
        if (out->d_true < 0 || out->d_false < 0) return false;
    } else {
        return false;
    }
    return roundtrip_ok(out->layout);
}

// 数据驱动收集所有 *_pressure_plate（石/木/铜/金/铁等；1.21.11 无 wooden_pressure_plate，
// 木制即 oak/spruce/... 各木材压力板 = PressurePlateBlock）。
void collect_plates() {
    g.plate_count = 0;
    const uint32_t blocks = mc_reg_block_count();
    for (uint32_t b = 0; b < blocks && g.plate_count < kMaxPlates; ++b) {
        const char* name = mc_reg_block_name(b);
        if (name == nullptr) continue;
        const std::size_t len = std::strlen(name);
        if (len < 14u || std::strcmp(name + len - 14u, "pressure_plate") != 0) continue;
        PlateDesc d;
        if (!init_plate(name, &d) || d.block != b) continue;
        g.plates[g.plate_count++] = d;
    }
}

bool init_tripwire(const char* name, TripwireDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_attached = prop_index(out->layout, "attached");
    out->i_disarmed = prop_index(out->layout, "disarmed");
    out->i_east = prop_index(out->layout, "east");
    out->i_north = prop_index(out->layout, "north");
    out->i_powered = prop_index(out->layout, "powered");
    out->i_south = prop_index(out->layout, "south");
    out->i_west = prop_index(out->layout, "west");
    if (out->i_attached < 0 || out->i_disarmed < 0 || out->i_east < 0 || out->i_north < 0 ||
        out->i_powered < 0 || out->i_south < 0 || out->i_west < 0) {
        return false;
    }
    static const int kBoolProps[] = {0, 1, 2, 3, 4, 5, 6};
    (void)kBoolProps;
    return roundtrip_ok(out->layout);
}

bool init_hook(const char* name, HookDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_attached = prop_index(out->layout, "attached");
    out->i_facing = prop_index(out->layout, "facing");
    out->i_powered = prop_index(out->layout, "powered");
    if (out->i_attached < 0 || out->i_facing < 0 || out->i_powered < 0) return false;
    if (!fill_dir_digits(out->layout, out->i_facing, /*horizontal=*/true, out->d)) return false;
    if (out->d[kNorth] < 0 || out->d[kSouth] < 0 || out->d[kWest] < 0 || out->d[kEast] < 0) {
        return false;
    }
    return roundtrip_ok(out->layout);
}

bool init_moving_piston(const char* name, MovingPistonDesc* out) {
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;
    out->block = static_cast<uint32_t>(b);
    if (layout_init(out->block, &out->layout) != 0) return false;
    out->i_facing = prop_index(out->layout, "facing");
    out->i_type = prop_index(out->layout, "type");
    if (out->i_facing < 0 || out->i_type < 0) return false;
    if (!fill_dir_digits(out->layout, out->i_facing, /*horizontal=*/false, out->d)) return false;
    out->d_normal = value_digit(out->layout, static_cast<uint32_t>(out->i_type), "normal");
    out->d_sticky = value_digit(out->layout, static_cast<uint32_t>(out->i_type), "sticky");
    if (out->d_normal < 0 || out->d_sticky < 0) return false;
    return roundtrip_ok(out->layout);
}

bool meta_validate() {
    if (mc_reg_block_count() != kMetaBlocks) return false;
    uint32_t h = 0x811C9DC5u;
    for (uint32_t b = 0; b < kMetaBlocks; ++b) {
        const char* n = mc_reg_block_name(b);
        if (n == nullptr) return false;
        for (const unsigned char* p = reinterpret_cast<const unsigned char*>(n); *p; ++p) {
            h = (h ^ *p) * 0x01000193u;
        }
        h = (h ^ 0u) * 0x01000193u;
    }
    return h == kMetaNameHash;
}

uint32_t find_block_or_zero(const char* name) {
    const int32_t b = mc_reg_find_block(name);
    return b < 0 ? 0u : static_cast<uint32_t>(b);
}

void collect_trapdoors() {
    std::memset(g.trapdoor_bits, 0, sizeof(g.trapdoor_bits));
    const uint32_t blocks = mc_reg_block_count();
    for (uint32_t b = 0; b < blocks && b < 2048u; ++b) {
        const char* name = mc_reg_block_name(b);
        if (name == nullptr) continue;
        const std::size_t len = std::strlen(name);
        if (len >= 8u && std::strcmp(name + len - 8u, "trapdoor") == 0) {
            g.trapdoor_bits[b >> 3] |= static_cast<uint8_t>(1u << (b & 7u));
        }
    }
}

bool source_add(const char* name) {
    if (g.source_count >= kMaxSources) return false;
    const int32_t b = mc_reg_find_block(name);
    if (b < 0) return false;  // 该方块不存在：跳过（不伪造）
    g.sources[g.source_count++] = static_cast<uint32_t>(b);
    return true;
}

void source_add_optional(const char* name) { (void)source_add(name); }

// 按名字后缀收集按钮（数据驱动：所有属性为 face/facing/powered 的 button 方块）。
void collect_buttons(void) {
    const uint32_t blocks = mc_reg_block_count();
    for (uint32_t b = 0; b < blocks && g.button_count < kMaxButtons; ++b) {
        const char* name = mc_reg_block_name(b);
        if (name == nullptr) continue;
        const char* suffix = std::strstr(name, "button");
        if (suffix == nullptr) continue;
        if (mc_reg_prop_count(b) != 3u) continue;
        FaceDesc d;
        if (!init_face(name, &d)) continue;
        if (d.block != b) continue;
        // stone_button / polished_blackstone_button = 20 tick；其余（木/竹/绯红/诡异等）= 30 tick
        // （Blocks.java: new ButtonBlock(BlockSetType.STONE, 20, ...) / 其余 30）。
        d.release_ticks = (std::strcmp(name, "stone_button") == 0 ||
                           std::strcmp(name, "polished_blackstone_button") == 0)
                              ? 20
                              : 30;
        g.buttons[g.button_count++] = d;
        uint32_t slot = b & (kButtonSlots - 1u);
        while (g.button_slots[slot] != 0u) slot = (slot + 1u) & (kButtonSlots - 1u);
        g.button_slots[slot] = static_cast<uint8_t>(g.button_count);
    }
}

void notify_analog_change(mc_chunk_store* store, int x, int y, int z, int64_t now);

// ---------------------------------------------------------------------------
// 世界变更通知实现（见 redstone.h）。
//   placement_ticks=true  = 玩家/物品放置语义（vanilla setPlacedBy/getStateForPlacement）：
//       新放下的中继器/比较器在 shouldTurnOn 时 scheduleTick(1)，新放下的灯补一次 1 tick
//       点灯复核（网络放块/物品放置/插件 setType 走这里）。
//   placement_ticks=false = /setblock·/fill·探针语义：Paper 的 setblock 不调用 setPlacedBy，
//       只靠邻居更新触发延迟刻（由引擎邻居通知驱动）；这样 C++ 探针与 Paper oracle
//       的 tick 对齐，也避免 /setblock 放置的中继器比 oracle 早 1 tick 通电。
// ---------------------------------------------------------------------------
void on_world_change_impl(int x, int y, int z, uint32_t old_state, uint32_t new_state,
                          bool placement_ticks) {
    if (!g.ready || g.store == nullptr) return;
    // CopperBulbBlock.onPlace 也适用于 /setblock。普通六邻居通知不含自身，
    // 新放入已有电源旁时只补一次本格检查（kind=0，走同一更新规则，不引入延迟类型）。
    if (new_state != 0u) {
        const uint32_t block = block_of(new_state);
        if (const BulbDesc* bulb = bulb_for_block(block); bulb && block != block_of(old_state) &&
            prop_true(bulb->layout, bulb->powered, new_state) != has_neighbor_signal(g.store, x, y, z)) {
            (void)mc_world_updates_schedule_at(x, y, z, current_tick64(), 0u);
        }
    }
    // 六邻居更新到导体即停止；状态源变更或移除还要通知导体另一侧的比较器。
    // 空闲时宿主会跳过 updates_tick，不能以过期的引擎刻为两刻延迟的起点。
    if (state_analog_signal(old_state) != state_analog_signal(new_state)) {
        notify_analog_change(g.store, x, y, z, std::max(g.pump_tick, current_tick64()));
    }
    // moving_piston 被外部覆盖/已落终态：清掉遗留动画终态（动画自身落终态时已 take 过）。
    if (is_moving_piston(old_state)) anim_forget(x, y, z);
    if (placement_ticks && mc_world_updates_ready() != 0) {
        const int64_t now = current_tick64();
        if (is_repeater(new_state) && !is_repeater(old_state)) {
            const int face = repeater_facing(new_state);
            if (face >= 0) {
                const bool should = repeater_should_turn_on(g.store, x, y, z, new_state);
                const bool locked_now = repeater_locked(g.store, x, y, z, new_state);
                const bool state_locked = prop_true(
                    g.repeater.layout, static_cast<uint32_t>(g.repeater.i_locked), new_state);
                if (should || (locked_now && !state_locked)) {
                    schedule_repeater_tick(x, y, z, now + 1);
                }
            }
        } else if (is_comparator(new_state) && !is_comparator(old_state)) {
            if (comparator_calculate_output(g.store, x, y, z, new_state) > 0 &&
                !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_COMPARATOR_TICK)) {
                (void)redstone_schedule(x, y, z, now + 1,
                                        MC_REDSTONE_KIND_COMPARATOR_TICK);
            }
        } else if (is_lamp(new_state) && !is_lamp(old_state)) {
            if (has_neighbor_signal(g.store, x, y, z) &&
                !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_LAMP_ON_CHECK)) {
                (void)redstone_schedule(x, y, z, now + 1,
                                        MC_REDSTONE_KIND_LAMP_ON_CHECK);
            }
        }
    }
    // 观察者放置：记录 front 初始状态（之后 front 变化才起振）。
    if (is_observer(new_state) && !is_observer(old_state)) {
        const int face = observer_facing(new_state);
        if (face >= 0) {
            obs_cache_set(x, y, z, get_state(g.store, x + kDx[face], y + kDy[face],
                                             z + kDz[face]));
        }
    }
    // 比较器被替换/移除：清缓存（置 0）。
    if (is_comparator(old_state) && !is_comparator(new_state)) comp_cache_forget(x, y, z);
    // 红石火把放置：原版 onPlace → notifyNeighbors 会在邻居链上把 neighborChanged 传回
    // 自己；条件与 neighborChanged 一致：lit == hasNeighborSignal 才排 2 tick 刻
    // （放在已供电方块上会在 2 tick 后熄灭；放在未供电方块上不排无效刻）。
    if ((is_torch(new_state) || is_wall_torch(new_state)) &&
        !(is_torch(old_state) || is_wall_torch(old_state)) &&
        mc_world_updates_ready() != 0 &&
        !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_TORCH_TICK) &&
        !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_TORCH_RECOVER)) {
        const PropLayout& tl = is_torch(new_state) ? g.torch.layout : g.wall_torch.layout;
        const int ti = is_torch(new_state) ? g.torch.i_lit : g.wall_torch.i_lit;
        const bool lit = prop_true(tl, ti, new_state);
        if (lit == torch_has_signal(g.store, x, y, z, new_state)) {
            (void)redstone_schedule(x, y, z, current_tick64() + 2,
                                    MC_REDSTONE_KIND_TORCH_TICK);
        }
    }
    // 阳光传感器放置/替换：排下一次 20 tick 节拍（若已被邻居规则排过则跳过）。
    if (is_daylight(new_state) && mc_world_updates_ready() != 0 &&
        !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_DAYLIGHT_TICK)) {
        const int64_t now = current_tick64();
        const int64_t rem = now % 20;
        (void)redstone_schedule(x, y, z, now + (rem == 0 ? 20 : 20 - rem),
                                MC_REDSTONE_KIND_DAYLIGHT_TICK);
    }
    // 压力板登记（实体踩踏在 tick_pump 里按实体表重算）。
    if (plate_of(new_state) != nullptr) plate_track_add(x, y, z);
    // ---- round3：绊线/绊线钩 放置与破坏重算（onPlace / affectNeighborsAfterRemoval）----
    {
        const int64_t now = current_tick64();
        if (is_tripwire(new_state) && !is_tripwire(old_state)) {
            tripwire_track_add(x, y, z);
            if (mc_world_updates_ready() != 0 &&
                !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
                (void)redstone_schedule(x, y, z, now, MC_REDSTONE_KIND_TRIPWIRE_TICK);
            }
        } else if (is_hook(new_state) && !is_hook(old_state)) {
            if (mc_world_updates_ready() != 0 &&
                !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
                (void)redstone_schedule(x, y, z, now, MC_REDSTONE_KIND_TRIPWIRE_TICK);
            }
        } else if (is_tripwire(old_state) && !is_tripwire(new_state)) {
            // TripWireBlock.affectNeighborsAfterRemoval：updateSource(state.setValue(POWERED,true))
            if (mc_world_updates_ready() != 0) {
                const uint32_t ov =
                    tw_bool(g.tripwire.layout, g.tripwire.i_powered, old_state, true);
                PlanItem items[kPlanCap];
                int n = 0;
                bool sched = false;
                int sx = 0, sy = 0, sz = 0;
                tripwire_update_source(g.store, x, y, z, ov, now, items, &n, &sched, &sx, &sy,
                                       &sz);
                if (n > 0) plan_commit(items, n, now);
                if (sched && !mc::world::has_scheduled_tick(sx, sy, sz,
                                                            MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
                    (void)redstone_schedule(sx, sy, sz, now + 10,
                                            MC_REDSTONE_KIND_TRIPWIRE_TICK);
                }
            }
        } else if (is_hook(old_state) && !is_hook(new_state)) {
            // TripWireHookBlock.affectNeighborsAfterRemoval：attached||powered → calculateState(attaching=true)
            if (mc_world_updates_ready() != 0 &&
                (hook_attached(old_state) || hook_powered(old_state))) {
                PlanItem items[kPlanCap];
                int n = 0;
                bool sched = false;
                tripwire_calculate(g.store, x, y, z, old_state, /*attaching=*/true, -1,
                                   /*has_override=*/false, 0u, now, items, &n, &sched);
                if (n > 0) plan_commit(items, n, now);
            }
        }
    }
    // 漏斗放置/被活塞移到新位置：onPlace → checkPoweredState（enabled = !hasNeighborSignal）；
    // 已有漏斗的 enabled 翻转由邻居规则自己处理，这里不重复排刻。
    if (is_hopper(new_state) && !is_hopper(old_state) && mc_world_updates_ready() != 0 &&
        !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_HOPPER_CHECK)) {
        (void)redstone_schedule(x, y, z, current_tick64(),
                                MC_REDSTONE_KIND_HOPPER_CHECK);
    }
    // 活塞登记：放置时排一次 checkIfExtend（原版 onPlace/setPlacedBy）；拆除时注销。
    if (is_piston(new_state)) {
        const bool placed = !is_piston(old_state);
        piston_register(x, y, z);
        if (placed && mc_world_updates_ready() != 0 &&
            !mc::world::has_scheduled_tick(x, y, z, MC_REDSTONE_KIND_PISTON_CHECK)) {
            (void)redstone_schedule(x, y, z, current_tick64(),
                                    MC_REDSTONE_KIND_PISTON_CHECK);
        }
    } else if (is_piston(old_state)) {
        piston_unregister(x, y, z);
    }
    // QC：该变化若落在任一已知活塞的"可能影响区"，排一次活塞 checkIfExtend。
    if (g_piston_count > 0u && mc_world_updates_ready() != 0) {
        const int64_t now = current_tick64();
        for (uint32_t i = 0; i < kMaxPistons; ++i) {
            const PistonPos& p = g_pistons[i];
            if (!p.used) continue;
            if (p.x == x && p.y == y && p.z == z) continue;
            if (!piston_affected_by(p.x, p.y, p.z, x, y, z)) continue;
            if (mc::world::has_scheduled_tick(p.x, p.y, p.z, MC_REDSTONE_KIND_PISTON_CHECK)) {
                continue;
            }
            (void)redstone_schedule(p.x, p.y, p.z, now,
                                    MC_REDSTONE_KIND_PISTON_CHECK);
        }
    }
}

// Level.updateNeighbourForOutputSignal：容器内容和状态型读数共用水平四向通知。
void notify_analog_change(mc_chunk_store* store, int x, int y, int z, int64_t now) {
    if (!g.ready || store == nullptr || mc_world_updates_ready() == 0) return;
    for (int i = 0; i < 4; ++i) {
        const int dir = kHoriz[i];
        int64_t nx = static_cast<int64_t>(x) + kDx[dir];
        int64_t nz = static_cast<int64_t>(z) + kDz[dir];
        uint32_t ns = get_state(store, nx, y, nz);
        if (!is_comparator(ns) && comparator_conductor(ns)) {
            nx += kDx[dir];
            nz += kDz[dir];
            ns = get_state(store, nx, y, nz);
        }
        if (is_comparator(ns)) {  // get_state 越界返回 air，不会窄化越界坐标。
            comparator_schedule_if_needed(store, static_cast<int>(nx), y, static_cast<int>(nz), ns, now);
        }
    }
}

// 连接线程 → tick 线程的容器变化登记环（容器点击 commit 在连接线程；引擎排刻只能在
// tick 线程）。容量 64，满则丢弃计数（不阻塞连接线程）。
constexpr uint32_t kContainerRingCap = 64u;
struct ContainerRing {
    std::mutex mu;
    int x[kContainerRingCap] = {};
    int y[kContainerRingCap] = {};
    int z[kContainerRingCap] = {};
    uint32_t head = 0, tail = 0;
    uint64_t dropped = 0;
};
ContainerRing g_container_ring;

void container_ring_push(int x, int y, int z) {
    std::lock_guard<std::mutex> guard(g_container_ring.mu);
    if (g_container_ring.tail - g_container_ring.head >= kContainerRingCap) {
        ++g_container_ring.dropped;
        return;
    }
    const uint32_t slot = g_container_ring.tail & (kContainerRingCap - 1u);
    g_container_ring.x[slot] = x;
    g_container_ring.y[slot] = y;
    g_container_ring.z[slot] = z;
    ++g_container_ring.tail;
}

void container_ring_drain(int64_t now) {
    std::lock_guard<std::mutex> guard(g_container_ring.mu);
    const uint32_t n = g_container_ring.tail - g_container_ring.head;
    for (uint32_t i = 0; i < n; ++i) {
        const uint32_t slot = g_container_ring.head & (kContainerRingCap - 1u);
        notify_analog_change(g.store, g_container_ring.x[slot], g_container_ring.y[slot],
                              g_container_ring.z[slot], now);
        ++g_container_ring.head;
    }
    if (n > 0u) {
        g_container_ring.tail -= n;
        g_container_ring.head -= n;
    }
}

}  // namespace

// ===========================================================================
//  公开 C 接口
// ===========================================================================
extern "C" {

int mc_redstone_install(struct mc_chunk_store* store) {
    if (store == nullptr) return -1;
    if (mc_world_updates_rule_count() == 0u && mc_world_updates_current_tick(nullptr) == 0u) {
        // 引擎未初始化：没有任何规则槽可注册（火把支撑规则已由宿主先装）。
        // 注意：rule_count==0 也可能是宿主只装了火把规则后又被 set_rule 清空，
        // 这里只检查引擎是否 ready（用 schedule_at 返回值做探针不可取），
        // 因此要求至少 1 条已注册规则（火把支撑）——调用顺序见 main.cpp。
        return -1;
    }
    g = World{};
    g.store = store;
    g.meta_ok = meta_validate();
    sched_notes_reset();
    if (!init_wire("redstone_wire")) return -1;
    if (!init_simple("redstone_lamp", &g.lamp)) return -1;
    if (!init_simple("redstone_torch", &g.torch)) return -1;
    if (!init_torch_wall("redstone_wall_torch", &g.wall_torch)) return -1;
    if (!init_face("lever", &g.lever)) return -1;
    {
        const int32_t b = mc_reg_find_block("redstone_block");
        if (b < 0 || mc_reg_prop_count(static_cast<uint32_t>(b)) != 0u) return -1;
        g.powered_block = static_cast<uint32_t>(b);
    }
    if (!init_repeater("repeater", &g.repeater)) return -1;
    if (!init_comparator("comparator", &g.comparator) || !init_state_analog()) return -1;
    if (!init_observer("observer", &g.observer)) return -1;
    if (!init_piston("piston", &g.piston)) return -1;
    if (!init_piston("sticky_piston", &g.sticky_piston)) return -1;
    if (!init_piston_head("piston_head", &g.piston_head)) return -1;
    if (!init_hopper("hopper", &g.hopper)) return -1;
    if (!init_daylight("daylight_detector", &g.daylight)) return -1;
    if (!init_tripwire("tripwire", &g.tripwire)) return -1;
    if (!init_hook("tripwire_hook", &g.hook)) return -1;
    if (!init_moving_piston("moving_piston", &g.moving)) return -1;
    for (uint32_t i = 0; i < kMaxTripwireTrack; ++i) g_tw_track[i] = PlateTrack{};
    for (uint32_t i = 0; i < kMaxAnim; ++i) g_anim[i] = AnimEntry{};
    collect_plates();
    g.moving_piston_block = g.moving.block;
    g.hopper_block = g.hopper.block;
    g.slime_block = find_block_or_zero("slime_block");
    g.honey_block = find_block_or_zero("honey_block");
    g.unpushable[0] = find_block_or_zero("obsidian");
    g.unpushable[1] = find_block_or_zero("crying_obsidian");
    g.unpushable[2] = find_block_or_zero("respawn_anchor");
    g.unpushable[3] = find_block_or_zero("reinforced_deepslate");
    collect_trapdoors();
    collect_buttons();
    if (g.button_count == 0u) return -1;

    // 信号源集合（vanilla isSignalSource 的已知真值；未知方块一概不算源）。
    source_add_optional("redstone_torch");
    source_add_optional("redstone_wall_torch");
    source_add_optional("redstone_block");
    source_add_optional("lever");
    for (uint32_t i = 0; i < g.button_count; ++i) {
        if (g.source_count >= kMaxSources) break;
        g.sources[g.source_count++] = g.buttons[i].block;
    }
    source_add_optional("repeater");
    source_add_optional("comparator");
    source_add_optional("observer");
    source_add_optional("daylight_detector");
    source_add_optional("target");
    source_add_optional("tripwire_hook");
    source_add_optional("detector_rail");
    source_add_optional("powered_rail");
    source_add_optional("lightning_rod");
    source_add_optional("trapped_chest");
    // 压力板（16 种）：全部是 isSignalSource，补进 source 集合供红石线连接形状使用。
    for (uint32_t i = 0; i < g.plate_count; ++i) {
        if (g.source_count >= kMaxSources) break;
        g.sources[g.source_count++] = g.plates[i].block;
    }

    // 注册规则（顺序：红石线 → 红石灯 → 按钮；互不重叠，固定顺序保证确定性）。
    if (mc_world_updates_add_rule(&rule_wire, store) < 0) return -1;
    if (mc_world_updates_add_rule(&rule_lamp, store) < 0) return -1;
    if (mc_world_updates_add_rule(&rule_button, store) < 0) return -1;
    g.ready = true;
    return 0;
}

int mc_redstone_is_ready(void) { return g.ready ? 1 : 0; }

void mc_redstone_set_day_time(int64_t day_time) {
    int64_t t = day_time % 24000;
    if (t < 0) t += 24000;
    g.day_time = static_cast<int32_t>(t);
}

void mc_redstone_set_entities(const double* xs, const double* ys, const double* zs, int count) {
    if (count < 0) count = 0;
    if (count > kMaxEntities) count = kMaxEntities;
    std::lock_guard<std::mutex> guard(g_entity_mu);
    if (count > 0 && (xs == nullptr || ys == nullptr || zs == nullptr)) count = 0;
    g_entity_count = count;
    for (int i = 0; i < count; ++i) {
        g_entities[i].x = xs[i];
        g_entities[i].y = ys[i];
        g_entities[i].z = zs[i];
    }
}

int mc_redstone_interact(struct mc_chunk_store* store, int x, int y, int z, uint32_t* out_new) {
    if (!g.ready || store == nullptr || out_new == nullptr) return 0;
    const uint32_t cur = get_state(store, x, y, z);
    if (cur == 0u) return 0;
    if (is_lever(cur)) {
        const bool powered = prop_true(g.lever.layout, g.lever.i_powered, cur);
        *out_new = prop_with_bool(g.lever.layout, g.lever.i_powered, cur, !powered);
        ++g.stats.interact_lever;
        return 1;
    }
    if (const FaceDesc* btn = button_of(cur)) {
        if (prop_true(btn->layout, btn->i_powered, cur)) {
            *out_new = cur;  // vanilla：已按下 → 消费但不动作
            return 1;
        }
        *out_new = prop_with_bool(btn->layout, btn->i_powered, cur, true);
        press_push(x, y, z, btn->release_ticks);
        ++g.stats.button_presses;
        return 1;
    }
    if (is_repeater(cur)) {
        // RepeaterBlock.useWithoutItem：delay 1→2→3→4→1；只改状态，输出保持到下一次输入变化。
        const int delay = repeater_delay_ticks(cur);
        const int next_delay = (delay % 4) + 1;
        *out_new = repeater_set(cur, prop_true(g.repeater.layout, static_cast<uint32_t>(g.repeater.i_locked), cur) ? 1 : 0,
                                repeater_powered(cur) ? 1 : 0, next_delay);
        ++g.stats.interact_repeater;
        return 1;
    }
    if (is_comparator(cur)) {
        // ComparatorBlock.useWithoutItem：mode compare↔subtract；随后立即 refreshOutputState
        // （经 refresh 环由 tick 泵排同 tick COMPARATOR_TICK，不享 2 tick 延迟）。
        const int mode = static_cast<int>(
            digit_of(g.comparator.layout, static_cast<uint32_t>(g.comparator.i_mode), cur));
        const int next_mode =
            (mode == g.comparator.d_compare) ? g.comparator.d_subtract : g.comparator.d_compare;
        *out_new = comparator_set_mode(cur, next_mode);
        refresh_push(x, y, z);
        ++g.stats.interact_comparator;
        return 1;
    }
    if (is_daylight(cur)) {
        // DaylightDetectorBlock.useWithoutItem：cycle(INVERTED) 后立即 updateSignalStrength。
        const bool inv = prop_true(g.daylight.layout, g.daylight.i_inverted, cur);
        uint32_t digits[kMaxProps] = {};
        for (uint32_t i = 0; i < g.daylight.layout.pc; ++i) {
            digits[i] = digit_of(g.daylight.layout, i, cur);
        }
        digits[static_cast<uint32_t>(g.daylight.i_inverted)] =
            static_cast<uint32_t>(inv ? g.daylight.d_inv_false : g.daylight.d_inv_true);
        const uint32_t toggled = compose(g.daylight.layout, digits);
        *out_new = daylight_state(g.daylight, toggled, g.day_time);
        ++g.stats.interact_daylight;
        return 1;
    }
    if (is_wire(cur)) {
        // RedStoneWireBlock.useWithoutItem：cross/dot 形状切换（cross→default+corners；dot→cross）。
        const PropLayout& l = g.wire.layout;
        const int i_n = g.wire.i_north, i_s = g.wire.i_south, i_w = g.wire.i_west,
                  i_e = g.wire.i_east;
        const int i_none = value_digit(l, static_cast<uint32_t>(i_n), "none");
        const int i_side = value_digit(l, static_cast<uint32_t>(i_n), "side");
        if (i_none < 0 || i_side < 0) return 0;
        const int dn = static_cast<int>(digit_of(l, static_cast<uint32_t>(i_n), cur));
        const int ds = static_cast<int>(digit_of(l, static_cast<uint32_t>(i_s), cur));
        const int dw = static_cast<int>(digit_of(l, static_cast<uint32_t>(i_w), cur));
        const int de = static_cast<int>(digit_of(l, static_cast<uint32_t>(i_e), cur));
        const bool is_dot = dn == i_none && ds == i_none && dw == i_none && de == i_none;
        const bool is_cross = dn != i_none && ds != i_none && dw != i_none && de != i_none;
        if (!is_dot && !is_cross) return 0;
        uint32_t digits[kMaxProps] = {};
        for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, cur);
        // 原版：isCross ? defaultState : crossState；default 全 none，cross 全 side。
        const int base_side = is_dot ? i_side : i_none;
        digits[static_cast<uint32_t>(i_n)] = static_cast<uint32_t>(base_side);
        digits[static_cast<uint32_t>(i_s)] = static_cast<uint32_t>(base_side);
        digits[static_cast<uint32_t>(i_w)] = static_cast<uint32_t>(base_side);
        digits[static_cast<uint32_t>(i_e)] = static_cast<uint32_t>(base_side);
        const uint32_t base = compose(l, digits);
        int side[4];
        if (!wire_shape(store, x, y, z, base, side)) return 0;
        const uint32_t next = wire_state_from_shape(side, wire_power(cur));
        if (next == cur) return 0;  // 形状不可变：vanilla 返回 PASS
        *out_new = next;
        return 1;
    }
    return 0;
}

void mc_redstone_tick_pump(uint64_t tick_index) {
    if (!g.ready) return;
    const int64_t base = static_cast<int64_t>(tick_index);
    g.pump_tick = base;
    // 容器点击 commit（连接线程登记）→ 相邻比较器排刻（due = base+2）。
    container_ring_drain(base);
    // ---- round2：压力板实体踩踏（tick 线程；实体快照 → 候选格 → 受跟踪板）----
    {
        EntityPos snap[kMaxEntities];
        int n = 0;
        {
            std::lock_guard<std::mutex> guard(g_entity_mu);
            n = g_entity_count;
            for (int i = 0; i < n; ++i) snap[i] = g_entities[i];
        }
        auto count_local = [&snap, n](int bx, int by, int bz) {
            int c = 0;
            for (int i = 0; i < n; ++i) {
                const EntityPos& e = snap[i];
                if (e.x > bx + 0.5 - 0.7 && e.x < bx + 0.5 + 0.7 &&
                    e.z > bz + 0.5 - 0.7 && e.z < bz + 0.5 + 0.7 &&
                    e.y >= by - 0.01 && e.y < by + 0.5) {
                    ++c;
                }
            }
            return c;
        };
        // 实体脚下候选格（floor(x), floor(y+0.01), floor(z)）发现未登记的板。
        for (int i = 0; i < n; ++i) {
            const int bx = static_cast<int>(std::floor(snap[i].x));
            const int by = static_cast<int>(std::floor(snap[i].y + 0.01));
            const int bz = static_cast<int>(std::floor(snap[i].z));
            if (plate_of(get_state(g.store, bx, by, bz)) != nullptr) plate_track_add(bx, by, bz);
        }
        // 受跟踪板：按实体数重算信号，有变化则在**本 tick** 排 PLATE_TICK（引擎写回+广播）。
        for (uint32_t i = 0; i < kMaxPlateTrack; ++i) {
            const PlateTrack& t = g_plate_track[i];
            if (!t.used) continue;
            const uint32_t cur = get_state(g.store, t.x, t.y, t.z);
            const PlateDesc* plate = plate_of(cur);
            if (plate == nullptr) {
                g_plate_track[i].used = false;
                continue;
            }
            int desired = 0;
            const int cnt = count_local(t.x, t.y, t.z);
            if (cnt > 0) {
                if (!plate->weighted) {
                    desired = 15;
                } else {
                    const int m = cnt < static_cast<int>(plate->max_weight)
                                      ? cnt
                                      : static_cast<int>(plate->max_weight);
                    desired = (m * 15 + static_cast<int>(plate->max_weight) - 1) /
                              static_cast<int>(plate->max_weight);
                }
            }
            if (desired == plate_signal_value(*plate, cur)) continue;
            if (mc::world::has_scheduled_tick(t.x, t.y, t.z, MC_REDSTONE_KIND_PLATE_TICK)) continue;
            (void)redstone_schedule(t.x, t.y, t.z, base, MC_REDSTONE_KIND_PLATE_TICK);
        }
    }
    // ---- round3：绊线实体触发（实体进入 → 本 tick 排 TRIPWIRE_TICK；离开由 10 tick 复核刻释放）----
    {
        EntityPos snap[kMaxEntities];
        int n = 0;
        {
            std::lock_guard<std::mutex> guard(g_entity_mu);
            n = g_entity_count;
            for (int i = 0; i < n; ++i) snap[i] = g_entities[i];
        }
        // 实体所在格发现未登记的绊线（与压力板同：floor(x), floor(y+0.01), floor(z)）。
        for (int i = 0; i < n; ++i) {
            const int bx = static_cast<int>(std::floor(snap[i].x));
            const int by = static_cast<int>(std::floor(snap[i].y + 0.01));
            const int bz = static_cast<int>(std::floor(snap[i].z));
            if (is_tripwire(get_state(g.store, bx, by, bz))) tripwire_track_add(bx, by, bz);
        }
        for (uint32_t i = 0; i < kMaxTripwireTrack; ++i) {
            const PlateTrack& t = g_tw_track[i];
            if (!t.used) continue;
            const uint32_t cur = get_state(g.store, t.x, t.y, t.z);
            if (!is_tripwire(cur)) {
                g_tw_track[i].used = false;
                continue;
            }
            if (tripwire_powered(cur)) {
                // 已通电：保持 10 tick 复核刻（原版 checkPressed 每 10 tick 复核一次）。
                if (!mc::world::has_scheduled_tick(t.x, t.y, t.z,
                                                   MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
                    (void)redstone_schedule(t.x, t.y, t.z, base + 10,
                                            MC_REDSTONE_KIND_TRIPWIRE_TICK);
                }
                continue;
            }
            if (tripwire_entity_count(t.x, t.y, t.z, tripwire_attached(cur)) > 0 &&
                !mc::world::has_scheduled_tick(t.x, t.y, t.z,
                                               MC_REDSTONE_KIND_TRIPWIRE_TICK)) {
                (void)redstone_schedule(t.x, t.y, t.z, base, MC_REDSTONE_KIND_TRIPWIRE_TICK);
            }
        }
    }
    {
        std::lock_guard<std::mutex> guard(g_press.mu);
        const uint32_t n = g_press.tail - g_press.head;
        for (uint32_t i = 0; i < n; ++i) {
            const uint32_t slot = g_press.head & (kPressRingCap - 1u);
            (void)redstone_schedule(
                g_press.x[slot], g_press.y[slot], g_press.z[slot],
                base + static_cast<int64_t>(g_press.delay[slot]),
                MC_REDSTONE_KIND_BUTTON_RELEASE);
            ++g_press.head;
        }
        if (n > 0u) {
            // 消费后归零（head/tail 同步右移，保持回绕安全）
            g_press.tail -= n;
            g_press.head -= n;
        }
    }
    {
        std::lock_guard<std::mutex> guard(g_refresh.mu);
        const uint32_t n = g_refresh.tail - g_refresh.head;
        for (uint32_t i = 0; i < n; ++i) {
            const uint32_t slot = g_refresh.head & (kRefreshRingCap - 1u);
            (void)redstone_schedule(g_refresh.x[slot], g_refresh.y[slot],
                                    g_refresh.z[slot], base,
                                    MC_REDSTONE_KIND_COMPARATOR_TICK);
            ++g_refresh.head;
        }
        if (n > 0u) {
            g_refresh.tail -= n;
            g_refresh.head -= n;
        }
    }
}

void mc_redstone_on_world_change(int x, int y, int z, uint32_t old_state, uint32_t new_state) {
    on_world_change_impl(x, y, z, old_state, new_state, /*placement_ticks=*/true);
}

void mc_redstone_notify_container_change(int x, int y, int z) {
    notify_analog_change(g.store, x, y, z, current_tick64());
}

void mc_redstone_queue_container_change(int x, int y, int z) {
    container_ring_push(x, y, z);
}

int mc_redstone_probe_set(struct mc_chunk_store* store, int x, int y, int z, uint32_t state) {
    if (store == nullptr) return -1;
    const uint32_t old = get_state(store, x, y, z);
    if (old == state) return 0;
    if (mc_store_apply_silent(store, x, y, z, state) == 0) return -1;
    (void)mc_world_updates_notify(x, y, z, old, state);
    mc_redstone_on_world_change(x, y, z, old, state);
    return 0;
}

void mc_redstone_stats_get(mc_redstone_stats* out) {
    if (out == nullptr) return;
    *out = g.stats;
    {
        std::lock_guard<std::mutex> guard(g_press.mu);
        out->press_pending = g_press.tail - g_press.head;
    }
}

}  // extern "C"
// ===========================================================================
//  验收探针实现（场景布局与 build/tmp/redstone/scene_layout.py **逐格一致**）
//  放在同一 TU（redstone.{h,cpp} 写域），只由宿主 env 门控调用。
// ===========================================================================
namespace {

struct ProbeIface {
    mc_chunk_store* store;
};

uint32_t probe_get(void* ctx, int x, int y, int z) {
    ProbeIface* p = static_cast<ProbeIface*>(ctx);
    return get_state(p->store, x, y, z);
}

int probe_set(void* ctx, int x, int y, int z, uint32_t state) {
    ProbeIface* p = static_cast<ProbeIface*>(ctx);
    const uint32_t old = get_state(p->store, x, y, z);
    if (mc_store_apply_silent(p->store, x, y, z, state) == 0) return 0;
    if (old != state) mc_redstone_on_world_change(x, y, z, old, state);
    return 1;
}

// 记录改过的格子，探针结束恢复（避免污染 fixture store / 存档）。
struct SavedCell {
    int x, y, z;
    uint32_t old_state;
};
constexpr uint32_t kMaxSaved = 4096;
SavedCell g_saved[kMaxSaved];
uint32_t g_saved_count = 0;

void probe_save(int x, int y, int z) {
    if (g_saved_count >= kMaxSaved) return;
    for (uint32_t i = 0; i < g_saved_count; ++i) {
        if (g_saved[i].x == x && g_saved[i].y == y && g_saved[i].z == z) return;
    }
    g_saved[g_saved_count].x = x;
    g_saved[g_saved_count].y = y;
    g_saved[g_saved_count].z = z;
    g_saved[g_saved_count].old_state = get_state(g.store, x, y, z);
    ++g_saved_count;
}

void probe_put(int x, int y, int z, uint32_t state) {
    probe_save(x, y, z);
    const uint32_t old = get_state(g.store, x, y, z);
    if (mc_store_apply_silent(g.store, x, y, z, state) != 0) {
        (void)mc_world_updates_notify(x, y, z, old, state);
        if (old != state) mc_redstone_on_world_change(x, y, z, old, state);
    }
}


void probe_restore(void) {
    for (uint32_t i = g_saved_count; i-- > 0;) {
        (void)mc_store_apply_silent(g.store, g_saved[i].x, g_saved[i].y, g_saved[i].z,
                                    g_saved[i].old_state);
    }
    g_saved_count = 0;
}

uint64_t probe_settle(uint64_t start_tick, uint32_t max_ticks) {
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;
    uint64_t tick = start_tick;
    for (uint32_t i = 0; i < max_ticks; ++i) {
        mc_world_update_stats st{};
        mc_world_updates_stats(&st);
        if (st.pending == 0u) break;
        (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
        ++tick;
    }
    return tick;
}

void probe_print(const char* key, int x, int y, int z) {
    const uint32_t s = get_state(g.store, x, y, z);
    char buf[256];
    const int n = mc_reg_state_string(s, buf, sizeof(buf));
    if (n < 0) std::snprintf(buf, sizeof(buf), "<invalid %u>", s);
    std::printf("[redstone-probe] state %s @ (%d,%d,%d) = %s\n", key, x, y, z, buf);
}

uint32_t default_state_of(const char* name) {
    const int32_t b = mc_reg_find_block(name);
    return b < 0 ? 0u : mc_reg_block_default_state(static_cast<uint32_t>(b));
}

// 探针地基：在 y_under 铺一层石头，使拉杆/按钮/线/火把等"失去支撑掉落"规则有真实支撑
// （与 oracle flat 世界 y=-60 草方块等价；改过的格子由 probe_save 记录并恢复）。
void probe_foundation(int y_under, int x0, int x1, int z0, int z1) {
    const uint32_t stone_s = default_state_of("stone");
    for (int x = x0; x <= x1; ++x) {
        for (int z = z0; z <= z1; ++z) probe_put(x, y_under, z, stone_s);
    }
}

uint32_t lever_state(bool powered) {
    uint32_t digits[kMaxProps] = {};
    const PropLayout& l = g.lever.layout;
    digits[static_cast<uint32_t>(g.lever.i_face)] = static_cast<uint32_t>(g.lever.d_floor);
    digits[static_cast<uint32_t>(g.lever.i_facing)] = static_cast<uint32_t>(g.lever.d_north);
    digits[static_cast<uint32_t>(g.lever.i_powered)] = static_cast<uint32_t>(
        powered ? value_digit(l, static_cast<uint32_t>(g.lever.i_powered), "true")
                : value_digit(l, static_cast<uint32_t>(g.lever.i_powered), "false"));
    return compose(l, digits);
}

const FaceDesc* stone_button_desc(void) {
    for (uint32_t i = 0; i < g.button_count; ++i) {
        const char* name = mc_reg_block_name(g.buttons[i].block);
        if (name != nullptr && std::strcmp(name, "stone_button") == 0) return &g.buttons[i];
    }
    return nullptr;
}

uint32_t button_state(const FaceDesc& d, bool powered) {
    uint32_t digits[kMaxProps] = {};
    digits[static_cast<uint32_t>(d.i_face)] = static_cast<uint32_t>(d.d_floor);
    digits[static_cast<uint32_t>(d.i_facing)] = static_cast<uint32_t>(d.d_north);
    digits[static_cast<uint32_t>(d.i_powered)] = static_cast<uint32_t>(
        powered ? value_digit(d.layout, static_cast<uint32_t>(d.i_powered), "true")
                : value_digit(d.layout, static_cast<uint32_t>(d.i_powered), "false"));
    return compose(d.layout, digits);
}

uint32_t torch_state(bool lit) {
    uint32_t digits[kMaxProps] = {};
    const PropLayout& l = g.torch.layout;
    digits[static_cast<uint32_t>(g.torch.i_lit)] = static_cast<uint32_t>(
        lit ? value_digit(l, static_cast<uint32_t>(g.torch.i_lit), "true")
            : value_digit(l, static_cast<uint32_t>(g.torch.i_lit), "false"));
    return compose(l, digits);
}

uint64_t now_ns() {
    return static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch())
            .count());
}

// 场景平移到 Y=100（fixture 世界该高度为空域；与 oracle 的 y=-59 逐格等价）。
constexpr int kSceneY = 100;
constexpr int kLaneA = 0, kLaneB = 3, kLaneB2 = 6, kLaneD1 = 9, kLaneD2 = 12,
              kLaneC1 = 15, kLaneC2 = 18, kLaneG = 21, kLaneE = 24, kLaneF = 27,
              kLaneH = 30, kLaneI = 33, kLaneJ = 36, kLaneK = 39, kLaneL = 42;

int run_probe_scenes(void) {
    const int Y = kSceneY;
    probe_foundation(Y - 1, 0, 20, -1, 44);  // 支撑层（与 oracle 草方块层等价）
    const uint32_t wire_s = default_state_of("redstone_wire");
    const uint32_t lamp_s = default_state_of("redstone_lamp");
    const uint32_t stone_s = default_state_of("stone");
    // A
    probe_put(2, Y, kLaneA, lever_state(true));
    probe_put(3, Y, kLaneA, lamp_s);
    // B
    probe_put(2, Y, kLaneB, lever_state(true));
    for (int x = 3; x <= 19; ++x) probe_put(x, Y, kLaneB, wire_s);
    // B2
    probe_put(2, Y, kLaneB2, lever_state(false));
    for (int x = 3; x <= 19; ++x) probe_put(x, Y, kLaneB2, wire_s);
    // D1
    probe_put(2, Y, kLaneD1, default_state_of("redstone_block"));
    probe_put(3, Y, kLaneD1, wire_s);
    // D2
    probe_put(2, Y, kLaneD2, torch_state(true));
    probe_put(3, Y, kLaneD2, wire_s);
    // C1
    probe_put(2, Y, kLaneC1, lever_state(true));
    probe_put(3, Y, kLaneC1, wire_s);
    probe_put(3, Y, kLaneC1 + 1, lamp_s);
    // C2
    probe_put(3, Y, kLaneC2, lamp_s);
    probe_put(2, Y, kLaneC2, stone_s);
    probe_put(2, Y + 1, kLaneC2, lever_state(true));
    probe_put(3, Y + 1, kLaneC2, wire_s);
    // G
    probe_put(3, Y, kLaneG, wire_s);
    probe_put(6, Y, kLaneG, lamp_s);
    // E
    probe_put(2, Y, kLaneE, lever_state(true));
    probe_put(3, Y, kLaneE, wire_s);
    probe_put(4, Y, kLaneE, stone_s);
    probe_put(4, Y + 1, kLaneE, wire_s);
    // F
    probe_put(2, Y, kLaneF, lever_state(true));
    probe_put(3, Y, kLaneF, wire_s);
    probe_put(3, Y + 1, kLaneF, stone_s);
    // H
    probe_put(2, Y, kLaneH, lever_state(true));
    probe_put(3, Y, kLaneH, wire_s);
    probe_put(4, Y, kLaneH, wire_s);
    probe_put(5, Y, kLaneH, wire_s);
    // I
    probe_put(3, Y, kLaneI, wire_s);
    // J
    const FaceDesc* btn = stone_button_desc();
    if (btn != nullptr) probe_put(2, Y, kLaneJ, button_state(*btn, false));
    // K：线在石头上方 + 侧向灯（强信号穿导体：线上方 -> 石导体 -> 灯）
    probe_put(1, Y, kLaneK, stone_s);        // K.support（拉杆底座）
    probe_put(2, Y, kLaneK, stone_s);        // K.stone
    probe_put(1, Y + 1, kLaneK, lever_state(true));  // K.lever
    probe_put(2, Y + 1, kLaneK, wire_s);     // K.wire（在石头上方）
    probe_put(3, Y, kLaneK, lamp_s);         // K.lamp
    // L：时序对照车道（灯亮/灭 4 tick 延迟在 run_probe_interact_and_delays 里测）
    probe_put(10, Y, kLaneL, lever_state(true));  // L.lever
    probe_put(11, Y, kLaneL, lamp_s);             // L.lamp

    uint64_t tick = 1000;
    tick = probe_settle(tick, 300);
    // /setblock 只通知"被放置块"的邻居，方块自己不会收到 neighborChanged：为了让
    // 灯的评估时机与 oracle（先放灯再 Poke 一次上方方块）一致，这里对 4 个灯做
    // 同样的 "上方放石头->删掉" 强制一次邻居更新（等价于玩家在灯上方动了一下）。
    {
        const int lamp_x[4] = {3, 3, 6, 3};
        const int lamp_z[4] = {kLaneA, kLaneC1 + 1, kLaneG, kLaneK};
        const int lamp_lx[4] = {11, 3, 6, 3};
        (void)lamp_lx;
        for (int i = 0; i < 4; ++i) {
            probe_put(lamp_x[i], Y + 1, lamp_z[i], stone_s);
            probe_put(lamp_x[i], Y + 1, lamp_z[i], 0u);
        }
        // L 车道灯同样 poke
        probe_put(11, Y + 1, kLaneL, stone_s);
        probe_put(11, Y + 1, kLaneL, 0u);
        tick = probe_settle(tick, 300);
    }
    // H：删中段 wire(4,Y,30) -> 收敛
    probe_put(4, Y, kLaneH, 0u);
    tick = probe_settle(tick, 300);
    // I：补邻居 wire(4,Y,33) -> 收敛
    probe_put(4, Y, kLaneI, wire_s);
    tick = probe_settle(tick, 300);

    // ---- 场景状态输出（key 与 oracle_golden.json 一一对应）----
    probe_print("A.lever", 2, Y, kLaneA);
    probe_print("A.lamp", 3, Y, kLaneA);
    for (int x = 3; x <= 19; ++x) {
        char key[64];
        std::snprintf(key, sizeof(key), "B.wire_x%d", x);
        probe_print(key, x, Y, kLaneB);
    }
    probe_print("B.lever", 2, Y, kLaneB);
    for (int x = 3; x <= 19; ++x) {
        char key[64];
        std::snprintf(key, sizeof(key), "B2.wire_x%d", x);
        probe_print(key, x, Y, kLaneB2);
    }
    probe_print("B2.lever", 2, Y, kLaneB2);
    probe_print("D1.block", 2, Y, kLaneD1);
    probe_print("D1.wire", 3, Y, kLaneD1);
    probe_print("D2.torch", 2, Y, kLaneD2);
    probe_print("D2.wire", 3, Y, kLaneD2);
    probe_print("C1.lever", 2, Y, kLaneC1);
    probe_print("C1.wire", 3, Y, kLaneC1);
    probe_print("C1.lamp", 3, Y, kLaneC1 + 1);
    probe_print("C2.lamp", 3, Y, kLaneC2);
    probe_print("C2.stone", 2, Y, kLaneC2);
    probe_print("C2.lever", 2, Y + 1, kLaneC2);
    probe_print("C2.wire", 3, Y + 1, kLaneC2);
    probe_print("G.wire", 3, Y, kLaneG);
    probe_print("G.lamp", 6, Y, kLaneG);
    probe_print("E.lever", 2, Y, kLaneE);
    probe_print("E.lower_wire", 3, Y, kLaneE);
    probe_print("E.stone", 4, Y, kLaneE);
    probe_print("E.upper_wire", 4, Y + 1, kLaneE);
    probe_print("F.lever", 2, Y, kLaneF);
    probe_print("F.wire", 3, Y, kLaneF);
    probe_print("F.stone", 3, Y + 1, kLaneF);
    probe_print("H.lever", 2, Y, kLaneH);
    probe_print("H.wire_x3", 3, Y, kLaneH);
    probe_print("H.wire_x4", 4, Y, kLaneH);
    probe_print("H.wire_x5", 5, Y, kLaneH);
    probe_print("I.wire_x3", 3, Y, kLaneI);
    probe_print("I.wire_x4", 4, Y, kLaneI);
    if (btn != nullptr) probe_print("J.button", 2, Y, kLaneJ);
    probe_print("L.lever", 10, Y, kLaneL);
    probe_print("L.lamp", 11, Y, kLaneL);
    probe_print("K.support", 1, Y, kLaneK);
    probe_print("K.stone", 2, Y, kLaneK);
    probe_print("K.lever", 1, Y + 1, kLaneK);
    probe_print("K.wire", 2, Y + 1, kLaneK);
    probe_print("K.lamp", 3, Y, kLaneK);
    return 0;
}

// ---------------------------------------------------------------------------
// 性能：15 格线传播（单 tick 结算整条线）/ 100 活跃元件 / 引擎固定下限
// ---------------------------------------------------------------------------
void run_probe_perf_15line(void) {
    const int Y = 120;
    probe_foundation(Y - 1, 1, 17, 0, 0);
    const uint32_t wire_s = default_state_of("redstone_wire");
    probe_put(1, Y, 0, lever_state(false));
    for (int x = 2; x <= 17; ++x) probe_put(x, Y, 0, wire_s);
    uint64_t tick = 20000;
    tick = probe_settle(tick, 300);
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;
    uint64_t sum_ns = 0, best_ns = UINT64_MAX, worst_ns = 0;
    constexpr int kPerfRounds = 48;
    uint64_t samples[kPerfRounds] = {};
    const int rounds = kPerfRounds;
    bool settled_one_tick = true;
    for (int r = 0; r < rounds; ++r) {
        {
            const uint32_t old_on = get_state(g.store, 1, Y, 0);
            const uint32_t off = lever_state(false);
            (void)mc_store_apply_silent(g.store, 1, Y, 0, off);
            (void)mc_world_updates_notify(1, Y, 0, old_on, off);
            tick = probe_settle(tick, 300);
        }
        {
            const uint32_t old_off = get_state(g.store, 1, Y, 0);
            const uint32_t on = lever_state(true);
            if (mc_store_apply_silent(g.store, 1, Y, 0, on) == 0) break;
            (void)mc_world_updates_notify(1, Y, 0, old_off, on);
            const uint64_t t0 = now_ns();
            (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
            const uint64_t dt = now_ns() - t0;
            unsigned pending_after = 0;
            {
                mc_world_update_stats st{};
                mc_world_updates_stats(&st);
                pending_after = st.pending;
            }
            if (pending_after != 0u) settled_one_tick = false;
            tick = probe_settle(tick + 1, 300);
            samples[r] = dt;
            sum_ns += dt;
            if (dt < best_ns) best_ns = dt;
            if (dt > worst_ns) worst_ns = dt;
        }
    }
    // 排序取样（median 对 JVM GC/调度抖动稳健；avg 会被单个 400 µs 停顿拖高）
    for (int i = 0; i < rounds; ++i) {
        for (int j = i + 1; j < rounds; ++j) {
            if (samples[j] < samples[i]) {
                const uint64_t t = samples[i];
                samples[i] = samples[j];
                samples[j] = t;
            }
        }
    }
    const uint64_t median_ns = samples[rounds / 2];
    const uint64_t p95_ns = samples[(rounds * 95) / 100];
    std::printf("[redstone-probe] perf 15line rounds=%d single_tick_settled=%d "
                "median_us=%.2f avg_us=%.2f best_us=%.2f p95_us=%.2f worst_us=%.2f\n",
                rounds, settled_one_tick ? 1 : 0,
                static_cast<double>(median_ns) / 1000.0,
                static_cast<double>(sum_ns) / rounds / 1000.0,
                static_cast<double>(best_ns) / 1000.0,
                static_cast<double>(p95_ns) / 1000.0,
                static_cast<double>(worst_ns) / 1000.0);
    for (int x = 2; x <= 17; ++x) {
        char key[64];
        std::snprintf(key, sizeof(key), "P15.wire_x%d", x);
        probe_print(key, x, Y, 0);
    }
}

void run_probe_perf_100(void) {
    const int Y = 140;
    probe_foundation(Y - 1, 1, 11, 0, 18);
    const uint32_t wire_s = default_state_of("redstone_wire");
    for (int lane = 0; lane < 10; ++lane) {
        const int z = lane * 2;
        probe_put(1, Y, z, lever_state(false));
        for (int x = 2; x <= 11; ++x) probe_put(x, Y, z, wire_s);
    }
    uint64_t tick = 30000;
    tick = probe_settle(tick, 400);
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;
    constexpr int kPerfRounds = 48;
    uint64_t samples[kPerfRounds] = {};
    const int rounds = kPerfRounds;
    uint64_t sum_ns = 0, best_ns = UINT64_MAX, worst_ns = 0;
    for (int r = 0; r < rounds; ++r) {
        for (int lane = 0; lane < 10; ++lane) {
            const int z = lane * 2;
            const uint32_t old = get_state(g.store, 1, Y, z);
            const uint32_t off = lever_state(false);
            (void)mc_store_apply_silent(g.store, 1, Y, z, off);
            (void)mc_world_updates_notify(1, Y, z, old, off);
        }
        tick = probe_settle(tick, 400);
        for (int lane = 0; lane < 10; ++lane) {
            const int z = lane * 2;
            const uint32_t old = get_state(g.store, 1, Y, z);
            const uint32_t on = lever_state(true);
            (void)mc_store_apply_silent(g.store, 1, Y, z, on);
            (void)mc_world_updates_notify(1, Y, z, old, on);
        }
        const uint64_t t0 = now_ns();
        (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
        const uint64_t dt = now_ns() - t0;
        tick = probe_settle(tick + 1, 400);
        samples[r] = dt;
        sum_ns += dt;
        if (dt < best_ns) best_ns = dt;
        if (dt > worst_ns) worst_ns = dt;
    }
    for (int i = 0; i < rounds; ++i) {
        for (int j = i + 1; j < rounds; ++j) {
            if (samples[j] < samples[i]) {
                const uint64_t t = samples[i];
                samples[i] = samples[j];
                samples[j] = t;
            }
        }
    }
    const uint64_t median_ns = samples[rounds / 2];
    std::printf("[redstone-probe] perf 100elements rounds=%d median_us=%.2f avg_us=%.2f "
                "best_us=%.2f worst_us=%.2f\n",
                rounds, static_cast<double>(median_ns) / 1000.0,
                static_cast<double>(sum_ns) / rounds / 1000.0,
                static_cast<double>(best_ns) / 1000.0,
                static_cast<double>(worst_ns) / 1000.0);
    // 引擎固定下限：100 条待更新条目（规则快速拒绝，全是石头邻居）的单 tick 成本。
    const uint32_t stone_s = default_state_of("stone");
    for (int i = 0; i < 100; ++i) {
        probe_put(i, 160, 0, stone_s);
        (void)mc_world_updates_notify(i, 160, 0, 0u, stone_s);
    }
    uint64_t base_sum = 0;
    for (int r = 0; r < rounds; ++r) {
        for (int i = 0; i < 100; ++i) {
            (void)mc_world_updates_notify(i, 160, 0, stone_s, stone_s);
        }
        const uint64_t t0 = now_ns();
        (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
        base_sum += now_ns() - t0;
        ++tick;
    }
    std::printf("[redstone-probe] perf engine_floor_100_entries avg_us=%.2f\n",
                static_cast<double>(base_sum) / rounds / 1000.0);
}

// ---------------------------------------------------------------------------
// 交互/延迟刻端到端：拉杆→灯亮；灯 4 tick 关断；按钮恰好 20 tick 复位
// ---------------------------------------------------------------------------
void run_probe_interact_and_delays(void) {
    const int Y = 180;
    probe_foundation(Y - 1, 2, 3, 0, 2);
    probe_put(2, Y, 0, lever_state(false));
    probe_put(3, Y, 0, default_state_of("redstone_lamp"));
    uint64_t tick = 50000;
    tick = probe_settle(tick, 100);
    ProbeIface iface{g.store};
    mc_world_iface wi{};
    wi.ctx = &iface;
    wi.get_state = &probe_get;
    wi.set_state = &probe_set;

    uint32_t new_state = 0;
    if (mc_redstone_interact(g.store, 2, Y, 0, &new_state) != 1) {
        std::printf("[redstone-probe] FAIL lever interact not handled\n");
        return;
    }
    {
        const uint32_t old = get_state(g.store, 2, Y, 0);
        (void)mc_store_apply_silent(g.store, 2, Y, 0, new_state);
        (void)mc_world_updates_notify(2, Y, 0, old, new_state);
    }
    tick = probe_settle(tick, 100);
    probe_print("L.lamp_after_lever_on", 3, Y, 0);

    if (mc_redstone_interact(g.store, 2, Y, 0, &new_state) != 1) {
        std::printf("[redstone-probe] FAIL lever interact(off) not handled\n");
        return;
    }
    {
        const uint32_t old = get_state(g.store, 2, Y, 0);
        (void)mc_store_apply_silent(g.store, 2, Y, 0, new_state);
        (void)mc_world_updates_notify(2, Y, 0, old, new_state);
    }
    // 从拉杆变化被处理的这一 tick 起算：+3 仍亮，+4 灭（vanilla scheduleTick(4)）
    const uint64_t off_start = tick;
    for (int i = 0; i < 4; ++i) (void)mc_world_updates_tick(tick + i, &wi, nullptr, nullptr);
    const uint32_t lit_at3 = get_state(g.store, 3, Y, 0);
    tick += 4;
    (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
    ++tick;
    const uint32_t lit_at4 = get_state(g.store, 3, Y, 0);
    char b3[200] = {0}, b4[200] = {0};
    (void)mc_reg_state_string(lit_at3, b3, sizeof(b3));
    (void)mc_reg_state_string(lit_at4, b4, sizeof(b4));
    std::printf("[redstone-probe] lamp_off_delay start_tick=%llu lit_at_start_plus3=%s "
                "lit_at_start_plus4=%s\n",
                static_cast<unsigned long long>(off_start), b3, b4);

    const FaceDesc* btn = stone_button_desc();
    if (btn != nullptr) {
        probe_put(2, Y, 2, button_state(*btn, false));
        tick = probe_settle(tick, 100);
        uint32_t btn_new = 0;
        if (mc_redstone_interact(g.store, 2, Y, 2, &btn_new) != 1) {
            std::printf("[redstone-probe] FAIL button interact not handled\n");
            return;
        }
        {
            const uint32_t old = get_state(g.store, 2, Y, 2);
            (void)mc_store_apply_silent(g.store, 2, Y, 2, btn_new);
            (void)mc_world_updates_notify(2, Y, 2, old, btn_new);
        }
        const uint64_t press_tick = tick;
        mc_redstone_tick_pump(press_tick);  // 排 press_tick+20 的复位刻
        {
            mc_world_update_stats st{};
            mc_world_updates_stats(&st);
            std::printf("[redstone-probe] button pump: scheduled_total=%llu pending=%u "
                        "press_tick=%llu\n",
                        static_cast<unsigned long long>(st.scheduled), st.pending,
                        static_cast<unsigned long long>(press_tick));
        }
        // 先让邻居更新结算（不消耗到 20 tick）
        for (int i = 0; i < 2; ++i) {
            (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
            ++tick;
        }
        probe_print("J.button_pressed", 2, Y, 2);
        while (tick <= press_tick + 19) {
            (void)mc_world_updates_tick(tick, &wi, nullptr, nullptr);
            ++tick;
        }
        probe_print("J.button_at_press_plus19", 2, Y, 2);
        (void)mc_world_updates_tick(press_tick + 20, &wi, nullptr, nullptr);
        tick = press_tick + 21;
        probe_print("J.button_at_press_plus20", 2, Y, 2);
        std::printf("[redstone-probe] button_press_tick=%llu release_tick=%llu delta=20\n",
                    static_cast<unsigned long long>(press_tick),
                    static_cast<unsigned long long>(press_tick + 20));
        probe_put(2, Y, 2, 0u);
    }
}

// ===========================================================================
//  新元件探针（中继器 / 比较器 / 观察者 / 活塞 / 支撑掉落 / 交互 / QC）
//
//  与真实 Paper 1.21.11 oracle 逐 lane 对齐：
//    - build/redstone-oracle/scenario-components.txt（oracle-components.log）
//    - build/redstone-oracle/scenario-extra.txt      （oracle-extra.log）
//    - build/redstone-oracle/scenario-extra2.txt     （oracle-extra2.log）
//  oracle 地表 y=-59 → 本探针 Y（+20 偏移保持相邻 lane 关系）；oracle 箱子 lane
//  z=70 超过 store-area 4（z<=63）→ 本探针平移到 z=50；支撑 lane 54..66 平移到
//  51..63（保持顺序与相对关系）。
//
//  驱动语义 = Paper `/setblock`：
//    * `probe_put_cmd` 写 state + 通知 6 邻居 + on_world_change(placement_ticks=false)
//      （Paper setblock 不调用 setPlacedBy；中继器/比较器靠邻居更新排延迟刻）。
//    * oracle tick T 的 `at` 命令在引擎 tick BASE+T 之前写入并同 tick 处理邻居更新；
//      tick 编号与 oracle 一一对应（因此 delay=2 的中继器在 BASE+45 触发 → BASE+49 通电，
//      与 oracle watch tick=49 一致）。
//    * 容器内容变化（`item replace`）发生在 oracle step tick T（world tick T 之后）→
//      本探针在 tick BASE+T 之后 commit + notify（current_tick64=BASE+T，排 due=T+2），
//      与 oracle CP_CHEST 的 tick=45 插入 → tick=47 输出一致。
// ===========================================================================
uint32_t repeater_state(int facing, int delay, bool locked, bool powered) {
    const PropLayout& l = g.repeater.layout;
    const uint32_t base = mc_reg_block_default_state(g.repeater.block);
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, base);
    if (facing >= 0 && g.repeater.d[facing] >= 0) {
        d[static_cast<uint32_t>(g.repeater.i_facing)] =
            static_cast<uint32_t>(g.repeater.d[facing]);
    }
    if (g.repeater.i_delay >= 0 && delay >= 1 && delay <= 4) {
        d[static_cast<uint32_t>(g.repeater.i_delay)] = static_cast<uint32_t>(delay - 1);
    }
    if (g.repeater.i_locked >= 0) {
        d[static_cast<uint32_t>(g.repeater.i_locked)] = static_cast<uint32_t>(
            value_digit(l, static_cast<uint32_t>(g.repeater.i_locked), locked ? "true" : "false"));
    }
    if (g.repeater.i_powered >= 0) {
        d[static_cast<uint32_t>(g.repeater.i_powered)] = static_cast<uint32_t>(
            value_digit(l, static_cast<uint32_t>(g.repeater.i_powered),
                        powered ? "true" : "false"));
    }
    return compose(l, d);
}

uint32_t comparator_state(int facing, bool subtract, bool powered) {
    const PropLayout& l = g.comparator.layout;
    const uint32_t base = mc_reg_block_default_state(g.comparator.block);
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, base);
    if (facing >= 0 && g.comparator.d[facing] >= 0) {
        d[static_cast<uint32_t>(g.comparator.i_facing)] =
            static_cast<uint32_t>(g.comparator.d[facing]);
    }
    if (g.comparator.i_mode >= 0) {
        d[static_cast<uint32_t>(g.comparator.i_mode)] = static_cast<uint32_t>(
            subtract ? g.comparator.d_subtract : g.comparator.d_compare);
    }
    if (g.comparator.i_powered >= 0) {
        d[static_cast<uint32_t>(g.comparator.i_powered)] = static_cast<uint32_t>(
            value_digit(l, static_cast<uint32_t>(g.comparator.i_powered),
                        powered ? "true" : "false"));
    }
    return compose(l, d);
}

uint32_t observer_state(int facing, bool powered) {
    const PropLayout& l = g.observer.layout;
    const uint32_t base = mc_reg_block_default_state(g.observer.block);
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, base);
    if (facing >= 0 && g.observer.d[facing] >= 0) {
        d[static_cast<uint32_t>(g.observer.i_facing)] =
            static_cast<uint32_t>(g.observer.d[facing]);
    }
    if (g.observer.i_powered >= 0) {
        d[static_cast<uint32_t>(g.observer.i_powered)] = static_cast<uint32_t>(
            value_digit(l, static_cast<uint32_t>(g.observer.i_powered),
                        powered ? "true" : "false"));
    }
    return compose(l, d);
}

uint32_t piston_state(bool sticky, int facing, bool extended) {
    const PistonDesc& pd = sticky ? g.sticky_piston : g.piston;
    const PropLayout& l = pd.layout;
    const uint32_t base = mc_reg_block_default_state(pd.block);
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, base);
    if (facing >= 0 && pd.d[facing] >= 0) {
        d[static_cast<uint32_t>(pd.i_facing)] = static_cast<uint32_t>(pd.d[facing]);
    }
    if (pd.i_extended >= 0) {
        d[static_cast<uint32_t>(pd.i_extended)] = static_cast<uint32_t>(
            value_digit(l, static_cast<uint32_t>(pd.i_extended), extended ? "true" : "false"));
    }
    return compose(l, d);
}

uint32_t lamp_state(bool lit) {
    return prop_with_bool(g.lamp.layout, g.lamp.i_lit, default_state_of("redstone_lamp"), lit);
}

uint32_t wall_torch_state(int facing, bool lit) {
    const PropLayout& l = g.wall_torch.layout;
    const uint32_t base = mc_reg_block_default_state(g.wall_torch.block);
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, base);
    int digit = -1;
    if (facing == kNorth) digit = g.wall_torch.d_north;
    else if (facing == kSouth) digit = g.wall_torch.d_south;
    else if (facing == kWest) digit = g.wall_torch.d_west;
    else if (facing == kEast) digit = g.wall_torch.d_east;
    if (digit < 0) return 0u;
    d[static_cast<uint32_t>(g.wall_torch.i_facing)] = static_cast<uint32_t>(digit);
    d[static_cast<uint32_t>(g.wall_torch.i_lit)] = static_cast<uint32_t>(
        value_digit(l, static_cast<uint32_t>(g.wall_torch.i_lit), lit ? "true" : "false"));
    return compose(l, d);
}

uint32_t hopper_state(bool enabled) {
    const PropLayout& l = g.hopper.layout;
    const uint32_t base = mc_reg_block_default_state(g.hopper.block);
    uint32_t d[kMaxProps] = {};
    for (uint32_t i = 0; i < l.pc; ++i) d[i] = digit_of(l, i, base);
    d[static_cast<uint32_t>(g.hopper.i_enabled)] =
        static_cast<uint32_t>(value_digit(l, static_cast<uint32_t>(g.hopper.i_enabled),
                                          enabled ? "true" : "false"));
    return compose(l, d);
}

// /setblock 语义写入：保存旧值 + 写 state + 通知 6 邻居 + on_world_change（无 setPlacedBy 刻）。
void probe_put_cmd(int x, int y, int z, uint32_t state) {
    probe_save(x, y, z);
    const uint32_t old = get_state(g.store, x, y, z);
    if (old == state) return;
    if (mc_store_apply_silent(g.store, x, y, z, state) == 0) return;
    (void)mc_world_updates_notify(x, y, z, old, state);
    on_world_change_impl(x, y, z, old, state, /*placement_ticks=*/false);
}

// 箱子：经容器仓库 apply_block 建立 BE 存储（普通 silent 写不会创建 BE）。
bool probe_put_chest(int x, int y, int z, uint32_t state) {
    probe_save(x, y, z);
    const uint32_t old = get_state(g.store, x, y, z);
    if (old == state) return true;
    if (mc::containers::apply_block(g.store, {x, y, z}, old, state) !=
        mc::containers::Status::ok) {
        std::printf("[redstone-probe] FAIL chest apply_block @ (%d,%d,%d)\n", x, y, z);
        return false;
    }
    (void)mc_world_updates_notify(x, y, z, old, state);
    on_world_change_impl(x, y, z, old, state, false);
    return true;
}

bool probe_chest_set(int x, int y, int z, int slot, const char* id, int count) {
    mc::containers::Snapshot snap;
    if (mc::containers::read(g.store, {x, y, z}, mc::containers::Kind::chest, snap) !=
        mc::containers::Status::ok) {
        std::printf("[redstone-probe] FAIL chest read @ (%d,%d,%d)\n", x, y, z);
        return false;
    }
    mc::containers::SlotEdit edit{};
    edit.slot = slot;
    edit.after.id = id;
    edit.after.count = count;
    if (mc::containers::commit(g.store, {x, y, z}, snap.revision,
                               std::span<const mc::containers::SlotEdit>(&edit, 1)) !=
        mc::containers::Status::ok) {
        std::printf("[redstone-probe] FAIL chest commit slot=%d @ (%d,%d,%d)\n", slot, x, y, z);
        return false;
    }
    return true;
}

struct CompProbe {
    ProbeIface iface;
    mc_world_iface wi;
    uint64_t next = 0;

    void init(mc_chunk_store* store) {
        iface.store = store;
        wi = mc_world_iface{};
        wi.ctx = &iface;
        wi.get_state = &probe_get;
        wi.set_state = &probe_set;
    }
    void run_tick(uint64_t t) {
        mc_redstone_tick_pump(t);
        (void)mc_world_updates_tick(t, &wi, nullptr, nullptr);
    }
    // 运行 [.., t) 的 tick（不运行 t）。
    void to(uint64_t t) {
        while (next < t) {
            run_tick(next);
            ++next;
        }
    }
    // 运行 [.., t] 的 tick（含 t）。
    void through(uint64_t t) {
        while (next <= t) {
            run_tick(next);
            ++next;
        }
    }
};

// ---- 场景 1：oracle-components 逐 lane（Y=220，BASE=100000）----
void run_probe_components(void) {
    const int Y = 220;
    const uint64_t B = 100000;
    const uint32_t stone = default_state_of("stone");
    const uint32_t wire = default_state_of("redstone_wire");
    const uint32_t lamp_off = lamp_state(false);
    const uint32_t rblock = default_state_of("redstone_block");
    const uint32_t obsidian = default_state_of("obsidian");
    const uint32_t hopper = default_state_of("hopper");
    const uint32_t torch_lit = torch_state(true);
    const uint32_t walltorch = wall_torch_state(kWest, true);
    const FaceDesc* btn = stone_button_desc();
    if (btn == nullptr) {
        std::printf("[redstone-probe] FAIL components: stone_button missing\n");
        return;
    }

    probe_foundation(Y - 1, 0, 12, -1, 64);
    CompProbe cp;
    cp.init(g.store);
    cp.next = B + 20;

    // ---- oracle tick 20：settled component scenes ----
    // RP_ON: lever(2,0) -> repeater(3,0 west,delay2) -> wire(4,0) -> lamp(5,0)
    probe_put_cmd(2, Y, 0, lever_state(true));
    probe_put_cmd(3, Y, 0, repeater_state(kWest, 2, false, false));
    probe_put_cmd(4, Y, 0, wire);
    probe_put_cmd(5, Y, 0, lamp_off);
    // RP_LOCK: main(4,3 west,delay1) input lever(3,3); L(4,2 north,delay1) lever(4,1)
    probe_put_cmd(3, Y, 3, lever_state(true));
    probe_put_cmd(4, Y, 3, repeater_state(kWest, 1, false, false));
    probe_put_cmd(4, Y, 2, repeater_state(kNorth, 1, false, false));
    probe_put_cmd(4, Y, 1, lever_state(true));
    // RP_UNLOCK: main(4,7 west,delay1) input lever(3,7); L(4,6 north,delay1) lever(4,5 off)
    probe_put_cmd(3, Y, 7, lever_state(true));
    probe_put_cmd(4, Y, 7, repeater_state(kWest, 1, false, false));
    probe_put_cmd(4, Y, 6, repeater_state(kNorth, 1, false, false));
    probe_put_cmd(4, Y, 5, lever_state(false));
    // CP_CMP: lever(2,11) -> comparator(3,11 west compare) -> wire(4,11) -> lamp(5,11)
    probe_put_cmd(2, Y, 11, lever_state(true));
    probe_put_cmd(3, Y, 11, comparator_state(kWest, false, false));
    probe_put_cmd(4, Y, 11, wire);
    probe_put_cmd(5, Y, 11, lamp_off);
    // CP_SUB: input lever(2,15)=15; side wires (3,13),(3,14) fed by lever(3,12) => alt=14
    probe_put_cmd(2, Y, 15, lever_state(true));
    probe_put_cmd(3, Y, 15, comparator_state(kWest, true, false));
    probe_put_cmd(4, Y, 15, wire);
    probe_put_cmd(5, Y, 15, lamp_off);
    probe_put_cmd(3, Y, 12, lever_state(true));
    probe_put_cmd(3, Y, 13, wire);
    probe_put_cmd(3, Y, 14, wire);
    // CP_ALT: lever(1,18) -> wire(2,18) -> wire(3,18, power 14) -> comparator(4,18 west)
    //         side redstone_block(4,17) => alt 15 > 14 => output 0; wire(5,18)
    probe_put_cmd(1, Y, 18, lever_state(true));
    probe_put_cmd(2, Y, 18, wire);
    probe_put_cmd(3, Y, 18, wire);
    probe_put_cmd(4, Y, 18, comparator_state(kWest, false, false));
    probe_put_cmd(5, Y, 18, wire);
    probe_put_cmd(4, Y, 17, rblock);
    // CP_CHEST（oracle z=70 → 50）: chest(2,50) -> comparator(3,50 west) -> wire(4,50)
    if (!probe_put_chest(2, Y, 50, default_state_of("chest"))) return;
    probe_put_cmd(3, Y, 50, comparator_state(kWest, false, false));
    probe_put_cmd(4, Y, 50, wire);
    cp.through(B + 20);

    // ---- 时序检查（oracle watches）：RP_LOCK @22, RP_ON @23/24 ----
    cp.through(B + 22);
    probe_print("M.RP_LOCK.main.t22", 4, Y, 3);
    probe_print("M.RP_LOCK.side.t22", 4, Y, 2);
    cp.through(B + 23);
    probe_print("M.RP_ON.repeater.t23", 3, Y, 0);
    cp.through(B + 24);
    probe_print("M.RP_ON.repeater.t24", 3, Y, 0);
    probe_print("M.RP_ON.wire.t24", 4, Y, 0);
    cp.through(B + 25);
    // oracle step tick 25：箱子 slot0 = stone 64 → 比较器输出 1（tick 27）
    (void)probe_chest_set(2, Y, 50, 0, "minecraft:stone", 64);
    mc_redstone_notify_container_change(2, Y, 50);

    // ---- oracle tick 30：timing lanes + observer + pistons + support ----
    cp.to(B + 30);
    // RP2 z=24, RP1 z=27, RP4 z=30
    probe_put_cmd(2, Y, 24, lever_state(false));
    probe_put_cmd(3, Y, 24, repeater_state(kWest, 2, false, false));
    probe_put_cmd(4, Y, 24, wire);
    probe_put_cmd(2, Y, 27, lever_state(false));
    probe_put_cmd(3, Y, 27, repeater_state(kWest, 1, false, false));
    probe_put_cmd(4, Y, 27, wire);
    probe_put_cmd(2, Y, 30, lever_state(false));
    probe_put_cmd(3, Y, 30, repeater_state(kWest, 4, false, false));
    probe_put_cmd(4, Y, 30, wire);
    // CPT z=33 comparator timing
    probe_put_cmd(2, Y, 33, lever_state(false));
    probe_put_cmd(3, Y, 33, comparator_state(kWest, false, false));
    probe_put_cmd(4, Y, 33, wire);
    // SHORT z=36: delay=4, 1-tick pulse (lever on @45, off @46) → on 53, off 61
    probe_put_cmd(2, Y, 36, lever_state(false));
    probe_put_cmd(3, Y, 36, repeater_state(kWest, 4, false, false));
    probe_put_cmd(4, Y, 36, wire);
    // OBS z=21: observer(3,21 east), wire(2,21), lamp(1,21); front (4,21) flips @45
    probe_put_cmd(3, Y, 21, observer_state(kEast, false));
    probe_put_cmd(2, Y, 21, wire);
    probe_put_cmd(1, Y, 21, lamp_off);
    // PISTON z=39: piston(3,39 east), stone(4,39), stone(5,39); trigger block(3,38) @45
    probe_put_cmd(3, Y, 39, piston_state(false, kEast, false));
    probe_put_cmd(4, Y, 39, stone);
    probe_put_cmd(5, Y, 39, stone);
    // PISTON_IMM z=42: piston(3,42 east), obsidian(4,42); trigger block(3,41) @45
    probe_put_cmd(3, Y, 42, piston_state(false, kEast, false));
    probe_put_cmd(4, Y, 42, obsidian);
    // STICKY z=45: sticky(3,45 east), stone(4,45); trigger block(3,44) @45, release @65
    probe_put_cmd(3, Y, 45, piston_state(true, kEast, false));
    probe_put_cmd(4, Y, 45, stone);
    // QC z=48: piston(3,48 east), stone(4,48), hopper(3,49), wire(3,50); block(2,50) @45
    probe_put_cmd(3, Y, 48, piston_state(false, kEast, false));
    probe_put_cmd(4, Y, 48, stone);
    probe_put_cmd(3, Y + 1, 48, hopper);
    probe_put_cmd(3, Y + 2, 48, wire);
    // support lanes (oracle z=54,57,60,63,66 → 51,54,57,60,63)
    probe_put_cmd(3, Y, 51, stone);
    probe_put_cmd(3, Y + 1, 51, wire);
    probe_put_cmd(2, Y, 54, stone);
    probe_put_cmd(2, Y + 1, 54, lever_state(true));
    probe_put_cmd(2, Y, 57, stone);
    probe_put_cmd(2, Y + 1, 57, button_state(*btn, false));
    probe_put_cmd(3, Y + 1, 60, stone);
    probe_put_cmd(2, Y + 1, 60, walltorch);
    probe_put_cmd(2, Y, 63, stone);
    probe_put_cmd(2, Y + 1, 63, torch_lit);
    cp.through(B + 30);

    // ---- oracle tick 45：triggers ----
    cp.to(B + 45);
    probe_put_cmd(2, Y, 24, lever_state(true));
    probe_put_cmd(2, Y, 27, lever_state(true));
    probe_put_cmd(2, Y, 30, lever_state(true));
    probe_put_cmd(2, Y, 33, lever_state(true));
    probe_put_cmd(2, Y, 36, lever_state(true));
    probe_put_cmd(4, Y, 21, stone);          // observer front air -> stone
    probe_put_cmd(3, Y, 38, rblock);         // PISTON
    probe_put_cmd(3, Y, 41, rblock);         // PISTON_IMM
    probe_put_cmd(3, Y, 44, rblock);         // STICKY
    probe_put_cmd(2, Y + 2, 48, rblock);     // QC wire power
    probe_put_cmd(3, Y, 51, 0u);             // support drops
    probe_put_cmd(2, Y, 54, 0u);
    probe_put_cmd(2, Y, 57, 0u);
    probe_put_cmd(3, Y + 1, 60, 0u);
    probe_put_cmd(2, Y, 63, 0u);
    cp.through(B + 45);
    // oracle step tick 45：箱子 slot1 stone 64 + slot2 egg 16 → 输出 2（tick 47）
    (void)probe_chest_set(2, Y, 50, 1, "minecraft:stone", 64);
    (void)probe_chest_set(2, Y, 50, 2, "minecraft:egg", 16);
    mc_redstone_notify_container_change(2, Y, 50);

    // ---- oracle tick 46：short pulse 关断 ----
    cp.to(B + 46);
    probe_put_cmd(2, Y, 36, lever_state(false));
    cp.through(B + 46);
    probe_print("M.RP1.repeater.t46", 3, Y, 27);
    probe_print("M.CPT.comparator.t46", 3, Y, 33);
    probe_print("M.OBS.observer.t46", 3, Y, 21);
    probe_print("M.PISTON.base.t46", 3, Y, 39);
    probe_print("M.PISTON.b4.t46", 4, Y, 39);
    probe_print("M.PISTON.b5.t46", 5, Y, 39);
    probe_print("M.STICKY.base.t46", 3, Y, 45);
    probe_print("M.STICKY.b4.t46", 4, Y, 45);
    probe_print("M.STICKY.b5.t46", 5, Y, 45);
    probe_print("M.QC.base.t46", 3, Y, 48);
    probe_print("M.QC.b4.t46", 4, Y, 48);
    probe_print("M.QC.b5.t46", 5, Y, 48);
    probe_print("M.QC.hopper.t46", 3, Y + 1, 48);

    cp.through(B + 47);
    probe_print("M.RP1.repeater.t47", 3, Y, 27);
    probe_print("M.RP1.wire.t47", 4, Y, 27);
    probe_print("M.CPT.comparator.t47", 3, Y, 33);
    probe_print("M.CPT.wire.t47", 4, Y, 33);
    probe_print("M.OBS.observer.t47", 3, Y, 21);
    probe_print("M.OBS.wire.t47", 2, Y, 21);
    probe_print("M.RP2.repeater.t47", 3, Y, 24);
    probe_print("M.RP4.repeater.t47", 3, Y, 30);
    cp.through(B + 48);
    probe_print("M.OBS.observer.t48", 3, Y, 21);
    probe_print("M.OBS.wire.t48", 2, Y, 21);
    cp.through(B + 49);
    probe_print("M.RP2.repeater.t49", 3, Y, 24);
    probe_print("M.OBS.observer.t49", 3, Y, 21);
    probe_print("M.OBS.wire.t49", 2, Y, 21);
    cp.through(B + 50);
    probe_print("M.STICKY.base.t50", 3, Y, 45);
    probe_print("M.STICKY.b4.t50", 4, Y, 45);
    probe_print("M.STICKY.b5.t50", 5, Y, 45);
    probe_print("M.PISTON.base.t50", 3, Y, 39);
    probe_print("M.PISTON.b4.t50", 4, Y, 39);
    probe_print("M.PISTON.b5.t50", 5, Y, 39);
    probe_print("M.PISTON.b6.t50", 6, Y, 39);
    probe_print("M.PISTON_IMM.base.t50", 3, Y, 42);
    probe_print("M.QC.base.t50", 3, Y, 48);
    probe_print("M.QC.b4.t50", 4, Y, 48);
    probe_print("M.QC.b5.t50", 5, Y, 48);
    probe_print("M.QC.hopper.t50", 3, Y + 1, 48);
    probe_print("M.OBS.lamp.t50", 1, Y, 21);
    cp.through(B + 52);
    probe_print("M.RP4.repeater.t52", 3, Y, 30);
    cp.through(B + 53);
    probe_print("M.RP4.repeater.t53", 3, Y, 30);
    probe_print("M.RP4.wire.t53", 4, Y, 30);
    probe_print("M.SHORT.repeater.t53", 3, Y, 36);
    probe_print("M.SHORT.wire.t53", 4, Y, 36);
    probe_print("M.CP_CHEST.comparator.t53", 3, Y, 50);
    probe_print("M.CP_CHEST.wire.t53", 4, Y, 50);
    cp.through(B + 61);
    probe_print("M.SHORT.repeater.t61", 3, Y, 36);
    probe_print("M.SHORT.wire.t61", 4, Y, 36);

    // ---- oracle tick 65：release timing inputs + sticky retract ----
    cp.to(B + 65);
    probe_put_cmd(2, Y, 24, lever_state(false));
    probe_put_cmd(2, Y, 27, lever_state(false));
    probe_put_cmd(2, Y, 30, lever_state(false));
    probe_put_cmd(2, Y, 33, lever_state(false));
    probe_put_cmd(3, Y, 44, 0u);
    cp.through(B + 65);
    cp.through(B + 67);
    probe_print("M.RP1.repeater.t67", 3, Y, 27);
    probe_print("M.RP1.wire.t67", 4, Y, 27);
    cp.through(B + 69);
    probe_print("M.RP2.repeater.t69", 3, Y, 24);
    probe_print("M.RP2.wire.t69", 4, Y, 24);
    cp.through(B + 73);
    probe_print("M.RP4.repeater.t73", 3, Y, 30);
    cp.through(B + 105);

    // ---- oracle probe tick 105（key 与 oracle S.* 一致）----
    probe_print("S.RP_ON.repeater", 3, Y, 0);
    probe_print("S.RP_ON.wire", 4, Y, 0);
    probe_print("S.RP_ON.lamp", 5, Y, 0);
    probe_print("S.RP_LOCK.main", 4, Y, 3);
    probe_print("S.RP_LOCK.side", 4, Y, 2);
    probe_print("S.RP_LOCK.lever", 4, Y, 1);
    probe_print("S.RP_UNLOCK.main", 4, Y, 7);
    probe_print("S.RP_UNLOCK.side", 4, Y, 6);
    probe_print("S.CP_CMP.comparator", 3, Y, 11);
    probe_print("S.CP_CMP.wire", 4, Y, 11);
    probe_print("S.CP_CMP.lamp", 5, Y, 11);
    probe_print("S.CP_SUB.comparator", 3, Y, 15);
    probe_print("S.CP_SUB.wire", 4, Y, 15);
    probe_print("S.CP_SUB.lamp", 5, Y, 15);
    probe_print("S.CP_ALT.comparator", 4, Y, 18);
    probe_print("S.CP_ALT.wire", 5, Y, 18);
    probe_print("S.CP_ALT.inputwire", 3, Y, 18);
    probe_print("S.CP_CHEST.comparator", 3, Y, 50);
    probe_print("S.CP_CHEST.wire", 4, Y, 50);
    probe_print("S.PISTON.base", 3, Y, 39);
    probe_print("S.PISTON.b4", 4, Y, 39);
    probe_print("S.PISTON.b5", 5, Y, 39);
    probe_print("S.PISTON.b6", 6, Y, 39);
    probe_print("S.PISTON_IMM.base", 3, Y, 42);
    probe_print("S.PISTON_IMM.obs", 4, Y, 42);
    probe_print("S.STICKY.base", 3, Y, 45);
    probe_print("S.STICKY.b4", 4, Y, 45);
    probe_print("S.STICKY.b5", 5, Y, 45);
    probe_print("S.QC.base", 3, Y, 48);
    probe_print("S.QC.b4", 4, Y, 48);
    probe_print("S.QC.b5", 5, Y, 48);
    probe_print("S.QC.hopper", 3, Y + 1, 48);
    probe_print("S.QC.wire", 3, Y + 2, 48);
    probe_print("S.SUP.wire", 3, Y + 1, 51);
    probe_print("S.SUP.lever", 2, Y + 1, 54);
    probe_print("S.SUP.button", 2, Y + 1, 57);
    probe_print("S.SUP.walltorch", 2, Y + 1, 60);
    probe_print("S.SUP.rtorch", 2, Y + 1, 63);
    probe_print("S.OBS.observer", 3, Y, 21);
    probe_print("S.OBS.wire", 2, Y, 21);
    probe_print("S.OBS.block", 4, Y, 21);
    probe_print("S.OBS.lamp", 1, Y, 21);

    // 清理探针创建的容器 BE（恢复 air 由 probe_restore 完成）。
    {
        const uint32_t cs = get_state(g.store, 2, Y, 50);
        if (mc::containers::kind_of_state(cs) != mc::containers::Kind::none) {
            (void)mc::containers::apply_block(g.store, {2, Y, 50}, cs, 0u);
        }
    }
}

// ---- 场景 2：oracle-extra 逐 lane（A setblock-only / B 12 块推 / C 13 块失败 /
//      D 黏性收回 / E 黏性阻挡拉回 / F DESTROY / G delay=3）；Y=240, BASE=200000 ----
void run_probe_components_extra(void) {
    const int Y = 240;
    const uint64_t B = 200000;
    const uint32_t stone = default_state_of("stone");
    const uint32_t wire = default_state_of("redstone_wire");
    const uint32_t rblock = default_state_of("redstone_block");
    const uint32_t obsidian = default_state_of("obsidian");

    probe_foundation(Y - 1, 0, 17, -1, 44);
    CompProbe cp;
    cp.init(g.store);
    cp.next = B + 15;

    // A. setblock-only：lever(2,0) 在 tick 15 放置并结算（通知 (3,0) 时那里还是空气），
    //    中继器(3,0 west,delay1) 在 tick 20 单独 /setblock，无后续邻块变化 → 应保持
    //    powered=false（Paper setblock 不调用 setPlacedBy，也没有对自己发邻居更新）。
    probe_put_cmd(2, Y, 0, lever_state(true));
    cp.through(B + 15);
    // A(续): tick 20 只放中继器（无后续邻块变化）。
    probe_put_cmd(3, Y, 0, repeater_state(kWest, 1, false, false));
    // B. 12-block push: piston(2,10 east) + stone x=3..14
    probe_put_cmd(2, Y, 10, piston_state(false, kEast, false));
    for (int x = 3; x <= 14; ++x) probe_put_cmd(x, Y, 10, stone);
    // C. 13-block push must fail: piston(2,14 east) + stone x=3..15
    probe_put_cmd(2, Y, 14, piston_state(false, kEast, false));
    for (int x = 3; x <= 15; ++x) probe_put_cmd(x, Y, 14, stone);
    // D. sticky pull: sticky(2,20 east) + stone(3,20); trigger(2,19) @25, release @35
    probe_put_cmd(2, Y, 20, piston_state(true, kEast, false));
    probe_put_cmd(3, Y, 20, stone);
    // E. sticky blocked pull: sticky(2,24 east) + stone(3,24); trigger(2,23) @25;
    //    obsidian at (4,24) @35; release @40
    probe_put_cmd(2, Y, 24, piston_state(true, kEast, false));
    probe_put_cmd(3, Y, 24, stone);
    // F. DESTROY: piston(2,30 east) + stone(3,30) + wire(4,30); trigger(2,29) @25
    probe_put_cmd(2, Y, 30, piston_state(false, kEast, false));
    probe_put_cmd(3, Y, 30, stone);
    probe_put_cmd(4, Y, 30, wire);
    // G. delay=3: lever(2,40 off) + repeater(3,40 west,delay3) + wire(4,40); on @35, off @45
    probe_put_cmd(2, Y, 40, lever_state(false));
    probe_put_cmd(3, Y, 40, repeater_state(kWest, 3, false, false));
    probe_put_cmd(4, Y, 40, wire);
    cp.through(B + 20);

    // tick 25 triggers
    cp.to(B + 25);
    probe_put_cmd(2, Y, 9, rblock);    // B
    probe_put_cmd(2, Y, 13, rblock);   // C
    probe_put_cmd(2, Y, 19, rblock);   // D
    probe_put_cmd(2, Y, 23, rblock);   // E
    probe_put_cmd(2, Y, 29, rblock);   // F
    cp.through(B + 25);
    cp.through(B + 26);
    probe_print("M.B.base.t26", 2, Y, 10);
    probe_print("M.B.head.t26", 3, Y, 10);
    probe_print("M.B.x4.t26", 4, Y, 10);
    probe_print("M.B.x15.t26", 15, Y, 10);
    probe_print("M.C.base.t26", 2, Y, 14);
    probe_print("M.D.base.t26", 2, Y, 20);
    probe_print("M.D.seat.t26", 3, Y, 20);
    probe_print("M.D.tip.t26", 4, Y, 20);
    probe_print("M.F.base.t26", 2, Y, 30);
    probe_print("M.F.head.t26", 3, Y, 30);
    probe_print("M.F.x4.t26", 4, Y, 30);

    // tick 35: D release; E obsidian at (4,24); G lever on
    cp.to(B + 35);
    probe_put_cmd(2, Y, 19, 0u);
    probe_put_cmd(4, Y, 24, obsidian);
    probe_put_cmd(2, Y, 40, lever_state(true));
    cp.through(B + 35);
    cp.through(B + 38);
    probe_print("M.D.base.t38", 2, Y, 20);
    probe_print("M.D.seat.t38", 3, Y, 20);
    probe_print("M.D.tip.t38", 4, Y, 20);
    probe_print("M.E.base.t38", 2, Y, 24);
    probe_print("M.E.seat.t38", 3, Y, 24);
    probe_print("M.E.tip.t38", 4, Y, 24);

    // tick 40: E release
    cp.to(B + 40);
    probe_put_cmd(2, Y, 23, 0u);
    cp.through(B + 40);
    cp.through(B + 41);
    probe_print("M.G.repeater.t41", 3, Y, 40);
    probe_print("M.G.wire.t41", 4, Y, 40);
    probe_print("M.E.base.t41", 2, Y, 24);
    probe_print("M.E.seat.t41", 3, Y, 24);
    probe_print("M.E.tip.t41", 4, Y, 24);

    // tick 45: G lever off
    cp.to(B + 45);
    probe_put_cmd(2, Y, 40, lever_state(false));
    cp.through(B + 45);
    cp.through(B + 50);
    // oracle-extra 的 S.G.* 在 tick=50 采样（lever 在 45 关断、delay=3 → 51 才灭）。
    probe_print("S.G.repeater", 3, Y, 40);
    probe_print("S.G.wire", 4, Y, 40);
    cp.through(B + 52);
    probe_print("M.G.repeater.t52", 3, Y, 40);
    probe_print("M.G.wire.t52", 4, Y, 40);
    cp.through(B + 55);

    probe_print("S.A.repeater", 3, Y, 0);
    probe_print("S.B.base", 2, Y, 10);
    probe_print("S.B.head", 3, Y, 10);
    probe_print("S.B.x4", 4, Y, 10);
    probe_print("S.B.x15", 15, Y, 10);
    probe_print("S.C.base", 2, Y, 14);
    probe_print("S.C.x3", 3, Y, 14);
    probe_print("S.C.x15", 15, Y, 14);
    probe_print("S.D.base", 2, Y, 20);
    probe_print("S.D.seat", 3, Y, 20);
    probe_print("S.D.tip", 4, Y, 20);
    probe_print("S.E.base", 2, Y, 24);
    probe_print("S.E.seat", 3, Y, 24);
    probe_print("S.E.tip", 4, Y, 24);
    probe_print("S.F.base", 2, Y, 30);
    probe_print("S.F.head", 3, Y, 30);
    probe_print("S.F.x4", 4, Y, 30);
}

}  // namespace

// ---------------------------------------------------------------------------
//  网络验收种子：拉杆 + 15 格红石线（x=48 拉杆 / x=49..63 线 / y=-59 / z=42）
// ---------------------------------------------------------------------------
extern "C" int mc_redstone_seed_net_demo(struct mc_chunk_store* store) {
    if (!g.ready || store == nullptr) return -1;
    const int y = -59;
    const int z = 42;
    const uint32_t old_lever = get_state(store, 48, y, z);
    const uint32_t lever_s = lever_state(false);
    if (mc_store_apply_silent(store, 48, y, z, lever_s) == 0) return -1;
    (void)mc_world_updates_notify(48, y, z, old_lever, lever_s);
    const uint32_t wire_s = mc_reg_block_default_state(static_cast<uint32_t>(
        mc_reg_find_block("redstone_wire")));
    for (int x = 49; x <= 63; ++x) {
        const uint32_t old = get_state(store, x, y, z);
        if (mc_store_apply_silent(store, x, y, z, wire_s) == 0) return -1;
        (void)mc_world_updates_notify(x, y, z, old, wire_s);
    }
    std::printf("[redstone-net-seed] lever @ (48,%d,%d) powered=false; wire x=49..63\n", y, z);
    return 0;
}

extern "C" int mc_redstone_probe_run(struct mc_chunk_store* store) {
    if (!g.ready || store == nullptr) {
        std::printf("[redstone-probe] skipped: not ready/store\n");
        return -1;
    }
    g_saved_count = 0;
    (void)run_probe_scenes();
    run_probe_perf_15line();
    run_probe_perf_100();
    run_probe_interact_and_delays();
    run_probe_components();
    probe_restore();
    // 场景 2 使用独立 Y 区（240）与独立保存表：先恢复场景 1 再跑，避免超过 kMaxSaved。
    run_probe_components_extra();
    probe_restore();
    mc_redstone_stats stats{};
    mc_redstone_stats_get(&stats);
    std::printf("[redstone-probe] stats wire_evals=%llu wire_writes=%llu lamp_writes=%llu "
                "lamp_off_sched=%llu lamp_off_dedup=%llu button_presses=%llu "
                "button_releases=%llu lever_toggles=%llu repeater_writes=%llu "
                "comparator_writes=%llu observer_writes=%llu piston_extend=%llu "
                "piston_retract=%llu support_drops=%llu interact_repeater=%llu "
                "interact_comparator=%llu meta=%d\n",
                static_cast<unsigned long long>(stats.wire_evals),
                static_cast<unsigned long long>(stats.wire_writes),
                static_cast<unsigned long long>(stats.lamp_writes),
                static_cast<unsigned long long>(stats.lamp_off_sched),
                static_cast<unsigned long long>(stats.lamp_off_dedup),
                static_cast<unsigned long long>(stats.button_presses),
                static_cast<unsigned long long>(stats.button_releases),
                static_cast<unsigned long long>(stats.interact_lever),
                static_cast<unsigned long long>(stats.repeater_writes),
                static_cast<unsigned long long>(stats.comparator_writes),
                static_cast<unsigned long long>(stats.observer_writes),
                static_cast<unsigned long long>(stats.piston_extend),
                static_cast<unsigned long long>(stats.piston_retract),
                static_cast<unsigned long long>(stats.support_drops),
                static_cast<unsigned long long>(stats.interact_repeater),
                static_cast<unsigned long long>(stats.interact_comparator),
                g.meta_ok ? 1 : 0);
    return 0;
}
