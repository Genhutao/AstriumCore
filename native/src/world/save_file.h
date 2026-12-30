#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace mc::worldsave {
// Use the same temp-file, sync and atomic replacement path as region and level.dat.
// Callers serialize writes to a given destination.
bool write_data_file(const std::string& path, const std::vector<std::uint8_t>& bytes,
                     std::string& error);
}
