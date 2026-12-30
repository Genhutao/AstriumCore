#pragma once

#include <cstdint>
#include <optional>
#include <span>
#include <string_view>

#include "modern778.h"

namespace mc::net::modern778 {

// Stock 26.4 GameProtocols dispatch IDs.
inline constexpr std::int32_t kPlayClientboundLogin = 0x33;
inline constexpr std::int32_t kPlayClientboundPlayerPosition = 0x4A;
inline constexpr std::int32_t kPlayClientboundPlayerRotation = 0x4B;
inline constexpr std::int32_t kPlayClientboundRespawn = 0x55;
inline constexpr std::int32_t kPlayServerboundAcceptTeleportation = 0x00;
inline constexpr std::int32_t kPlayServerboundMovePlayerRotation = 0x20;

inline constexpr std::uint8_t kKeepAttributeModifiers = 0x01;
inline constexpr std::uint8_t kKeepEntityData = 0x02;
inline constexpr std::uint8_t kKeepAllRespawnData = kKeepAttributeModifiers | kKeepEntityData;

namespace relative {
inline constexpr std::uint32_t x = 1U << 0;
inline constexpr std::uint32_t y = 1U << 1;
inline constexpr std::uint32_t z = 1U << 2;
inline constexpr std::uint32_t yaw = 1U << 3;
inline constexpr std::uint32_t pitch = 1U << 4;
inline constexpr std::uint32_t delta_x = 1U << 5;
inline constexpr std::uint32_t delta_y = 1U << 6;
inline constexpr std::uint32_t delta_z = 1U << 7;
inline constexpr std::uint32_t rotate_delta = 1U << 8;
inline constexpr std::uint32_t all = (1U << 9) - 1U;
}  // namespace relative

enum class GameMode : std::uint8_t { survival = 0, creative = 1, adventure = 2, spectator = 3 };

struct GlobalPosition {
    std::string_view dimension;
    std::int32_t x = 0;
    std::int32_t y = 0;
    std::int32_t z = 0;
};

struct CommonPlayerSpawnInfo {
    std::string_view dimension_type;  // Key in the synchronized minecraft:dimension_type registry.
    std::string_view dimension;       // The active world's level key.
    GameMode game_mode = GameMode::survival;
    std::optional<GameMode> previous_game_mode;
    bool is_flat = false;
    std::optional<GlobalPosition> last_death_location;
    std::int32_t portal_cooldown = 0;
    std::int32_t sea_level = 0;
};

struct PlayLogin {
    std::int32_t player_id = 0;
    bool hardcore = false;
    std::span<const std::string_view> levels;  // Unique level keys in the caller's wire order.
    std::int32_t max_players = 0;
    std::int32_t chunk_radius = 0;
    std::int32_t simulation_distance = 0;
    bool reduced_debug_info = false;
    bool show_death_screen = false;
    bool limited_crafting = false;
    CommonPlayerSpawnInfo spawn;
    bool online_mode = false;
    bool enforces_secure_chat = false;
};

struct Position {
    double x = 0.0;
    double y = 0.0;
    double z = 0.0;
};

struct PlayerPosition {
    std::int32_t teleport_id = 0;
    Position position;
    Position delta_movement;
    float yaw = 0.0F;
    float pitch = 0.0F;
    std::uint32_t relatives = 0;
};

struct PlayerRotation {
    float yaw = 0.0F;
    bool relative_yaw = false;
    float pitch = 0.0F;
    bool relative_pitch = false;
};

struct MovePlayerRotation {
    float yaw = 0.0F;
    float pitch = 0.0F;
    bool on_ground = false;
    bool horizontal_collision = false;
};

struct TeleportAcknowledgement {
    std::int32_t teleport_id = 0;
    Position position;
    float yaw = 0.0F;
    float pitch = 0.0F;
};

// Appenders write complete uncompressed frames. Returning false leaves out unchanged.
// Pass the unique dimension type keys in the exact entry order advertised in CONFIGURATION.
// The registry holder ID is the position of spawn.dimension_type in that sequence.
// Supply canonical namespace:path Identifiers and world metadata from the active level.
bool append_play_login(WriteBuffer& out, const PlayLogin& login,
                       std::span<const std::string_view> dimension_types,
                       Release release = Release::v264, std::int64_t biome_seed = 0);
bool append_play_respawn(WriteBuffer& out, const CommonPlayerSpawnInfo& spawn,
                         std::uint8_t data_to_keep, std::span<const std::string_view> dimension_types);
bool append_play_player_position(WriteBuffer& out, const PlayerPosition& position, Release release = Release::v264);
void append_play_player_rotation(WriteBuffer& out, const PlayerRotation& rotation);

// Parse one complete decoded PLAY PacketView. On error, out is unchanged.
// The caller checks the pending teleport ID and applies movement validation.
CodecError parse_play_teleport_ack(const PacketView& packet, TeleportAcknowledgement& out) noexcept;
CodecError parse_play_move_player_rotation(const PacketView& packet, MovePlayerRotation& out) noexcept;

}  // namespace mc::net::modern778
