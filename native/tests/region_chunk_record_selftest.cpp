#include "anvil.h"

#include <array>
#include <cstdint>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

namespace fs = std::filesystem;

void check(bool ok, const char* why) {
    if (!ok) {
        std::cerr << why << '\n';
        std::exit(1);
    }
}

std::uint32_t be32(const unsigned char* p) {
    return (std::uint32_t{p[0]} << 24) | (std::uint32_t{p[1]} << 16) |
           (std::uint32_t{p[2]} << 8) | std::uint32_t{p[3]};
}

struct Blocks {
    std::uint64_t hash = 0;
    std::size_t count = 0;
    void mix(std::uint32_t n) { hash = hash * 1099511628211ULL + n; }
    bool operator==(const Blocks&) const = default;
};

void visit(void* opaque, int x, int y, int z, std::uint32_t id,
           const char* const* keys, const char* const* vals, std::uint32_t n_props) {
    auto& blocks = *static_cast<Blocks*>(opaque);
    ++blocks.count;
    for (auto coord : {x, y, z}) blocks.mix(static_cast<std::uint32_t>(coord));
    blocks.mix(id);
    blocks.mix(n_props);
    for (std::uint32_t i = 0; i < n_props; ++i) {
        for (const auto* text : {keys[i], vals[i]}) {
            while (*text) blocks.mix(static_cast<unsigned char>(*text++));
            blocks.mix(0);
        }
    }
}

int main(int argc, char** argv) {
    check(argc == 3, "usage: region_chunk_record_selftest SOURCE_REGION NEW_DIRECTORY");
    const fs::path root = argv[2];
    check(fs::create_directory(root), "fixture directory already exists");
    const auto path = root / "r.0.0.mca";
    const auto temp = root / "replacement.mca";
    std::ifstream source(argv[1], std::ios::binary);
    std::array<unsigned char, 4> loc{};
    check(static_cast<bool>(source.read(reinterpret_cast<char*>(loc.data()), 4)), "source location");
    const auto entry = be32(loc.data());
    check((entry >> 8) >= 2 && (entry & 255U) > 0, "source chunk 0,0 required");
    std::vector<char> bytes((entry & 255U) * 4096U);
    source.seekg(static_cast<std::streamoff>(entry >> 8) * 4096);
    check(static_cast<bool>(source.read(bytes.data(), static_cast<std::streamsize>(bytes.size()))), "source record");
    check(fs::copy_file(argv[1], path), "copy source region");
    const auto dir = root.string();
    mc_anvil_stats stats{};
    Blocks expected;
    check(mc::anvil::visit_chunk(dir.c_str(), 0, 0, visit, &expected, &stats, nullptr, nullptr) == 0 &&
          stats.chunks_read == 1 && expected.count > 0, "cached chunk decode");

    auto replace = [&](std::uint32_t sector, bool corrupt) {
        std::ofstream out(temp, std::ios::binary);
        const std::array<char, 4> location = {static_cast<char>(sector >> 16),
            static_cast<char>(sector >> 8), static_cast<char>(sector), static_cast<char>(entry & 255U)};
        out.write(location.data(), 4);
        out.seekp(36LL * 1024 * 1024);
        if (corrupt) {
            const std::array<char, 4> impossible = {0x7f, 0, 0, 0};
            out.write(impossible.data(), 4);
            out.write(bytes.data() + 4, static_cast<std::streamsize>(bytes.size() - 4));
        } else {
            out.write(bytes.data(), static_cast<std::streamsize>(bytes.size()));
        }
        out.close();
        check(static_cast<bool>(out), "write large sparse-shaped test region");
        if (fs::exists(path)) {
            fs::last_write_time(temp, fs::last_write_time(path));
            fs::remove(path);
        }
        fs::rename(temp, path);
        mc::anvil::invalidate_region_cache();
    };
    constexpr std::uint32_t sector = 36U * 1024U * 1024U / 4096U;
    replace(sector, false);
    for (int i = 0; i < 16; ++i) {
        Blocks actual;
        check(mc::anvil::visit_chunk(dir.c_str(), 0, 0, visit, &actual, &stats, nullptr, nullptr) == 0 &&
              stats.chunks_read == 1 && actual == expected, "oversized decoder output mismatch");
    }
    Blocks empty;
    check(mc::anvil::visit_chunk(dir.c_str(), 1, 0, visit, &empty, &stats, nullptr, nullptr) == 0 &&
          stats.chunks_read == 0 && empty.count == 0, "empty oversized slot must stay empty");
    replace(sector, true);
    check(mc::anvil::visit_chunk(dir.c_str(), 0, 0, visit, &empty, &stats, nullptr, nullptr) != 0 &&
          std::string(stats.error) == "chunk payload out of range" && empty.count == 0, "malformed payload length must fail");
    replace(sector + 1024, false);
    check(mc::anvil::visit_chunk(dir.c_str(), 0, 0, visit, &empty, &stats, nullptr, nullptr) != 0 &&
          std::string(stats.error) == "invalid chunk sector allocation" && empty.count == 0, "out-of-file sector must fail");
    replace(sector, false);
    Blocks recovered;
    check(mc::anvil::visit_chunk(dir.c_str(), 0, 0, visit, &recovered, &stats, nullptr, nullptr) == 0 &&
          recovered == expected, "replacement did not recover");
    std::cout << "PASS large-region record parity, empty slot, malformed lengths and replacement recovery; "
              << expected.count << " block callbacks, payload "
              << be32(reinterpret_cast<const unsigned char*>(bytes.data())) << " bytes\n";
}
