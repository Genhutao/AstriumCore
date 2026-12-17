// ============================================================================
//  forceload：按坐标强制加载区块并记住它们（/forceload add|remove|query）
//
//  为什么需要单独一层：store 本身没有「卸载」机制（已加载区块驻留到 4096 上限），所以
//  forceload 的「保持加载」语义天然满足，真正缺的是
//    - 按坐标把区块装进来的入口（mc_store_load_chunk 存在但没暴露到 Java），
//    - 一份「哪些区块被 forceload」的记录，供 query 与重启后恢复。
//
//  本模块只做这两件事，不改 store 的装载策略。
//
//  诚实边界：记录是**本进程内**的。重启后的恢复需要把列表写进 level.dat，那是独立的一步，
//  没做之前不要声称重启后仍生效。
// ============================================================================
#include "mcchajian/registry/api.h"

#include <algorithm>
#include <cstdint>
#include <cstdio>
#include <mutex>
#include <string>
#include <unordered_set>
#include <vector>

// store 侧按需装载（native/src/bridge/store.h）；这里只声明用到的两个。
extern "C" {
struct mc_chunk_store;
int mc_store_load_chunk(struct mc_chunk_store* s, int cx, int cz, char* error,
                        std::size_t error_n);
int mc_store_has_chunk(const struct mc_chunk_store* s, int cx, int cz);
}

namespace {

std::mutex g_mutex;
// 已 forceload 的区块坐标；key = (cx, cz) 打包成 64 位，避免额外结构体。
std::unordered_set<std::int64_t> g_forced;

constexpr std::int64_t pack(int cx, int cz) noexcept {
    return (static_cast<std::int64_t>(cx) << 32) ^ (static_cast<std::int64_t>(cz) & 0xFFFFFFFFLL);
}

constexpr int unpack_x(std::int64_t k) noexcept { return static_cast<int>(k >> 32); }
constexpr int unpack_z(std::int64_t k) noexcept { return static_cast<int>(k); }

} // namespace

extern "C" {

// 强制加载一个区块并登记。返回 1 = 成功（已加载），0 = 失败。
// 失败原因写 out_error（可为 nullptr）：无 store、坐标非法、装载失败。
int mc_forceload_add(struct mc_chunk_store* store, int cx, int cz, char* out_error,
                     std::size_t out_error_n) {
    const auto fail = [out_error, out_error_n](const char* why) {
        if (out_error != nullptr && out_error_n != 0) {
            std::snprintf(out_error, out_error_n, "%s", why);
        }
        return 0;
    };
    if (store == nullptr) {
        return fail("no store attached");
    }
    if (mc_store_has_chunk(store, cx, cz) == 0) {
        char err[192] = {0};
        (void)mc_store_load_chunk(store, cx, cz, err, sizeof(err));
        if (mc_store_has_chunk(store, cx, cz) == 0) {
            // 装载失败要如实报错：flat 存档缺区块且 worldgen 关闭时这是正常结果，
            // 不能假装成功（否则 query 会列出一个不存在的区块）。
            return fail(err[0] != '\0' ? err : "chunk could not be loaded");
        }
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    g_forced.insert(pack(cx, cz));
    return 1;
}

// 取消一个区块的 forceload 登记。返回 1 = 原本已登记并移除，0 = 原本未登记。
// 注意：**不会**卸载区块本身 —— store 没有卸载机制，这里也不假装有。
int mc_forceload_remove(int cx, int cz) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_forced.erase(pack(cx, cz)) == 0 ? 0 : 1;
}

// 已 forceload 的区块数。
std::uint32_t mc_forceload_count(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return static_cast<std::uint32_t>(g_forced.size());
}

// 取第 index 个已 forceload 区块的坐标；越界返回 0。
// 顺序按打包 key 排序（cx 主序），保证 query 输出稳定可复现。
int mc_forceload_at(std::uint32_t index, int* out_cx, int* out_cz) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (index >= g_forced.size()) {
        return 0;
    }
    std::vector<std::int64_t> keys(g_forced.begin(), g_forced.end());
    std::sort(keys.begin(), keys.end());
    const std::int64_t k = keys[index];
    if (out_cx != nullptr) {
        *out_cx = unpack_x(k);
    }
    if (out_cz != nullptr) {
        *out_cz = unpack_z(k);
    }
    return 1;
}

// 清空（测试/重启用）。
void mc_forceload_reset(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_forced.clear();
}

} // extern "C"
