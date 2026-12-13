#include "legacy340.h"

#include <array>
#include <bit>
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
bool append_section(WriteBuffer& data, const SectionView& section) {
    std::array<int, kLegacyStateRange> local_index;
    local_index.fill(-1);
    std::array<std::uint16_t, 256> palette{};
    unsigned palette_size = 1;
    local_index[0] = 0;
    for (const auto state : section.states) {
        if (!is_canonical_state(state)) {
            return false;
        }
        if (palette_size <= palette.size() && local_index[state] == -1) {
            if (palette_size < palette.size()) {
                palette[palette_size] = state;
            }
            local_index[state] = static_cast<int>(palette_size++);
        }
    }

    const bool direct = palette_size > palette.size();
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

    data.append_u8(static_cast<std::uint8_t>(bits));
    data.append_varint(direct ? 0 : static_cast<std::int32_t>(palette_size));
    if (!direct) {
        for (unsigned i = 0; i < palette_size; ++i) {
            data.append_varint(palette[i]);
        }
    }
    const auto long_count = kSectionStates * bits / 64;
    data.append_varint(static_cast<std::int32_t>(long_count));
    for (std::size_t i = 0; i < long_count; ++i) {
        data.append_i64(std::bit_cast<std::int64_t>(longs[i]));
    }
    data.append(section.block_light.data(), section.block_light.size());
    data.append(section.sky_light.data(), section.sky_light.size());
    return true;
}

}  // namespace

CodecError parse_login_start(const PacketView& packet, std::string& name) {
    if (packet.id != kLoginStart || !has_payload_storage(packet)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    std::string username;
    const auto error = read_string(reader, username, kNameUnits);
    if (error != CodecError::none) {
        return error;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    name = std::move(username);
    return CodecError::none;
}

bool append_login_success(WriteBuffer& out, std::span<const std::uint8_t, 16> uuid,
                          const std::string& name) {
    if (!valid_string(name, kNameUnits)) {
        return false;
    }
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
    WriteBuffer payload;
    payload.append_string(uuid_text);
    payload.append_string(name);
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

bool append_join_game(WriteBuffer& out, const JoinGame& join) {
    if (join.game_mode > 3 || join.difficulty > 3 || !valid_string(join.level_type, 16)) {
        return false;
    }
    WriteBuffer payload;
    payload.append_i32(join.entity_id);
    payload.append_u8(static_cast<std::uint8_t>(join.game_mode | (join.hardcore ? 0x08 : 0)));
    payload.append_i32(join.dimension);
    payload.append_u8(join.difficulty);
    payload.append_u8(join.max_players);
    payload.append_string(join.level_type);
    payload.append_u8(join.reduced_debug_info ? 1 : 0);
    packet_append(out, kClientboundJoinGame, payload.raw());
    return true;
}

bool append_player_position(WriteBuffer& out, const PlayerPosition& position) {
    if (position.relative_flags > 0x1F) {
        return false;
    }
    WriteBuffer payload;
    payload.append_i64(std::bit_cast<std::int64_t>(position.x));
    payload.append_i64(std::bit_cast<std::int64_t>(position.y));
    payload.append_i64(std::bit_cast<std::int64_t>(position.z));
    payload.append_i32(std::bit_cast<std::int32_t>(position.yaw));
    payload.append_i32(std::bit_cast<std::int32_t>(position.pitch));
    payload.append_u8(position.relative_flags);
    payload.append_varint(position.teleport_id);
    packet_append(out, kClientboundPlayerPosition, payload.raw());
    return true;
}

CodecError parse_teleport_confirm(const PacketView& packet, std::int32_t& teleport_id) noexcept {
    return parse_scalar(packet, kServerboundTeleportConfirm, &Reader::read_varint, teleport_id);
}

void append_keepalive(WriteBuffer& out, std::int64_t id) {
    WriteBuffer payload;
    payload.append_i64(id);
    packet_append(out, kClientboundKeepAlive, payload.raw());
}

CodecError parse_keepalive(const PacketView& packet, std::int64_t& id) noexcept {
    return parse_scalar(packet, kServerboundKeepAlive, &Reader::read_i64, id);
}

CodecError parse_player_move(const PacketView& packet, PlayerMove& move) noexcept {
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
    player.on_ground = ground != 0;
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

bool append_chunk_data(WriteBuffer& out, const ChunkData& chunk) {
    constexpr std::size_t max_sections = 16;
    if (chunk.sections.size() > max_sections ||
        chunk.biomes.size() != (chunk.full_chunk ? kChunkBiomeBytes : 0)) {
        return false;
    }
    std::array<const SectionView*, max_sections> by_y{};
    std::int32_t mask = 0;
    for (const auto& section : chunk.sections) {
        if (section.y >= by_y.size() || by_y[section.y] != nullptr ||
            section.sky_light.size() != (chunk.has_sky_light ? kSectionLightBytes : 0)) {
            return false;
        }
        by_y[section.y] = &section;
        mask |= 1 << section.y;
    }

    WriteBuffer data;
    for (const auto* section : by_y) {
        if (section != nullptr && !append_section(data, *section)) {
            return false;
        }
    }
    data.append(chunk.biomes.data(), chunk.biomes.size());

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
    payload.append_u8(chunk.full_chunk ? 1 : 0);
    payload.append_varint(mask);
    payload.append_varint(static_cast<std::int32_t>(data.size()));
    payload.append(data.data(), data.size());
    payload.append_varint(entity_count);
    for (const auto nbt : chunk.block_entities) {
        payload.append(nbt.data(), nbt.size());
    }
    packet_append(out, kClientboundChunkData, payload.raw());
    return true;
}

}  // namespace mc::net::legacy340
