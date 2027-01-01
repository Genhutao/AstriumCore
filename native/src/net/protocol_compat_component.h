#pragma once

#include <array>
#include <string>
#include <string_view>

#include "buffer.h"

// Before 1.20.3 components were JSON strings. Only translate the text,
// resource keys and styles the regular server can emit losslessly. An
// unknown click/hover action must not be copied into a different schema.
namespace mc::net::protocol_compat::json764 {
inline constexpr auto ok = CodecError::none;
inline constexpr std::size_t max_json = 262144;

inline bool modified_unit(Reader& reader, unsigned& value) {
    std::uint8_t lead{}, second{}, third{};
    if (reader.read_u8(lead) != ok || !lead) return false;
    if (lead < 128) {
        value = lead;
        return true;
    }
    if (lead < 0xc0 || lead > 0xef || reader.read_u8(second) != ok || (second & 0xc0) != 0x80) return false;
    if (lead < 0xe0) {
        value = ((lead & 31U) << 6U) | (second & 63U);
        return !value || value >= 0x80;  // DataOutputStream encodes NUL as C0 80.
    }
    if (reader.read_u8(third) != ok || (third & 0xc0) != 0x80) return false;
    value = ((lead & 15U) << 12U) | ((second & 63U) << 6U) | (third & 63U);
    return value >= 0x800;
}

inline bool quoted(Reader& source, std::string& json, bool embedded_in_nbt = false) {
    std::uint16_t length{};
    const std::uint8_t* raw{};
    if (source.read_u16(length) != ok || source.read_bytes(length, raw) != ok) return false;
    Reader text(raw, length);
    json.push_back('"');
    while (!text.empty()) {
        if (json.size() > max_json) return false;
        const auto* begin = text.current();
        unsigned c{};
        if (!modified_unit(text, c)) return false;
        if (c >= 0xd800 && c <= 0xdfff) {
            unsigned low{};
            if (c >= 0xdc00 || !modified_unit(text, low) || low < 0xdc00 || low > 0xdfff) return false;
            if (embedded_in_nbt) {
                // The JSON string will itself be stored as a StringTag.
                // Its supplementary characters must retain both UTF-16 units.
                json.append(reinterpret_cast<const char*>(begin), 6);
                continue;
            }
            const auto cp = 0x10000U + ((c - 0xd800U) << 10U) + low - 0xdc00U;
            json.push_back(static_cast<char>(0xf0U | (cp >> 18U)));
            for (unsigned shift : {12U, 6U, 0U})
                json.push_back(static_cast<char>(0x80U | ((cp >> shift) & 63U)));
        } else if (c == '"' || c == '\\') {
            json.push_back('\\');
            json.push_back(static_cast<char>(c));
        } else if (c >= 8 && c <= 13 && c != 11) {
            json.push_back('\\');
            json.push_back("btn fr"[c - 8]);
        } else if (c < 32 || c == 0x2028 || c == 0x2029) {
            json += "\\u";
            for (unsigned shift : {12U, 8U, 4U, 0U})
                json.push_back("0123456789abcdef"[(c >> shift) & 15U]);
        } else {
            json.append(reinterpret_cast<const char*>(begin), static_cast<std::size_t>(text.current() - begin));
        }
    }
    json.push_back('"');
    return true;
}

inline bool component(Reader& source, std::string& json, std::uint8_t type, unsigned depth, unsigned& budget) {
    if (depth > 32 || !budget || json.size() > max_json) return false;
    --budget;
    if (type == 8) {
        json += "{\"text\":";
        if (!quoted(source, json)) return false;
        json.push_back('}');
        return true;
    }
    if (type != 10) return false;
    constexpr std::array<std::string_view, 14> keys{
        "text", "translate", "keybind", "fallback", "color", "font", "insertion",
        "bold", "italic", "underlined", "strikethrough", "obfuscated", "with", "extra"
    };
    unsigned seen = 0;
    json.push_back('{');
    for (;;) {
        std::uint8_t kind{};
        if (source.read_u8(kind) != ok) return false;
        if (!kind) break;
        std::uint16_t length{};
        const std::uint8_t* bytes{};
        if (source.read_u16(length) != ok || !length || length > 16 ||
            source.read_bytes(length, bytes) != ok) return false;
        std::string_view name(reinterpret_cast<const char*>(bytes), length);
        unsigned i = 0;
        while (i < keys.size() && name != keys[i]) ++i;
        if (i == keys.size() || (seen & (1U << i))) return false;
        if (seen) json.push_back(',');
        seen |= 1U << i;
        json.push_back('"');
        json += name;
        json += "\":";
        if (i < 7) {
            if (kind != 8 || !quoted(source, json)) return false;
        } else if (i < 12) {
            std::uint8_t value{};
            if (kind != 1 || source.read_u8(value) != ok || value > 1) return false;
            json += value ? "true" : "false";
        } else {
            std::uint8_t child{};
            std::int32_t count{};
            if (kind != 9 || source.read_u8(child) != ok || source.read_i32(count) != ok ||
                count <= 0 || count > 4096) return false;
            json.push_back('[');
            for (int j = 0; j < count; ++j) {
                if (j) json.push_back(',');
                if (!component(source, json, child, depth + 1, budget)) return false;
            }
            json.push_back(']');
        }
    }
    // Require one content kind. "fallback" and "with" belong to translations.
    const auto content = seen & 7U;
    if (!content || (content & (content - 1U)) || (content != 2 && (seen & ((1U << 3U) | (1U << 12U)))))
        return false;
    json.push_back('}');
    return true;
}

inline bool write(Reader& source, WriteBuffer& target) {
    std::uint8_t type{};
    std::string json;
    unsigned budget = 4096;
    if (source.read_u8(type) != ok || !component(source, json, type, 0, budget) || json.size() > max_json)
        return false;
    target.append_string(json);
    return true;
}
}  // namespace mc::net::protocol_compat::json764
