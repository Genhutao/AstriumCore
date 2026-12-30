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
#include "crypt.h"
#include "legacy_preview_schedule.h"
#include "legacy_presence.h"
#include "login.h"
#include "preview_build.h"
#include "preview_navigation.h"
#include "preview_text.h"
#include "sha256_bytes.h"
#include "status.h"

namespace mc::net::legacy340 {
namespace {

using namespace std::chrono_literals;
using legacy_anvil::Chunk;
using ChunkPos = std::pair<std::int32_t, std::int32_t>;

constexpr double kWorldLimit = 30'000'000.0;
constexpr double kMaxStepSquared = 32.0 * 32.0;
constexpr int kBuildHeight = 256;
constexpr std::size_t kMaxLevelDatBytes = 8U * 1024U * 1024U;
constexpr auto kKeepaliveInterval = 15s;
constexpr auto kReplyTimeout = 30s;
enum class Phase { idle, login_ack, known_packs, configuration, play };

bool valid_configuration_payload(const PacketView& packet, const PlayFormat& format) {
    if (packet.id != (format.split_registries() ? 0x02 : 0x01) || !packet.payload) return false;
    Reader reader(packet.payload, packet.length);
    std::string channel;
    return reader.read_string(channel, 256) == CodecError::none && !channel.empty() &&
           reader.remaining() <= 32767;
}

struct SavedLevel {
    std::optional<Spawn> spawn;
    std::optional<std::int64_t> seed;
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
    const auto* seed = mc_nbt_find(data, "RandomSeed");
    if (mc_nbt_type(seed) == MC_NBT_LONG) level.seed = mc_nbt_get_int(seed, 0);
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

bool append_saved_chunk(WriteBuffer& out, const Chunk& chunk, const PlayFormat& format) {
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
                                   block_entities}, format);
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

// The room and every protocol renderer share one frozen image. Reopening
// region files during play could project different blocks than those used
// to validate an edit or to correct another client's prediction.
using SavedChunks = std::map<ChunkPos, std::unique_ptr<Chunk>>;
class BuildGround final : public preview::BuildTerrain {
    std::shared_ptr<const SavedChunks> chunks_;

public:
    explicit BuildGround(std::shared_ptr<const SavedChunks> chunks) : chunks_(std::move(chunks)) {}

    bool fingerprint(std::int64_t seed, ChunkPos origin, int radius, bool require_light,
                     preview::Store::Fingerprint& digest) const {
        WriteBuffer input;
        // Preserve the v1 fingerprint for every existing fixed build. Wider
        // rooms also bind the requested boundary, including unallocated slots.
        input.append_string(radius == 1 ? "astrium:1343/flat/build/v1" : "astrium:1343/flat/build/v2");
        input.append_i64(seed);
        if (radius > 1) {
            input.append_i32(origin.first);
            input.append_i32(origin.second);
            input.append_i32(radius);
        }
        for (const auto& [pos, chunk] : *chunks_) {
            if (!chunk->tile_entities.empty() || !std::ranges::all_of(chunk->biomes,
                [](auto biome) { return biome == 1; })) return false;
            if (require_light && !chunk->sections[0]) return false;
            input.append_i32(pos.first);
            input.append_i32(pos.second);
            bool gap = false;
            for (const auto& section : chunk->sections) {
                std::array<std::uint8_t, 4096> ids{};
                if (section) {
                    if (require_light && gap) return false;
                    for (std::size_t index = 0; index < ids.size(); ++index) {
                        const auto state = section->states[index];
                        if (flat_state(state, kPlay263) < 0) return false;
                        ids[index] = static_cast<std::uint8_t>(state >> 4U);
                    }
                } else gap = true;
                input.append(ids.data(), ids.size());
            }
        }
        digest = sha256_bytes(input.raw());
        return true;
    }

    int state(std::int32_t x, std::int32_t y, std::int32_t z) const noexcept override {
        if (y < 0 || y >= kBuildHeight) return -1;
        const auto chunk = chunks_->find({x >> 4, z >> 4});
        if (chunk == chunks_->end()) return -1;
        return state_at(*chunk->second, x, y, z);
    }

    int display(int state, std::int32_t protocol) const noexcept override {
        if (state <= 0 || protocol == kProtocolVersion) return state;
        const auto* format = protocol_profile(protocol).format;
        return format ? flat_state(static_cast<std::uint16_t>(state), *format) : -1;
    }

    bool supports(int state) const noexcept override { return state > 0; }
};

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

std::uint64_t pack_position(int x, int y, int z, const PlayFormat& format) {
    constexpr std::uint64_t xz = (1ULL << 26) - 1;
    constexpr std::uint64_t vertical = (1ULL << 12) - 1;
    if (format.generation >= Generation::v114) {
        // 1.14 moved Y to the low twelve bits, below Z.
        return ((static_cast<std::uint64_t>(x) & xz) << 38) |
               ((static_cast<std::uint64_t>(z) & xz) << 12) |
               (static_cast<std::uint64_t>(y) & vertical);
    }
    return ((static_cast<std::uint64_t>(x) & xz) << 38) |
           ((static_cast<std::uint64_t>(y) & vertical) << 26) |
           (static_cast<std::uint64_t>(z) & xz);
}

void append_spawn_position(WriteBuffer& out, const Spawn& spawn, const PlayFormat& format) {
    WriteBuffer payload;
    const auto packed = pack_position(block_coord(spawn.x), block_coord(spawn.y),
                                      block_coord(spawn.z), format);
    if (format.generation >= Generation::v1219) payload.append_string("minecraft:overworld");
    payload.append_i64(std::bit_cast<std::int64_t>(packed));
    if (format.variable_height()) payload.append_i32(std::bit_cast<std::int32_t>(spawn.yaw));
    if (format.generation >= Generation::v1219) payload.append_i32(std::bit_cast<std::int32_t>(spawn.pitch));
    packet_append(out, format.spawn_position, payload.raw());
}

void append_preview_abilities(WriteBuffer& out, const PlayFormat& format, bool creative) {
    WriteBuffer payload;
    payload.append_u8(creative ? 0x0f : 0x07);  // add instabuild only in the explicit build view
    payload.append_i32(std::bit_cast<std::int32_t>(0.05f));
    payload.append_i32(std::bit_cast<std::int32_t>(0.1f));
    packet_append(out, format.abilities, payload.raw());
}

void append_center(WriteBuffer& out, ChunkPos center, const PlayFormat& format) {
    if (!format.cache_center) return;
    WriteBuffer payload;
    payload.append_varint(center.first);
    payload.append_varint(center.second);
    packet_append(out, format.cache_center, payload.raw());
}

void append_frozen_time(WriteBuffer& out, const SavedLevel& level, const PlayFormat& format) {
    WriteBuffer payload;
    const auto day_tick = (level.day_time % 24'000 + 24'000) % 24'000;
    payload.append_i64(level.time);
    if (format.world_clocks()) {
        // Only the saved Overworld is loaded and bound to clock zero. The
        // End registry key has no loaded dimension or corresponding saved time.
        payload.append_varint(1);
        payload.append_varint(0);
        payload.append_varlong(day_tick);
        payload.append_i32(0);  // fractional tick
        payload.append_i32(0);  // frozen rate
    } else if (format.generation >= Generation::v1212) {
        payload.append_i64(day_tick);
        payload.append_u8(0);  // daylight cycle explicitly disabled
    } else {
        // Older revisions use a negative number to disable the daylight cycle.
        payload.append_i64(-std::max<std::int64_t>(day_tick, 1));
    }
    packet_append(out, format.time, payload.raw());
}

void append_component(WriteBuffer& payload, const std::string& text, const PlayFormat& format) {
    if (format.binary_component()) {
        // Starting in 1.20.3 an unnamed TAG_String uses Java's modified
        // UTF-8, including two surrogate units for a supplementary character.
        WriteBuffer encoded;
        preview::append_modified_utf_bytes(encoded, text);
        payload.append_u8(8);
        payload.append_u16(static_cast<std::uint16_t>(encoded.size()));
        payload.append(encoded.data(), encoded.size());
        return;
    }
    // Match the stock 1.12–1.13 Gson HTML escaping. Room text is validated
    // before publication, including the rejection of all control characters.
    std::string json = "{\"text\":\"";
    for (const char c : text) {
        if (format.generation <= Generation::v113) {
            switch (c) {
            case '<': json += "\\u003c"; continue;
            case '>': json += "\\u003e"; continue;
            case '=': json += "\\u003d"; continue;
            case '&': json += "\\u0026"; continue;
            case '\'': json += "\\u0027"; continue;
            }
        }
        if (c == '\\' || c == '"') json.push_back('\\');
        json.push_back(c);
    }
    json += "\"}";
    payload.append_string(json);
}

void append_system_message(WriteBuffer& out, const std::string& text, const PlayFormat& format) {
    WriteBuffer payload;
    append_component(payload, text, format);
    // 1.19 names our system chat registry entry by ID. 1.19.1 replaced
    // the ID with a Boolean indicating whether to show the action bar.
    payload.append_u8(format.generation >= Generation::v1191 ? 0 : 1);
    if (format.dimension_codec() && !format.command_packet()) {
        payload.append_i64(0);
        payload.append_i64(0);  // system sender, nil UUID
    }
    packet_append(out, format.chat, payload.raw());
}

bool append_play_disconnect(WriteBuffer& out, std::string& why, const char* text, const PlayFormat& format) {
    why = text;
    // The messages supplied here are fixed ASCII without JSON control characters.
    WriteBuffer payload;
    append_component(payload, text, format);
    packet_append(out, format.disconnect, payload.raw());
    return false;
}

}  // namespace

class World {
public:
    explicit World(std::shared_ptr<FrameCache> frames) : cache(std::move(frames)) {}

    std::int32_t protocol = kProtocolVersion;
    PlayFormat format = kLegacyPlay;
    std::filesystem::path directory;
    std::filesystem::path regions;
    SavedLevel level;
    Spawn spawn{};
    int view_distance = 4;
    WriteBuffer configuration, registries;
    std::shared_ptr<FrameCache> cache;
    mutable preview::Bookmarks bookmarks;
    std::shared_ptr<preview::BuildRoom> build;
    std::shared_ptr<preview::PresenceRoom> presence;
    std::shared_ptr<const SavedChunks> frozen;
    bool moving_window = false;
    std::map<std::int32_t, std::shared_ptr<World>> projections;
    std::uint8_t max_sessions = 1;

    bool configure() {
        return !format.configuration() ||
               (append_preview_configuration(configuration, format) &&
                (!format.split_registries() || append_preview_registries(registries, format)));
    }

    FrameCache::Lease frame(ChunkPos pos, std::unique_ptr<Chunk>* startup = nullptr,
                            std::string* error = nullptr) const {
        if (frozen) {
            const auto it = frozen->find(pos);
            if (it == frozen->end()) return {};
            if (auto saved = cache->find(pos, frozen, protocol)) return saved;
            WriteBuffer encoded;
            if (!append_saved_chunk(encoded, *it->second, format)) return {};
            auto saved = std::make_shared<const FrameCache::Bytes>(std::move(encoded.raw()));
            cache->put(pos, frozen, saved, protocol);
            return saved;
        }
        auto region = legacy_anvil::open_region(regions, pos.first, pos.second);
        // On opening a world the caller needs decoded blocks to check spawn
        // clearance. During play, reuse frames only from this exact image.
        if (!startup) {
            if (auto saved = cache->find(pos, region.bytes, protocol)) return saved;
        }
        if (!region.bytes) {
            if (error) *error = std::move(region.detail);
            return {};
        }
        auto result = legacy_anvil::decode_region_chunk(*region.bytes, pos.first, pos.second,
                                                        legacy_anvil::Dimension::overworld);
        if (!result.chunk) {
            if (error) *error = std::move(result.detail);
            return {};
        }
        WriteBuffer encoded;
        if (!append_saved_chunk(encoded, *result.chunk, format)) {
            if (error) *error = std::string("unsupported terrain for Minecraft ") + version_name(protocol);
            return {};
        }
        auto saved = std::make_shared<const FrameCache::Bytes>(std::move(encoded.raw()));
        cache->put(pos, region.bytes, saved, protocol);
        if (startup) *startup = std::move(result.chunk);
        return saved;
    }
};

std::int32_t world_protocol(const World& world) noexcept { return world.protocol; }
std::shared_ptr<const World> for_protocol(const std::shared_ptr<const World>& primary,
                                          std::int32_t protocol) noexcept {
    if (!primary || protocol == primary->protocol) return primary;
    const auto it = primary->projections.find(protocol);
    return it != primary->projections.end() ? it->second : nullptr;
}
CacheStats world_cache_stats(const World& world) { return world.cache->stats(); }

std::shared_ptr<const World> open_world(const SessionConfig& config, std::string& why) {
    why.clear();
    if (config.world_directory.empty() || config.view_distance < 1 || config.view_distance > 8) {
        why = "Specify a 1.12.2 world directory and a view distance from 1 to 8";
        return {};
    }
    if (config.cache_mib > 32) {
        why = "Legacy preview cache must be between 0 and 32 MiB";
        return {};
    }
    auto frames = std::make_shared<FrameCache>(static_cast<std::size_t>(config.cache_mib) << 20);
    auto world = std::make_shared<World>(frames);
    const auto profile = protocol_profile(config.protocol);
    if (!profile.format) {
        why = "Unsupported legacy preview protocol";
        return {};
    }
    world->protocol = config.protocol;
    world->format = *profile.format;
    std::error_code error;
    world->directory = std::filesystem::absolute(config.world_directory, error);
    if (error || !std::filesystem::is_directory(world->directory, error)) {
        why = "Cannot open the 1.12.2 world directory";
        return {};
    }
    const bool build = !config.build_directory.empty();
    if (config.build_radius < 1 || config.build_radius > 6 || (!build && config.build_radius != 1)) {
        why = "Invalid preview build radius or missing build directory";
        return {};
    }
    world->moving_window = config.build_radius > 1;
    if (!config.max_sessions || config.max_sessions > 4 || (!build && config.max_sessions != 1) ||
        (config.show_players && (!build || config.max_sessions < 2)) ||
        (config.mixed && (!build || config.max_sessions < 2)) || (!build && config.protocol == 778)) {
        why = "Legacy multiplayer and the 26.4 flat projection require explicit preview build options";
        return {};
    }
    world->max_sessions = config.max_sessions;
    if (config.show_players) world->presence = std::make_shared<preview::PresenceRoom>();
    world->view_distance = build ? 1 : config.view_distance;
    world->regions = world->directory / "region";
    const auto level_path = world->directory / "level.dat";
    const bool has_level = std::filesystem::exists(level_path, error);
    if (error) {
        why = "Cannot locate the 1.12.2 level.dat: " + error.message();
        return {};
    }
    if ((has_level || !config.spawn) && !read_level(level_path, world->level, why)) {
        return {};
    }
    if (build && (world->level.level_type != "flat" || !world->level.seed ||
                  !preview::build_wire(config.protocol).menu)) {
        why = "Legacy build requires a saved 1.12.2 flat world with a seed and a supported wire layout";
        return {};
    }
    if (world->format.flattened() && world->level.level_type != "flat") {
        why = "The flattened preview requires a saved 1.12.2 flat world";
        return {};
    }
    const auto spawn = config.spawn ? config.spawn : world->level.spawn;
    if (!spawn || !within_world(*spawn) || spawn->y < 1 || spawn->y > kBuildHeight) {
        why = "A valid 1.12.2 Overworld spawn is required (Y from 1 to 256)";
        return {};
    }
    world->spawn = *spawn;
    if (!world->configure()) {
        why = "Cannot encode the preview configuration";
        return {};
    }
    const auto origin = chunk_at(spawn->x, spawn->z);
    SavedChunks chunks;
    // At most four region files span the largest supported square. Hold each
    // image once while freezing it so a replacement never splits a region.
    std::map<ChunkPos, legacy_anvil::RegionRead> regions;
    for (const auto& pos : chunks_around(origin, config.build_radius)) {
        const std::string coords = std::to_string(pos.first) + ", " + std::to_string(pos.second);
        if (build) {
            const auto [x, z] = pos;
            const bool required = ring_distance(origin, pos) <= 1;
            auto [it, inserted] = regions.try_emplace(ChunkPos{x >> 5, z >> 5});
            auto& region = it->second;
            if (inserted) region = legacy_anvil::open_region(world->regions, x, z);
            if (!region.bytes) {
                if (!required && region.status == legacy_anvil::ReadStatus::missing) continue;
                why = "Cannot freeze build region at (" + coords + "): " + region.detail;
                return {};
            }
            auto result = legacy_anvil::decode_region_chunk(*region.bytes, x, z, legacy_anvil::Dimension::overworld);
            if (!result.chunk) {
                if (!required && result.status == legacy_anvil::ReadStatus::missing) continue;
                why = "Cannot freeze build chunk (" + coords + "): " + result.detail;
                return {};
            }
            if (!result.chunk->tile_entities.empty()) {
                why = "Build chunk (" + coords + ") contains block entities";
                return {};
            }
            chunks.emplace(pos, std::move(result.chunk));
            continue;
        }
        std::string detail;
        auto frame = world->frame(pos, &chunks[pos], &detail);
        if (!frame) {
            why = "Cannot load required 1.12.2 spawn chunk (" + coords + "): " + detail;
            return {};
        }
    }
    regions.clear();
    if (config.spawn ? !is_open(chunks, world->spawn) : !find_surface(chunks, world->spawn)) {
        why = "The 1.12.2 spawn lacks player clearance in saved terrain";
        return {};
    }
    if (config.mixed) {
        // Prepare only the configuration for each version. Encode terrain on
        // demand against a shared frame budget, never 41 full chunk grids.
        constexpr std::size_t limit = 48U << 20;
        std::size_t bytes = 0;
        for (auto protocol = kProtocolVersion; protocol <= 778; ++protocol) {
            const auto candidate = protocol_profile(protocol);
            if (!candidate.format || protocol == world->protocol) continue;
            auto alternate = std::make_shared<World>(frames);
            alternate->protocol = protocol;
            alternate->format = *candidate.format;
            alternate->view_distance = 1;
            alternate->max_sessions = world->max_sessions;
            alternate->moving_window = world->moving_window;
            alternate->presence = world->presence;
            alternate->level = world->level;
            alternate->spawn = world->spawn;
            if (!preview::build_wire(protocol).menu || !alternate->configure()) {
                why = std::string("Cannot encode build configuration for ") + candidate.version;
                return {};
            }
            bytes += alternate->configuration.size() + alternate->registries.size();
            if (bytes > limit) {
                why = std::string("Oversized build projection for ") + candidate.version;
                return {};
            }
            world->projections.emplace(protocol, std::move(alternate));
        }
    }
    if (build) {
        world->frozen = std::make_shared<const SavedChunks>(std::move(chunks));
        auto terrain = std::make_unique<BuildGround>(world->frozen);
        preview::Store::Fingerprint fingerprint{};
        if (!terrain->fingerprint(*world->level.seed, origin, config.build_radius,
                                  config.mixed || world->format.light_update, fingerprint)) {
            why = "Legacy build requires contiguous classic plains flat blocks without block entities";
            return {};
        }
        for (const auto& pos : chunks_around(origin, 1)) {
            if (!world->frame(pos)) {
                why = "Cannot encode the required build terrain";
                return {};
            }
        }
        const std::array inputs{world->directory};
        world->build = preview::open_build_room(config.build_directory, inputs, fingerprint, std::move(terrain), why);
        if (!world->build) return {};
        for (const auto& entry : world->projections) {
            entry.second->frozen = world->frozen;
            entry.second->build = world->build;
        }
    }
    return world;
}

class Session::State {
public:
    State(std::shared_ptr<const World> world_value, std::int32_t entity_id_value)
        : world(std::move(world_value)), entity_id(entity_id_value) {}

    bool play_disconnect(WriteBuffer& out, std::string& why, const char* text) const {
        return append_play_disconnect(out, why, text, world->format);
    }

    bool send_position(WriteBuffer& out, Clock::time_point now) {
        deferred_move.reset();
        // Keep IDs positive and avoid signed overflow on long-running connections.
        teleport_id = teleport_id == std::numeric_limits<std::int32_t>::max() ? 1 : teleport_id + 1;
        teleport_deadline = now + kReplyTimeout;
        return append_player_position(out, {position.x, position.y, position.z, position.yaw,
                                            position.pitch, 0, teleport_id}, world->format);
    }

    std::size_t begin_batch(WriteBuffer& out) const {
        const auto mark = out.size();
        if (world->format.batch_reply) packet_append(out, world->format.batch_start, nullptr, 0);
        return mark;
    }

    void end_batch(WriteBuffer& out, std::size_t mark, int count, Clock::time_point now) {
        terrain.sent(now);
        if (!world->format.batch_reply) return;
        if (count == 0) {
            // A window edge may contain only unallocated region slots.
            out.raw().resize(mark);
            return;
        }
        WriteBuffer payload;
        payload.append_varint(count);
        packet_append(out, world->format.batch_start - 1, payload.raw());
        batch_deadline = now + kReplyTimeout;
    }

    bool serve_chunk(ChunkPos pos, WriteBuffer& out) {
        if (const auto it = view.find(pos); it != view.end()) {
            return it->second;
        }
        const auto frame = world->frame(pos);
        const bool available = static_cast<bool>(frame);
        if (available) out.append(frame->data(), frame->size());
        view.emplace(pos, available);
        return available;
    }

    bool client_information(const PacketView& packet) {
        std::int32_t requested{};
        bool listed = false, chat_allowed = false;
        if (parse_client_information(packet, requested, world->format, phase != Phase::play, &listed, &chat_allowed) !=
            CodecError::none) return false;
        if (presence) presence->settings(listed, chat_allowed);
        // Never exceed the operator's cap, even when it is only the 3x3 startup ring.
        requested_view = std::min(world->view_distance, std::max(2, requested));
        return true;
    }

    void append_radius(WriteBuffer& out) const {
        if (!world->format.cache_radius) return;
        WriteBuffer radius;
        radius.append_varint(view_distance);
        packet_append(out, world->format.cache_radius, radius.raw());
    }

    void update_view(ChunkPos new_center, WriteBuffer& out) {
        if (phase == Phase::play && center != new_center) append_center(out, new_center, world->format);
        center = new_center;
        for (auto it = view.begin(); it != view.end();) {
            if (ring_distance(it->first, center) <= view_distance) {
                ++it;
                continue;
            }
            if (it->second) {
                WriteBuffer payload;
                // 1.20.2 writes a packed ChunkPos (high Z, low X).
                const auto [x, z] = it->first;
                payload.append_i32(world->format.configuration() ? z : x);
                payload.append_i32(world->format.configuration() ? x : z);
                packet_append(out, world->format.unload_chunk, payload.raw());
            }
            it = view.erase(it);
        }
        pending_chunks.clear();
        for (const auto& pos : chunks_around(center, view_distance)) {
            if (!view.contains(pos) && (!world->frozen || world->frozen->contains(pos))) {
                pending_chunks.push_back(pos);
            }
        }
    }

    bool enter_chunk(ChunkPos destination, WriteBuffer& out, Clock::time_point now) {
        if (build) {
            if (!world->frozen->contains(destination)) return false;
            if (!world->moving_window || destination == center) return true;
            if (batch_deadline || !pending_chunks.empty()) return false;
            if (presence) presence->shift(out, destination.first, destination.second);
            update_view(destination, out);
            build->shift(destination.first, destination.second);
            // Tick streams the actual allocated cells using the negotiated
            // quota. Only after the final ACK do we publish edits and peers.
            return true;
        }
        if (destination == center) return true;
        if (batch_deadline) return false;
        // Never move the authoritative position into a hole in the saved world.
        // The 1.14 client discards out-of-window chunk updates. Validate the
        // target first, then send its new center before the destination data.
        WriteBuffer staged;
        if (!serve_chunk(destination, world->format.cache_center ? staged : out)) {
            if (ring_distance(destination, center) > view_distance) view.erase(destination);
            return false;
        }
        update_view(destination, out);
        if (staged.size()) {
            const auto mark = begin_batch(out);
            out.append(staged.data(), staged.size());
            end_batch(out, mark, 1, now);
        }
        return true;
    }

    bool chat(const PacketView& packet, WriteBuffer& out, Clock::time_point now, std::string& why) {
        std::string text;
        if (parse_preview_command(packet, text, world->format) != CodecError::none) {
            return play_disconnect(out, why, "Malformed preview chat message");
        }
        if (text.empty()) return true;
        if (build && text == "preview chest") {
            if (teleport_deadline || batch_deadline || loaded_deadline || !pending_chunks.empty()) {
                append_system_message(out, "Preview is loading. Try again after terrain and position sync.", world->format);
            } else if (!build->open_chest(out, now)) {
                append_system_message(out, "Shared chest in use. Close other windows or try again later.", world->format);
            }
            return true;
        }
        if (presence && (text == "preview say" || text.starts_with("preview say "))) {
            constexpr std::string_view prefix = "preview say ";
            const auto content = std::string_view(text).substr(std::min(prefix.size(), text.size()));
            const auto response = teleport_deadline || batch_deadline || loaded_deadline || !pending_chunks.empty()
                ? "Preview is loading. Try again after terrain and position sync."
                : presence->say(content, now);
            append_system_message(out, response, world->format);
            return true;
        }
        const auto pose = [](const Spawn& at) {
            return preview::Pose{at.x, at.y, at.z, at.yaw, at.pitch};
        };
        const auto action = preview::navigate(text, world->bookmarks,
                                              player, pose(position), pose(world->spawn),
                                              !teleport_deadline && !batch_deadline && !loaded_deadline &&
                                                  (!build || pending_chunks.empty()), now);
        if (action.destination) {
            const auto& to = *action.destination;
            if (!enter_chunk(chunk_at(to.x, to.z), out, now)) {
                append_system_message(out, "Preview destination has no saved terrain.", world->format);
                return true;
            }
            position = {to.x, to.y, to.z, to.yaw, to.pitch};
            if (build) build->move({position.x, position.y, position.z});
            if (!send_position(out, now)) return play_disconnect(out, why, "Cannot encode preview position");
        }
        if (!action.reply.empty()) append_system_message(out, action.reply, world->format);
        return true;
    }

    bool apply_move(Spawn next, WriteBuffer& out, Clock::time_point now) {
        if (build && (next.y < 0 || next.y >= kBuildHeight)) return send_position(out, now);
        const auto destination = chunk_at(next.x, next.z);
        // During a batch keep only the newest pose. Preserve the authoritative
        // coordinates and the current window until its acknowledgement.
        if ((batch_deadline || (build && !pending_chunks.empty())) && destination != center) {
            deferred_move = next;
            return true;
        }
        deferred_move.reset();
        if (!enter_chunk(destination, out, now)) return send_position(out, now);
        position = next;
        if (build) build->move({position.x, position.y, position.z});
        return true;
    }

    bool move(const PacketView& packet, WriteBuffer& out, Clock::time_point now, std::string& why) {
        PlayerMove move;
        if (parse_player_move(packet, move, world->format) != CodecError::none) {
            return play_disconnect(out, why, "Malformed movement packet");
        }
        // A look-only update can follow an uncommitted position packet.
        Spawn next = deferred_move.value_or(position);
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
        if (teleport_deadline || loaded_deadline) {
            return true;
        }
        const double dx = next.x - position.x;
        const double dy = next.y - position.y;
        const double dz = next.z - position.z;
        if (dx * dx + dy * dy + dz * dz > kMaxStepSquared) {
            return send_position(out, now);
        }
        return apply_move(next, out, now);
    }

    std::shared_ptr<const World> world;
    std::unique_ptr<preview::BuildSession> build;
    std::unique_ptr<Presence> presence;
    preview::PlayerId player{};
    std::int32_t entity_id;
    Phase phase = Phase::idle;
    Clock::time_point configuration_deadline{};
    std::optional<Clock::time_point> batch_deadline;
    std::optional<Clock::time_point> loaded_deadline;
    Spawn position{};
    std::optional<Spawn> deferred_move;
    ChunkPos center{};
    int view_distance = 1;
    int requested_view = 1;
    std::int32_t teleport_id = 0;
    std::int64_t keepalive_id = 0;
    std::optional<Clock::time_point> teleport_deadline;
    std::optional<Clock::time_point> keepalive_deadline;
    Clock::time_point next_keepalive{};
    // The view tracks both sent chunks and holes until each leaves the radius.
    std::map<ChunkPos, bool> view;
    std::deque<ChunkPos> pending_chunks;
    TerrainSchedule terrain;
};

Session::Session(std::shared_ptr<const World> world, std::int32_t entity_id)
    : state_(std::make_unique<State>(std::move(world), entity_id)) {}

Session::~Session() = default;

bool Session::playing() const noexcept {
    return state_->phase == Phase::play;
}

int Session::read_wait_ms(Clock::time_point now, int idle_ms) const noexcept {
    if (!playing() || state_->batch_deadline) return idle_ms;
    // A quiet sender and a quiet observer pay successive waits. Match the
    // room's 20 Hz snapshots so a swing cannot expire between the two.
    if (state_->pending_chunks.empty())
        return state_->presence ? std::min(idle_ms, 50) : idle_ms;
    return state_->terrain.wait_ms(now, idle_ms);
}

bool Session::login(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                    std::string& why, bool compressed) {
    why.clear();
    auto& state = *state_;
    if (state.phase != Phase::idle) {
        why = "Repeated preview Login Start";
        return false;
    }
    std::string name;
    if (!state.world) {
        why = "The 1.12.2 sandbox world is unavailable";
    } else if (parse_login_start(packet, name, state.world->format) != CodecError::none ||
               !login_name_valid(name)) {
        why = "Invalid legacy Login Start or username";
    }
    if (!why.empty()) {
        append_login_disconnect(out, why);
        return false;
    }
    std::array<std::uint8_t, 16> uuid{};
    WriteBuffer frames;
    const auto& format = state.world->format;
    std::array<std::uint8_t, 16> session_id{};
    if (format.server_session()) {
        if (!random_bytes(session_id.data(), session_id.size())) {
            why = "Cannot allocate a preview session ID";
            append_login_disconnect(out, why);
            return false;
        }
        session_id[6] = static_cast<std::uint8_t>((session_id[6] & 0x0fU) | 0x40U);
        session_id[8] = static_cast<std::uint8_t>((session_id[8] & 0x3fU) | 0x80U);
    }
    const std::span<const std::uint8_t> session(session_id.data(), format.server_session() ? 16U : 0U);
    if (mc_net_offline_uuid(name.c_str(), uuid.data()) != 0 ||
        !legacy340::append_login_success(frames, uuid, name, format, session, compressed)) {
        why = "Cannot initialize this legacy sandbox login";
        append_login_disconnect(out, why);
        return false;
    }
    state.player = uuid;
    if (state.world->presence) {
        state.presence = std::make_unique<Presence>(*state.world->presence, state.world->protocol);
        if (!state.presence->join(uuid, name)) {
            why = "This preview player is already connected";
            append_login_disconnect(out, why);
            return false;
        }
    }
    if (state.world->build) {
        const auto& spawn = state.world->spawn;
        const auto center = chunk_at(spawn.x, spawn.z);
        state.build = std::make_unique<preview::BuildSession>(*state.world->build, uuid,
                            state.world->protocol, center.first, center.second, 1);
        if (!state.build->join({spawn.x, spawn.y, spawn.z})) {
            why = "This preview player is already connected";
            append_login_disconnect(out, why);
            return false;
        }
    }
    state.requested_view = state.world->view_distance;
    if (format.configuration()) {
        state.phase = Phase::login_ack;
        state.configuration_deadline = now + kReplyTimeout;
    } else if (!enter_play(frames, now, why)) {
        append_login_disconnect(out, why);
        return false;
    }
    // The ordinary login path starts with an empty output buffer. Transfer
    // ownership of all nine cached chunks without an extra full-batch copy.
    if (out.empty()) out.raw().swap(frames.raw());
    else out.append(frames.data(), frames.size());
    return true;
}

bool Session::enter_play(WriteBuffer& frames, Clock::time_point now, std::string& why) {
    auto& state = *state_;
    const auto initial_size = frames.size();
    const auto& level = state.world->level;
    const auto& format = state.world->format;
    state.position = state.world->spawn;
    state.view_distance = state.requested_view;
    const auto center = chunk_at(state.position.x, state.position.z);
    const auto mode = static_cast<std::uint8_t>(state.build ? 1 : 3);
    if (!append_join_game(frames, {state.entity_id, mode, false, 0, level.difficulty, state.world->max_sessions,
                                   level.level_type, false, state.view_distance,
                                   state.world->view_distance}, format)) {
        why = "Cannot encode preview Join Game";
        return false;
    }
    if (format.difficulty) {
        WriteBuffer difficulty;
        difficulty.append_u8(level.difficulty);
        difficulty.append_u8(0);
        packet_append(frames, format.difficulty, difficulty.raw());
    }
    append_spawn_position(frames, state.world->spawn, format);
    append_preview_abilities(frames, format, static_cast<bool>(state.build));
    append_frozen_time(frames, level, format);
    if (state.presence) state.presence->spawn(frames);
    if (!state.send_position(frames, now)) {
        why = "Cannot encode the 1.12.2 spawn position";
        return false;
    }
    if (state.build) state.build->spawn(frames);
    if (format.cache_radius) {
        state.append_radius(frames);
        append_center(frames, center, format);
    }
    if (format.game_event) {
        WriteBuffer waiting;
        waiting.append_u8(13);  // level chunks load start
        waiting.append_i32(0);
        packet_append(frames, format.game_event, waiting.raw());
    }
    const auto mark = state.begin_batch(frames);
    for (const auto& pos : chunks_around(center, 1)) {
        if (!state.serve_chunk(pos, frames)) {
            // The required 3x3 was valid at startup. Never send a partial
            // join or a bogus batch count after a file change or read error.
            frames.raw().resize(initial_size);
            why = "Required preview spawn terrain is no longer available";
            return false;
        }
    }
    state.end_batch(frames, mark, 9, now);
    const auto description = state.world->moving_window
        ? " creative sandbox. Stay within saved terrain. Use /preview for navigation."
        : state.build ? " creative sandbox. Building is limited to nine saved chunks. Use /preview for navigation."
                      : " read-only sandbox. Spectator flight is enabled. Use /preview for navigation.";
    auto greeting = std::string(version_name(state.world->protocol)) + description;
    if (state.presence) greeting += " Use /preview say for room chat.";
    append_system_message(frames, greeting, format);
    state.update_view(center, frames);
    state.phase = Phase::play;
    if (format.player_loaded) state.loaded_deadline = now + kReplyTimeout;
    state.next_keepalive = now + kKeepaliveInterval;
    return true;
}

bool Session::handle(const PacketView& packet, WriteBuffer& out, Clock::time_point now,
                     std::string& why) {
    why.clear();
    auto& state = *state_;
    if (state.phase == Phase::idle) {
        why = "Legacy PLAY packet before login";
        return false;
    }
    const auto& format = state.world->format;
    if (state.phase != Phase::play) {
        if (now >= state.configuration_deadline) {
            why = "Timed out configuring the preview";
            return false;
        }
        if (state.phase == Phase::login_ack) {
            if (packet.id != 0x03 || packet.length) {
                why = "Invalid preview Login Acknowledged";
                return false;
            }
            const auto& configuration = state.world->configuration;
            out.append(configuration.data(), configuration.size());
            state.phase = format.split_registries() ? Phase::known_packs : Phase::configuration;
            return true;
        }
        if (state.phase == Phase::known_packs && packet.id == 0x07) {
            if (packet.length != 1 || !packet.payload || packet.payload[0] != 0) {
                why = "Unexpected preview known packs selection";
                return false;
            }
            const auto& registries = state.world->registries;
            out.append(registries.data(), registries.size());
            state.phase = Phase::configuration;
            return true;
        }
        const auto finish = format.split_registries() ? 0x03 : 0x02;
        if (state.phase == Phase::configuration && packet.id == finish && !packet.length)
            return enter_play(out, now, why);
        if (packet.id == 0 ? state.client_information(packet) : valid_configuration_payload(packet, format))
            return true;
        why = "Unexpected preview configuration packet";
        return false;
    }
    if (packet.id == format.client_information()) {
        if (state.client_information(packet)) return true;
        return state.play_disconnect(out, why, "Malformed preview Client Information");
    }
    if (packet.id == kServerboundTeleportConfirm) {
        std::int32_t id = 0;
        if (format.applied_pose_ack()) {
            PlayerPosition applied{};
            if (parse_applied_teleport(packet, applied) != CodecError::none ||
                !state.teleport_deadline || now >= *state.teleport_deadline ||
                applied.teleport_id != state.teleport_id || applied.x != state.position.x ||
                applied.y != state.position.y || applied.z != state.position.z ||
                !std::isfinite(applied.yaw) || !std::isfinite(applied.pitch)) {
                return state.play_disconnect(out, why, "Unexpected applied teleport pose");
            }
            id = applied.teleport_id;
        } else if (parse_teleport_confirm(packet, id) != CodecError::none) {
            return state.play_disconnect(out, why, "Malformed teleport confirmation");
        }
        if (state.teleport_deadline && now < *state.teleport_deadline && id == state.teleport_id) {
            state.teleport_deadline.reset();
        }
        return true;
    }
    if (format.player_loaded && packet.id == format.player_loaded) {
        if (!state.loaded_deadline || packet.length != 0 || now >= *state.loaded_deadline) {
            return state.play_disconnect(out, why, "Unexpected preview Player Loaded");
        }
        state.loaded_deadline.reset();
        return true;
    }
    if (format.batch_reply && packet.id == format.batch_reply) {
        Reader data(packet.payload, packet.length);
        std::int32_t raw{};
        if (!state.batch_deadline || now >= *state.batch_deadline || !packet.payload ||
            data.read_i32(raw) != CodecError::none || !data.empty()) {
            return state.play_disconnect(out, why, "Unexpected preview chunk batch acknowledgement");
        }
        const float rate = std::bit_cast<float>(raw);
        if (!state.terrain.acknowledge(rate)) {
            return state.play_disconnect(out, why, "Invalid requested chunk rate");
        }
        state.batch_deadline.reset();
        if (state.deferred_move) return state.apply_move(*state.deferred_move, out, now);
        return true;
    }
    if (packet.id == format.keep_alive_reply) {
        std::int64_t id = 0;
        const PacketView reply{kServerboundKeepAlive, packet.payload, packet.length};
        if (parse_keepalive(reply, id) != CodecError::none || !state.keepalive_deadline ||
            now >= *state.keepalive_deadline || id != state.keepalive_id) {
            return state.play_disconnect(out, why, "Invalid keepalive reply");
        }
        state.keepalive_deadline.reset();
        return true;
    }
    // 1.14 moved Status Only from the first movement ID to the last.
    if (packet.id >= format.first_move && packet.id <= format.first_move + 3) {
        const auto offset = packet.id - format.first_move;
        const auto normalized = format.generation >= Generation::v114 ? (offset + 1) % 4 : offset;
        const PacketView movement{kServerboundPlayerGround + normalized,
                                  packet.payload, packet.length};
        return state.move(movement, out, now, why);
    }
    if (packet.id == format.serverbound_chat) return state.chat(packet, out, now, why);
    if (state.build) {
        const auto& pos = state.position;
        const bool ready = !state.teleport_deadline && !state.batch_deadline && !state.loaded_deadline &&
                           state.pending_chunks.empty();
        if (state.presence && state.presence->is_swing(packet.id)) {
            if (packet.length != 1 || !packet.payload || packet.payload[0] > 1)
                return state.play_disconnect(out, why, "Invalid preview swing hand");
            if (ready) state.presence->swing(static_cast<preview::Hand>(packet.payload[0]), now);
            return true;
        }
        std::optional<preview::Hand> swing;
        switch (state.build->handle(packet, out, now, {pos.x, pos.y, pos.z}, ready, &swing)) {
        case preview::BuildSession::Result::handled:
            // 26.3 removed the independent serverbound swing. Publish one
            // only for an accepted edit, after the room's storage commit.
            if (state.presence && state.world->protocol >= 777 && swing)
                state.presence->swing(*swing, now);
            return true;
        case preview::BuildSession::Result::malformed:
            return state.play_disconnect(out, why, "Invalid legacy build interaction");
        case preview::BuildSession::Result::save_failed:
            return state.play_disconnect(out, why, "Cannot save legacy build interaction");
        case preview::BuildSession::Result::unrelated: break;
        }
    }
    // The local navigation commands never enter the writable server paths.
    return true;
}

bool Session::tick(WriteBuffer& out, Clock::time_point now, std::string& why) {
    why.clear();
    auto& state = *state_;
    if (state.phase != Phase::play) {
        if (state.phase != Phase::idle && now >= state.configuration_deadline) {
            why = "Timed out configuring the preview";
            return false;
        }
        return true;
    }
    if (state.batch_deadline && now >= *state.batch_deadline) {
        return state.play_disconnect(out, why, "Timed out waiting for chunk batch acknowledgement");
    }
    if (state.loaded_deadline && now >= *state.loaded_deadline) {
        return state.play_disconnect(out, why, "Timed out waiting for Player Loaded");
    }
    if (state.teleport_deadline && now >= *state.teleport_deadline) {
        return state.play_disconnect(out, why, "Timed out waiting for teleport confirmation");
    }
    if (state.keepalive_deadline && now >= *state.keepalive_deadline) {
        return state.play_disconnect(out, why, "Timed out waiting for keepalive reply");
    }
    if (!state.keepalive_deadline && now >= state.next_keepalive) {
        // 1.12.2 echoes the server's signed 64-bit monotonic timestamp.
        state.keepalive_id = std::chrono::duration_cast<std::chrono::milliseconds>(
                                 now.time_since_epoch()).count();
        append_keepalive(out, state.keepalive_id, state.world->format);
        state.keepalive_deadline = now + kReplyTimeout;
        state.next_keepalive = now + kKeepaliveInterval;
    }
    // Coalesce rapid slider changes. Never unload the tail of an outstanding
    // batch or send terrain from a previous radius after acknowledging it.
    if (state.batch_deadline) return true;
    if (state.build && state.pending_chunks.empty()) {
        if (state.deferred_move && !state.apply_move(*state.deferred_move, out, now)) {
            return state.play_disconnect(out, why, "Cannot apply deferred build movement");
        }
        if (!state.pending_chunks.empty() || state.batch_deadline) return true;
        const bool ready = !state.teleport_deadline && !state.loaded_deadline;
        if (state.presence) {
            const auto& p = state.position;
            const auto messages = state.presence->sync(out, now, ready, {p.x, p.y, p.z, p.yaw, p.pitch},
                                                       state.center.first, state.center.second, state.build->hands());
            for (const auto& line : messages) append_system_message(out, line.text, state.world->format);
        }
        if (ready) state.build->sync(out);
        return true;
    }
    if (!state.build && state.view_distance != state.requested_view) {
        state.view_distance = state.requested_view;
        state.append_radius(out);
        state.update_view(state.center, out);
    }
    if (state.pending_chunks.empty() || !state.terrain.ready(now)) return true;
    const auto mark = state.begin_batch(out);
    int delivered = 0;
    // Missing region slots consume lookup work, not the client's chunk quota.
    for (int scanned = 0; scanned < TerrainSchedule::max_chunks &&
                          delivered < state.terrain.quota() && !state.pending_chunks.empty(); ++scanned) {
        if (state.serve_chunk(state.pending_chunks.front(), out)) ++delivered;
        else if (state.build) {
            out.raw().resize(mark);
            return state.play_disconnect(out, why, "Frozen build chunk cannot be encoded");
        }
        state.pending_chunks.pop_front();
    }
    state.end_batch(out, mark, delivered, now);
    return true;
}

}  // namespace mc::net::legacy340
