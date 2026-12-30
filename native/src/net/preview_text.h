#pragma once

#include <cstdint>
#include <string_view>

#include "buffer.h"

namespace mc::net::preview {

inline void append_modified_utf_surrogate(WriteBuffer& out, std::uint32_t unit) {
    out.append_u8(static_cast<std::uint8_t>(0xE0U | (unit >> 12U)));
    out.append_u8(static_cast<std::uint8_t>(0x80U | ((unit >> 6U) & 0x3FU)));
    out.append_u8(static_cast<std::uint8_t>(0x80U | (unit & 0x3FU)));
}

// For validated UTF-8, only U+0000 and supplementary code points differ from writeUTF.
inline void append_modified_utf_bytes(WriteBuffer& out, std::string_view text) {
    const auto* bytes = reinterpret_cast<const std::uint8_t*>(text.data());
    for (std::size_t i = 0; i < text.size(); ++i) {
        const auto first = bytes[i];
        if (first == 0) {
            out.append_u16(0xC080);
        } else if (first >= 0xF0U) {
            const std::uint32_t cp = (static_cast<std::uint32_t>(first & 0x07U) << 18U) |
                                     (static_cast<std::uint32_t>(bytes[i + 1] & 0x3FU) << 12U) |
                                     (static_cast<std::uint32_t>(bytes[i + 2] & 0x3FU) << 6U) |
                                     (bytes[i + 3] & 0x3FU);
            const auto supplementary = cp - 0x10000U;
            append_modified_utf_surrogate(out, 0xD800U + (supplementary >> 10U));
            append_modified_utf_surrogate(out, 0xDC00U + (supplementary & 0x3FFU));
            i += 3;
        } else {
            out.append_u8(first);
        }
    }
}

}  // namespace mc::net::preview
