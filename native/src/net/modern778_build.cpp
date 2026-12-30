#include "modern778_build.h"

#include <array>
#include <bit>
#include <map>
#include <utility>
#include <vector>

#include "modern778_preview.h"
#include "modern778_section.h"
#include "modern777_projection.h"
#include "sha256_bytes.h"

namespace mc::net::modern778 {
namespace {
constexpr auto ok = CodecError::none;

class Terrain final : public preview::BuildTerrain {
    using ChunkPos = std::pair<std::int32_t, std::int32_t>;
    std::map<ChunkPos, std::array<Section, 24>> chunks_;
    std::shared_ptr<const Projection777> alternate_;

public:
    explicit Terrain(std::shared_ptr<const Projection777> alternate) : alternate_(std::move(alternate)) {}

    bool contains_y(std::int32_t y) const noexcept override { return y >= -64 && y < 320; }

    int display(int state, std::int32_t protocol) const noexcept override {
        if (protocol == kProtocolVersion) return state;
        return protocol == 777 && alternate_ ? alternate_->display(state) : -1;
    }

    bool add(TerrainFrame bytes) {
        Reader input(bytes.data(), bytes.size());
        PacketView chunk;
        if (packet_next(input, chunk) != FrameStatus::ok || !input.empty() ||
            chunk.id != kPlayClientboundLevelChunkWithLight) return false;
        Reader body(chunk.payload, chunk.length);
        std::int32_t x = 0, z = 0, heightmaps = 0;
        if (body.read_i32(x) != ok || body.read_i32(z) != ok || body.read_varint(heightmaps) != ok ||
            heightmaps < 0 || heightmaps > 8) return false;
        for (int i = 0; i < heightmaps; ++i) {
            std::int32_t type = 0, size = 0;
            if (body.read_varint(type) != ok || body.read_varint(size) != ok ||
                size != 37 || !body.advance(37 * 8)) return false;
        }
        std::int32_t length = 0;
        if (body.read_varint(length) != ok || length < 1 || static_cast<std::size_t>(length) > body.remaining()) {
            return false;
        }
        Reader sections(body.current(), static_cast<std::size_t>(length));
        auto [entry, added] = chunks_.try_emplace(ChunkPos{x, z});
        if (!added) return false;
        for (auto& section : entry->second) {
            Section biomes;
            if (!sections.advance(4) || !section.read(sections, true) || !biomes.read(sections, false)) return false;
        }
        return sections.empty();
    }

    int state(std::int32_t x, std::int32_t y, std::int32_t z) const noexcept override {
        if (!contains_y(y)) return -1;
        const auto chunk = chunks_.find({x >> 4, z >> 4});
        if (chunk == chunks_.end()) return -1;
        const auto& section = chunk->second[static_cast<std::size_t>((y + 64) / 16)];
        return section.get(static_cast<unsigned>(((y & 15) << 8) | ((z & 15) << 4) | (x & 15)));
    }

    bool supports(int state) const noexcept override {
        // Full cubes from the pinned 26.4 table. Never use fluids, plants,
        // chests, spawners or arbitrary unrecognised state IDs as anchors.
        return (state >= 1 && state <= 22) || state == 88 || state == 121 || state == 126 ||
               state == 127 || state == 677 || state == 8597 || state == 8598 || state == 9027 ||
               state == 35891;
    }
};
}  // namespace

std::shared_ptr<BuildRoom> open_build_room(const std::filesystem::path& directory,
                                          std::span<const std::filesystem::path> inputs, std::int64_t seed,
                                          std::span<const TerrainFrame> chunks, std::string& why,
                                          std::shared_ptr<const Projection777> alternate) {
    why = "invalid terrain for 26.4 build view";
    constexpr auto side = 2 * (kMaxRoamRadius + kPreviewRadius) + 1;
    if (chunks.empty() || chunks.size() > side * side) return {};
    auto terrain = std::make_unique<Terrain>(std::move(alternate));
    WriteBuffer identity;
    identity.append_string("astrium:778/build/v1");
    identity.append_i64(seed);
    for (const auto bytes : chunks) {
        if (!terrain->add(bytes)) return {};
        const auto hash = sha256_bytes(bytes);
        identity.append(hash.data(), hash.size());
    }
    return preview::open_build_room(directory, inputs, sha256_bytes(identity.raw()), std::move(terrain), why);
}

BuildSession::BuildSession(BuildRoom& room, const Uuid& id, std::int32_t cx, std::int32_t cz, Release release)
    : session_(room, id, static_cast<std::int32_t>(release), cx, cz, kPreviewRadius) {}

}  // namespace mc::net::modern778
