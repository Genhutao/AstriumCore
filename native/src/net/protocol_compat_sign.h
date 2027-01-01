#pragma once

#include "protocol_compat_765.h"
#include "protocol_compat_component.h"

// ACKs from append_play_sign_tile_entity_data have two plain text faces.
// Older clients read JSON strings even though the enclosing tag is binary.
// This deliberately handles the server's edit response, not arbitrary
// signs loaded from disk or a client-provided block entity tag.
namespace mc::net::protocol_compat {
inline bool sign_acknowledgement(Reader& in, WriteBuffer& out, const Format& format) {
    constexpr auto ok = CodecError::none;
    const auto literal = [&](std::string_view expected) {
        std::uint16_t size{};
        const std::uint8_t* bytes{};
        return in.read_u16(size) == ok && size == expected.size() &&
               in.read_bytes(size, bytes) == ok &&
               std::string_view(reinterpret_cast<const char*>(bytes), size) == expected;
    };
    const auto byte = [&](int expected) {
        std::uint8_t value{};
        return in.read_u8(value) == ok && value == expected;
    };
    const auto field = [&](int type, std::string_view name) { return byte(type) && literal(name); };
    if (!byte(10)) return false;
    out.append_u8(10);
    if (format.named_nbt()) out.append_u16(0);
    const bool single = format.protocol < 763;
    constexpr std::array names{"Text1", "Text2", "Text3", "Text4"};
    for (const bool front : {true, false}) {
        const char* face = front ? "front_text" : "back_text";
        std::int32_t count{};
        if (!field(10, face) || !field(1, "has_glowing_text") || !byte(0) ||
            !field(8, "color") || !literal("black") || !field(9, "messages") || !byte(8) ||
            in.read_i32(count) != ok || count != 4) return false;
        if (!single) {
            nbt765::field(out, 10, face);
            nbt765::field(out, 1, "has_glowing_text");
            out.append_u8(0);
            nbt765::string(out, "color", "black");
            nbt765::field(out, 9, "messages");
            out.append_u8(8);
            out.append_i32(4);
        }
        for (auto key : names) {
            std::string json;
            if (!json764::quoted(in, json, true)) return false;
            if (single && !front) {
                if (json != "\"\"") return false;
                continue;
            }
            if (format.json_components()) json = "{\"text\":" + json + "}";
            if (json.size() > 65535) return false;
            if (single) nbt765::string(out, key, json);
            else nbt765::name(out, json);
        }
        if (!byte(0)) return false;
        if (!single) out.append_u8(0);
        if (front) {
            if (!field(1, "is_waxed") || !byte(0)) return false;
            if (single) {
                nbt765::string(out, "Color", "black");
                nbt765::field(out, 1, "GlowingText");
            } else nbt765::field(out, 1, "is_waxed");
            out.append_u8(0);
        }
    }
    if (!byte(0) || !in.empty()) return false;
    out.append_u8(0);
    return true;
}
}  // namespace mc::net::protocol_compat
