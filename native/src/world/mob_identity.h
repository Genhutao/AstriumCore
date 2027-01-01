#pragma once

#include <cstdint>

namespace mc::mobs {
inline void mob_entity_uuid(std::uint32_t wire_id, std::uint8_t uuid[16]) {
    uuid[0] = 0x4D; uuid[1] = 0x43; uuid[2] = 0x4D; uuid[3] = 0x4F;  // "MCMO"
    uuid[4] = 0x42; uuid[5] = 0x53;                                   // "BS"
    uuid[6] = static_cast<std::uint8_t>(((wire_id >> 24) & 0x0FU) | 0x40U);
    uuid[7] = static_cast<std::uint8_t>((wire_id >> 16) & 0xFFU);
    uuid[8] = static_cast<std::uint8_t>(((wire_id >> 8) & 0x3FU) | 0x80U);
    uuid[9] = static_cast<std::uint8_t>(wire_id & 0xFFU);
    uuid[10] = 0x6D; uuid[11] = 0x6F; uuid[12] = 0x62; uuid[13] = 0x73;
    // Preserve small IDs' UUIDs, including all former MCMOBS prefixes. The
    // high and variant-covered ID bits also belong in the unused byte.
    uuid[14] = static_cast<std::uint8_t>(((wire_id >> 24) & 0xF0U) | ((wire_id >> 14) & 3U));
    uuid[15] = 0x01;
}

// Identity is process-local. Validate the complete UUID (including the
// version and variant bits), not just the embedded entity ID.
inline std::uint32_t wire_from_uuid(const std::uint8_t uuid[16]) noexcept {
    const auto wire=(static_cast<std::uint32_t>((uuid[14]&0xf0u)|(uuid[6]&15u)) << 24) |
                    (static_cast<std::uint32_t>(uuid[7]) << 16) |
                    ((uuid[14]&3u)<<14) | ((uuid[8]&63u)<<8) | uuid[9];
    std::uint8_t canonical[16];
    mob_entity_uuid(wire,canonical);
    for (unsigned i=0;i<16;++i) if (uuid[i]!=canonical[i]) return 0;
    return wire;
}
} // namespace mc::mobs
