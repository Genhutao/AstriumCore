// ============================================================================
//  共享内存布局清单 —— 拉取式注册（B1）
//
//  mc_layout_register_all() 只调用**既有公开访问器**把各区域当前描述抄进清单，
//  不修改任何拥有者文件、不持有所有权，因此与各模块零耦合：
//    - 桥 / 世界块 / 事件环   <- mc_bridge_current()（impl/bridge_impl.h 的内部视图）
//    - store v2 视图          <- mc_store_view_ptr() / mc_store_view_bytes()（本任务新增）
//    - store 写通知环         <- mc_store_cmd_ring() / mc_store_cmd_ring_capacity()
//    - 实体池                 <- mc_entity_pool() / mc_entity_pool_capacity()
//    - 注册表两张 u16 表      <- mc_reg_state_table() / mc_reg_default_state_table()
//
//  幂等：同 kind 覆盖；区域不存在（未挂载 / 分配失败）时**不登记**，保留上次值。
//  最后统一 mc_layout_publish() 重算 total_bytes。
// ============================================================================
#include "layout.h"

#include <cstdint>

#include "mcchajian/bridge/abi.h"
#include "mcchajian/bridge/impl/bridge_impl.h"
#include "mcchajian/registry/state.h"

#include "entitypool.h"
#include "store.h"
#include "storeview.h"
#include "world.h"

namespace {

constexpr std::uint64_t kCmdRecordBytes  = 32ULL; // 桥命令 / 事件记录
constexpr std::uint64_t kCmdRingHeader   = 64ULL; // store 写通知环头（8 × u64）
constexpr std::uint64_t kEntitySlotBytes = 48ULL; // 实体槽

// 指针 -> 清单里的进程虚拟地址。
std::uint64_t addr_of(const void* p) noexcept {
    return static_cast<std::uint64_t>(reinterpret_cast<std::uintptr_t>(p));
}

// base/bytes 有效才登记（避免把"未挂载"写成一条 0 区域）。
void register_if(uint32_t kind, std::uint64_t base, std::uint64_t bytes,
                 std::uint64_t capacity) noexcept {
    if (base == 0ULL || bytes == 0ULL) {
        return;
    }
    (void)mc_layout_register(kind, base, bytes, capacity);
}

} // namespace

extern "C" void mc_layout_register_all(void) {
    (void)mc_layout(); // 确保清单已分配

    // ---------------------------------------------------------------- 桥区
    mc_bridge* b = mc_bridge_current();
    if (b != nullptr && b->base != nullptr && b->header != nullptr) {
        const std::uint64_t bridge_base = addr_of(b->base);
        register_if(MC_LA_BRIDGE, bridge_base, static_cast<std::uint64_t>(b->total_bytes),
                    static_cast<std::uint64_t>(b->cmd_capacity));

        const mc_bridge_header* h = b->header;

        // 事件环：桥区内 base+event_offset 起的 ev_capacity*32 B 记录区。
        if (h->event_capacity != 0ULL) {
            register_if(MC_LA_EVENTRING, bridge_base + h->event_offset,
                        h->event_capacity * kCmdRecordBytes, h->event_capacity);
        }

        // 世界块：header.reserved[0] != 0 表示桥区内含世界块（world-layout-v1 §1）。
        // 布局常量取自 world.h（与 bridge 创建时使用同一套冻结值）。
        const std::uint64_t world_offset = h->reserved[0];
        if (world_offset != 0ULL) {
            register_if(MC_LA_WORLD, bridge_base + world_offset,
                        mcchajian::bridge::world::kTotalBytes,
                        mcchajian::bridge::world::kOverlayCap);
        }
        // 注：桥自带的命令环是 BRIDGE 的子区域（base+ring_offset），其容量已在
        // BRIDGE.capacity；MC_LA_CMDRING 留给 store 的 P15 写通知环（另一个对象）。
    }

    // ---------------------------------------------------------------- store v2 视图
    void* view = mc_store_view_ptr();
    if (view != nullptr) {
        const std::uint64_t view_bytes = mc_store_view_bytes();
        if (view_bytes != 0ULL) {
            // capacity 记 chunk 数（v2 头 +16/+24 = chunks_x/chunks_z）。
            const auto* hdr = static_cast<const std::uint64_t*>(view);
            const std::uint64_t chunks_x = hdr[2];
            const std::uint64_t chunks_z = hdr[3];
            register_if(MC_LA_VIEW, addr_of(view), view_bytes, chunks_x * chunks_z);
        }
    }

    // ---------------------------------------------------------------- store 写通知环
    // 注意：mc_store_cmd_ring[_capacity]() 首次调用会懒分配环（512 KiB，进程内稳定）。
    const std::uint64_t* ring = mc_store_cmd_ring();
    const std::uint32_t ring_cap = mc_store_cmd_ring_capacity();
    if (ring != nullptr && ring_cap != 0U) {
        register_if(MC_LA_CMDRING, addr_of(ring),
                    kCmdRingHeader + static_cast<std::uint64_t>(ring_cap) * kCmdRecordBytes,
                    static_cast<std::uint64_t>(ring_cap));
    }

    // ---------------------------------------------------------------- 实体池
    void* pool = mc_entity_pool();
    const std::uint32_t pool_cap = mc_entity_pool_capacity();
    if (pool != nullptr && pool_cap != 0U) {
        register_if(MC_LA_ENTITY, addr_of(pool),
                    static_cast<std::uint64_t>(pool_cap) * kEntitySlotBytes,
                    static_cast<std::uint64_t>(pool_cap));
    }

    // ---------------------------------------------------------------- 注册表镜像表
    const uint16_t* state_tbl = mc_reg_state_table();
    const std::uint32_t state_len = mc_reg_state_table_len();
    if (state_tbl != nullptr && state_len != 0U) {
        register_if(MC_LA_REGTABLE, addr_of(state_tbl),
                    static_cast<std::uint64_t>(state_len) * 2ULL,
                    static_cast<std::uint64_t>(state_len));
    }

    const uint16_t* default_tbl = mc_reg_default_state_table();
    const std::uint32_t default_len = mc_reg_default_state_table_len();
    if (default_tbl != nullptr && default_len != 0U) {
        register_if(MC_LA_DEFAULTSTATE, addr_of(default_tbl),
                    static_cast<std::uint64_t>(default_len) * 2ULL,
                    static_cast<std::uint64_t>(default_len));
    }

    // ---------------------------------------------------------------- 发布
    (void)mc_layout_publish();
}

// ============================================================================
//  R3（B2）：区域重建 / 销毁后的清单重注册
//
//  审查缺口：mc_bridge_destroy() 不撤销清单条目；mc_store_view_set_current_ptr()
//  （视图重建唯一入口）不重注册。两处都调用本函数，保证清单与真实区域一致：
//    - 桥已销毁 -> 撤销 BRIDGE / WORLD / EVENTRING 陈旧条目；
//    - v2 视图已迁移/失效 -> 撤销 VIEW 陈旧条目；
//    - 其余仍存在的区域按当前访问器幂等覆盖（重复 register 即覆盖）。
// ============================================================================
extern "C" void mc_layout_reregister_after_rebuild(void) {
    if (mc_bridge_current() == nullptr) {
        (void)mc_layout_unregister(MC_LA_BRIDGE);
        (void)mc_layout_unregister(MC_LA_WORLD);
        (void)mc_layout_unregister(MC_LA_EVENTRING);
    }
    if (mc_store_view_ptr() == nullptr) {
        (void)mc_layout_unregister(MC_LA_VIEW);
    }
    // 拉取式重注册：只覆盖仍存在的区域；最后统一 publish（重算 total_bytes）。
    mc_layout_register_all();
}
