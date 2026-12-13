// ============================================================================
//  世界块 v1 —— 内部布局（native/src/bridge 私有；不属于冻结 Bridge ABI）
//
//  依据：docs/contracts/world-layout-v1.md（已冻结，逐字遵守）
//    world_base = bridge_base + *(uint64*)(bridge_base + 96)   // reserved[0]
//    世界块位于桥区内部、64 B 对齐，不改变 Bridge ABI v1。
//
//  本头不新增任何导出符号：只有 layout 常量、POD 视图结构，
//  以及 world.cpp 中定义的两个内部 C++ 函数（detail 风格，非 C ABI）。
// ============================================================================
#pragma once

#include <cstddef>
#include <cstdint>

#include "mcchajian/bridge/abi.h"

namespace mcchajian::bridge::world {

// ---- 布局常量（世界块 v1 冻结值） -----------------------------------------
inline constexpr std::uint64_t kMagic          = 0x4D43574C445F3031ULL; // "MCWLD_01"
inline constexpr std::uint64_t kAbi            = 1ULL;
inline constexpr std::uint64_t kBits           = 6ULL;   // 每轴 6 位 -> 64^3
inline constexpr std::uint64_t kDim            = std::uint64_t{1} << kBits; // 64
inline constexpr std::uint64_t kHeaderBytes    = 128ULL;
inline constexpr std::uint64_t kBlocksOff      = 128ULL;
inline constexpr std::uint64_t kBytesPerBlock  = 4ULL;
inline constexpr std::uint64_t kBlockCount     = kDim * kDim * kDim; // 262144
inline constexpr std::uint64_t kOverlayOff     = kBlocksOff + kBlockCount * kBytesPerBlock; // 128 + 64^3*4
inline constexpr std::uint64_t kOverlayCap     = 4096ULL; // 必须为 2 的幂
inline constexpr std::uint64_t kOverlayRecordBytes = 16ULL;
inline constexpr std::uint64_t kTotalBytes     = kOverlayOff + kOverlayCap * kOverlayRecordBytes; // 1,114,240

static_assert((kOverlayCap & (kOverlayCap - 1)) == 0, "overlay_cap must be a power of two");
static_assert(kOverlayOff == 128ULL + 262144ULL * 4ULL, "overlay_off freeze");
static_assert(kTotalBytes == 1114240ULL, "world block total bytes freeze");

// ---- 世界头视图（world_base 起 128 B，全 uint64） --------------------------
struct header {
    std::uint64_t magic;            // 0
    std::uint64_t abi;              // 8
    std::uint64_t bits;             // 16
    std::uint64_t blocks_off;       // 24
    std::uint64_t overlay_off;      // 32
    std::uint64_t overlay_cap;      // 40
    std::uint64_t overlay_pushed;   // 48  Java 写（release 发布）
    std::uint64_t overlay_committed;// 56  C++ 写（release 发布）
    std::uint64_t reserved0;        // 64
    std::uint64_t reserved1;        // 72
    std::uint64_t reserved2[6];     // 80..127
};
static_assert(sizeof(header) == 128, "world header must be 128 bytes");
static_assert(offsetof(header, bits) == 16, "offset freeze");
static_assert(offsetof(header, overlay_off) == 32, "offset freeze");
static_assert(offsetof(header, overlay_pushed) == 48, "offset freeze");
static_assert(offsetof(header, overlay_committed) == 56, "offset freeze");

// ---- 覆盖层记录视图（16 B：x,y,z,state） -----------------------------------
struct overlay_record {
    std::uint32_t x;
    std::uint32_t y;
    std::uint32_t z;
    std::uint32_t state;
};
static_assert(sizeof(overlay_record) == 16, "overlay record must be 16 bytes");

// ---- 内部函数（定义在 world.cpp；非 C ABI 导出） ---------------------------
// 初始化世界块头 + 填充初始方块模式；读取 bridge header 的 reserved[0] 定位。
void world_init(mc_bridge* b) noexcept;

// tick 开始提交覆盖层：[committed, pushed) -> blocks，再 release 发布 committed。
void commit_overlay(mc_bridge* b) noexcept;

} // namespace mcchajian::bridge::world
