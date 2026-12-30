// Standalone C++20 check. Uses synthetic tables and source packets only.
#include "modern777_projection.h"
#include "modern778.h"
#include "modern778_world.h"

#include <array>
#include <bit>
#include <cassert>
#include <cstdio>
#include <vector>

namespace {
using namespace mc::net;
using namespace mc::net::modern778;
constexpr auto ok = CodecError::none;

WriteBuffer mapping() {
    WriteBuffer bytes;
    bytes.append("ASTR263\x01", 8);
    bytes.append_u16(35723);
    bytes.append_u16(67);
    for (int i = 0; i < 37840; ++i) {
        auto target = i == 8 || i > 10 ? Projection777::unavailable : static_cast<std::uint16_t>(i > 8 ? i + 2 : i);
        bytes.append_u16(target);
    }
    for (int i = 0; i < 68; ++i) {
        auto target = i == 67 ? Projection777::unavailable : static_cast<std::uint16_t>(i == 42 ? 41 : i);
        bytes.append_u16(target);
    }
    return bytes;
}

enum class Fault { none, block, direct, biome, truncated };

WriteBuffer source(Fault fault) {
    WriteBuffer sections;
    for (int sy = 0; sy < 24; ++sy) {
        sections.append_u16(4096);
        sections.append_u16(0);
        if (sy == 0) {
            sections.append_u8(16);
            for (int i = 0; i < 4096; ++i) {
                const auto id = static_cast<std::uint16_t>(fault == Fault::direct && i == 4033 ? 8 : 9 + i % 2);
                sections.append_u16(id);
            }
        } else if (sy == 1) {
            sections.append_u8(4);
            sections.append_varint(2);
            sections.append_varint(9);
            sections.append_varint(fault == Fault::block ? 8 : 10);
            for (int i = 0; i < 256; ++i) sections.append_i64(0x0101010101010101LL);
        } else {
            sections.append_u8(0);
            sections.append_varint(9);
        }
        if (sy <= 1) {
            // Two distinct local palettes. The second has nine sampled
            // entries and must switch to the 26.3 direct seven-bit format.
            sections.append_u8(4);
            sections.append_varint(10);
            for (int i = 0; i < 10; ++i) sections.append_varint(i == 9 && fault == Fault::biome ? 67 : i);
            for (int i = 0; i < 4096; i += 16) {
                std::uint64_t word = 0;
                for (int x = 0; x < 16; ++x) {
                    const int z = (i >> 4) & 15, y = i >> 8;
                    const int quart = (y / 4) * 16 + (z / 4) * 4 + x / 4;
                    const auto id = x % 4 == 2 && y % 4 == 2 && z % 4 == 2 ? quart % (sy == 0 ? 3 : 9) : 9;
                    word |= std::uint64_t(id) << (4 * x);
                }
                sections.append_i64(std::bit_cast<std::int64_t>(word));
            }
        } else {
            sections.append_u8(0);
            sections.append_varint(42);
        }
    }
    WriteBuffer chunk;
    chunk.append_i32(-1);
    chunk.append_i32(2);
    chunk.append_varint(3);
    for (const int key : {1, 4, 5}) {
        chunk.append_varint(key);
        chunk.append_varint(37);
        for (int i = 0; i < 37; ++i) chunk.append_i64(i);
    }
    chunk.append_varint(static_cast<std::int32_t>(sections.size()));
    chunk.append(sections.data(), sections.size() - (fault == Fault::truncated ? 1U : 0U));
    chunk.append_u16(0x5a77);  // Sentinels for opaque, prevalidated tail bytes.
    WriteBuffer packet;
    packet_append(packet, kPlayClientboundLevelChunkWithLight, chunk.raw());
    return packet;
}

int vint(Reader& data) {
    int value = -1;
    assert(data.read_varint(value) == ok);
    return value;
}

unsigned byte_value(Reader& data) {
    std::uint8_t value = 0;
    assert(data.read_u8(value) == ok);
    return value;
}

unsigned short_value(Reader& data) {
    std::uint16_t value = 0;
    assert(data.read_u16(value) == ok);
    return value;
}

void check_quarts(Reader& sections, unsigned count) {
    const auto width = byte_value(sections);
    assert(width == (count == 3 ? 2U : 7U));
    if (count == 3) {
        assert(vint(sections) == 3);
        for (int i = 0; i < 3; ++i) assert(vint(sections) == i);
    }
    for (unsigned i = 0; i < 64;) {
        std::int64_t word = 0;
        assert(sections.read_i64(word) == ok);
        auto bits = std::bit_cast<std::uint64_t>(word);
        for (unsigned j = 0; j < 64 / width && i < 64; ++i, ++j) {
            assert((bits & ((1U << width) - 1)) == i % count);
            bits >>= width;
        }
        assert(bits == 0);
    }
}

void verify(WriteBuffer& bytes) {
    Reader stream(bytes.raw());
    PacketView packet;
    assert(packet_next(stream, packet) == FrameStatus::ok && stream.empty() && packet.id == 0x2e);
    Reader body(packet.payload, packet.length);
    assert(body.advance(8) && vint(body) == 3);
    for (int key : {1, 4, 5}) {
        assert(vint(body) == key && vint(body) == 37);
        for (int i = 0; i < 37; ++i) {
            std::int64_t value = 0;
            assert(body.read_i64(value) == ok && value == i);
        }
    }
    const auto size = static_cast<std::size_t>(vint(body));
    assert(body.remaining() == size + 2);
    for (int sy = 0; sy < 24; ++sy) {
        assert(short_value(body) == 4096 && short_value(body) == 0);
        if (sy == 0) {
            assert(byte_value(body) == 16);
            for (unsigned i = 0; i < 4096; ++i) assert(short_value(body) == 11 + i % 2);
            check_quarts(body, 3);
        } else if (sy == 1) {
            assert(byte_value(body) == 4 && vint(body) == 2 && vint(body) == 11 && vint(body) == 12);
            for (int i = 0; i < 2048; ++i) assert(byte_value(body) == 1);
            check_quarts(body, 9);
        } else {
            assert(byte_value(body) == 0 && vint(body) == 11);
            assert(byte_value(body) == 0 && vint(body) == 41);
        }
    }
    assert(short_value(body) == 0x5a77 && body.empty());
}
}  // namespace

int main() {
    Projection777 projection;
    assert(biome_seed_777(123456789) == -5458710421630621949LL);
    assert(projection.display(0) < 0);
    auto table = mapping();
    assert(projection.load(table.raw()) && projection.display(0) == 0);
    assert(projection.display(-1) < 0 && projection.display(37840) < 0 && projection.display(8) < 0);
    WriteBuffer output;
    for (auto fault : {Fault::block, Fault::direct, Fault::biome, Fault::truncated}) {
        assert(!projection.append_chunk(output, source(fault).raw()) && output.size() == 0);
    }
    auto valid = source(Fault::none);
    assert(projection.append_chunk(output, valid.raw()));
    verify(output);
    table.raw()[13] = 1;  // Air must retain its ID.
    assert(!projection.load(table.raw()) && projection.display(0) < 0);
    output.clear();
    assert(!projection.append_chunk(output, valid.raw()) && output.size() == 0);
    table.raw().pop_back();
    assert(!projection.load(table.raw()));
    std::puts("PASS 26.3 projected palettes, quart samples, seed and fail-closed startup");
}
