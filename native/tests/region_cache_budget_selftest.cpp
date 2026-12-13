#include "anvil.h"

#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>

namespace fs = std::filesystem;
using mc::anvil::RegionFileLease;
using mc::anvil::invalidate_region_cache;
using mc::anvil::lease_region_file;

void check(bool ok, const char* reason) {
    if (!ok) {
        std::cerr << reason << '\n';
        std::exit(1);
    }
}

int main(int argc, char** argv) {
    check(argc == 2, "pass a new test directory");
    const fs::path root = argv[1];
    check(fs::create_directory(root), "test directory already exists");
    constexpr std::size_t mib = 1024U * 1024U;
    auto file = [&](int i, std::size_t size) {
        auto path = root / (std::to_string(i) + ".mca");
        {
            std::ofstream out(path, std::ios::binary);
            out.put(static_cast<char>(i));
            check(static_cast<bool>(out), "create test bytes");
        }
        fs::resize_file(path, size);
        return path.string();
    };
    auto path0 = file(1, 8 * mib);
    auto path1 = file(2, 8 * mib);
    auto held = lease_region_file(path1.c_str());
    check(held && held->size() == 8 * mib && held->front() == 2, "initial lease");
    invalidate_region_cache();
    held.reset();
    auto hot = lease_region_file(path0.c_str());
    held = lease_region_file(path1.c_str());
    check(hot && held, "budget case setup");
    for (int i = 3; i <= 4; ++i) {
        check(lease_region_file(file(i, 8 * mib).c_str()) != nullptr, "fill byte budget");
    }
    check(lease_region_file(path0.c_str()) == hot, "touch hot lease before overflow");
    check(lease_region_file(file(5, 8 * mib).c_str()) != nullptr, "cross byte budget");
    check(lease_region_file(path0.c_str()) == hot, "byte overflow evicted hot path");
    check(held->front() == 2 && held->back() == 0 && held->size() == 8 * mib,
          "existing lease did not survive byte eviction");
    check(lease_region_file(path1.c_str()) != held, "cold region was not evicted by byte budget");
    auto huge_path = file(6, 33 * mib);
    auto huge = lease_region_file(huge_path.c_str());
    check(huge && huge->size() == 33 * mib, "large region became unreadable");
    check(lease_region_file(huge_path.c_str()) != huge, "large region retained in cache");
    check(lease_region_file(path0.c_str()) == hot, "large region displaced an unrelated hot path");

    invalidate_region_cache();
    auto count_path = file(7, 8192);
    auto count_hot = lease_region_file(count_path.c_str());
    auto count_cold_path = file(8, 8192);
    auto count_cold = lease_region_file(count_cold_path.c_str());
    check(count_hot && count_cold, "path count setup");
    for (int i = 9; i <= 14; ++i) {
        check(lease_region_file(file(i, 8192).c_str()) != nullptr, "fill path budget");
    }
    check(lease_region_file(count_path.c_str()) == count_hot, "touch path before overflow");
    check(lease_region_file(file(15, 8192).c_str()) != nullptr, "cross path budget");
    check(lease_region_file(count_path.c_str()) == count_hot, "path overflow flushed the whole cache");
    check(lease_region_file(count_cold_path.c_str()) != count_cold, "cold path was not evicted");
    invalidate_region_cache();
    check(count_hot->front() == 7 && huge->front() == 6, "explicit invalidation invalidated active leases");
    std::cout << "PASS 32 MiB region cache budget, 8-path LRU, oversized bypass, immutable live leases\n";
}
