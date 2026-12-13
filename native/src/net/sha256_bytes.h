#pragma once

#include <array>
#include <cstdint>
#include <span>

namespace mc::net {
// Same SHA-256 primitive as vanilla's hashed level seed, without seed byte-order conversion.
std::array<std::uint8_t, 32> sha256_bytes(std::span<const std::uint8_t> bytes) noexcept;
}  // namespace mc::net
