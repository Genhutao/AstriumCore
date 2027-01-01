#pragma once

#include <cstdint>

namespace mc::random {

// LegacyRandomSource: bounded draws must discard the incomplete last bucket.
// The low 16 bits of nextLong() come from the second draw even for signed ints.
class Legacy {
    static constexpr std::uint64_t multiplier = 0x5deece66dULL;
    static constexpr std::uint64_t mask = (1ULL << 48) - 1;
    std::uint64_t state;
public:
    constexpr explicit Legacy(std::uint64_t seed) : state((seed ^ multiplier) & mask) {}
    constexpr std::uint32_t next(unsigned bits) {
        state = (state * multiplier + 11u) & mask;
        return static_cast<std::uint32_t>(state >> (48 - bits));
    }
    constexpr unsigned bounded(unsigned n) {
        if ((n & (n - 1)) == 0)
            return static_cast<unsigned>((static_cast<std::uint64_t>(n) * next(31)) >> 31);
        const unsigned limit = 0x80000000u - 0x80000000u % n;
        unsigned v;
        do { v = next(31); } while (v >= limit);
        return v % n;
    }
};

} // namespace mc::random
