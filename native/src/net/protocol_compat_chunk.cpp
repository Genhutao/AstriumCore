#include "protocol_compat.h"

#include <algorithm>
#include <array>
#include <bit>

namespace mc::net::protocol_compat {
namespace {
constexpr auto ok = CodecError::none;
constexpr unsigned kCells = 4096;
constexpr unsigned kQuarts = 64;

// Through 1.21.4 the length in longs is present even for the empty data
// array of a single-valued palette. Entries never straddle a word.
void word_count(WriteBuffer& out, const Tables& tables, unsigned width, unsigned entries) {
    if (!tables.format().counted_palettes()) return;
    const unsigned per = width == 0 ? 1 : 64U / width;
    out.append_varint(width ? static_cast<int>((entries + per - 1) / per) : 0);
}

// The source palettes have already been decoded from the writable 774
// store. Direct palettes contain four IDs per word in both layouts:
// 15-bit IDs through 26.2 and 16-bit IDs in 26.3 and 26.4.
bool blocks(Reader& in, WriteBuffer& out, const Tables& tables) {
    std::uint16_t count{};
    std::uint8_t width{};
    if (in.read_u16(count) != ok || count > kCells || in.read_u8(width) != ok ||
        (width != 0 && (width < 4 || (width > 8 && width != 15)))) return false;
    std::array<std::uint16_t, 256> ids{};
    std::array<std::uint8_t, 256> flags{};
    const bool fluid_counter = tables.format().modern();
    std::int32_t size = 1;
    if (width == 15) {
        size = 0;
    } else if (width && (in.read_varint(size) != ok || size < 2 || size > (1 << width))) {
        return false;
    }
    for (int i = 0; i < size; ++i) {
        std::int32_t value{};
        if (in.read_varint(value) != ok) return false;
        const int id = tables.client(Registry::state, value);
        if (id < 0) return false;
        const int state = fluid_counter ? tables.flags(id) : 0;
        if (state < 0) return false;
        ids[i] = static_cast<std::uint16_t>(id);
        flags[i] = static_cast<std::uint8_t>(state);
    }
    if (width == 0) {
        if (tables.format().split_chunk_light()) {
            // 1.17 omits empty sections via its BitSet and has no zero-bit
            // singleton. Preserve even a nonstandard air type as real data.
            if (ids[0] == 0) return count == 0;
            out.append_u16(count);
            out.append_u8(4);
            out.append_varint(1);
            out.append_varint(ids[0]);
            word_count(out, tables, 4, kCells);
            out.raw().resize(out.size() + kCells / 2, 0);
            return true;
        }
        if (fluid_counter) {
            out.append_u16((flags[0] & 1U) ? 0 : kCells);
            out.append_u16((flags[0] & 2U) ? kCells : 0);
        } else out.append_u16(count);
        out.append_u8(0);
        out.append_varint(ids[0]);
        word_count(out, tables, 0, kCells);
        return true;
    }
    const auto start = out.size();
    // The 1.21.x wire carries only the backend's nonempty count. Every
    // mapped state, including chain -> iron_chain, has the same occupancy.
    if (fluid_counter) out.append_i32(0);
    else out.append_u16(count);
    const auto target = static_cast<std::uint8_t>(width == 15 && tables.format().since_26_3() ? 16 : width);
    out.append_u8(target);
    if (size > 0) {
        out.append_varint(size);
        for (int i = 0; i < size; ++i) out.append_varint(ids[i]);
    }
    word_count(out, tables, target, kCells);
    const auto* words = in.current();
    const auto before = in.position();
    const unsigned per_word = 64U / width;
    const auto mask = (1U << width) - 1U;
    unsigned solid = 0, fluid = 0;
    for (unsigned cell = 0; cell < kCells;) {
        std::int64_t raw{};
        if (in.read_i64(raw) != ok) return false;
        auto packed = static_cast<std::uint64_t>(raw);
        std::uint64_t converted{};
        for (unsigned j = 0; j < per_word && cell < kCells; ++j, ++cell, packed >>= width) {
            const unsigned index = static_cast<unsigned>(packed & mask);
            unsigned state{};
            if (width == 15) {
                const int id = tables.client(Registry::state, static_cast<int>(index));
                if (id < 0) return false;
                const int properties = fluid_counter ? tables.flags(id) : 0;
                if (properties < 0 || id >= (1 << target)) return false;
                state = static_cast<unsigned>(properties);
                converted |= static_cast<std::uint64_t>(id) << (target * j);
            } else {
                if (index >= static_cast<unsigned>(size)) return false;
                state = flags[index];
            }
            solid += (state & 1U) == 0;
            fluid += (state & 2U) != 0;
        }
        if (width == 15) out.append_i64(std::bit_cast<std::int64_t>(converted));
    }
    if (width != 15) out.append(words, in.position() - before);
    if (!fluid_counter) return true;
    auto& result = out.raw();
    result[start] = static_cast<std::uint8_t>(solid >> 8U);
    result[start + 1] = static_cast<std::uint8_t>(solid);
    result[start + 2] = static_cast<std::uint8_t>(fluid >> 8U);
    result[start + 3] = static_cast<std::uint8_t>(fluid);
    return true;
}

// 1.21.11 through 26.3 store one biome per 4x4x4 cube. 26.4 wants one per
// block. Preserve the source sample throughout that cube, without
// interpolating invented states or writing anything back to the store.
bool biomes(Reader& in, WriteBuffer& out, const Tables& tables) {
    std::uint8_t width{};
    if (in.read_u8(width) != ok || (width > 3 && width != 7)) return false;
    std::int32_t size = 1;
    if (width == 7) size = 0;
    else if (width && (in.read_varint(size) != ok || size < 2 || size > (1 << width))) return false;
    std::array<int, 8> palette{};
    for (int i = 0; i < size; ++i) {
        std::int32_t id{};
        if (in.read_varint(id) != ok) return false;
        palette[i] = tables.client(Registry::biome, id);
        if (palette[i] < 0) return false;
    }
    if (!width) {
        if (tables.format().split_chunk_light()) {
            for (unsigned i = 0; i < kQuarts; ++i) {
                if (tables.format().early_1_16()) out.append_i32(palette[0]);
                else out.append_varint(palette[0]);
            }
            return true;
        }
        out.append_u8(0);
        out.append_varint(palette[0]);
        word_count(out, tables, 0, kQuarts);
        return true;
    }
    std::array<std::uint8_t, kQuarts> values{}, entries{};
    std::array<std::uint8_t, 68> inverse{};
    unsigned unique = 0;
    const unsigned per_word = 64U / width;
    for (unsigned cell = 0; cell < kQuarts;) {
        std::int64_t raw{};
        if (in.read_i64(raw) != ok) return false;
        auto packed = static_cast<std::uint64_t>(raw);
        for (unsigned j = 0; j < per_word && cell < kQuarts; ++j, ++cell, packed >>= width) {
            const auto index = static_cast<unsigned>(packed & ((1U << width) - 1U));
            if (width != 7 && index >= static_cast<unsigned>(size)) return false;
            const auto id = width == 7 ? tables.client(Registry::biome, static_cast<int>(index)) : palette[index];
            if (tables.format().split_chunk_light()) {
                if (id < 0 || id > 175) return false;
                if (tables.format().early_1_16()) out.append_i32(id);
                else out.append_varint(id);
                continue;
            }
            if (id < 0 || static_cast<unsigned>(id) >= inverse.size()) return false;
            if (!inverse[id]) {
                entries[unique++] = static_cast<std::uint8_t>(id);
                inverse[id] = static_cast<std::uint8_t>(unique);
            }
            values[cell] = static_cast<std::uint8_t>(inverse[id] - 1U);
        }
    }
    if (tables.format().split_chunk_light()) return true;
    const bool per_block = tables.format().block_biomes();
    const bool direct = !per_block && unique > 8;
    const unsigned target = direct ? tables.format().direct_biome_bits() : std::bit_width(unique - 1U);
    out.append_u8(static_cast<std::uint8_t>(target));
    if (!direct) {
        if (target) out.append_varint(static_cast<int>(unique));
        for (unsigned i = 0; i < unique; ++i) out.append_varint(entries[i]);
    }
    const auto samples = per_block ? kCells : kQuarts;
    word_count(out, tables, target, samples);
    if (target == 0) return true;
    for (unsigned cell = 0; cell < samples;) {
        std::uint64_t word{};
        for (unsigned j = 0; j < 64U / target && cell < samples; ++j, ++cell) {
            const auto quart = per_block
                ? ((cell >> 6U) & 48U) | ((cell >> 4U) & 12U) | ((cell >> 2U) & 3U) : cell;
            const auto value = direct ? entries[values[quart]] : values[quart];
            word |= static_cast<std::uint64_t>(value) << (j * target);
        }
        out.append_i64(std::bit_cast<std::int64_t>(word));
    }
    return true;
}

bool sections(Reader& input, WriteBuffer& out, const Tables& tables, bool include_blocks,
              const WriteBuffer* heights = nullptr, unsigned* section_count = nullptr) {
    std::int32_t length{};
    if (input.read_varint(length) != ok || length <= 0 ||
        static_cast<std::size_t>(length) > input.remaining()) return false;
    Reader in(input.current(), static_cast<std::size_t>(length));
    if (!input.advance(static_cast<std::size_t>(length))) return false;
    WriteBuffer body;
    body.reserve(static_cast<std::size_t>(length));
    WriteBuffer biome_ids;
    unsigned count = 0;
    unsigned mask = 0;
    if (tables.format().split_chunk_light() && (!heights || !include_blocks)) return false;
    while (!in.empty()) {
        const auto before = body.size();
        if (count >= 24 || (include_blocks && !blocks(in, body, tables))) return false;
        if (heights && body.size() != before) mask |= 1U << count;
        if (!biomes(in, heights ? biome_ids : body, tables)) return false;
        ++count;
    }
    if (heights) {
        if (tables.format().classic_world()) {
            if (count != 16) return false;
            out.append_u8(1);  // full chunk, biome array present
            if (tables.format().early_1_16()) out.append_u8(1);  // discard old chunk data
            out.append_varint(static_cast<int>(mask));
        } else {
            out.append_varint(mask ? 1 : 0);
            if (mask) out.append_i64(mask);
        }
        out.append(heights->data(), heights->size());
        if (!tables.format().early_1_16()) out.append_varint(static_cast<int>(count * kQuarts));
        else if (biome_ids.size() != 1024U * 4U) return false;
        out.append(biome_ids.data(), biome_ids.size());
    }
    if ((count != 16 && count != 24) || body.size() + out.size() + 5 > kMaxPacketLength) return false;
    out.append_varint(static_cast<int>(body.size()));
    if (!body.empty()) out.append(body.data(), body.size());
    if (section_count) *section_count = count;
    return true;
}
}  // namespace

bool Tables::append_chunk_sections(Reader& input, WriteBuffer& out, unsigned* section_count) const {
    constexpr std::array<std::string_view, 6> keys{
        "WORLD_SURFACE_WG", "WORLD_SURFACE", "OCEAN_FLOOR_WG",
        "OCEAN_FLOOR", "MOTION_BLOCKING", "MOTION_BLOCKING_NO_LEAVES"};
    const bool nbt_heights = format().counted_palettes();
    const bool separate = format().split_chunk_light();
    WriteBuffer old_heights;
    auto& target = separate ? old_heights : out;
    const auto* start = input.current();
    const auto offset = input.position();
    std::int32_t maps{};
    if (!input.advance(8) || input.read_varint(maps) != ok || maps < 0 || maps > 6) return false;
    if (nbt_heights) {
        out.append(start, 8);
        target.append_u8(10);
        if (format().named_nbt()) target.append_u16(0);  // empty root name through 1.20.1
    }
    unsigned seen = 0;
    for (int i = 0; i < maps; ++i) {
        std::int32_t type{}, size{};
        if (input.read_varint(type) != ok || type < 0 || type > 5 || (seen & (1U << type)) ||
            input.read_varint(size) != ok || size < 0 || size > 64) return false;
        const auto* values = input.current();
        const auto bytes = static_cast<unsigned>(size) * 8U;
        if (!input.advance(bytes)) return false;
        if (nbt_heights) {
            const auto key = keys[static_cast<unsigned>(type)];
            target.append_u8(12); // TAG_Long_Array
            target.append_u16(static_cast<std::uint16_t>(key.size()));
            target.append(reinterpret_cast<const std::uint8_t*>(key.data()), key.size());
            target.append_i32(size);
            if (bytes) target.append(values, bytes);
        }
        seen |= 1U << type;
    }
    if (nbt_heights) target.append_u8(0);
    else out.append(start, input.position() - offset);
    return sections(input, out, *this, true, separate ? &old_heights : nullptr, section_count);
}

bool Tables::append_biomes(Reader& input, WriteBuffer& out) const {
    std::int32_t count{};
    if (input.read_varint(count) != ok || count < 0 || count > 1024) return false;
    out.append_varint(count);
    for (int i = 0; i < count; ++i) {
        std::int64_t pos{};
        if (input.read_i64(pos) != ok) return false;
        out.append_i64(pos);
        if (!sections(input, out, *this, false)) return false;
    }
    return input.empty();
}

}  // namespace mc::net::protocol_compat
