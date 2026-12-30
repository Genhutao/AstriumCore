#include "modern778_play.h"

#include <algorithm>
#include <bit>
#include <limits>
#include <unordered_set>

namespace mc::net::modern778 {
namespace {

constexpr std::size_t kIdentifierLimit = 32767;
// Mojang's three-byte frame length includes the one-byte PLAY dispatch ID.
constexpr std::size_t kMaxPlayPayload = (1U << 21) - 2U;

bool is_namespace_char(char ch) noexcept {
    return (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') ||
           ch == '_' || ch == '-' || ch == '.';
}

bool valid_identifier(std::string_view id) noexcept {
    const auto colon = id.find(':');
    return id.size() <= kIdentifierLimit && colon != 0 && colon != std::string_view::npos &&
           std::ranges::all_of(id.substr(0, colon), is_namespace_char) &&
           std::ranges::all_of(id.substr(colon + 1), [](char ch) {
               return is_namespace_char(ch) || ch == '/';
           });
}

void append_identifier(WriteBuffer& out, std::string_view id) {
    out.append_varint(static_cast<std::int32_t>(id.size()));
    out.append(id.data(), id.size());
}

bool valid_game_mode(GameMode mode) noexcept {
    return mode <= GameMode::spectator;
}

bool valid_death_position(const GlobalPosition& death) noexcept {
    constexpr std::int32_t xz_limit = 1 << 25;
    constexpr std::int32_t y_limit = 1 << 11;
    return valid_identifier(death.dimension) && death.x >= -xz_limit && death.x < xz_limit &&
           death.y >= -y_limit && death.y < y_limit && death.z >= -xz_limit && death.z < xz_limit;
}

void append_death_position(WriteBuffer& out, const GlobalPosition& death) {
    constexpr std::uint64_t xz_mask = (1ULL << 26) - 1;
    constexpr std::uint64_t y_mask = (1ULL << 12) - 1;
    const auto x = static_cast<std::uint64_t>(death.x) & xz_mask;
    const auto y = static_cast<std::uint64_t>(death.y) & y_mask;
    const auto z = static_cast<std::uint64_t>(death.z) & xz_mask;
    append_identifier(out, death.dimension);
    out.append_i64(std::bit_cast<std::int64_t>((x << 38U) | (z << 12U) | y));
}

bool append_spawn_info(WriteBuffer& payload, const CommonPlayerSpawnInfo& spawn,
                       std::span<const std::string_view> dimension_types, Release release = Release::v264,
                       std::int64_t biome_seed = 0) {
    if (!valid_identifier(spawn.dimension_type) || !valid_identifier(spawn.dimension) ||
        !valid_game_mode(spawn.game_mode) ||
        (spawn.previous_game_mode && !valid_game_mode(*spawn.previous_game_mode)) ||
        (spawn.last_death_location && !valid_death_position(*spawn.last_death_location))) {
        return false;
    }
    const auto type = std::ranges::find(dimension_types, spawn.dimension_type);
    if (type == dimension_types.end() || type - dimension_types.begin() > std::numeric_limits<std::int32_t>::max()) {
        return false;
    }
    payload.append_varint(static_cast<std::int32_t>(type - dimension_types.begin()));
    append_identifier(payload, spawn.dimension);
    if (release == Release::v263) payload.append_i64(biome_seed);
    payload.append_varint(static_cast<std::int32_t>(spawn.game_mode));
    payload.append_varint(spawn.previous_game_mode ? 1 + static_cast<std::int32_t>(*spawn.previous_game_mode) : 0);
    if (release == Release::v263) payload.append_u8(0);  // not a debug world
    payload.append_u8(spawn.is_flat);
    payload.append_u8(spawn.last_death_location.has_value());
    if (spawn.last_death_location) {
        append_death_position(payload, *spawn.last_death_location);
    }
    payload.append_varint(spawn.portal_cooldown);
    payload.append_varint(spawn.sea_level);
    return true;
}

void append_position(WriteBuffer& payload, const Position& position) {
    payload.append_i64(std::bit_cast<std::int64_t>(position.x));
    payload.append_i64(std::bit_cast<std::int64_t>(position.y));
    payload.append_i64(std::bit_cast<std::int64_t>(position.z));
}

void append_float(WriteBuffer& payload, float value) {
    payload.append_i32(std::bit_cast<std::int32_t>(value));
}

CodecError read_float(Reader& reader, float& value) noexcept {
    std::int32_t bits = 0;
    if (const auto err = reader.read_i32(bits); err != CodecError::none) {
        return err;
    }
    value = std::bit_cast<float>(bits);
    return CodecError::none;
}

bool matches_packet(const PacketView& packet, std::int32_t id) noexcept {
    return packet.id == id && (packet.payload != nullptr || packet.length == 0);
}

}  // namespace

bool append_play_login(WriteBuffer& out, const PlayLogin& login,
                       std::span<const std::string_view> dimension_types, Release release, std::int64_t biome_seed) {
    // A canonical Identifier occupies at least two characters plus its length byte.
    if (login.levels.size() > kMaxPlayPayload / 3U) {
        return false;
    }
    WriteBuffer payload;
    payload.append_i32(login.player_id);
    payload.append_u8(login.hardcore);
    payload.append_varint(static_cast<std::int32_t>(login.levels.size()));
    std::unordered_set<std::string_view> seen;
    for (const auto level : login.levels) {
        if (!valid_identifier(level) || !seen.insert(level).second) {
            return false;
        }
        append_identifier(payload, level);
        if (payload.size() > kMaxPlayPayload) {
            return false;
        }
    }
    payload.append_varint(login.max_players);
    payload.append_varint(login.chunk_radius);
    payload.append_varint(login.simulation_distance);
    payload.append_u8(login.reduced_debug_info);
    payload.append_u8(login.show_death_screen);
    payload.append_u8(login.limited_crafting);
    if (!append_spawn_info(payload, login.spawn, dimension_types, release, biome_seed)) {
        return false;
    }
    payload.append_u8(login.online_mode);
    payload.append_u8(login.enforces_secure_chat);
    if (payload.size() > kMaxPlayPayload) {
        return false;
    }
    packet_append(out, clientbound_play(release, kPlayClientboundLogin), payload.raw());
    return true;
}

bool append_play_respawn(WriteBuffer& out, const CommonPlayerSpawnInfo& spawn,
                         std::uint8_t data_to_keep, std::span<const std::string_view> dimension_types) {
    WriteBuffer payload;
    if (!append_spawn_info(payload, spawn, dimension_types)) {
        return false;
    }
    payload.append_u8(data_to_keep);
    packet_append(out, kPlayClientboundRespawn, payload.raw());
    return true;
}

bool append_play_player_position(WriteBuffer& out, const PlayerPosition& position, Release release) {
    if ((position.relatives & ~relative::all) != 0) {
        return false;
    }
    WriteBuffer payload;
    payload.append_varint(position.teleport_id);
    append_position(payload, position.position);
    append_position(payload, position.delta_movement);
    append_float(payload, position.yaw);
    append_float(payload, position.pitch);
    payload.append_i32(std::bit_cast<std::int32_t>(position.relatives));
    packet_append(out, clientbound_play(release, kPlayClientboundPlayerPosition), payload.raw());
    return true;
}

void append_play_player_rotation(WriteBuffer& out, const PlayerRotation& rotation) {
    WriteBuffer payload;
    append_float(payload, rotation.yaw);
    payload.append_u8(rotation.relative_yaw);
    append_float(payload, rotation.pitch);
    payload.append_u8(rotation.relative_pitch);
    packet_append(out, kPlayClientboundPlayerRotation, payload.raw());
}

CodecError parse_play_teleport_ack(const PacketView& packet, TeleportAcknowledgement& out) noexcept {
    if (!matches_packet(packet, kPlayServerboundAcceptTeleportation)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    TeleportAcknowledgement decoded;
    std::int64_t x = 0;
    std::int64_t y = 0;
    std::int64_t z = 0;
    auto err = reader.read_varint(decoded.teleport_id);
    if (err != CodecError::none ||
        (err = reader.read_i64(x)) != CodecError::none ||
        (err = reader.read_i64(y)) != CodecError::none ||
        (err = reader.read_i64(z)) != CodecError::none ||
        (err = read_float(reader, decoded.yaw)) != CodecError::none ||
        (err = read_float(reader, decoded.pitch)) != CodecError::none) {
        return err;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    decoded.position = {std::bit_cast<double>(x), std::bit_cast<double>(y), std::bit_cast<double>(z)};
    out = decoded;
    return CodecError::none;
}

CodecError parse_play_move_player_rotation(const PacketView& packet, MovePlayerRotation& out) noexcept {
    if (!matches_packet(packet, kPlayServerboundMovePlayerRotation)) {
        return CodecError::invalid;
    }
    Reader reader(packet.payload, packet.length);
    MovePlayerRotation decoded;
    std::uint8_t flags = 0;
    auto err = read_float(reader, decoded.yaw);
    if (err != CodecError::none ||
        (err = read_float(reader, decoded.pitch)) != CodecError::none ||
        (err = reader.read_u8(flags)) != CodecError::none) {
        return err;
    }
    if (!reader.empty()) {
        return CodecError::invalid;
    }
    decoded.on_ground = (flags & 1U) != 0;
    decoded.horizontal_collision = (flags & 2U) != 0;
    out = decoded;
    return CodecError::none;
}

}  // namespace mc::net::modern778
