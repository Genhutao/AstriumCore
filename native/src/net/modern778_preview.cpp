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

#include "modern777_projection.h"
#include "modern778_build.h"
#include "modern778_presence.h"
#include "modern778_terrain.h"
#include "sha256_bytes.h"

namespace mc::net::modern778 {
namespace {
using namespace std::chrono_literals;

// IDs and payloads from the 26.4 stock GameProtocols registrations/codecs.
constexpr std::int32_t kBatchFinish = 0x0c;
constexpr std::int32_t kBatchStart = 0x0d;
constexpr std::int32_t kBatchReceived = 0x0b;
constexpr std::int32_t kChatCommand = 0x07;
constexpr std::int32_t kClientInformation = 0x0e;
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
constexpr std::int32_t kSystemChat = 0x7d;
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

bool read_pinned(const std::filesystem::path& path, std::size_t expected_size,
                 std::string_view expected_hash, std::vector<std::uint8_t>& bytes,
                 std::string& why, const char* description) {
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    if (!file || file.tellg() != static_cast<std::streamoff>(expected_size)) {
        why = std::string(description) + " is unreadable or has the wrong size: " + path.string();
        return false;
    }
    std::vector<std::uint8_t> staged(expected_size);
    file.seekg(0);
    if (!file.read(reinterpret_cast<char*>(staged.data()), static_cast<std::streamsize>(staged.size()))) {
        why = "cannot read " + std::string(description) + ": " + path.string();
        return false;
    }
    constexpr char digits[] = "0123456789abcdef";
    const auto digest = sha256_bytes(staged);
    for (std::size_t i = 0; i < digest.size(); ++i) {
        if (expected_hash[2 * i] != digits[digest[i] >> 4U] ||
            expected_hash[2 * i + 1] != digits[digest[i] & 15U]) {
            why = std::string(description) + " SHA-256 mismatch: " + path.string();
            return false;
        }
    }
    bytes = std::move(staged);
    return true;
}

bool read_bundle(const std::filesystem::path& path, std::size_t expected_size,
                 std::string_view expected_hash, std::vector<std::uint8_t>& bytes,
                 std::string& why, Release release = Release::v264) {
    const bool older = release == Release::v263;
    if (!read_pinned(path, expected_size, expected_hash, bytes, why,
                     older ? "26.3 registry bundle" : "26.4 registry bundle")) return false;
    Reader reader(bytes);
    PacketView packet;
    const int count = older ? 32 : 34;
    for (int i = 0; i < count; ++i) {
        if (packet_next(reader, packet) != FrameStatus::ok || packet.id != kConfigClientboundRegistryData) {
            why = "invalid Registry Data frame in pinned bundle: " + path.string();
            return false;
        }
    }
    if (packet_next(reader, packet) != FrameStatus::ok || packet.id != kConfigClientboundUpdateTags || !reader.empty()) {
        why = "invalid Update Tags frame in pinned bundle: " + path.string();
        return false;
    }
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

void append_cache_center(WriteBuffer& out, Release release, std::int32_t cx, std::int32_t cz) {
    WriteBuffer body;
    body.append_varint(cx);
    body.append_varint(cz);
    packet_append(out, clientbound_play(release, kCacheCenter), body.raw());
}

void append_system_message(WriteBuffer& out, Release release, const std::string& text) {
    WriteBuffer body;
    body.append_u8(8);  // Literal anonymous NBT TAG_String.
    body.append_u16(static_cast<std::uint16_t>(text.size()));
    body.append(text.data(), text.size());
    body.append_u8(0);  // System message, no overlay.
    packet_append(out, clientbound_play(release, kSystemChat), body.raw());
}

void append_forget_chunk(WriteBuffer& body, WriteBuffer& out, Release release, std::int32_t cx, std::int32_t cz) {
    // Stock ChunkPos.STREAM_CODEC is one BE long, high word Z, low word X.
    body.clear();
    body.append_i32(cz);
    body.append_i32(cx);
    packet_append(out, clientbound_play(release, kForgetChunk), body.raw());
}

bool at_same_position(const Position& a, const Position& b) noexcept {
    constexpr double epsilon = 1e-6;
    return std::abs(a.x - b.x) <= epsilon && std::abs(a.y - b.y) <= epsilon &&
           std::abs(a.z - b.z) <= epsilon;
}

void append_default_spawn(WriteBuffer& out, Release release, const SavedWorld& world) {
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
    packet_append(out, clientbound_play(release, kDefaultSpawn), body.raw());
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

void append_preview_batch_finish(WriteBuffer& out, std::int32_t count, Release release) {
    WriteBuffer body;
    body.append_varint(count);
    packet_append(out, clientbound_play(release, kBatchFinish), body.raw());
}

namespace {
template<class Encode>
bool prepare_terrain(Preview& view, std::size_t batch_limit, bool keep_frames,
                     std::string& why, Encode encode) {
    const auto roam_radius = view.roam_radius;
    view.chunk_x = chunk_coordinate(view.world.spawn_x);
    view.chunk_z = chunk_coordinate(view.world.spawn_z);
    const auto extent = roam_radius + kPreviewRadius;
    if (keep_frames) {
        const auto side = 2 * extent + 1;
        view.roam_chunks.resize(static_cast<std::size_t>(side * side));
    }
    WriteBuffer batch;
    packet_append(batch, clientbound_play(view.release, kBatchStart), nullptr, 0);
    // Center first, then increasing Chebyshev distance. The alternate uses the
    // immutable source frames, so a changed file cannot affect only one client.
    const auto append_chunk = [&](WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
        if (encode(out, cx, cz)) return true;
        const char* version = view.release == Release::v263 ? "26.3" : "26.4";
        why = std::string(version) + " preview chunk (" + std::to_string(cx) + "," + std::to_string(cz) + "): " + why;
        return false;
    };
    for (int radius = 0; radius <= kPreviewRadius; ++radius) {
        for (int dz = -radius; dz <= radius; ++dz) {
            for (int dx = -radius; dx <= radius; ++dx) {
                if (std::abs(dx) != radius && std::abs(dz) != radius) continue;
                const auto cx = view.chunk_x + dx;
                const auto cz = view.chunk_z + dz;
                const auto offset = batch.size();
                if (!append_chunk(batch, cx, cz)) return false;
                if (batch.size() > batch_limit) {
                    why = "Preview chunk batch exceeds its memory budget";
                    return false;
                }
                if (!view.roam_chunks.empty()) {
                    auto& frame = view.roam_chunks[view.chunk_index(cx, cz)];
                    frame.spawn_offset = offset;
                    frame.length = batch.size() - offset;
                }
            }
        }
    }
    append_preview_batch_finish(batch, kPreviewChunkCount, view.release);
    view.spawn_batch = std::move(batch.raw());
    view.retained_terrain_bytes = view.spawn_batch.capacity() +
                                      view.roam_chunks.capacity() * sizeof(Preview::CachedChunk);
    if (roam_radius != 0) {
        WriteBuffer frame;
        for (int dz = -extent; dz <= extent; ++dz) {
            for (int dx = -extent; dx <= extent; ++dx) {
                if (std::abs(dx) <= kPreviewRadius && std::abs(dz) <= kPreviewRadius) continue;
                const auto cx = view.chunk_x + dx;
                const auto cz = view.chunk_z + dz;
                frame.clear();
                if (!append_chunk(frame, cx, cz)) return false;
                if (view.retained_terrain_bytes > kMaxRoamTerrainBytes ||
                    frame.size() > kMaxRoamTerrainBytes - view.retained_terrain_bytes) {
                    why = "Roam terrain cache exceeds its 32 MiB budget";
                    return false;
                }
                auto bytes = std::make_unique_for_overwrite<std::uint8_t[]>(frame.size());
                std::copy_n(frame.data(), frame.size(), bytes.get());
                auto& chunk = view.roam_chunks[view.chunk_index(cx, cz)];
                chunk.exterior = std::move(bytes);
                chunk.length = frame.size();
                view.retained_terrain_bytes += frame.size();
            }
        }
    }
    return true;
}

std::shared_ptr<const Projection777> read_projection(const std::filesystem::path& registry,
                                                    Preview& alternate, std::string& why) {
    std::vector<std::uint8_t> table;
    if (!read_bundle(registry / "registry-777-full-nbt.bin", 216662,
                     "95e04a7ed6cc3002f1f057e3ef53a52bff366694aaf7693b6c0b85e8c93369b0", alternate.full_nbt,
                     why, alternate.release) ||
        !read_bundle(registry / "registry-777-matching-core.bin", 68781,
                     "27497a4c2dff22ca25ea5f866c7655d9c359e66d9c4c3e3172e5879dbc951dae", alternate.matching_core,
                     why, alternate.release) ||
        !read_pinned(registry / "projection-778-777.bin", Projection777::map_size,
                     "988dd903c540d50443c3d44e754bbf095e9f93ad3ab14edc4f5daeecb1818374", table, why,
                     "26.3 projection table")) return {};
    auto projection = std::make_shared<Projection777>();
    if (!projection->load(table)) {
        why = "invalid 26.3 terrain projection";
        return {};
    }
    return projection;
}
}  // namespace

std::shared_ptr<const Preview> load_preview(const std::filesystem::path& world_directory,
                                            const std::filesystem::path& registry_directory,
                                            std::string& why, int roam_radius) {
    return load_preview(world_directory, registry_directory, why, roam_radius, false);
}

std::shared_ptr<const Preview> load_preview(const std::filesystem::path& world_directory,
                                            const std::filesystem::path& registry_directory,
                                            std::string& why, int roam_radius, bool show_players) {
    return load_preview(world_directory, registry_directory, why, roam_radius, show_players, {});
}

std::shared_ptr<const Preview> load_preview(const std::filesystem::path& world_directory,
                                            const std::filesystem::path& registry_directory,
                                            std::string& why, int roam_radius, bool show_players,
                                            const std::filesystem::path& build_directory,
                                            const std::filesystem::path& registry_263) {
    why.clear();
    if (!build_directory.empty() && !show_players) {
        why = "26.4 preview build requires --modern-preview-presence";
        return {};
    }
    if (roam_radius < 0 || roam_radius > kMaxRoamRadius) {
        why = "26.4 roam radius must be in 0..5 chunks";
        return {};
    }
    auto preview = std::make_shared<Preview>();
    preview->roam_radius = roam_radius;
    if (show_players) preview->room = std::make_shared<PresenceRoom>();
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
    std::shared_ptr<const Projection777> projection;
    if (!registry_263.empty()) {
        if (!noise) {
            why = "26.3 terrain projection requires a 26.4 overworld with the noise generator";
            return {};
        }
        auto& alternate = preview->alternate;
        alternate = std::make_unique<Preview>();
        alternate->release = Release::v263;
        alternate->world = preview->world;
        alternate->biome_seed = biome_seed_777(preview->world.seed);
        alternate->roam_radius = roam_radius;
        alternate->room = preview->room;
        projection = read_projection(registry_263, *alternate, why);
        if (!projection) return {};
    }
    const auto encode_source = [&](WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
        return append_saved_chunk(out, preview->world, cx, cz, kFlatWireIds, why, terrain.get()) == SavedChunkStatus::ok;
    };
    const bool keep_frames = roam_radius != 0 || !build_directory.empty() || projection;
    if (!prepare_terrain(*preview, batch_limit, keep_frames, why, encode_source)) return {};
    if (projection) {
        const auto encode_view = [&](WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
            if (projection->append_chunk(out, preview->chunk_frame(cx, cz))) return true;
            why = "cannot represent a block, biome or section in 26.3";
            return false;
        };
        if (!prepare_terrain(*preview->alternate, batch_limit, true, why, encode_view)) return {};
    }
    if (!build_directory.empty()) {
        const auto extent = roam_radius + kPreviewRadius;
        std::vector<TerrainFrame> chunks;
        chunks.reserve(preview->roam_chunks.size());
        for (int dz = -extent; dz <= extent; ++dz) {
            for (int dx = -extent; dx <= extent; ++dx) {
                chunks.push_back(preview->chunk_frame(preview->chunk_x + dx, preview->chunk_z + dz));
            }
        }
        std::vector inputs{world_directory, registry_directory};
        if (projection) inputs.push_back(registry_263);
        preview->build = open_build_room(build_directory, inputs, preview->world.seed, chunks, why, projection);
        if (!preview->build) return {};
        if (preview->alternate) preview->alternate->build = preview->build;
    }
    return preview;
}

Session::Session(std::shared_ptr<const Preview> preview, Uuid session_id, Clock::time_point now,
                 std::int32_t max_sessions)
    : preview_(std::move(preview)), config_({preview_->matching_core, preview_->full_nbt, preview_->release}, session_id, now),
      max_sessions_(max_sessions),
      position_{preview_->world.spawn_x + 0.5, static_cast<double>(preview_->world.spawn_y), preview_->world.spawn_z + 0.5},
      yaw_(preview_->world.yaw), pitch_(preview_->world.pitch),
      window_cx_(preview_->chunk_x), window_cz_(preview_->chunk_z) {}

Session::~Session() = default;

bool Session::fail(WriteBuffer& out, std::string& why, const char* reason) {
    build_.reset();
    presence_.reset();
    why = release_message(preview_->release, reason);
    WriteBuffer body;
    body.append_u8(8);  // Common Component codec: anonymous NBT TAG_String.
    body.append_u16(static_cast<std::uint16_t>(why.size()));
    body.append(why.data(), why.size());
    packet_append(out, clientbound_play(preview_->release, kDisconnect), body.raw());
    phase_ = Phase::closed;
    return false;
}

bool Session::teleport(WriteBuffer& out, Clock::time_point now, std::string& why) {
    deferred_move_.reset();
    const PlayerPosition packet{next_teleport_id_, position_, {}, yaw_, pitch_, 0};
    if (!append_play_player_position(out, packet, preview_->release)) return fail(out, why, "Cannot encode 26.4 position");
    pending_teleport_id_ = next_teleport_id_;
    next_teleport_id_ = next_teleport_id_ == std::numeric_limits<std::int32_t>::max() ? 1 : next_teleport_id_ + 1;
    teleport_deadline_ = now + kTeleportTimeout;
    return true;
}

bool Session::navigate(const PacketView& packet, WriteBuffer& out, Clock::time_point now, std::string& why) {
    Reader reader(packet.payload, packet.length);
    std::string command;
    if (reader.read_string(command, 32767) != CodecError::none || !reader.empty()) {
        return fail(out, why, "Malformed 26.4 preview command");
    }
    const auto& world = preview_->world;
    const bool ready = progress_.player_loaded && pending_teleport_id_ == 0 &&
                       progress_.chunk_batches_acknowledged == sent_chunk_batches_;
    if (build_ && command == "preview chest") {
        if (!ready) append_system_message(out, preview_->release,
                                          "Preview is loading. Try again after terrain and position sync.");
        else if (!build_->open_chest(out, now)) append_system_message(out, preview_->release, "Chest unavailable.");
        return true;
    }
    const auto action = preview::navigate(
        command, preview_->bookmarks, profile().id,
        {position_.x, position_.y, position_.z, yaw_, pitch_},
        {world.spawn_x + 0.5, static_cast<double>(world.spawn_y), world.spawn_z + 0.5,
         world.yaw, world.pitch}, ready, now);
    if (!action.destination) {
        if (!action.reply.empty()) append_system_message(out, preview_->release, action.reply);
        return true;
    }

    const auto& to = *action.destination;
    const Position position{to.x, to.y, to.z};
    if (!inside_preview(*preview_, position)) return fail(out, why, "Invalid preview destination");
    const auto cx = chunk_coordinate(to.x);
    const auto cz = chunk_coordinate(to.z);
    WriteBuffer controls;
    if (preview_->roam_radius != 0 && (cx != window_cx_ || cz != window_cz_) &&
        !shift_window(cx, cz, controls, now, why)) {
        out.append(controls.data(), controls.size());
        return false;
    }
    position_ = position;
    if (build_) build_->move(position_);
    yaw_ = to.yaw;
    pitch_ = to.pitch;
    if (!teleport(out, now, why)) return false;
    append_system_message(out, preview_->release, action.reply);
    // Batch Start must remain the final control frame. The listener streams
    // the immutable terrain and Batch Finish directly after this buffer.
    if (controls.size()) out.append(controls.data(), controls.size());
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
    if (presence_) presence_->shift(out, cx, cz);
    append_cache_center(out, preview_->release, cx, cz);
    WriteBuffer body;
    for (int dz = -kPreviewRadius; dz <= kPreviewRadius; ++dz) {
        for (int dx = -kPreviewRadius; dx <= kPreviewRadius; ++dx) {
            const auto x = window_cx_ + dx;
            const auto z = window_cz_ + dz;
            if (in_window(cx, cz, x, z, kPreviewRadius)) continue;
            append_forget_chunk(body, out, preview_->release, x, z);
            ++update.forgotten;
        }
    }
    packet_append(out, clientbound_play(preview_->release, kBatchStart), nullptr, 0);
    update.batch = ++sent_chunk_batches_;
    window_update_ = update;
    window_cx_ = cx;
    window_cz_ = cz;
    if (build_) build_->shift(cx, cz);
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
    if (build_) build_->move(position_);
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
        why = release_message(preview_->release, "26.4 preview session is closed");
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
    if (presence_) {
        const bool ready = progress_.player_loaded && pending_teleport_id_ == 0 &&
                           progress_.chunk_batches_acknowledged == sent_chunk_batches_;
        presence_->sync(out, now, ready, {position_.x, position_.y, position_.z, yaw_, pitch_},
                        window_cx_, window_cz_, build_ ? build_->hands() : preview::Hands{});
        if (build_ && ready) build_->sync(out);
    }
    if (now < next_keep_alive_) return true;
    if (awaiting_keep_alive_) return fail(out, why, "26.4 preview KeepAlive timed out");
    WriteBuffer body;
    body.append_i64(keep_alive_id_);
    packet_append(out, clientbound_play(preview_->release, kKeepAlive), body.raw());
    awaiting_keep_alive_ = true;
    next_keep_alive_ = now + kKeepAliveTimeout;
    return true;
}

bool Session::start_play(WriteBuffer& out, Clock::time_point now, std::string& why) {
    const auto mode = preview_->build ? GameMode::creative : GameMode::spectator;
    if (preview_->room) {
        presence_ = std::make_unique<Presence>(*preview_->room, mode, preview_->release);
        const auto* info = config_.client_information();
        if (!presence_->join(config_.profile(), info && info->allows_listing)) {
            return fail(out, why, "This preview player is already connected");
        }
    }
    PlayLogin login;
    login.player_id = 1;
    login.levels = kLevels;
    login.max_players = max_sessions_;
    login.chunk_radius = kPreviewRadius;
    login.simulation_distance = kPreviewRadius;
    login.show_death_screen = true;
    const bool flat = preview_->world.generator == SavedGenerator::flat;
    login.spawn = {kOverworld, kOverworld, mode, std::nullopt, flat, std::nullopt, 0, flat ? -63 : 63};
    if (!append_play_login(out, login, kDimensionTypes, preview_->release, preview_->biome_seed)) {
        return fail(out, why, "Cannot encode 26.4 PLAY Login");
    }
    WriteBuffer body;
    body.append_u8(preview_->build ? 0x0f : 0x07);  // Add instabuild only for the creative room.
    append_float(body, 0.05F);
    append_float(body, 0.1F);
    packet_append(out, clientbound_play(preview_->release, kAbilities), body.raw());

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
    packet_append(out, clientbound_play(preview_->release, kPlayerInfoUpdate), body.raw());

    if (!teleport(out, now, why)) return false;
    append_default_spawn(out, preview_->release, preview_->world);
    body.clear();
    body.append_u8(kChunksLoadStart);
    append_float(body, 0.0F);
    packet_append(out, clientbound_play(preview_->release, kGameEvent), body.raw());
    append_cache_center(out, preview_->release, window_cx_, window_cz_);
    body.clear();
    body.append_varint(kPreviewRadius);
    packet_append(out, clientbound_play(preview_->release, kCacheRadius), body.raw());
    if (preview_->build) {
        build_ = std::make_unique<BuildSession>(*preview_->build, player.id, window_cx_, window_cz_, preview_->release);
        if (!build_->join(position_)) return fail(out, why, "Cannot reserve this 26.4 build player");
        build_->spawn(out);
    }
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
        why = release_message(preview_->release, "26.4 preview session is closed");
        return false;
    }
    if (phase_ == Phase::configuration) {
        if (!config_.handle(packet, out, now, why)) {
            phase_ = Phase::closed;
            return false;
        }
        return config_.phase() != OfflineConfigSession::Phase::ready || start_play(out, now, why);
    }
    if (presence_ && packet.id == kClientInformation) {
        ClientInformation info;
        const PacketView settings{kConfigServerboundClientInformation, packet.payload, packet.length};
        if (parse_config_client_information(settings, info) != CodecError::none) {
            return fail(out, why, "Invalid 26.4 preview client information");
        }
        presence_->set_listed(info.allows_listing);
        return true;
    }
    Reader reader(packet.payload, packet.length);
    switch (packet.id) {
    case kChatCommand:
        return navigate(packet, out, now, why);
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
        if (build_) {
            const bool ready = progress_.player_loaded && pending_teleport_id_ == 0 &&
                               progress_.chunk_batches_acknowledged == sent_chunk_batches_;
            std::optional<preview::Hand> swing;
            switch (build_->handle(packet, out, now, position_, ready, &swing)) {
            case BuildSession::Result::handled:
                if (swing && presence_) presence_->swing(*swing, now);
                return true;
            case BuildSession::Result::malformed: return fail(out, why, "Invalid 26.4 build interaction");
            case BuildSession::Result::save_failed: return fail(out, why, "Cannot save 26.4 build interaction");
            case BuildSession::Result::unrelated: break;
            }
        }
        // Other stock client activity has no side effects in this loopback preview.
        if (packet.length > 32767) return fail(out, why, "Oversized ignored 26.4 PLAY packet");
        return true;
    }
}

}  // namespace mc::net::modern778
