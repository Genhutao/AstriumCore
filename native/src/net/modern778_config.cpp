#include "modern778_config.h"

#include <algorithm>
#include <bit>
#include <limits>
#include <unordered_set>
#include <utility>

namespace mc::net::modern778 {
namespace {

constexpr std::size_t kLanguageUnits = 16;
constexpr std::size_t kWireStringUnits = 32767;
constexpr std::size_t kModifiedUtfBytes = std::numeric_limits<std::uint16_t>::max();
// Varint21LengthFieldPrepender accepts at most 2^21 - 1 bytes, including the packet ID.
constexpr std::size_t kMaxConfigPayloadBytes = kMaxPacketLength - 2U;

bool within_utf16_limit(std::string_view text, std::size_t max_units) noexcept {
    std::size_t units = 0;
    for (const unsigned char byte : text) {
        if ((byte & 0xC0U) != 0x80U) {
            units += byte >= 0xF0U ? 2U : 1U;
        }
    }
    return units <= max_units;
}

CodecError read_string(Reader& reader, std::string& text, std::size_t max_units) {
    // The base Reader string API caps the byte count at 32767. Mojang's
    // Utf8String allows as many as three wire bytes per UTF-16 code unit.
    std::int32_t length = 0;
    if (const auto err = reader.read_varint(length); err != CodecError::none) {
        return err;
    }
    if (length < 0 || static_cast<std::size_t>(length) > max_units * 3U) {
        return CodecError::invalid;
    }
    const auto byte_count = static_cast<std::size_t>(length);
    const std::uint8_t* bytes = nullptr;
    if (const auto err = reader.read_bytes(byte_count, bytes); err != CodecError::none) {
        return err;
    }
    if (!is_valid_utf8(bytes, byte_count)) {
        return CodecError::invalid;
    }
    const std::string_view decoded(reinterpret_cast<const char*>(bytes), byte_count);
    if (!within_utf16_limit(decoded, max_units)) {
        return CodecError::invalid;
    }
    text.assign(decoded);
    return CodecError::none;
}

bool valid_pack_string(std::string_view text) noexcept {
    const auto* bytes = reinterpret_cast<const std::uint8_t*>(text.data());
    return text.size() <= kWireStringUnits * 3U && is_valid_utf8(bytes, text.size()) &&
           within_utf16_limit(text, kWireStringUnits);
}

bool is_namespace_char(char ch) noexcept {
    return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') ||
           ch == '_' || ch == '-' || ch == '.';
}

bool valid_identifier(std::string_view id) noexcept {
    const auto colon = id.find(':');
    return id.size() <= kWireStringUnits && colon != 0 && colon != std::string_view::npos &&
           std::ranges::all_of(id.substr(0, colon), is_namespace_char) &&
           std::ranges::all_of(id.substr(colon + 1), [](char ch) {
               return is_namespace_char(ch) || ch == '/';
           });
}

void append_modified_utf_surrogate(WriteBuffer& out, std::uint32_t unit) {
    out.append_u8(static_cast<std::uint8_t>(0xE0U | (unit >> 12U)));
    out.append_u8(static_cast<std::uint8_t>(0x80U | ((unit >> 6U) & 0x3FU)));
    out.append_u8(static_cast<std::uint8_t>(0x80U | (unit & 0x3FU)));
}

// For validated UTF-8, only U+0000 and supplementary code points differ from writeUTF.
void append_modified_utf_bytes(WriteBuffer& out, std::string_view text) {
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

bool matches_packet(const PacketView& packet, std::int32_t id) noexcept {
    return packet.id == id && (packet.payload != nullptr || packet.length == 0);
}

}  // namespace

CodecError parse_config_client_information(const PacketView& packet, ClientInformation& out) {
    if (!matches_packet(packet, kConfigServerboundClientInformation)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    ClientInformation decoded;
    std::uint8_t view_distance = 0;
    std::int32_t chat_visibility = 0;
    std::uint8_t chat_colors = 0;
    std::int32_t main_hand = 0;
    std::uint8_t text_filtering = 0;
    std::uint8_t allows_listing = 0;
    std::int32_t particle_status = 0;
    auto err = read_string(reader, decoded.language, kLanguageUnits);
    if (err != CodecError::none ||
        (err = reader.read_u8(view_distance)) != CodecError::none ||
        (err = reader.read_varint(chat_visibility)) != CodecError::none ||
        (err = reader.read_u8(chat_colors)) != CodecError::none ||
        (err = reader.read_u8(decoded.model_customisation)) != CodecError::none ||
        (err = reader.read_varint(main_hand)) != CodecError::none ||
        (err = reader.read_u8(text_filtering)) != CodecError::none ||
        (err = reader.read_u8(allows_listing)) != CodecError::none ||
        (err = reader.read_varint(particle_status)) != CodecError::none) {
        return err;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }

    // Mojang wraps chat visibility and particle IDs, and defaults invalid hand IDs to left.
    decoded.view_distance = std::bit_cast<std::int8_t>(view_distance);
    decoded.chat_visibility = static_cast<ChatVisibility>((chat_visibility % 3 + 3) % 3);
    decoded.chat_colors = chat_colors != 0;
    decoded.main_hand = main_hand == 1 ? MainHand::right : MainHand::left;
    decoded.text_filtering_enabled = text_filtering != 0;
    decoded.allows_listing = allows_listing != 0;
    decoded.particle_status = static_cast<ParticleStatus>((particle_status % 3 + 3) % 3);
    out = std::move(decoded);
    return CodecError::none;
}

CodecError parse_config_known_packs(const PacketView& packet, std::vector<KnownPack>& out) {
    if (!matches_packet(packet, kConfigServerboundSelectKnownPacks)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    std::int32_t count = 0;
    if (const auto err = reader.read_varint(count); err != CodecError::none) {
        return err;
    }
    if (count < 0 || static_cast<std::size_t>(count) > kMaxConfigServerboundKnownPacks) {
        return CodecError::invalid;
    }
    std::vector<KnownPack> decoded(static_cast<std::size_t>(count));
    for (auto& pack : decoded) {
        for (auto* field : {&pack.name_space, &pack.id, &pack.version}) {
            if (const auto err = read_string(reader, *field, kWireStringUnits); err != CodecError::none) {
                return err;
            }
        }
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    out = std::move(decoded);
    return CodecError::none;
}

CodecError parse_config_finish_ack(const PacketView& packet) noexcept {
    return packet.id == kConfigServerboundFinish && packet.length == 0
           ? CodecError::none : CodecError::invalid;
}

bool append_config_select_known_packs(WriteBuffer& out, std::span<const KnownPack> packs) {
    if (packs.size() > (kMaxConfigPayloadBytes - 1U) / 3U) {
        return false;
    }
    WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(packs.size()));
    for (const auto& pack : packs) {
        for (const auto* field : {&pack.name_space, &pack.id, &pack.version}) {
            if (!valid_pack_string(*field)) {
                return false;
            }
            payload.append_string(*field);
        }
        if (payload.size() > kMaxConfigPayloadBytes) {
            return false;
        }
    }
    packet_append(out, kConfigClientboundSelectKnownPacks, payload.raw());
    return true;
}

bool append_config_feature_flags(WriteBuffer& out, std::span<const std::string> flags) {
    if (flags.size() > (kMaxConfigPayloadBytes - 1U) / 3U) {
        return false;
    }
    WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(flags.size()));
    std::unordered_set<std::string_view> seen;
    for (const auto& flag : flags) {
        if (!valid_identifier(flag) || !seen.insert(flag).second) {
            return false;
        }
        payload.append_string(flag);
        if (payload.size() > kMaxConfigPayloadBytes) {
            return false;
        }
    }
    packet_append(out, kConfigClientboundFeatureFlags, payload.raw());
    return true;
}

void append_config_finish(WriteBuffer& out) {
    packet_append(out, kConfigClientboundFinish, nullptr, 0);
}

bool append_config_disconnect(WriteBuffer& out, std::string_view reason) {
    const auto* bytes = reinterpret_cast<const std::uint8_t*>(reason.data());
    if (reason.size() > kModifiedUtfBytes || !is_valid_utf8(bytes, reason.size())) {
        return false;
    }
    WriteBuffer modified_utf;
    append_modified_utf_bytes(modified_utf, reason);
    if (modified_utf.size() > kModifiedUtfBytes) {
        return false;
    }
    WriteBuffer payload;
    payload.append_u8(0x08);  // Anonymous NBT TAG_String.
    payload.append_u16(static_cast<std::uint16_t>(modified_utf.size()));
    payload.append(modified_utf.data(), modified_utf.size());
    packet_append(out, kConfigClientboundDisconnect, payload.raw());
    return true;
}

}  // namespace mc::net::modern778
