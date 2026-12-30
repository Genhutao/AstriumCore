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

// The saved-world preview shares layouts across compatible patch releases.
// Each listener still negotiates exactly one protocol number.
enum class Generation : std::uint8_t {
    v112, v113, v114, v115, v116, v1162, v117, v118, v1182, v119, v1191, v1193, v1194, v120,
    v1202, v1203, v1205, v121, v1212, v1214, v1215, v1216, v1219, v12111, v261, v262, v263, v264
};

struct PlayFormat {
    std::int32_t chat, disconnect, unload_chunk, keep_alive, chunk_data;
    std::int32_t join_game, abilities, position, spawn_position, time;
    std::int32_t keep_alive_reply, first_move;
    Generation generation;
    std::int32_t light_update = 0, cache_center = 0, cache_radius = 0, difficulty = 0;
    std::int32_t serverbound_chat = 0x02;
    std::int32_t enabled_features = 0, batch_reply = 0, game_event = 0;
    std::int32_t player_loaded = 0;
    std::int32_t batch_start = 0x0D;

    constexpr bool flattened() const noexcept { return generation >= Generation::v113; }
    constexpr bool biome_volume() const noexcept { return generation >= Generation::v115; }
    constexpr bool dimension_codec() const noexcept { return generation >= Generation::v116; }
    constexpr bool biome_registry() const noexcept { return generation >= Generation::v1162; }
    constexpr bool variable_height() const noexcept { return generation >= Generation::v117; }
    constexpr bool combined_light() const noexcept { return generation >= Generation::v118; }
    constexpr bool command_packet() const noexcept { return generation >= Generation::v119; }
    constexpr bool damage_registry() const noexcept { return generation >= Generation::v1194; }
    constexpr bool configuration() const noexcept { return generation >= Generation::v1202; }
    constexpr bool binary_component() const noexcept { return generation >= Generation::v1203; }
    constexpr bool split_registries() const noexcept { return generation >= Generation::v1205; }
    constexpr bool motion_flags() const noexcept { return generation >= Generation::v1212; }
    constexpr bool implicit_words() const noexcept { return generation >= Generation::v1215; }
    constexpr bool world_clocks() const noexcept { return generation >= Generation::v261; }
    constexpr bool fluid_count() const noexcept { return generation >= Generation::v261; }
    constexpr bool server_session() const noexcept { return generation >= Generation::v262; }
    constexpr bool byte_light_masks() const noexcept { return generation >= Generation::v263; }
    constexpr bool applied_pose_ack() const noexcept { return generation >= Generation::v263; }
    // Serverbound PLAY Client Information. Configuration uses ID 0 instead.
    constexpr std::int32_t client_information() const noexcept {
        if (world_clocks()) return 0x0E;
        if (generation >= Generation::v1216) return 0x0D;
        if (motion_flags()) return 0x0C;
        if (split_registries()) return 0x0A;
        if (configuration()) return 0x09;
        if (damage_registry() || generation == Generation::v1191) return 0x08;
        if (command_packet()) return 0x07;
        return generation >= Generation::v114 ? 0x05 : 0x04;
    }
    constexpr std::int32_t plains_id() const noexcept { return split_registries() ? 0 : 1; }
    constexpr bool trust_edges() const noexcept { return dimension_codec() && generation < Generation::v120; }
    constexpr bool dismount_flag() const noexcept { return variable_height() && !damage_registry(); }
};
// Exact state transitions for the standard 1.12.2 flat preset. Any other
// block needs a separately verified mapping, never an implicit air fallback.
constexpr std::int32_t flat_state(std::uint16_t state, const PlayFormat& format) noexcept {
    switch (state) {
    case 0: return 0;          // air
    case 2 << 4: return 9;     // grass_block[snowy=false]
    case 3 << 4: return 10;    // dirt
    case 7 << 4:               // bedrock, after new block states in 1.19.x
        if (format.generation >= Generation::v263) return 88;
        if (format.generation >= Generation::v1212) return 85;
        if (format.generation >= Generation::v1194) return 79;
        if (format.generation >= Generation::v1193) return 76;
        if (format.generation >= Generation::v119) return 74;
        return 33;
    default: return -1;
    }
}

inline constexpr PlayFormat kLegacyPlay{
    0x0F, 0x1A, 0x1D, kClientboundKeepAlive, kClientboundChunkData,
    kClientboundJoinGame, 0x2C, kClientboundPlayerPosition, 0x46, 0x47,
    kServerboundKeepAlive, kServerboundPlayerGround, Generation::v112};
inline constexpr PlayFormat kFlattenedPlay{
    0x0E, 0x1B, 0x1F, 0x21, 0x22,
    0x25, 0x2E, 0x32, 0x49, 0x4A,
    0x0E, 0x0F, Generation::v113};
inline constexpr PlayFormat kPlay114{
    0x0E, 0x1A, 0x1D, 0x20, 0x21,
    0x25, 0x31, 0x35, 0x4D, 0x4E,
    0x0F, 0x11, Generation::v114, 0x24, 0x40, 0x41, 0x0D, 0x03};
inline constexpr PlayFormat kPlay115{
    0x0F, 0x1B, 0x1E, 0x21, 0x22,
    0x26, 0x32, 0x36, 0x4E, 0x4F,
    0x0F, 0x11, Generation::v115, 0x25, 0x41, 0x42, 0x0E, 0x03};
inline constexpr PlayFormat kPlay116{
    0x0E, 0x1A, 0x1D, 0x20, 0x21,
    0x25, 0x31, 0x35, 0x42, 0x4E,
    0x10, 0x12, Generation::v116, 0x24, 0x40, 0x41, 0x0D, 0x03};
inline constexpr PlayFormat kPlay1162{
    0x0E, 0x19, 0x1C, 0x1F, 0x20,
    0x24, 0x30, 0x34, 0x42, 0x4E,
    0x10, 0x12, Generation::v1162, 0x23, 0x40, 0x41, 0x0D, 0x03};
inline constexpr PlayFormat kPlay117{
    0x0F, 0x1A, 0x1D, 0x21, 0x22,
    0x26, 0x32, 0x38, 0x4B, 0x58,
    0x0F, 0x11, Generation::v117, 0x25, 0x49, 0x4A, 0x0E, 0x03};
inline constexpr PlayFormat kPlay118{
    0x0F, 0x1A, 0x1D, 0x21, 0x22,
    0x26, 0x32, 0x38, 0x4B, 0x59,
    0x0F, 0x11, Generation::v118, 0x25, 0x49, 0x4A, 0x0E, 0x03};
inline constexpr PlayFormat kPlay1182 = [] {
    auto format = kPlay118;
    format.generation = Generation::v1182;
    return format;
}();
// The first and last 1.19 revisions differ in both packet numbering and
// layout. Their chat fields now describe System Chat and Chat Command only.
inline constexpr PlayFormat kPlay119{
    0x5F, 0x17, 0x1A, 0x1E, 0x1F,
    0x23, 0x2F, 0x36, 0x4A, 0x59,
    0x11, 0x13, Generation::v119, 0x22, 0x48, 0x49, 0x0B, 0x03};
inline constexpr PlayFormat kPlay1191{
    0x62, 0x19, 0x1C, 0x20, 0x21,
    0x25, 0x31, 0x39, 0x4D, 0x5C,
    0x12, 0x14, Generation::v1191, 0x24, 0x4B, 0x4C, 0x0B, 0x04};
inline constexpr PlayFormat kPlay1193{
    0x60, 0x17, 0x1B, 0x1F, 0x20,
    0x24, 0x30, 0x38, 0x4C, 0x5A,
    0x11, 0x13, Generation::v1193, 0x23, 0x4A, 0x4B, 0x0B, 0x04};
inline constexpr PlayFormat kPlay1194{
    0x64, 0x1A, 0x1E, 0x23, 0x24,
    0x28, 0x34, 0x3C, 0x50, 0x5E,
    0x12, 0x14, Generation::v1194, 0x27, 0x4E, 0x4F, 0x0C, 0x04};
inline constexpr PlayFormat kPlay120 = [] {
    auto format = kPlay1194;
    format.generation = Generation::v120;
    return format;
}();
inline constexpr PlayFormat kPlay1202{
    0x67, 0x1B, 0x1F, 0x24, 0x25,
    0x29, 0x36, 0x3E, 0x52, 0x60,
    0x14, 0x16, Generation::v1202, 0x28, 0x50, 0x51, 0x0B, 0x04,
    0x07, 0x07, 0};
inline constexpr PlayFormat kPlay1203{
    0x69, 0x1B, 0x1F, 0x24, 0x25,
    0x29, 0x36, 0x3E, 0x54, 0x62,
    0x15, 0x17, Generation::v1203, 0x28, 0x52, 0x53, 0x0B, 0x04,
    0x08, 0x07, 0x20};
inline constexpr PlayFormat kPlay1205{
    0x6C, 0x1D, 0x21, 0x26, 0x27,
    0x2B, 0x38, 0x40, 0x56, 0x64,
    0x18, 0x1A, Generation::v1205, 0x2A, 0x54, 0x55, 0x0B, 0x04,
    0x0C, 0x08, 0x22};
inline constexpr PlayFormat kPlay121 = [] {
    auto format = kPlay1205;
    format.generation = Generation::v121;
    return format;
}();
inline constexpr PlayFormat kPlay1212{
    0x73, 0x1D, 0x22, 0x27, 0x28,
    0x2C, 0x3A, 0x42, 0x5B, 0x6B,
    0x1A, 0x1C, Generation::v1212, 0x2B, 0x58, 0x59, 0x0B, 0x05,
    0x0C, 0x09, 0x23};
inline constexpr PlayFormat kPlay1214 = [] {
    auto format = kPlay1212;
    format.generation = Generation::v1214;
    format.player_loaded = 0x2A;
    return format;
}();
inline constexpr PlayFormat kPlay1215{
    0x72, 0x1C, 0x21, 0x26, 0x27,
    0x2B, 0x39, 0x41, 0x5A, 0x6A,
    0x1A, 0x1C, Generation::v1215, 0x2A, 0x57, 0x58, 0x0A, 0x05,
    0x0C, 0x09, 0x22, 0x2A, 0x0C};
inline constexpr PlayFormat kPlay1216{
    0x72, 0x1C, 0x21, 0x26, 0x27,
    0x2B, 0x39, 0x41, 0x5A, 0x6A,
    0x1B, 0x1D, Generation::v1216, 0x2A, 0x57, 0x58, 0x0A, 0x06,
    0x0C, 0x0A, 0x22, 0x2B, 0x0C};
inline constexpr PlayFormat kPlay1219{
    0x77, 0x20, 0x25, 0x2B, 0x2C,
    0x30, 0x3E, 0x46, 0x5F, 0x6F,
    0x1B, 0x1D, Generation::v1219, 0x2F, 0x5C, 0x5D, 0x0A, 0x06,
    0x0C, 0x0A, 0x26, 0x2B, 0x0C};
inline constexpr PlayFormat kPlay12111 = [] {
    auto format = kPlay1219;
    format.generation = Generation::v12111;
    return format;
}();
inline constexpr PlayFormat kPlay261{
    0x79, 0x20, 0x25, 0x2C, 0x2D,
    0x31, 0x40, 0x48, 0x61, 0x71,
    0x1C, 0x1E, Generation::v261, 0x30, 0x5E, 0x5F, 0x0A, 0x07,
    0x0C, 0x0B, 0x26, 0x2C, 0x0C};
inline constexpr PlayFormat kPlay262 = [] {
    auto format = kPlay261;
    format.generation = Generation::v262;
    return format;
}();
inline constexpr PlayFormat kPlay263{
    0x7C, 0x20, 0x26, 0x2D, 0x2E,
    0x32, 0x41, 0x49, 0x63, 0x73,
    0x1C, 0x1E, Generation::v263, 0x31, 0x60, 0x61, 0x0A, 0x07,
    0x0D, 0x0B, 0x27, 0x2C, 0x0C};
// 26.4 on the same 256-high projection as the older builders. This does
// not consume the native 26.4 listener's saved world or registry bundles.
inline constexpr PlayFormat kPlay264{
    0x7D, 0x21, 0x27, 0x2E, 0x2F,
    0x33, 0x42, 0x4A, 0x64, 0x74,
    0x1C, 0x1E, Generation::v264, 0x32, 0x61, 0x62, 0x0B, 0x07,
    0x0D, 0x0B, 0x28, 0x2C, 0x0D};

struct ProtocolProfile {
    const char* version;
    const PlayFormat* format;
};

// The listener admits only explicitly listed revisions. The version string
// for a shared protocol names its latest compatible patch.
constexpr ProtocolProfile protocol_profile(std::int32_t protocol) noexcept {
    switch (protocol) {
    case 340: return {"1.12.2", &kLegacyPlay};
    case 393: return {"1.13", &kFlattenedPlay};
    case 401: return {"1.13.1", &kFlattenedPlay};
    case 404: return {"1.13.2", &kFlattenedPlay};
    case 477: return {"1.14", &kPlay114};
    case 480: return {"1.14.1", &kPlay114};
    case 485: return {"1.14.2", &kPlay114};
    case 490: return {"1.14.3", &kPlay114};
    case 498: return {"1.14.4", &kPlay114};
    case 573: return {"1.15", &kPlay115};
    case 575: return {"1.15.1", &kPlay115};
    case 578: return {"1.15.2", &kPlay115};
    case 735: return {"1.16", &kPlay116};
    case 736: return {"1.16.1", &kPlay116};
    case 751: return {"1.16.2", &kPlay1162};
    case 753: return {"1.16.3", &kPlay1162};
    case 754: return {"1.16.5", &kPlay1162};
    case 755: return {"1.17", &kPlay117};
    case 756: return {"1.17.1", &kPlay117};
    case 757: return {"1.18.1", &kPlay118};
    case 758: return {"1.18.2", &kPlay1182};
    case 759: return {"1.19", &kPlay119};
    case 760: return {"1.19.2", &kPlay1191};
    case 761: return {"1.19.3", &kPlay1193};
    case 762: return {"1.19.4", &kPlay1194};
    case 763: return {"1.20.1", &kPlay120};
    case 764: return {"1.20.2", &kPlay1202};
    case 765: return {"1.20.4", &kPlay1203};
    case 766: return {"1.20.6", &kPlay1205};
    case 767: return {"1.21.1", &kPlay121};
    case 768: return {"1.21.3", &kPlay1212};
    case 769: return {"1.21.4", &kPlay1214};
    case 770: return {"1.21.5", &kPlay1215};
    case 771: return {"1.21.6", &kPlay1216};
    case 772: return {"1.21.8", &kPlay1216};
    case 773: return {"1.21.10", &kPlay1219};
    case 774: return {"1.21.11", &kPlay12111};
    case 775: return {"26.1.2", &kPlay261};
    case 776: return {"26.2", &kPlay262};
    case 777: return {"26.3", &kPlay263};
    case 778: return {"26.4", &kPlay264};
    default: return {};
    }
}

// Parsers take a complete uncompressed packet view. On failure output is unchanged.
// Encoders append a full uncompressed packet frame. A false result leaves out unchanged.
// Transport compression, encryption and session policy belong to the caller.
CodecError parse_login_start(const PacketView& packet, std::string& name,
                             const PlayFormat& format = kLegacyPlay);
CodecError parse_client_information(const PacketView& packet, std::int32_t& distance,
                                    const PlayFormat& format, bool configuration = false,
                                    bool* allows_listing = nullptr, bool* allows_chat = nullptr);
// Only unsigned commands without signable arguments are used in the preview.
// Earlier chat packets that are not slash commands return an empty string.
CodecError parse_preview_command(const PacketView& packet, std::string& command,
                                 const PlayFormat& format);
bool append_login_success(WriteBuffer& out, std::span<const std::uint8_t, 16> uuid,
                          const std::string& name, const PlayFormat& format = kLegacyPlay,
                          std::span<const std::uint8_t> server_session = {}, bool compressed = false);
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
    std::int32_t view_distance = 4;
    std::int32_t simulation_distance = 0;  // zero inherits view_distance
};
bool append_join_game(WriteBuffer& out, const JoinGame& join, const PlayFormat& format = kLegacyPlay);
bool append_preview_configuration(WriteBuffer& out, const PlayFormat& format);
bool append_preview_registries(WriteBuffer& out, const PlayFormat& format);

struct PlayerPosition {
    double x;
    double y;
    double z;
    float yaw;
    float pitch;
    std::uint8_t relative_flags;  // bits 0–4: x, y, z, yaw, pitch
    std::int32_t teleport_id;
};
bool append_player_position(WriteBuffer& out, const PlayerPosition& position,
                            const PlayFormat& format = kLegacyPlay);
CodecError parse_teleport_confirm(const PacketView& packet, std::int32_t& teleport_id) noexcept;
CodecError parse_applied_teleport(const PacketView& packet, PlayerPosition& applied) noexcept;
void append_keepalive(WriteBuffer& out, std::int64_t id, const PlayFormat& format = kLegacyPlay);
CodecError parse_keepalive(const PacketView& packet, std::int64_t& id) noexcept;

struct PlayerMove {
    bool has_position = false;
    bool has_rotation = false;
    bool on_ground = false;
    bool horizontal_collision = false;
    double x = 0;
    double y = 0;
    double z = 0;
    float yaw = 0;
    float pitch = 0;
};
// Coordinates and rotation preserve the wire bits. Apply movement policy after decoding.
CodecError parse_player_move(const PacketView& packet, PlayerMove& move,
                             const PlayFormat& format = kLegacyPlay) noexcept;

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
// The caller supplies saved 1.12.2 section and biome values in arbitrary order.
// Later versions accept only the verified flat-world projection. 1.14 through
// 1.17 send a separate light packet. 1.18+ sends all sixteen Overworld sections
// (including implicit upper air), per-section biomes and light in one packet.
bool append_chunk_data(WriteBuffer& out, const ChunkData& chunk, const PlayFormat& format = kLegacyPlay);

}  // namespace mc::net::legacy340
