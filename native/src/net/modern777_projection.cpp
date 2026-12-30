#include "modern777_projection.h"

#include <algorithm>
#include <bit>
#include <string_view>

#include "modern778.h"
#include "modern778_section.h"
#include "modern778_world.h"
#include "sha256_bytes.h"

namespace mc::net::modern778 {
namespace {
constexpr auto ok = CodecError::none;

template<std::size_t N>
bool read_mapping(Reader& reader, std::array<std::uint16_t, N>& entries, std::uint16_t count) {
    for (auto& state : entries) {
        if (reader.read_u16(state) != ok || (state >= count && state != Projection777::unavailable)) return false;
    }
    return true;
}

bool append_states(WriteBuffer& out, const Section& section, const Projection777& mapping) {
    out.append_u8(section.width);
    if (section.width == 16) {
        // Direct palettes have four aligned 16-bit IDs in each big-endian
        // word. Replacing complete IDs leaves the YZX cell order unchanged.
        Reader words(section.words, Section::kCells * 2U);
        while (!words.empty()) {
            std::uint16_t id{};
            if (words.read_u16(id) != ok) return false;
            const auto target = mapping.display(id);
            if (target < 0) return false;
            out.append_u16(static_cast<std::uint16_t>(target));
        }
        return true;
    }
    if (section.width && section.width < 4) return false;
    if (section.width) out.append_varint(static_cast<std::int32_t>(section.palette.size()));
    for (const auto id : section.palette) {
        const auto target = mapping.display(id);
        if (target < 0) return false;
        out.append_varint(target);
    }
    if (section.width) {
        const unsigned per_word = 64U / section.width;
        out.append(section.words, ((Section::kCells + per_word - 1) / per_word) * 8U);
    }
    return true;
}

bool append_biomes(WriteBuffer& out, const Section& section, std::span<const std::uint16_t> mapping) {
    // The 26.3 client accepts 4x4x4 quart positions, while 26.4 stores
    // 16x16x16 per-block biomes. Sample offset (2,2,2) in each four-block
    // cube for this view only. Even an unsampled unknown biome fails closed.
    for (auto id : section.palette) {
        if (id >= mapping.size() || mapping[id] == Projection777::unavailable) return false;
    }
    if (!section.width) {
        out.append_u8(0);
        out.append_varint(mapping[section.palette.front()]);
        return true;
    }
    std::array<std::uint8_t, 64> ids{}, local{}, palette{};
    std::array<std::uint8_t, 67> inverse{};
    unsigned count = 0;
    for (unsigned i = 0; i < ids.size(); ++i) {
        const auto x = (i & 3U) * 4 + 2;
        const auto z = ((i >> 2U) & 3U) * 4 + 2;
        const auto y = (i >> 4U) * 4 + 2;
        const auto id = section.get((y << 8U) | (z << 4U) | x);
        if (id < 0 || static_cast<std::size_t>(id) >= mapping.size()) return false;
        const auto target = static_cast<std::uint8_t>(mapping[static_cast<std::size_t>(id)]);
        if (target >= inverse.size()) return false;
        ids[i] = target;
        if (inverse[target] == 0) {
            palette[count++] = target;
            inverse[target] = static_cast<std::uint8_t>(count);
        }
        local[i] = static_cast<std::uint8_t>(inverse[target] - 1U);
    }
    const auto width = count > 8 ? 7U : std::bit_width(count - 1U);
    out.append_u8(static_cast<std::uint8_t>(width));
    if (count <= 8) {
        if (width) out.append_varint(static_cast<std::int32_t>(count));
        for (unsigned i = 0; i < count; ++i) out.append_varint(palette[i]);
    }
    if (!width) return true;
    const auto& values = count > 8 ? ids : local;
    for (unsigned i = 0; i < values.size();) {
        std::uint64_t word = 0;
        for (unsigned j = 0; j < 64U / width && i < values.size(); ++j)
            word |= static_cast<std::uint64_t>(values[i++]) << (j * width);
        out.append_i64(std::bit_cast<std::int64_t>(word));
    }
    return true;
}
}  // namespace

std::int64_t biome_seed_777(std::int64_t seed) {
    // BiomeManager.obfuscateSeed uses little-endian long input and result.
    std::array<std::uint8_t, 8> input{};
    for (unsigned i = 0; i < 8; ++i) input[i] = static_cast<std::uint8_t>(static_cast<std::uint64_t>(seed) >> (i * 8U));
    const auto hash = sha256_bytes(input);
    std::uint64_t result = 0;
    for (unsigned i = 0; i < 8; ++i) result |= std::uint64_t(hash[i]) << (i * 8U);
    return std::bit_cast<std::int64_t>(result);
}

bool Projection777::load(std::span<const std::uint8_t> bytes) {
    loaded_ = false;
    constexpr std::string_view magic = "ASTR263\x01";
    if (bytes.size() != map_size || !std::equal(magic.begin(), magic.end(), bytes.begin())) return false;
    Reader reader(bytes.data() + magic.size(), bytes.size() - magic.size());
    std::uint16_t states{}, biomes{};
    if (reader.read_u16(states) != ok || states != 35723 || reader.read_u16(biomes) != ok || biomes != 67 ||
        !read_mapping(reader, states_, states) || !read_mapping(reader, biomes_, biomes) || !reader.empty()) return false;
    // Canonical creative materials 1..7 and air retain their IDs on both wires.
    for (std::size_t state = 0; state <= 7; ++state) if (states_[state] != state) return false;
    loaded_ = biomes_[42] == 41;
    return loaded_;
}

bool Projection777::append_chunk(WriteBuffer& out, std::span<const std::uint8_t> source) const {
    if (!loaded_) return false;
    Reader stream(source.data(), source.size());
    PacketView packet;
    if (packet_next(stream, packet) != FrameStatus::ok || !stream.empty() ||
        packet.id != kPlayClientboundLevelChunkWithLight) return false;
    Reader body(packet.payload, packet.length);
    std::int32_t maps = 0;
    if (!body.advance(8) || body.read_varint(maps) != ok || maps != 3) return false;
    for (int type : {1, 4, 5}) {
        std::int32_t key{}, words{};
        if (body.read_varint(key) != ok || key != type || body.read_varint(words) != ok ||
            words != 37 || !body.advance(37 * 8)) return false;
    }
    WriteBuffer result;
    result.append(packet.payload, packet.length - body.remaining());
    std::int32_t size{};
    if (body.read_varint(size) != ok || size <= 0 || static_cast<std::size_t>(size) > body.remaining()) return false;
    Reader sections(body.current(), static_cast<std::size_t>(size));
    if (!body.advance(static_cast<std::size_t>(size)) || body.empty()) return false;
    WriteBuffer converted;
    converted.reserve(static_cast<std::size_t>(size));
    for (int i = 0; i < 24; ++i) {
        std::uint16_t nonempty{}, fluids{};
        Section blocks, biomes;
        if (sections.read_u16(nonempty) != ok || sections.read_u16(fluids) != ok ||
            nonempty > 4096 || fluids > nonempty || !blocks.read(sections, true) || !biomes.read(sections, false))
            return false;
        converted.append_u16(nonempty);
        converted.append_u16(fluids);
        if (!append_states(converted, blocks, *this) || !append_biomes(converted, biomes, biomes_)) return false;
    }
    if (!sections.empty()) return false;
    result.append_varint(static_cast<std::int32_t>(converted.size()));
    result.append(converted.data(), converted.size());
    // The source is the already validated 26.4 encoder output. Chest/spawner
    // payloads, light masks and the 26 light layers have the same wire form.
    result.append(body.current(), body.remaining());
    packet_append(out, clientbound_play(Release::v263, kPlayClientboundLevelChunkWithLight), result.raw());
    return true;
}

}  // namespace mc::net::modern778
