// ============================================================================
//  属性 -> stateId 计算 + 全覆盖自检（P3b-2）+ 反向映射 stateId -> 属性（P9a）
//  契约：docs/contracts/registry-state-v1.md、docs/contracts/registry-reverse-v1.md（均冻结）
//
//  索引公式（按 blocks.json `states` 声明顺序，先声明的为高位）：
//      idx = 0
//      for prop in states:  idx = idx * prop.num_values + v(prop)   // 缺失 -> 0
//      stateId = minStateId + idx
//
//  属性描述表由 tools/regigen/gen_registry.py 生成到
//  native/gen/block_registry.gen.cpp（mc_reg_gen_prop_*），本文件只做
//  字符串匹配、索引计算与自检，不硬编码任何方块/属性数据。
// ============================================================================
#include "mcchajian/registry/state.h"

#include "mcchajian/registry/api.h"

#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <vector>

// 生成器提供的属性描述访问器（定义在 native/gen/block_registry.gen.cpp）。
extern "C" {
uint32_t    mc_reg_gen_prop_count(uint32_t block_index);
int         mc_reg_gen_prop_at(uint32_t block_index, uint32_t i,
                               const char** name, uint32_t* num_values);
const char* mc_reg_gen_prop_value_name(uint32_t block_index,
                                       uint32_t prop_index,
                                       uint32_t value_index);
// A 类接线（task-120）：12 B 属性记录（flags/light/hardness_bits）逐项访问器，
// 与 mc_reg_attrs_table() 同一 kAttrs[]（布局冻结见 api.h）。
int         mc_reg_gen_attrs(uint32_t block_index, uint32_t* flags,
                             uint32_t* light, uint32_t* hardness_bits);
}

// ---------------------------------------------------------------------------
//  属性描述（供校验/调试）
// ---------------------------------------------------------------------------
extern "C" uint32_t mc_reg_prop_count(uint32_t block_index) {
    return mc_reg_gen_prop_count(block_index);
}

extern "C" int mc_reg_prop_at(uint32_t block_index, uint32_t i, mc_reg_prop_desc* out) {
    if (out == nullptr) {
        return -1;
    }
    const char* name = nullptr;
    uint32_t num_values = 0;
    if (mc_reg_gen_prop_at(block_index, i, &name, &num_values) != 0) {
        return -1;
    }
    out->name = name;
    out->num_values = num_values;
    return 0;
}

extern "C" const char* mc_reg_prop_value_name(uint32_t block_index,
                                              uint32_t prop_index,
                                              uint32_t value_index) {
    return mc_reg_gen_prop_value_name(block_index, prop_index, value_index);
}

// ---------------------------------------------------------------------------
//  mc_reg_state_of：按声明顺序计算 stateId
//    - keys/vals 顺序无关（内部按 blocks.json 声明顺序匹配属性名）
//    - 未知属性名 / 未知属性值 -> 该属性按 v=0 计（即“默认”，不改动其它位）
//    - 未知方块 -> 0（air）
// ---------------------------------------------------------------------------
extern "C" uint32_t mc_reg_state_of(uint32_t block_index,
                                    const char* const* keys,
                                    const char* const* vals,
                                    uint32_t n) {
    if (block_index >= mc_reg_block_count()) {
        return 0u; // 未知方块 -> air
    }

    const uint32_t prop_count = mc_reg_gen_prop_count(block_index);
    uint32_t idx = 0;

    for (uint32_t pi = 0; pi < prop_count; ++pi) {
        const char* pname = nullptr;
        uint32_t num_values = 0;
        if (mc_reg_gen_prop_at(block_index, pi, &pname, &num_values) != 0 ||
            num_values == 0u) {
            continue; // 不应发生；保守跳过，保持确定性
        }

        uint32_t v = 0; // 默认（缺失/未知值）
        if (keys != nullptr && vals != nullptr) {
            for (uint32_t k = 0; k < n; ++k) {
                if (keys[k] == nullptr) {
                    continue;
                }
                if (std::strcmp(keys[k], pname) != 0) {
                    continue;
                }
                if (vals[k] != nullptr) {
                    for (uint32_t vi = 0; vi < num_values; ++vi) {
                        const char* vn =
                            mc_reg_gen_prop_value_name(block_index, pi, vi);
                        if (vn != nullptr && std::strcmp(vn, vals[k]) == 0) {
                            v = vi;
                            break;
                        }
                    }
                }
                break; // 同名属性取首个匹配项
            }
        }
        idx = idx * num_values + v;
    }

    const uint32_t min_s = mc_reg_block_min_state(block_index);
    const uint32_t max_s = mc_reg_block_max_state(block_index);
    const uint32_t span = max_s - min_s + 1u;
    if (idx >= span) {
        // 契约：idx 必须 < 区间长度，否则视为非法；回退默认状态。
        return mc_reg_block_default_state(block_index);
    }
    return min_s + idx;
}

// ---------------------------------------------------------------------------
//  P9a 反向映射：stateId -> (blockIndex, props[])
//  契约：docs/contracts/registry-reverse-v1.md（冻结）
//
//  正向（见上）：idx = 0; for p in props: idx = idx * n(p) + v(p)
//  反向即混合进制**逆序**取余：rest = stateId - minStateId
//      for p = prop_count-1 down to 0:  v(p) = rest % n(p);  rest /= n(p)
//  prop 顺序必须与 mc_reg_state_of 的遍历顺序（生成器 kGenBlockProps 的
//  prop_base + i）完全一致，否则往返必然错位。
// ---------------------------------------------------------------------------
namespace {

// 生成表实测每方块属性数上限 7（1984 条属性 / 1166 方块）；此处的容量只做
// 越界守卫，超出即返回 0 而不做静默截断（避免产生错误的反解结果）。
constexpr uint32_t kReverseMaxProps = 16u;

// 生成表里 air 的块索引（kAirBlockIndex=19）。经公开 API 取，不硬编码：
// mc_reg_block_of_state 对越界 state 正是回落到该值。
uint32_t air_block_index() {
    return mc_reg_block_of_state(mc_reg_state_count());
}

} // namespace

// 由 stateId 反解方块索引；越界返回 air 的块索引（19）。
// 说明（裁决记录）：名字表 kNames[] 按字母序排列，索引 0 是 "acacia_button"，
// air 在索引 19 —— 因此“越界返回字面 0”并不等于 air。这里与 P3b 的
// mc_reg_block_of_state 保持同一裁决：越界一律回落到 air 的块索引。
extern "C" uint32_t mc_reg_block_of_state_exact(uint32_t state_id) {
    if (state_id >= mc_reg_state_count()) {
        return air_block_index(); // 越界（如 99999）-> air
    }
    // 区间反解：生成器已展开的 state_to_block[]（每个 state 一项）即精确反解表，
    // O(1) 无搜索；再用分块区间 [minStateId,maxStateId] 做自洽性守卫。
    const uint32_t b = mc_reg_block_of_state(state_id);
    if (b >= mc_reg_block_count()) {
        return air_block_index(); // 生成表异常（不应发生）
    }
    if (state_id < mc_reg_block_min_state(b) || state_id > mc_reg_block_max_state(b)) {
        return air_block_index(); // 表与区间不自洽（不应发生）：不做猜测
    }
    return b;
}

// 反解属性名/值：写入前 max 个 (keys_out[i], vals_out[i])，返回**真实**属性数
// （可能 > max）。字符串指针来自生成器字符串池（kPropNames / kPropValueNames），
// 只读、不释放。越界 stateId（-> air）或无属性方块返回 0。
extern "C" uint32_t mc_reg_state_props(uint32_t state_id,
                                       const char** keys_out,
                                       const char** vals_out,
                                       uint32_t max) {
    const uint32_t b = mc_reg_block_of_state_exact(state_id);
    if (b >= mc_reg_block_count()) {
        return 0u; // 生成表异常（不应发生）
    }
    const uint32_t pc = mc_reg_gen_prop_count(b);
    if (pc == 0u) {
        return 0u; // 无属性方块：唯一 state 即 minStateId
    }
    if (pc > kReverseMaxProps) {
        return 0u; // 生成表异常（不应发生）：保守拒答而非错解
    }

    // 混合进制逆序取余：最后一个属性是最低位。
    uint32_t digits[kReverseMaxProps] = {0u};
    uint32_t rest = state_id - mc_reg_block_min_state(b);
    for (uint32_t i = pc; i-- > 0;) {
        const char* pname = nullptr;
        uint32_t num_values = 0;
        if (mc_reg_gen_prop_at(b, i, &pname, &num_values) != 0 || num_values == 0u) {
            return 0u; // 与正向的“nv==0 跳过”不一致，无法精确反解
        }
        digits[i] = rest % num_values;
        rest /= num_values;
    }
    if (rest != 0u) {
        return 0u; // stateId 超出该方块的混合进制区间（不应发生）
    }

    const uint32_t w = (max < pc) ? max : pc;
    if (keys_out != nullptr && vals_out != nullptr && w != 0u) {
        for (uint32_t i = 0; i < w; ++i) {
            const char* pname = nullptr;
            uint32_t num_values = 0;
            if (mc_reg_gen_prop_at(b, i, &pname, &num_values) != 0) {
                keys_out[i] = nullptr;
                vals_out[i] = nullptr;
                continue;
            }
            keys_out[i] = pname;
            vals_out[i] = mc_reg_gen_prop_value_name(b, i, digits[i]);
        }
    }
    return pc;
}

// ---------------------------------------------------------------------------
//  全覆盖自检：笛卡尔积覆盖 [min,max]、无重复、总数 29671、默认组合命中 default
// ---------------------------------------------------------------------------
namespace {

struct SelftestCounters {
    unsigned long long covered = 0;
    unsigned long long duplicates = 0;
    unsigned long long holes = 0;
    unsigned long long range_errors = 0;   // stateId 落在 [min,max] 之外
    unsigned long long product_errors = 0; // 笛卡尔积数量 != 区间长度
    unsigned long long total_errors = 0;   // 属性表结构异常
    uint32_t blocks_ok = 0;
    uint32_t default_ok = 0;
    uint32_t spot_ok = 0;
};

// 对单方块做笛卡尔积枚举；完成后校验区间/默认状态。
void enumerate_block(uint32_t b,
                     const uint32_t min_s,
                     const uint32_t max_s,
                     const uint32_t span,
                     std::vector<unsigned char>& seen,
                     const uint32_t state_count,
                     SelftestCounters& c) {
    const uint32_t pc = mc_reg_gen_prop_count(b);
    std::vector<const char*> keys(pc);
    std::vector<const char*> vals(pc);
    std::vector<uint32_t> nvs(pc, 1u);
    std::vector<uint32_t> digits(pc, 0u);

    for (uint32_t i = 0; i < pc; ++i) {
        const char* nm = nullptr;
        uint32_t nv = 0;
        if (mc_reg_gen_prop_at(b, i, &nm, &nv) != 0 || nv == 0u) {
            c.total_errors++;
            keys[i] = "";
            nvs[i] = 1u;
        } else {
            keys[i] = nm;
            nvs[i] = nv;
        }
    }

    unsigned long long block_covered = 0;
    for (;;) {
        for (uint32_t i = 0; i < pc; ++i) {
            vals[i] = mc_reg_gen_prop_value_name(b, i, digits[i]);
        }
        const uint32_t s = mc_reg_state_of(b, keys.data(), vals.data(), pc);
        if (s < min_s || s > max_s || s >= state_count) {
            c.range_errors++;
        } else if (seen[s] != 0u) {
            c.duplicates++;
        } else {
            seen[s] = 1u;
        }
        block_covered++;
        c.covered++;

        int k = static_cast<int>(pc) - 1;
        while (k >= 0) {
            const size_t ki = static_cast<size_t>(k);
            if (++digits[ki] < nvs[ki]) {
                break;
            }
            digits[ki] = 0u;
            --k;
        }
        if (k < 0) {
            break;
        }
    }

    if (block_covered == static_cast<unsigned long long>(span)) {
        c.blocks_ok++;
    } else {
        c.product_errors++;
    }

    // 默认组合：defaultState 在混合进制下解码，再经属性名/值名重算，须等于 defaultState。
    const uint32_t def_rel = mc_reg_block_default_state(b) - min_s;
    uint32_t rest = def_rel;
    bool def_valid = true;
    std::vector<uint32_t> def_digits(pc, 0u);
    for (int i = static_cast<int>(pc) - 1; i >= 0; --i) {
        const size_t ii = static_cast<size_t>(i);
        const uint32_t nv = nvs[ii];
        def_digits[ii] = rest % nv;
        rest /= nv;
    }
    if (rest != 0u) {
        def_valid = false;
    }
    std::vector<const char*> dvals(pc);
    for (uint32_t i = 0; i < pc; ++i) {
        dvals[i] = mc_reg_gen_prop_value_name(b, i, def_digits[i]);
    }
    const uint32_t def_state = mc_reg_state_of(b, keys.data(), dvals.data(), pc);
    if (def_valid && def_state == mc_reg_block_default_state(b)) {
        c.default_ok++;
    }
}

} // namespace

extern "C" int mc_reg_state_selftest(char* msg, unsigned long long n) {
    const uint32_t block_count = mc_reg_block_count();
    const uint32_t state_count = mc_reg_state_count();
    std::vector<unsigned char> seen(state_count != 0u ? state_count : 1u, 0u);

    SelftestCounters c;
    for (uint32_t b = 0; b < block_count; ++b) {
        const uint32_t min_s = mc_reg_block_min_state(b);
        const uint32_t max_s = mc_reg_block_max_state(b);
        const uint32_t span = max_s - min_s + 1u;
        enumerate_block(b, min_s, max_s, span, seen, state_count, c);
    }

    for (uint32_t s = 0; s < state_count; ++s) {
        if (seen[s] == 0u) {
            c.holes++;
        }
    }

    // 专项抽查（契约 §4）：未知方块 -> 0；未知属性名/值 -> 按默认(v=0)。
    const uint32_t air = 0u;
    bool spot_a = mc_reg_state_of(block_count + 12345u, nullptr, nullptr, 0u) == air;
    // 未知属性名：任意有属性方块，用 __unknown__ 应等于“全默认(v=0)”组合。
    uint32_t probe_block = block_count;
    for (uint32_t b = 0; b < block_count; ++b) {
        if (mc_reg_gen_prop_count(b) != 0u) {
            probe_block = b;
            break;
        }
    }
    bool spot_b = true;
    if (probe_block < block_count) {
        const char* uk[1] = {"__unknown_attr__"};
        const char* uv[1] = {"__unknown_value__"};
        const uint32_t got = mc_reg_state_of(probe_block, uk, uv, 1u);
        const uint32_t base = mc_reg_state_of(probe_block, nullptr, nullptr, 0u);
        spot_b = (got == base);
        // 已知属性但未知值 -> 也应按 v=0（等于全默认）。
        const char* pn = nullptr;
        uint32_t pn_nv = 0;
        if (mc_reg_gen_prop_at(probe_block, 0u, &pn, &pn_nv) == 0 && pn != nullptr) {
            const char* bk[1] = {pn};
            const char* bv[1] = {"__no_such_value__"};
            const uint32_t got2 = mc_reg_state_of(probe_block, bk, bv, 1u);
            spot_b = spot_b && (got2 == base);
        }
    }
    if (spot_a) {
        c.spot_ok++;
    }
    if (spot_b) {
        c.spot_ok++;
    }
    // grass_block[snowy=false] 必须命中 defaultState（契约 §4 #2 的可满足部分）。
    const int grass = mc_reg_find_block("grass_block");
    bool spot_c = false;
    if (grass >= 0) {
        const char* gk[1] = {"snowy"};
        const char* gv[1] = {"false"};
        spot_c = mc_reg_state_of(static_cast<uint32_t>(grass), gk, gv, 1u) ==
                 mc_reg_block_default_state(static_cast<uint32_t>(grass));
    }
    if (spot_c) {
        c.spot_ok++;
    }

    const bool ok = (c.covered == static_cast<unsigned long long>(state_count)) &&
                    (c.holes == 0u) && (c.duplicates == 0u) &&
                    (c.range_errors == 0u) && (c.product_errors == 0u) &&
                    (c.total_errors == 0u) &&
                    (c.blocks_ok == block_count) && (c.default_ok == block_count) &&
                    (c.spot_ok == 3u);

    if (msg != nullptr && n != 0u) {
        std::snprintf(msg, static_cast<size_t>(n),
                      "blocks=%u/%u states=%u/%u covered=%llu holes=%llu dup=%llu "
                      "range_ok=%u/%u default_ok=%u/%u spot=%u/3 errors=%llu",
                      static_cast<unsigned>(c.blocks_ok),
                      static_cast<unsigned>(block_count),
                      static_cast<unsigned>(c.covered),
                      static_cast<unsigned>(state_count),
                      static_cast<unsigned long long>(c.covered),
                      static_cast<unsigned long long>(c.holes),
                      static_cast<unsigned long long>(c.duplicates),
                      static_cast<unsigned>(c.blocks_ok),
                      static_cast<unsigned>(block_count),
                      static_cast<unsigned long long>(c.default_ok) > 0xFFFFFFFFull
                          ? 0xFFFFFFFFu
                          : static_cast<unsigned>(c.default_ok),
                      static_cast<unsigned>(block_count),
                      static_cast<unsigned>(c.spot_ok),
                      static_cast<unsigned long long>(
                          c.range_errors + c.product_errors + c.total_errors));
    }
    return ok ? 0 : 1;
}

// ---------------------------------------------------------------- 第4轮：state 表镜像
namespace {
std::uint16_t g_state_table[32768];   // 上限：state 数 < 32768（当前 29671）
bool          g_state_table_ready = false;
} // namespace

// ---------------------------------------------------------------------------
//  A 类接线（task-120）：方块属性表（flags/light/hardness）env 发布 + 硬度访问器
//
//  Java 侧（com.mcchajian.rt.RegAttrs）需要 0 JNI 直读 kAttrs[] 来回答
//  Material.isSolid/isOccluding/isCollidable/getHardness 与 Block.getDestroySpeed。
//  真源是 native/gen/block_registry.gen.cpp 的 kAttrs[1166]（12 B/项，布局冻结见
//  api.h）。宿主 main.cpp 在 jvm.create **之前**必经 mc_reg_state_table()（与
//  MCCHAJIAN_REG_TABLE 完全同一处、同一时序保证），故这里顺手把同一张属性表
//  的进程内地址发布为 MCCHAJIAN_REG_ATTRS（十进制，风格与 MCCHAJIAN_REG_TABLE
//  一致）。幂等：成功后只发布一次；重复调用返回同一地址。
// ---------------------------------------------------------------------------
namespace {

bool publish_attrs_env() {
    static bool done = false;
    if (done) {
        return true;
    }
    const mc_reg_attrs* attrs = mc_reg_attrs_table();
    if (attrs == nullptr) {
        return false; // 表不可用：不发布（不写 0，避免调用方误当有效地址）
    }
    char buf[32];
    std::snprintf(buf, sizeof(buf), "%llu",
                  static_cast<unsigned long long>(
                      reinterpret_cast<std::uintptr_t>(attrs)));
#if defined(_WIN32)
    if (_putenv_s("MCCHAJIAN_REG_ATTRS", buf) != 0) {
        return false;
    }
#else
    if (setenv("MCCHAJIAN_REG_ATTRS", buf, 1) != 0) {
        return false;
    }
#endif
    done = true;
    return true;
}

} // namespace

extern "C" const uint16_t* mc_reg_state_table(void) {
    // 与 state 表同一处、同一时序发布属性表地址（见上）。
    (void)publish_attrs_env();
    if (!g_state_table_ready) {
        const uint32_t n = mc_reg_state_count();
        for (uint32_t st = 0; st < n; ++st) {
            g_state_table[st] = static_cast<std::uint16_t>(mc_reg_block_of_state(st));
        }
        g_state_table_ready = true;
    }
    return g_state_table;
}

extern "C" uint32_t mc_reg_state_table_len(void) {
    return mc_reg_state_count();
}

// ---------------------------------------------------------------- 第4轮 A-5：default state 表
namespace {
std::uint16_t g_default_state_table[4096];
bool          g_default_state_ready = false;
}

extern "C" const uint16_t* mc_reg_default_state_table(void) {
    if (!g_default_state_ready) {
        const uint32_t n = mc_reg_block_count();
        for (uint32_t b = 0; b < n; ++b) {
            g_default_state_table[b] = static_cast<std::uint16_t>(mc_reg_block_default_state(b));
        }
        g_default_state_ready = true;
    }
    return g_default_state_table;
}

extern "C" uint32_t mc_reg_default_state_table_len(void) {
    return mc_reg_block_count();
}

// ---------------------------------------------------------------------------
//  A 类接线（task-120）：mc_reg_hardness —— 方块破坏硬度（IEEE-754 float32）
//
//  数据源：生成表 kAttrs[block].hardness_bits（gen_registry.py 用
//  struct.pack("<f", hardness) 写入，如 stone=0x3FC00000 → 1.5f、air=0x00000000
//  → 0.0f）。这里用 memcpy 原样还原 float，**不做任何位运算换算**（位运算重解释
//  在 float/int 混用下不可移植，且会破坏 NaN/规格化语义）。
//
//  语义：越界 block_index 恒 0.0f（= air 语义）；hardness_bits==0 在生成表里就是
//  合法的 0.0f（blocks.json 中 air 等 hardness=0，属"瞬时破坏/无硬度"，不是
//  "缺失数据"——缺失不存在：1166 块全覆盖且生成器对每块都写 bits）。
// ---------------------------------------------------------------------------
extern "C" float mc_reg_hardness(uint32_t block_index) {
    uint32_t flags = 0;
    uint32_t light = 0;
    uint32_t bits = 0;
    if (mc_reg_gen_attrs(block_index, &flags, &light, &bits) != 0) {
        return 0.0f; // 越界 -> air 语义
    }
    (void)flags;
    (void)light;
    float hardness = 0.0f;
    static_assert(sizeof(hardness) == sizeof(bits), "float32 bit width mismatch");
    std::memcpy(&hardness, &bits, sizeof(hardness));
    return hardness;
}


// ---------------------------------------------------------------------------
//  mc_reg_state_string：stateId -> 规范字符串（mc_reg_state_of 的严格逆）
//    编码：idx = ((v0 * n1 + v1) * n2 + v2) ... ；state = min_state + idx
//    故从最高位属性起用除法逐位反解。
//    返回：所需字节数（不含 NUL）。cap 不足时按需截断写入并返回所需大小，
//          调用方用 `ret >= cap` 判断是否被截断。参数非法返回 -1。
// ---------------------------------------------------------------------------
namespace {

constexpr uint32_t kMaxStateProps = 64; // 声明上限；超出则按 mc_reg_state_of 语义不参与编码

// 把 "minecraft:" + name + [k=v,...] 拼进 out（cap 语义同 snprintf）。
int format_state_string(uint32_t state, char* out, size_t cap) {
    const uint32_t block = mc_reg_block_of_state(state);
    char namebuf[64];
    const char* name = "air";
    if (block < mc_reg_block_count()) {
        const char* n = mc_reg_block_name(block);
        if (n != nullptr) {
            std::snprintf(namebuf, sizeof(namebuf), "%s", n);
            name = namebuf;
        }
    }

    uint32_t prop_count = (block < mc_reg_block_count()) ? mc_reg_gen_prop_count(block) : 0;
    if (prop_count > kMaxStateProps) {
        prop_count = kMaxStateProps;
    }

    uint32_t num_values[kMaxStateProps];
    const char* prop_names[kMaxStateProps];
    uint32_t total = 1;
    for (uint32_t pi = 0; pi < prop_count; ++pi) {
        const char* pname = nullptr;
        uint32_t nv = 0;
        if (mc_reg_gen_prop_at(block, pi, &pname, &nv) != 0 || nv == 0 || pname == nullptr) {
            num_values[pi] = 1; // 不参与编码（与 state_of 的 continue 对齐）
            prop_names[pi] = nullptr;
        } else {
            num_values[pi] = nv;
            prop_names[pi] = pname;
            total *= nv;
        }
    }

    uint32_t idx = 0;
    if (block < mc_reg_block_count()) {
        const uint32_t min_s = mc_reg_block_min_state(block);
        idx = (state >= min_s) ? (state - min_s) : 0u;
        if (total != 0 && idx >= total) {
            idx = 0;
        }
    }

    uint32_t values[kMaxStateProps] = {0};
    for (uint32_t k = prop_count; k-- > 0;) {
        const uint32_t nv = num_values[k];
        values[k] = (nv != 0) ? (idx % nv) : 0u;
        if (nv != 0) {
            idx /= nv;
        }
    }

    // ---- pass 1：算所需长度 ----
    std::size_t need = 10 + std::strlen(name); // "minecraft:" + name
    bool any = false;
    for (uint32_t pi = 0; pi < prop_count; ++pi) {
        if (prop_names[pi] == nullptr) {
            continue;
        }
        const char* vn = mc_reg_gen_prop_value_name(block, pi, values[pi]);
        need += (any ? 1 : 1) + std::strlen(prop_names[pi]) + 1 +
                std::strlen(vn != nullptr ? vn : "0");
        any = true;
    }
    if (any) {
        need += 1; // ']'
    }

    // ---- pass 2：写入（超 cap 自动截断，仍保证 NUL 结尾）----
    if (out == nullptr || cap == 0) {
        return static_cast<int>(need);
    }
    std::size_t used = 0;
    auto put = [&](const char* str, std::size_t len) {
        for (std::size_t k = 0; k < len && used + 1 < cap; ++k) {
            out[used++] = str[k];
        }
    };
    put("minecraft:", 10);
    put(name, std::strlen(name));
    bool first = true;
    for (uint32_t pi = 0; pi < prop_count; ++pi) {
        if (prop_names[pi] == nullptr) {
            continue;
        }
        put(first ? "[" : ",", 1);
        first = false;
        put(prop_names[pi], std::strlen(prop_names[pi]));
        put("=", 1);
        const char* vn = mc_reg_gen_prop_value_name(block, pi, values[pi]);
        put(vn != nullptr ? vn : "0", std::strlen(vn != nullptr ? vn : "0"));
    }
    if (!first) {
        put("]", 1);
    }
    out[used] = '\0';
    return static_cast<int>(need);
}

} // namespace

extern "C" int mc_reg_state_string(uint32_t state, char* out, size_t cap) {
    return format_state_string(state, out, cap);
}
