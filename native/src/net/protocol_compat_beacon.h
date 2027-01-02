#pragma once

#include "protocol_compat_item_nbt.h"

namespace mc::net::protocol_compat::beacon_wire {
inline constexpr auto ok = CodecError::none;

// Through 1.20.1 beacon effects are raw IDs from a registry starting
// at one. A missing entry in a tile or a menu property is represented
// by the result of getId(null), i.e. -1.
inline bool legacy_tile(const Tables& tables, Reader& in, WriteBuffer& out) {
    std::uint8_t type{};
    if (in.read_u8(type) != ok || type != 10) return false;
    std::int32_t level = -1;
    int primary = -1, secondary = -1;
    for (;;) {
        if (in.read_u8(type) != ok) return false;
        if (!type) break;
        std::string_view key;
        if (!nbt765::prediction_name(in, key)) return false;
        if (key == "Levels") {
            if (type != 3 || level >= 0 || in.read_i32(level) != ok || level < 0 || level > 4)
                return false;
            continue;
        }
        if (type != 8 || (key != "primary_effect" && key != "secondary_effect")) return false;
        std::string_view effect;
        auto& target = key == "primary_effect" ? primary : secondary;
        if (target >= 0 || !nbt765::read_string(in, effect)) return false;
        target = tables.legacy_effect(effect);
        if (target <= 0) return false;
    }
    if (level < 0) return false;
    out.append_u8(10);
    out.append_u16(0);
    nbt765::integer(out, "Primary", primary);
    nbt765::integer(out, "Secondary", secondary);
    nbt765::integer(out, "Levels", level);
    out.append_u8(0);
    return true;
}

// 1.16.2–1.18.2 send two raw VarInts. From 1.19 the two values have
// explicit presence flags, and from 1.20.2 the registry is zero-based.
// The regular menu still validates the pyramid, payment and allowed pair.
inline bool select(const Tables& tables, Reader& in, WriteBuffer& out) {
    const bool raw = tables.format().pre_1_19();
    const int origin = tables.format().legacy_effect_ids() ? 1 : 0;
    for (int index = 0; index < 2; ++index) {
        if (!raw) {
            std::uint8_t present{};
            if (in.read_u8(present) != ok || present > 1) return false;
            if (!present) {
                out.append_u8(0);
                continue;
            }
        }
        std::int32_t value{};
        if (in.read_varint(value) != ok) return false;
        if (raw && value == -1) {
            out.append_u8(0);
            continue;
        }
        if (value < origin) return false;
        const int effect = tables.backend(Registry::effect, value - origin);
        if (effect < 0) return false;
        out.append_u8(1);
        out.append_varint(effect);
    }
    return in.empty();
}

inline bool property(const Tables& tables, Reader& in, WriteBuffer& out) {
    std::uint8_t window{};
    std::uint16_t key{}, data{};
    if (in.read_u8(window) != ok || in.read_u16(key) != ok || in.read_u16(data) != ok ||
        key > 2 || !in.empty()) return false;
    out.append_u8(window);
    out.append_u16(key);
    if (!key) {
        if (data > 4) return false;
        out.append_u16(data);
    } else if (!data) {
        out.append_u16(0xffff);
    } else {
        const int effect = tables.client(Registry::effect, data - 1);
        if (effect < 0 || effect >= 32767) return false;
        out.append_u16(static_cast<std::uint16_t>(effect + 1));
    }
    return true;
}
}  // namespace mc::net::protocol_compat::beacon_wire
