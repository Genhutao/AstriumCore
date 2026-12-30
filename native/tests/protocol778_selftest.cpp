// Pass the pinned directory produced by generate_native778.py.
// Optional: the complete 774 recipe-book payload and a new output file
// for the separate 26.4 stock codec check.
#include "protocol_compat.h"

#include <array>
#include <bit>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <stdexcept>
#include <vector>

namespace {
using namespace mc::net;
using namespace mc::net::protocol_compat;
using Bytes = std::vector<std::uint8_t>;

void require(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

Bytes fields(std::initializer_list<int> values) {
    WriteBuffer data;
    for (int n : values) data.append_varint(n);
    return data.raw();
}

Bytes convert(Client& client, int source, const Bytes& input, int target) {
    WriteBuffer batch;
    packet_append(batch, source, input);
    auto size = batch.size();
    const auto* data = batch.data();
    std::string why;
    const auto copy = batch.raw();
    const bool pass = client.outgoing(data, size, why);
    require(copy == batch.raw(), "changed source batch");
    if (target < 0) {
        require(!pass && !why.empty() && data == batch.data() && size == batch.size(), "published invalid batch");
        return {};
    }
    if (!pass) throw std::runtime_error(why);
    Reader reader(data, size);
    PacketView view;
    require(packet_next(reader, view) == FrameStatus::ok && view.id == target && reader.empty(), "wrong frame");
    return Bytes(view.payload, view.payload + view.length);
}

void inbound(Client& client, int source, const Bytes& input, int target, const Bytes& expected = {}) {
    std::string error;
    for (std::size_t length = 0; length <= input.size(); ++length) {
        PacketView packet{source, input.data(), length};
        const bool passed = client.incoming(packet, error);
        if (target < 0 || length < input.size()) {
            require(!passed && !error.empty() && packet.id == source && packet.payload == input.data() &&
                    packet.length == length, "invalid incoming frame changed identity or was accepted");
            continue;
        }
        require(passed && packet.id == target && packet.length == expected.size() &&
                Bytes(packet.payload, packet.payload + packet.length) == expected, "wrong incoming PLAY translation");
    }
}

void masks(Client& client) {
    WriteBuffer old, expected;
    for (auto* output : {&old, &expected}) {
        output->append_varint(-5);
        output->append_varint(8);
    }
    for (int mask : {0x02000002, 0, 0x10001, 0x03ffffff}) {
        old.append_varint(mask == 0 ? 0 : 1);
        if (mask) old.append_i64(mask);
    }
    const Bytes bits{4, 2, 0, 0, 2, 0, 3, 1, 0, 1, 4, 255, 255, 255, 3};
    expected.append(bits.data(), bits.size());
    for (auto* output : {&old, &expected}) {
        output->append_varint(2);
        for (int i = 0; i < 2; ++i) {
            output->append_varint(2048);
            output->raw().insert(output->raw().end(), 2048, static_cast<std::uint8_t>(i + 1));
        }
        output->append_varint(0);
    }
    require(convert(client, 47, old.raw(), 50) == expected.raw(), "wrong BitSet or nibble order");
    old.raw().pop_back();
    convert(client, 47, old.raw(), -1);
    convert(client, 47, fields({0, 0, 2}), -1);
    convert(client, 47, fields({0, 0, 0, 0, 0, 0, 1, 0}), -1);
}

void terrain(Client& client, const Tables& tables) {
    WriteBuffer source, target;
    for (int i = 0; i < 24; ++i) {
        if (i == 0) {
            source.append_u16(2048);
            source.append_u8(15);
            target.append_u16(2048);
            target.append_u16(1024);
            target.append_u8(16);
            for (int word = 0; word < 1024; ++word) {
                // air, water, stone, cave_air
                source.append_i64((15091LL << 45) | (1LL << 30) | (86LL << 15));
                target.append_i64((19479LL << 48) | (1LL << 32) | (89LL << 16));
            }
        } else if (i == 1) {
            source.append_u16(2048);
            target.append_u16(2048);
            target.append_u16(2048);
            for (auto* buf : {&source, &target}) {
                buf->append_u8(4);
                buf->append_varint(2);
                buf->append_varint(0);
                buf->append_varint(buf == &source ? 102 : 105);
                for (int j = 0; j < 256; ++j) buf->append_i64(0x1010101010101010LL);
            }
        } else {
            source.append_i32(0);
            target.append_i32(0);
            target.append_u16(0);
        }
        if (i) {
            source.append_u8(0);
            source.append_varint(0);
            target.append_u8(0);
            target.append_varint(tables.client(Registry::biome, 0));
            continue;
        }
        source.append_u8(7);
        for (unsigned q = 0; q < 64;) {
            std::uint64_t word = 0;
            for (unsigned n = 0; n < 9 && q < 64; n++, q++) word |= std::uint64_t(q) << (n * 7);
            source.append_i64(std::bit_cast<std::int64_t>(word));
        }
        target.append_u8(6);
        target.append_varint(64);
        for (int q = 0; q < 64; ++q) target.append_varint(tables.client(Registry::biome, q));
        for (unsigned cell = 0; cell < 4096;) {
            std::uint64_t word = 0;
            for (unsigned n = 0; n < 10 && cell < 4096; n++, cell++) {
                const unsigned x = cell % 16, z = cell / 16 % 16, y = cell / 256;
                const unsigned quart = x / 4 + 4 * (z / 4 + 4 * (y / 4));
                word |= std::uint64_t(quart) << (6 * n);
            }
            target.append_i64(std::bit_cast<std::int64_t>(word));
        }
    }
    const auto chunk = [](const WriteBuffer& sections) {
        WriteBuffer body;
        body.append_i64(0);
        body.append_varint(0);
        body.append_varint(static_cast<int>(sections.size()));
        body.append(sections.data(), sections.size());
        body.raw().insert(body.raw().end(), 7, 0);  // entities + masks + light arrays
        return body.raw();
    };
    const auto result = convert(client, 44, chunk(source), 47);
    require(result == chunk(target), "incorrect direct/indirect palette, biome projection or fluid count");
    source.raw()[2] = 13;
    convert(client, 44, chunk(source), -1);
    source.raw()[2] = 15;
    source.raw().pop_back();
    convert(client, 44, chunk(source), -1);
}

void earlier(int protocol, const char* path, const char* recipes) {
    std::string error;
    const auto tables = Tables::open(protocol, path, error);
    if (!tables) throw std::runtime_error(error);
    for (int id = 0; id < 27946; ++id) {
        const int state = tables->backend(Registry::state, id);
        require(state >= 0 && tables->client(Registry::state, state) == id, "changed 1.21.6-8 state");
    }
    require(tables->backend(Registry::state, 27946) < 0 &&
            tables->client(Registry::item, 399) == 378 && tables->client(Registry::item, 400) < 0 &&
            tables->client(Registry::item, 1316) == (protocol == 771 ? -1 : 1256) &&
            tables->client(Registry::state, 8045) == 7016 && tables->client(Registry::state, 8051) < 0,
            "incorrect chain or patch-version mapping");
    Client client(tables);
    inbound(client, 55, fields({0,36,1,1190,0,0}), 55, fields({0,36,1,1240,0,0}));
    inbound(client, 22, {0}, -1);  // pre-773 debug request has no 774 equivalent
    convert(client, 94, fields({1,400,0,0}), -1);
    convert(client, 94, fields({1,1296,0,0}), -1);
    WriteBuffer position, expected;
    position.append_string("minecraft:overworld");
    for (auto* out : {&position, &expected}) {
        out->append_i64(0x123456789LL);
        out->append_i32(0x42b40000);
    }
    position.append_i32(0x41200000);
    require(convert(client, 95, position.raw(), 90) == expected.raw(), "default spawn position or yaw");
    position.raw().pop_back();
    convert(client, 95, position.raw(), -1);
    // LpVec3 encoded with exact unit axes [+1, 0, -1]. Vanilla casts
    // clamped speeds * 8000 to signed 16-bit values for the old packet.
    constexpr std::uint64_t packed = 1ULL | (32766ULL << 3) | (16383ULL << 18);
    WriteBuffer velocity;
    velocity.append_varint(2);
    velocity.append_u8(static_cast<std::uint8_t>(packed));
    velocity.append_u8(static_cast<std::uint8_t>(packed >> 8));
    velocity.append_i32(static_cast<int>(packed >> 16));
    require(convert(client, 99, velocity.raw(), 94) == Bytes{2,31,64,0,0,224,192}, "motion scaling");
    velocity.raw().pop_back();
    convert(client, 99, velocity.raw(), -1);
    WriteBuffer entity, old;
    for (auto* buf : {&entity, &old}) {
        buf->append_varint(12);
        buf->raw().insert(buf->raw().end(), 16, 7);
        buf->append_varint(buf == &entity ? 51 : 49);
        buf->raw().insert(buf->raw().end(), 24, 0);
        if (buf == &entity) buf->append_u8(0);
        buf->raw().insert(buf->raw().end(), {19, 29, 39});
        buf->append_varint(buf == &entity ? 8045 : 7016);
        if (buf == &old) buf->raw().insert(buf->raw().end(), 6, 0);
    }
    require(convert(client, 1, entity.raw(), 1) == old.raw(), "falling block, rotation or velocity");
    const auto packed_chunk = [](int state) {
        WriteBuffer sections, packet;
        for (int i = 0; i < 16; ++i) {
            sections.append_u16(4096);
            if (!i) {
                sections.append_u8(15);
                constexpr std::int64_t replicate = 1LL | (1LL << 15) | (1LL << 30) | (1LL << 45);
                for (int n = 0; n < 1024; ++n) sections.append_i64(state * replicate);
            } else {
                sections.append_u8(0);
                sections.append_varint(state);
            }
            sections.append_u8(0);
            sections.append_varint(0);
        }
        packet.append_i64(-8);
        packet.append_varint(0);
        packet.append_varint(static_cast<int>(sections.size()));
        packet.append(sections.data(), sections.size());
        packet.raw().insert(packet.raw().end(), 7, 0);
        return packet.raw();
    };
    require(convert(client, 44, packed_chunk(8045), 39) == packed_chunk(7016), "old 15-bit packed palette");
    convert(client, 44, packed_chunk(8051), -1);
    std::cout << protocol << " states=27946 velocity=ok direct=ok bounds=ok";
    if (recipes) {
        std::ifstream file(recipes, std::ios::binary);
        require(file.good(), "missing recipe fixture");
        const Bytes data(std::istreambuf_iterator<char>(file), {});
        const auto result = convert(client, 72, data, 67);
        Reader payload(result);
        std::int32_t count{};
        require(payload.read_varint(count) == CodecError::none && count > 0 && count < 1443, "recipe filtering");
        std::cout << " displays=" << count;
    }
    std::cout << '\n';
}

void test(const char* path, const char* recipes, const char* output) {
    std::string why;
    auto tables = Tables::open(778, path, why);
    if (!tables) throw std::runtime_error(why);
    require(tables->protocol() == 778 && std::string(tables->core()) == "26.4", "wrong version");
    const std::array base{1505,157,1838,104,77,40,50,43,1166,29671,49,25,35,115,8,57,65,139,66};
    unsigned paired = 0, rejected = 0;
    for (unsigned k = 0; k < base.size(); ++k) {
        const auto registry = static_cast<Registry>(k);
        for (int n = 0; n < base[k]; ++n) {
            const int id = tables->client(registry, n);
            if (id < 0) {
                require(registry != Registry::item && registry != Registry::biome && registry != Registry::state &&
                        registry != Registry::block, "missing world or item mapping");
                ++rejected;
            } else {
                require(tables->backend(registry, id) == n, "registry round trip");
                ++paired;
            }
        }
        require(tables->client(registry, -1) == -1 && tables->client(registry, base[k]) == -1,
                "out of bounds client ID");
    }
    require(tables->backend(Registry::item, 1277) == -1 && tables->backend(Registry::entity, 33) == -1 &&
            tables->backend(Registry::block_entity, 48) == -1 && tables->backend(Registry::component, 42) == -1,
            "new-only ID invented a 774 value");

    Client client(tables);
    inbound(client, 57, fields({0,36,1,1416,1,1,6,8,0,1,65,11}), 55, fields({0,36,1,1240,1,1,6,8,0,1,65,11}));
    inbound(client, 57, fields({0,36,1,1277,0,0}), -1);
    inbound(client, 57, fields({0,36,1,1416,0,1,42}), -1);
    inbound(client, 57, fields({0,36,1,1416,0,2,6,6}), -1);
    inbound(client, 18, fields({1,16,0,0,0,2,1,0,0,1,1277,1,0,0,0}), -1);
    inbound(client, 1, {45}, 25, {45,1,0});
    inbound(client, 46, {}, 60, {0});
    inbound(client, 26, {45,0,0,0}, 25, {45,2,0,0,0,0,0,0,0,0,0,0,0,0,0,0});
    Bytes ack(33, 0);
    ack.front() = 7;
    inbound(client, 0, ack, 0, {7});
    ack[1] = 0x7f;
    ack[2] = 0xf0;  // infinite X
    inbound(client, 0, ack, -1);
    require(convert(client, 51, {6,4,0,0,0,0,0,1}, 55) == Bytes{6,1,4,0,0,0,0,0} &&
            convert(client, 52, {6,4,0,0,0,0,0,3,2,1}, 56) == Bytes{6,1,4,0,0,0,0,0,3,2} &&
            convert(client, 54, {6,255,128,0}, 58) == Bytes{6,0,255,128}, "wrong VecDelta.Linear flags");
    convert(client, 51, {6,4,0,0,0,0,0,2}, -1);
    convert(client, 52, {6,4,0,0,0,0,0,3,2}, -1);
    terrain(client, *tables);
    masks(client);
    if (recipes) {
        require(!std::filesystem::exists(output), "output already exists");
        std::ifstream file(recipes, std::ios::binary);
        require(file.good(), "missing recipe fixture");
        const Bytes data(std::istreambuf_iterator<char>(file), {});
        const Bytes result = convert(client, 72, data, 76);
        std::int32_t count{};
        Reader payload(result);
        require(payload.read_varint(count) == CodecError::none && count == 1458, "lost recipe displays");
        std::ofstream destination(output, std::ios::binary);
        destination.write(reinterpret_cast<const char*>(result.data()), static_cast<std::streamsize>(result.size()));
        destination.close();
        require(destination.good(), "failed to write converted payload");
        std::cout << "recipe displays=" << count << " bytes=" << result.size() << '\n';
    }
    std::cout << "778 tables roundtrip=" << paired << " unsupported=" << rejected
              << " PLAY=ok terrain=ok light=ok bounds=ok\n";
}
}  // namespace

int main(int argc, char** argv) {
    try {
        if ((argc == 4 || argc == 5) && std::string_view(argv[1]) == "--early") {
            earlier(771, argv[2], argc == 5 ? argv[4] : nullptr);
            earlier(772, argv[3], argc == 5 ? argv[4] : nullptr);
            return 0;
        }
        require(argc == 2 || argc == 4, "expected tables [774-book 778-output]");
        test(argv[1], argc == 4 ? argv[2] : nullptr, argc == 4 ? argv[3] : nullptr);
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "protocol778_selftest: " << error.what() << '\n';
        return 1;
    }
}
