#include "anvil.h"

#include <array>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <memory>
#include <stdexcept>
#include <string>
#include <string_view>
#include <vector>

namespace fs = std::filesystem;
using mc::anvil::RegionFileLease;
using Clock = std::chrono::steady_clock;
constexpr std::size_t mib = 1024 * 1024;

struct Region {
    std::string path;
    std::size_t size;
    std::uint8_t sentinel;
    std::weak_ptr<const std::vector<std::uint8_t>> last;
};

Region fixture(const fs::path& root, std::string_view name, std::size_t size, std::uint8_t sentinel) {
    auto path = root / (std::string(name) + ".mca");
    if (!fs::exists(path)) {
        std::ofstream stream(path, std::ios::binary);
        stream.put(static_cast<char>(sentinel));
        if (!stream) throw std::runtime_error("cannot write fixture");
        stream.close();
        fs::resize_file(path, size);
    }
    if (fs::file_size(path) != size) throw std::runtime_error("fixture size changed");
    return {path.string(), size, sentinel, {}};
}

void trace(std::string_view name, std::vector<Region>& regions, const std::vector<std::size_t>& path) {
    mc::anvil::invalidate_region_cache();
    for (auto& region : regions) region.last.reset();
    std::size_t hits = 0;
    std::uint64_t miss_bytes = 0;
    const auto start = Clock::now();
    for (const auto i : path) {
        auto& region = regions.at(i);
        const auto previous = region.last.lock();
        const auto bytes = mc::anvil::lease_region_file(region.path.c_str());
        if (!bytes || bytes->size() != region.size || bytes->front() != region.sentinel || bytes->back() != 0) {
            throw std::runtime_error("invalid leased image");
        }
        if (bytes == previous) ++hits;
        else miss_bytes += bytes->size();
        region.last = bytes;
    }
    const auto elapsed = std::chrono::duration<double, std::milli>(Clock::now() - start).count();
    std::uint64_t retained_capacity = 0;
    for (const auto& region : regions) {
        if (const auto bytes = region.last.lock()) retained_capacity += bytes->capacity();
    }
    std::cout << "{\"trace\":\"" << name << "\",\"lookups\":" << path.size()
              << ",\"hits\":" << hits << ",\"miss_image_bytes\":" << miss_bytes
              << ",\"retained_capacity_bytes\":" << retained_capacity
              << ",\"elapsed_ms\":" << elapsed << "}\n";
    mc::anvil::invalidate_region_cache();
}

int main(int argc, char** argv) try {
    if (argc != 2) throw std::runtime_error("usage: region_cache_trace_bench FIXTURE_DIR");
    const fs::path root = argv[1];
    fs::create_directories(root);
    std::vector<Region> regions;
    for (std::uint8_t i = 0; i < 9; ++i) {
        regions.push_back(fixture(root, "region-" + std::to_string(i), 4 * mib, static_cast<std::uint8_t>(i + 1)));
    }
    regions.push_back(fixture(root, "large-region", 36 * mib, 10));
    std::vector<std::size_t> hot_fringe, large_repeat, within;
    for (int lap = 0; lap < 4; ++lap) {
        for (std::size_t i = 1; i <= 8; ++i) {
            hot_fringe.push_back(0);
            hot_fringe.push_back(i);
        }
    }
    for (int i = 0; i < 8; ++i) {
        large_repeat.push_back(0);
        large_repeat.push_back(9);
        large_repeat.push_back(9);
    }
    for (int lap = 0; lap < 8; ++lap) {
        for (std::size_t i = 0; i < 8; ++i) within.push_back(i);
    }
    trace("within_budget", regions, within);
    trace("hot_plus_rotating_fringe", regions, hot_fringe);
    trace("oversized_repeat", regions, large_repeat);
    return 0;
} catch (const std::exception& error) {
    std::cerr << error.what() << '\n';
    return 1;
}
