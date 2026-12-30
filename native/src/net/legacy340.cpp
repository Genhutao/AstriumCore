#include "legacy340.h"
#include "legacy_preview_registry.h"

#include <algorithm>
#include <array>
#include <bit>
#include <string_view>
#include <utility>

namespace mc::net::legacy340 {
namespace {

constexpr std::size_t kNameUnits = 16;
constexpr std::size_t kChannelUnits = 20;
constexpr std::size_t kServerboundPluginBytes = 32767;
constexpr std::size_t kClientboundPluginBytes = 1048576;
constexpr std::size_t kMaxLegacyPacketBody = (1U << 21) - 1;  // hc frame length
constexpr unsigned kGlobalStateBits = 13;
constexpr std::size_t kLegacyStateRange = 256U << 4;

// One metadata bitset per numerical block ID. Derived from the pinned Mojang
// aow.i registry by requiring a state to map back to its original wire ID.
// legacy340_mojang.java regenerates the reference for exhaustive comparison.
constexpr std::array<std::uint16_t, 256> kCanonicalMetadata{
    0x0001, 0x007F, 0x0001, 0x0007, 0x0001, 0x003F, 0x3F3F, 0x0001,
    0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0x0003, 0x0001, 0x0001, 0x0001,
    0x0001, 0xFFFF, 0xFFFF, 0x0003, 0x0001, 0x0001, 0x0001, 0x3F3F,
    0x0007, 0x0001, 0xFF0F, 0x3F3F, 0x3F3F, 0x3F3F, 0x0001, 0x0007,
    0x0001, 0x3F3F, 0x3F3F, 0xFFFF, 0x3F3F, 0x0001, 0x01FF, 0x0001,
    0x0001, 0x0001, 0x0001, 0xFFFF, 0xFFFF, 0x0001, 0x0003, 0x0001,
    0x0001, 0x0001, 0x003E, 0xFFFF, 0x0001, 0x00FF, 0x003C, 0xFFFF,
    0x0001, 0x0001, 0x0001, 0x00FF, 0x00FF, 0x003C, 0x003C, 0xFFFF,
    0x0FFF, 0x003C, 0x03FF, 0x00FF, 0x003C, 0xFFFF, 0x0003, 0x0FFF,
    0x0003, 0x0001, 0x0001, 0x003E, 0x003E, 0x3F3F, 0x00FF, 0x0001,
    0x0001, 0xFFFF, 0x0001, 0xFFFF, 0x0003, 0x0001, 0x000F, 0x0001,
    0x0001, 0x0001, 0x0006, 0x000F, 0x007F, 0xFFFF, 0xFFFF, 0xFFFF,
    0xFFFF, 0x003F, 0x000F, 0xC7FF, 0xC7FF, 0x0001, 0x0001, 0x0001,
    0x00FF, 0x00FF, 0xFFFF, 0xFFFF, 0x00FF, 0x00FF, 0x0001, 0x0001,
    0x0001, 0x0001, 0x00FF, 0x000F, 0x0001, 0x00FF, 0x000F, 0x0001,
    0x00FF, 0x0001, 0x0001, 0x0001, 0x0001, 0x003F, 0x3F3F, 0x0FFF,
    0x00FF, 0x0001, 0x003C, 0xFFFF, 0x6CCC, 0x0001, 0x00FF, 0x00FF,
    0x00FF, 0x3F3F, 0x0001, 0x0003, 0xFFFF, 0x00FF, 0x00FF, 0x3F3F,
    0x3F3F, 0x0FFF, 0x003C, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF,
    0x0001, 0x0001, 0x3D3D, 0x001F, 0x00FF, 0x3F3F, 0x3F3F, 0xFFFF,
    0xFFFF, 0x3333, 0x3333, 0x00FF, 0x00FF, 0x0001, 0x0001, 0xFFFF,
    0x0007, 0x0001, 0x0111, 0xFFFF, 0x0001, 0x0001, 0x0001, 0x0F3F,
    0xFFFF, 0x003C, 0xFFFF, 0x0007, 0x00FF, 0x0101, 0x0101, 0xFFFF,
    0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0x0001, 0x0001, 0x0001, 0x0001,
    0x0001, 0x0FFF, 0x0FFF, 0x0FFF, 0x0FFF, 0x0FFF, 0x003F, 0x0001,
    0x003F, 0x0001, 0x0111, 0x00FF, 0x0001, 0x0101, 0x0001, 0x000F,
    0x0001, 0x0001, 0x3F3F, 0x3F3F, 0x000F, 0x0001, 0x0001, 0x0001,
    0x0111, 0x0001, 0x3F3F, 0x003F, 0x003F, 0x003F, 0x003F, 0x003F,
    0x003F, 0x003F, 0x003F, 0x003F, 0x003F, 0x003F, 0x003F, 0x003F,
    0x003F, 0x003F, 0x003F, 0x000F, 0x000F, 0x000F, 0x000F, 0x000F,
    0x000F, 0x000F, 0x000F, 0x000F, 0x000F, 0x000F, 0x000F, 0x000F,
    0x000F, 0x000F, 0x000F, 0xFFFF, 0xFFFF, 0x0000, 0x0000, 0x000F,
};

bool has_payload_storage(const PacketView& packet) noexcept {
    return packet.length == 0 || packet.payload != nullptr;
}

// gy.e(int) limits the decoded Java String length in UTF-16 code units. The
// existing Reader checks UTF-8 strictly. Count continuation bytes only indirectly
// by counting the code point leaders, including two UTF-16 units for 4-byte UTF-8.
bool fits_utf16(const std::string& text, std::size_t max_units) noexcept {
    std::size_t units = 0;
    for (unsigned char byte : text) {
        if ((byte & 0xC0) != 0x80) {
            units += byte >= 0xF0 ? 2 : 1;
        }
    }
    return units <= max_units;
}

bool valid_string(const std::string& text, std::size_t max_units) noexcept {
    return text.size() <= max_units * 4 && fits_utf16(text, max_units) &&
           is_valid_utf8(reinterpret_cast<const std::uint8_t*>(text.data()), text.size());
}

CodecError read_string(Reader& reader, std::string& text, std::size_t max_units) {
    const auto error = reader.read_string(text, max_units * 4);
    if (error != CodecError::none) {
        return error;
    }
    return fits_utf16(text, max_units) ? CodecError::none : CodecError::invalid;
}

template <typename Wire, typename Float>
CodecError read_float(Reader& reader, CodecError (Reader::*read)(Wire&) noexcept,
                      Float& out) noexcept {
    Wire bits = 0;
    const auto error = (reader.*read)(bits);
    if (error == CodecError::none) {
        out = std::bit_cast<Float>(bits);
    }
    return error;
}

template <typename Value>
CodecError parse_scalar(const PacketView& packet, std::int32_t expected_id,
                        CodecError (Reader::*read)(Value&) noexcept, Value& out) noexcept {
    if (packet.id != expected_id || !has_payload_storage(packet)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    Value value{};
    const auto error = (reader.*read)(value);
    if (error != CodecError::none) {
        return error;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    out = value;
    return CodecError::none;
}

// axp starts with air in local palette slot zero and switches to axu at the
// 257th entry. qw packs a consecutive little-bit-order stream across long
// boundaries, and gy serializes each long big-endian with a VarInt long count.
bool append_section(WriteBuffer& data, const SectionView& section, const PlayFormat& format) {
    std::array<int, kLegacyStateRange> local_index;
    local_index.fill(-1);
    std::array<std::uint16_t, 256> palette{};
    unsigned palette_size = 1;
    std::uint16_t populated = 0;
    local_index[0] = 0;
    for (const auto state : section.states) {
        if (!is_canonical_state(state)) {
            return false;
        }
        if (state != 0) ++populated;
        if (palette_size <= palette.size() && local_index[state] == -1) {
            if (palette_size < palette.size()) {
                palette[palette_size] = state;
            }
            local_index[state] = static_cast<int>(palette_size++);
        }
    }

    const bool direct = palette_size > palette.size();
    if (format.flattened()) {
        if (direct) return false;
        for (unsigned i = 0; i < palette_size; ++i) {
            const auto value = flat_state(palette[i], format);
            if (value < 0) return false;
            palette[i] = static_cast<std::uint16_t>(value);
        }
    }
    const unsigned local_bits = std::bit_width(palette_size - 1);
    const unsigned bits = direct ? kGlobalStateBits : (local_bits < 4 ? 4 : local_bits);
    std::array<std::uint64_t, kSectionStates * kGlobalStateBits / 64> longs{};
    for (std::size_t i = 0; i < section.states.size(); ++i) {
        const auto state = section.states[i];
        const auto value = direct ? static_cast<std::uint64_t>(state)
                                  : static_cast<std::uint64_t>(local_index[state]);
        const std::size_t bit = i * bits;
        const std::size_t word = bit / 64;
        const auto shift = static_cast<unsigned>(bit % 64);
        longs[word] |= value << shift;
        if (shift + bits > 64) {
            longs[word + 1] |= value >> (64 - shift);
        }
    }

    if (format.light_update) data.append_u16(populated);
    if (format.fluid_count()) data.append_u16(0);  // mapped blocks are all dry
    data.append_u8(static_cast<std::uint8_t>(bits));
    data.append_varint(direct ? 0 : static_cast<std::int32_t>(palette_size));
    if (!direct) {
        for (unsigned i = 0; i < palette_size; ++i) {
            data.append_varint(palette[i]);
        }
    }
    const auto long_count = kSectionStates * bits / 64;
    if (!format.implicit_words()) data.append_varint(static_cast<std::int32_t>(long_count));
    for (std::size_t i = 0; i < long_count; ++i) {
        data.append_i64(std::bit_cast<std::int64_t>(longs[i]));
    }
    if (!format.light_update) {
        data.append(section.block_light.data(), section.block_light.size());
        data.append(section.sky_light.data(), section.sky_light.size());
    }
    return true;
}

using Sections = std::array<const SectionView*, 16>;

void append_heightmaps(WriteBuffer& body, const Sections& sections, const PlayFormat& format) {
    // All supported non-air states are solid. In this projection WORLD_SURFACE
    // and MOTION_BLOCKING are therefore identical. Pre-1.16 longs may straddle
    // two entries, so the 256 nine-bit values occupy exactly 36 words.
    // Since 1.16 each word contains seven complete entries plus a padding bit.
    const bool padded = format.dimension_codec();
    std::array<std::uint64_t, 37> words{};
    const std::size_t count = padded ? 37 : 36;
    for (std::size_t column = 0; column < 256; ++column) {
        std::uint64_t height = 0;
        for (std::size_t sy = sections.size(); sy > 0 && height == 0; --sy) {
            const auto* section = sections[sy - 1];
            if (!section) continue;
            for (std::size_t y = 16; y > 0; --y) {
                if (section->states[(y - 1) * 256 + column] != 0) {
                    height = (sy - 1) * 16 + y;
                    break;
                }
            }
        }
        const auto index = padded ? column / 7 : column * 9 / 64;
        const auto shift = padded ? column % 7 * 9 : column * 9 % 64;
        words[index] |= height << shift;
        if (shift > 55) words[index + 1] |= height >> (64 - shift);
    }
    if (format.implicit_words()) {
        // 1.21.5 switched the heightmap envelope to a typed map. All states
        // in this projection are either air or solid blocks without leaves.
        body.append_varint(3);
        for (const auto type : {1, 4, 5}) {
            body.append_varint(type);
            body.append_varint(static_cast<std::int32_t>(count));
            for (std::size_t i = 0; i < count; ++i) body.append_i64(std::bit_cast<std::int64_t>(words[i]));
        }
        return;
    }
    body.append_u8(10);
    if (!format.configuration()) body.append_u16(0);
    // This order also matches the stock 1.14 compound writer on re-encoding.
    for (std::string_view name : {"MOTION_BLOCKING", "WORLD_SURFACE"}) {
        body.append_u8(12);  // TAG_Long_Array
        body.append_u16(static_cast<std::uint16_t>(name.size()));
        body.append(name.data(), name.size());
        body.append_i32(static_cast<std::int32_t>(count));
        for (std::size_t i = 0; i < count; ++i) body.append_i64(std::bit_cast<std::int64_t>(words[i]));
    }
    body.append_u8(0);
}

void append_section_mask(WriteBuffer& body, std::int32_t mask, const PlayFormat& format) {
    if (format.byte_light_masks()) {
        // BitSet.toByteArray() is little-endian and omits high zero bytes.
        const auto bits = static_cast<unsigned>(mask);
        const auto count = (static_cast<int>(std::bit_width(bits)) + 7) / 8;
        body.append_varint(static_cast<std::int32_t>(count));
        for (int i = 0; i < count; ++i) body.append_u8(static_cast<std::uint8_t>(bits >> (8 * i)));
    } else if (format.variable_height()) {
        // 1.17 uses BitSet.toLongArray(), including an empty array for mask 0.
        body.append_varint(mask == 0 ? 0 : 1);
        if (mask) body.append_i64(mask);
    } else {
        body.append_varint(mask);
    }
}

void append_light_payload(WriteBuffer& body, const Sections& sections, const PlayFormat& format) {
    // The 18 light slots cover sections -1..16. Every saved section keeps
    // its exact nibble arrays. Only the unobstructed air above the contiguous
    // saved stack (including its upper boundary) needs implicit full sky.
    constexpr std::int32_t all = (1 << 18) - 1;
    constexpr std::int32_t sky = all ^ 1;
    constexpr auto open_sky = [] {
        std::array<std::uint8_t, kSectionLightBytes> data{};
        data.fill(0xff);
        return data;
    }();
    std::int32_t block = 0;
    for (const auto* section : sections) {
        if (section && std::any_of(section->block_light.begin(), section->block_light.end(),
                                  [](std::uint8_t value) { return value != 0; })) {
            block |= 1 << (section->y + 1);
        }
    }
    constexpr auto sky_arrays = std::popcount(static_cast<unsigned>(sky));
    const auto block_arrays = std::popcount(static_cast<unsigned>(block));
    body.reserve(body.size() + 64 + (sky_arrays + block_arrays) * (kSectionLightBytes + 2));
    if (format.trust_edges()) body.append_u8(1);
    for (const auto mask : {sky, block, all ^ sky, all ^ block}) {
        append_section_mask(body, mask, format);
    }
    const auto array = [&](std::span<const std::uint8_t> bytes) {
        body.append_varint(static_cast<std::int32_t>(bytes.size()));
        body.append(bytes.data(), bytes.size());
    };
    if (format.variable_height()) body.append_varint(sky_arrays);
    for (const auto* section : sections) {
        if (section) array(section->sky_light);
        else array(open_sky);
    }
    array(open_sky);
    if (format.variable_height()) body.append_varint(block_arrays);
    for (const auto* section : sections) {
        if (section && (block & (1 << (section->y + 1)))) array(section->block_light);
    }
}

void append_single_value(WriteBuffer& out, std::int32_t state, const PlayFormat& format) {
    out.append_u8(0);  // singleton palette
    out.append_varint(state);
    if (!format.implicit_words()) out.append_varint(0);
}

}  // namespace

CodecError parse_login_start(const PacketView& packet, std::string& name, const PlayFormat& format) {
    if (packet.id != kLoginStart || !has_payload_storage(packet)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    std::string username;
    const auto error = read_string(reader, username, kNameUnits);
    if (error != CodecError::none) {
        return error;
    }
    // This loopback listener derives the offline UUID from the accepted name.
    // Neither an optional key nor a claimed UUID establishes an identity.
    if (format.generation == Generation::v119 || format.generation == Generation::v1191) {
        std::uint8_t present{};
        if (reader.read_u8(present) != CodecError::none) return CodecError::truncated;
        if (present > 1) return CodecError::invalid;
        if (present) {
            if (!reader.advance(8)) return CodecError::truncated;  // expiry
            for (int i = 0; i < 2; ++i) {  // bounded public key and signature
                std::int32_t size{};
                const auto length = reader.read_varint(size);
                if (length != CodecError::none) return length;
                if (size <= 0 || size > 4096) return CodecError::invalid;
                if (!reader.advance(static_cast<std::size_t>(size))) return CodecError::truncated;
            }
        }
    }
    if (format.configuration()) {
        if (!reader.advance(16)) return CodecError::truncated;  // mandatory UUID
    } else if (format.generation >= Generation::v1191) {
        std::uint8_t present{};
        if (reader.read_u8(present) != CodecError::none) return CodecError::truncated;
        if (present > 1) return CodecError::invalid;
        if (present && !reader.advance(16)) return CodecError::truncated;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    name = std::move(username);
    return CodecError::none;
}

CodecError parse_client_information(const PacketView& packet, std::int32_t& distance,
                                    const PlayFormat& format, bool configuration, bool* allows_listing,
                                    bool* allows_chat) {
    if ((configuration && !format.configuration()) ||
        packet.id != (configuration ? 0 : format.client_information()) || !has_payload_storage(packet)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    std::string locale;
    const auto error = read_string(reader, locale, 16);
    if (error != CodecError::none) return error;
    std::uint8_t raw{};
    if (reader.read_u8(raw) != CodecError::none) return CodecError::truncated;
    const auto option = [&](std::int32_t max_value) {
        std::int32_t value{};
        return reader.read_varint(value) == CodecError::none && value >= 0 && value <= max_value;
    };
    const auto flag = [&] {
        std::uint8_t value{};
        return reader.read_u8(value) == CodecError::none && value <= 1;
    };
    // Visibility, chat colours, skin parts and main hand, followed by
    // filtering (1.17), listing (1.18) and particle status (1.21.2).
    std::uint8_t listed = 1, filtering = 0;
    std::int32_t visibility{};
    if (reader.read_varint(visibility) != CodecError::none || visibility < 0 || visibility > 2 ||
        !flag() || !reader.advance(1) || !option(1) ||
        (format.variable_height() && (reader.read_u8(filtering) != CodecError::none || filtering > 1)) ||
        (format.combined_light() && (reader.read_u8(listed) != CodecError::none || listed > 1)) ||
        (format.motion_flags() && !option(2)) || !reader.empty()) return CodecError::invalid;
    if (allows_listing) *allows_listing = listed != 0;
    // No player text is relayed to a recipient requiring a filtering service.
    if (allows_chat) *allows_chat = !visibility && !filtering;
    // Java reads a signed byte. Negative values must not request a larger view.
    distance = raw < 128 ? raw : static_cast<std::int32_t>(raw) - 256;
    return CodecError::none;
}

CodecError parse_preview_command(const PacketView& packet, std::string& command,
                                 const PlayFormat& format) {
    if (packet.id != format.serverbound_chat || !has_payload_storage(packet)) return CodecError::invalid;
    Reader reader(packet.payload, packet.length);
    std::string text;
    const auto error = read_string(reader, text, 256);
    if (error != CodecError::none) return error;
    if (format.command_packet() && !format.split_registries()) {
        if (!reader.advance(16)) return CodecError::truncated;  // timestamp, salt
        // These commands have no signable arguments. This session sends only
        // system messages, so last-seen counts and acknowledgement bits are empty.
        // 1.19 uses [count, preview], 1.19.1 adds [last-seen count, optional],
        // and 1.19.3 uses [count, offset, 20-bit fixed BitSet].
        const std::size_t bytes = format.generation == Generation::v119 ? 2 :
                                  format.generation == Generation::v1191 ? 4 : 5;
        if (reader.remaining() < bytes) return CodecError::truncated;
        for (std::size_t i = 0; i < bytes; ++i) {
            if (reader.current()[i] != 0) return CodecError::invalid;
        }
        reader.advance(bytes);
    } else if (!format.command_packet()) {
        if (text.starts_with('/')) text.erase(0, 1);
        else text.clear();
    }
    if (!reader.empty()) return CodecError::invalid;
    command = std::move(text);
    return CodecError::none;
}

bool append_login_success(WriteBuffer& out, std::span<const std::uint8_t, 16> uuid,
                          const std::string& name, const PlayFormat& format,
                          std::span<const std::uint8_t> server_session, bool compressed) {
    if (!valid_string(name, kNameUnits) || server_session.size() != (format.server_session() ? 16U : 0U)) {
        return false;
    }
    WriteBuffer payload;
    if (format.dimension_codec()) {
        payload.append(uuid.data(), uuid.size());
    } else {
        constexpr char hex[] = "0123456789abcdef";
        std::string uuid_text;
        uuid_text.reserve(36);
        for (std::size_t i = 0; i < uuid.size(); ++i) {
            if (i == 4 || i == 6 || i == 8 || i == 10) {
                uuid_text.push_back('-');
            }
            uuid_text.push_back(hex[uuid[i] >> 4]);
            uuid_text.push_back(hex[uuid[i] & 0x0F]);
        }
        payload.append_string(uuid_text);
    }
    payload.append_string(name);
    if (format.generation >= Generation::v119) payload.append_varint(0);  // no profile properties
    if (format.split_registries() && format.generation < Generation::v1212) payload.append_u8(0);
    if (format.server_session()) payload.append(server_session.data(), server_session.size());
    if (format.generation >= Generation::v264) payload.append_u8(compressed ? 2 : 0);
    packet_append(out, kLoginSuccess, payload.raw());
    return true;
}

bool append_encryption_request(WriteBuffer& out, const std::string& server_id,
                               std::span<const std::uint8_t> public_key,
                               std::span<const std::uint8_t> verify_token) {
    if (!valid_string(server_id, 20) || public_key.size() > kMaxLegacyPacketBody ||
        verify_token.size() > kMaxLegacyPacketBody) {
        return false;
    }
    const auto payload_size = varint_size(static_cast<std::uint32_t>(server_id.size())) +
                              server_id.size() +
                              varint_size(static_cast<std::uint32_t>(public_key.size())) +
                              public_key.size() +
                              varint_size(static_cast<std::uint32_t>(verify_token.size())) +
                              verify_token.size();
    if (payload_size >= kMaxLegacyPacketBody) {
        return false;
    }
    WriteBuffer payload;
    payload.reserve(payload_size);
    payload.append_string(server_id);
    payload.append_varint(static_cast<std::int32_t>(public_key.size()));
    payload.append(public_key.data(), public_key.size());
    payload.append_varint(static_cast<std::int32_t>(verify_token.size()));
    payload.append(verify_token.data(), verify_token.size());
    packet_append(out, kLoginEncryptionRequest, payload.raw());
    return true;
}

bool append_preview_configuration(WriteBuffer& out, const PlayFormat& format) {
    if (!format.configuration()) return false;
    WriteBuffer payload;
    payload.append_varint(1);
    payload.append_string("minecraft:vanilla");
    packet_append(out, format.enabled_features, payload.raw());
    if (format.split_registries()) {
        // A projected 1.12.2 save has no matching current-version data pack.
        // Offer an empty list, wait for the reply, then include each entry.
        payload.clear();
        payload.append_varint(0);
        packet_append(out, format.enabled_features + 2, payload.raw());
        return true;
    }
    return append_preview_registries(out, format);
}

bool append_preview_registries(WriteBuffer& out, const PlayFormat& format) {
    if (!format.configuration()) return false;
    WriteBuffer payload;
    if (format.split_registries()) {
        PreviewRegistry(out, format).write(true);
    } else {
        PreviewRegistry(payload, format).write(true);
        packet_append(out, 0x05, payload.raw());  // grouped Registry Data
        payload.clear();
    }
    payload.append_varint(0);  // no custom tag collections
    packet_append(out, format.enabled_features + 1, payload.raw());
    packet_append(out, format.split_registries() ? 0x03 : 0x02, nullptr, 0);
    return true;
}

bool append_join_game(WriteBuffer& out, const JoinGame& join, const PlayFormat& format) {
    if (join.game_mode > 3 || join.difficulty > 3 || !valid_string(join.level_type, 16)) {
        return false;
    }
    WriteBuffer payload;
    payload.append_i32(join.entity_id);
    if (format.cache_radius && (join.view_distance < 1 || join.view_distance > 8)) return false;
    const auto simulation = join.simulation_distance ? join.simulation_distance : join.view_distance;
    if (format.combined_light() && (simulation < 1 || simulation > 8)) return false;
    if (format.biome_registry()) payload.append_u8(join.hardcore ? 1 : 0);
    if (format.configuration()) {
        if (join.dimension != 0 || join.level_type != "flat") return false;
        payload.append_varint(1);
        payload.append_string("minecraft:overworld");
        payload.append_varint(join.max_players);
        payload.append_varint(join.view_distance);
        payload.append_varint(simulation);
        payload.append_u8(join.reduced_debug_info ? 1 : 0);
        payload.append_u8(1);  // show death screen
        payload.append_u8(0);  // limited crafting
        if (format.split_registries()) payload.append_varint(0);
        else payload.append_string("minecraft:overworld");  // dimension type
        payload.append_string("minecraft:overworld");  // level key
        if (format.generation < Generation::v264) payload.append_i64(0);
        payload.append_u8(join.game_mode);
        // 26.3 uses GameType.OPTIONAL_STREAM_CODEC with zero for absent.
        payload.append_u8(format.generation >= Generation::v263 ? 0 : 0xff);
        if (format.generation < Generation::v264) payload.append_u8(0);  // debug world
        payload.append_u8(1);     // flat
        payload.append_u8(0);     // death location
        payload.append_varint(0); // portal cooldown
        if (format.generation >= Generation::v1212) payload.append_varint(63);  // Overworld sea level
        if (format.server_session()) payload.append_u8(0);  // offline, loopback only
        if (format.split_registries()) payload.append_u8(0);  // no secure chat
        packet_append(out, format.join_game, payload.raw());
        return true;
    }
    const auto hardcore = join.hardcore && !format.biome_registry() ? 0x08 : 0;
    payload.append_u8(static_cast<std::uint8_t>(join.game_mode | hardcore));
    if (format.dimension_codec()) {
        if (join.dimension != 0 || join.level_type != "flat") return false;
        payload.append_u8(format.biome_registry() ? 0xff : 0);  // no previous mode
        payload.append_varint(1);
        payload.append_string("minecraft:overworld");
        PreviewRegistry(payload, format).write(format.biome_registry());
        payload.append_string("minecraft:overworld");
    } else {
        payload.append_i32(join.dimension);
        if (!format.difficulty) payload.append_u8(join.difficulty);
    }
    // In a single-biome preview, zooming the biome grid is independent of the
    // hashed seed. Never send a raw world seed or imply world generation.
    if (format.biome_volume()) payload.append_i64(0);
    if (format.biome_registry()) payload.append_varint(join.max_players);
    else payload.append_u8(join.max_players);
    if (!format.dimension_codec()) payload.append_string(join.level_type);
    if (format.cache_radius) payload.append_varint(join.view_distance);
    if (format.combined_light()) payload.append_varint(simulation);
    payload.append_u8(join.reduced_debug_info ? 1 : 0);
    if (format.biome_volume()) payload.append_u8(1);  // show death screen
    if (format.dimension_codec()) {
        payload.append_u8(0);  // debug world
        payload.append_u8(1);  // flat
    }
    if (format.generation >= Generation::v119) payload.append_u8(0);  // no last death location
    if (format.generation >= Generation::v120) payload.append_varint(0);  // portal cooldown
    packet_append(out, format.join_game, payload.raw());
    return true;
}

bool append_player_position(WriteBuffer& out, const PlayerPosition& position, const PlayFormat& format) {
    if (position.relative_flags > 0x1F) {
        return false;
    }
    WriteBuffer payload;
    if (format.motion_flags()) payload.append_varint(position.teleport_id);
    payload.append_i64(std::bit_cast<std::int64_t>(position.x));
    payload.append_i64(std::bit_cast<std::int64_t>(position.y));
    payload.append_i64(std::bit_cast<std::int64_t>(position.z));
    if (format.motion_flags()) {
        for (int i = 0; i < 3; ++i) payload.append_i64(0);  // no retained velocity
    }
    payload.append_i32(std::bit_cast<std::int32_t>(position.yaw));
    payload.append_i32(std::bit_cast<std::int32_t>(position.pitch));
    if (format.motion_flags()) {
        payload.append_i32(position.relative_flags);
    } else {
        payload.append_u8(position.relative_flags);
        payload.append_varint(position.teleport_id);
    }
    if (format.dismount_flag()) payload.append_u8(0);
    packet_append(out, format.position, payload.raw());
    return true;
}

CodecError parse_teleport_confirm(const PacketView& packet, std::int32_t& teleport_id) noexcept {
    return parse_scalar(packet, kServerboundTeleportConfirm, &Reader::read_varint, teleport_id);
}

CodecError parse_applied_teleport(const PacketView& packet, PlayerPosition& applied) noexcept {
    if (packet.id != kServerboundTeleportConfirm || !has_payload_storage(packet)) return CodecError::invalid;
    Reader reader(packet.payload, packet.length);
    PlayerPosition pose{};
    const auto id_error = reader.read_varint(pose.teleport_id);
    if (id_error != CodecError::none) return id_error;
    if (read_float(reader, &Reader::read_i64, pose.x) != CodecError::none ||
        read_float(reader, &Reader::read_i64, pose.y) != CodecError::none ||
        read_float(reader, &Reader::read_i64, pose.z) != CodecError::none ||
        read_float(reader, &Reader::read_i32, pose.yaw) != CodecError::none ||
        read_float(reader, &Reader::read_i32, pose.pitch) != CodecError::none) {
        return CodecError::truncated;
    }
    if (!reader.empty()) return CodecError::invalid;
    applied = pose;
    return CodecError::none;
}

void append_keepalive(WriteBuffer& out, std::int64_t id, const PlayFormat& format) {
    WriteBuffer payload;
    payload.append_i64(id);
    packet_append(out, format.keep_alive, payload.raw());
}

CodecError parse_keepalive(const PacketView& packet, std::int64_t& id) noexcept {
    return parse_scalar(packet, kServerboundKeepAlive, &Reader::read_i64, id);
}

CodecError parse_player_move(const PacketView& packet, PlayerMove& move, const PlayFormat& format) noexcept {
    if (packet.id < kServerboundPlayerGround || packet.id > kServerboundPlayerLook ||
        !has_payload_storage(packet)) {
        return CodecError::invalid;
    }
    PlayerMove player;
    player.has_position = packet.id == kServerboundPlayerPosition ||
                          packet.id == kServerboundPlayerPositionLook;
    player.has_rotation = packet.id == kServerboundPlayerLook ||
                          packet.id == kServerboundPlayerPositionLook;
    Reader reader(packet.payload, packet.length);
    // Fixed-width fields cannot return errors other than truncated.
    if (player.has_position &&
        (read_float(reader, &Reader::read_i64, player.x) != CodecError::none ||
         read_float(reader, &Reader::read_i64, player.y) != CodecError::none ||
         read_float(reader, &Reader::read_i64, player.z) != CodecError::none)) {
        return CodecError::truncated;
    }
    if (player.has_rotation &&
        (read_float(reader, &Reader::read_i32, player.yaw) != CodecError::none ||
         read_float(reader, &Reader::read_i32, player.pitch) != CodecError::none)) {
        return CodecError::truncated;
    }
    std::uint8_t ground = 0;
    if (reader.read_u8(ground) != CodecError::none) {
        return CodecError::truncated;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    if (format.motion_flags()) {
        if (ground > 3) return CodecError::invalid;
        player.on_ground = (ground & 1) != 0;
        player.horizontal_collision = (ground & 2) != 0;
    } else {
        player.on_ground = ground != 0;
    }
    move = player;
    return CodecError::none;
}

CodecError parse_plugin_message(const PacketView& packet, PluginMessage& message) {
    if (packet.id != kServerboundPluginMessage || !has_payload_storage(packet)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    PluginMessage result;
    const auto error = read_string(reader, result.channel, kChannelUnits);
    if (error != CodecError::none) {
        return error;
    }
    if (reader.remaining() > kServerboundPluginBytes) {
        return CodecError::too_long;
    }
    result.data = {reader.current(), reader.remaining()};
    message = std::move(result);
    return CodecError::none;
}

bool append_plugin_message(WriteBuffer& out, const std::string& channel,
                           std::span<const std::uint8_t> data) {
    if (data.size() > kClientboundPluginBytes || !valid_string(channel, kChannelUnits)) {
        return false;
    }
    WriteBuffer payload;
    payload.append_string(channel);
    payload.append(data.data(), data.size());
    packet_append(out, kClientboundPluginMessage, payload.raw());
    return true;
}

bool is_canonical_state(std::uint16_t state) noexcept {
    return state < kLegacyStateRange &&
           (kCanonicalMetadata[state >> 4] & (1U << (state & 0xF))) != 0;
}

bool append_block_change(WriteBuffer& out, std::int32_t x, std::int32_t y, std::int32_t z,
                         std::uint16_t state) {
    constexpr std::int32_t horizontal_half_range = 1 << 25;
    constexpr std::int32_t vertical_half_range = 1 << 11;
    if (x < -horizontal_half_range || x >= horizontal_half_range ||
        y < -vertical_half_range || y >= vertical_half_range ||
        z < -horizontal_half_range || z >= horizontal_half_range ||
        !is_canonical_state(state)) {
        return false;
    }
    constexpr std::uint64_t horizontal_mask = (1ULL << 26) - 1;
    constexpr std::uint64_t vertical_mask = (1ULL << 12) - 1;
    // et.g() uses the 1.12 order x, y, z from most to least significant bits.
    const auto packed = ((static_cast<std::uint64_t>(x) & horizontal_mask) << 38) |
                        ((static_cast<std::uint64_t>(y) & vertical_mask) << 26) |
                        (static_cast<std::uint64_t>(z) & horizontal_mask);
    WriteBuffer payload;
    payload.append_i64(std::bit_cast<std::int64_t>(packed));
    payload.append_varint(state);
    packet_append(out, kClientboundBlockChange, payload.raw());
    return true;
}

bool append_chunk_data(WriteBuffer& out, const ChunkData& chunk, const PlayFormat& format) {
    constexpr std::size_t max_sections = 16;
    if (format.flattened() && (!chunk.full_chunk || !chunk.has_sky_light || !chunk.block_entities.empty())) {
        return false;
    }
    if (chunk.sections.size() > max_sections ||
        chunk.biomes.size() != (chunk.full_chunk ? kChunkBiomeBytes : 0)) {
        return false;
    }
    Sections by_y{};
    std::int32_t mask = 0;
    for (const auto& section : chunk.sections) {
        if (section.y >= by_y.size() || by_y[section.y] != nullptr ||
            section.sky_light.size() != (chunk.has_sky_light ? kSectionLightBytes : 0)) {
            return false;
        }
        by_y[section.y] = &section;
        mask |= 1 << section.y;
    }

    // Interior holes cannot be assigned sky light without a lighting engine.
    if (format.light_update && (mask == 0 || (mask & (mask + 1)) != 0)) return false;
    WriteBuffer data;
    for (const auto* section : by_y) {
        if (section != nullptr && !append_section(data, *section, format)) {
            return false;
        }
        if (format.combined_light()) {
            if (!section) {
                // The contiguous saved stack is followed by empty upper air.
                data.append_u16(0);
                if (format.fluid_count()) data.append_u16(0);
                append_single_value(data, 0, format);
            }
            append_single_value(data, format.plains_id(), format);
        }
    }
    if (format.flattened()) {
        for (const auto biome : chunk.biomes) {
            if (biome != 1) return false;  // plains
            if (!format.biome_volume()) data.append_i32(biome);
        }
    } else {
        data.append(chunk.biomes.data(), chunk.biomes.size());
    }

    // Bound the final frame before copying caller-provided NBT. Legacy packet
    // roots contain the compound tag and a zero-length root name.
    if (chunk.block_entities.size() > kMaxLegacyPacketBody / 4) {
        return false;
    }
    constexpr std::size_t fixed_header = 1 + 4 + 4 + 1;  // packet id, x, z, full flag
    const auto mask_bytes = varint_size(static_cast<std::uint32_t>(mask));
    const auto data_size_bytes = varint_size(static_cast<std::uint32_t>(data.size()));
    const auto entity_count = static_cast<std::int32_t>(chunk.block_entities.size());
    const auto entity_count_bytes = varint_size(static_cast<std::uint32_t>(entity_count));
    std::size_t remaining = kMaxLegacyPacketBody - fixed_header - mask_bytes - data_size_bytes -
                            data.size() - entity_count_bytes;
    for (const auto nbt : chunk.block_entities) {
        if (nbt.size() < 4 || nbt.size() > remaining || nbt[0] != 10 ||
            nbt[1] != 0 || nbt[2] != 0 || nbt.back() != 0) {
            return false;
        }
        remaining -= nbt.size();
    }

    WriteBuffer payload;
    payload.append_i32(chunk.x);
    payload.append_i32(chunk.z);
    if (!format.variable_height()) payload.append_u8(chunk.full_chunk ? 1 : 0);
    if (format.generation == Generation::v116) payload.append_u8(1);  // replace old data
    if (!format.combined_light()) append_section_mask(payload, mask, format);
    if (format.light_update) append_heightmaps(payload, by_y, format);
    if (format.biome_volume() && !format.combined_light()) {
        // 1.15 moved biomes out of the section buffer. All 256 source columns
        // are plains, so all 4 x 4 x 64 samples of the volume must be plains.
        if (format.biome_registry()) {
            payload.append_varint(1024);
            for (int i = 0; i < 1024; ++i) payload.append_varint(1);
        } else {
            for (int i = 0; i < 1024; ++i) payload.append_i32(1);
        }
    }
    payload.append_varint(static_cast<std::int32_t>(data.size()));
    payload.append(data.data(), data.size());
    payload.append_varint(entity_count);
    for (const auto nbt : chunk.block_entities) {
        payload.append(nbt.data(), nbt.size());
    }
    if (format.combined_light()) append_light_payload(payload, by_y, format);
    packet_append(out, format.chunk_data, payload.raw());
    if (format.light_update && !format.combined_light()) {
        WriteBuffer light;
        light.append_varint(chunk.x);
        light.append_varint(chunk.z);
        append_light_payload(light, by_y, format);
        packet_append(out, format.light_update, light.raw());
    }
    return true;
}

}  // namespace mc::net::legacy340
