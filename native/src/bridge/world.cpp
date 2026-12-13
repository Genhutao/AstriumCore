// ============================================================================
//  世界块 v1 —— 实现（布局常量、初始模式填充、覆盖层提交）
//
//  并发模型（world-layout-v1 §2.2）：
//    - overlay_pushed   ：Java 写（release）；本侧 acquire 读
//    - overlay_committed：本侧写（release）；Java acquire 读
//    单生产者（Java tick 线程）/ 单消费者（C++ 宿主线程），无锁。
//
//  内存归 mc_bridge_create 分配（与桥区同一块内存）；本文件只初始化/提交。
// ============================================================================
#include "world.h"

#include <atomic>
#include <cstddef>
#include <cstdint>

#include "mcchajian/bridge/impl/bridge_impl.h"

namespace mcchajian::bridge::world {
namespace {

// 定位世界块起始指针；reserved[0]==0 表示无世界。
inline unsigned char* world_base(mc_bridge* b) noexcept {
    if (b == nullptr || b->base == nullptr || b->header == nullptr) {
        return nullptr;
    }
    const std::uint64_t off = b->header->reserved[0];
    if (off == 0) {
        return nullptr;
    }
    return static_cast<unsigned char*>(b->base) + static_cast<std::size_t>(off);
}

inline std::uint32_t* blocks_of(unsigned char* wb) noexcept {
    return reinterpret_cast<std::uint32_t*>(wb + static_cast<std::size_t>(kBlocksOff));
}

} // namespace

void world_init(mc_bridge* b) noexcept {
    unsigned char* wb = world_base(b);
    if (wb == nullptr) {
        return;
    }
    auto* h = reinterpret_cast<header*>(wb);

    h->magic             = kMagic;
    h->abi               = kAbi;
    h->bits              = kBits;
    h->blocks_off        = kBlocksOff;
    h->overlay_off       = kOverlayOff;
    h->overlay_cap       = kOverlayCap;
    h->overlay_pushed    = 0;
    h->overlay_committed = 0;
    h->reserved0         = 0;
    h->reserved1         = 0;
    for (std::size_t i = 0; i < 6; ++i) {
        h->reserved2[i] = 0;
    }

    // 初始方块模式（必须与 Java 探针一致）：
    //   state = (x + z*64 + y*4096) & 0x3FFFF
    // 与索引 x | (z<<6) | (y<<12) 完全等价（各轴 6 位，无重叠）。
    std::uint32_t* blocks = blocks_of(wb);
    for (std::uint64_t y = 0; y < kDim; ++y) {
        for (std::uint64_t z = 0; z < kDim; ++z) {
            for (std::uint64_t x = 0; x < kDim; ++x) {
                const std::uint64_t index = x | (z << 6) | (y << 12);
                const std::uint32_t state = static_cast<std::uint32_t>(
                    (x + z * 64ULL + y * 4096ULL) & 0x3FFFFULL);
                blocks[static_cast<std::size_t>(index)] = state;
            }
        }
    }
}

void commit_overlay(mc_bridge* b) noexcept {
    using detail::load_acquire;
    using detail::load_relaxed;
    using detail::store_release;

    unsigned char* wb = world_base(b);
    if (wb == nullptr) {
        return;
    }
    auto* h = reinterpret_cast<header*>(wb);
    if (h->magic != kMagic || h->abi != kAbi) {
        return; // 头未就绪/损坏：不提交
    }

    // acquire 读 pushed（Java release 发布），relaxed 读 committed（本线程自写）
    const std::uint64_t pushed    = load_acquire(h->overlay_pushed);
    const std::uint64_t committed = load_relaxed(h->overlay_committed);
    if (pushed <= committed) {
        return;
    }

    // 防御：正常协议下积压 < overlay_cap；异常时不越界重放，只取最近 cap 条。
    std::uint64_t start = committed;
    if (pushed - committed > kOverlayCap) {
        start = pushed - kOverlayCap;
    }

    const std::uint64_t mask = kOverlayCap - 1ULL;
    auto* records = reinterpret_cast<const overlay_record*>(
        wb + static_cast<std::size_t>(kOverlayOff));
    std::uint32_t* blocks = blocks_of(wb);
    const std::uint64_t dim_mask = kDim - 1ULL;

    for (std::uint64_t seq = start; seq < pushed; ++seq) {
        const overlay_record& rec = records[static_cast<std::size_t>(seq & mask)];
        const std::uint64_t x = rec.x;
        const std::uint64_t y = rec.y;
        const std::uint64_t z = rec.z;
        if ((x | y | z) > dim_mask) {
            continue; // 越界记录：拒绝写入（调用方本应判空）
        }
        const std::uint64_t index = x | (z << 6) | (y << 12);
        blocks[static_cast<std::size_t>(index)] = rec.state;
    }

    // 先应用、后 release 发布 committed，保证下一 tick 及 Java 侧 acquire 可见。
    store_release(h->overlay_committed, pushed);
}

} // namespace mcchajian::bridge::world
