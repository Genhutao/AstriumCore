#pragma once

#include <cstddef>
#include <cstdint>
#include <span>
#include <string>

#include "packet.h"

namespace mc::net::legacy340 {

// Mojang 1.12.2 server.jar (SHA-1 886945bfb2b978778c3a0288fd7fab09d315b25f).
// LOGIN registrations are in gx$4, PLAY registrations are in gx$2.
inline constexpr std::int32_t kProtocolVersion = 340;
inline constexpr std::int32_t kLoginStart = 0x00;                  // mm
inline constexpr std::int32_t kLoginEncryptionRequest = 0x01;      // mi
inline constexpr std::int32_t kLoginSuccess = 0x02;                // mh
inline constexpr std::int32_t kClientboundBlockChange = 0x0B;       // ij
inline constexpr std::int32_t kClientboundPluginMessage = 0x18;     // iw
inline constexpr std::int32_t kClientboundKeepAlive = 0x1F;         // jd
inline constexpr std::int32_t kClientboundChunkData = 0x20;         // je
inline constexpr std::int32_t kClientboundJoinGame = 0x23;          // jh
inline constexpr std::int32_t kClientboundPlayerPosition = 0x2F;   // jq
inline constexpr std::int32_t kServerboundTeleportConfirm = 0x00;   // ky
inline constexpr std::int32_t kServerboundPluginMessage = 0x09;     // lh
inline constexpr std::int32_t kServerboundKeepAlive = 0x0B;         // lj
inline constexpr std::int32_t kServerboundPlayerGround = 0x0C;      // lk
inline constexpr std::int32_t kServerboundPlayerPosition = 0x0D;    // lk$a
inline constexpr std::int32_t kServerboundPlayerPositionLook = 0x0E;  // lk$b
inline constexpr std::int32_t kServerboundPlayerLook = 0x0F;        // lk$c

// Parsers take a complete uncompressed packet view. On failure output is unchanged.
// Encoders append a full uncompressed packet frame. A false result leaves out unchanged.
// Transport compression, encryption and session policy belong to the caller.
CodecError parse_login_start(const PacketView& packet, std::string& name);
bool append_login_success(WriteBuffer& out, std::span<const std::uint8_t, 16> uuid,
                          const std::string& name);
bool append_encryption_request(WriteBuffer& out, const std::string& server_id,
                               std::span<const std::uint8_t> public_key,
                               std::span<const std::uint8_t> verify_token);

struct JoinGame {
    std::int32_t entity_id;
    std::uint8_t game_mode;
    bool hardcore;
    std::int32_t dimension;
    std::uint8_t difficulty;
    std::uint8_t max_players;
    std::string level_type;
    bool reduced_debug_info;
};
bool append_join_game(WriteBuffer& out, const JoinGame& join);

struct PlayerPosition {
    double x;
    double y;
    double z;
    float yaw;
    float pitch;
    std::uint8_t relative_flags;  // bits 0–4: x, y, z, yaw, pitch
    std::int32_t teleport_id;
};
bool append_player_position(WriteBuffer& out, const PlayerPosition& position);
CodecError parse_teleport_confirm(const PacketView& packet, std::int32_t& teleport_id) noexcept;
void append_keepalive(WriteBuffer& out, std::int64_t id);
CodecError parse_keepalive(const PacketView& packet, std::int64_t& id) noexcept;

struct PlayerMove {
    bool has_position = false;
    bool has_rotation = false;
    bool on_ground = false;
    double x = 0;
    double y = 0;
    double z = 0;
    float yaw = 0;
    float pitch = 0;
};
// Coordinates and rotation preserve the wire bits. Apply movement policy after decoding.
CodecError parse_player_move(const PacketView& packet, PlayerMove& move) noexcept;

struct PluginMessage {
    std::string channel;
    std::span<const std::uint8_t> data;  // borrows the input packet storage
};
CodecError parse_plugin_message(const PacketView& packet, PluginMessage& message);
bool append_plugin_message(WriteBuffer& out, const std::string& channel,
                           std::span<const std::uint8_t> data);

// Canonical 1.12.2 registry IDs are (block ID << 4) | metadata. Invalid IDs
// are rejected by both block and chunk encoders. Projection is a caller concern.
bool is_canonical_state(std::uint16_t state) noexcept;
bool append_block_change(WriteBuffer& out, std::int32_t x, std::int32_t y, std::int32_t z,
                         std::uint16_t state);

inline constexpr std::size_t kSectionStates = 4096;
inline constexpr std::size_t kSectionLightBytes = 2048;
inline constexpr std::size_t kChunkBiomeBytes = 256;

struct SectionView {
    std::uint8_t y;
    std::span<const std::uint16_t, kSectionStates> states;  // (y * 16 + z) * 16 + x
    std::span<const std::uint8_t, kSectionLightBytes> block_light;
    std::span<const std::uint8_t> sky_light;  // 2048 packed nibbles with sky, empty otherwise
};

using BlockEntityNbt = std::span<const std::uint8_t>;

struct ChunkData {
    std::int32_t x;
    std::int32_t z;
    bool full_chunk;
    bool has_sky_light;
    std::span<const SectionView> sections;
    std::span<const std::uint8_t> biomes;  // z * 16 + x, 256 bytes for full, empty for partial
    // Each supplied entry is one prevalidated, uncompressed TAG_Compound with an empty root name.
    std::span<const BlockEntityNbt> block_entities = {};
};
// Section order on input is arbitrary. Encode each supplied section in ascending y.
// Supply the desired mask through sections. An omitted section has no payload.
bool append_chunk_data(WriteBuffer& out, const ChunkData& chunk);

}  // namespace mc::net::legacy340
