#include "modern778_preview.h"

#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <fstream>
#include <limits>
#include <span>
#include <string_view>
#include <utility>

#include "modern778_terrain.h"
#include "sha256_bytes.h"

namespace mc::net::modern778 {
namespace {
using namespace std::chrono_literals;

// IDs and payloads from the 26.4 stock GameProtocols registrations/codecs.
constexpr std::int32_t kBatchFinish = 0x0c;
constexpr std::int32_t kBatchStart = 0x0d;
constexpr std::int32_t kBatchReceived = 0x0b;
constexpr std::int32_t kDisconnect = 0x21;
constexpr std::int32_t kForgetChunk = 0x27;
constexpr std::int32_t kGameEvent = 0x28;
constexpr std::int32_t kKeepAlive = 0x2e;
constexpr std::int32_t kKeepAliveReply = 0x1c;
constexpr std::int32_t kMovePosition = 0x1e;
constexpr std::int32_t kMovePositionRotation = 0x1f;
constexpr std::int32_t kMoveStatusOnly = 0x21;
constexpr std::int32_t kPlayerLoaded = 0x2c;
constexpr std::int32_t kAbilities = 0x42;
constexpr std::int32_t kPlayerInfoUpdate = 0x48;
constexpr std::int32_t kCacheCenter = 0x61;
constexpr std::int32_t kCacheRadius = 0x62;
constexpr std::int32_t kDefaultSpawn = 0x64;
constexpr std::uint8_t kChunksLoadStart = 13;
constexpr std::string_view kOverworld = "minecraft:overworld";
constexpr std::array<std::string_view, 4> kDimensionTypes{
    kOverworld, "minecraft:overworld_caves", "minecraft:the_end", "minecraft:the_nether"};
constexpr std::array<std::string_view, 1> kLevels{kOverworld};
constexpr SavedChunkWireIds kFlatWireIds{0, 88, 10, 9, 42};
constexpr std::size_t kMaxFlatBatchBytes = 2U * 1024U * 1024U;
constexpr std::size_t kMaxNoiseBatchBytes = 4U * 1024U * 1024U;
constexpr std::size_t kMaxRoamTerrainBytes = 32U * 1024U * 1024U;
constexpr auto kKeepAliveInterval = 10s;
constexpr auto kKeepAliveTimeout = 20s;
constexpr auto kLoadTimeout = 30s;
constexpr auto kBatchTimeout = 15s;
constexpr auto kTeleportTimeout = 15s;

bool read_bundle(const std::filesystem::path& path, std::size_t expected_size,
                 std::string_view expected_hash, std::vector<std::uint8_t>& bytes,
                 std::string& why) {
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    if (!file || file.tellg() != static_cast<std::streamoff>(expected_size)) {
        why = "26.4 registry bundle is unreadable or has the wrong size: " + path.string();
        return false;
    }
    std::vector<std::uint8_t> staged(expected_size);
    file.seekg(0);
    if (!file.read(reinterpret_cast<char*>(staged.data()), static_cast<std::streamsize>(staged.size()))) {
        why = "cannot read 26.4 registry bundle: " + path.string();
        return false;
    }
    constexpr char digits[] = "0123456789abcdef";
    const auto digest = sha256_bytes(staged);
    for (std::size_t i = 0; i < digest.size(); ++i) {
        if (expected_hash[2 * i] != digits[digest[i] >> 4U] ||
            expected_hash[2 * i + 1] != digits[digest[i] & 15U]) {
            why = "26.4 registry bundle SHA-256 mismatch: " + path.string();
            return false;
        }
    }
    Reader reader(staged);
    PacketView packet;
    for (int i = 0; i < 34; ++i) {
        if (packet_next(reader, packet) != FrameStatus::ok || packet.id != kConfigClientboundRegistryData) {
            why = "invalid Registry Data frame in pinned 26.4 bundle: " + path.string();
            return false;
        }
    }
    if (packet_next(reader, packet) != FrameStatus::ok || packet.id != kConfigClientboundUpdateTags || !reader.empty()) {
        why = "invalid Update Tags frame in pinned 26.4 bundle: " + path.string();
        return false;
    }
    bytes = std::move(staged);
    return true;
}

std::int32_t chunk_coordinate(double value) noexcept {
    return static_cast<std::int32_t>(std::floor(value / 16.0));
}

void append_float(WriteBuffer& out, float value) {
    out.append_i32(std::bit_cast<std::int32_t>(value));
}

bool read_float(Reader& reader, float& value) noexcept {
    std::int32_t bits = 0;
    if (reader.read_i32(bits) != CodecError::none) return false;
    value = std::bit_cast<float>(bits);
    return std::isfinite(value);
}

bool read_double(Reader& reader, double& value) noexcept {
    std::int64_t bits = 0;
    if (reader.read_i64(bits) != CodecError::none) return false;
    value = std::bit_cast<double>(bits);
    return std::isfinite(value);
}

bool read_move_flags(Reader& reader) noexcept {
    std::uint8_t flags = 0;
    return reader.read_u8(flags) == CodecError::none && (flags & ~3U) == 0 && reader.empty();
}

bool flags_and_position(const PacketView& packet, Position& pos, float& yaw, float& pitch) noexcept {
    Reader reader(packet.payload, packet.length);
    return read_double(reader, pos.x) && read_double(reader, pos.y) && read_double(reader, pos.z) &&
           (packet.id == kMovePosition || (read_float(reader, yaw) && read_float(reader, pitch))) &&
           read_move_flags(reader);
}

bool in_window(std::int32_t cx, std::int32_t cz, std::int32_t x, std::int32_t z, int radius) noexcept {
    return std::abs(static_cast<std::int64_t>(x) - cx) <= radius &&
           std::abs(static_cast<std::int64_t>(z) - cz) <= radius;
}

bool inside_preview(const Preview& preview, const Position& pos) noexcept {
    const auto radius = preview.roam_radius == 0 ? kPreviewRadius : preview.roam_radius;
    return pos.x >= static_cast<double>(preview.chunk_x - radius) * 16.0 &&
           pos.x < static_cast<double>(preview.chunk_x + radius + 1) * 16.0 &&
           pos.z >= static_cast<double>(preview.chunk_z - radius) * 16.0 &&
           pos.z < static_cast<double>(preview.chunk_z + radius + 1) * 16.0 &&
           pos.y >= -64.0 && pos.y < 320.0;
}

void append_cache_center(WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
    WriteBuffer body;
    body.append_varint(cx);
    body.append_varint(cz);
    packet_append(out, kCacheCenter, body.raw());
}

void append_forget_chunk(WriteBuffer& body, WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
    // Stock ChunkPos.STREAM_CODEC is one BE long, high word Z, low word X.
    body.clear();
    body.append_i32(cz);
    body.append_i32(cx);
    packet_append(out, kForgetChunk, body.raw());
}

bool at_same_position(const Position& a, const Position& b) noexcept {
    constexpr double epsilon = 1e-6;
    return std::abs(a.x - b.x) <= epsilon && std::abs(a.y - b.y) <= epsilon &&
           std::abs(a.z - b.z) <= epsilon;
}

void append_default_spawn(WriteBuffer& out, const SavedWorld& world) {
    // RespawnData = GlobalPos (Identifier + BlockPos), yaw, pitch.
    const auto px = static_cast<std::uint64_t>(world.spawn_x) & 0x3ffffffULL;
    const auto py = static_cast<std::uint64_t>(world.spawn_y) & 0xfffULL;
    const auto pz = static_cast<std::uint64_t>(world.spawn_z) & 0x3ffffffULL;
    const std::uint64_t packed = (px << 38U) | (pz << 12U) | py;
    WriteBuffer body;
    body.append_string(std::string(kOverworld));
    body.append_i64(std::bit_cast<std::int64_t>(packed));
    append_float(body, world.yaw);
    append_float(body, world.pitch);
    packet_append(out, kDefaultSpawn, body.raw());
}

}  // namespace

std::size_t Preview::chunk_index(std::int32_t cx, std::int32_t cz) const noexcept {
    const auto radius = roam_radius + kPreviewRadius;
    if (roam_chunks.empty() || !in_window(chunk_x, chunk_z, cx, cz, radius)) return roam_chunks.size();
    const auto side = 2 * radius + 1;
    return static_cast<std::size_t>((cz - chunk_z + radius) * side + (cx - chunk_x + radius));
}

std::span<const std::uint8_t> Preview::chunk_frame(std::int32_t cx, std::int32_t cz) const noexcept {
    const auto index = chunk_index(cx, cz);
    if (index == roam_chunks.size()) return {};
    const auto& chunk = roam_chunks[index];
    if (chunk.length == 0) return {};
    if (chunk.exterior) return {chunk.exterior.get(), chunk.length};
    return std::span(spawn_batch).subspan(chunk.spawn_offset, chunk.length);
}

void append_preview_batch_finish(WriteBuffer& out, std::int32_t count) {
    WriteBuffer body;
    body.append_varint(count);
    packet_append(out, kBatchFinish, body.raw());
}

std::shared_ptr<const Preview> load_preview(const std::filesystem::path& world_directory,
                                            const std::filesystem::path& registry_directory,
                                            std::string& why, int roam_radius) {
    why.clear();
    if (roam_radius < 0 || roam_radius > kMaxRoamRadius) {
        why = "26.4 roam radius must be in 0..5 chunks";
        return {};
    }
    auto preview = std::make_shared<Preview>();
    preview->roam_radius = roam_radius;
    if (!read_saved_world(world_directory, preview->world, why)) return {};
    if (!read_bundle(registry_directory / "registry-778-full-nbt.bin", 274824,
                     "af9f0394d592c68631cc20e35b3e78d1e17f40722e19762b9c13d1f2693062f2", preview->full_nbt, why) ||
        !read_bundle(registry_directory / "registry-778-matching-core.bin", 74796,
                     "4614eaa46e5d89d4f1b0e8542f94f12ca65ac7cf4d362d0d383725c19652c7b6", preview->matching_core, why)) {
        return {};
    }
    const bool noise = preview->world.generator == SavedGenerator::noise;
    const auto terrain = noise ? load_terrain_registry(registry_directory / "terrain-778.tsv", why) : nullptr;
    if (noise && !terrain) return {};
    const auto batch_limit = noise ? kMaxNoiseBatchBytes : kMaxFlatBatchBytes;
    preview->chunk_x = chunk_coordinate(preview->world.spawn_x);
    preview->chunk_z = chunk_coordinate(preview->world.spawn_z);
    const auto extent = roam_radius + kPreviewRadius;
    if (roam_radius != 0) {
        const auto side = 2 * extent + 1;
        preview->roam_chunks.resize(static_cast<std::size_t>(side * side));
    }
    WriteBuffer batch;
    packet_append(batch, kBatchStart, nullptr, 0);
    // Center first, then increasing Chebyshev distance. All chunks come from
    // the read-only save. Missing, unsupported or damaged chunks fail startup.
    const auto append_chunk = [&](WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
        if (append_saved_chunk(out, preview->world, cx, cz, kFlatWireIds, why, terrain.get()) == SavedChunkStatus::ok) return true;
        why = "26.4 preview chunk (" + std::to_string(cx) + "," + std::to_string(cz) + "): " + why;
        return false;
    };
    for (int radius = 0; radius <= kPreviewRadius; ++radius) {
        for (int dz = -radius; dz <= radius; ++dz) {
            for (int dx = -radius; dx <= radius; ++dx) {
                if (std::abs(dx) != radius && std::abs(dz) != radius) continue;
                const auto cx = preview->chunk_x + dx;
                const auto cz = preview->chunk_z + dz;
                const auto offset = batch.size();
                if (!append_chunk(batch, cx, cz)) return {};
                if (batch.size() > batch_limit) {
                    why = "26.4 preview chunk batch exceeds its memory budget";
                    return {};
                }
                if (roam_radius != 0) {
                    auto& frame = preview->roam_chunks[preview->chunk_index(cx, cz)];
                    frame.spawn_offset = offset;
                    frame.length = batch.size() - offset;
                }
            }
        }
    }
    append_preview_batch_finish(batch, kPreviewChunkCount);
    preview->spawn_batch = std::move(batch.raw());
    preview->retained_terrain_bytes = preview->spawn_batch.capacity() +
                                      preview->roam_chunks.capacity() * sizeof(Preview::CachedChunk);
    if (roam_radius != 0) {
        WriteBuffer frame;
        for (int dz = -extent; dz <= extent; ++dz) {
            for (int dx = -extent; dx <= extent; ++dx) {
                if (std::abs(dx) <= kPreviewRadius && std::abs(dz) <= kPreviewRadius) continue;
                const auto cx = preview->chunk_x + dx;
                const auto cz = preview->chunk_z + dz;
                frame.clear();
                if (!append_chunk(frame, cx, cz)) return {};
                if (preview->retained_terrain_bytes > kMaxRoamTerrainBytes ||
                    frame.size() > kMaxRoamTerrainBytes - preview->retained_terrain_bytes) {
                    why = "26.4 roam terrain cache exceeds its 32 MiB budget";
                    return {};
                }
                auto bytes = std::make_unique_for_overwrite<std::uint8_t[]>(frame.size());
                std::copy_n(frame.data(), frame.size(), bytes.get());
                auto& chunk = preview->roam_chunks[preview->chunk_index(cx, cz)];
                chunk.exterior = std::move(bytes);
                chunk.length = frame.size();
                preview->retained_terrain_bytes += frame.size();
            }
        }
    }
    return preview;
}

Session::Session(std::shared_ptr<const Preview> preview, Uuid session_id, Clock::time_point now,
                 std::int32_t max_sessions)
    : preview_(std::move(preview)), config_({preview_->matching_core, preview_->full_nbt}, session_id, now),
      max_sessions_(max_sessions),
      position_{preview_->world.spawn_x + 0.5, static_cast<double>(preview_->world.spawn_y), preview_->world.spawn_z + 0.5},
      yaw_(preview_->world.yaw), pitch_(preview_->world.pitch),
      window_cx_(preview_->chunk_x), window_cz_(preview_->chunk_z) {}

bool Session::fail(WriteBuffer& out, std::string& why, const char* reason) {
    why = reason;
    WriteBuffer body;
    body.append_u8(8);  // Common Component codec: anonymous NBT TAG_String.
    body.append_u16(static_cast<std::uint16_t>(why.size()));
    body.append(why.data(), why.size());
    packet_append(out, kDisconnect, body.raw());
    phase_ = Phase::closed;
    return false;
}

bool Session::teleport(WriteBuffer& out, Clock::time_point now, std::string& why) {
    deferred_move_.reset();
    const PlayerPosition packet{next_teleport_id_, position_, {}, yaw_, pitch_, 0};
    if (!append_play_player_position(out, packet)) return fail(out, why, "Cannot encode 26.4 position");
    pending_teleport_id_ = next_teleport_id_;
    next_teleport_id_ = next_teleport_id_ == std::numeric_limits<std::int32_t>::max() ? 1 : next_teleport_id_ + 1;
    teleport_deadline_ = now + kTeleportTimeout;
    return true;
}

bool Session::shift_window(std::int32_t cx, std::int32_t cz, WriteBuffer& out,
                           Clock::time_point now, std::string& why) {
    WindowUpdate update;
    update.cx = cx;
    update.cz = cz;
    for (int dz = -kPreviewRadius; dz <= kPreviewRadius; ++dz) {
        for (int dx = -kPreviewRadius; dx <= kPreviewRadius; ++dx) {
            const auto x = cx + dx;
            const auto z = cz + dz;
            if (in_window(window_cx_, window_cz_, x, z, kPreviewRadius)) continue;
            const auto frame = preview_->chunk_frame(x, z);
            if (frame.empty() || update.added == update.chunks.size()) {
                return fail(out, why, "Missing 26.4 cached window frame");
            }
            update.chunks[update.added++] = frame;
        }
    }
    append_cache_center(out, cx, cz);
    WriteBuffer body;
    for (int dz = -kPreviewRadius; dz <= kPreviewRadius; ++dz) {
        for (int dx = -kPreviewRadius; dx <= kPreviewRadius; ++dx) {
            const auto x = window_cx_ + dx;
            const auto z = window_cz_ + dz;
            if (in_window(cx, cz, x, z, kPreviewRadius)) continue;
            append_forget_chunk(body, out, x, z);
            ++update.forgotten;
        }
    }
    packet_append(out, kBatchStart, nullptr, 0);
    update.batch = ++sent_chunk_batches_;
    window_update_ = update;
    window_cx_ = cx;
    window_cz_ = cz;
    batch_deadline_ = now + kBatchTimeout;
    return true;
}

bool Session::apply_move(Move move, WriteBuffer& out, Clock::time_point now, std::string& why) {
    if (!inside_preview(*preview_, move.position)) return teleport(out, now, why);
    if (preview_->roam_radius != 0) {
        // Bounds and finiteness have been checked before conversion to chunk coordinates.
        const auto cx = chunk_coordinate(move.position.x);
        const auto cz = chunk_coordinate(move.position.z);
        if (!in_window(window_cx_, window_cz_, cx, cz, 1)) return teleport(out, now, why);
        if (cx != window_cx_ || cz != window_cz_) {
            if (!progress_.player_loaded || progress_.chunk_batches_acknowledged != sent_chunk_batches_) {
                // The current center remains authoritative until the prior batch is acknowledged.
                deferred_move_ = move;
                return true;
            }
            if (!shift_window(cx, cz, out, now, why)) return false;
        }
    }
    deferred_move_.reset();
    yaw_ = move.yaw;
    pitch_ = move.pitch;
    if (!at_same_position(position_, move.position)) ++progress_.accepted_position_moves;
    position_ = move.position;
    return true;
}

bool Session::apply_deferred_move(WriteBuffer& out, Clock::time_point now, std::string& why) {
    if (!deferred_move_ || pending_teleport_id_ != 0 || !progress_.player_loaded ||
        progress_.chunk_batches_acknowledged != sent_chunk_batches_) return true;
    return apply_move(*deferred_move_, out, now, why);
}

bool Session::tick(WriteBuffer& out, Clock::time_point now, std::string& why) {
    why.clear();
    if (phase_ == Phase::closed) {
        why = "26.4 preview session is closed";
        return false;
    }
    if (phase_ == Phase::configuration) {
        if (config_.tick(out, now, why)) return true;
        phase_ = Phase::closed;
        return false;
    }
    if (pending_teleport_id_ != 0 && now >= teleport_deadline_) {
        return fail(out, why, "26.4 preview teleport acknowledgement timed out");
    }
    if (now >= load_deadline_ && (!progress_.player_loaded || progress_.chunk_batches_acknowledged == 0)) {
        return fail(out, why, "26.4 preview terrain acknowledgement timed out");
    }
    if (preview_->roam_radius != 0 && progress_.chunk_batches_acknowledged != sent_chunk_batches_ &&
        now >= batch_deadline_) {
        return fail(out, why, "26.4 preview chunk batch acknowledgement timed out");
    }
    if (now < next_keep_alive_) return true;
    if (awaiting_keep_alive_) return fail(out, why, "26.4 preview KeepAlive timed out");
    WriteBuffer body;
    body.append_i64(keep_alive_id_);
    packet_append(out, kKeepAlive, body.raw());
    awaiting_keep_alive_ = true;
    next_keep_alive_ = now + kKeepAliveTimeout;
    return true;
}

bool Session::start_play(WriteBuffer& out, Clock::time_point now, std::string& why) {
    PlayLogin login;
    login.player_id = 1;
    login.levels = kLevels;
    login.max_players = max_sessions_;
    login.chunk_radius = kPreviewRadius;
    login.simulation_distance = kPreviewRadius;
    login.show_death_screen = true;
    const bool flat = preview_->world.generator == SavedGenerator::flat;
    login.spawn = {kOverworld, kOverworld, GameMode::spectator, std::nullopt, flat, std::nullopt, 0, flat ? -63 : 63};
    if (!append_play_login(out, login, kDimensionTypes)) return fail(out, why, "Cannot encode 26.4 PLAY Login");
    WriteBuffer body;
    body.append_u8(0x07);  // Invulnerable, flying and may fly (stock spectator).
    append_float(body, 0.05F);
    append_float(body, 0.1F);
    packet_append(out, kAbilities, body.raw());

    // The stock LocalPlayer uses the PlayerInfo entry under its own profile UUID
    // for isSpectator(), independently of the game mode in PLAY Login.
    body.clear();
    constexpr std::uint8_t kAddPlayerAndGameMode = (1U << 0) | (1U << 2);
    const auto& player = config_.profile();  // Offline Login Success, no profile properties.
    body.append_u8(kAddPlayerAndGameMode);
    body.append_varint(1);
    body.append(player.id.data(), player.id.size());
    body.append_string(player.name);
    body.append_varint(0);
    body.append_varint(static_cast<std::int32_t>(login.spawn.game_mode));
    packet_append(out, kPlayerInfoUpdate, body.raw());

    if (!teleport(out, now, why)) return false;
    append_default_spawn(out, preview_->world);
    body.clear();
    body.append_u8(kChunksLoadStart);
    append_float(body, 0.0F);
    packet_append(out, kGameEvent, body.raw());
    append_cache_center(out, window_cx_, window_cz_);
    body.clear();
    body.append_varint(kPreviewRadius);
    packet_append(out, kCacheRadius, body.raw());
    sent_chunk_batches_ = 1;
    next_keep_alive_ = now + kKeepAliveInterval;
    load_deadline_ = now + kLoadTimeout;
    batch_deadline_ = now + kBatchTimeout;
    phase_ = Phase::play;
    return true;
}

bool Session::handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now, std::string& why) {
    why.clear();
    if (phase_ == Phase::closed) {
        why = "26.4 preview session is closed";
        return false;
    }
    if (phase_ == Phase::configuration) {
        if (!config_.handle(packet, out, now, why)) {
            phase_ = Phase::closed;
            return false;
        }
        return config_.phase() != OfflineConfigSession::Phase::ready || start_play(out, now, why);
    }
    Reader reader(packet.payload, packet.length);
    switch (packet.id) {
    case kKeepAliveReply: {
        std::int64_t id = 0;
        if (reader.read_i64(id) != CodecError::none || !reader.empty() ||
            !awaiting_keep_alive_ || id != keep_alive_id_ || now >= next_keep_alive_) {
            return fail(out, why, "Unexpected 26.4 KeepAlive reply");
        }
        awaiting_keep_alive_ = false;
        ++keep_alive_id_;
        ++progress_.keep_alive_replies;
        next_keep_alive_ = now + kKeepAliveInterval;
        return true;
    }
    case kPlayServerboundAcceptTeleportation: {
        TeleportAcknowledgement ack;
        if (pending_teleport_id_ == 0 || now >= teleport_deadline_ ||
            parse_play_teleport_ack(packet, ack) != CodecError::none || ack.teleport_id != pending_teleport_id_ ||
            !at_same_position(ack.position, position_) || !std::isfinite(ack.yaw) || !std::isfinite(ack.pitch)) {
            return fail(out, why, "Unexpected 26.4 teleport acknowledgement");
        }
        pending_teleport_id_ = 0;
        progress_.teleport_ack = true;
        return true;
    }
    case kBatchReceived: {
        float desired = 0.0F;
        if (progress_.chunk_batches_acknowledged == sent_chunk_batches_ ||
            (preview_->roam_radius != 0 && now >= batch_deadline_) ||
            !read_float(reader, desired) || !reader.empty()) {
            return fail(out, why, "Invalid 26.4 chunk batch acknowledgement");
        }
        ++progress_.chunk_batches_acknowledged;
        return apply_deferred_move(out, now, why);
    }
    case kPlayerLoaded:
        if (!reader.empty()) return fail(out, why, "Invalid 26.4 Player Loaded");
        progress_.player_loaded = true;
        return apply_deferred_move(out, now, why);
    case kMovePosition:
    case kMovePositionRotation: {
        Move move{{}, deferred_move_ ? deferred_move_->yaw : yaw_, deferred_move_ ? deferred_move_->pitch : pitch_};
        if (!flags_and_position(packet, move.position, move.yaw, move.pitch)) {
            return fail(out, why, "Invalid 26.4 position move");
        }
        return pending_teleport_id_ != 0 || apply_move(move, out, now, why);
    }
    case kPlayServerboundMovePlayerRotation: {
        MovePlayerRotation move;
        if (parse_play_move_player_rotation(packet, move) != CodecError::none ||
            !std::isfinite(move.yaw) || !std::isfinite(move.pitch) || (packet.payload[8] & ~3U) != 0) {
            return fail(out, why, "Invalid 26.4 player rotation");
        }
        if (pending_teleport_id_ == 0) {
            yaw_ = move.yaw;
            pitch_ = move.pitch;
            if (deferred_move_) {
                deferred_move_->yaw = yaw_;
                deferred_move_->pitch = pitch_;
            }
        }
        return true;
    }
    case kMoveStatusOnly:
        return read_move_flags(reader) || fail(out, why, "Invalid 26.4 movement status");
    default:
        // Other stock client activity has no world, command, chat, inventory,
        // entity or persistence effects in this spectator-only loopback preview.
        if (packet.length > 32767) return fail(out, why, "Oversized ignored 26.4 PLAY packet");
        return true;
    }
}

}  // namespace mc::net::modern778
