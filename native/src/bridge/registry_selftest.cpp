// ============================================================================
//  registry_selftest.cpp —— 方块注册表自检
//  契约：docs/contracts/registry-v1.md §5（冻结接口见 mcchajian/registry/selftest.h）
//
//  遍历全部 state、校验区间连续性、min<=default<=max、名字查找与越界回退。
//  成功返回 0，摘要（可含换行）写入 msg；失败返回 1 并在摘要中给出错误计数。
// ============================================================================
#include "mcchajian/registry/selftest.h"

#include "mcchajian/registry/api.h"

#include <cstdint>
#include <cstdio>
#include <cstring>

namespace {

constexpr uint32_t kExpectBlockCount = 1166u;
constexpr uint32_t kExpectStateCount = 29671u;

} // namespace

extern "C" int mc_reg_selftest(char* msg, std::size_t n) {
    if (msg != nullptr && n > 0) {
        msg[0] = '\0';
    }

    const uint32_t block_count = mc_reg_block_count();
    const uint32_t state_count = mc_reg_state_count();

    uint32_t errors = 0;
    uint32_t blocks_checked = 0;
    uint32_t states_checked = 0;
    uint64_t range_total = 0;

    // ---- 0) 冻结规模常量 ------------------------------------------------
    if (block_count != kExpectBlockCount) {
        ++errors;
    }
    if (state_count != kExpectStateCount) {
        ++errors;
    }

    // ---- 1) 逐方块：区间合法、min<=default<=max、default 反查一致 --------
    for (uint32_t bi = 0; bi < block_count; ++bi) {
        const uint32_t mn = mc_reg_block_min_state(bi);
        const uint32_t mx = mc_reg_block_max_state(bi);
        const uint32_t df = mc_reg_block_default_state(bi);

        if (mn > mx) {
            ++errors;
            continue;
        }
        range_total += static_cast<uint64_t>(mx - mn) + 1u;

        if (!(mn <= df && df <= mx)) {
            ++errors;
            continue;
        }
        if (mc_reg_block_of_state(df) != bi) {
            ++errors;
        }

        const char* name = mc_reg_block_name(bi);
        if (name == nullptr || name[0] == '\0') {
            ++errors;
        } else if (bi > 0) {
            const char* prev = mc_reg_block_name(bi - 1);
            if (prev == nullptr || std::strcmp(prev, name) >= 0) {
                ++errors; // names[] 未严格按名字升序 -> 二分查找失效
            }
        }
        ++blocks_checked;
    }

    // 区间总长必须等于 state 总数（配合下面逐 state 命中即可证明无缝平铺）。
    if (range_total != static_cast<uint64_t>(state_count)) {
        ++errors;
    }

    // ---- 2) 全量 state 遍历：落在对应方块区间内 --------------------------
    for (uint32_t s = 0; s < state_count; ++s) {
        const uint32_t bi = mc_reg_block_of_state(s);
        if (bi >= block_count) {
            ++errors;
            continue;
        }
        if (s < mc_reg_block_min_state(bi) || s > mc_reg_block_max_state(bi)) {
            ++errors;
        }
        ++states_checked;
    }

    // ---- 3) 名字查找：现存 / 不存在 / air --------------------------------
    const int32_t stone = mc_reg_find_block("stone");
    if (stone < 0) {
        ++errors;
    } else {
        const char* name = mc_reg_block_name(static_cast<uint32_t>(stone));
        if (name == nullptr || std::strcmp(name, "stone") != 0) {
            ++errors;
        }
        if (mc_reg_block_of_state(mc_reg_block_min_state(static_cast<uint32_t>(stone)))
            != static_cast<uint32_t>(stone)) {
            ++errors;
        }
    }
    if (mc_reg_find_block("no_such_block") != -1) {
        ++errors;
    }

    const int32_t air = mc_reg_find_block("air");
    if (air < 0) {
        ++errors;
    }

    // ---- 4) 越界 state 回退到 air ----------------------------------------
    const uint32_t oob_block = mc_reg_block_of_state(state_count + 1000u);
    const char* oob_name = mc_reg_block_name(oob_block);
    if (oob_name == nullptr || std::strcmp(oob_name, "air") != 0) {
        ++errors;
    }

    // ---- 摘要 ------------------------------------------------------------
    char summary[512];
    std::snprintf(summary, sizeof(summary),
                  "blocks=%u/%u states=%u/%u blocks_checked=%u states_checked=%u "
                  "range_total=%llu stone=%d air=%d errors=%u\n",
                  static_cast<unsigned>(block_count), static_cast<unsigned>(kExpectBlockCount),
                  static_cast<unsigned>(state_count), static_cast<unsigned>(kExpectStateCount),
                  static_cast<unsigned>(blocks_checked), static_cast<unsigned>(states_checked),
                  static_cast<unsigned long long>(range_total),
                  static_cast<int>(stone), static_cast<int>(air),
                  static_cast<unsigned>(errors));

    if (msg != nullptr && n > 0) {
        std::snprintf(msg, n, "%s", summary);
    }

    return errors == 0u ? 0 : 1;
}
