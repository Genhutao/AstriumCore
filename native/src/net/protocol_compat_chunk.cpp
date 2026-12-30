#include "protocol_compat.h"

#include <algorithm>
#include <array>
#include <bit>

namespace mc::net::protocol_compat {
namespace {
constexpr auto ok = CodecError::none;
constexpr unsigned kCells = 4096;
constexpr unsigned kQuarts = 64;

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
        if (fluid_counter) {
            out.append_u16((flags[0] & 1U) ? 0 : kCells);
            out.append_u16((flags[0] & 2U) ? kCells : 0);
        } else out.append_u16(count);
        out.append_u8(0);
        out.append_varint(ids[0]);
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
        out.append_u8(0);
        out.append_varint(palette[0]);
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
            if (id < 0 || static_cast<unsigned>(id) >= inverse.size()) return false;
            if (!inverse[id]) {
                entries[unique++] = static_cast<std::uint8_t>(id);
                inverse[id] = static_cast<std::uint8_t>(unique);
            }
            values[cell] = static_cast<std::uint8_t>(inverse[id] - 1U);
        }
    }
    const bool per_block = tables.format().block_biomes();
    const bool direct = !per_block && unique > 8;
    const unsigned target = direct ? 7U : std::bit_width(unique - 1U);
    out.append_u8(static_cast<std::uint8_t>(target));
    if (!direct) {
        if (target) out.append_varint(static_cast<int>(unique));
        for (unsigned i = 0; i < unique; ++i) out.append_varint(entries[i]);
    }
    if (target == 0) return true;
    const auto samples = per_block ? kCells : kQuarts;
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

bool sections(Reader& input, WriteBuffer& out, const Tables& tables, bool include_blocks) {
    std::int32_t length{};
    if (input.read_varint(length) != ok || length <= 0 ||
        static_cast<std::size_t>(length) > input.remaining()) return false;
    Reader in(input.current(), static_cast<std::size_t>(length));
    if (!input.advance(static_cast<std::size_t>(length))) return false;
    WriteBuffer body;
    body.reserve(static_cast<std::size_t>(length));
    int count = 0;
    while (!in.empty()) {
        if (++count > 24 || (include_blocks && !blocks(in, body, tables)) || !biomes(in, body, tables)) return false;
    }
    if ((count != 16 && count != 24) || body.size() + out.size() + 5 > kMaxPacketLength) return false;
    out.append_varint(static_cast<int>(body.size()));
    out.append(body.data(), body.size());
    return true;
}
}  // namespace

bool Tables::append_chunk_sections(Reader& input, WriteBuffer& out) const {
    const auto* start = input.current();
    const auto offset = input.position();
    std::int32_t maps{};
    if (!input.advance(8) || input.read_varint(maps) != ok || maps < 0 || maps > 6) return false;
    unsigned seen = 0;
    for (int i = 0; i < maps; ++i) {
        std::int32_t type{}, size{};
        if (input.read_varint(type) != ok || type < 0 || type > 5 || (seen & (1U << type)) ||
            input.read_varint(size) != ok || size < 0 || size > 64 ||
            !input.advance(static_cast<unsigned>(size) * 8U)) return false;
        seen |= 1U << type;
    }
    out.append(start, input.position() - offset);
    return sections(input, out, *this, true);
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
