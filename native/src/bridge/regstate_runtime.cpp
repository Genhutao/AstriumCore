// ============================================================================
//  运行时方块表：让 Java 侧注册的模组方块进入 C++ 世界层
//
//  背景（docs/audits/2026-12-17-content-layer-diagnosis.md）：native/gen/
//  block_registry.gen.cpp 把 kBlockCount=1166 冻结成编译期常量，mc_reg_* 全部是
//  只读的 extern "C" 强定义，无法重定义。于是模组方块在 Java 注册表里存在、宿主也能
//  按名字「识别」，但世界层不认识它 —— /setblock 放不下，客户端看不见。
//
//  本模块补上运行时那一段，但不碰生成文件：
//    - 运行时方块占用 block_index >= kGenBlockCount 的索引空间；
//    - 上界由 worldplay.cpp 的 flammable[2048]/passable_extra[2048] 决定（见下）；
//    - 查询走本模块的 mc_reg_runtime_* 系列，调用点按「先运行时、后生成表」的顺序查。
//
//  为什么上界是 2048：worldplay.cpp 里
//      uint8_t flammable[2048];
//      uint8_t passable_extra[2048];
//  是按下标索引的定长表，且已有 `b < 2048u` 守卫。原版占 0..1165，因此运行时可用
//  1166..2047 共 882 个方块。这是真实约束，不是随意选的数；超出即拒绝注册，不静默
//  截断（静默截断会让方块「注册成功但行为错乱」，比拒绝更难排查）。
//
//  state 空间：原版 state 占 0..29670。运行时方块的 state 从 kRuntimeStateBase 起，
//  每个方块分配一个 state（无属性方块），保证 mc_store_get/set 的 uint32 state 可区分。
//
//  **为什么上限是 32768（15-bit）**：1.21.11 区块包（chunk_packet.cpp 的 15-bit 直接调色板）
//  与原版区块磁盘格式的 block state 都是 15-bit 全局 id（原版 29671 个 state < 32768，正是
//  为此）。运行时 state 若 >= 32768，`/setblock` 放进区块后该区块无法编码 —— 首次进服
//  （区块尚未含模组方块）可能成功，但**重连/区块重载会 chunk encode failed 直接被断开**
//  （第 17 轮实测：state 0x9C91=40081 -> exceeds 15-bit wire limit）。因此运行时 state 必须
//  落在原版之后的剩余 15-bit 空间：29671..32767，共 3097 个（不可再扩，除非协议/磁盘改用
//  间接调色板或 registry sync 改变客户端 state 空间）。超出即明确拒绝注册（方块留在
//  Java 注册表，世界层如实返回 java-registry-only，不静默截断）。
// ============================================================================
#include "mcchajian/registry/api.h"
#include "store.h"   // 模组方块持久化：注册后落地侧车条目

#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

extern "C" {
uint32_t mc_reg_block_count(void);
const char* mc_reg_block_name(uint32_t block_index);
}

namespace {

// 与 worldplay.cpp 的 flammable/passable_extra 尺寸一致；改这里必须同步改那里。
// 8192 而不是 2048：decocraft 单个模组就注册 3527 个方块，882 个空位（2048-1166）不够。
constexpr uint32_t kBlockIndexLimit = 8192u;
// 运行时 state 起点：紧接原版生成表 state 空间（0..29670）之后；上界 = 15-bit 线缆/磁盘
// 上限 32768（见文件头说明）。运行时可用 state 数 = 32768 - 29671 = 3097。
constexpr uint32_t kRuntimeStateBase = 29671u;
constexpr uint32_t kRuntimeStateLimit = 32768u;
static_assert(kRuntimeStateLimit <= 0x8000u, "block state wire/disk ids are 15-bit");
static_assert(kRuntimeStateBase + 1u < kRuntimeStateLimit, "need runtime state space");

struct RuntimeBlock {
    std::string name;   // 完整 id，含命名空间，如 "biomeswevegone:baobab_planks"
    uint32_t block_index = 0;
    uint32_t state_id = 0;      // 默认（首个）state
    uint32_t state_count = 1;   // 含默认 state；第 34 轮支持多变体 state
    uint32_t flags = 0;
    uint32_t light_emit = 0;
    uint32_t light_filter = 0;
};

std::mutex g_mutex;
std::vector<RuntimeBlock> g_blocks;                  // 按注册顺序
std::unordered_map<std::string, uint32_t> g_by_name;  // name -> block_index
std::unordered_map<uint32_t, uint32_t> g_state_to_block;
// 下一个可用运行时 state（默认 state 与扩展变体 state 都从这里顺序分配；上界 32768）。
uint32_t g_next_state = kRuntimeStateBase;

uint32_t generated_block_count() {
    const uint32_t n = mc_reg_block_count();
    return n;
}

} // namespace

extern "C" {

// 运行时方块占用的索引上界（不含）。等于 min(kBlockIndexLimit, ...)，供调用点做守卫。
uint32_t mc_reg_runtime_block_limit(void) {
    return kBlockIndexLimit;
}

// 已注册的运行时方块数。
uint32_t mc_reg_runtime_block_count(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return static_cast<uint32_t>(g_blocks.size());
}

// 注册一个运行时方块，成功返回其 block_index（>= 生成表 count），失败返回 0。
// 失败原因通过 out_reason 返回（可为 nullptr）：重名、索引耗尽、非法参数。
uint32_t mc_reg_runtime_register_block(const char* name, uint32_t flags,
                                       uint32_t light_emit, uint32_t light_filter,
                                       const char** out_reason) {
    const auto fail = [out_reason](const char* why) -> uint32_t {
        if (out_reason != nullptr) {
            *out_reason = why;
        }
        return 0u;
    };
    if (name == nullptr || name[0] == '\0') {
        return fail("empty block name");
    }
    // 只接受带命名空间的 id：世界层按完整 id 查表，裸名会与其它模组冲突。
    if (std::strchr(name, ':') == nullptr) {
        return fail("block name must be namespaced (namespace:path)");
    }
    if (light_emit > 15u || light_filter > 15u) {
        return fail("light levels must be 0..15");
    }

    std::unique_lock<std::mutex> lock(g_mutex);
    if (g_by_name.find(name) != g_by_name.end()) {
        return fail("duplicate runtime block name");
    }
    const uint32_t index = generated_block_count() + static_cast<uint32_t>(g_blocks.size());
    if (index >= kBlockIndexLimit) {
        // 明确拒绝而不是静默截断：worldplay 的定长表装不下会让行为错乱。
        return fail("runtime block index space exhausted (limit 8192)");
    }
    // state 必须 < 32768：否则区块包无法编码（重连/区块重载会断线）。见文件头说明。
    if (g_next_state >= kRuntimeStateLimit) {
        return fail("runtime block state space exhausted (29671..32767 = 3097 states within"
                    " the 15-bit block-state wire/disk limit; block stays java-registry-only)");
    }
    RuntimeBlock block;
    block.name = name;
    block.block_index = index;
    block.state_id = g_next_state++;
    block.state_count = 1;
    block.flags = flags;
    block.light_emit = light_emit;
    block.light_filter = light_filter;
    g_blocks.push_back(block);
    g_by_name.emplace(block.name, block.block_index);
    g_state_to_block.emplace(block.state_id, block.block_index);
    if (out_reason != nullptr) {
        *out_reason = nullptr;
    }
    lock.unlock();
    // 模组方块持久化：注册完成后立刻把已加载区块中等待该方块的侧车条目落地
    // （必须在 g_mutex 之外调用：modblocks 落地会再查运行时方块表，持锁调用会自锁）。
    mc_store_on_runtime_block_registered(name);
    return block.block_index;
}

// 按完整 id 查运行时方块；未注册返回 -1。
int32_t mc_reg_runtime_find_block(const char* name) {
    if (name == nullptr) {
        return -1;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    const auto it = g_by_name.find(name);
    return it == g_by_name.end() ? -1 : static_cast<int32_t>(it->second);
}

// 运行时方块的名称；越界返回 nullptr。
const char* mc_reg_runtime_block_name(uint32_t block_index) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t gen = generated_block_count();
    if (block_index < gen) {
        return nullptr;
    }
    const uint32_t offset = block_index - gen;
    if (offset >= g_blocks.size()) {
        return nullptr;
    }
    return g_blocks[offset].name.c_str();
}

// 运行时方块 flags；越界返回 0。
uint32_t mc_reg_runtime_flags(uint32_t block_index) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t gen = generated_block_count();
    if (block_index < gen) {
        return 0u;
    }
    const uint32_t offset = block_index - gen;
    return offset < g_blocks.size() ? g_blocks[offset].flags : 0u;
}

uint32_t mc_reg_runtime_light_emit(uint32_t block_index) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t gen = generated_block_count();
    if (block_index < gen) {
        return 0u;
    }
    const uint32_t offset = block_index - gen;
    return offset < g_blocks.size() ? g_blocks[offset].light_emit : 0u;
}

uint32_t mc_reg_runtime_light_filter(uint32_t block_index) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t gen = generated_block_count();
    if (block_index < gen) {
        return 0u;
    }
    const uint32_t offset = block_index - gen;
    return offset < g_blocks.size() ? g_blocks[offset].light_filter : 0u;
}

// 运行时方块默认 state；越界返回 0。
uint32_t mc_reg_runtime_default_state(uint32_t block_index) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t gen = generated_block_count();
    if (block_index < gen) {
        return 0u;
    }
    const uint32_t offset = block_index - gen;
    return offset < g_blocks.size() ? g_blocks[offset].state_id : 0u;
}

// 为一个运行时方块追加变体 state（第 34 轮）：在 15-bit 空间内顺序分配至多 count 个 state，
// 每个 state 都映射到同一 block_index。返回打包值：低 16 位 = 首个新 state id（0 = 未分配），
// 高 16 位 = 实际分配个数。可用空间不足时按剩余空间截断（返回实际分配数，不失败）。
uint32_t mc_reg_runtime_extend_states(uint32_t block_index, uint32_t count) {
    if (count == 0u) return 0u;
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t gen = generated_block_count();
    if (block_index < gen) return 0u;
    const uint32_t offset = block_index - gen;
    if (offset >= g_blocks.size()) return 0u;
    uint32_t avail = kRuntimeStateLimit - g_next_state;
    uint32_t alloc = count < avail ? count : avail;
    if (alloc > 256u) alloc = 256u;
    if (alloc == 0u) return 0u;
    const uint32_t first = g_next_state;
    for (uint32_t i = 0; i < alloc; ++i) {
        g_state_to_block.emplace(first + i, block_index);
    }
    g_next_state += alloc;
    g_blocks[offset].state_count += alloc;
    return (alloc << 16) | (first & 0xFFFFu);
}

uint32_t mc_reg_runtime_state_count(uint32_t block_index) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const uint32_t gen = generated_block_count();
    if (block_index < gen) return 0u;
    const uint32_t offset = block_index - gen;
    return offset < g_blocks.size() ? g_blocks[offset].state_count : 0u;
}

// state -> 运行时 block_index；不是运行时 state 返回 -1。
int32_t mc_reg_runtime_block_of_state(uint32_t state_id) {
    if (state_id < kRuntimeStateBase) {
        return -1;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    const auto it = g_state_to_block.find(state_id);
    return it == g_state_to_block.end() ? -1 : static_cast<int32_t>(it->second);
}

// 清空运行时表（测试/重启用；正常进程生命周期内不需要）。
void mc_reg_runtime_reset(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_blocks.clear();
    g_by_name.clear();
    g_state_to_block.clear();
    g_next_state = kRuntimeStateBase;
}

} // extern "C"
