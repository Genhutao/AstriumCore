#include "modern778_world.h"

#include <array>
#include <charconv>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string_view>

namespace {

using mc::net::WriteBuffer;
using namespace mc::net::modern778;

void check(bool condition, std::string_view error, std::string_view detail = {}) {
    if (condition) return;
    std::cerr << error << ' ' << detail << '\n';
    std::exit(1);
}

std::int32_t number(std::string_view text) {
    std::int32_t value = -1;
    const auto result = std::from_chars(text.data(), text.data() + text.size(), value);
    check(result.ec == std::errc{} && result.ptr == text.data() + text.size() && value >= 0,
          "invalid test wire ID", text);
    return value;
}

}  // namespace

int main(int argc, char** argv) {
    check(argc == 10, "usage: selftest world output bad-region-directory oversized-region-directory air bedrock dirt grass plains");
    const std::filesystem::path world_path(argv[1]);
    const SavedChunkWireIds ids{number(argv[5]), number(argv[6]), number(argv[7]), number(argv[8]), number(argv[9])};
    std::string why;
    SavedWorld world;
    check(read_saved_world(world_path, world, why), "read metadata", why);
    check(world.seed == 1234567890 && world.spawn_x == 0 && world.spawn_y == -59 && world.spawn_z == 0 &&
              world.yaw == 0 && world.pitch == 0,
          "unexpected spawn metadata");
    check(world.region_directory == world_path / "dimensions/minecraft/overworld/region", "saved Overworld path");
    check(!read_saved_world(world_path / "dimensions/minecraft/overworld", world, why) && !why.empty() &&
              world.seed == 1234567890,
          "failed metadata read preserves output");

    WriteBuffer spawn;
    check(append_saved_chunk(spawn, world, 0, 0, ids, why) == SavedChunkStatus::ok && why.empty(),
          "encode spawn chunk", why);
    const auto first = spawn.raw();
    check(!first.empty(), "spawn frame is empty");
    std::ofstream output(argv[2], std::ios::binary);
    check(static_cast<bool>(output.write(reinterpret_cast<const char*>(spawn.data()),
                                         static_cast<std::streamsize>(spawn.size()))),
          "write test frame");

    constexpr int first_saved = -7;
    constexpr int last_saved = 5;
    WriteBuffer frame;
    for (auto z = first_saved; z <= last_saved; ++z) {
        for (auto x = first_saved; x <= last_saved; ++x) {
            frame.clear();
            check(append_saved_chunk(frame, world, x, z, ids, why) == SavedChunkStatus::ok && !frame.empty(),
                  "encode fully saved chunk", why);
        }
    }
    for (const auto& [x, z] : std::array{std::pair{6, 0}, std::pair{31, 31}, std::pair{-33, -33}}) {
        check(append_saved_chunk(spawn, world, x, z, ids, why) == SavedChunkStatus::missing && !why.empty(),
              "non-full, vacant, or missing saved chunk must be unavailable", why);
    }
    check(append_saved_chunk(spawn, world, 0, 0, SavedChunkWireIds{}, why) == SavedChunkStatus::error,
          "missing wire IDs must fail");
    auto altered = world;
    altered.region_directory = argv[3];
    check(append_saved_chunk(spawn, altered, 0, 0, ids, why) == SavedChunkStatus::error && !why.empty(),
          "corrupt region must fail", why);
    check(append_saved_chunk(spawn, altered, 32, 0, ids, why) == SavedChunkStatus::unsupported && !why.empty(),
          "modified saved light must fail", why);
    check(spawn.raw() == first, "unavailable or invalid chunks appended bytes");

    auto oversized = world;
    oversized.region_directory = argv[4];
    frame.clear();
    check(append_saved_chunk(frame, oversized, 0, 0, ids, why) == SavedChunkStatus::ok && why.empty() &&
              frame.raw() == first,
          "oversized region record must encode identically", why);
    check(append_saved_chunk(frame, oversized, 1, 0, ids, why) == SavedChunkStatus::missing &&
              !why.empty() && frame.raw() == first,
          "vacant oversized region record must leave output unchanged", why);
    std::cout << "26.4 metadata, 169 saved chunks, absent/malformed records and 36 MiB region read verified\n";
}
