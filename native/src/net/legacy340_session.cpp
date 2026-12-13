#include "legacy340_session.h"

#include <algorithm>
#include <array>
#include <bit>
#include <cmath>
#include <deque>
#include <fstream>
#include <limits>
#include <map>
#include <tuple>
#include <utility>
#include <vector>

#include "../bridge/legacy_anvil.h"
#include "../bridge/nbt.h"
#include "legacy340.h"
#include "login.h"
#include "status.h"

namespace mc::net::legacy340 {
namespace {

using namespace std::chrono_literals;
using legacy_anvil::Chunk;
using ChunkPos = std::pair<std::int32_t, std::int32_t>;

// PLAY IDs from the clientbound registration order in Mojang 1.12.2's gx$2.
constexpr std::int32_t kChat = 0x0F;          // in
constexpr std::int32_t kDisconnect = 0x1A;    // iy
constexpr std::int32_t kUnloadChunk = 0x1D;   // jb
constexpr std::int32_t kPlayerAbilities = 0x2C; // jn
constexpr std::int32_t kSpawnPosition = 0x46; // kn
constexpr std::int32_t kTimeUpdate = 0x47;    // ko
constexpr double kWorldLimit = 30'000'000.0;
constexpr double kMaxStepSquared = 32.0 * 32.0;
constexpr int kBuildHeight = 256;
constexpr int kChunksPerTick = 8;
constexpr std::size_t kMaxLevelDatBytes = 8U * 1024U * 1024U;
constexpr auto kKeepaliveInterval = 15s;
constexpr auto kReplyTimeout = 30s;

struct SavedLevel {
    std::optional<Spawn> spawn;
    std::uint8_t difficulty = 0;
    std::string level_type = "default";
    std::int64_t time = 0;
    std::int64_t day_time = 0;
};

bool within_world(const Spawn& position) {
    return std::isfinite(position.x) && std::isfinite(position.y) &&
           std::isfinite(position.z) && std::isfinite(position.yaw) &&
           std::isfinite(position.pitch) && std::abs(position.x) <= kWorldLimit &&
           std::abs(position.y) <= kWorldLimit && std::abs(position.z) <= kWorldLimit;
}

std::int32_t block_coord(double position) {
    return static_cast<std::int32_t>(std::floor(position));
}

ChunkPos chunk_at(double x, double z) {
    return {block_coord(x / 16.0), block_coord(z / 16.0)};
}

int ring_distance(ChunkPos a, ChunkPos b) {
    return std::max(std::abs(a.first - b.first), std::abs(a.second - b.second));
}

std::vector<ChunkPos> chunks_around(ChunkPos center, int radius) {
    std::vector<ChunkPos> coords;
    for (int dz = -radius; dz <= radius; ++dz) {
        for (int dx = -radius; dx <= radius; ++dx) {
            coords.emplace_back(center.first + dx, center.second + dz);
        }
    }
    const auto distance = [center](ChunkPos pos) {
        const int dx = pos.first - center.first;
        const int dz = pos.second - center.second;
        return dx * dx + dz * dz;
    };
    std::sort(coords.begin(), coords.end(), [&](ChunkPos a, ChunkPos b) {
        return std::tuple{distance(a), a} < std::tuple{distance(b), b};
    });
    return coords;
}

bool read_level(const std::filesystem::path& path, SavedLevel& level, std::string& why) {
    std::ifstream file(path, std::ios::binary | std::ios::ate);
    const auto size = file.tellg();
    if (size <= 0 || size > static_cast<std::streamoff>(kMaxLevelDatBytes)) {
        why = "Cannot read a valid 1.12.2 level.dat";
        return false;
    }
    file.seekg(0);
    std::vector<std::uint8_t> gzip(static_cast<std::size_t>(size));
    if (!file.read(reinterpret_cast<char*>(gzip.data()), static_cast<std::streamsize>(size))) {
        why = "Cannot read 1.12.2 level.dat";
        return false;
    }
    if (gzip.size() < 4) {
        why = "Invalid gzip level.dat";
        return false;
    }
    // Check the advertized uncompressed size before inflating the metadata.
    std::uint32_t expanded = 0;
    for (unsigned i = 0; i < 4; ++i) {
        expanded |= static_cast<std::uint32_t>(gzip[gzip.size() - 4 + i]) << (8 * i);
    }
    if (expanded == 0 || expanded > kMaxLevelDatBytes) {
        why = "Invalid uncompressed level.dat size";
        return false;
    }
    std::vector<std::uint8_t> nbt;
    if (!mc_nbt::gzip_decompress(gzip.data(), gzip.size(), nbt, why)) {
        why = "Cannot decompress 1.12.2 level.dat: " + why;
        return false;
    }
    const std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)> root(
        mc_nbt_parse(nbt.data(), nbt.size()), mc_nbt_free);
    auto* data = mc_nbt_find(root.get(), "Data");
    const auto* version = mc_nbt_find(data, "DataVersion");
    if (mc_nbt_type(version) != MC_NBT_INT ||
        mc_nbt_get_int(version, 0) != legacy_anvil::kDataVersion) {
        why = "level.dat must have 1.12.2 DataVersion 1343";
        return false;
    }
    const auto* x = mc_nbt_find(data, "SpawnX");
    const auto* y = mc_nbt_find(data, "SpawnY");
    const auto* z = mc_nbt_find(data, "SpawnZ");
    if (mc_nbt_type(x) == MC_NBT_INT && mc_nbt_type(y) == MC_NBT_INT &&
        mc_nbt_type(z) == MC_NBT_INT) {
        level.spawn = Spawn{static_cast<double>(mc_nbt_get_int(x, 0)) + 0.5,
                            static_cast<double>(mc_nbt_get_int(y, 0)),
                            static_cast<double>(mc_nbt_get_int(z, 0)) + 0.5};
    }
    const auto difficulty = mc_nbt_get_int(mc_nbt_find(data, "Difficulty"), 0);
    if (difficulty >= 0 && difficulty <= 3) {
        level.difficulty = static_cast<std::uint8_t>(difficulty);
    }
    if (const auto* generator = mc_nbt_get_string(mc_nbt_find(data, "generatorName"))) {
        const std::string_view type(generator);
        if (type == "flat" || type == "largeBiomes" || type == "amplified" ||
            type == "customized" || type == "debug_all_block_states") {
            level.level_type = type;
        }
    }
    level.time = mc_nbt_get_int(mc_nbt_find(data, "Time"), 0);
    level.day_time = mc_nbt_get_int(mc_nbt_find(data, "DayTime"), level.time);
    return true;
}

bool append_saved_chunk(WriteBuffer& out, const Chunk& chunk) {
    std::vector<SectionView> sections;
    sections.reserve(chunk.sections.size());
    for (std::size_t y = 0; y < chunk.sections.size(); ++y) {
        if (const auto* section = chunk.sections[y].get()) {
            sections.push_back({static_cast<std::uint8_t>(y), section->states,
                                section->block_light, section->sky_light});
        }
    }
    std::vector<BlockEntityNbt> block_entities;
    block_entities.reserve(chunk.tile_entities.size());
    for (const auto& entity : chunk.tile_entities) {
        block_entities.emplace_back(entity.nbt);
    }
    return append_chunk_data(out, {chunk.x, chunk.z, true, true, sections, chunk.biomes,
                                   block_entities});
}

std::uint16_t state_at(const Chunk& chunk, int x, int y, int z) {
    const auto& section = chunk.sections[static_cast<std::size_t>(y / 16)];
    if (!section) {
        return 0;
    }
    const auto local_x = static_cast<std::size_t>(x - chunk.x * 16);
    const auto local_z = static_cast<std::size_t>(z - chunk.z * 16);
    return section->states[(static_cast<std::size_t>(y % 16) * 16 + local_z) * 16 + local_x];
}

bool is_open(const std::map<ChunkPos, std::unique_ptr<Chunk>>& chunks, const Spawn& spawn) {
    constexpr double player_half_width = 0.3;
    constexpr double player_height = 1.8;
    for (int z = block_coord(spawn.z - player_half_width);
         z <= block_coord(spawn.z + player_half_width); ++z) {
        for (int x = block_coord(spawn.x - player_half_width);
             x <= block_coord(spawn.x + player_half_width); ++x) {
            const auto& chunk = *chunks.at(chunk_at(x, z));
            for (int y = block_coord(spawn.y); y < std::ceil(spawn.y + player_height); ++y) {
                if (y < kBuildHeight && state_at(chunk, x, y, z) != 0) {
                    return false;
                }
            }
        }
    }
    return true;
}

bool find_surface(const std::map<ChunkPos, std::unique_ptr<Chunk>>& chunks, Spawn& spawn) {
    const int x = block_coord(spawn.x);
    const int z = block_coord(spawn.z);
    const auto& chunk = *chunks.at(chunk_at(x, z));
    const int saved_y = block_coord(spawn.y);
    // Prefer the saved elevation. When the saved spawn points into terrain or
    // above it, find the nearest air column standing over solid saved terrain.
    for (int distance = 0; distance < kBuildHeight; ++distance) {
        for (const int y : {saved_y + distance, saved_y - distance}) {
            if (y < 1 || y > kBuildHeight) {
                continue;
            }
            const auto support = state_at(chunk, x, y - 1, z) >> 4;
            // Skip air and both flowing and stationary water/lava.
            if (support == 0 || (support >= 8 && support <= 11)) {
                continue;
            }
            spawn.y = y;
            if (is_open(chunks, spawn)) {
                return true;
            }
        }
    }
    return false;
}

std::uint64_t pack_position(int x, int y, int z) {
    constexpr std::uint64_t xz = (1ULL << 26) - 1;
    constexpr std::uint64_t vertical = (1ULL << 12) - 1;
    return ((static_cast<std::uint64_t>(x) & xz) << 38) |
           ((static_cast<std::uint64_t>(y) & vertical) << 26) |
           (static_cast<std::uint64_t>(z) & xz);
}

void append_spawn_position(WriteBuffer& out, const Spawn& spawn) {
    WriteBuffer payload;
    const auto packed = pack_position(block_coord(spawn.x), block_coord(spawn.y),
                                      block_coord(spawn.z));
    payload.append_i64(std::bit_cast<std::int64_t>(packed));
    packet_append(out, kSpawnPosition, payload.raw());
}

void append_spectator_abilities(WriteBuffer& out) {
    WriteBuffer payload;
    payload.append_u8(0x07);  // invulnerable, flying, can fly
    payload.append_i32(std::bit_cast<std::int32_t>(0.05f));
    payload.append_i32(std::bit_cast<std::int32_t>(0.1f));
    packet_append(out, kPlayerAbilities, payload.raw());
}

void append_frozen_time(WriteBuffer& out, const SavedLevel& level) {
    WriteBuffer payload;
    const auto day_tick = (level.day_time % 24'000 + 24'000) % 24'000;
    payload.append_i64(level.time);
    // A negative value disables the client's daylight cycle. Vanilla uses -1
    // for frozen zero because signed integer zero cannot carry a separate sign.
    payload.append_i64(-std::max<std::int64_t>(day_tick, 1));
    packet_append(out, kTimeUpdate, payload.raw());
}

void append_sandbox_notice(WriteBuffer& out) {
    WriteBuffer payload;
    payload.append_string(R"({"text":"1.12.2 read-only sandbox. Spectator flight is enabled."})");
    payload.append_u8(1);  // system chat
    packet_append(out, kChat, payload.raw());
}

bool play_disconnect(WriteBuffer& out, std::string& why, const char* text) {
    why = text;
    // The messages supplied here are fixed ASCII without JSON control characters.
    WriteBuffer payload;
    payload.append_string(std::string("{\"text\":\"") + text + "\"}");
    packet_append(out, kDisconnect, payload.raw());
    return false;
}

}  // namespace

class World {
public:
    std::filesystem::path directory;
    SavedLevel level;
    Spawn spawn{};
    int view_distance = 4;
    std::map<ChunkPos, WriteBuffer> startup;

    legacy_anvil::ReadResult read(ChunkPos pos) const {
        return legacy_anvil::read_world_chunk(directory, pos.first, pos.second,
                                              legacy_anvil::Dimension::overworld);
    }
};

std::shared_ptr<const World> open_world(const SessionConfig& config, std::string& why) {
    why.clear();
    if (config.world_directory.empty() || config.view_distance < 1 || config.view_distance > 8) {
        why = "Specify a 1.12.2 world directory and a view distance from 1 to 8";
        return {};
    }
    auto world = std::make_shared<World>();
    std::error_code error;
    world->directory = std::filesystem::absolute(config.world_directory, error);
    if (error || !std::filesystem::is_directory(world->directory, error)) {
        why = "Cannot open the 1.12.2 world directory";
        return {};
    }
    world->view_distance = config.view_distance;
    const auto level_path = world->directory / "level.dat";
    const bool has_level = std::filesystem::exists(level_path, error);
    if (error) {
        why = "Cannot locate the 1.12.2 level.dat: " + error.message();
        return {};
    }
    if ((has_level || !config.spawn) && !read_level(level_path, world->level, why)) {
        return {};
    }
    const auto spawn = config.spawn ? config.spawn : world->level.spawn;
    if (!spawn || !within_world(*spawn) || spawn->y < 1 || spawn->y > kBuildHeight) {
        why = "A valid 1.12.2 Overworld spawn is required (Y from 1 to 256)";
        return {};
    }
    world->spawn = *spawn;
    std::map<ChunkPos, std::unique_ptr<Chunk>> chunks;
    for (const auto& pos : chunks_around(chunk_at(spawn->x, spawn->z), 1)) {
        const std::string coords = std::to_string(pos.first) + ", " + std::to_string(pos.second);
        auto result = world->read(pos);
        if (result.status != legacy_anvil::ReadStatus::ok || !result.chunk) {
            why = "Cannot load required 1.12.2 spawn chunk (" + coords + "): " + result.detail;
            return {};
        }
        if (!append_saved_chunk(world->startup[pos], *result.chunk)) {
            why = "Cannot encode required 1.12.2 spawn chunk (" + coords + ")";
            return {};
        }
        chunks.emplace(pos, std::move(result.chunk));
    }
    if (config.spawn ? !is_open(chunks, world->spawn) : !find_surface(chunks, world->spawn)) {
        why = "The 1.12.2 spawn lacks player clearance in saved terrain";
        return {};
    }
    return world;
}

class Session::State {
public:
    State(std::shared_ptr<const World> world_value, std::int32_t entity_id_value)
        : world(std::move(world_value)), entity_id(entity_id_value) {}

    bool send_position(WriteBuffer& out, Clock::time_point now) {
        // Keep IDs positive and avoid signed overflow on long-running connections.
        teleport_id = teleport_id == std::numeric_limits<std::int32_t>::max() ? 1 : teleport_id + 1;
        teleport_deadline = now + kReplyTimeout;
        return append_player_position(out, {position.x, position.y, position.z, position.yaw,
                                            position.pitch, 0, teleport_id});
    }

    bool serve_chunk(ChunkPos pos, WriteBuffer& out) {
        if (const auto it = view.find(pos); it != view.end()) {
            return it->second;
        }
        if (const auto it = world->startup.find(pos); it != world->startup.end()) {
            out.append(it->second.data(), it->second.size());
            view.emplace(pos, true);
            return true;
        }
        const auto result = world->read(pos);
        const bool available = result.status == legacy_anvil::ReadStatus::ok && result.chunk &&
                               append_saved_chunk(out, *result.chunk);
        view.emplace(pos, available);
        return available;
    }

    void update_view(ChunkPos new_center, WriteBuffer& out) {
        center = new_center;
        for (auto it = view.begin(); it != view.end();) {
            if (ring_distance(it->first, center) <= world->view_distance) {
                ++it;
                continue;
            }
            if (it->second) {
                WriteBuffer payload;
                payload.append_i32(it->first.first);
                payload.append_i32(it->first.second);
                packet_append(out, kUnloadChunk, payload.raw());
            }
            it = view.erase(it);
        }
        pending_chunks.clear();
        for (const auto& pos : chunks_around(center, world->view_distance)) {
            if (!view.contains(pos)) {
                pending_chunks.push_back(pos);
            }
        }
    }

    bool move(const PacketView& packet, WriteBuffer& out, Clock::time_point now, std::string& why) {
        PlayerMove move;
        if (parse_player_move(packet, move) != CodecError::none) {
            return play_disconnect(out, why, "Malformed movement packet");
        }
        Spawn next = position;
        if (move.has_rotation) {
            next.yaw = move.yaw;
            next.pitch = move.pitch;
        }
        if (move.has_position) {
            next.x = move.x;
            next.y = move.y;
            next.z = move.z;
        }
        if (!within_world(next)) {
            return play_disconnect(out, why, "Invalid player movement");
        }
        if (teleport_deadline) {
            return true;
        }
        const double dx = next.x - position.x;
        const double dy = next.y - position.y;
        const double dz = next.z - position.z;
        if (dx * dx + dy * dy + dz * dz > kMaxStepSquared) {
            return send_position(out, now);
        }
        const auto destination = chunk_at(next.x, next.z);
        if (destination != center) {
            // Never move the authoritative position into a hole in the saved world.
            if (!serve_chunk(destination, out)) {
                if (ring_distance(destination, center) > world->view_distance) {
                    view.erase(destination);
                }
                return send_position(out, now);
            }
            update_view(destination, out);
        }
        position = next;
        return true;
    }

    std::shared_ptr<const World> world;
    std::int32_t entity_id;
    bool playing = false;
    Spawn position{};
    ChunkPos center{};
    std::int32_t teleport_id = 0;
    std::int64_t keepalive_id = 0;
    std::optional<Clock::time_point> teleport_deadline;
    std::optional<Clock::time_point> keepalive_deadline;
    Clock::time_point next_keepalive{};
    // The view tracks both sent chunks and holes until each leaves the radius.
    std::map<ChunkPos, bool> view;
    std::deque<ChunkPos> pending_chunks;
};

Session::Session(std::shared_ptr<const World> world, std::int32_t entity_id)
    : state_(std::make_unique<State>(std::move(world), entity_id)) {}

Session::~Session() = default;

bool Session::login(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                    std::string& why) {
    why.clear();
    auto& state = *state_;
    if (state.playing) {
        return play_disconnect(out, why, "Already in play");
    }
    std::string name;
    if (!state.world) {
        why = "The 1.12.2 sandbox world is unavailable";
    } else if (parse_login_start(packet, name) != CodecError::none || !login_name_valid(name)) {
        why = "Invalid 1.12.2 Login Start or username";
    }
    if (!why.empty()) {
        append_login_disconnect(out, why);
        return false;
    }
    std::array<std::uint8_t, 16> uuid{};
    WriteBuffer frames;
    const auto& level = state.world->level;
    state.position = state.world->spawn;
    if (mc_net_offline_uuid(name.c_str(), uuid.data()) != 0 ||
        !legacy340::append_login_success(frames, uuid, name) ||
        !append_join_game(frames, {state.entity_id, 3, false, 0, level.difficulty, 1,
                                   level.level_type, false})) {
        why = "Cannot initialize this 1.12.2 sandbox login";
        append_login_disconnect(out, why);
        return false;
    }
    append_spawn_position(frames, state.world->spawn);
    append_spectator_abilities(frames);
    append_frozen_time(frames, level);
    if (!state.send_position(frames, now)) {
        why = "Cannot encode the 1.12.2 spawn position";
        append_login_disconnect(out, why);
        return false;
    }
    const auto center = chunk_at(state.position.x, state.position.z);
    for (const auto& pos : chunks_around(center, 1)) {
        state.serve_chunk(pos, frames);
    }
    append_sandbox_notice(frames);
    state.update_view(center, frames);
    state.playing = true;
    state.next_keepalive = now + kKeepaliveInterval;
    out.append(frames.data(), frames.size());
    return true;
}

bool Session::handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                     std::string& why) {
    why.clear();
    auto& state = *state_;
    if (!state.playing) {
        why = "Legacy PLAY packet before login";
        return false;
    }
    if (packet.id == kServerboundTeleportConfirm) {
        std::int32_t id = 0;
        if (parse_teleport_confirm(packet, id) != CodecError::none) {
            return play_disconnect(out, why, "Malformed teleport confirmation");
        }
        if (state.teleport_deadline && now < *state.teleport_deadline && id == state.teleport_id) {
            state.teleport_deadline.reset();
        }
        return true;
    }
    if (packet.id == kServerboundKeepAlive) {
        std::int64_t id = 0;
        if (parse_keepalive(packet, id) != CodecError::none || !state.keepalive_deadline ||
            now >= *state.keepalive_deadline || id != state.keepalive_id) {
            return play_disconnect(out, why, "Invalid keepalive reply");
        }
        state.keepalive_deadline.reset();
        return true;
    }
    if (packet.id >= kServerboundPlayerGround && packet.id <= kServerboundPlayerLook) {
        return state.move(packet, out, now, why);
    }
    // Spectator mode suppresses client-side edits. All interaction, inventory,
    // chat, and plugin packets stay outside the writable server paths.
    return true;
}

bool Session::tick(WriteBuffer& out, Clock::time_point now, std::string& why) {
    why.clear();
    auto& state = *state_;
    if (!state.playing) {
        return true;
    }
    if (state.teleport_deadline && now >= *state.teleport_deadline) {
        return play_disconnect(out, why, "Timed out waiting for teleport confirmation");
    }
    if (state.keepalive_deadline && now >= *state.keepalive_deadline) {
        return play_disconnect(out, why, "Timed out waiting for keepalive reply");
    }
    if (!state.keepalive_deadline && now >= state.next_keepalive) {
        // 1.12.2 echoes the server's signed 64-bit monotonic timestamp.
        state.keepalive_id = std::chrono::duration_cast<std::chrono::milliseconds>(
                                 now.time_since_epoch()).count();
        append_keepalive(out, state.keepalive_id);
        state.keepalive_deadline = now + kReplyTimeout;
        state.next_keepalive = now + kKeepaliveInterval;
    }
    for (int sent = 0; sent < kChunksPerTick && !state.pending_chunks.empty(); ++sent) {
        state.serve_chunk(state.pending_chunks.front(), out);
        state.pending_chunks.pop_front();
    }
    return true;
}

}  // namespace mc::net::legacy340
