// Pass a freshly generated directory from tools/minecraft-versions/generate_native773.py.
// Compile with protocol_compat*.cpp, buffer.cpp, varint.cpp, packet.cpp and the
// existing sha256_bytes implementation in join_game.cpp (/Gy /link /OPT:REF).
#include "protocol_compat.h"
#include <array>
#include <cstdint>
#include <iostream>
#include <fstream>
#include <iterator>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using namespace mc::net;
using namespace mc::net::protocol_compat;
using Bytes = std::vector<std::uint8_t>;

void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

Bytes append(WriteBuffer prefix, std::initializer_list<int> values) {
    for (int n : values) prefix.append_varint(n);
    return prefix.raw();
}

void tests(const char* directory, const char* recipes) {
    std::string error;
    auto tables = Tables::open(773, directory, error);
    if (!tables) throw std::runtime_error(error);
    constexpr std::array sizes{1488, 153, 1771, 96, 76, 39, 49, 42};
    int total = 0;
    for (unsigned i = 0; i < sizes.size(); ++i) {
        const auto registry = static_cast<Registry>(i);
        for (int old = 0; old < sizes[i]; ++old) {
            const auto mapped = tables->backend(registry, old);
            require(mapped >= 0 && tables->client(registry, mapped) == old, "non-bijective mapping");
            ++total;
        }
        require(tables->backend(registry, -1) < 0 && tables->backend(registry, sizes[i]) < 0 &&
                tables->client(registry, -1) < 0, "out of range ID");
    }
    require(tables->client(Registry::item, 1296) == -1, "774 spear became another item");
    require(tables->client(Registry::item, 1331) == 1319 &&
            tables->backend(Registry::entity, 151) == 155 &&
            tables->client(Registry::sound, 1795) == 1744, "unverified numeric mapping");

    std::size_t full{};
    for (bool known : {false, true}) {
        WriteBuffer buffer;
        tables->append_known_packs(buffer);
        tables->append_configuration(buffer, known);
        Reader reader(buffer.data(), buffer.size());
        for (int i = 0; i < 23; ++i) {
            PacketView frame;
            require(packet_next(reader, frame) == FrameStatus::ok &&
                    frame.id == (!i ? 14 : i == 22 ? 13 : 7), "incorrect CONFIG sequence");
        }
        require(reader.empty(), "unexpected CONFIG tail");
        if (!known) full = buffer.size();
        else require(buffer.size() < full, "known pack selected full data");
    }

    Client client(tables);
    const auto serverbound = [&](int id, const Bytes& input, const Bytes& expected) {
        PacketView packet{id, input.data(), input.size()};
        require(client.incoming(packet, error) && Bytes(packet.payload, packet.payload + packet.length) == expected,
                "bad incoming translation");
        for (std::size_t n = 0; n < input.size(); ++n) {
            packet = {id, input.data(), n};
            require(!client.incoming(packet, error) && packet.payload == input.data() && packet.length == n,
                    "truncated input accepted or published");
        }
    };
    // Trident with custom name TAG_String("A") and lore component removed.
    serverbound(0x37, append({}, {0,36,1,1319,1,1,5,8,0,1,65,8}),
                      append({}, {0,36,1,1331,1,1,6,8,0,1,65,11}));
    serverbound(0x11, append({}, {1,16,0,20,0,0,1,0,20,1,1322,1,1,5,4,3,2,1,1,8,0}),
                      append({}, {1,16,0,20,0,0,1,0,20,1,1339,1,1,6,4,3,2,1,1,11,0}));
    for (const auto& data : {append({}, {0,36,1,1488,0,0}), append({}, {0,36,1,0,0,0}),
                             append({}, {0,36,1,1319,1,1,5,8,0,1,65,5}),
                             append({}, {0,36,1,1319,1,0,5,9,10,0,1,0,0}),
                             append({}, {0,36,1,1319,0,0,0})}) {
        PacketView packet{0x37, data.data(), data.size()};
        require(!client.incoming(packet, error), "invalid creative item accepted");
    }

    WriteBuffer native, expected;
    const auto pair = [&](int id, const Bytes& input, const Bytes& output) {
        packet_append(native, id, input);
        packet_append(expected, id, output);
    };
    // Metadata terminator is a single 0xff byte, not a VarInt.
    pair(0x2c, {1,2,3}, {1,2,3});
    pair(0x14, append({}, {1,16,0,20,1,1331,1,1,6,8,0,1,65,11}),
               append({}, {1,16,0,20,1,1319,1,1,5,8,0,1,65,8}));
    auto from = append({}, {4,8,7,3,1240,0,0});
    auto to = append({}, {4,8,7,3,1236,0,0});
    from.push_back(0xff);
    to.push_back(0xff);
    pair(0x61, from, to);
    pair(0x2c, {4,5,6}, {4,5,6});
    pair(0x73, append({}, {1796,1,2}), append({}, {1745,1,2}));
    pair(0x2c, {7,8,9}, {7,8,9});
    const auto original = native.raw();
    const std::uint8_t* ptr = native.data();
    auto size = native.size();
    require(client.outgoing(ptr, size, error) && Bytes(ptr, ptr + size) == expected.raw() &&
            native.raw() == original, "mixed batch conversion changed untouched frames");
    for (const auto& invalid : {append({}, {1,1296,0,0}), append({}, {1,1331,1,0,6,8,0,1})}) {
        WriteBuffer rejected;
        packet_append(rejected, 0x5e, invalid);
        ptr = rejected.data();
        size = rejected.size();
        require(!client.outgoing(ptr, size, error) && ptr == rejected.data() && size == rejected.size(),
                "lossy output published");
    }
    if (recipes) {
        std::ifstream file(recipes, std::ios::binary);
        require(file.good(), "missing recipe fixture");
        Bytes input(std::istreambuf_iterator<char>(file), {});
        WriteBuffer frames;
        packet_append(frames, 0x48, input);
        ptr = frames.data();
        size = frames.size();
        require(client.outgoing(ptr, size, error), "failed recipe display conversion");
        Reader stream(ptr, size);
        PacketView packet;
        require(packet_next(stream, packet) == FrameStatus::ok && packet.id == 0x48 && stream.empty(),
                "invalid translated recipe packet");
        Reader body(packet.payload, packet.length);
        std::int32_t count{};
        require(body.read_varint(count) == CodecError::none && count > 0, "empty recipe display list");
        std::cout << "recipe displays=" << count << '\n';
    }
    std::cout << "773 tables roundtrip=" << total << " CONFIG=2 typed-packets=ok bounds=ok\n";
}
}  // namespace

int main(int argc, char** argv) {
    try {
        require(argc == 2 || argc == 3, "expected generated tables directory and optional 774 recipe payload");
        tests(argv[1], argc == 3 ? argv[2] : nullptr);
        return 0;
    } catch (const std::exception& error) {
        std::cerr << "protocol773_selftest: " << error.what() << '\n';
        return 1;
    }
}
