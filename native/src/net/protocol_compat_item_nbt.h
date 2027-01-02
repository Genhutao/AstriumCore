#pragma once

#include "protocol_compat.h"
#include "protocol_compat_component.h"
#include <string>
#include <string_view>

// Shared bounded NBT primitives for PLAY payloads and legacy item compounds.
namespace mc::net::protocol_compat::nbt765 {
inline constexpr auto ok = CodecError::none;

// Names originate in the pinned vanilla registries and contain ASCII only.
inline void name(WriteBuffer& out, std::string_view value) {
    out.append_u16(static_cast<std::uint16_t>(value.size()));
    out.append(value.data(), value.size());
}

inline void field(WriteBuffer& out, std::uint8_t type, std::string_view key) {
    out.append_u8(type);
    name(out, key);
}

inline void integer(WriteBuffer& out, std::string_view key, int value) {
    field(out, 3, key);
    out.append_i32(value);
}

inline void string(WriteBuffer& out, std::string_view key, std::string_view value) {
    field(out, 8, key);
    name(out, value);
}

inline void list(WriteBuffer& out, std::string_view key, int count) {
    field(out, 9, key);
    out.append_u8(count ? 10 : 0);
    out.append_i32(count);
}

inline bool prediction_name(Reader& in, std::string_view& value) {
    std::uint16_t length{};
    const std::uint8_t* data{};
    if (in.read_u16(length) != ok || !length || length > 64 || in.read_bytes(length, data) != ok)
        return false;
    value = std::string_view(reinterpret_cast<const char*>(data), length);
    return true;
}

inline bool skip_string(Reader& in) {
    std::uint16_t n{};
    return in.read_u16(n) == ok && in.advance(n);
}

inline bool skip_tag(Reader& in, std::uint8_t kind, unsigned depth, unsigned& budget) {
    if (depth > 32 || !budget) return false;
    --budget;
    switch (kind) {
    case 1: return in.advance(1);
    case 2: return in.advance(2);
    case 3: case 5: return in.advance(4);
    case 4: case 6: return in.advance(8);
    case 8: return skip_string(in);
    case 7: case 11: case 12: {
        const unsigned width = kind == 7 ? 1 : kind == 11 ? 4 : 8;
        std::int32_t n{};
        return in.read_i32(n) == ok && n >= 0 && static_cast<unsigned>(n) <= in.remaining() / width &&
               in.advance(static_cast<unsigned>(n) * width);
    }
    case 9: {
        std::uint8_t type{};
        std::int32_t n{};
        if (in.read_u8(type) != ok || type > 12 || in.read_i32(n) != ok ||
            n < 0 || static_cast<unsigned>(n) > budget) return false;
        for (int i = 0; i < n; ++i) if (!skip_tag(in, type, depth + 1, budget)) return false;
        return true;
    }
    case 10:
        for (;;) {
            std::uint8_t type{};
            if (in.read_u8(type) != ok) return false;
            if (!type) return true;
            if (!skip_string(in) || !skip_tag(in, type, depth + 1, budget)) return false;
        }
    default: return false;
    }
}

inline constexpr std::string_view box_name = "minecraft:shulker_box";
inline constexpr std::string_view values_key = "PublicBukkitValues";
inline constexpr int box_type = 24;

inline bool read_string(Reader& in, std::string_view& value) {
    std::uint16_t size{};
    const std::uint8_t* data{};
    if (in.read_u16(size) != ok || !size || in.read_bytes(size, data) != ok) return false;
    value = std::string_view(reinterpret_cast<const char*>(data), size);
    return true;
}

inline bool read_field(Reader& in, std::uint8_t expected, std::string_view name) {
    std::uint8_t type{};
    std::string_view key;
    return in.read_u8(type) == ok && type == expected && prediction_name(in, key) && key == name;
}

inline bool end(Reader& in) {
    std::uint8_t type{};
    return in.read_u8(type) == ok && !type;
}

// The view includes the compound terminator but no type or key. The Java
// creative decoder also checks nested key uniqueness before permitting a write.
inline bool read_values(Reader& in, std::string_view& values) {
    unsigned budget = 16384;
    const auto* begin = in.current();
    if (!values.empty() || in.empty() || !*begin || !skip_tag(in, 10, 1, budget)) return false;
    values = std::string_view(reinterpret_cast<const char*>(begin),
                              static_cast<std::size_t>(in.current() - begin));
    return true;
}

inline void write_values(WriteBuffer& out, std::string_view values) {
    field(out, 10, values_key);
    out.append(values.data(), values.size());
}

// 1.20.5–1.21.8 use CustomData with a resource name inside the root.
// 1.21.9+ carry a registry ID outside it. Only the supported shulker tile
// data may make this transition. Inventory and lock have separate fields.
inline bool read_box_data(Reader& in, bool named_type, std::string_view& values) {
    bool id = false;
    std::uint8_t type{};
    if (in.read_u8(type) != ok || type != 10) return false;
    for (;;) {
        if (in.read_u8(type) != ok) return false;
        if (!type) return id == named_type && !values.empty();
        std::string_view key;
        if (!prediction_name(in, key)) return false;
        if (type == 10 && key == values_key) {
            if (!read_values(in, values)) return false;
        } else if (named_type && !id && type == 8 && key == "id") {
            if (!prediction_name(in, key) || key != box_name) return false;
            id = true;
        } else return false;
    }
}

inline void write_box_data(WriteBuffer& out, bool named_type, std::string_view values) {
    out.append_u8(10);
    write_values(out, values);
    if (named_type) string(out, "id", box_name);
    out.append_u8(0);
}

// A pre-1.21.2 lock is just a name. Reject a predicate with extra
// conditions instead of dropping those conditions on the way back.
inline bool read_key_lock(Reader& in, std::string_view& value) {
    std::uint8_t type{};
    std::string_view key;
    if (in.read_u8(type) != ok || type != 10 || !read_field(in, 10, "components") ||
        in.read_u8(type) != ok || !prediction_name(in, key) || key != "minecraft:custom_name") return false;
    if (type == 10) {
        if (!read_field(in, 8, "text") || !read_string(in, value) || !end(in)) return false;
    } else if (type != 8 || !read_string(in, value)) return false;
    return end(in) && end(in);
}

inline void write_key_lock(WriteBuffer& out, std::string_view value) {
    out.append_u8(10);
    field(out, 10, "components");
    field(out, 10, "minecraft:custom_name");
    string(out, "text", value);
    out.append_u8(0);
    out.append_u8(0);
    out.append_u8(0);
}

// Keep JSON inside an NBT string in modified UTF-8. Reuse the sign
// codec's surrogate-pair and control-character validation.
inline bool json_literal(Reader& in, std::uint8_t type, std::string& json) {
    if (type == 10) {
        if (!read_field(in, 8, "text")) return false;
    } else if (type != 8) return false;
    const auto start = json.size();
    return json764::quoted(in, json, true) && json.size() > start + 2 && json.size() <= 65535 &&
           (type != 10 || end(in));
}

inline bool parse_literal(std::string_view json, std::string& text) {
    constexpr std::string_view prefix = "{\"text\":";
    if (json.starts_with(prefix) && json.ends_with('}')) {
        json.remove_prefix(prefix.size());
        json.remove_suffix(1);
    }
    if (json.size() <= 2 || json.front() != '"' || json.back() != '"') return false;
    json.remove_prefix(1);
    json.remove_suffix(1);
    while (!json.empty()) {
        char ch = json.front();
        json.remove_prefix(1);
        if (ch == '\\') {
            if (json.empty()) return false;
            ch = json.front();
            json.remove_prefix(1);
            switch (ch) {
            case '/': case '"': case '\\': break;
            case 'b': ch = '\b'; break;
            case 't': ch = '\t'; break;
            case 'n': ch = '\n'; break;
            case 'f': ch = '\f'; break;
            case 'r': ch = '\r'; break;
            case 'u': {
                if (json.size() < 4) return false;
                unsigned code = 0;
                for (const char digit : json.substr(0, 4)) {
                    code <<= 4;
                    if (digit >= '0' && digit <= '9') code |= static_cast<unsigned>(digit - '0');
                    else if (digit >= 'a' && digit <= 'f') code |= static_cast<unsigned>(digit - 'a' + 10);
                    else if (digit >= 'A' && digit <= 'F') code |= static_cast<unsigned>(digit - 'A' + 10);
                    else return false;
                }
                json.remove_prefix(4);
                if (code && code < 0x80) text.push_back(static_cast<char>(code));
                else {
                    if (code < 0x800) text.push_back(static_cast<char>(0xc0U | (code >> 6)));
                    else {
                        text.push_back(static_cast<char>(0xe0U | (code >> 12)));
                        text.push_back(static_cast<char>(0x80U | ((code >> 6) & 63U)));
                    }
                    text.push_back(static_cast<char>(0x80U | (code & 63U)));
                }
                continue;
            }
            default: return false;
            }
        } else if (ch == '"' || static_cast<unsigned char>(ch) < 32) return false;
        text.push_back(ch);
    }
    Reader units(reinterpret_cast<const std::uint8_t*>(text.data()), text.size());
    while (!units.empty()) {
        unsigned unit{};
        if (!json764::modified_unit(units, unit) || (unit >= 0xdc00 && unit <= 0xdfff)) return false;
        if (unit >= 0xd800 && unit <= 0xdbff &&
            (!json764::modified_unit(units, unit) || unit < 0xdc00 || unit > 0xdfff)) return false;
    }
    return true;
}

// 1.21.2–1.21.4 already use an item predicate, but the component
// serializer *inside the predicate* still expects JSON in a StringTag.
// Plain item names remain NBT components in the regular stack patch.
inline bool json_key_lock(Reader& in, WriteBuffer& out, bool to_backend) {
    std::uint8_t type{};
    if (in.read_u8(type) != ok || type != 10) return false;
    out.append_u8(10);
    bool items = false, components = false;
    for (;;) {
        if (in.read_u8(type) != ok) return false;
        if (!type) {
            out.append_u8(0);
            return items || components;
        }
        std::string_view key, value;
        if (!prediction_name(in, key)) return false;
        if (!items && type == 8 && key == "items") {
            if (!read_string(in, value)) return false;
            string(out, key, value);
            items = true;
            continue;
        }
        if (components || type != 10 || key != "components") return false;
        components = true;
        field(out, 10, key);
        if (in.read_u8(type) != ok || !prediction_name(in, key) || key != "minecraft:custom_name")
            return false;
        std::string text;
        if (to_backend) {
            if (type != 8 || !read_string(in, value) || !parse_literal(value, text)) return false;
            field(out, 10, key);
            string(out, "text", text);
            out.append_u8(0);
        } else {
            if (!json_literal(in, type, text)) return false;
            string(out, key, text);
        }
        if (!end(in)) return false;
        out.append_u8(0);
    }
}

// A plain literal can be expressed exactly in the older display.Name
// JSON. Reject styles, children and other dynamic text that a reverse
// conversion would silently discard.
inline bool write_display(Reader& in, WriteBuffer& display) {
    std::uint8_t type{};
    std::string json = "{\"text\":";
    if (in.read_u8(type) != ok || !json_literal(in, type, json) || json.size() >= 65535) return false;
    json.push_back('}');
    field(display, 10, "display");
    string(display, "Name", json);
    display.append_u8(0);
    return true;
}

inline bool read_display(Reader& in, WriteBuffer* target) {
    std::string_view json;
    std::string text;
    if (!read_field(in, 8, "Name") || !read_string(in, json) || !end(in) || !parse_literal(json, text)) return false;
    if (target) {
        target->append_u8(10);
        string(*target, "text", text);
        target->append_u8(0);
    }
    return true;
}
}  // namespace mc::net::protocol_compat::nbt765
