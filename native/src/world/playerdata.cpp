// ============================================================================
//  native/src/world/playerdata.cpp —— 玩家存档 / 统计 / usercache（规格见 playerdata.h）
//
//  读：gzip → NBT(通用树校验 + 取值) + 字节扫描(写回偏移)
//  写：原字节流定点覆写标量或拼接已知标签 → 复验(标签数符合预期 + 回读相等) → gzip → 原子替换
//      （未知标签逐字节保留，与 world-save 的"外科手术式写回"同一思路）
// ============================================================================
#include "playerdata.h"

#include <algorithm>
#include <array>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <functional>
#include <memory>
#include <unordered_map>
#include <mutex>
#include <new>
#include <optional>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

#include "bans.h"  // 复用唯一 UUID 解析/格式化实现（避免两份）

#ifndef MC_PD_NO_JNI
#include <jni.h>
#endif
#include "nbt.h"  // bridge/nbt.h（跨模块只读复用：NBT 树解析/序列化唯一实现）

#if defined(_WIN32)
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  ifndef NOMINMAX
#    define NOMINMAX
#  endif
#endif

namespace {

// ============================================================================
//  基础工具
// ============================================================================
void copy_cstr(char* dst, std::size_t cap, const std::string& src) {
    if (dst == nullptr || cap == 0) {
        return;
    }
    const std::size_t n = std::min(cap - 1, src.size());
    if (n != 0) {
        std::memcpy(dst, src.data(), n);
    }
    dst[n] = '\0';
}

int64_t now_unix_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::system_clock::now().time_since_epoch())
        .count();
}

int64_t file_mtime_ms(const std::string& path) {
    std::error_code ec;
    const auto ft = std::filesystem::last_write_time(path, ec);
    if (ec) {
        return 0;
    }
    // file_clock 与 system_clock 的纪元不同：用"当前时刻 - 文件年龄"换算，避免
    // 依赖 clock_cast（部分 MSVC 版本实现缺失）。
    using FileClock = std::filesystem::file_time_type::clock;
    const auto age = FileClock::now() - ft;
    const auto age_ms = std::chrono::duration_cast<std::chrono::milliseconds>(age).count();
    return now_unix_ms() - static_cast<int64_t>(age_ms);
}

template <typename T>
void write_be(std::uint8_t* dst, T value) {
    using U = std::make_unsigned_t<T>;
    U v = static_cast<U>(value);
    for (std::size_t i = 0; i < sizeof(U); ++i) {
        dst[sizeof(U) - 1 - i] = static_cast<std::uint8_t>(v & 0xFFU);
        if constexpr (sizeof(U) > 1) {
            v = static_cast<U>(v >> 8U);
        }
    }
}

template <typename T>
T read_be(const std::uint8_t* src) {
    using U = std::make_unsigned_t<T>;
    U v = 0;
    for (std::size_t i = 0; i < sizeof(U); ++i) {
        v = static_cast<U>((v << 8U) | static_cast<U>(src[i]));
    }
    return static_cast<T>(v);
}

// ============================================================================
//  文件读取 / 原子写
// ============================================================================
constexpr std::size_t kMaxPlayerdataFile = 16U * 1024U * 1024U;
constexpr std::size_t kMaxNbtBytes = 64U * 1024U * 1024U;  // 解压后 NBT 上限（防 gzip 炸弹）

enum class ReadStatus { kOk, kMissing, kError };

ReadStatus read_binary_file(const std::string& path, std::vector<std::uint8_t>& out,
                            std::string& err) {
    out.clear();
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (f == nullptr) {
        if (errno == ENOENT) {
            err.clear();
            return ReadStatus::kMissing;  // 新玩家：没有存档（不是失败）
        }
        err = std::string("打开失败: ") + std::strerror(errno);
        return ReadStatus::kError;
    }
    std::uint8_t buf[8192];
    for (;;) {
        const std::size_t n = std::fread(buf, 1, sizeof(buf), f);
        if (n != 0) {
            out.insert(out.end(), buf, buf + n);
        }
        if (n != sizeof(buf)) {
            break;
        }
        if (out.size() > kMaxPlayerdataFile) {
            std::fclose(f);
            err = "文件过大（>16 MiB）";
            return ReadStatus::kError;
        }
    }
    const bool bad = std::ferror(f) != 0;
    std::fclose(f);
    if (bad) {
        err = "读取失败";
        return ReadStatus::kError;
    }
    return ReadStatus::kOk;
}

bool write_binary_atomic(const std::string& path, const std::vector<std::uint8_t>& data,
                         std::string& err) {
    namespace fs = std::filesystem;
    const fs::path target(path);
    fs::path dir = target.parent_path();
    if (dir.empty()) {
        dir = ".";
    }
    std::error_code ec;
    fs::create_directories(dir, ec);  // 目录不存在时创建（新玩家首次写档）
    const fs::path tmp =
        dir / (target.filename().string() + ".tmp." +
               std::to_string(static_cast<unsigned long long>(
                   std::chrono::steady_clock::now().time_since_epoch().count())));
    {
        std::FILE* f = std::fopen(tmp.string().c_str(), "wb");
        if (f == nullptr) {
            err = std::string("创建临时文件失败: ") + std::strerror(errno);
            return false;
        }
        const std::size_t n =
            data.empty() ? 0U : std::fwrite(data.data(), 1, data.size(), f);
        const bool flushed = std::fflush(f) == 0;
        const bool closed = std::fclose(f) == 0;
        if (n != data.size() || !flushed || !closed) {
            err = "写入临时文件失败（磁盘满/权限？）";
            fs::remove(tmp, ec);
            return false;
        }
    }
    fs::rename(tmp, target, ec);
    if (ec) {
        fs::remove(tmp, ec);
        err = "原子替换失败";
        return false;
    }
    return true;
}

// ============================================================================
//  NBT 字节扫描：定位已知字段的 payload 偏移（写回用；只记录顶层已知路径）
// ============================================================================
enum SlotId {
    SLOT_POS0,
    SLOT_POS1,
    SLOT_POS2,
    SLOT_ROT0,
    SLOT_ROT1,
    SLOT_HEALTH,
    SLOT_FOOD,
    SLOT_FOOD_SAT,
    SLOT_EXHAUSTION,
    SLOT_FOOD_TIMER,
    SLOT_XP_LEVEL,
    SLOT_XP_P,
    SLOT_XP_TOTAL,
    SLOT_GAME_TYPE,
    SLOT_DIMENSION,
    SLOT_PORTAL_COOLDOWN,
    SLOT_BUKKIT_FIRST_PLAYED,
    SLOT_BUKKIT_LAST_PLAYED,
    SLOT_BUKKIT_LAST_NAME,
    SLOT_PAPER_LAST_LOGIN,
    SLOT_PAPER_LAST_SEEN,
    SLOT_SPAWN_X,
    SLOT_SPAWN_Y,
    SLOT_SPAWN_Z,
    SLOT_SPAWN_WORLD,
    SLOT_SELECTED_ITEM,   // fix-reconnect-state（A4）：SelectedItemSlot（Int，可定点覆写）
    SLOT_COUNT
};

constexpr std::array<const char*, MC_PD_DOCUMENTS> document_names{"BukkitValues", "abilities", "EnderItems"};
constexpr int document_type(int field) {
    return field == MC_PD_ENDER_ITEMS ? MC_NBT_LIST : MC_NBT_COMPOUND;
}
struct NamedDocument {
    int occurrences = 0;
    bool correct_type = false;
    std::size_t begin = 0;
    std::size_t end = 0;
};
using DocumentChanges = std::array<std::optional<std::vector<std::uint8_t>>, MC_PD_DOCUMENTS>;

struct Slots {
    std::size_t offset[SLOT_COUNT] = {};
    std::uint8_t type[SLOT_COUNT] = {};
    bool present[SLOT_COUNT] = {};
    std::size_t root_end = 0;  // 根 Compound 的 TAG_End（解压后的尾随字节不属于根）
    bool selected_item_named = false;  // 同名异型标签也不能重复插入
    std::size_t bukkit_end = 0;
    std::size_t paper_end = 0;
    bool identity_conflict = false;
    bool position_named = false;
    bool food_named = false;
    bool saturation_named = false;
    bool exhaustion_named = false;
    bool food_timer_named = false;
    int cooldown_names = 0;
    bool xp_p_named = false;
    bool xp_total_named = false;
    std::size_t exhaustion_type = 0;
    bool health_named = false;
    bool rotation_named = false;
    bool xp_level_named = false;
    // fix-reconnect-state（A3）：Inventory 是**变长列表**，不能在原地按同宽覆写。
    // 这里记录整个 tag 的字节区间（type 字节 → payload 结束），写回时用"拼接"
    // 只替换这一个 tag，其余字节（含未知标签）逐字节原样保留。
    bool inv_present = false;
    std::size_t inv_tag_start = 0;
    std::size_t inv_payload_end = 0;
    std::array<NamedDocument, MC_PD_DOCUMENTS> documents{};
    int recipe_book_tags = 0;
    bool recipe_book_compound = false;
    std::size_t recipe_book_payload = 0;
    std::size_t recipe_book_end = 0;
};

class NbtScan {
public:
    NbtScan(const std::uint8_t* data, std::size_t size)
        : begin_(data), p_(data), end_(data + size) {}

    bool payload_pos(std::size_t& out) const {
        if (!ok_ || p_ < begin_ || p_ > end_) {
            return false;
        }
        out = static_cast<std::size_t>(p_ - begin_);
        return true;
    }

    std::size_t pos() const { return static_cast<std::size_t>(p_ - begin_); }
    bool ok() const { return ok_; }

    bool u8(std::uint8_t& v) {
        if (!need(1)) {
            return false;
        }
        v = p_[0];
        p_ += 1;
        return true;
    }
    bool u16(std::uint16_t& v) {
        if (!need(2)) {
            return false;
        }
        v = read_be<std::uint16_t>(p_);
        p_ += 2;
        return true;
    }
    bool u32(std::uint32_t& v) {
        if (!need(4)) {
            return false;
        }
        v = read_be<std::uint32_t>(p_);
        p_ += 4;
        return true;
    }
    bool skip_bytes(std::size_t n) {
        if (!need(n)) {
            return false;
        }
        p_ += n;
        return true;
    }
    bool skip_string() {
        std::uint16_t n = 0;
        return u16(n) && skip_bytes(n);
    }
    bool read_name(std::string_view& name) {
        std::uint16_t n = 0;
        if (!u16(n) || !need(n)) {
            return false;
        }
        name = std::string_view(reinterpret_cast<const char*>(p_), n);
        p_ += n;
        return true;
    }
    // 跳过任意 tag 载荷；depth 防御损坏文件。
    bool skip_payload(int type, int depth, bool strict = false) {
        if (depth > 512) {
            ok_ = false;
            return false;
        }
        switch (type) {
            case MC_NBT_BYTE: return skip_bytes(1);
            case MC_NBT_SHORT: return skip_bytes(2);
            case MC_NBT_INT: return skip_bytes(4);
            case MC_NBT_LONG: return skip_bytes(8);
            case MC_NBT_FLOAT: return skip_bytes(4);
            case MC_NBT_DOUBLE: return skip_bytes(8);
            case MC_NBT_BYTE_ARRAY: {
                std::uint32_t n = 0;
                return u32(n) && skip_bytes(n);
            }
            case MC_NBT_STRING: return skip_string();
            case MC_NBT_LIST: {
                std::uint8_t elem = 0;
                std::uint32_t count = 0;
                if (!u8(elem) || !u32(count) ||
                    (strict && (elem > MC_NBT_LONG_ARRAY || count > kMaxNbtBytes))) {
                    return false;
                }
                for (std::uint32_t i = 0; i < count; ++i) {
                    if (!skip_payload(static_cast<int>(elem), depth + 1, strict)) {
                        return false;
                    }
                }
                return true;
            }
            case MC_NBT_COMPOUND: {
                for (;;) {
                    std::uint8_t child_type = 0;
                    if (!u8(child_type)) {
                        return false;
                    }
                    if (child_type == MC_NBT_END) {
                        return true;
                    }
                    if (!skip_string()) {
                        return false;
                    }
                    if (!skip_payload(static_cast<int>(child_type), depth + 1, strict)) {
                        return false;
                    }
                }
            }
            case MC_NBT_INT_ARRAY: {
                std::uint32_t n = 0;
                return u32(n) && n <= static_cast<std::size_t>(end_ - p_) / 4U &&
                       skip_bytes(static_cast<std::size_t>(n) * 4U);
            }
            case MC_NBT_LONG_ARRAY: {
                std::uint32_t n = 0;
                return u32(n) && n <= static_cast<std::size_t>(end_ - p_) / 8U &&
                       skip_bytes(static_cast<std::size_t>(n) * 8U);
            }
            default:
                ok_ = false;
                return false;
        }
    }

private:
    bool need(std::size_t n) {
        if (!ok_) {
            return false;
        }
        if (n > static_cast<std::size_t>(end_ - p_)) {
            ok_ = false;
            return false;
        }
        return true;
    }

    const std::uint8_t* begin_;
    const std::uint8_t* p_;
    const std::uint8_t* end_;
    bool ok_ = true;
};

// 从 NBT 头开始扫描根 compound，记录已知字段 payload 偏移。
bool scan_known_slots(const std::uint8_t* data, std::size_t size, Slots& slots) {
    std::memset(&slots, 0, sizeof(slots));
    if (data == nullptr || size < 3) {
        return false;
    }
    NbtScan cursor(data, size);
    std::uint8_t root_type = 0;
    if (!cursor.u8(root_type) || root_type != MC_NBT_COMPOUND) {
        return false;
    }
    if (!cursor.skip_string()) {
        return false;
    }
    // 读根 compound 的直接子项
    for (;;) {
        const std::size_t tag_start = cursor.pos();
        std::uint8_t type = 0;
        if (!cursor.u8(type)) {
            return false;
        }
        if (type == MC_NBT_END) {
            slots.root_end = tag_start;
            return true;
        }
        std::uint16_t name_len = 0;
        if (!cursor.u16(name_len) || !cursor.skip_bytes(name_len)) {
            return false;
        }
        std::size_t payload = 0;
        cursor.payload_pos(payload);
        // 名字匹配：cursor 已前进到 payload，名字在 payload-name_len 之前
        const std::size_t name_off = payload - name_len;
        auto name_is = [&](const char* want) -> bool {
            const std::size_t want_len = std::strlen(want);
            if (want_len != name_len) {
                return false;
            }
            return std::memcmp(data + name_off, want, want_len) == 0;
        };
        Slots* s = &slots;
        auto record = [&](SlotId slot) {
            s->offset[slot] = payload;
            s->type[slot] = type;
            s->present[slot] = true;
        };
        // fix-reconnect-state（A3）：Inventory 是变长 List<Compound>，记录整个 tag 区间
        // （写回时只替换这一个 tag 的字节，其余逐字节保留）。
        if (name_is("Inventory") && type == MC_NBT_LIST) {
            s->inv_present = true;
            s->inv_tag_start = tag_start;
            if (!cursor.skip_payload(static_cast<int>(type), 1)) {
                return false;
            }
            s->inv_payload_end = cursor.pos();
            continue;
        }
        if (int field = name_is("BukkitValues") ? MC_PD_BUKKIT_VALUES :
                        name_is("abilities") ? MC_PD_ABILITIES :
                        name_is("EnderItems") ? MC_PD_ENDER_ITEMS : -1; field >= 0) {
            if (!cursor.skip_payload(type, 1)) return false;
            auto& doc = s->documents[field];
            ++doc.occurrences;
            doc.correct_type = type == document_type(field);
            doc.begin = tag_start;
            doc.end = cursor.pos();
            continue;
        }
        if (name_is("recipeBook")) {
            if (!cursor.skip_payload(type, 1)) {
                return false;
            }
            ++s->recipe_book_tags;
            s->recipe_book_compound = type == MC_NBT_COMPOUND;
            s->recipe_book_payload = payload;
            s->recipe_book_end = cursor.pos();
            continue;
        }
        if (name_is("SelectedItemSlot")) {
            s->selected_item_named = true;
            if (type == MC_NBT_INT) {
                record(SLOT_SELECTED_ITEM);
            }
        }
        if (name_is("Pos")) {
            s->identity_conflict |= s->position_named || type != MC_NBT_LIST;
            s->position_named = true;
        }
        if (name_is("Pos") && type == MC_NBT_LIST) {
            std::uint8_t elem = 0;
            std::uint32_t count = 0;
            if (!cursor.u8(elem) || !cursor.u32(count)) {
                return false;
            }
            if (elem == MC_NBT_DOUBLE && count >= 3U) {
                s->offset[SLOT_POS0] = payload + 5U;
                s->type[SLOT_POS0] = MC_NBT_DOUBLE;
                s->present[SLOT_POS0] = true;
                s->offset[SLOT_POS1] = payload + 5U + 8U;
                s->type[SLOT_POS1] = MC_NBT_DOUBLE;
                s->present[SLOT_POS1] = true;
                s->offset[SLOT_POS2] = payload + 5U + 16U;
                s->type[SLOT_POS2] = MC_NBT_DOUBLE;
                s->present[SLOT_POS2] = true;
            }
            for (std::uint32_t i = 0; i < count; ++i) {
                if (!cursor.skip_payload(static_cast<int>(elem), 1)) {
                    return false;
                }
            }
            continue;
        }
        const bool rotation_name = name_is("Rotation");
        s->rotation_named |= rotation_name;
        if (rotation_name && type == MC_NBT_LIST) {
            std::uint8_t elem = 0;
            std::uint32_t count = 0;
            if (!cursor.u8(elem) || !cursor.u32(count)) {
                return false;
            }
            if (elem == MC_NBT_FLOAT && count >= 2U) {
                s->offset[SLOT_ROT0] = payload + 5U;
                s->type[SLOT_ROT0] = MC_NBT_FLOAT;
                s->present[SLOT_ROT0] = true;
                s->offset[SLOT_ROT1] = payload + 5U + 4U;
                s->type[SLOT_ROT1] = MC_NBT_FLOAT;
                s->present[SLOT_ROT1] = true;
            }
            for (std::uint32_t i = 0; i < count; ++i) {
                if (!cursor.skip_payload(static_cast<int>(elem), 1)) {
                    return false;
                }
            }
            continue;
        }
        const bool health_name = name_is("Health");
        s->health_named |= health_name;
        if (health_name && (type == MC_NBT_DOUBLE || type == MC_NBT_FLOAT)) {
            // 真实 Paper 存档 Health 是 TAG_Float；老存档/合成档可能是 TAG_Double。
            // 两种都记录实际类型（写回时按同宽覆写），否则 Float 档的 Health 永远
            // 不会被记录 -> 写回静默跳过 -> 退服写回校验失败。
            record(SLOT_HEALTH);
            const std::size_t width = (type == MC_NBT_DOUBLE) ? 8U : 4U;
            if (!cursor.skip_bytes(width)) {
                return false;
            }
            continue;
        }
        const bool food_name = name_is("foodLevel");
        s->food_named |= food_name;
        if (food_name && type == MC_NBT_INT) {
            record(SLOT_FOOD);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        const bool saturation_name = name_is("foodSaturationLevel");
        s->saturation_named |= saturation_name;
        if (saturation_name && type == MC_NBT_FLOAT) {
            record(SLOT_FOOD_SAT);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        const bool exhaustion_name = name_is("foodExhaustionLevel");
        s->exhaustion_named |= exhaustion_name;
        // Older Astrium files used TAG_Int(0). It has the same payload width
        // as the canonical TAG_Float and can be safely upgraded in place.
        if (exhaustion_name && (type == MC_NBT_FLOAT || type == MC_NBT_INT)) {
            record(SLOT_EXHAUSTION);
            s->exhaustion_type = tag_start;
            if (!cursor.skip_bytes(4)) return false;
            continue;
        }
        if (name_is("PortalCooldown")) {
            ++s->cooldown_names;
            if (type==MC_NBT_INT) {
                record(SLOT_PORTAL_COOLDOWN);
                if (!cursor.skip_bytes(4)) return false;
                continue;
            }
        }
        const bool timer_name = name_is("foodTickTimer");
        s->food_timer_named |= timer_name;
        if (timer_name && type == MC_NBT_INT) {
            record(SLOT_FOOD_TIMER);
            if (!cursor.skip_bytes(4)) return false;
            continue;
        }
        const bool xp_level_name = name_is("XpLevel");
        s->xp_level_named |= xp_level_name;
        if (xp_level_name && type == MC_NBT_INT) {
            record(SLOT_XP_LEVEL);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        const bool xp_p_name = name_is("XpP");
        s->xp_p_named |= xp_p_name;
        if (xp_p_name && type == MC_NBT_FLOAT) {
            record(SLOT_XP_P);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        const bool xp_total_name = name_is("XpTotal");
        s->xp_total_named |= xp_total_name;
        if (xp_total_name && type == MC_NBT_INT) {
            record(SLOT_XP_TOTAL);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        if (name_is("playerGameType") || name_is("Dimension")) {
            const bool dimension = name_is("Dimension");
            const auto id = dimension ? SLOT_DIMENSION : SLOT_GAME_TYPE;
            if (type != (dimension ? MC_NBT_STRING : MC_NBT_INT) || s->present[id]) {
                s->identity_conflict = true;
            } else {
                record(id);
            }
            if (!cursor.skip_payload(type, 1)) return false;
            continue;
        }
        if (name_is("SpawnX") && type == MC_NBT_INT) {
            record(SLOT_SPAWN_X);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        if (name_is("SpawnY") && type == MC_NBT_INT) {
            record(SLOT_SPAWN_Y);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        if (name_is("SpawnZ") && type == MC_NBT_INT) {
            record(SLOT_SPAWN_Z);
            if (!cursor.skip_bytes(4)) {
                return false;
            }
            continue;
        }
        if (name_is("SpawnWorld") && type == MC_NBT_STRING) {
            record(SLOT_SPAWN_WORLD);
            if (!cursor.skip_string()) {
                return false;
            }
            continue;
        }
        if (name_is("bukkit") || name_is("Paper")) {
            const bool bukkit = name_is("bukkit");
            auto& end = bukkit ? s->bukkit_end : s->paper_end;
            if (end || type != MC_NBT_COMPOUND) {
                s->identity_conflict = true;
                if (!cursor.skip_payload(type, 1)) return false;
                continue;
            }
            for (;;) {
                std::uint8_t child_type = 0;
                if (!cursor.u8(child_type)) return false;
                if (child_type == MC_NBT_END) {
                    end = cursor.pos() - 1;
                    break;
                }
                std::string_view name;
                if (!cursor.read_name(name)) return false;
                auto id = SLOT_COUNT;
                if (bukkit) {
                    if (name == "firstPlayed") id = SLOT_BUKKIT_FIRST_PLAYED;
                    else if (name == "lastPlayed") id = SLOT_BUKKIT_LAST_PLAYED;
                    else if (name == "lastKnownName") id = SLOT_BUKKIT_LAST_NAME;
                } else {
                    if (name == "LastLogin") id = SLOT_PAPER_LAST_LOGIN;
                    else if (name == "LastSeen") id = SLOT_PAPER_LAST_SEEN;
                }
                if (id != SLOT_COUNT) {
                    const auto wanted = id == SLOT_BUKKIT_LAST_NAME ? MC_NBT_STRING : MC_NBT_LONG;
                    if (s->present[id] || child_type != wanted) {
                        s->identity_conflict = true;
                    } else {
                        s->offset[id] = cursor.pos();
                        s->type[id] = child_type;
                        s->present[id] = true;
                    }
                }
                if (!cursor.skip_payload(child_type, 2)) return false;
            }
            continue;
        }
        if (!cursor.skip_payload(static_cast<int>(type), 1)) {
            return false;
        }
    }
}

// ============================================================================
//  NBT 树 → 档案字段
// ============================================================================
// fix-reconnect-state：vanilla PlayerInventory 的 Inventory.Slot 号 ↔ 本地槽序。
//   vanilla：0..8 hotbar、9..35 main、100..103 装备（100=脚/靴、101=腿、102=胸、103=头）、
//            -106 offhand；本运行时 PlayerInventoryImpl：0..8、9..35、36..39、40。
int pd_inventory_local_slot(int nbt_slot) {
    if (nbt_slot >= 0 && nbt_slot <= 35) {
        return nbt_slot;  // hotbar 0..8 + main 9..35（两段连续，vanilla 与本地同号）
    }
    if (nbt_slot >= 100 && nbt_slot <= 103) {
        return 36 + (nbt_slot - 100);  // 100 脚→36 靴、101 腿→37、102 胸→38、103 头→39
    }
    if (nbt_slot == -106) {
        return 40;  // offhand
    }
    return -1;  // 未知/自定义槽号（不猜测映射）
}

// 本地槽序 → vanilla Inventory.Slot 号（写回 Inventory 列表用）。
int pd_inventory_nbt_slot(int local_slot) {
    if (local_slot >= 0 && local_slot <= 35) {
        return local_slot;
    }
    if (local_slot >= 36 && local_slot <= 39) {
        return 100 + (local_slot - 36);
    }
    if (local_slot == 40) {
        return -106;
    }
    return -1;
}

bool read_bool_field(const mc_nbt_tag* root, const char* name, double& out) {
    const mc_nbt_tag* tag = mc_nbt_find(const_cast<mc_nbt_tag*>(root), name);
    if (tag == nullptr) {
        return false;
    }
    out = mc_nbt_get_double(tag, 0.0);
    return mc_nbt_type(tag) == MC_NBT_DOUBLE || mc_nbt_type(tag) == MC_NBT_FLOAT;
}

bool read_int_field(const mc_nbt_tag* root, const char* name, std::int64_t& out) {
    const mc_nbt_tag* tag = mc_nbt_find(const_cast<mc_nbt_tag*>(root), name);
    if (tag == nullptr) {
        return false;
    }
    const int type = mc_nbt_type(tag);
    if (type != MC_NBT_BYTE && type != MC_NBT_SHORT && type != MC_NBT_INT &&
        type != MC_NBT_LONG) {
        return false;
    }
    out = mc_nbt_get_int(tag, 0);
    return true;
}

bool read_double_field(const mc_nbt_tag* root, const char* name, double& out) {
    return read_bool_field(root, name, out);
}

bool read_string_field(const mc_nbt_tag* root, const char* name, std::string& out) {
    const mc_nbt_tag* tag = mc_nbt_find(const_cast<mc_nbt_tag*>(root), name);
    if (tag == nullptr || mc_nbt_type(tag) != MC_NBT_STRING) {
        return false;
    }
    const char* text = mc_nbt_get_string(tag);
    if (text == nullptr) {
        return false;
    }
    out = text;
    return true;
}

constexpr const char* kPointDimensions[] = {
    "minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"
};

int point_dimension(std::string_view name) {
    for (int i = 0; i < 3; ++i) {
        if (name == kPointDimensions[i] || name == kPointDimensions[i] + 10) return i;
    }
    if (name == "world") return 0;
    if (name == "world_nether") return 1;
    if (name == "world_the_end") return 2;
    return -1;
}

bool valid_point(const mc_pd_point& point) {
    return point.dimension >= 0 && point.dimension < 3 &&
           point.pos[0] >= -30000000 && point.pos[0] < 30000000 &&
           point.pos[2] >= -30000000 && point.pos[2] < 30000000 &&
           point.pos[1] >= -2048 && point.pos[1] <= 2048 &&
           std::isfinite(point.yaw) && std::isfinite(point.pitch) &&
           (point.forced == 0 || point.forced == 1);
}

mc_pd_point read_point(mc_nbt_tag* root, bool death) {
    mc_pd_point invalid{};
    invalid.dimension = -1;
    mc_pd_point result{};
    std::string world;
    double yaw = 0.0, pitch = 0.0;
    std::int64_t forced = 0;
    if (auto* point = mc_nbt_find(root, death ? "LastDeathLocation" : "respawn")) {
        if (mc_nbt_type(point) != MC_NBT_COMPOUND ||
            !read_string_field(point, "dimension", world)) return invalid;
        auto* pos = mc_nbt_find(point, "pos");
        if (!pos || mc_nbt_type(pos) != MC_NBT_INT_ARRAY || mc_nbt_array_len(pos) != 3) return invalid;
        for (int i = 0; i < 3; ++i) {
            result.pos[i] = static_cast<std::int32_t>(mc_nbt_array_at(pos, i, 0));
        }
        if (!death) {
            if (!read_double_field(point, "yaw", yaw)) read_double_field(point, "angle", yaw);
            read_double_field(point, "pitch", pitch);
            read_int_field(point, "forced", forced);
        }
    } else if (!death) {
        // 1.21.4 and older, including the Bukkit SpawnWorld variant.
        constexpr const char* coords[] = {"SpawnX", "SpawnY", "SpawnZ"};
        for (int i = 0; i < 3; ++i) {
            std::int64_t value = 0;
            if (!read_int_field(root, coords[i], value) || value < INT32_MIN || value > INT32_MAX) {
                return invalid;
            }
            result.pos[i] = static_cast<std::int32_t>(value);
        }
        if (!read_string_field(root, "SpawnDimension", world) &&
            !read_string_field(root, "SpawnWorld", world)) world = kPointDimensions[0];
        read_double_field(root, "SpawnAngle", yaw);
        read_int_field(root, "SpawnForced", forced);
    } else return invalid;
    if (forced != 0 && forced != 1) return invalid;
    result.dimension = point_dimension(world);
    result.forced = static_cast<std::int32_t>(forced);
    result.yaw = static_cast<float>(yaw);
    result.pitch = static_cast<float>(pitch);
    return valid_point(result) ? result : invalid;
}

bool same_point(const mc_pd_point& a, const mc_pd_point& b) {
    return a.dimension == b.dimension && (a.dimension < 0 ||
           (a.yaw == b.yaw && a.pitch == b.pitch && a.forced == b.forced &&
            a.pos[0] == b.pos[0] && a.pos[1] == b.pos[1] && a.pos[2] == b.pos[2]));
}

void fill_profile_from_tree(const mc_nbt_tag* root, mc_player_profile& out) {
    if (root == nullptr) {
        return;
    }
    out.tag_count = static_cast<std::int32_t>(mc_nbt_count(root));

    mc_nbt_tag* pos = mc_nbt_find(const_cast<mc_nbt_tag*>(root), "Pos");
    if (pos != nullptr && mc_nbt_type(pos) == MC_NBT_LIST && mc_nbt_count(pos) >= 3) {
        out.has_pos = 1;
        for (int i = 0; i < 3; ++i) {
            out.pos[i] = mc_nbt_get_double(mc_nbt_at(pos, static_cast<std::size_t>(i)), 0.0);
        }
    }
    mc_nbt_tag* rot = mc_nbt_find(const_cast<mc_nbt_tag*>(root), "Rotation");
    if (rot != nullptr && mc_nbt_type(rot) == MC_NBT_LIST && mc_nbt_count(rot) >= 2) {
        out.has_rotation = 1;
        for (int i = 0; i < 2; ++i) {
            out.rotation[i] =
                mc_nbt_get_double(mc_nbt_at(rot, static_cast<std::size_t>(i)), 0.0);
        }
    }
    out.has_health = read_double_field(root, "Health", out.health) ? 1 : 0;
    {
        std::int64_t value = 0;
        if (read_int_field(root, "foodLevel", value)) {
            out.has_food_level = 1;
            out.food_level = static_cast<int>(value);
        }
        if (read_double_field(root, "foodSaturationLevel", out.food_saturation)) {
            out.has_food_saturation = 1;
        }
        if (read_int_field(root, "XpLevel", value)) {
            out.has_xp_level = 1;
            out.xp_level = static_cast<int>(value);
        }
        if (read_double_field(root, "XpP", out.xp_p)) {
            out.has_xp_p = 1;
        }
        if (read_int_field(root, "XpTotal", value)) {
            out.has_xp_total = 1;
            out.xp_total = static_cast<int>(value);
        }
        if (read_int_field(root, "playerGameType", value)) {
            out.has_game_type = 1;
            out.game_type = static_cast<int>(value);
        }
    }
    {
        std::string dimension;
        if (read_string_field(root, "Dimension", dimension)) {
            const auto id = point_dimension(dimension);
            if (id >= 0) {
                out.has_dimension = 1;
                out.dimension_id = id;
            }
        }
    }
    {
        std::int64_t x = 0;
        std::int64_t y = 0;
        std::int64_t z = 0;
        std::string world;
        const bool have_pos =
            read_int_field(root, "SpawnX", x) && read_int_field(root, "SpawnY", y) &&
            read_int_field(root, "SpawnZ", z) && read_string_field(root, "SpawnWorld", world);
        if (have_pos) {
            out.has_spawn = 1;
            out.spawn[0] = static_cast<int>(x);
            out.spawn[1] = static_cast<int>(y);
            out.spawn[2] = static_cast<int>(z);
            copy_cstr(out.spawn_world, sizeof(out.spawn_world), world);
        }
    }
    {
        mc_nbt_tag* bukkit = mc_nbt_find(const_cast<mc_nbt_tag*>(root), "bukkit");
        if (bukkit != nullptr && mc_nbt_type(bukkit) == MC_NBT_COMPOUND) {
            std::int64_t value = 0;
            if (read_int_field(bukkit, "firstPlayed", value)) {
                out.has_first_played = 1;
                out.first_played_ms = value;
            }
            if (read_int_field(bukkit, "lastPlayed", value)) {
                out.has_last_played = 1;
                out.last_played_ms = value;
            }
            std::string name;
            if (read_string_field(bukkit, "lastKnownName", name)) {
                out.has_name = 1;
                copy_cstr(out.name, sizeof(out.name), name);
            }
        }
        mc_nbt_tag* paper = mc_nbt_find(const_cast<mc_nbt_tag*>(root), "Paper");
        if (paper != nullptr && mc_nbt_type(paper) == MC_NBT_COMPOUND) {
            std::int64_t value = 0;
            if (read_int_field(paper, "LastLogin", value)) {
                out.has_last_login = 1;
                out.last_login_ms = value;
            }
            if (read_int_field(paper, "LastSeen", value)) {
                out.has_last_seen = 1;
                out.last_seen_ms = value;
            }
        }
    }
    // fix-reconnect-state（A3）：Inventory（vanilla 槽号 → 本地槽序归并）。
    mc_nbt_tag* inv = mc_nbt_find(const_cast<mc_nbt_tag*>(root), "Inventory");
    if (inv != nullptr && mc_nbt_type(inv) == MC_NBT_LIST) {
        out.has_inventory = 1;
        out.inventory_count = 0;
        const std::size_t n = mc_nbt_count(inv);
        for (std::size_t i = 0; i < n; ++i) {
            mc_nbt_tag* entry = mc_nbt_at(inv, i);
            if (entry == nullptr || mc_nbt_type(entry) != MC_NBT_COMPOUND) {
                continue;
            }
            std::int64_t slot = 0;
            std::int64_t count = 0;
            std::string id;
            if (!read_int_field(entry, "Slot", slot) ||
                !read_string_field(entry, "id", id) || id.empty() ||
                !read_int_field(entry, "count", count) || count <= 0) {
                continue;  // 非法/空条目：跳过并保留原 NBT（写回时不同步该条目）
            }
            const int local = pd_inventory_local_slot(static_cast<int>(slot));
            if (local < 0) {
                continue;  // 未知槽号（mod 自定义槽）：跳过，不猜测映射
            }
            int existing = -1;
            for (int k = 0; k < out.inventory_count; ++k) {
                if (out.inventory[k].local_slot == local) {
                    existing = k;
                    break;
                }
            }
            if (existing < 0) {
                if (out.inventory_count >= MC_PD_INVENTORY_SLOTS) {
                    continue;  // 超出本地槽数（损坏档案）：保留前 41 条
                }
                existing = out.inventory_count++;
            }
            mc_pd_item& item = out.inventory[existing];
            item.local_slot = local;
            item.count = (count > 127) ? 127 : static_cast<int>(count);
            copy_cstr(item.item_id, sizeof(item.item_id), id);
        }
    }
    // fix-reconnect-state（A4）：SelectedItemSlot（hotbar 0..8）。
    {
        std::int64_t value = 0;
        if (read_int_field(root, "SelectedItemSlot", value)) {
            out.has_selected_item_slot = 1;
            out.selected_item_slot =
                (value >= 0 && value <= 8) ? static_cast<int>(value) : 0;
        }
    }
}

// 完整读档：文件 → 解压 → NBT 校验 → 档案 + 可选原始字节/slots。
int load_profile_file(const std::string& path, mc_player_profile& out,
                      std::vector<std::uint8_t>* out_raw, Slots* out_slots,
                      mc_pd_points* points = nullptr) {
    std::memset(&out, 0, sizeof(out));
    std::vector<std::uint8_t> compressed;
    std::string err;
    const ReadStatus st = read_binary_file(path, compressed, err);
    if (st == ReadStatus::kMissing) {
        return 1;  // 文件不存在（调用方按"新玩家"处理）
    }
    if (st == ReadStatus::kError) {
        std::memset(&out, 0, sizeof(out));
        std::snprintf(out.error, sizeof(out.error), "%s", err.c_str());
        return MC_PD_ERR_IO;
    }
    std::vector<std::uint8_t> raw;
    if (!mc_nbt::gzip_decompress(compressed.data(), compressed.size(), raw, err)) {
        std::memset(&out, 0, sizeof(out));
        std::snprintf(out.error, sizeof(out.error), "gzip: %s", err.c_str());
        return MC_PD_ERR_GZIP;
    }
    // 防御 gzip 炸弹：统一解压助手不带尺寸上限，这里保留本模块原有的 64 MiB 上限。
    if (raw.size() > kMaxNbtBytes) {
        std::memset(&out, 0, sizeof(out));
        std::snprintf(out.error, sizeof(out.error), "解压后 NBT 过大（>64 MiB）");
        return MC_PD_ERR_GZIP;
    }
    mc_nbt_tag* root = mc_nbt_parse(raw.data(), raw.size());
    if (root == nullptr) {
        std::memset(&out, 0, sizeof(out));
        std::snprintf(out.error, sizeof(out.error), "NBT: 解压后 %zu 字节不是合法 NBT 树",
                      raw.size());
        return MC_PD_ERR_NBT;
    }
    out.valid = 1;
    fill_profile_from_tree(root, out);
    if (points) {
        points->respawn = read_point(root, false);
        points->last_death = read_point(root, true);
    }
    mc_nbt_free(root);

    if (out_slots != nullptr) {
        if (!scan_known_slots(raw.data(), raw.size(), *out_slots)) {
            std::memset(&out, 0, sizeof(out));
            std::snprintf(out.error, sizeof(out.error), "NBT: 已知字段扫描失败");
            return MC_PD_ERR_NBT;
        }
    }
    out.nbt_bytes = static_cast<std::int64_t>(raw.size());
    out.file_size = static_cast<std::int64_t>(compressed.size());
    out.file_mtime_ms = file_mtime_ms(path);
    if (out_raw != nullptr) {
        *out_raw = std::move(raw);
    }
    return MC_PD_OK;
}

// ============================================================================
//  新玩家：生成 vanilla 兼容的最小 .dat
//
//  构造 / 序列化全部委托 bridge/nbt.{h,cpp}（唯一权威 NBT 实现）；本文件不再
//  自带 NbtWriter（此前是同一 wire 格式的第二套写栈）。
// ============================================================================
namespace {

// 局部所有权守卫。
struct NbtGuard {
    mc_nbt_tag* t = nullptr;
    explicit NbtGuard(mc_nbt_tag* p) : t(p) {}
    NbtGuard(const NbtGuard&) = delete;
    NbtGuard& operator=(const NbtGuard&) = delete;
    ~NbtGuard() {
        if (t != nullptr) {
            mc_nbt_free(t);
        }
    }
    mc_nbt_tag* release() {
        mc_nbt_tag* p = t;
        t = nullptr;
        return p;
    }
};

// 追加子项；失败释放 child 并返回 false。
bool nbt_child(mc_nbt_tag* parent, mc_nbt_tag* child) {
    if (parent == nullptr || child == nullptr) {
        mc_nbt_free(child);
        return false;
    }
    if (!mc_nbt_append(parent, child)) {
        mc_nbt_free(child);
        return false;
    }
    return true;
}

using InventoryPayload = std::vector<std::uint8_t>;
using InventoryPayloads = std::array<InventoryPayload, MC_PD_INVENTORY_SLOTS>;
constexpr std::size_t kPayloadHeaderSize = 3;

struct Metabolism {
    float exhaustion = 0;
    std::int32_t timer = 0;
};

bool build_new_player_nbt(const mc_player_profile& profile, std::vector<std::uint8_t>& nbt,
                          std::string& err, const Metabolism* food, int cooldown) {
    NbtGuard root(mc_nbt_new_compound(nullptr));
    if (root.t == nullptr) {
        err = "内存不足（新玩家 NBT 模板）";
        return false;
    }
    auto need = [&](mc_nbt_tag* child) -> bool {
        if (!nbt_child(root.t, child)) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        return true;
    };

    // DataVersion
    if (!need(mc_nbt_new_int("DataVersion", 4671))) {
        return false;
    }
    // Pos（List<Double>[3]）
    {
        NbtGuard list(mc_nbt_new_list("Pos", MC_NBT_DOUBLE));
        if (list.t == nullptr) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        for (int i = 0; i < 3; ++i) {
            if (!nbt_child(list.t, mc_nbt_new_double(nullptr, profile.pos[i]))) {
                err = "构造新玩家 NBT 失败（内存不足）";
                return false;
            }
        }
        if (!need(list.release())) {
            return false;
        }
    }
    // Motion（List<Double>[3]，全 0）
    {
        NbtGuard list(mc_nbt_new_list("Motion", MC_NBT_DOUBLE));
        if (list.t == nullptr) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        for (int i = 0; i < 3; ++i) {
            if (!nbt_child(list.t, mc_nbt_new_double(nullptr, 0.0))) {
                err = "构造新玩家 NBT 失败（内存不足）";
                return false;
            }
        }
        if (!need(list.release())) {
            return false;
        }
    }
    // Rotation（List<Float>[2]）
    {
        NbtGuard list(mc_nbt_new_list("Rotation", MC_NBT_FLOAT));
        if (list.t == nullptr) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        for (int i = 0; i < 2; ++i) {
            if (!nbt_child(list.t,
                           mc_nbt_new_float(nullptr,
                                            static_cast<float>(profile.rotation[i])))) {
                err = "构造新玩家 NBT 失败（内存不足）";
                return false;
            }
        }
        if (!need(list.release())) {
            return false;
        }
    }
    // Health / 饥饿 / 经验
    // Zero is a valid health (dead at disconnect), food level and saturation.
    if (!need(mc_nbt_new_double("Health", profile.has_health ? profile.health : 20.0)) ||
        !need(mc_nbt_new_int("foodLevel", profile.has_food_level ? profile.food_level : 20)) ||
        !need(mc_nbt_new_float("foodSaturationLevel", profile.has_food_saturation
                ? static_cast<float>(profile.food_saturation) : 5.0f)) ||
        !need(mc_nbt_new_float("foodExhaustionLevel", food ? food->exhaustion : 0.f)) ||
        !need(mc_nbt_new_int("foodTickTimer", food ? food->timer : 0)) ||
        (cooldown>=0 && !need(mc_nbt_new_int("PortalCooldown",cooldown))) ||
        !need(mc_nbt_new_int("XpLevel", profile.xp_level)) ||
        !need(mc_nbt_new_float("XpP", static_cast<float>(profile.xp_p))) ||
        !need(mc_nbt_new_int("XpTotal", profile.xp_total)) ||
        !need(mc_nbt_new_int("XpSeed", 0))) {
        return false;
    }
    // 基础状态
    if (!need(mc_nbt_new_short("Air", 300)) || !need(mc_nbt_new_byte("OnGround", 0)) ||
        !need(mc_nbt_new_int("playerGameType", profile.game_type))) {
        return false;
    }
    if (!need(mc_nbt_new_string(
            "Dimension",
            profile.dimension_id == 1
                ? "minecraft:the_nether"
                : (profile.dimension_id == 2 ? "minecraft:the_end" : "minecraft:overworld")))) {
        return false;
    }
    // 背包（fix-reconnect-state：新玩家首档也写入会话里的真实背包条目，
    // 否则"拾取后第一次退服（无旧档）"会把物品丢在内存里）。
    {
        NbtGuard inv(mc_nbt_new_list("Inventory", MC_NBT_COMPOUND));
        if (inv.t == nullptr) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        if (profile.has_inventory) {
            for (int i = 0; i < profile.inventory_count; ++i) {
                const mc_pd_item& item = profile.inventory[i];
                const int nbt_slot = pd_inventory_nbt_slot(item.local_slot);
                if (nbt_slot < 0 || item.count <= 0 || item.item_id[0] == '\0') {
                    continue;
                }
                NbtGuard entry(mc_nbt_new_compound(nullptr));
                if (entry.t == nullptr) {
                    err = "构造新玩家 NBT 失败（内存不足）";
                    return false;
                }
                if (!nbt_child(entry.t, mc_nbt_new_byte("Slot", static_cast<int8_t>(nbt_slot))) ||
                    !nbt_child(entry.t, mc_nbt_new_string("id", item.item_id)) ||
                    !nbt_child(entry.t, mc_nbt_new_int("count", item.count))) {
                    err = "构造新玩家 NBT 失败（内存不足）";
                    return false;
                }
                if (!nbt_child(inv.t, entry.release())) {
                    err = "构造新玩家 NBT 失败（内存不足）";
                    return false;
                }
            }
        }
        if (!need(inv.release())) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
    }
    if (!need(mc_nbt_new_list("EnderItems", MC_NBT_COMPOUND)) ||
        !need(mc_nbt_new_int(
            "SelectedItemSlot",
            profile.has_selected_item_slot ? profile.selected_item_slot : 0))) {
        return false;
    }
    // UUID（IntArray[4]）
    {
        std::int32_t parts[4] = {0, 0, 0, 0};
        std::uint8_t raw_uuid[16] = {};
        if (mc_bans_uuid_parse(profile.uuid, raw_uuid) == 0) {
            std::memset(raw_uuid, 0, sizeof(raw_uuid));
        }
        for (int i = 0; i < 4; ++i) {
            const std::uint32_t part =
                (static_cast<std::uint32_t>(raw_uuid[i * 4]) << 24) |
                (static_cast<std::uint32_t>(raw_uuid[i * 4 + 1]) << 16) |
                (static_cast<std::uint32_t>(raw_uuid[i * 4 + 2]) << 8) |
                static_cast<std::uint32_t>(raw_uuid[i * 4 + 3]);
            parts[i] = static_cast<std::int32_t>(part);
        }
        if (!need(mc_nbt_new_int_array("UUID", parts, 4))) {
            return false;
        }
    }
    // bukkit（首末登录/名字）
    {
        NbtGuard bukkit(mc_nbt_new_compound("bukkit"));
        if (bukkit.t == nullptr) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        if (!nbt_child(bukkit.t,
                       mc_nbt_new_long("firstPlayed", profile.first_played_ms)) ||
            !nbt_child(bukkit.t,
                       mc_nbt_new_long("lastPlayed", profile.last_played_ms)) ||
            !nbt_child(bukkit.t,
                       mc_nbt_new_string("lastKnownName", profile.name))) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        if (!need(bukkit.release())) {
            return false;
        }
    }
    // Paper（LastLogin/LastSeen）
    {
        NbtGuard paper(mc_nbt_new_compound("Paper"));
        if (paper.t == nullptr) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        if (!nbt_child(paper.t, mc_nbt_new_long("LastLogin", profile.last_login_ms)) ||
            !nbt_child(paper.t, mc_nbt_new_long("LastSeen", profile.last_seen_ms))) {
            err = "构造新玩家 NBT 失败（内存不足）";
            return false;
        }
        if (!need(paper.release())) {
            return false;
        }
    }
    // Spigot（vanilla 真实字段名是顶层 "Spigot.ticksLived"，不是嵌套 compound）
    if (!need(mc_nbt_new_int("Spigot.ticksLived", 0))) {
        return false;
    }
    if (!mc_nbt::serialize_to(root.t, nbt)) {
        err = "新玩家 NBT 序列化失败";
        return false;
    }
    return true;
}

}  // namespace

// ============================================================================
//  定点覆写（写回）
// ============================================================================
void patch_double(std::vector<std::uint8_t>& buf, const Slots& slots, SlotId slot,
                  double value) {
    if (!slots.present[slot] || slots.type[slot] != MC_NBT_DOUBLE ||
        slots.offset[slot] + 8U > buf.size()) {
        return;
    }
    std::uint64_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    write_be<std::uint64_t>(buf.data() + slots.offset[slot], bits);
}

void patch_float(std::vector<std::uint8_t>& buf, const Slots& slots, SlotId slot,
                 float value) {
    if (!slots.present[slot] || slots.type[slot] != MC_NBT_FLOAT ||
        slots.offset[slot] + 4U > buf.size()) {
        return;
    }
    std::uint32_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    write_be<std::uint32_t>(buf.data() + slots.offset[slot], bits);
}

void patch_i32(std::vector<std::uint8_t>& buf, const Slots& slots, SlotId slot,
               std::int32_t value) {
    if (!slots.present[slot] || slots.type[slot] != MC_NBT_INT ||
        slots.offset[slot] + 4U > buf.size()) {
        return;
    }
    write_be<std::uint32_t>(buf.data() + slots.offset[slot],
                            static_cast<std::uint32_t>(value));
}

void patch_i64(std::vector<std::uint8_t>& buf, const Slots& slots, SlotId slot,
               std::int64_t value) {
    if (!slots.present[slot] || slots.type[slot] != MC_NBT_LONG ||
        slots.offset[slot] + 8U > buf.size()) {
        return;
    }
    write_be<std::uint64_t>(buf.data() + slots.offset[slot],
                            static_cast<std::uint64_t>(value));
}

void patch_string_same_size(std::vector<std::uint8_t>& buf, const Slots& slots, SlotId slot,
                            const std::string& value) {
    if (!slots.present[slot] || slots.type[slot] != MC_NBT_STRING ||
        slots.offset[slot] + 2U > buf.size()) {
        return;
    }
    const std::size_t off = slots.offset[slot];
    const std::uint16_t old_len = read_be<std::uint16_t>(buf.data() + off);
    if (old_len != value.size() || off + 2U + old_len > buf.size()) {
        return;  // 长度变化会移动后续字节：跳过（字段保留原值，不破坏结构）
    }
    if (!value.empty()) {
        std::memcpy(buf.data() + off + 2U, value.data(), value.size());
    }
}

void apply_profile_patches(std::vector<std::uint8_t>& buf, const Slots& slots,
                           const mc_player_profile& profile) {
    if (profile.has_pos) {
        patch_double(buf, slots, SLOT_POS0, profile.pos[0]);
        patch_double(buf, slots, SLOT_POS1, profile.pos[1]);
        patch_double(buf, slots, SLOT_POS2, profile.pos[2]);
    }
    if (profile.has_rotation) {
        patch_float(buf, slots, SLOT_ROT0, static_cast<float>(profile.rotation[0]));
        patch_float(buf, slots, SLOT_ROT1, static_cast<float>(profile.rotation[1]));
    }
    if (profile.has_health) {
        // 真实 Paper 存档的 Health 是 TAG_Float（vanilla Player 的 Health 为 float），
        // 而老存档/合成档可能是 TAG_Double；按槽位实际类型选择同宽覆写，
        // 否则 patch_double 会静默跳过 → 写回后校验报 "Health 回读不一致"。
        if (slots.present[SLOT_HEALTH] && slots.type[SLOT_HEALTH] == MC_NBT_FLOAT) {
            patch_float(buf, slots, SLOT_HEALTH, static_cast<float>(profile.health));
        } else {
            patch_double(buf, slots, SLOT_HEALTH, profile.health);
        }
    }
    if (profile.has_food_level) {
        patch_i32(buf, slots, SLOT_FOOD, profile.food_level);
    }
    if (profile.has_food_saturation) {
        patch_float(buf, slots, SLOT_FOOD_SAT, static_cast<float>(profile.food_saturation));
    }
    if (profile.has_xp_level) {
        patch_i32(buf, slots, SLOT_XP_LEVEL, profile.xp_level);
    }
    if (profile.has_xp_p) {
        patch_float(buf, slots, SLOT_XP_P, static_cast<float>(profile.xp_p));
    }
    if (profile.has_xp_total) {
        patch_i32(buf, slots, SLOT_XP_TOTAL, profile.xp_total);
    }
    if (profile.has_game_type) {
        patch_i32(buf, slots, SLOT_GAME_TYPE, profile.game_type);
    }
    if (profile.has_first_played) {
        patch_i64(buf, slots, SLOT_BUKKIT_FIRST_PLAYED, profile.first_played_ms);
    }
    if (profile.has_last_played) {
        patch_i64(buf, slots, SLOT_BUKKIT_LAST_PLAYED, profile.last_played_ms);
    }
    if (profile.has_last_login) {
        patch_i64(buf, slots, SLOT_PAPER_LAST_LOGIN, profile.last_login_ms);
    }
    if (profile.has_last_seen) {
        patch_i64(buf, slots, SLOT_PAPER_LAST_SEEN, profile.last_seen_ms);
    }
    if (profile.has_spawn) {
        patch_i32(buf, slots, SLOT_SPAWN_X, profile.spawn[0]);
        patch_i32(buf, slots, SLOT_SPAWN_Y, profile.spawn[1]);
        patch_i32(buf, slots, SLOT_SPAWN_Z, profile.spawn[2]);
        patch_string_same_size(buf, slots, SLOT_SPAWN_WORLD, profile.spawn_world);
    }
    // fix-reconnect-state（A4）：SelectedItemSlot（hotbar 选择）原地同宽覆写。
    if (profile.has_selected_item_slot) {
        patch_i32(buf, slots, SLOT_SELECTED_ITEM, profile.selected_item_slot);
    }
}

// ---------------------------------------------------------------------------
//  fix-reconnect-state（A3）：Inventory 列表的字节级替换
//
//  Inventory 是变长 List<Compound>，无法像标量那样在原地按同宽覆写。这里**只重建
//  这一个 tag 的线缆字节**（type + name + List 载荷），其余字节（EnderItems、未知
//  标签、bukkit/Paper compound…）逐字节原样保留，与"外科手术式写回"同一思路。
//
//  条目内容与读入基线完全一致时走**零改动快路径**（根本不重写该 tag），因此
//  "没动背包的连接退服"不会改动任何字节；只有真实变化（创造槽写入/拾取）才重写。
//  同槽且物品 id 与读入基线一致时复制整个原始条目，只在必要时覆写 count 的载荷。
//  槽号未知或无法投影到 mc_pd_item 的条目也保留。旧接口写入新槽/替换物品时只编码
//  公开字段；权威快照使用调用方提供的完整 payload，同槽同 id 同 payload 时复用原条目。
// ---------------------------------------------------------------------------
void append_nbt_u16(std::vector<std::uint8_t>& out, std::uint16_t value) {
    out.push_back(static_cast<std::uint8_t>((value >> 8U) & 0xFFU));
    out.push_back(static_cast<std::uint8_t>(value & 0xFFU));
}

void append_nbt_i32(std::vector<std::uint8_t>& out, std::int32_t value) {
    const std::uint32_t v = static_cast<std::uint32_t>(value);
    out.push_back(static_cast<std::uint8_t>((v >> 24U) & 0xFFU));
    out.push_back(static_cast<std::uint8_t>((v >> 16U) & 0xFFU));
    out.push_back(static_cast<std::uint8_t>((v >> 8U) & 0xFFU));
    out.push_back(static_cast<std::uint8_t>(v & 0xFFU));
}

void append_nbt_string_payload(std::vector<std::uint8_t>& out, const std::string& value) {
    append_nbt_u16(out, static_cast<std::uint16_t>(value.size()));
    out.insert(out.end(), value.begin(), value.end());
}

// Rewrite just the fields that a live player changed. Preserve unrelated root
// tags, trailing bytes and unknown plugin children inside both point compounds.
// Fixed-size fields are patched in place. Apply resizes in descending
// offset order so every edit still uses the original byte offsets. Unowned
// children of bukkit/Paper, mod tags and trailing data stay byte-identical.
bool patch_profile_metadata(std::vector<std::uint8_t>& nbt, const Slots& slots,
                            const mc_player_profile& profile, std::int32_t& tag_count,
                            std::vector<std::uint8_t>& additions, bool& resized) {
    using Bytes = std::vector<std::uint8_t>;
    struct Edit { std::size_t pos, length; Bytes bytes; };
    if (slots.identity_conflict || (profile.has_dimension &&
        (profile.dimension_id < 0 || profile.dimension_id > 2))) return false;
    std::vector<Edit> edits;
    const auto string_field = [&](Bytes& out, SlotId id, const char* name, const char* value) {
        if (!slots.present[id]) {
            out.push_back(MC_NBT_STRING);
            append_nbt_string_payload(out, name);
            append_nbt_string_payload(out, value);
            return;
        }
        const auto off = slots.offset[id];
        const auto old_size = read_be<std::uint16_t>(nbt.data() + off);
        const auto size = std::strlen(value);
        if (size == old_size) {
            std::memcpy(nbt.data() + off + 2, value, size);
        } else {
            auto& edit = edits.emplace_back(Edit{off, 2U + old_size, {}});
            append_nbt_string_payload(edit.bytes, value);
        }
    };
    if (profile.has_dimension) {
        string_field(additions, SLOT_DIMENSION, "Dimension", kPointDimensions[profile.dimension_id]);
        if (!slots.present[SLOT_DIMENSION]) ++tag_count;
    }
    const auto timestamp = [&](Bytes& out, SlotId id, const char* name, std::int64_t value) {
        if (slots.present[id]) return;
        out.push_back(MC_NBT_LONG);
        append_nbt_string_payload(out, name);
        const auto offset = out.size();
        out.resize(offset + 8);
        write_be<std::int64_t>(out.data() + offset, value);
    };
    const auto group = [&](std::size_t end, const char* name, Bytes& out) {
        if (out.empty()) return;
        if (end) edits.push_back({end, 0, std::move(out)});
        else {
            additions.push_back(MC_NBT_COMPOUND);
            append_nbt_string_payload(additions, name);
            additions.insert(additions.end(), out.begin(), out.end());
            additions.push_back(MC_NBT_END);
            ++tag_count;
        }
    };
    Bytes bukkit, paper;
    if (profile.has_name) string_field(bukkit, SLOT_BUKKIT_LAST_NAME, "lastKnownName", profile.name);
    if (profile.has_first_played) timestamp(bukkit, SLOT_BUKKIT_FIRST_PLAYED, "firstPlayed", profile.first_played_ms);
    if (profile.has_last_played) timestamp(bukkit, SLOT_BUKKIT_LAST_PLAYED, "lastPlayed", profile.last_played_ms);
    if (profile.has_last_login) timestamp(paper, SLOT_PAPER_LAST_LOGIN, "LastLogin", profile.last_login_ms);
    if (profile.has_last_seen) timestamp(paper, SLOT_PAPER_LAST_SEEN, "LastSeen", profile.last_seen_ms);
    group(slots.bukkit_end, "bukkit", bukkit);
    group(slots.paper_end, "Paper", paper);
    resized = !edits.empty();
    if (!resized) return true;
    std::sort(edits.begin(), edits.end(), [](const Edit& a, const Edit& b) { return a.pos > b.pos; });
    for (const auto& edit : edits) {
        if (edit.pos + edit.length > nbt.size() ||
            nbt.size() - edit.length + edit.bytes.size() > kMaxNbtBytes) return false;
        nbt.erase(nbt.begin() + edit.pos, nbt.begin() + edit.pos + edit.length);
        nbt.insert(nbt.begin() + edit.pos, edit.bytes.begin(), edit.bytes.end());
    }
    return true;
}

bool patch_points(std::vector<std::uint8_t>& nbt, const mc_pd_points& points,
                  std::int32_t& expected_tag_count) {
    NbtScan scan(nbt.data(), nbt.size());
    std::uint8_t type = 0;
    if (!scan.u8(type) || type != MC_NBT_COMPOUND || !scan.skip_string()) return false;
    std::vector<std::uint8_t> output;
    output.reserve(nbt.size() + 192);
    std::size_t kept = 0;
    bool written[2] = {};
    const auto field = [&](std::uint8_t tag_type, const char* name) {
        output.push_back(tag_type);
        append_nbt_string_payload(output, name);
    };
    const auto angle = [&](const char* name, float value) {
        field(MC_NBT_FLOAT, name);
        std::int32_t bits = 0;
        std::memcpy(&bits, &value, sizeof(bits));
        append_nbt_i32(output, bits);
    };
    const auto write = [&](int index, bool merge) {
        const auto& point = index == 0 ? points.respawn : points.last_death;
        if (point.dimension == -1) return true;
        if (!valid_point(point)) return false;
        field(MC_NBT_COMPOUND, index == 0 ? "respawn" : "LastDeathLocation");
        bool legacy_angle = false;
        if (merge) {
            for (;;) {
                const auto start = scan.pos();
                std::uint8_t child = 0;
                if (!scan.u8(child)) return false;
                if (child == MC_NBT_END) break;
                std::string_view name;
                if (!scan.read_name(name) || !scan.skip_payload(child, 2)) return false;
                if (name == "dimension" || name == "pos") continue;
                if (index == 0) {
                    if (name == "angle") legacy_angle = true;
                    if (name == "yaw" || name == "pitch" || name == "forced" || name == "angle") continue;
                }
                output.insert(output.end(), nbt.begin() + start, nbt.begin() + scan.pos());
            }
        }
        field(MC_NBT_STRING, "dimension");
        append_nbt_string_payload(output, kPointDimensions[point.dimension]);
        field(MC_NBT_INT_ARRAY, "pos");
        append_nbt_i32(output, 3);
        for (auto coordinate : point.pos) append_nbt_i32(output, coordinate);
        if (index == 0) {
            angle("yaw", point.yaw);
            angle("pitch", point.pitch);
            if (legacy_angle) angle("angle", point.yaw);
            field(MC_NBT_BYTE, "forced");
            output.push_back(static_cast<std::uint8_t>(point.forced));
        }
        output.push_back(MC_NBT_END);
        ++expected_tag_count;
        return true;
    };
    for (;;) {
        const auto start = scan.pos();
        if (!scan.u8(type)) return false;
        if (type == MC_NBT_END) {
            output.insert(output.end(), nbt.begin() + kept, nbt.begin() + start);
            for (int i = 0; i < 2; ++i) {
                if ((points.changed & (1 << i)) && !written[i] && !write(i, false)) return false;
            }
            output.insert(output.end(), nbt.begin() + start, nbt.end());
            if (output.size() > kMaxNbtBytes) return false;
            nbt.swap(output);
            return true;
        }
        std::string_view name;
        if (!scan.read_name(name)) return false;
        int index = -1;
        if (name == "respawn" && (points.changed & 1)) index = 0;
        if (name == "LastDeathLocation" && (points.changed & 2)) index = 1;
        const bool legacy = (points.changed & 1) &&
                (name == "SpawnX" || name == "SpawnY" || name == "SpawnZ" ||
                 name == "SpawnDimension" || name == "SpawnAngle" ||
                 name == "SpawnWorld" || name == "SpawnForced");
        if (index == -1 && !legacy) {
            if (!scan.skip_payload(type, 1)) return false;
            continue;
        }
        output.insert(output.end(), nbt.begin() + kept, nbt.begin() + start);
        --expected_tag_count;
        const bool merge = index != -1 && !written[index] && type == MC_NBT_COMPOUND &&
                (index == 0 ? points.respawn : points.last_death).dimension != -1;
        if (!merge && !scan.skip_payload(type, 1)) return false;
        if (index != -1 && !written[index]) {
            if (!write(index, merge)) return false;
            written[index] = true;
        }
        kept = scan.pos();
    }
}

bool inventory_core_field(std::string_view name) {
    return name == "Slot" || name == "id" || name == "count" || name == "Count";
}

// Validate the same wire format that is spliced into Inventory. Starting children at
// depth 3 reserves the two containing levels (Inventory list and item compound).
int validate_inventory_payload(const std::uint8_t* data, std::size_t size) {
    if (size <= kPayloadHeaderSize || data[0] != MC_NBT_COMPOUND || data[1] != 0 || data[2] != 0) {
        return MC_PD_ERR_NBT;
    }
    NbtScan scan(data, size);
    scan.skip_bytes(kPayloadHeaderSize);
    for (;;) {
        std::uint8_t type = MC_NBT_END;
        if (!scan.u8(type)) {
            return MC_PD_ERR_NBT;
        }
        if (type == MC_NBT_END) {
            return scan.pos() == size ? MC_PD_OK : MC_PD_ERR_NBT;
        }
        std::string_view name;
        if (!scan.read_name(name) || inventory_core_field(name) || !scan.skip_payload(type, 3, true)) {
            return MC_PD_ERR_NBT;
        }
    }
}

void append_inventory_entry(std::vector<std::uint8_t>& out, const mc_pd_item& item,
                            const InventoryPayload* payload) {
    out.push_back(static_cast<std::uint8_t>(MC_NBT_BYTE));
    append_nbt_string_payload(out, "Slot");
    out.push_back(static_cast<std::uint8_t>(pd_inventory_nbt_slot(item.local_slot)));
    out.push_back(static_cast<std::uint8_t>(MC_NBT_STRING));
    append_nbt_string_payload(out, "id");
    append_nbt_string_payload(out, item.item_id);
    out.push_back(static_cast<std::uint8_t>(MC_NBT_INT));
    append_nbt_string_payload(out, "count");
    append_nbt_i32(out, item.count);
    if (payload != nullptr && !payload->empty()) {
        // The payload terminator also terminates the Inventory list element.
        out.insert(out.end(), payload->begin() + kPayloadHeaderSize, payload->end());
    } else {
        out.push_back(MC_NBT_END);
    }
}

struct InventoryEntry {
    std::string_view id;
    std::int64_t count = 0;
    int local_slot = -1;
    std::size_t count_offset = 0;
    std::uint8_t count_type = MC_NBT_END;
    bool canonical_prototype = true;
};

bool scan_inventory_entry(NbtScan& cursor, const std::uint8_t* data, InventoryEntry& entry,
                          InventoryPayload* extras = nullptr) {
    bool slot_seen = false;
    bool id_seen = false;
    bool count_seen = false;
    for (;;) {
        const std::size_t start = cursor.pos();
        std::uint8_t type = MC_NBT_END;
        if (!cursor.u8(type)) {
            return false;
        }
        if (type == MC_NBT_END) {
            entry.canonical_prototype &= slot_seen && id_seen && count_seen &&
                                         entry.count > 0 && entry.count <= 127;
            if (entry.id.empty() || entry.count <= 0) {
                entry.local_slot = -1;  // 与 fill_profile_from_tree 一致，忽略不可投影的条目
            }
            if (extras != nullptr && !extras->empty()) {
                extras->push_back(MC_NBT_END);
            }
            return true;
        }
        std::string_view name;
        if (!cursor.read_name(name)) {
            return false;
        }
        const std::size_t payload = cursor.pos();
        if (!cursor.skip_payload(type, 3)) {
            return false;
        }
        if (extras != nullptr && !inventory_core_field(name)) {
            if (extras->empty()) {
                extras->assign({MC_NBT_COMPOUND, 0, 0});
            }
            // Copy the full named tag, preserving all types and raw values.
            extras->insert(extras->end(), data + start, data + cursor.pos());
        }
        if (!id_seen && name == "id") {
            id_seen = true;
            entry.canonical_prototype &= type == MC_NBT_STRING;
            if (type == MC_NBT_STRING) {
                const auto size = read_be<std::uint16_t>(data + payload);
                const std::string_view raw_id(reinterpret_cast<const char*>(data + payload + 2), size);
                // 查询接口只投影 NUL 之前、固定缓冲区可容纳的 id 字节。
                entry.id = raw_id.substr(0, std::min(raw_id.find('\0'),
                                                    std::size_t{MC_PD_ITEM_ID_CAP - 1}));
                entry.canonical_prototype &= entry.id.size() == raw_id.size() &&
                                             raw_id.starts_with("minecraft:");
            }
        } else if ((!slot_seen && name == "Slot") || (!count_seen && name == "count")) {
            std::int64_t value = 0;
            switch (type) {
                case MC_NBT_BYTE: value = read_be<std::int8_t>(data + payload); break;
                case MC_NBT_SHORT: value = read_be<std::int16_t>(data + payload); break;
                case MC_NBT_INT: value = read_be<std::int32_t>(data + payload); break;
                case MC_NBT_LONG: value = read_be<std::int64_t>(data + payload); break;
                default: break;
            }
            // mc_nbt_find 使用第一个同名字段，异型字段也要标记为已见。
            if (name == "Slot") {
                slot_seen = true;
                entry.canonical_prototype &= type == MC_NBT_BYTE;
                entry.local_slot = pd_inventory_local_slot(static_cast<int>(value));
                if (type < MC_NBT_BYTE || type > MC_NBT_LONG) {
                    entry.local_slot = -1;
                }
            } else {
                count_seen = true;
                entry.count = value;
                entry.count_offset = payload;
                entry.count_type = type;
                entry.canonical_prototype &= type == MC_NBT_INT;
            }
        } else {
            entry.canonical_prototype = false;
        }
    }
}

bool scan_inventory_header(NbtScan& scan, std::uint8_t& element_type, std::uint32_t& count) {
    std::uint8_t list_type = 0;
    return scan.u8(list_type) && list_type == MC_NBT_LIST && scan.skip_string() &&
           scan.u8(element_type) && scan.u32(count);
}

bool extract_inventory_payloads(const std::vector<std::uint8_t>& nbt, const Slots& slots,
                                InventoryPayloads& payloads) {
    if (!slots.inv_present) {
        return true;
    }
    const auto* data = nbt.data() + slots.inv_tag_start;
    const auto size = slots.inv_payload_end - slots.inv_tag_start;
    NbtScan scan(data, size);
    std::uint8_t element_type = MC_NBT_END;
    std::uint32_t count = 0;
    if (!scan_inventory_header(scan, element_type, count)) {
        return false;
    }
    if (element_type != MC_NBT_COMPOUND) {
        return true;  // The legacy profile has no projected items for this list.
    }
    for (std::uint32_t i = 0; i < count; ++i) {
        InventoryEntry entry;
        InventoryPayload extras;
        if (!scan_inventory_entry(scan, data, entry, &extras)) {
            return false;
        }
        // Match the legacy profile: the last projectable entry for a slot wins.
        if (entry.local_slot >= 0) {
            payloads[entry.local_slot] = std::move(extras);
        }
    }
    return scan.pos() == size;
}

void patch_inventory_count(std::uint8_t* dest, std::uint8_t type, int value) {
    switch (type) {
        case MC_NBT_BYTE: write_be<std::int8_t>(dest, static_cast<std::int8_t>(value)); break;
        case MC_NBT_SHORT: write_be<std::int16_t>(dest, static_cast<std::int16_t>(value)); break;
        case MC_NBT_INT: write_be<std::int32_t>(dest, value); break;
        case MC_NBT_LONG: write_be<std::int64_t>(dest, value); break;
        default: break;
    }
}

bool inventory_lists_equal(const mc_pd_item* a, int a_count, const mc_pd_item* b,
                           int b_count) {
    if (a == nullptr || b == nullptr || a_count != b_count) {
        return false;
    }
    for (int i = 0; i < a_count; ++i) {
        bool found = false;
        for (int j = 0; j < b_count; ++j) {
            if (a[i].local_slot != b[j].local_slot) {
                continue;
            }
            found = (a[i].count == b[j].count) &&
                    (std::strcmp(a[i].item_id, b[j].item_id) == 0);
            break;  // 同槽只比一次（本地槽序唯一）
        }
        if (!found) {
            return false;
        }
    }
    return true;
}

bool encode_inventory_tag(const mc_player_profile& profile, const std::uint8_t* original,
                          std::size_t original_size, std::vector<std::uint8_t>& out,
                          const InventoryPayloads* payloads, const InventoryPayloads* baseline) {
    const mc_pd_item* desired[MC_PD_INVENTORY_SLOTS] = {};
    for (int i = 0; i < profile.inventory_count; ++i) {
        const mc_pd_item& item = profile.inventory[i];
        if (item.local_slot >= 0 && item.local_slot < MC_PD_INVENTORY_SLOTS &&
            item.count > 0 && item.item_id[0] != '\0') {
            desired[item.local_slot] = &item;
        }
    }

    out.push_back(MC_NBT_LIST);
    append_nbt_string_payload(out, "Inventory");
    out.push_back(MC_NBT_COMPOUND);
    const std::size_t length_offset = out.size();
    append_nbt_i32(out, 0);
    std::int32_t written = 0;

    if (original != nullptr) {
        NbtScan cursor(original, original_size);
        std::uint8_t elem_type = 0;
        std::uint32_t length = 0;
        if (!scan_inventory_header(cursor, elem_type, length) ||
            (length != 0 && elem_type != MC_NBT_COMPOUND)) {
            return false;
        }

        // 对重复槽，与读取逻辑一样以最后一个可投影条目为准。
        // 先定位最后条目，以免仅凭同 id 的旧条目猜测组件身份。
        std::size_t last_entry[MC_PD_INVENTORY_SLOTS] = {};
        bool same_id[MC_PD_INVENTORY_SLOTS] = {};
        NbtScan scan = cursor;
        for (std::uint32_t i = 0; i < length; ++i) {
            const std::size_t start = scan.pos();
            InventoryEntry entry;
            if (!scan_inventory_entry(scan, original, entry)) {
                return false;
            }
            if (entry.local_slot >= 0) {
                const int slot = entry.local_slot;
                last_entry[slot] = start;
                same_id[slot] = desired[slot] && entry.id == desired[slot]->item_id &&
                                (payloads == nullptr || (*payloads)[slot] == (*baseline)[slot]);
            }
        }

        for (std::uint32_t i = 0; i < length; ++i) {
            const std::size_t start = cursor.pos();
            InventoryEntry entry;
            if (!scan_inventory_entry(cursor, original, entry)) {
                return false;
            }
            const int slot = entry.local_slot;
            if (slot >= 0 && !same_id[slot]) {
                continue;  // 原槽已清空或替换，旧条目及其组件随之移除
            }
            const std::size_t output_start = out.size();
            out.insert(out.end(), original + start, original + cursor.pos());
            ++written;
            if (slot >= 0 && last_entry[slot] == start) {
                const int count = desired[slot]->count;
                if (count != std::min<std::int64_t>(entry.count, 127) && count <= 127) {
                    patch_inventory_count(out.data() + output_start + (entry.count_offset - start),
                                          entry.count_type, count);
                }
                desired[slot] = nullptr;
            }
        }
    }

    for (const mc_pd_item* item : desired) {
        if (item != nullptr) {
            append_inventory_entry(out, *item, payloads ? &(*payloads)[item->local_slot] : nullptr);
            ++written;
        }
    }
    write_be<std::int32_t>(out.data() + length_offset, written);
    return true;
}

// 仅拼接 Inventory tag；编码或定位失败时保留原 NBT。
bool replace_inventory_tag(std::vector<std::uint8_t>& nbt, const Slots& slots,
                           const mc_player_profile& profile, const InventoryPayloads* payloads,
                           const InventoryPayloads* baseline) {
    std::vector<std::uint8_t> tag;
    if (slots.inv_present) {
        if (slots.inv_tag_start >= slots.inv_payload_end ||
            slots.inv_payload_end > nbt.size() ||
            !encode_inventory_tag(profile, nbt.data() + slots.inv_tag_start,
                                  slots.inv_payload_end - slots.inv_tag_start, tag,
                                  payloads, baseline)) {
            return false;
        }
        nbt.erase(nbt.begin() + static_cast<std::ptrdiff_t>(slots.inv_tag_start),
                  nbt.begin() + static_cast<std::ptrdiff_t>(slots.inv_payload_end));
        nbt.insert(nbt.begin() + static_cast<std::ptrdiff_t>(slots.inv_tag_start),
                   tag.begin(), tag.end());
        return true;
    }
    // 缺失时插到扫描出的根结束位置（若刚插入了 SelectedItemSlot，则在它之前）。
    if (slots.root_end >= nbt.size() || !encode_inventory_tag(profile, nullptr, 0, tag,
                                                              payloads, baseline)) {
        return false;
    }
    nbt.insert(nbt.begin() + static_cast<std::ptrdiff_t>(slots.root_end), tag.begin(), tag.end());
    return true;
}

bool document_field(int field) {
    return field >= 0 && field < MC_PD_DOCUMENTS;
}

int validate_document(int field, const std::uint8_t* data, std::size_t size) {
    if (size > MC_PD_VALUES_CAP) return MC_PD_ERR_CAPACITY;
    if (!data || !size) return MC_PD_ERR_NBT;
    NbtScan scan(data, size);
    std::uint8_t kind;
    std::string_view name;
    if (!scan.u8(kind) || kind != document_type(field) || !scan.read_name(name) ||
        name != document_names[field]) return MC_PD_ERR_NBT;
    if (field == MC_PD_ENDER_ITEMS) {
        std::uint8_t elem = 0;
        std::uint32_t count = 0;
        if (!scan.u8(elem) || !scan.u32(count) || count > 27 ||
            (elem != MC_NBT_COMPOUND && (count != 0 || elem != MC_NBT_END))) return MC_PD_ERR_NBT;
        for (unsigned i = 0; i < count; ++i) {
            if (!scan.skip_payload(MC_NBT_COMPOUND, 2, true)) return MC_PD_ERR_NBT;
        }
    } else if (!scan.skip_payload(kind, 1, true)) {
        return MC_PD_ERR_NBT;
    }
    return scan.pos() == size ? MC_PD_OK : MC_PD_ERR_NBT;
}

int read_document(int field, const std::vector<std::uint8_t>& nbt, const Slots& slots,
                  const std::uint8_t** data, std::size_t* size) {
    *data = nullptr;
    *size = 0;
    const auto& doc = slots.documents[field];
    if (!doc.occurrences) return 0;
    if (doc.occurrences != 1 || !doc.correct_type || doc.begin >= doc.end || doc.end > nbt.size())
        return MC_PD_ERR_NBT;
    auto* begin = nbt.data() + doc.begin;
    auto length = doc.end - doc.begin;
    const int rc = validate_document(field, begin, length);
    if (rc != MC_PD_OK) return rc;
    *data = begin;
    *size = length;
    return 1;
}

int patch_document(int field, std::vector<std::uint8_t>& nbt, const std::vector<std::uint8_t>& bytes,
                   std::int32_t& tag_count) {
    Slots slots{};
    if (!scan_known_slots(nbt.data(), nbt.size(), slots)) return MC_PD_ERR_NBT;
    const std::uint8_t* original = nullptr;
    std::size_t size = 0;
    const int found = read_document(field, nbt, slots, &original, &size);
    if (found < 0) return found;
    const auto& doc = slots.documents[field];
    const auto start = found ? doc.begin : slots.root_end;
    if (found) nbt.erase(nbt.begin() + start, nbt.begin() + doc.end);
    if (nbt.size() > kMaxNbtBytes || bytes.size() > kMaxNbtBytes - nbt.size()) return MC_PD_ERR_CAPACITY;
    nbt.insert(nbt.begin() + start, bytes.begin(), bytes.end());
    tag_count += (bytes.empty() ? 0 : 1) - found;
    if (!scan_known_slots(nbt.data(), nbt.size(), slots)
        || read_document(field, nbt, slots, &original, &size) != (bytes.empty() ? 0 : 1)
        || size != bytes.size() || (size && std::memcmp(original, bytes.data(), size) != 0)) {
        return MC_PD_ERR_VERIFY;
    }
    return MC_PD_OK;
}

int validate_recipe_book(const std::uint8_t* data, std::size_t size) {
    if (size > MC_PD_RECIPE_BOOK_CAP) {
        return MC_PD_ERR_CAPACITY;
    }
    if (data == nullptr || size == 0) {
        return MC_PD_ERR_NBT;
    }
    NbtScan scan(data, size);
    // Depth 1 is the recipeBook compound's depth inside the playerdata root.
    return scan.skip_payload(MC_NBT_COMPOUND, 1, true) && scan.pos() == size
               ? MC_PD_OK : MC_PD_ERR_NBT;
}

// Return a validated view of a unique, correctly typed tag in the saved snapshot.
int read_recipe_book(const std::vector<std::uint8_t>& nbt, const Slots& slots,
                     const std::uint8_t** data, std::size_t* size) {
    *data = nullptr;
    *size = 0;
    if (slots.recipe_book_tags == 0) {
        return 0;
    }
    if (slots.recipe_book_tags != 1 || !slots.recipe_book_compound ||
        slots.recipe_book_payload >= slots.recipe_book_end ||
        slots.recipe_book_end > nbt.size()) {
        return MC_PD_ERR_NBT;
    }
    const auto* payload = nbt.data() + slots.recipe_book_payload;
    const auto payload_size = slots.recipe_book_end - slots.recipe_book_payload;
    const int rc = validate_recipe_book(payload, payload_size);
    if (rc != MC_PD_OK) {
        return rc;
    }
    *data = payload;
    *size = payload_size;
    return 1;
}

int patch_recipe_book(std::vector<std::uint8_t>& nbt,
                      const std::vector<std::uint8_t>& payload, int32_t& tag_count) {
    // Inventory replacements and additions may have moved the original offsets.
    Slots slots{};
    if (!scan_known_slots(nbt.data(), nbt.size(), slots)) {
        return MC_PD_ERR_NBT;
    }
    const std::uint8_t* original = nullptr;
    std::size_t original_size = 0;
    const int found = read_recipe_book(nbt, slots, &original, &original_size);
    if (found < 0) {
        return found;
    }
    if (found == 0) {
        std::vector<std::uint8_t> tag{MC_NBT_COMPOUND};
        append_nbt_string_payload(tag, "recipeBook");
        tag.insert(tag.end(), payload.begin(), payload.end());
        nbt.insert(nbt.begin() + slots.root_end, tag.begin(), tag.end());
        ++tag_count;
    } else {
        nbt.erase(nbt.begin() + slots.recipe_book_payload, nbt.begin() + slots.recipe_book_end);
        nbt.insert(nbt.begin() + slots.recipe_book_payload, payload.begin(), payload.end());
    }
    if (nbt.size() > kMaxNbtBytes) {
        return MC_PD_ERR_CAPACITY;
    }
    if (!scan_known_slots(nbt.data(), nbt.size(), slots) ||
        read_recipe_book(nbt, slots, &original, &original_size) != 1 ||
        original_size != payload.size() ||
        std::memcmp(original, payload.data(), original_size) != 0) {
        return MC_PD_ERR_VERIFY;
    }
    return MC_PD_OK;
}

// 写回复验：重新解析补丁后的 NBT，检查标签数与已写字段回读一致。
bool verify_patched(const std::vector<std::uint8_t>& nbt, const mc_player_profile& expected,
                    std::int32_t expected_tag_count, std::string& err,
                    const Metabolism* food, const mc_pd_points* points,int cooldown) {
    mc_nbt_tag* root = mc_nbt_parse(nbt.data(), nbt.size());
    if (root == nullptr) {
        err = "写回后不是合法 NBT";
        return false;
    }
    mc_player_profile actual{};
    fill_profile_from_tree(root, actual);
    if (points && (((points->changed & 1) && !same_point(read_point(root, false), points->respawn)) ||
                   ((points->changed & 2) && !same_point(read_point(root, true), points->last_death)))) {
        mc_nbt_free(root);
        err = "Respawn or LastDeathLocation did not round-trip";
        return false;
    }
    if (cooldown>=0) {
        std::int64_t ticks=0;
        if (!read_int_field(root,"PortalCooldown",ticks) || ticks!=cooldown) {
            mc_nbt_free(root);
            err="PortalCooldown did not round-trip";
            return false;
        }
    }
    if (food) {
        double exhaustion = 0;
        std::int64_t timer = 0;
        if (!read_double_field(root, "foodExhaustionLevel", exhaustion) ||
            exhaustion != food->exhaustion ||
            !read_int_field(root, "foodTickTimer", timer) || timer != food->timer ||
            !actual.has_food_saturation || actual.food_saturation != static_cast<float>(expected.food_saturation)) {
            mc_nbt_free(root);
            err = "Food saturation, exhaustion or timer did not round-trip";
            return false;
        }
    }
    mc_nbt_free(root);
    if (expected_tag_count >= 0 && actual.tag_count != expected_tag_count) {
        err = "写回后顶层标签数变化: " + std::to_string(expected_tag_count) + " → " +
              std::to_string(actual.tag_count);
        return false;
    }
    if ((expected.has_dimension && (!actual.has_dimension || actual.dimension_id != expected.dimension_id)) ||
        (expected.has_game_type && (!actual.has_game_type || actual.game_type != expected.game_type))) {
        err = "Dimension or playerGameType did not round-trip";
        return false;
    }
    if ((expected.has_name && (!actual.has_name || std::strcmp(expected.name, actual.name) != 0)) ||
        (expected.has_first_played && (!actual.has_first_played || actual.first_played_ms != expected.first_played_ms)) ||
        (expected.has_last_played && (!actual.has_last_played || actual.last_played_ms != expected.last_played_ms)) ||
        (expected.has_last_login && (!actual.has_last_login || actual.last_login_ms != expected.last_login_ms)) ||
        (expected.has_last_seen && (!actual.has_last_seen || actual.last_seen_ms != expected.last_seen_ms))) {
        err = "Player name or timestamps did not round-trip";
        return false;
    }
    if (expected.has_pos &&
        (!actual.has_pos || actual.pos[0] != expected.pos[0] || actual.pos[1] != expected.pos[1] ||
         actual.pos[2] != expected.pos[2])) {
        err = "写回后 Pos 回读不一致";
        return false;
    }
    if (expected.has_rotation &&
        (!actual.has_rotation || actual.rotation[0] != static_cast<float>(expected.rotation[0]) ||
         actual.rotation[1] != static_cast<float>(expected.rotation[1]))) {
        err = "Rotation does not match saved player orientation";
        return false;
    }
    if (expected.has_health && (!actual.has_health ||
        (actual.health != expected.health && actual.health != static_cast<float>(expected.health)))) {
        err = "写回后 Health 回读不一致";
        return false;
    }
    if (expected.has_food_level && (!actual.has_food_level || actual.food_level != expected.food_level)) {
        err = "写回后 foodLevel 回读不一致";
        return false;
    }
    if (expected.has_xp_p && (!actual.has_xp_p || actual.xp_p != static_cast<float>(expected.xp_p))) {
        err = "XpP did not round-trip";
        return false;
    }
    if (expected.has_xp_total && (!actual.has_xp_total || actual.xp_total != expected.xp_total)) {
        err = "XpTotal did not round-trip";
        return false;
    }
    if (expected.has_xp_level && (!actual.has_xp_level || actual.xp_level != expected.xp_level)) {
        err = "写回后 XpLevel 回读不一致";
        return false;
    }
    // fix-reconnect-state（A3/A4）：背包 / 手持槽回读一致（空档也必须真的有 Inventory tag）。
    if (expected.has_inventory) {
        if (actual.has_inventory == 0) {
            err = "写回后 Inventory tag 缺失";
            return false;
        }
        if (actual.inventory_count != expected.inventory_count ||
            !inventory_lists_equal(expected.inventory, expected.inventory_count,
                                   actual.inventory, actual.inventory_count)) {
            err = "写回后 Inventory 回读不一致";
            return false;
        }
    }
    if (expected.has_selected_item_slot && actual.has_selected_item_slot == 0) {
        err = "写回后 SelectedItemSlot 缺失";
        return false;
    }
    if (expected.has_selected_item_slot &&
        actual.selected_item_slot != expected.selected_item_slot) {
        err = "写回后 SelectedItemSlot 回读不一致";
        return false;
    }
    return true;
}

// 写入（既有文件定点覆写；不存在则生成新档）。
using PlayerImage = std::vector<std::uint8_t>;

// Reject a stale patch even when another writer preserved mtime and file size.
// Compare the decompressed bytes so a different gzip header is harmless. Hold
// only a per-path stripe during the final comparison and atomic replace.
bool same_source(const std::string& path, const PlayerImage& expected) {
    PlayerImage encoded, raw;
    std::string error;
    const auto status = read_binary_file(path, encoded, error);
    if (status == ReadStatus::kMissing) return expected.empty();
    return status != ReadStatus::kError && !expected.empty() &&
           mc_nbt::gzip_decompress(encoded.data(), encoded.size(), raw, error) && raw == expected;
}

int write_profile(const std::string& path, mc_player_profile& profile,
                  const std::vector<std::uint8_t>* existing_raw,
                  const Slots* existing_slots, mc_player_profile* out_after,
                  const mc_pd_item* baseline_items, int baseline_inventory_count,
                  int baseline_inventory_present, const InventoryPayloads* payloads = nullptr,
                  const InventoryPayloads* baseline_payloads = nullptr,
                  const std::vector<std::uint8_t>* recipe_book = nullptr,
                  const Metabolism* food = nullptr, const mc_pd_points* points = nullptr,
                  const DocumentChanges* documents = nullptr, PlayerImage* written = nullptr,
                  int cooldown = -1) {
    std::vector<std::uint8_t> nbt;
    std::int32_t expected_tag_count = -1;
    if (existing_raw != nullptr && existing_slots != nullptr && !existing_raw->empty()) {
        nbt = *existing_raw;
        apply_profile_patches(nbt, *existing_slots, profile);
        expected_tag_count = profile.tag_count;
        // Insert absent canonical fields before any variable-length replacement. A
        // same-name tag of another type is left for the read-back check to validate.
        std::vector<std::uint8_t> additions;
        const auto append_scalar = [&](std::uint8_t type, const char* name, std::int32_t bits) {
            additions.push_back(type);
            append_nbt_string_payload(additions, name);
            append_nbt_i32(additions, bits);
            ++expected_tag_count;
        };
        Slots shifted{};
        bool resized = false;
        if (!patch_profile_metadata(nbt, *existing_slots, profile, expected_tag_count, additions, resized) ||
            (resized && !scan_known_slots(nbt.data(), nbt.size(), shifted))) {
            std::snprintf(profile.error, sizeof(profile.error), "Invalid or ambiguous player identity fields");
            return MC_PD_ERR_NBT;
        }
        if (resized) existing_slots = &shifted;
        if (cooldown>=0) {
            if (!existing_slots->cooldown_names) append_scalar(MC_NBT_INT,"PortalCooldown",cooldown);
            else if (existing_slots->cooldown_names==1 && existing_slots->present[SLOT_PORTAL_COOLDOWN])
                patch_i32(nbt,*existing_slots,SLOT_PORTAL_COOLDOWN,cooldown);
            else cooldown=-1; // Preserve ambiguous foreign tags without duplicating them.
        }
        if (profile.has_game_type && !existing_slots->present[SLOT_GAME_TYPE]) {
            append_scalar(MC_NBT_INT, "playerGameType", profile.game_type);
        }
        if (profile.has_pos && !existing_slots->position_named) {
            additions.push_back(MC_NBT_LIST);
            append_nbt_string_payload(additions, "Pos");
            additions.push_back(MC_NBT_DOUBLE);
            append_nbt_i32(additions, 3);
            for (double coordinate : profile.pos) {
                const auto offset = additions.size();
                additions.resize(offset + 8);
                std::uint64_t bits;
                std::memcpy(&bits, &coordinate, sizeof(bits));
                write_be(additions.data() + offset, bits);
            }
            ++expected_tag_count;
        }
        if (profile.has_selected_item_slot && !existing_slots->selected_item_named) {
            append_scalar(MC_NBT_INT, "SelectedItemSlot", profile.selected_item_slot);
        }
        if (profile.has_food_level && !existing_slots->food_named) {
            append_scalar(MC_NBT_INT, "foodLevel", profile.food_level);
        }
        const auto float_bits = [](float value) {
            std::int32_t bits;
            std::memcpy(&bits, &value, sizeof(bits));
            return bits;
        };
        if (profile.has_food_saturation && !existing_slots->saturation_named) {
            append_scalar(MC_NBT_FLOAT, "foodSaturationLevel",
                          float_bits(static_cast<float>(profile.food_saturation)));
        }
        if (food) {
            if (existing_slots->present[SLOT_EXHAUSTION]) {
                nbt[existing_slots->exhaustion_type] = MC_NBT_FLOAT;
                write_be<std::uint32_t>(nbt.data() + existing_slots->offset[SLOT_EXHAUSTION],
                                        static_cast<std::uint32_t>(float_bits(food->exhaustion)));
            } else if (!existing_slots->exhaustion_named) {
                append_scalar(MC_NBT_FLOAT, "foodExhaustionLevel", float_bits(food->exhaustion));
            }
            if (existing_slots->food_timer_named) patch_i32(nbt, *existing_slots, SLOT_FOOD_TIMER, food->timer);
            else append_scalar(MC_NBT_INT, "foodTickTimer", food->timer);
        }
        if (profile.has_xp_p && !existing_slots->xp_p_named) {
            append_scalar(MC_NBT_FLOAT, "XpP", float_bits(static_cast<float>(profile.xp_p)));
        }
        if (profile.has_xp_total && !existing_slots->xp_total_named) {
            append_scalar(MC_NBT_INT, "XpTotal", profile.xp_total);
        }
        if (profile.has_xp_level && !existing_slots->xp_level_named) {
            append_scalar(MC_NBT_INT, "XpLevel", profile.xp_level);
        }
        if (profile.has_rotation && !existing_slots->rotation_named) {
            additions.push_back(MC_NBT_LIST);
            append_nbt_string_payload(additions, "Rotation");
            additions.push_back(MC_NBT_FLOAT);
            append_nbt_i32(additions, 2);
            for (double angle : profile.rotation) {
                const auto offset = additions.size();
                additions.resize(offset + sizeof(std::uint32_t));
                const float value = static_cast<float>(angle);
                std::uint32_t bits;
                std::memcpy(&bits, &value, sizeof(bits));
                write_be(additions.data() + offset, bits);
            }
            ++expected_tag_count;
        }
        if (profile.has_health && !existing_slots->health_named) {
            additions.push_back(MC_NBT_DOUBLE);
            append_nbt_string_payload(additions, "Health");
            const auto offset = additions.size();
            additions.resize(offset + sizeof(std::uint64_t));
            std::uint64_t bits;
            std::memcpy(&bits, &profile.health, sizeof(bits));
            write_be(additions.data() + offset, bits);
            ++expected_tag_count;
        }
        if (!additions.empty()) {
            nbt.insert(nbt.begin() + static_cast<std::ptrdiff_t>(existing_slots->root_end),
                       additions.begin(), additions.end());
        }
        // fix-reconnect-state（A3）：Inventory 是变长列表 → 只重写这一个 tag。
        // 与读入基线逐条相同 → 零改动快路径（不动任何字节）。
        if (profile.has_inventory) {
            const bool changed =
                baseline_items == nullptr || !baseline_inventory_present ||
                !inventory_lists_equal(profile.inventory, profile.inventory_count,
                                       baseline_items, baseline_inventory_count) ||
                (payloads != nullptr && *payloads != *baseline_payloads);
            if (changed) {
                const bool had_tag = existing_slots->inv_present;
                if (!replace_inventory_tag(nbt, *existing_slots, profile, payloads, baseline_payloads)) {
                    std::snprintf(profile.error, sizeof(profile.error),
                                  "内部错误：Inventory 定位非法（未写入半截字节）");
                    return MC_PD_ERR_NBT;
                }
                if (!had_tag && expected_tag_count >= 0) {
                    ++expected_tag_count;  // 新增一个顶层 tag（无旧 Inventory 的老档）
                }
            }
        }
    } else {
        std::string nbt_err;
        // The authoritative path fills the template's empty list with the wire encoder below.
        mc_player_profile template_profile = profile;
        if (payloads != nullptr) {
            template_profile.inventory_count = 0;
        }
        if (!build_new_player_nbt(template_profile, nbt, nbt_err, food,cooldown)) {
            std::snprintf(profile.error, sizeof(profile.error),
                          "内部错误：新档模板构造失败: %s", nbt_err.c_str());
            return MC_PD_ERR_NBT;
        }
        mc_nbt_tag* root = mc_nbt_parse(nbt.data(), nbt.size());
        if (root == nullptr) {
            std::snprintf(profile.error, sizeof(profile.error),
                          "内部错误：新档模板不是合法 NBT");
            return MC_PD_ERR_NBT;
        }
        expected_tag_count = static_cast<std::int32_t>(mc_nbt_count(root));
        mc_nbt_free(root);
    }
    if (payloads != nullptr) {
        Slots written_slots{};
        InventoryPayloads written_payloads;
        // First saves start with the vanilla template; use the same byte writer as existing saves.
        if ((!existing_raw || existing_raw->empty()) &&
            (!scan_known_slots(nbt.data(), nbt.size(), written_slots) ||
             !replace_inventory_tag(nbt, written_slots, profile, payloads, baseline_payloads))) {
            std::snprintf(profile.error, sizeof(profile.error), "新档 Inventory 定位非法");
            return MC_PD_ERR_NBT;
        }
        if (nbt.size() > kMaxNbtBytes) {
            std::snprintf(profile.error, sizeof(profile.error), "写回后 NBT 过大（>64 MiB）");
            return MC_PD_ERR_CAPACITY;
        }
        if (!scan_known_slots(nbt.data(), nbt.size(), written_slots) ||
            !extract_inventory_payloads(nbt, written_slots, written_payloads) ||
            written_payloads != *payloads) {
            std::snprintf(profile.error, sizeof(profile.error), "写回后 Inventory payload 回读不一致");
            return MC_PD_ERR_VERIFY;
        }
    }
    if (recipe_book != nullptr) {
        const int rc = patch_recipe_book(nbt, *recipe_book, expected_tag_count);
        if (rc != MC_PD_OK) {
            std::snprintf(profile.error, sizeof(profile.error), "recipeBook patch failed (rc=%d)", rc);
            return rc;
        }
    }
    std::string err;
    if (points && !patch_points(nbt, *points, expected_tag_count)) {
        std::snprintf(profile.error, sizeof(profile.error), "Invalid respawn or LastDeathLocation");
        return MC_PD_ERR_NBT;
    }
    if (documents) {
        for (int field = 0; field < MC_PD_DOCUMENTS; ++field) {
            const auto& change = (*documents)[field];
            if (!change.has_value()) continue;
            const int rc = patch_document(field, nbt, *change, expected_tag_count);
            if (rc != MC_PD_OK) {
                std::snprintf(profile.error, sizeof(profile.error), "%s patch failed (rc=%d)",
                              document_names[field], rc);
                return rc;
            }
        }
    }
    if (!verify_patched(nbt, profile, expected_tag_count, err, food, points,cooldown)) {
        std::snprintf(profile.error, sizeof(profile.error), "写回校验失败: %s", err.c_str());
        return MC_PD_ERR_VERIFY;
    }
    std::vector<std::uint8_t> compressed;
    if (!mc_nbt::gzip_compress(nbt, compressed, err)) {
        std::snprintf(profile.error, sizeof(profile.error), "gzip 压缩失败: %s", err.c_str());
        return MC_PD_ERR_GZIP;
    }
    if (compressed.size() > kMaxPlayerdataFile) {
        std::snprintf(profile.error, sizeof(profile.error), "写回后压缩存档过大（>16 MiB）");
        return MC_PD_ERR_CAPACITY;
    }
    static std::array<std::mutex, 64> writers;
    std::lock_guard<std::mutex> guard(writers[std::hash<std::string>{}(path) % writers.size()]);
    if (existing_raw && !same_source(path, *existing_raw)) {
        std::snprintf(profile.error, sizeof(profile.error), "playerdata changed on disk before save");
        return MC_PD_ERR_CONFLICT;
    }
    if (!write_binary_atomic(path, compressed, err)) {
        std::snprintf(profile.error, sizeof(profile.error), "写回失败: %s", err.c_str());
        return MC_PD_ERR_IO;
    }
    profile.valid = 1;
    profile.nbt_bytes = static_cast<std::int64_t>(nbt.size());
    profile.file_size = static_cast<std::int64_t>(compressed.size());
    profile.file_mtime_ms = file_mtime_ms(path);
    profile.tag_count = expected_tag_count;
    if (written) *written = std::move(nbt);
    if (out_after != nullptr) {
        *out_after = profile;
    }
    return MC_PD_OK;
}

// ============================================================================
//  路径 / 全局状态
// ============================================================================
struct PdState {
    std::mutex mutex;
    std::string server_dir;
    std::string level_name;
    bool configured = false;
};

thread_local char pd_error[MC_PD_ERROR_CAP] = {};

PdState& pd_state() {
    static PdState s;
    return s;
}

void pd_set_error(const char* msg) {
    copy_cstr(pd_error, sizeof(pd_error),
              msg != nullptr ? std::string(msg) : std::string());
}

void pd_set_errorf(const char* fmt, ...) {
    char buf[MC_PD_ERROR_CAP];
    std::va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    copy_cstr(pd_error, sizeof(pd_error), buf);
}

const char* pd_env(const char* name) {
    const char* v = std::getenv(name);
    return (v != nullptr && v[0] != '\0') ? v : nullptr;
}

std::string pd_path_dir(const std::string& path) {
    const std::size_t pos = path.find_last_of("/\\");
    return pos == std::string::npos ? std::string() : path.substr(0, pos);
}

std::string pd_join(const std::string& dir, const std::string& name) {
    return dir.empty() ? name : (dir + "/" + name);
}

struct ResolvedDirs {
    std::string server_dir;
    std::string level_name;
    std::string playerdata_dir;
    std::string stats_dir;
};

ResolvedDirs resolve_dirs() {
    PdState& st = pd_state();
    std::lock_guard<std::mutex> guard(st.mutex);
    ResolvedDirs dirs;
    dirs.server_dir = st.server_dir;
    if (dirs.server_dir.empty()) {
        if (const char* props = pd_env("MCCHAJIAN_SERVER_PROPS")) {
            dirs.server_dir = pd_path_dir(props);
        } else if (const char* root = pd_env("MCCHAJIAN_SERVER_DIR")) {
            dirs.server_dir = root;
        }
    }
    dirs.level_name = st.level_name;
    if (dirs.level_name.empty()) {
        if (const char* level = pd_env("MCCHAJIAN_LEVEL_NAME")) {
            dirs.level_name = level;
        } else {
            dirs.level_name = "world";
        }
    }
    dirs.playerdata_dir = pd_join(pd_join(dirs.server_dir, dirs.level_name), "playerdata");
    dirs.stats_dir = pd_join(pd_join(dirs.server_dir, dirs.level_name), "stats");
    return dirs;
}

std::string uuid_file_stem(const char* uuid) {
    if (uuid == nullptr) {
        return {};
    }
    std::uint8_t raw[16] = {};
    if (mc_bans_uuid_parse(uuid, raw) == 0) {
        return {};
    }
    char text[37] = {};
    mc_bans_uuid_format(raw, text);
    return text;
}

// ============================================================================
//  线程局部会话（进服读 → 退服写）
// ============================================================================
// Only immutable NBT crosses from one thread to another. Session state
// (including inventory payloads, slot offsets and pending edits) stays local.
struct OnlineProfile {
    std::mutex writer;
    int entity_id = -1;
    std::string uuid, name;
    std::int64_t login_ms = 0;
    std::shared_ptr<const PlayerImage> latest;
    bool open = true;
};

struct OnlineProfiles {
    std::mutex mutex;
    std::unordered_map<int, std::weak_ptr<OnlineProfile>> players;
};

OnlineProfiles& online_profiles() {
    static OnlineProfiles registry;
    return registry;
}

struct Session {
    bool active = false;
    std::string path;
    mc_player_profile profile{};
    std::int64_t login_ms = 0;
    std::shared_ptr<const PlayerImage> raw;
    std::shared_ptr<OnlineProfile> online;
    // A non-null base identifies a temporary session, never the connection.
    std::shared_ptr<const PlayerImage> checkpoint_base;
    bool reload = false;
    Slots slots{};
    // fix-reconnect-state（A3）：进服时读到的背包基线（写回时与它比较，未变化
    // 就不重写 Inventory 字节）。
    mc_pd_item baseline_items[MC_PD_INVENTORY_SLOTS]{};
    int baseline_inventory_count = 0;
    int baseline_inventory_present = 0;
    InventoryPayloads baseline_payloads;
    InventoryPayloads inventory_payloads;
    bool authoritative_inventory = false;
    bool food_changed = false;
    int portal_cooldown = -1;
    Metabolism food;
    mc_pd_points points{};
    std::vector<std::uint8_t> updated_recipe_book;
    DocumentChanges documents;
};

Session& tls_session() {
    static thread_local Session s;
    return s;
}

// ============================================================================
//  统计 JSON（vanilla 两级：{"stats":{"<category>":{"<key>":<int>}},"DataVersion":N}）
// ============================================================================
struct StatEntry {
    std::string key;
    std::int64_t value = 0;
};
struct StatCategory {
    std::string name;
    std::vector<StatEntry> entries;
};
struct StatsDoc {
    std::vector<StatCategory> categories;
    std::int64_t data_version = 4671;
    bool has_data_version = false;
};

class JsonTok {
public:
    JsonTok(const std::string& text, std::string& err)
        : p_(text.data()), end_(text.data() + text.size()), err_(err) {}

    bool at_end() const { return p_ >= end_; }
    void ws() {
        while (p_ < end_ && (*p_ == ' ' || *p_ == '\t' || *p_ == '\r' || *p_ == '\n')) {
            ++p_;
        }
    }
    bool peek(char& c) {
        ws();
        if (p_ >= end_) {
            return false;
        }
        c = *p_;
        return true;
    }
    bool expect(char c) {
        ws();
        if (p_ >= end_ || *p_ != c) {
            return fail(std::string("期望 '") + c + "'");
        }
        ++p_;
        return true;
    }
    bool parse_string(std::string& out) {
        ws();
        if (p_ >= end_ || *p_ != '"') {
            return fail("期望字符串");
        }
        ++p_;
        out.clear();
        while (p_ < end_) {
            const char c = *p_++;
            if (c == '"') {
                return true;
            }
            if (c == '\\') {
                if (p_ >= end_) {
                    return fail("字符串转义截断");
                }
                const char e = *p_++;
                switch (e) {
                    case '"': out.push_back('"'); break;
                    case '\\': out.push_back('\\'); break;
                    case '/': out.push_back('/'); break;
                    case 'b': out.push_back('\b'); break;
                    case 'f': out.push_back('\f'); break;
                    case 'n': out.push_back('\n'); break;
                    case 'r': out.push_back('\r'); break;
                    case 't': out.push_back('\t'); break;
                    case 'u': {
                        if (end_ - p_ < 4) {
                            return fail("\\uXXXX 截断");
                        }
                        unsigned cp = 0;
                        for (int i = 0; i < 4; ++i) {
                            const char h = *p_++;
                            cp <<= 4;
                            if (h >= '0' && h <= '9') {
                                cp |= static_cast<unsigned>(h - '0');
                            } else if (h >= 'a' && h <= 'f') {
                                cp |= static_cast<unsigned>(h - 'a' + 10);
                            } else if (h >= 'A' && h <= 'F') {
                                cp |= static_cast<unsigned>(h - 'A' + 10);
                            } else {
                                return fail("\\uXXXX 非法");
                            }
                        }
                        if (cp < 0x80U) {
                            out.push_back(static_cast<char>(cp));
                        } else if (cp < 0x800U) {
                            out.push_back(static_cast<char>(0xC0U | (cp >> 6)));
                            out.push_back(static_cast<char>(0x80U | (cp & 0x3FU)));
                        } else {
                            out.push_back(static_cast<char>(0xE0U | (cp >> 12)));
                            out.push_back(static_cast<char>(0x80U | ((cp >> 6) & 0x3FU)));
                            out.push_back(static_cast<char>(0x80U | (cp & 0x3FU)));
                        }
                        break;
                    }
                    default:
                        return fail("非法转义");
                }
                continue;
            }
            out.push_back(c);
        }
        return fail("字符串未闭合");
    }
    bool parse_int64(std::int64_t& out) {
        ws();
        const char* start = p_;
        if (p_ < end_ && *p_ == '-') {
            ++p_;
        }
        if (p_ >= end_ || *p_ < '0' || *p_ > '9') {
            p_ = start;
            return fail("期望整数");
        }
        while (p_ < end_ && *p_ >= '0' && *p_ <= '9') {
            ++p_;
        }
        out = std::strtoll(std::string(start, p_).c_str(), nullptr, 10);
        return true;
    }
    // 跳过任意 JSON 值（保留读写时的未知结构判断用；stats 正常不需要）。
    bool skip_value(int depth = 0) {
        if (depth > 64) {
            return fail("嵌套过深");
        }
        char c = 0;
        if (!peek(c)) {
            return fail("意外结束");
        }
        if (c == '"') {
            std::string ignored;
            return parse_string(ignored);
        }
        if (c == '{') {
            if (!expect('{')) {
                return false;
            }
            if (!peek(c)) {
                return fail("对象未闭合");
            }
            if (c == '}') {
                return expect('}');
            }
            for (;;) {
                std::string key;
                if (!parse_string(key) || !expect(':')) {
                    return false;
                }
                if (!skip_value(depth + 1)) {
                    return false;
                }
                if (!peek(c)) {
                    return fail("对象未闭合");
                }
                if (c == ',') {
                    if (!expect(',')) {
                        return false;
                    }
                    continue;
                }
                if (c == '}') {
                    return expect('}');
                }
                return fail("对象缺 ',' 或 '}'");
            }
        }
        if (c == '[') {
            if (!expect('[')) {
                return false;
            }
            if (!peek(c)) {
                return fail("数组未闭合");
            }
            if (c == ']') {
                return expect(']');
            }
            for (;;) {
                if (!skip_value(depth + 1)) {
                    return false;
                }
                if (!peek(c)) {
                    return fail("数组未闭合");
                }
                if (c == ',') {
                    if (!expect(',')) {
                        return false;
                    }
                    continue;
                }
                if (c == ']') {
                    return expect(']');
                }
                return fail("数组缺 ',' 或 ']'");
            }
        }
        if (c == 't') {
            return expect_word("true");
        }
        if (c == 'f') {
            return expect_word("false");
        }
        if (c == 'n') {
            return expect_word("null");
        }
        std::int64_t ignored = 0;
        return parse_int64(ignored);
    }

private:
    bool expect_word(const char* word) {
        const std::size_t len = std::strlen(word);
        if (static_cast<std::size_t>(end_ - p_) < len ||
            std::memcmp(p_, word, len) != 0) {
            return fail("非法字面量");
        }
        p_ += len;
        return true;
    }
    bool fail(const std::string& msg) {
        if (err_.empty()) {
            err_ = msg;
        }
        return false;
    }
    const char* p_;
    const char* end_;
    std::string& err_;
};

bool parse_stats_category_object(JsonTok& tok, StatCategory& out) {
    char c = 0;
    if (!tok.expect('{')) {
        return false;
    }
    if (!tok.peek(c)) {
        return false;
    }
    if (c == '}') {
        return tok.expect('}');
    }
    for (;;) {
        StatEntry entry;
        if (!tok.parse_string(entry.key) || !tok.expect(':')) {
            return false;
        }
        if (!tok.parse_int64(entry.value)) {
            return false;
        }
        out.entries.push_back(std::move(entry));
        if (!tok.peek(c)) {
            return false;
        }
        if (c == ',') {
            if (!tok.expect(',')) {
                return false;
            }
            continue;
        }
        if (c == '}') {
            return tok.expect('}');
        }
        return false;
    }
}

bool parse_stats_doc(const std::string& text, StatsDoc& doc, std::string& err) {
    JsonTok tok(text, err);
    char c = 0;
    if (!tok.expect('{')) {
        return false;
    }
    if (!tok.peek(c)) {
        return false;
    }
    if (c == '}') {
        return tok.expect('}');
    }
    for (;;) {
        std::string key;
        if (!tok.parse_string(key) || !tok.expect(':')) {
            return false;
        }
        if (key == "stats") {
            if (!tok.expect('{')) {
                return false;
            }
            if (!tok.peek(c)) {
                return false;
            }
            if (c != '}') {
                for (;;) {
                    StatCategory category;
                    if (!tok.parse_string(category.name) || !tok.expect(':')) {
                        return false;
                    }
                    if (!parse_stats_category_object(tok, category)) {
                        return false;
                    }
                    doc.categories.push_back(std::move(category));
                    if (!tok.peek(c)) {
                        return false;
                    }
                    if (c == ',') {
                        if (!tok.expect(',')) {
                            return false;
                        }
                        continue;
                    }
                    break;
                }
            }
            if (!tok.expect('}')) {
                return false;
            }
        } else if (key == "DataVersion") {
            if (!tok.parse_int64(doc.data_version)) {
                return false;
            }
            doc.has_data_version = true;
        } else {
            if (!tok.skip_value()) {
                return false;
            }
        }
        if (!tok.peek(c)) {
            return false;
        }
        if (c == ',') {
            if (!tok.expect(',')) {
                return false;
            }
            continue;
        }
        if (c == '}') {
            return tok.expect('}');
        }
        return false;
    }
}

void json_quote(std::string& out, const std::string& s) {
    out.push_back('"');
    for (const char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20U) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x",
                                  static_cast<unsigned>(static_cast<unsigned char>(c)));
                    out += buf;
                } else {
                    out.push_back(c);
                }
        }
    }
    out.push_back('"');
}

std::string stats_doc_to_json(const StatsDoc& doc) {
    std::string out = "{\"stats\":{";
    bool first_cat = true;
    for (const StatCategory& category : doc.categories) {
        if (!first_cat) {
            out.push_back(',');
        }
        first_cat = false;
        json_quote(out, category.name);
        out.push_back(':');
        out.push_back('{');
        bool first = true;
        for (const StatEntry& entry : category.entries) {
            if (!first) {
                out.push_back(',');
            }
            first = false;
            json_quote(out, entry.key);
            out.push_back(':');
            out += std::to_string(entry.value);
        }
        out.push_back('}');
    }
    out += "},\"DataVersion\":";
    out += std::to_string(doc.data_version);
    out.push_back('}');
    return out;
}

int stats_file_path_for(const char* uuid, std::string& path, std::string& err) {
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        err = "uuid 非法";
        return MC_PD_ERR_ARG;
    }
    const ResolvedDirs dirs = resolve_dirs();
    path = pd_join(dirs.stats_dir, stem + ".json");
    return MC_PD_OK;
}

// 读 stats 文件；文件不存在返回 1（doc 为空）。
int load_stats_doc(const std::string& path, StatsDoc& doc, std::string& err) {
    std::vector<std::uint8_t> data;
    const ReadStatus st = read_binary_file(path, data, err);
    if (st == ReadStatus::kMissing) {
        return 1;
    }
    if (st == ReadStatus::kError) {
        return MC_PD_ERR_IO;
    }
    const std::string text(data.begin(), data.end());
    if (text.size() > 16U * 1024U * 1024U) {
        err = "stats 文件过大";
        return MC_PD_ERR_CAPACITY;
    }
    doc = StatsDoc();
    if (!parse_stats_doc(text, doc, err)) {
        return MC_PD_ERR_JSON;
    }
    return MC_PD_OK;
}

// ============================================================================
//  usercache.json（数组；取 name/uuid 两个字符串字段）
// ============================================================================
struct UserCacheEntry {
    std::string name;
    std::string uuid;
};

bool parse_usercache(const std::string& text, std::vector<UserCacheEntry>& out,
                     std::string& err) {
    JsonTok tok(text, err);
    char c = 0;
    if (!tok.expect('[')) {
        return false;
    }
    if (!tok.peek(c)) {
        return false;
    }
    if (c == ']') {
        return tok.expect(']');
    }
    for (;;) {
        UserCacheEntry entry;
        if (!tok.expect('{')) {
            return false;
        }
        for (;;) {
            std::string key;
            if (!tok.parse_string(key) || !tok.expect(':')) {
                return false;
            }
            if (key == "name" || key == "uuid") {
                std::string value;
                if (!tok.parse_string(value)) {
                    return false;
                }
                if (key == "name") {
                    entry.name = value;
                } else {
                    entry.uuid = value;
                }
            } else {
                if (!tok.skip_value()) {
                    return false;
                }
            }
            if (!tok.peek(c)) {
                return false;
            }
            if (c == ',') {
                if (!tok.expect(',')) {
                    return false;
                }
                continue;
            }
            break;
        }
        if (!tok.expect('}')) {
            return false;
        }
        out.push_back(std::move(entry));
        if (!tok.peek(c)) {
            return false;
        }
        if (c == ',') {
            if (!tok.expect(',')) {
                return false;
            }
            continue;
        }
        if (c == ']') {
            return tok.expect(']');
        }
        return false;
    }
}

int load_usercache(std::vector<UserCacheEntry>& out, std::string& err) {
    const ResolvedDirs dirs = resolve_dirs();
    const std::string path = pd_join(dirs.server_dir, "usercache.json");
    std::vector<std::uint8_t> data;
    const ReadStatus st = read_binary_file(path, data, err);
    if (st == ReadStatus::kMissing) {
        out.clear();
        return 1;
    }
    if (st == ReadStatus::kError) {
        return MC_PD_ERR_IO;
    }
    const std::string text(data.begin(), data.end());
    out.clear();
    if (!parse_usercache(text, out, err)) {
        return MC_PD_ERR_JSON;
    }
    return MC_PD_OK;
}

}  // namespace

// ============================================================================
//  C ABI 实现
// ============================================================================
extern "C" int mc_playerdata_configure(const char* server_dir, const char* level_name) {
    PdState& st = pd_state();
    {
        std::lock_guard<std::mutex> guard(st.mutex);
        if (server_dir != nullptr) {
            st.server_dir = server_dir;
        }
        if (level_name != nullptr && level_name[0] != '\0') {
            st.level_name = level_name;
        }
        st.configured = true;
    }
    pd_set_error("");
    return MC_PD_OK;
}

extern "C" int mc_playerdata_init(void) {
    (void)resolve_dirs();  // 触发一次路径解析（环境变量缺失时用默认布局）
    return MC_PD_OK;
}

extern "C" void mc_playerdata_shutdown(void) {
    mc_playerdata_session_abort();
    pd_set_error("");
}

extern "C" const char* mc_playerdata_last_error(void) {
    return pd_error;
}

extern "C" int mc_playerdata_playerdata_path(const char* uuid, char* out, size_t cap) {
    if (out == nullptr || cap == 0) {
        return MC_PD_ERR_ARG;
    }
    const ResolvedDirs dirs = resolve_dirs();
    if (uuid == nullptr) {
        copy_cstr(out, cap, dirs.playerdata_dir);
        return MC_PD_OK;
    }
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        pd_set_errorf("uuid 非法");
        return MC_PD_ERR_ARG;
    }
    copy_cstr(out, cap, pd_join(dirs.playerdata_dir, stem + ".dat"));
    return MC_PD_OK;
}

extern "C" int mc_playerdata_stats_path(const char* uuid, char* out, size_t cap) {
    if (out == nullptr || cap == 0) {
        return MC_PD_ERR_ARG;
    }
    const ResolvedDirs dirs = resolve_dirs();
    if (uuid == nullptr) {
        copy_cstr(out, cap, dirs.stats_dir);
        return MC_PD_OK;
    }
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        pd_set_errorf("uuid 非法");
        return MC_PD_ERR_ARG;
    }
    copy_cstr(out, cap, pd_join(dirs.stats_dir, stem + ".json"));
    return MC_PD_OK;
}

extern "C" int mc_playerdata_exists(const char* uuid) {
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        return -1;
    }
    const ResolvedDirs dirs = resolve_dirs();
    std::error_code ec;
    const bool exists =
        std::filesystem::is_regular_file(pd_join(dirs.playerdata_dir, stem + ".dat"), ec);
    return (!ec && exists) ? 1 : 0;
}

extern "C" int mc_playerdata_read(const char* uuid, mc_player_profile* out) {
    if (uuid == nullptr || out == nullptr) {
        return MC_PD_ERR_ARG;
    }
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        std::memset(out, 0, sizeof(*out));
        std::snprintf(out->error, sizeof(out->error), "uuid 非法");
        return MC_PD_ERR_ARG;
    }
    const ResolvedDirs dirs = resolve_dirs();
    const std::string path = pd_join(dirs.playerdata_dir, stem + ".dat");
    const int rc = load_profile_file(path, *out, nullptr, nullptr);
    copy_cstr(out->uuid, sizeof(out->uuid), stem);
    return rc;
}

extern "C" int mc_playerdata_read_path(const char* path, mc_player_profile* out) {
    if (path == nullptr || out == nullptr) {
        return MC_PD_ERR_ARG;
    }
    return load_profile_file(path, *out, nullptr, nullptr);
}

extern "C" int mc_playerdata_write(const char* uuid, const mc_player_profile* in) {
    if (uuid == nullptr || in == nullptr) {
        return MC_PD_ERR_ARG;
    }
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        pd_set_error("uuid 非法");
        return MC_PD_ERR_ARG;
    }
    const ResolvedDirs dirs = resolve_dirs();
    const std::string path = pd_join(dirs.playerdata_dir, stem + ".dat");
    mc_player_profile baseline{};
    std::vector<std::uint8_t> raw;
    Slots slots{};
    const int load_rc = load_profile_file(path, baseline, &raw, &slots);
    if (load_rc < 0) {
        pd_set_error(baseline.error);
        return load_rc;
    }

    mc_player_profile profile = *in;
    copy_cstr(profile.uuid, sizeof(profile.uuid), stem);
    profile.tag_count = baseline.tag_count;
    profile.name[sizeof(profile.name) - 1] = '\0';
    profile.spawn_world[sizeof(profile.spawn_world) - 1] = '\0';
    if (profile.has_inventory) {
        if (profile.inventory_count < 0 || profile.inventory_count > MC_PD_INVENTORY_SLOTS) {
            pd_set_error("inventory_count 非法");
            return MC_PD_ERR_ARG;
        }
        for (int i = 0; i < profile.inventory_count; ++i) {
            auto& id = profile.inventory[i].item_id;
            id[sizeof(id) - 1] = '\0';
        }
    }
    const int rc = write_profile(path, profile, &raw, &slots, nullptr, baseline.inventory,
                                 baseline.inventory_count, baseline.has_inventory);
    if (rc != MC_PD_OK) {
        pd_set_error(profile.error);
    }
    return rc;
}

extern "C" int mc_playerdata_session_begin(const char* uuid, mc_player_profile* out) {
    Session& session = tls_session();
    if (session.active) {
        pd_set_error("会话已存在（先 end/abort）");
        return MC_PD_ERR_STATE;
    }
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        pd_set_error("uuid 非法");
        return MC_PD_ERR_ARG;
    }
    const ResolvedDirs dirs = resolve_dirs();
    const std::string path = pd_join(dirs.playerdata_dir, stem + ".dat");
    mc_player_profile profile{};
    copy_cstr(profile.uuid, sizeof(profile.uuid), stem);
    std::vector<std::uint8_t> raw;
    Slots slots{};
    mc_pd_points points{};
    points.respawn.dimension = points.last_death.dimension = -1;
    const int rc = load_profile_file(path, profile, &raw, &slots, &points);
    if (rc < 0) {
        pd_set_error(profile.error);
        return rc;
    }
    InventoryPayloads baseline_payloads;
    if (!extract_inventory_payloads(raw, slots, baseline_payloads)) {
        pd_set_error("NBT: Inventory payload 扫描失败");
        return MC_PD_ERR_NBT;
    }
    copy_cstr(profile.uuid, sizeof(profile.uuid), stem);  // load 内部 memset 清零过
    session.active = true;
    session.path = path;
    session.login_ms = now_unix_ms();
    session.profile = profile;
    session.points = points;
    session.raw = std::make_shared<const PlayerImage>(std::move(raw));
    session.slots = slots;
    session.baseline_payloads = std::move(baseline_payloads);
    // fix-reconnect-state：背包基线（未变化时写回不改 Inventory 字节）。
    session.baseline_inventory_present = profile.has_inventory ? 1 : 0;
    session.baseline_inventory_count = profile.inventory_count;
    for (int i = 0; i < profile.inventory_count; ++i) {
        session.baseline_items[i] = profile.inventory[i];
    }
    if (out != nullptr) {
        *out = profile;
    }
    return rc;  // 0 = 已有存档；1 = 新玩家（无存档）
}

extern "C" int mc_playerdata_session_publish(int entity_id, const char* name) {
    auto& session = tls_session();
    if (!session.active || session.checkpoint_base) return MC_PD_ERR_STATE;
    if (entity_id <= 0 || !name || !*name) return MC_PD_ERR_ARG;
    if (session.online) return session.online->entity_id == entity_id ? MC_PD_OK : MC_PD_ERR_STATE;
    auto profile = std::make_shared<OnlineProfile>();
    profile->entity_id = entity_id;
    profile->uuid = session.profile.uuid;
    profile->name = name;
    profile->login_ms = session.login_ms;
    profile->latest = session.raw;
    auto& registry = online_profiles();
    std::lock_guard<std::mutex> guard(registry.mutex);
    auto& entry = registry.players[entity_id];
    if (!entry.expired()) return MC_PD_ERR_STATE;
    session.online = profile;
    entry = profile;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_checkpoint_begin(int entity_id, int reload) {
    auto& session = tls_session();
    if (session.active) return MC_PD_ERR_STATE;
    std::shared_ptr<OnlineProfile> profile;
    {
        auto& registry = online_profiles();
        std::lock_guard<std::mutex> guard(registry.mutex);
        const auto found = registry.players.find(entity_id);
        if (found == registry.players.end()) return MC_PD_ERR_STATE;
        profile = found->second.lock();
    }
    if (!profile) return MC_PD_ERR_STATE;
    // Do not hold this mutex during calls into Java. Recheck the immutable
    // base under the same lock when committing, including on explicit reload.
    std::lock_guard<std::mutex> guard(profile->writer);
    if (!profile->open) return MC_PD_ERR_STATE;
    int rc = mc_playerdata_session_begin(profile->uuid.c_str(), nullptr);
    if (rc < 0) return rc;
    if (reload && rc == 1) {
        session = Session();
        return 1; // no file yet
    }
    if (!reload && *session.raw != *profile->latest) {
        session = Session();
        pd_set_error("playerdata changed on disk; load it explicitly before saving");
        return MC_PD_ERR_CONFLICT;
    }
    session.online = profile;
    session.checkpoint_base = profile->latest;
    session.reload = reload != 0;
    session.login_ms = profile->login_ms;
    return mc_playerdata_session_set_name(profile->name.c_str());
}

extern "C" int mc_playerdata_checkpoint_accept(void) {
    auto& tls = tls_session();
    if (!tls.active || !tls.reload || !tls.online || !tls.checkpoint_base) return MC_PD_ERR_STATE;
    auto session = std::exchange(tls, Session{});
    auto& profile = *session.online;
    std::lock_guard<std::mutex> guard(profile.writer);
    if (!profile.open || profile.latest != session.checkpoint_base) return MC_PD_ERR_CONFLICT;
    if (*profile.latest != *session.raw) profile.latest = session.raw;
    return MC_PD_OK;
}

static void unpublish(const std::shared_ptr<OnlineProfile>& profile) {
    auto& registry = online_profiles();
    std::lock_guard<std::mutex> guard(registry.mutex);
    const auto found = registry.players.find(profile->entity_id);
    if (found != registry.players.end() && found->second.lock() == profile) {
        registry.players.erase(found);
    }
}

extern "C" int mc_playerdata_session_prepare_close(void) {
    auto& session = tls_session();
    if (!session.active || session.checkpoint_base) return MC_PD_ERR_STATE;
    auto profile = std::move(session.online);
    if (!profile) return MC_PD_OK;
    unpublish(profile);
    std::lock_guard<std::mutex> guard(profile->writer);
    profile->open = false;
    if (profile->latest == session.raw) return MC_PD_OK;
    // Finish against the last committed checkpoint, not the login image.
    // Otherwise a later return to an old value can get lost as a "no-op".
    session = Session();
    int rc = mc_playerdata_session_begin(profile->uuid.c_str(), nullptr);
    if (rc < 0) return rc;
    session.login_ms = profile->login_ms;
    if (*session.raw == *profile->latest) return MC_PD_OK;
    session = Session();
    pd_set_error("playerdata changed after the last checkpoint");
    return MC_PD_ERR_CONFLICT;
}

extern "C" std::uint64_t mc_playerdata_session_prototype_slots(void) {
    const Session& session = tls_session();
    if (!session.active || !session.slots.inv_present) {
        return 0;
    }
    const auto* data = session.raw->data() + session.slots.inv_tag_start;
    NbtScan scan(data, session.slots.inv_payload_end - session.slots.inv_tag_start);
    std::uint8_t list_type = 0;
    std::uint8_t element_type = 0;
    std::uint32_t count = 0;
    if (!scan.u8(list_type) || list_type != MC_NBT_LIST || !scan.skip_string() ||
        !scan.u8(element_type) || !scan.u32(count) || element_type != MC_NBT_COMPOUND) {
        return 0;
    }
    std::uint64_t seen = 0;
    std::uint64_t prototype = 0;
    for (std::uint32_t i = 0; i < count; ++i) {
        InventoryEntry entry;
        if (!scan_inventory_entry(scan, data, entry)) {
            return 0;
        }
        if (entry.local_slot < 0) {
            continue;
        }
        const auto bit = std::uint64_t{1} << entry.local_slot;
        if (entry.canonical_prototype && (seen & bit) == 0) {
            prototype |= bit;
        } else {
            prototype &= ~bit;
        }
        seen |= bit;
    }
    return prototype;
}

extern "C" int mc_playerdata_session_active(void) {
    return tls_session().active ? 1 : 0;
}

extern "C" int mc_playerdata_session_set_health(double health) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    session.profile.has_health = 1;
    session.profile.health = health;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_pos(double x, double y, double z) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    session.profile.has_pos = 1;
    session.profile.pos[0] = x;
    session.profile.pos[1] = y;
    session.profile.pos[2] = z;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_rotation(float yaw, float pitch) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    if (!std::isfinite(yaw) || !std::isfinite(pitch)) {
        return MC_PD_ERR_ARG;
    }
    session.profile.has_rotation = 1;
    session.profile.rotation[0] = yaw;
    session.profile.rotation[1] = pitch;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_food(int food_level) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    session.profile.has_food_level = 1;
    session.profile.food_level = food_level;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_read_points(mc_pd_points* out) {
    const Session& session = tls_session();
    if (!session.active) return MC_PD_ERR_STATE;
    if (!out) return MC_PD_ERR_ARG;
    *out = session.points;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_points(const mc_pd_points* points) {
    Session& session = tls_session();
    if (!session.active) return MC_PD_ERR_STATE;
    if (!points || (points->changed & ~3) != 0) return MC_PD_ERR_ARG;
    if ((points->changed & 1) && points->respawn.dimension != -1 && !valid_point(points->respawn)) {
        return MC_PD_ERR_ARG;
    }
    if ((points->changed & 2) && points->last_death.dimension != -1 &&
        (!valid_point(points->last_death) || points->last_death.forced != 0 ||
         points->last_death.yaw != 0 || points->last_death.pitch != 0)) return MC_PD_ERR_ARG;
    if (points->changed & 1) session.points.respawn = points->respawn;
    if (points->changed & 2) session.points.last_death = points->last_death;
    session.points.changed |= points->changed;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_portal_cooldown(void) {
    const auto& s=tls_session();
    if (!s.active) return 0;
    if (s.portal_cooldown>=0) return s.portal_cooldown;
    if (!s.raw || s.slots.cooldown_names!=1 || !s.slots.present[SLOT_PORTAL_COOLDOWN]) return 0;
    return (std::max)(0,static_cast<int>(read_be<std::int32_t>(
        s.raw->data()+s.slots.offset[SLOT_PORTAL_COOLDOWN])));
}

extern "C" int mc_playerdata_session_set_portal_cooldown(int ticks) {
    auto& s=tls_session();
    if (!s.active) return MC_PD_ERR_STATE;
    if (ticks<0) return MC_PD_ERR_ARG;
    // Avoid adding a tag to unchanged legacy profiles outside a portal.
    s.portal_cooldown=(ticks || s.slots.cooldown_names) ? ticks : -1;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_read_metabolism(float* exhaustion, int* timer) {
    const Session& session = tls_session();
    if (!session.active) return MC_PD_ERR_STATE;
    if (!exhaustion || !timer) return MC_PD_ERR_ARG;
    const auto& slots = session.slots;
    *exhaustion = 0.f;
    *timer = 0;
    if (session.food_changed) {
        *exhaustion = session.food.exhaustion;
        *timer = session.food.timer;
        return 1;
    }
    if (slots.present[SLOT_EXHAUSTION]) {
        const auto* ptr = session.raw->data() + slots.offset[SLOT_EXHAUSTION];
        if (slots.type[SLOT_EXHAUSTION] == MC_NBT_FLOAT) {
            const auto bits = read_be<std::uint32_t>(ptr);
            std::memcpy(exhaustion, &bits, sizeof(bits));
        } else *exhaustion = static_cast<float>(read_be<std::int32_t>(ptr));
        if (!std::isfinite(*exhaustion) || *exhaustion < 0 || *exhaustion > 40) *exhaustion = 0.f;
    }
    if (slots.present[SLOT_FOOD_TIMER]) {
        *timer = std::max(0, static_cast<int>(read_be<std::int32_t>(
            session.raw->data() + slots.offset[SLOT_FOOD_TIMER])));
    }
    return slots.present[SLOT_EXHAUSTION] || slots.present[SLOT_FOOD_TIMER] ? 1 : 0;
}

extern "C" int mc_playerdata_session_set_metabolism(float saturation, float exhaustion, int timer) {
    Session& session = tls_session();
    if (!session.active) return MC_PD_ERR_STATE;
    if (!std::isfinite(saturation) || saturation < 0 || saturation > 20 ||
        !std::isfinite(exhaustion) || exhaustion < 0 || exhaustion > 40 || timer < 0) {
        return MC_PD_ERR_ARG;
    }
    session.profile.has_food_saturation = 1;
    session.profile.food_saturation = saturation;
    session.food = {exhaustion, timer};
    session.food_changed = true;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_xp(int level, int total, double progress) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    session.profile.has_xp_level = 1;
    session.profile.xp_level = level;
    session.profile.has_xp_total = 1;
    session.profile.xp_total = total;
    session.profile.has_xp_p = 1;
    session.profile.xp_p = progress;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_name(const char* name) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    if (name == nullptr) {
        return MC_PD_ERR_ARG;
    }
    session.profile.has_name = 1;
    copy_cstr(session.profile.name, sizeof(session.profile.name), std::string(name));
    return MC_PD_OK;
}

extern "C" const std::uint8_t* mc_playerdata_session_inventory_payload(int local_slot,
                                                                        std::size_t* size) {
    if (size != nullptr) {
        *size = 0;
    }
    const Session& session = tls_session();
    if (!session.active || local_slot < 0 || local_slot >= MC_PD_INVENTORY_SLOTS) {
        return nullptr;
    }
    if (!session.authoritative_inventory) {
        // The legacy setter keeps original extras only for a retained slot and item id.
        const mc_pd_item* current = nullptr;
        for (int i = 0; i < session.profile.inventory_count; ++i) {
            const auto& item = session.profile.inventory[i];
            if (item.local_slot == local_slot && item.count > 0 && item.item_id[0] != '\0') {
                current = &item;
            }
        }
        bool retained = false;
        for (int i = 0; current && i < session.baseline_inventory_count; ++i) {
            const auto& item = session.baseline_items[i];
            if (item.local_slot == local_slot &&
                std::strncmp(item.item_id, current->item_id, MC_PD_ITEM_ID_CAP) == 0) {
                retained = true;
                break;
            }
        }
        if (!retained) {
            return nullptr;
        }
    }
    const auto& payload = session.authoritative_inventory ? session.inventory_payloads[local_slot]
                                                         : session.baseline_payloads[local_slot];
    if (size != nullptr) {
        *size = payload.size();
    }
    return payload.empty() ? nullptr : payload.data();
}

extern "C" int mc_playerdata_session_set_inventory_payloads(const mc_pd_item* items, int count,
                                                             const std::uint8_t* const* payloads,
                                                             const std::size_t* sizes) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    if (count < 0 || count > MC_PD_INVENTORY_SLOTS ||
        (count > 0 && (!items || !payloads || !sizes))) {
        return MC_PD_ERR_ARG;
    }
    InventoryPayloads incoming;
    std::array<mc_pd_item, MC_PD_INVENTORY_SLOTS> copied_items{};
    bool seen[MC_PD_INVENTORY_SLOTS] = {};
    std::size_t total_size = 0;
    try {
        for (int i = 0; i < count; ++i) {
            const auto& item = items[i];
            if (item.local_slot < 0 || item.local_slot >= MC_PD_INVENTORY_SLOTS ||
                seen[item.local_slot] || item.count <= 0 || item.count > 127 ||
                item.item_id[0] == '\0' || !std::memchr(item.item_id, 0, sizeof(item.item_id))) {
                return MC_PD_ERR_ARG;
            }
            const auto* data = payloads[i];
            const auto size = sizes[i];
            if ((data == nullptr) != (size == 0)) {
                return MC_PD_ERR_ARG;
            }
            if (size > kMaxNbtBytes - total_size) {
                return MC_PD_ERR_CAPACITY;
            }
            total_size += size;
            if (data != nullptr) {
                const int rc = validate_inventory_payload(data, size);
                if (rc != MC_PD_OK) {
                    return rc;
                }
                // Normalize an explicitly encoded empty compound to the empty payload.
                if (size > kPayloadHeaderSize + 1) {
                    incoming[item.local_slot].assign(data, data + size);
                }
            }
            copied_items[i] = item;
            seen[item.local_slot] = true;
        }
    } catch (const std::bad_alloc&) {
        return MC_PD_ERR_CAPACITY;
    }
    session.profile.has_inventory = 1;
    session.profile.inventory_count = count;
    std::copy(copied_items.begin(), copied_items.end(), session.profile.inventory);
    session.inventory_payloads = std::move(incoming);
    session.authoritative_inventory = true;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_inventory(const mc_pd_item* items, int count) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    if (count < 0 || count > MC_PD_INVENTORY_SLOTS || (count > 0 && items == nullptr)) {
        return MC_PD_ERR_ARG;
    }
    session.profile.has_inventory = 1;
    session.profile.inventory_count = count;
    for (int i = 0; i < count; ++i) {
        session.profile.inventory[i] = items[i];
    }
    session.inventory_payloads = {};
    session.authoritative_inventory = false;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_selected_slot(int slot) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    session.profile.has_selected_item_slot = 1;
    session.profile.selected_item_slot = (slot >= 0 && slot <= 8) ? slot : 0;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_game_type(int game_type) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    session.profile.has_game_type = 1;
    session.profile.game_type = (game_type >= 0 && game_type <= 3) ? game_type : 0;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_set_dimension(int dimension_id) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    if (dimension_id < 0 || dimension_id > 2) {
        return MC_PD_ERR_ARG;
    }
    session.profile.has_dimension = 1;
    session.profile.dimension_id = dimension_id;
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_read_document(int field, const std::uint8_t** data, std::size_t* size) {
    if (!document_field(field) || !data || !size) return MC_PD_ERR_ARG;
    const auto& session = tls_session();
    if (!session.active) return MC_PD_ERR_STATE;
    return read_document(field, *session.raw, session.slots, data, size);
}

extern "C" int mc_playerdata_session_set_document(int field, const std::uint8_t* data, std::size_t size) {
    if (!document_field(field)) return MC_PD_ERR_ARG;
    auto& session = tls_session();
    if (!session.active) return MC_PD_ERR_STATE;
    if (size) {
        int valid = validate_document(field, data, size);
        if (valid != MC_PD_OK) return valid;
    }
    const std::uint8_t* original = nullptr;
    std::size_t length = 0;
    int found = read_document(field, *session.raw, session.slots, &original, &length);
    if (found < 0) return found;
    auto& change = session.documents[field];
    if (size == length && (!size || std::memcmp(data, original, size) == 0)) {
        change.reset();
    } else {
        try {
            if (size) change.emplace(data, data + size);
            else change.emplace();
        } catch (const std::bad_alloc&) {
            return MC_PD_ERR_CAPACITY;
        }
    }
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_read_recipe_book(const std::uint8_t** data,
                                                        std::size_t* size) {
    if (data == nullptr || size == nullptr) {
        return MC_PD_ERR_ARG;
    }
    const Session& session = tls_session();
    *data = nullptr;
    *size = 0;
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    return read_recipe_book(*session.raw, session.slots, data, size);
}

extern "C" int mc_playerdata_session_set_recipe_book(const std::uint8_t* data,
                                                       std::size_t size) {
    Session& session = tls_session();
    if (!session.active) {
        return MC_PD_ERR_STATE;
    }
    if (data == nullptr) {
        return size == 0 ? MC_PD_OK : MC_PD_ERR_ARG;
    }
    const int valid = validate_recipe_book(data, size);
    if (valid != MC_PD_OK) {
        return valid;
    }
    const std::uint8_t* original = nullptr;
    std::size_t original_size = 0;
    const int found = read_recipe_book(*session.raw, session.slots, &original, &original_size);
    if (found < 0) {
        return found;
    }
    if (found == 1 && size == original_size && std::memcmp(data, original, size) == 0) {
        session.updated_recipe_book.clear();
        return MC_PD_OK;
    }
    try {
        session.updated_recipe_book.assign(data, data + size);
    } catch (const std::bad_alloc&) {
        return MC_PD_ERR_CAPACITY;
    }
    return MC_PD_OK;
}

extern "C" int mc_playerdata_session_snapshot(mc_player_profile* out) {
    Session& session = tls_session();
    if (!session.active) {
        return 0;
    }
    if (out != nullptr) {
        *out = session.profile;
    }
    return 1;
}

extern "C" int mc_playerdata_session_info(int* out_has_file, int* out_tag_count,
                                          int64_t* out_nbt_bytes) {
    Session& session = tls_session();
    if (!session.active) {
        if (out_has_file != nullptr) {
            *out_has_file = 0;
        }
        if (out_tag_count != nullptr) {
            *out_tag_count = 0;
        }
        if (out_nbt_bytes != nullptr) {
            *out_nbt_bytes = 0;
        }
        return 0;
    }
    if (out_has_file != nullptr) {
        *out_has_file = session.profile.valid != 0 ? 1 : 0;
    }
    if (out_tag_count != nullptr) {
        *out_tag_count = session.profile.tag_count;
    }
    if (out_nbt_bytes != nullptr) {
        *out_nbt_bytes = session.profile.nbt_bytes;
    }
    return 1;
}

extern "C" int mc_playerdata_session_end(mc_player_profile* out_after) {
    auto& tls = tls_session();
    if (!tls.active) return 1;
    if (tls.reload || (tls.online && !tls.checkpoint_base)) return MC_PD_ERR_STATE;
    auto session = std::exchange(tls, Session{});
    std::unique_lock<std::mutex> guard;
    std::shared_ptr<PlayerImage> written;
    if (session.online) {
        guard = std::unique_lock<std::mutex>(session.online->writer);
        if (!session.online->open || session.online->latest != session.checkpoint_base) {
            pd_set_error("playerdata session closed or superseded");
            return MC_PD_ERR_CONFLICT;
        }
        written = std::make_shared<PlayerImage>();
    }
    const int64_t now = now_unix_ms();
    // vanilla 退出时刷新时间戳（真实写回的变化字段）
    session.profile.has_last_played = 1;
    session.profile.last_played_ms = now;
    if (!session.profile.has_first_played) {
        session.profile.has_first_played = 1;
        session.profile.first_played_ms = session.login_ms;
    }
    session.profile.has_last_login = 1;
    session.profile.last_login_ms = session.login_ms;
    session.profile.has_last_seen = 1;
    session.profile.last_seen_ms = now;
    if (!session.profile.has_name && out_after != nullptr && out_after->has_name) {
        session.profile.has_name = 1;
        copy_cstr(session.profile.name, sizeof(session.profile.name), out_after->name);
    }
    const int rc = write_profile(
        session.path, session.profile, session.raw.get(), &session.slots, out_after,
        session.baseline_items, session.baseline_inventory_count, session.baseline_inventory_present,
        session.authoritative_inventory ? &session.inventory_payloads : nullptr,
        session.authoritative_inventory ? &session.baseline_payloads : nullptr,
        session.updated_recipe_book.empty() ? nullptr : &session.updated_recipe_book,
        session.food_changed ? &session.food : nullptr,
        session.points.changed ? &session.points : nullptr, &session.documents, written.get(),session.portal_cooldown);
    if (rc != MC_PD_OK) pd_set_error(session.profile.error);
    else if (session.online) session.online->latest = std::move(written);
    return rc;
}

extern "C" void mc_playerdata_session_abort(void) {
    auto session = std::exchange(tls_session(), Session{});
    if (session.online && !session.checkpoint_base) {
        unpublish(session.online);
        std::lock_guard<std::mutex> guard(session.online->writer);
        session.online->open = false;
    }
}

// ------------------------------------------------------------------ 统计
extern "C" int mc_stats_get(const char* uuid, const char* category, const char* key,
                            int64_t* out_value) {
    if (uuid == nullptr || category == nullptr || key == nullptr || out_value == nullptr) {
        return MC_PD_ERR_ARG;
    }
    std::string path;
    std::string err;
    const int path_rc = stats_file_path_for(uuid, path, err);
    if (path_rc != MC_PD_OK) {
        pd_set_error(err.c_str());
        return path_rc;
    }
    StatsDoc doc;
    const int rc = load_stats_doc(path, doc, err);
    if (rc < 0) {
        pd_set_error(err.empty() ? "stats 解析失败" : err.c_str());
        return rc;
    }
    for (const StatCategory& cat : doc.categories) {
        if (cat.name != category) {
            continue;
        }
        for (const StatEntry& entry : cat.entries) {
            if (entry.key == key) {
                *out_value = entry.value;
                return 1;
            }
        }
    }
    *out_value = 0;
    return 0;
}

extern "C" int mc_stats_set(const char* uuid, const char* category, const char* key,
                            int64_t value) {
    if (uuid == nullptr || category == nullptr || key == nullptr) {
        return MC_PD_ERR_ARG;
    }
    std::string path;
    std::string err;
    const int path_rc = stats_file_path_for(uuid, path, err);
    if (path_rc != MC_PD_OK) {
        pd_set_error(err.c_str());
        return path_rc;
    }
    StatsDoc doc;
    const int rc = load_stats_doc(path, doc, err);
    if (rc < 0) {
        pd_set_error(err.empty() ? "stats 解析失败" : err.c_str());
        return rc;
    }
    StatCategory* target = nullptr;
    for (StatCategory& cat : doc.categories) {
        if (cat.name == category) {
            target = &cat;
            break;
        }
    }
    if (target == nullptr) {
        StatCategory cat;
        cat.name = category;
        doc.categories.push_back(std::move(cat));
        target = &doc.categories.back();
    }
    bool found = false;
    for (StatEntry& entry : target->entries) {
        if (entry.key == key) {
            entry.value = value;
            found = true;
            break;
        }
    }
    if (!found) {
        StatEntry entry;
        entry.key = key;
        entry.value = value;
        target->entries.push_back(std::move(entry));
    }
    const std::string text = stats_doc_to_json(doc);
    std::vector<std::uint8_t> bytes(text.begin(), text.end());
    if (!write_binary_atomic(path, bytes, err)) {
        pd_set_errorf("stats 写回失败: %s", err.c_str());
        return MC_PD_ERR_IO;
    }
    return MC_PD_OK;
}

extern "C" int mc_stats_exists(const char* uuid) {
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        return -1;
    }
    const ResolvedDirs dirs = resolve_dirs();
    std::error_code ec;
    const bool exists =
        std::filesystem::is_regular_file(pd_join(dirs.stats_dir, stem + ".json"), ec);
    return (!ec && exists) ? 1 : 0;
}

extern "C" int mc_stats_count(const char* uuid, int* out_count) {
    if (uuid == nullptr || out_count == nullptr) {
        return MC_PD_ERR_ARG;
    }
    std::string path;
    std::string err;
    const int path_rc = stats_file_path_for(uuid, path, err);
    if (path_rc != MC_PD_OK) {
        pd_set_error(err.c_str());
        return path_rc;
    }
    StatsDoc doc;
    const int rc = load_stats_doc(path, doc, err);
    if (rc < 0) {
        return rc;
    }
    int count = 0;
    for (const StatCategory& cat : doc.categories) {
        count += static_cast<int>(cat.entries.size());
    }
    *out_count = count;
    return rc;  // 0 = 有文件；1 = 无文件（count=0）
}

// ------------------------------------------------------------------ usercache
extern "C" int mc_usercache_lookup_name(const char* uuid, char* name_out, size_t cap) {
    if (uuid == nullptr || name_out == nullptr || cap == 0) {
        return MC_PD_ERR_ARG;
    }
    const std::string stem = uuid_file_stem(uuid);
    if (stem.empty()) {
        return MC_PD_ERR_ARG;
    }
    std::vector<UserCacheEntry> entries;
    std::string err;
    const int rc = load_usercache(entries, err);
    if (rc < 0) {
        pd_set_error(err.c_str());
        return rc;
    }
    for (const UserCacheEntry& entry : entries) {
        const std::string entry_stem = uuid_file_stem(entry.uuid.c_str());
        if (!entry_stem.empty() && entry_stem == stem) {
            copy_cstr(name_out, cap, entry.name);
            return 1;
        }
    }
    name_out[0] = '\0';
    return 0;
}

extern "C" int mc_usercache_lookup_uuid(const char* name, char* uuid_out, size_t cap) {
    if (name == nullptr || uuid_out == nullptr || cap == 0) {
        return MC_PD_ERR_ARG;
    }
    std::vector<UserCacheEntry> entries;
    std::string err;
    const int rc = load_usercache(entries, err);
    if (rc < 0) {
        pd_set_error(err.c_str());
        return rc;
    }
    const std::string wanted = name;
    for (const UserCacheEntry& entry : entries) {
        if (entry.name.size() != wanted.size()) {
            continue;
        }
        bool equal = true;
        for (std::size_t i = 0; i < wanted.size(); ++i) {
            char a = entry.name[i];
            char b = wanted[i];
            if (a >= 'A' && a <= 'Z') {
                a = static_cast<char>(a - 'A' + 'a');
            }
            if (b >= 'A' && b <= 'Z') {
                b = static_cast<char>(b - 'A' + 'a');
            }
            if (a != b) {
                equal = false;
                break;
            }
        }
        if (!equal) {
            continue;
        }
        const std::string stem = uuid_file_stem(entry.uuid.c_str());
        if (stem.empty()) {
            continue;
        }
        copy_cstr(uuid_out, cap, stem);
        return 1;
    }
    uuid_out[0] = '\0';
    return 0;
}

extern "C" int mc_usercache_count(void) {
    std::vector<UserCacheEntry> entries;
    std::string err;
    const int rc = load_usercache(entries, err);
    if (rc < 0) {
        pd_set_error(err.c_str());
        return rc;
    }
    return static_cast<int>(entries.size());
}

// ------------------------------------------------------------------ 基准
extern "C" int64_t mc_playerdata_bench_read(const char* path, int iterations) {
    if (path == nullptr || iterations <= 0) {
        return -1;
    }
    const auto start = std::chrono::steady_clock::now();
    for (int i = 0; i < iterations; ++i) {
        mc_player_profile profile{};
        if (load_profile_file(path, profile, nullptr, nullptr) < 0) {
            return -1;
        }
    }
    const auto end = std::chrono::steady_clock::now();
    return std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count();
}

extern "C" int64_t mc_stats_bench_get(const char* uuid, const char* category,
                                      const char* key, int iterations) {
    if (uuid == nullptr || category == nullptr || key == nullptr || iterations <= 0) {
        return -1;
    }
    const auto start = std::chrono::steady_clock::now();
    for (int i = 0; i < iterations; ++i) {
        std::int64_t value = 0;
        if (mc_stats_get(uuid, category, key, &value) < 0) {
            return -1;
        }
    }
    const auto end = std::chrono::steady_clock::now();
    return std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count();
}


// ============================================================================
//  JNI 面（Java → C++ 唯一入口）
//
//  绑定方式：bridge DLL 导出 Java_com_mcchajian_rt_playerdata_NativePlayerData_*
//  （符号名即 JNI 短名），Java 侧 NativePlayerData.ensureLoaded() 先用宿主
//  RegisterNatives 探测、失败再 System.load 桥库 —— 与 gen_nms.shadow.ShadowMemory
//  的"宿主优先 / 独立运行回退"同一模式（宿主不注册本类，独立运行走 System.load）。
//
//  铁律：任何 C++ 异常都不得越过 JNI 边界（每个入口 try/catch 兜底）。
// ============================================================================
#ifndef MC_PD_NO_JNI
namespace {

std::string jstr_to_utf8(JNIEnv* env, jstring value) {
    if (env == nullptr || value == nullptr) {
        return {};
    }
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) {
        return {};
    }
    std::string out(chars);
    env->ReleaseStringUTFChars(value, chars);
    return out;
}

jstring utf8_to_jstr(JNIEnv* env, const std::string& value) {
    if (env == nullptr) {
        return nullptr;
    }
    return env->NewStringUTF(value.c_str());
}

jobjectArray to_string_array(JNIEnv* env, const std::vector<std::string>& values) {
    if (env == nullptr) {
        return nullptr;
    }
    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr) {
        return nullptr;
    }
    jobjectArray array =
        env->NewObjectArray(static_cast<jsize>(values.size()), string_class, nullptr);
    if (array == nullptr) {
        return nullptr;
    }
    for (std::size_t i = 0; i < values.size(); ++i) {
        jstring item = env->NewStringUTF(values[i].c_str());
        if (item == nullptr) {
            return nullptr;
        }
        env->SetObjectArrayElement(array, static_cast<jsize>(i), item);
        env->DeleteLocalRef(item);
    }
    return array;
}

std::vector<std::string> ban_entry_fields(const mc_bans_entry& entry) {
    std::vector<std::string> fields;
    fields.emplace_back(entry.uuid);
    fields.emplace_back(entry.name);
    fields.emplace_back(std::to_string(entry.created_ms));
    fields.emplace_back(std::to_string(entry.expires_ms));
    fields.emplace_back(entry.source);
    fields.emplace_back(entry.reason);
    return fields;
}

std::vector<std::string> ban_ip_entry_fields(const mc_bans_entry& entry) {
    std::vector<std::string> fields;
    fields.emplace_back(entry.ip);
    fields.emplace_back(entry.created_ms > 0 ? std::to_string(entry.created_ms) : "0");
    fields.emplace_back(std::to_string(entry.expires_ms));
    fields.emplace_back(entry.source);
    fields.emplace_back(entry.reason);
    fields.emplace_back(entry.expired != 0 ? "1" : "0");
    return fields;
}

}  // namespace

extern "C" {

// ---- 生命周期 / 配置 ----
JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeInit(
    JNIEnv* env, jclass, jstring server_dir, jstring level_name, jint white_list_enabled) {
    try {
        const std::string dir = jstr_to_utf8(env, server_dir);
        const std::string level = jstr_to_utf8(env, level_name);
        const char* dir_ptr = dir.empty() ? nullptr : dir.c_str();
        const char* level_ptr = level.empty() ? nullptr : level.c_str();
        const int bans_rc = mc_bans_configure(dir_ptr, level_ptr, nullptr,
                                              static_cast<int>(white_list_enabled));
        const int pd_rc = mc_playerdata_configure(dir_ptr, level_ptr);
        if (bans_rc != MC_BANS_OK) {
            return static_cast<jint>(bans_rc);
        }
        return static_cast<jint>(pd_rc);
    } catch (...) {
        return static_cast<jint>(MC_PD_ERR_IO);
    }
}

JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeBansReload(
    JNIEnv*, jclass) {
    try {
        return static_cast<jint>(mc_bans_reload());
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jstring JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeBansLastError(
    JNIEnv* env, jclass) {
    try {
        return utf8_to_jstr(env, std::string(mc_bans_last_error()));
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jstring JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativePlayerdataLastError(JNIEnv* env,
                                                                           jclass) {
    try {
        return utf8_to_jstr(env, std::string(mc_playerdata_last_error()));
    } catch (...) {
        return nullptr;
    }
}

// ---- 登录检查 / 封禁查询 ----
JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeLoginCheck(
    JNIEnv* env, jclass, jstring uuid, jstring name, jstring ip) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        const std::string ip_text = jstr_to_utf8(env, ip);
        std::uint8_t raw[16] = {};
        if (mc_bans_uuid_parse(uuid_text.c_str(), raw) == 0) {
            return static_cast<jint>(MC_BANS_ERR_ARG);
        }
        return static_cast<jint>(mc_bans_login_check(
            raw, name_text.empty() ? nullptr : name_text.c_str(),
            ip_text.empty() ? nullptr : ip_text.c_str(), 0));
    } catch (...) {
        return static_cast<jint>(MC_BANS_DENY_NO_DATA);
    }
}

JNIEXPORT jstring JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeDescribeDenial(JNIEnv* env, jclass,
                                                                      jint code,
                                                                      jstring uuid,
                                                                      jstring name,
                                                                      jstring ip) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        const std::string ip_text = jstr_to_utf8(env, ip);
        std::uint8_t raw[16] = {};
        const bool have_uuid = mc_bans_uuid_parse(uuid_text.c_str(), raw) != 0;
        char buffer[MC_BANS_DENIAL_CAP] = {};
        (void)mc_bans_describe_denial(static_cast<int>(code),
                                      have_uuid ? raw : nullptr,
                                      name_text.empty() ? nullptr : name_text.c_str(),
                                      ip_text.empty() ? nullptr : ip_text.c_str(), buffer,
                                      sizeof(buffer));
        return utf8_to_jstr(env, std::string(buffer));
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeIsPlayerBanned(JNIEnv* env, jclass,
                                                                      jstring uuid,
                                                                      jstring name) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        std::uint8_t raw[16] = {};
        if (mc_bans_uuid_parse(uuid_text.c_str(), raw) == 0) {
            return JNI_FALSE;
        }
        return mc_bans_is_player_banned(
                   raw, name_text.empty() ? nullptr : name_text.c_str()) != 0
                   ? JNI_TRUE
                   : JNI_FALSE;
    } catch (...) {
        return JNI_TRUE;  // fail-closed
    }
}

JNIEXPORT jboolean JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeIsIpBanned(JNIEnv* env, jclass,
                                                                  jstring ip) {
    try {
        const std::string ip_text = jstr_to_utf8(env, ip);
        return mc_bans_is_ip_banned(ip_text.c_str()) != 0 ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_TRUE;
    }
}

JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeBansCounts(
    JNIEnv* env, jclass, jintArray out_array) {
    try {
        int players = 0;
        int ips = 0;
        int whitelist = 0;
        const int rc = mc_bans_counts(&players, &ips, &whitelist);
        if (out_array != nullptr && env != nullptr) {
            const jint values[3] = {static_cast<jint>(players), static_cast<jint>(ips),
                                    static_cast<jint>(whitelist)};
            env->SetIntArrayRegion(out_array, 0, 3, values);
        }
        return static_cast<jint>(rc);
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

// ---- 封禁修改（写回文件） ----
JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeAddPlayerBan(
    JNIEnv* env, jclass, jstring uuid, jstring name, jstring source, jstring reason,
    jlong expires_ms) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        const std::string source_text = jstr_to_utf8(env, source);
        const std::string reason_text = jstr_to_utf8(env, reason);
        return static_cast<jint>(mc_bans_add_player(
            uuid_text.c_str(), name_text.c_str(),
            source_text.empty() ? nullptr : source_text.c_str(),
            reason_text.empty() ? nullptr : reason_text.c_str(),
            static_cast<int64_t>(expires_ms)));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeAddPlayerBanFull(
    JNIEnv* env, jclass, jstring uuid, jstring name, jstring source, jstring reason,
    jlong created_ms, jlong expires_ms) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        const std::string source_text = jstr_to_utf8(env, source);
        const std::string reason_text = jstr_to_utf8(env, reason);
        return static_cast<jint>(mc_bans_add_player_full(
            uuid_text.c_str(), name_text.c_str(),
            source_text.empty() ? nullptr : source_text.c_str(),
            reason_text.empty() ? nullptr : reason_text.c_str(),
            static_cast<int64_t>(created_ms), static_cast<int64_t>(expires_ms)));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeAddIpBanFull(
    JNIEnv* env, jclass, jstring ip, jstring source, jstring reason, jlong created_ms,
    jlong expires_ms) {
    try {
        const std::string ip_text = jstr_to_utf8(env, ip);
        const std::string source_text = jstr_to_utf8(env, source);
        const std::string reason_text = jstr_to_utf8(env, reason);
        return static_cast<jint>(mc_bans_add_ip_full(
            ip_text.c_str(), source_text.empty() ? nullptr : source_text.c_str(),
            reason_text.empty() ? nullptr : reason_text.c_str(),
            static_cast<int64_t>(created_ms), static_cast<int64_t>(expires_ms)));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeRemovePlayerBan(JNIEnv* env, jclass,
                                                                       jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        return static_cast<jint>(mc_bans_remove_player(uuid_text.c_str()));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeAddIpBan(
    JNIEnv* env, jclass, jstring ip, jstring source, jstring reason, jlong expires_ms) {
    try {
        const std::string ip_text = jstr_to_utf8(env, ip);
        const std::string source_text = jstr_to_utf8(env, source);
        const std::string reason_text = jstr_to_utf8(env, reason);
        return static_cast<jint>(mc_bans_add_ip(
            ip_text.c_str(), source_text.empty() ? nullptr : source_text.c_str(),
            reason_text.empty() ? nullptr : reason_text.c_str(),
            static_cast<int64_t>(expires_ms)));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeRemoveIpBan(
    JNIEnv* env, jclass, jstring ip) {
    try {
        const std::string ip_text = jstr_to_utf8(env, ip);
        return static_cast<jint>(mc_bans_remove_ip(ip_text.c_str()));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

// ---- 列表（扁平 String[]：玩家/IP 每条 6 字段，白名单每条 2 字段） ----
JNIEXPORT jobjectArray JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeListPlayerBans(JNIEnv* env, jclass) {
    try {
        const int count = mc_bans_list_players(nullptr, 0);
        if (count < 0) {
            return to_string_array(env, {});
        }
        std::vector<mc_bans_entry> entries(static_cast<std::size_t>(count));
        const int filled = mc_bans_list_players(entries.data(), count);
        std::vector<std::string> out;
        out.reserve(static_cast<std::size_t>(std::max(0, filled)) * 6U);
        for (int i = 0; i < filled; ++i) {
            const auto fields = ban_entry_fields(entries[static_cast<std::size_t>(i)]);
            out.insert(out.end(), fields.begin(), fields.end());
        }
        return to_string_array(env, out);
    } catch (...) {
        return to_string_array(env, {});
    }
}

JNIEXPORT jobjectArray JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeListIpBans(JNIEnv* env, jclass) {
    try {
        const int count = mc_bans_list_ips(nullptr, 0);
        if (count < 0) {
            return to_string_array(env, {});
        }
        std::vector<mc_bans_entry> entries(static_cast<std::size_t>(count));
        const int filled = mc_bans_list_ips(entries.data(), count);
        std::vector<std::string> out;
        out.reserve(static_cast<std::size_t>(std::max(0, filled)) * 6U);
        for (int i = 0; i < filled; ++i) {
            const auto fields = ban_ip_entry_fields(entries[static_cast<std::size_t>(i)]);
            out.insert(out.end(), fields.begin(), fields.end());
        }
        return to_string_array(env, out);
    } catch (...) {
        return to_string_array(env, {});
    }
}

JNIEXPORT jobjectArray JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeListWhitelist(JNIEnv* env, jclass) {
    try {
        const int count = mc_bans_list_whitelist(nullptr, 0);
        if (count < 0) {
            return to_string_array(env, {});
        }
        std::vector<mc_bans_entry> entries(static_cast<std::size_t>(count));
        const int filled = mc_bans_list_whitelist(entries.data(), count);
        std::vector<std::string> out;
        out.reserve(static_cast<std::size_t>(std::max(0, filled)) * 2U);
        for (int i = 0; i < filled; ++i) {
            out.emplace_back(entries[static_cast<std::size_t>(i)].uuid);
            out.emplace_back(entries[static_cast<std::size_t>(i)].name);
        }
        return to_string_array(env, out);
    } catch (...) {
        return to_string_array(env, {});
    }
}

// ---- 白名单 ----
JNIEXPORT jboolean JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeWhitelistContains(JNIEnv* env,
                                                                          jclass, jstring uuid,
                                                                          jstring name) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        std::uint8_t raw[16] = {};
        if (mc_bans_uuid_parse(uuid_text.c_str(), raw) == 0) {
            return JNI_FALSE;
        }
        return mc_bans_whitelist_contains(
                   raw, name_text.empty() ? nullptr : name_text.c_str()) != 0
                   ? JNI_TRUE
                   : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeWhitelistAdd(JNIEnv* env, jclass,
                                                                     jstring uuid,
                                                                     jstring name) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        return static_cast<jint>(
            mc_bans_whitelist_add(uuid_text.c_str(), name_text.c_str()));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeWhitelistRemove(JNIEnv* env, jclass,
                                                                        jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        return static_cast<jint>(mc_bans_whitelist_remove(uuid_text.c_str()));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeWhiteListEnabled(JNIEnv*, jclass) {
    try {
        return mc_bans_white_list_enabled() != 0 ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_TRUE;
    }
}

JNIEXPORT jint JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeSetWhiteList(JNIEnv*, jclass,
                                                                     jboolean enabled) {
    try {
        return static_cast<jint>(mc_bans_set_white_list(enabled != JNI_FALSE ? 1 : 0));
    } catch (...) {
        return static_cast<jint>(MC_BANS_ERR_STATE);
    }
}

// ---- 性能基准：登录路径封禁检查 ns/op ----
JNIEXPORT jlong JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeBenchLoginCheck(
    JNIEnv* env, jclass, jstring uuid, jstring name, jstring ip, jint iterations) {
    try {
        if (iterations <= 0) {
            return -1;
        }
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string name_text = jstr_to_utf8(env, name);
        const std::string ip_text = jstr_to_utf8(env, ip);
        std::uint8_t raw[16] = {};
        if (mc_bans_uuid_parse(uuid_text.c_str(), raw) == 0) {
            return -1;
        }
        const char* name_ptr = name_text.empty() ? nullptr : name_text.c_str();
        const char* ip_ptr = ip_text.empty() ? nullptr : ip_text.c_str();
        // 预热（首次调用会懒装载）
        (void)mc_bans_login_check(raw, name_ptr, ip_ptr, 0);
        const auto start = std::chrono::steady_clock::now();
        for (int i = 0; i < iterations; ++i) {
            (void)mc_bans_login_check(raw, name_ptr, ip_ptr, 0);
        }
        const auto end = std::chrono::steady_clock::now();
        return static_cast<jlong>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(end - start).count());
    } catch (...) {
        return -1;
    }
}

// ---- 玩家存档 ----
namespace {

void append_profile_fields(const mc_player_profile& profile,
                           std::vector<std::string>& out) {
    out.emplace_back(profile.valid != 0 ? "1" : "0");
    out.emplace_back(profile.name);
    out.emplace_back(std::to_string(profile.has_first_played ? profile.first_played_ms : 0));
    out.emplace_back(std::to_string(profile.has_last_played ? profile.last_played_ms : 0));
    out.emplace_back(std::to_string(profile.has_last_login ? profile.last_login_ms : 0));
    out.emplace_back(std::to_string(profile.has_last_seen ? profile.last_seen_ms : 0));
    out.emplace_back(std::to_string(profile.has_health ? profile.health : 0.0));
    out.emplace_back(std::to_string(profile.has_food_level ? profile.food_level : 0));
    out.emplace_back(std::to_string(profile.has_xp_level ? profile.xp_level : 0));
    out.emplace_back(std::to_string(profile.has_pos ? profile.pos[0] : 0.0));
    out.emplace_back(std::to_string(profile.has_pos ? profile.pos[1] : 0.0));
    out.emplace_back(std::to_string(profile.has_pos ? profile.pos[2] : 0.0));
    out.emplace_back(std::to_string(profile.tag_count));
    out.emplace_back(profile.has_spawn != 0 ? "1" : "0");
    out.emplace_back(std::to_string(profile.has_spawn ? profile.spawn[0] : 0));
    out.emplace_back(std::to_string(profile.has_spawn ? profile.spawn[1] : 0));
    out.emplace_back(std::to_string(profile.has_spawn ? profile.spawn[2] : 0));
    out.emplace_back(profile.spawn_world);
    out.emplace_back(std::to_string(profile.has_game_type ? profile.game_type : 0));
    out.emplace_back(std::to_string(profile.nbt_bytes));
    out.emplace_back(std::to_string(profile.file_size));
    out.emplace_back(std::to_string(profile.file_mtime_ms));
    out.emplace_back(profile.has_xp_total ? std::to_string(profile.xp_total) : "0");
    out.emplace_back(profile.has_xp_p ? std::to_string(profile.xp_p) : "0");
    out.emplace_back(profile.has_rotation ? std::to_string(profile.rotation[0]) : "0");
    out.emplace_back(profile.has_rotation ? std::to_string(profile.rotation[1]) : "0");
    out.emplace_back(profile.has_food_saturation ? std::to_string(profile.food_saturation)
                                                 : "0");
    // 显式 has_* 标记（health=0 / food=0 是合法值，不能用 0 当"缺失"哨兵）
    out.emplace_back(profile.error);
    out.emplace_back(profile.has_name ? "1" : "0");
    out.emplace_back(profile.has_first_played ? "1" : "0");
    out.emplace_back(profile.has_last_played ? "1" : "0");
    out.emplace_back(profile.has_last_login ? "1" : "0");
    out.emplace_back(profile.has_last_seen ? "1" : "0");
    out.emplace_back(profile.has_health ? "1" : "0");
    out.emplace_back(profile.has_food_level ? "1" : "0");
    out.emplace_back(profile.has_xp_level ? "1" : "0");
    out.emplace_back(profile.has_pos ? "1" : "0");
    out.emplace_back(profile.has_game_type ? "1" : "0");
    out.emplace_back(profile.has_xp_total ? "1" : "0");
    out.emplace_back(profile.has_xp_p ? "1" : "0");
    out.emplace_back(profile.has_rotation ? "1" : "0");
    out.emplace_back(profile.has_food_saturation ? "1" : "0");
    out.emplace_back(profile.has_dimension ? "1" : "0");
    out.emplace_back(std::to_string(profile.dimension_id));
}

}  // namespace

JNIEXPORT jobjectArray JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativePlayerdataRead(JNIEnv* env, jclass,
                                                                      jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        mc_player_profile profile{};
        const int rc = mc_playerdata_read(uuid_text.c_str(), &profile);
        std::vector<std::string> out;
        out.emplace_back(std::to_string(rc));
        append_profile_fields(profile, out);
        return to_string_array(env, out);
    } catch (...) {
        return to_string_array(env, {});
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativePlayerdataValues(JNIEnv* env, jclass, jstring uuid) {
    try {
        const auto stem = uuid_file_stem(jstr_to_utf8(env, uuid).c_str());
        if (stem.empty()) return nullptr;
        const auto path = pd_join(resolve_dirs().playerdata_dir, stem + ".dat");
        std::vector<std::uint8_t> raw;
        Slots slots{};
        mc_player_profile profile{};
        int loaded = load_profile_file(path, profile, &raw, &slots);
        if (loaded < 0) return nullptr;
        if (loaded > 0) return env->NewByteArray(0);
        const std::uint8_t* bytes = nullptr;
        std::size_t size = 0;
        if (read_document(MC_PD_BUKKIT_VALUES, raw, slots, &bytes, &size) < 0) return nullptr;
        auto result = env->NewByteArray(static_cast<jsize>(size));
        if (result && size) env->SetByteArrayRegion(result, 0, static_cast<jsize>(size),
                                                   reinterpret_cast<const jbyte*>(bytes));
        return result;
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jboolean JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativePlayerdataExists(JNIEnv* env, jclass,
                                                                        jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        return mc_playerdata_exists(uuid_text.c_str()) == 1 ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

JNIEXPORT jstring JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativePlayerdataPath(JNIEnv* env, jclass,
                                                                      jint kind,
                                                                      jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        char path[MC_PD_PATH_CAP] = {};
        const char* uuid_ptr = uuid_text.empty() ? nullptr : uuid_text.c_str();
        const int rc = (kind == 1) ? mc_playerdata_stats_path(uuid_ptr, path, sizeof(path))
                                   : mc_playerdata_playerdata_path(uuid_ptr, path,
                                                                   sizeof(path));
        if (rc != MC_PD_OK) {
            return nullptr;
        }
        return utf8_to_jstr(env, std::string(path));
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jlong JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativePlayerdataBenchRead(JNIEnv* env,
                                                                           jclass,
                                                                           jstring path,
                                                                           jint iterations) {
    try {
        const std::string path_text = jstr_to_utf8(env, path);
        return static_cast<jlong>(mc_playerdata_bench_read(path_text.c_str(), iterations));
    } catch (...) {
        return -1;
    }
}

// ---- usercache ----
JNIEXPORT jstring JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeUsercacheName(JNIEnv* env, jclass,
                                                                     jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        char name[MC_PD_NAME_CAP] = {};
        if (mc_usercache_lookup_name(uuid_text.c_str(), name, sizeof(name)) != 1) {
            return nullptr;
        }
        return utf8_to_jstr(env, std::string(name));
    } catch (...) {
        return nullptr;
    }
}

JNIEXPORT jstring JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeUsercacheUuid(JNIEnv* env, jclass,
                                                                     jstring name) {
    try {
        const std::string name_text = jstr_to_utf8(env, name);
        char uuid[MC_PD_UUID_CAP] = {};
        if (mc_usercache_lookup_uuid(name_text.c_str(), uuid, sizeof(uuid)) != 1) {
            return nullptr;
        }
        return utf8_to_jstr(env, std::string(uuid));
    } catch (...) {
        return nullptr;
    }
}

// ---- 统计 ----
JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeStatsGet(
    JNIEnv* env, jclass, jstring uuid, jstring category, jstring key) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string category_text = jstr_to_utf8(env, category);
        const std::string key_text = jstr_to_utf8(env, key);
        std::int64_t value = 0;
        const int rc = mc_stats_get(uuid_text.c_str(), category_text.c_str(),
                                    key_text.c_str(), &value);
        return rc < 0 ? static_cast<jint>(rc) : static_cast<jint>(value);
    } catch (...) {
        return static_cast<jint>(MC_PD_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeStatsSet(
    JNIEnv* env, jclass, jstring uuid, jstring category, jstring key, jint value) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        const std::string category_text = jstr_to_utf8(env, category);
        const std::string key_text = jstr_to_utf8(env, key);
        return static_cast<jint>(mc_stats_set(uuid_text.c_str(), category_text.c_str(),
                                              key_text.c_str(),
                                              static_cast<int64_t>(value)));
    } catch (...) {
        return static_cast<jint>(MC_PD_ERR_STATE);
    }
}

JNIEXPORT jint JNICALL Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeStatsCount(
    JNIEnv* env, jclass, jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        int count = 0;
        const int rc = mc_stats_count(uuid_text.c_str(), &count);
        return rc < 0 ? static_cast<jint>(rc) : static_cast<jint>(count);
    } catch (...) {
        return static_cast<jint>(MC_PD_ERR_STATE);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_mcchajian_rt_playerdata_NativePlayerData_nativeStatsExists(JNIEnv* env, jclass,
                                                                   jstring uuid) {
    try {
        const std::string uuid_text = jstr_to_utf8(env, uuid);
        return mc_stats_exists(uuid_text.c_str()) == 1 ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

}  // extern "C"
#endif  // MC_PD_NO_JNI
