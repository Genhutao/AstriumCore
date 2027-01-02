// ============================================================================
//  level.dat 解析实现（规格见 leveldat.h）
//
//  流程：读文件 -> 校验 gzip member（头尾 + CRC32/ISIZE）-> 跳过 gzip 头
//        -> miniz raw-deflate 解压 -> mc_nbt_parse()（复用 bridge/nbt.* 通用
//        NBT 树）-> 取 Data 复合 -> 逐字段读取（经典名优先，新式名回退）。
//  失败一律返回负错误码并在 error 里写明具体原因，绝不静默成功。
// ============================================================================
#include "leveldat.h"

#include <algorithm>
#include <cerrno>
#include <filesystem>
#include <memory>
#include <string_view>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include "mcchajian/registry/api.h"
#include "worldsave.h"
#include "classic_754.h"
#include "miniz.h"
#include "nbt.h"  // bridge/nbt.h（通用 NBT 树；编译期由 CMake 的 src/bridge include 目录解析）

namespace {

constexpr std::size_t kMaxFileBytes = 64U * 1024U * 1024U;  // level.dat 正常 < 1 MiB

// 清空 out 并写错误信息；返回 code。
int fail(mc_leveldat* out, int code, const char* msg) {
    if (out != nullptr) {
        std::memset(out, 0, sizeof(*out));
        out->valid = 0;
        std::snprintf(out->error, sizeof(out->error), "%s", msg);
    }
    return code;
}

// 带上下文的错误信息（避免调用方只有一个"失败"）。
int failf(mc_leveldat* out, int code, const char* fmt, ...) {
    if (out == nullptr) {
        return code;
    }
    std::memset(out, 0, sizeof(*out));
    out->valid = 0;
    va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(out->error, sizeof(out->error), fmt, ap);
    va_end(ap);
    return code;
}

// ------------------------------------------------------------------ 文件读取
bool read_file(const char* path, std::vector<std::uint8_t>& out, std::string& err) {
    std::FILE* f = std::fopen(path, "rb");
    if (f == nullptr) {
        err = std::string("打开文件失败: ") + std::strerror(errno);
        return false;
    }
    bool ok = false;
    do {
        if (std::fseek(f, 0, SEEK_END) != 0) {
            err = "fseek(END) 失败";
            break;
        }
        const long sz = std::ftell(f);
        if (sz < 0) {
            err = "ftell 失败";
            break;
        }
        if (static_cast<unsigned long>(sz) > kMaxFileBytes) {
            err = "文件过大（>64 MiB），不像是 level.dat";
            break;
        }
        if (std::fseek(f, 0, SEEK_SET) != 0) {
            err = "fseek(SET) 失败";
            break;
        }
        out.resize(static_cast<std::size_t>(sz));
        const std::size_t got = out.empty() ? 0U : std::fread(out.data(), 1, out.size(), f);
        if (got != out.size()) {
            err = "读取不足（文件被截断？）";
            break;
        }
        ok = true;
    } while (false);
    std::fclose(f);
    return ok;
}

// ------------------------------------------------------------------ 字段读取
// 以下 helper 是 level.dat 字段的**唯一读取层**：NBT 树解析/取值全部走
// bridge/nbt.{h,cpp}（唯一权威实现），本模块只做字段名兼容与默认值语义。

// 读取整数标签（Byte/Short/Int/Long 统一按 int64 取）；缺失/类型不符 → false。
bool num_i64(mc_nbt_tag* data, const char* name, std::int64_t* out) {
    if (data == nullptr || name == nullptr || out == nullptr) {
        return false;
    }
    mc_nbt_tag* t = mc_nbt_find(data, name);
    if (t == nullptr) {
        return false;
    }
    const int type = mc_nbt_type(t);
    if (type != MC_NBT_BYTE && type != MC_NBT_SHORT && type != MC_NBT_INT &&
        type != MC_NBT_LONG) {
        return false;
    }
    *out = mc_nbt_get_int(t, 0);
    return true;
}

// 读取 Float/Double 标签；缺失/类型不符 → false。
bool num_double(mc_nbt_tag* data, const char* name, double* out) {
    if (data == nullptr || name == nullptr || out == nullptr) {
        return false;
    }
    mc_nbt_tag* t = mc_nbt_find(data, name);
    if (t == nullptr) {
        return false;
    }
    const int type = mc_nbt_type(t);
    if (type != MC_NBT_FLOAT && type != MC_NBT_DOUBLE) {
        return false;
    }
    *out = mc_nbt_get_double(t, 0.0);
    return true;
}

// 读取布尔字段（任意整数类型，非 0 即 true）；缺失 → false。
bool bool_field(mc_nbt_tag* data, const char* name, int32_t* out) {
    std::int64_t v = 0;
    if (!num_i64(data, name, &v)) {
        return false;
    }
    *out = v != 0 ? 1 : 0;
    return true;
}

// 字符串字段：拷贝到定长缓冲（超长按 NUL 截断并置 truncated=true）。
bool str_field(mc_nbt_tag* data, const char* name, char* out, std::size_t cap,
               bool* truncated) {
    if (truncated != nullptr) {
        *truncated = false;
    }
    if (out == nullptr || cap == 0) {
        return false;
    }
    const char* s = mc_nbt_get_string(mc_nbt_find(data, name));
    if (s == nullptr) {
        return false;
    }
    std::size_t n = std::strlen(s);
    if (n >= cap) {
        n = cap - 1;
        if (truncated != nullptr) {
            *truncated = true;
        }
    }
    std::memcpy(out, s, n);
    out[n] = '\0';
    return true;
}

// 出生点：经典 SpawnX/Y/Z 齐全优先，其次新式 spawn.pos(IntArray[3])。
bool read_spawn(mc_nbt_tag* data, int32_t* x, int32_t* y, int32_t* z) {
    std::int64_t sx = 0;
    std::int64_t sy = 0;
    std::int64_t sz = 0;
    if (num_i64(data, "SpawnX", &sx) && num_i64(data, "SpawnY", &sy) &&
        num_i64(data, "SpawnZ", &sz)) {
        *x = static_cast<std::int32_t>(sx);
        *y = static_cast<std::int32_t>(sy);
        *z = static_cast<std::int32_t>(sz);
        return true;
    }
    mc_nbt_tag* sp = mc_nbt_find(data, "spawn");
    if (sp != nullptr && mc_nbt_type(sp) == MC_NBT_COMPOUND) {
        mc_nbt_tag* pos = mc_nbt_find(sp, "pos");
        if (pos != nullptr && mc_nbt_type(pos) == MC_NBT_INT_ARRAY &&
            mc_nbt_array_len(pos) >= 3) {
            *x = static_cast<std::int32_t>(mc_nbt_array_at(pos, 0, 0));
            *y = static_cast<std::int32_t>(mc_nbt_array_at(pos, 1, 0));
            *z = static_cast<std::int32_t>(mc_nbt_array_at(pos, 2, 0));
            return true;
        }
    }
    return false;
}

// 昼夜推进：经典 GameRules.doDaylightCycle(String) 优先，其次新式
// game_rules.minecraft:advance_time(Byte/Int)。
bool read_daylight_cycle(mc_nbt_tag* data, int32_t* out) {
    mc_nbt_tag* rules = mc_nbt_find(data, "GameRules");
    if (rules != nullptr && mc_nbt_type(rules) == MC_NBT_COMPOUND) {
        const char* s = mc_nbt_get_string(mc_nbt_find(rules, "doDaylightCycle"));
        if (s != nullptr) {
            *out = (std::strcmp(s, "false") == 0) ? 0 : 1;
            return true;
        }
    }
    mc_nbt_tag* new_rules = mc_nbt_find(data, "game_rules");
    if (new_rules != nullptr && mc_nbt_type(new_rules) == MC_NBT_COMPOUND) {
        std::int64_t v = 0;
        if (num_i64(new_rules, "minecraft:advance_time", &v)) {
            *out = v != 0 ? 1 : 0;
            return true;
        }
    }
    return false;
}

// round 145：运行期 gamerule 读取。新式 game_rules（命名空间键 minecraft:<id>，
// Byte/Int/Long）；旧式 GameRules 字符串（"true"/"false" / 十进制整数）。两套都存在时
// 旧式（显式规范名）优先，与 daylight_cycle 读取顺序一致。
bool new_game_rule_num(mc_nbt_tag* data, const char* key, std::int64_t* out) {
    mc_nbt_tag* rules = mc_nbt_find(data, "game_rules");
    if (rules == nullptr || mc_nbt_type(rules) != MC_NBT_COMPOUND) return false;
    std::string namespaced = std::string("minecraft:") + key;
    if (num_i64(rules, namespaced.c_str(), out)) return true;
    return num_i64(rules, key, out);
}

bool legacy_game_rule_str(mc_nbt_tag* data, const char* key, const char** out) {
    if (key == nullptr) return false;
    mc_nbt_tag* rules = mc_nbt_find(data, "GameRules");
    if (rules == nullptr || mc_nbt_type(rules) != MC_NBT_COMPOUND) return false;
    const char* s = mc_nbt_get_string(mc_nbt_find(rules, key));
    if (s == nullptr) return false;
    *out = s;
    return true;
}

bool read_bool_rule(mc_nbt_tag* data, const char* legacy_key, const char* new_key,
                    int32_t* out) {
    std::int64_t v = 0;
    if (new_game_rule_num(data, new_key, &v) && v >= INT32_MIN && v <= INT32_MAX) {
        *out = (v != 0) ? 1 : 0;
        return true;
    }
    const char* s = nullptr;
    if (legacy_game_rule_str(data, legacy_key, &s)) {
        if (std::strcmp(s, "true") == 0) {
            *out = 1;
            return true;
        }
        if (std::strcmp(s, "false") == 0) {
            *out = 0;
            return true;
        }
    }
    return false;
}

bool read_int_rule(mc_nbt_tag* data, const char* legacy_key, const char* new_key,
                   int32_t* out) {
    std::int64_t v = 0;
    if (new_game_rule_num(data, new_key, &v) && v >= INT32_MIN && v <= INT32_MAX) {
        *out = static_cast<int32_t>(v);
        return true;
    }
    const char* s = nullptr;
    if (legacy_game_rule_str(data, legacy_key, &s)) {
        char* end = nullptr;
        const long long old = std::strtoll(s, &end, 10);
        if (end != s && end != nullptr && *end == '\0' && old >= INT32_MIN && old <= INT32_MAX) {
            *out = static_cast<int32_t>(old);
            return true;
        }
    }
    return false;
}

// 种子：经典 RandomSeed 优先，其次新式 WorldGenSettings.seed。
bool read_seed(mc_nbt_tag* data, std::int64_t* out) {
    if (num_i64(data, "RandomSeed", out)) {
        return true;
    }
    static const char* const kGen[] = {"WorldGenSettings", "world_gen_settings"};
    for (const char* key : kGen) {
        mc_nbt_tag* gen = mc_nbt_find(data, key);
        if (gen != nullptr && mc_nbt_type(gen) == MC_NBT_COMPOUND &&
            num_i64(gen, "seed", out)) {
            return true;
        }
    }
    return false;
}

bool string_is(const mc_nbt_tag* tag, std::string_view value) {
    const char* text = mc_nbt_get_string(tag);
    return text != nullptr && value == text;
}

bool flag_is_off(const mc_nbt_tag* tag) {
    return mc_nbt_type(tag) == MC_NBT_BYTE && mc_nbt_get_int(tag, -1) == 0;
}

bool empty_tag(const mc_nbt_tag* tag, int type) {
    return mc_nbt_type(tag) == type && mc_nbt_count(tag) == 0;
}

bool vanilla_packs(mc_nbt_tag* data) {
    auto* enabled = mc_nbt_find(mc_nbt_find(data, "DataPacks"), "Enabled");
    if (mc_nbt_type(enabled) != MC_NBT_LIST) return false;
    bool vanilla = false;
    for (std::size_t i = 0; i < mc_nbt_count(enabled); ++i) {
        auto* pack = mc_nbt_at(enabled, i);
        // Empty Bukkit compatibility pack and the built-in Paper pack appear
        // in ordinary Bukkit/Paper saves as well as the vanilla pack.
        if (string_is(pack, "vanilla")) vanilla = true;
        else if (!string_is(pack, "file/bukkit") && !string_is(pack, "paper")) return false;
    }
    return vanilla;
}

mc::flat::Preset parse_flat_preset(mc_nbt_tag* data) {
    if (mc_nbt_get_int(mc_nbt_find(data, "DataVersion"), 0) != MC_WS_DEFAULT_DATA_VERSION ||
        !vanilla_packs(data)) return {};
    auto* gen = mc_nbt_find(data, "WorldGenSettings");
    if (gen == nullptr) gen = mc_nbt_find(data, "world_gen_settings");
    auto* overworld = mc_nbt_find(mc_nbt_find(gen, "dimensions"), "minecraft:overworld");
    auto* generator = mc_nbt_find(overworld, "generator");
    const bool classic = string_is(mc_nbt_find(data, mc::classic754::kProfileTag), mc::classic754::kProfile);
    if (!string_is(mc_nbt_find(overworld, "type"), classic ? mc::classic754::kProfile : "minecraft:overworld") ||
        !string_is(mc_nbt_find(generator, "type"), "minecraft:flat")) return {};
    auto* settings = mc_nbt_find(generator, "settings");
    if (!string_is(mc_nbt_find(settings, "biome"), "minecraft:plains")) return {};
    for (const char* name : {"features", "lakes"}) {
        auto* flag = mc_nbt_find(settings, name);
        if (flag != nullptr && !flag_is_off(flag)) return {};
    }
    auto* layers = mc_nbt_find(settings, "layers");
    if (mc_nbt_type(layers) != MC_NBT_LIST || mc_nbt_count(layers) == 0) return {};

    mc::flat::Preset preset;
    int y = 0;
    for (std::size_t i = 0; i < mc_nbt_count(layers); ++i) {
        auto* layer = mc_nbt_at(layers, i);
        auto* block = mc_nbt_find(layer, "block");
        // Only inert, motion-blocking vanilla layers are supported. Other flat
        // blocks can require vanilla's FILL_LAYER feature, fluids or ticking.
        if (!string_is(block, "minecraft:bedrock") && !string_is(block, "minecraft:dirt") &&
            !string_is(block, "minecraft:grass_block") && !string_is(block, "minecraft:stone") &&
            !string_is(block, "minecraft:cobblestone")) return {};
        const auto height = mc_nbt_get_int(mc_nbt_find(layer, "height"), -1);
        if (height <= 0 || height > mc::flat::kHeight - y) return {};
        const auto index = mc_reg_find_block(mc_nbt_get_string(block) + sizeof("minecraft:") - 1);
        if (index < 0) return {};
        const auto state = mc_reg_block_default_state(static_cast<std::uint32_t>(index));
        if (state == 0 || state > UINT16_MAX) return {};
        std::fill_n(preset.layers.begin() + y, static_cast<int>(height), static_cast<std::uint16_t>(state));
        y += static_cast<int>(height);
    }
    if (classic) {
        if (y != 4 || mc_nbt_count(layers) != 3 || !flag_is_off(mc_nbt_find(gen, "generate_features"))) return {};
        constexpr const char* blocks[]{"minecraft:bedrock", "minecraft:dirt", "minecraft:grass_block"};
        for (std::size_t i = 0; i < 3; ++i) {
            auto* layer = mc_nbt_at(layers, i);
            if (!string_is(mc_nbt_find(layer, "block"), blocks[i]) ||
                mc_nbt_get_int(mc_nbt_find(layer, "height"), -1) != (i == 1 ? 2 : 1)) return {};
        }
        preset.classic_754 = true;
    }
    preset.data_version = MC_WS_DEFAULT_DATA_VERSION;
    // With an absent override list, vanilla can generate registry structures
    // even though the flat biome decoration and lake flags are both false.
    preset.structures_disabled = flag_is_off(mc_nbt_find(gen, "generate_features")) ||
        empty_tag(mc_nbt_find(settings, "structure_overrides"), MC_NBT_LIST);
    return preset;
}

}  // namespace

mc::flat::Preset mc::flat::load_preset(const char* region_dir) {
    auto path = std::filesystem::path(region_dir).lexically_normal();
    if (!path.has_filename()) path = path.parent_path();
    if (path.filename() != "region") return {}; // overworld layout, not DIM-1/DIM1/other dimensions
    const auto world = path.parent_path();
    // A Bukkit compatibility pack with actual data can override worldgen
    // definitions. The standard generated file/bukkit pack has metadata only.
    std::error_code ec;
    const auto datapacks = world / "datapacks";
    const bool have_datapacks = std::filesystem::exists(datapacks, ec);
    if (ec) return {};
    if (have_datapacks) {
        std::filesystem::directory_iterator it(datapacks, ec), end;
        for (; !ec && it != end; it.increment(ec)) {
            if (it->path().filename() != "bukkit" || !it->is_directory(ec) || ec) return {};
            std::filesystem::directory_iterator pack(it->path(), ec);
            for (; !ec && pack != end; pack.increment(ec)) {
                if (pack->path().filename() != "pack.mcmeta" || !pack->is_regular_file(ec) || ec)
                    return {};
            }
        }
        if (ec) return {};
    }
    std::vector<std::uint8_t> bytes, raw;
    std::string err;
    if (!read_file((world / "level.dat").string().c_str(), bytes, err) ||
        !mc_nbt::gzip_decompress(bytes.data(), bytes.size(), raw, err)) return {};
    const std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> root(
        mc_nbt_parse(raw.data(), raw.size()), &mc_nbt_free);
    return parse_flat_preset(mc_nbt_find(root.get(), "Data"));
}

bool mc::flat::can_complete(mc_nbt_tag* root, int cx, int cz, const Preset& preset) {
    if (preset.data_version == 0 || preset.classic_754 ||
        mc_nbt_get_int(mc_nbt_find(root, "DataVersion"), 0) != preset.data_version ||
        mc_nbt_get_int(mc_nbt_find(root, "xPos"), INT64_MIN) != cx ||
        mc_nbt_get_int(mc_nbt_find(root, "zPos"), INT64_MIN) != cz ||
        mc_nbt_get_int(mc_nbt_find(root, "yPos"), INT64_MIN) != -4) return false;
    auto* status = mc_nbt_find(root, "Status");
    const bool biomes = string_is(status, "minecraft:biomes");
    if (!biomes && !(preset.structures_disabled &&
        (string_is(status, "minecraft:empty") || string_is(status, "minecraft:structure_starts") ||
         string_is(status, "minecraft:structure_references")))) return false;
    auto* structures = mc_nbt_find(root, "structures");
    if (structures != nullptr || biomes) {
        // References are authoritative starting at structure_references. An
        // earlier status cannot prove absence of neighbor starts unless
        // structures are disabled for this world.
        if (mc_nbt_type(structures) != MC_NBT_COMPOUND || mc_nbt_count(structures) != 2 ||
            !empty_tag(mc_nbt_find(structures, "starts"), MC_NBT_COMPOUND) ||
            !empty_tag(mc_nbt_find(structures, "References"), MC_NBT_COMPOUND)) return false;
    }
    for (const char* name : {"blending_data", "below_zero_retrogen", "UpgradeData", "CarvingMasks"}) {
        if (mc_nbt_find(root, name) != nullptr) return false;
    }
    for (const char* name : {"entities", "block_entities", "block_ticks", "fluid_ticks"}) {
        auto* list = mc_nbt_find(root, name);
        if (list != nullptr && !empty_tag(list, MC_NBT_LIST)) return false;
    }
    auto* post = mc_nbt_find(root, "PostProcessing");
    if (post != nullptr) {
        if (mc_nbt_type(post) != MC_NBT_LIST) return false;
        for (std::size_t i = 0; i < mc_nbt_count(post); ++i)
            if (!empty_tag(mc_nbt_at(post, i), MC_NBT_LIST)) return false;
    }
    auto* sections = mc_nbt_find(root, "sections");
    const std::size_t count = mc_nbt_count(sections);
    if (mc_nbt_type(sections) != MC_NBT_LIST || count > 24 || (biomes && count != 24)) return false;
    std::uint32_t seen = 0;
    for (std::size_t i = 0; i < count; ++i) {
        auto* section = mc_nbt_at(sections, i);
        const auto y = mc_nbt_get_int(mc_nbt_find(section, "Y"), INT64_MIN);
        if (y < -4 || y >= 20) return false;
        const auto bit = std::uint32_t{1} << (y + 4);
        if (seen & bit) return false;
        seen |= bit;
        auto* states = mc_nbt_find(section, "block_states");
        auto* palette = mc_nbt_find(states, "palette");
        if (states != nullptr && (mc_nbt_count(states) != 1 || mc_nbt_type(palette) != MC_NBT_LIST ||
            mc_nbt_count(palette) != 1 || mc_nbt_count(mc_nbt_at(palette, 0)) != 1 ||
            !string_is(mc_nbt_find(mc_nbt_at(palette, 0), "Name"), "minecraft:air"))) return false;
        auto* biome = mc_nbt_find(section, "biomes");
        auto* biome_palette = mc_nbt_find(biome, "palette");
        if ((biome != nullptr || biomes) && (mc_nbt_count(biome) != 1 ||
            mc_nbt_type(biome_palette) != MC_NBT_LIST || mc_nbt_count(biome_palette) != 1 ||
            !string_is(mc_nbt_at(biome_palette, 0), "minecraft:plains"))) return false;
    }
    return true;
}

extern "C" {

int mc_leveldat_load(const char* path, mc_leveldat* out) {
    return mc_leveldat_load_with_pitch(path, out, nullptr);
}

int mc_leveldat_load_with_pitch(const char* path, mc_leveldat* out, double* pitch) {
    return mc_leveldat_load_gameplay(path, out, pitch, nullptr, nullptr);
}

int mc_leveldat_load_gameplay(const char* path, mc_leveldat* out, double* pitch,
                              int* fire_radius, mc_gameplay_values* gameplay) {
    if (gameplay) *gameplay = {};
    if (fire_radius) *fire_radius = 128;
    if (pitch) *pitch = 0.0;
    if (path == nullptr || out == nullptr) {
        return fail(out, MC_LEVELDAT_ERR_ARG, "path/out 为空");
    }
    std::memset(out, 0, sizeof(*out));
    out->daylight_cycle = 1;  // 原版默认：推进昼夜（字段缺失时保持默认）

    std::vector<std::uint8_t> file;
    std::string err;
    if (!read_file(path, file, err)) {
        return failf(out, MC_LEVELDAT_ERR_IO, "IO: %s (%s)", err.c_str(), path);
    }

    std::vector<std::uint8_t> raw;
    if (!mc_nbt::gzip_decompress(file.data(), file.size(), raw, err)) {
        return failf(out, MC_LEVELDAT_ERR_GZIP, "GZIP: %s (%s)", err.c_str(), path);
    }

    mc_nbt_tag* root = mc_nbt_parse(raw.data(), raw.size());
    if (root == nullptr) {
        return failf(out, MC_LEVELDAT_ERR_NBT,
                     "NBT: 解压后 %zu 字节不是合法 NBT 树（gzip 有效但内容不是 NBT）",
                     raw.size());
    }
    // 用 unique_ptr 风格收尾：任何提前返回都要释放整棵树。
    struct RootGuard {
        mc_nbt_tag* t;
        ~RootGuard() { mc_nbt_free(t); }
    } guard{root};

    mc_nbt_tag* data = mc_nbt_find(root, "Data");
    if (data == nullptr) {
        return failf(out, MC_LEVELDAT_ERR_DATA, "DATA: 缺 Data 标签（顶层应是 { Data: {...} }）");
    }
    if (mc_nbt_type(data) != MC_NBT_COMPOUND) {
        return failf(out, MC_LEVELDAT_ERR_DATA, "DATA: Data 标签不是 Compound（类型 %d）",
                     mc_nbt_type(data));
    }
    if (mc_nbt_count(data) == 0) {
        return failf(out, MC_LEVELDAT_ERR_DATA, "DATA: Data 复合为空（存档损坏）");
    }

    // ---- 时间 ----
    out->has_time = num_i64(data, "Time", &out->time) ? 1 : 0;
    out->has_day_time = num_i64(data, "DayTime", &out->day_time) ? 1 : 0;

    // ---- 昼夜循环 ----
    out->has_daylight_cycle = read_daylight_cycle(data, &out->daylight_cycle) ? 1 : 0;
    if (out->has_daylight_cycle == 0) {
        out->daylight_cycle = 1;  // 缺字段 -> 原版默认 true
    }

    // ---- 天气 ----
    out->has_rain_time = num_i64(data, "rainTime", &out->rain_time) ? 1 : 0;
    out->has_thunder_time = num_i64(data, "thunderTime", &out->thunder_time) ? 1 : 0;
    out->has_clear_weather_time =
        num_i64(data, "clearWeatherTime", &out->clear_weather_time) ? 1 : 0;
    out->has_raining = bool_field(data, "raining", &out->raining) ? 1 : 0;
    out->has_thundering = bool_field(data, "thundering", &out->thundering) ? 1 : 0;

    std::int64_t difficulty = 0;
    if (num_i64(data, "Difficulty", &difficulty) && difficulty >= 0 && difficulty <= 3) {
        out->has_difficulty = 1;
        out->difficulty = static_cast<std::int32_t>(difficulty);
    }
    out->has_difficulty_locked = bool_field(data, "DifficultyLocked", &out->difficulty_locked) ? 1 : 0;

    if (gameplay) {
        for (unsigned i = 0; i < mc::rules::specs.size(); ++i) {
            const auto& spec = mc::rules::specs[i];
            int32_t value = 0;
            const bool found = spec.integer
                    ? read_int_rule(data, spec.legacy, spec.path, &value)
                    : read_bool_rule(data, spec.legacy, spec.path, &value);
            if (found && spec.valid(value)) mc::rules::put(*gameplay, i, value);
        }
    }
    // ---- 运行期 gamerules（round 145）----
    out->has_pvp = read_bool_rule(data, nullptr, "pvp", &out->pvp) ? 1 : 0;
    out->has_do_tile_drops =
        read_bool_rule(data, "doTileDrops", "block_drops", &out->do_tile_drops) ? 1 : 0;
    out->has_do_mob_loot =
        read_bool_rule(data, "doMobLoot", "mob_drops", &out->do_mob_loot) ? 1 : 0;
    out->has_do_mob_spawning =
        read_bool_rule(data, "doMobSpawning", "spawn_mobs", &out->do_mob_spawning) ? 1 : 0;
    out->has_random_tick_speed = read_int_rule(data, "randomTickSpeed", "random_tick_speed",
                                               &out->random_tick_speed) ? 1 : 0;
    out->has_do_weather_cycle =
        read_bool_rule(data, "doWeatherCycle", "advance_weather", &out->do_weather_cycle) ? 1 : 0;
    {
        int radius = 128;
        std::int64_t modern = 0;
        if (new_game_rule_num(data, "fire_spread_radius_around_player", &modern) &&
            modern >= -1 && modern <= INT32_MAX) {
            radius = static_cast<int>(modern);
            out->has_do_fire_tick = 1;
        } else {
            const char* fire = nullptr;
            const char* away = nullptr;
            if (legacy_game_rule_str(data, "doFireTick", &fire) &&
                (std::strcmp(fire, "true") == 0 || std::strcmp(fire, "false") == 0)) {
                radius = std::strcmp(fire, "true") == 0 ? 128 : 0;
                out->has_do_fire_tick = 1;
            }
            if (radius != 0 && legacy_game_rule_str(data, "allowFireTicksAwayFromPlayer", &away)
                && std::strcmp(away, "true") == 0) {
                radius = -1;
                out->has_do_fire_tick = 1;
            }
        }
        if (out->has_do_fire_tick) out->do_fire_tick = radius != 0 ? 1 : 0;
        if (fire_radius) *fire_radius = radius;
    }
    out->has_keep_inventory =
        read_bool_rule(data, "keepInventory", "keep_inventory", &out->keep_inventory) ? 1 : 0;
    out->has_immediate_respawn =
        read_bool_rule(data, "doImmediateRespawn", "immediate_respawn",
                       &out->immediate_respawn) ? 1 : 0;
    {
        std::int32_t limit = 0;
        if (read_int_rule(data, "commandModificationBlockLimit", "max_block_modifications",
                          &limit) &&
            limit >= 1) {
            out->has_max_block_modifications = 1;
            out->max_block_modifications = limit;
        }
    }

    // ---- 出生点 ----
    out->has_spawn_pos = read_spawn(data, &out->spawn_x, &out->spawn_y, &out->spawn_z) ? 1 : 0;
    {
        mc_nbt_tag* sp = mc_nbt_find(data, "spawn");
        const bool modern = sp && mc_nbt_type(sp) == MC_NBT_COMPOUND;
        if (num_double(data, "SpawnAngle", &out->spawn_angle) ||
            (modern && num_double(sp, "yaw", &out->spawn_angle))) {
            out->has_spawn_angle = 1;
        }
        if (modern && pitch) {
            (void)num_double(sp, "pitch", pitch);
        }
    }

    // ---- 种子 ----
    out->has_random_seed = read_seed(data, &out->random_seed) ? 1 : 0;

    // ---- 名称 / 版本 ----
    {
        bool truncated = false;
        out->has_level_name =
            str_field(data, "LevelName", out->level_name, sizeof(out->level_name), &truncated)
                ? 1
                : 0;
        truncated = false;
        mc_nbt_tag* ver = mc_nbt_find(data, "Version");
        if (ver != nullptr && mc_nbt_type(ver) == MC_NBT_COMPOUND) {
            str_field(ver, "Name", out->version_name, sizeof(out->version_name), &truncated);
            std::int64_t vid = 0;
            if (num_i64(ver, "Id", &vid)) {
                out->version_id = static_cast<std::int32_t>(vid);
                out->has_version = 1;
            }
        }
        if (out->has_version == 0) {
            std::int64_t v = 0;
            if (num_i64(data, "version", &v)) {  // 经典 Data.version(Int)
                out->version_id = static_cast<std::int32_t>(v);
                out->has_version = 1;
            }
        }
        std::int64_t dv = 0;
        if (num_i64(data, "DataVersion", &dv)) {
            out->data_version = static_cast<std::int32_t>(dv);
            out->has_data_version = 1;
        }
    }

    // DayTime 只要求取到原值；取模（0..23999）由 worldtime 状态机负责。
    out->valid = 1;
    out->error[0] = '\0';
    return MC_LEVELDAT_OK;
}

void mc_leveldat_free(mc_leveldat* out) {
    if (out != nullptr) {
        std::memset(out, 0, sizeof(*out));
    }
}

const char* mc_leveldat_error(const mc_leveldat* out) {
    if (out == nullptr || out->valid != 0) {
        return "";
    }
    return out->error;
}

}  // extern "C"
