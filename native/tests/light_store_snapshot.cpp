// Offline store-boundary regression and I/O benchmark. Build against
// mcchajian_bridge.lib (MSVC with /utf-8) or mcchajian_bridge.so (Linux),
// including native/src/bridge, native/src/world and native/include. Run with the bridge
// available on PATH/LD_LIBRARY_PATH and the fixture world region path as argv[1].
#include "anvil.h"
#include "store.h"
#include "worldsave.h"
#include "mcchajian/registry/api.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <memory>
#include <stdexcept>
#include <vector>

#ifdef _WIN32
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#endif

namespace {
namespace fs = std::filesystem;
using Clock = std::chrono::steady_clock;
using mc::store_detail::LightChunkSnapshot;
using mc::store_detail::snapshot_light_chunk;
using Store = std::unique_ptr<mc_chunk_store, decltype(&mc_store_destroy)>;

void require(bool condition, const char* message) {
    if (!condition) throw std::runtime_error(message);
}

struct TemporaryDirectory {
    fs::path path = fs::temp_directory_path() /
        ("astrium-light-snapshot-" + std::to_string(Clock::now().time_since_epoch().count()));
    TemporaryDirectory() { require(fs::create_directory(path), "create scratch directory"); }
    ~TemporaryDirectory() { std::error_code ignored; fs::remove_all(path, ignored); }
};

Store open_store(const std::string& path, int x, int z, int width, mc_store_stats* stats = nullptr) {
    Store store(mc_store_create(), mc_store_destroy);
    require(store && mc_store_load_region(store.get(), path.c_str(), x, z, x + width, z + width, stats) == 0,
            "load store");
    return store;
}

std::uint16_t state(const char* name) {
    const auto id = mc_reg_block_default_state(mc_reg_find_block(name));
    require(id != 0 && id <= 65535, "test block state lookup");
    return static_cast<std::uint16_t>(id);
}

void write_block_chunk(const std::string& path, int x, int z, std::uint16_t value) {
    // Local (15,-47,12), section 1. Keep all other sections air.
    std::vector<std::uint16_t> states(24 * 4096);
    states[4096 + 256 + 12 * 16 + 15] = value;
    mc_ws_stats stats{};
    require(mc_world_save_new_chunk(path.c_str(), x, z, states.data(), states.size(), MC_WS_COMPRESS_ZLIB,
                                    MC_WS_DEFAULT_DATA_VERSION, 1, &stats) == MC_WS_OK,
            stats.error);
}

std::uint16_t sample(const LightChunkSnapshot& snapshot) {
    require(snapshot.section(1) != nullptr, "nonempty section 1");
    return snapshot.section(1)[256 + 12 * 16 + 15];
}

void verify_sources(const fs::path& dir, const std::string& fixture) {
    fs::create_directory(dir);
    const auto path = dir.string();
    const auto light = state("glowstone");
    const auto stone = state("stone");
    write_block_chunk(path, -1, 0, light);
    require(mc_world_save_new_chunk(path.c_str(), -1, 1, nullptr, 0, MC_WS_COMPRESS_ZLIB,
                                    MC_WS_DEFAULT_DATA_VERSION, 1, nullptr) == MC_WS_OK,
            "write saved all-air chunk");
    {
        std::ofstream corrupt(dir / "r.1.0.mca", std::ios::binary);
        corrupt << "truncated";
        require(static_cast<bool>(corrupt), "write corrupt test region");
    }

    const auto store = open_store(path, 0, 0, 1);
    auto* s = store.get();
    char error[256]{};
    LightChunkSnapshot cold, warm, empty;
    const auto before_hash = mc_store_hash(s);
    mc_world_dirty_clear();
    require(snapshot_light_chunk(s, -1, 0, cold) == MC_STORE_CHUNK_LOADED &&
            !cold.resident() && sample(cold) == light, "cold saved source");
    require(snapshot_light_chunk(s, -1, 1, empty) == MC_STORE_CHUNK_LOADED && !empty.resident(),
            "saved all-air source is present");
    for (int i = 0; i < 24; ++i) require(empty.section(i) == nullptr, "all-air section omitted");
    require(snapshot_light_chunk(s, -2, 0, empty, error, sizeof(error)) == MC_STORE_CHUNK_MISSING &&
            error[0] == '\0', "empty location slot is missing");
    require(snapshot_light_chunk(s, 1, 0, empty) == MC_STORE_CHUNK_MISSING, "region file absent");
    require(snapshot_light_chunk(s, 32, 0, empty, error, sizeof(error)) == MC_STORE_CHUNK_ERROR &&
            error[0] != '\0' && empty.section(1) == nullptr, "corrupt region reports error");
    require(!mc_store_has_chunk(s, -1, 0) && !mc_store_has_chunk(s, -1, 1) &&
            before_hash == mc_store_hash(s) && mc_world_dirty_count() == 0,
            "snapshots leave resident terrain and dirty state untouched");

    write_block_chunk(path, -1, 0, stone);
    require(snapshot_light_chunk(s, -1, 0, warm) == MC_STORE_CHUNK_LOADED &&
            sample(warm) == stone && sample(cold) == light, "worldsave refresh and independent ownership");
    require(mc_store_load_chunk(s, -1, 0, error, sizeof(error)) == MC_STORE_CHUNK_LOADED, error);
    require(mc_store_apply_silent(s, -1, -47, 12, light) == 1, "mutate resident terrain");
    require(snapshot_light_chunk(s, -1, 0, warm) == MC_STORE_CHUNK_LOADED && warm.resident() &&
            sample(warm) == light && warm.section(1) == mc_store_section_ptr(s, -1, 0, 1),
            "resident live states take priority over disk and use the original section");
    require(snapshot_light_chunk(s, 1, 0, warm) == MC_STORE_CHUNK_MISSING &&
            !warm.resident() && warm.section(1) == nullptr, "reused snapshot clears prior state");

    const auto flat = open_store(fixture, 10, 10, 1);
    mc_world_dirty_clear();
    require(snapshot_light_chunk(flat.get(), 0, 6, empty) == MC_STORE_CHUNK_LOADED &&
            !empty.resident() && empty.section(0) == nullptr,
            "saved flat precursor remains a read-only all-air view");
    require(snapshot_light_chunk(flat.get(), 31, 31, empty) == MC_STORE_CHUNK_MISSING &&
            !mc_store_has_chunk(flat.get(), 0, 6) && !mc_store_has_chunk(flat.get(), 31, 31) &&
            mc_world_dirty_count() == 0, "flat missing neighbor stays absent and clean");
    require(mc_store_load_chunk(flat.get(), 0, 6, nullptr, 0) == MC_STORE_CHUNK_LOADED &&
            mc_store_section_ptr(flat.get(), 0, 6, 0) != nullptr && mc_world_dirty_count() == 1,
            "normal load still completes the eligible precursor and marks it dirty");
    mc_world_dirty_clear();
}

void write_full_air_region(const fs::path& path) {
    constexpr int sector_bytes = 4096;
    std::array<char, 2 * sector_bytes> header{};
    for (int i = 0; i < 1024; ++i) {
        header[4 * i + 1] = static_cast<char>((i + 2) >> 8);
        header[4 * i + 2] = static_cast<char>(i + 2);
        header[4 * i + 3] = 1;
    }
    // One uncompressed root Compound with an empty sections List.
    std::array<char, sector_bytes> sector{0, 0, 0, 21, 3, 10, 0, 0, 9, 0, 8,
        's', 'e', 'c', 't', 'i', 'o', 'n', 's', 10, 0, 0, 0, 0, 0};
    std::ofstream out(path, std::ios::binary);
    out.write(header.data(), header.size());
    for (int i = 0; i < 1024; ++i) out.write(sector.data(), sector.size());
    require(static_cast<bool>(out), "write full all-air region");
}

void verify_capacity(const fs::path& dir) {
    fs::create_directory(dir);
    for (auto name : {"r.0.0.mca", "r.1.0.mca", "r.0.1.mca", "r.1.1.mca"}) {
        write_full_air_region(dir / name);
    }
    const auto path = dir.string();
    mc_store_stats stats{};
    const auto store = open_store(path, 0, 0, 64, &stats);
    require(stats.chunks_loaded == 4096 && stats.sections_used == 0, "fill lifetime resident cap");
    write_block_chunk(path, 64, 0, state("glowstone"));
    LightChunkSnapshot view;
    require(snapshot_light_chunk(store.get(), 64, 0, view) == MC_STORE_CHUNK_LOADED &&
            !view.resident() && sample(view) == state("glowstone"), "cold light at capacity");
    require(!mc_store_has_chunk(store.get(), 64, 0), "read leaves target nonresident at capacity");
    require(mc_store_load_chunk(store.get(), 64, 0, nullptr, 0) == MC_STORE_CHUNK_ERROR,
            "resident load still enforces capacity");
}

void benchmark(const std::string& fixture, bool clear_cache) {
    const auto store = open_store(fixture, 10, 10, 1);
    std::array<double, 80> samples{};
    std::uint64_t reads = 0;
    std::uint64_t bytes = 0;
    for (auto& elapsed_us : samples) {
        if (clear_cache) mc::anvil::invalidate_region_cache();
#ifdef _WIN32
        IO_COUNTERS before{}, after{};
        require(GetProcessIoCounters(GetCurrentProcess(), &before), "sample process I/O start");
#endif
        const auto start = Clock::now();
        {
            LightChunkSnapshot sources[3][3];
            for (int z = 0; z < 3; ++z) {
                for (int x = 0; x < 3; ++x) {
                    require(snapshot_light_chunk(store.get(), x + 2, z + 2, sources[z][x]) ==
                                MC_STORE_CHUNK_LOADED && !sources[z][x].resident(), "benchmark source");
                }
            }
        }
        elapsed_us = std::chrono::duration<double, std::micro>(Clock::now() - start).count();
#ifdef _WIN32
        require(GetProcessIoCounters(GetCurrentProcess(), &after), "sample process I/O end");
        reads += after.ReadOperationCount - before.ReadOperationCount;
        bytes += after.ReadTransferCount - before.ReadTransferCount;
#endif
    }
    std::sort(samples.begin(), samples.end());
    std::printf("%s Anvil cache, 9 cold-store chunks, 80 domains: p50=%.1f us p95=%.1f us",
                clear_cache ? "Cleared" : "Warm", samples[39], samples[75]);
#ifdef _WIN32
    std::printf(", process read operations=%llu, bytes=%llu",
                static_cast<unsigned long long>(reads), static_cast<unsigned long long>(bytes));
#else
    (void)reads;
    (void)bytes;
#endif
    std::printf("\n");
}
} // namespace

int main(int argc, char** argv) {
    if (argc != 2) {
        std::fprintf(stderr, "usage: light_store_snapshot <world-20261209/region>\n");
        return 2;
    }
    try {
        const TemporaryDirectory temp;
        verify_sources(temp.path / "sources", argv[1]);
        verify_capacity(temp.path / "capacity");
        benchmark(argv[1], true);
        benchmark(argv[1], false);
        std::puts("light store snapshot PASS");
    } catch (const std::exception& error) {
        std::fprintf(stderr, "light store snapshot FAIL: %s\n", error.what());
        return 1;
    }
}
