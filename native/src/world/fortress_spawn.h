#pragma once

#include <array>
#include <cstdint>

namespace mc::mobs::fortress {
struct Group {
    const char* name;
    int id, weight, minimum, maximum;
};

// Monster spawn override in the 1.21.11 fortress definition. The current
// terrain provider recognizes a fortress floor by its Nether brick surface.
inline constexpr std::array<Group,5> groups{{
    {"blaze",14,10,2,3}, {"zombified_piglin",154,5,4,4},
    {"wither_skeleton",146,8,5,5}, {"skeleton",115,2,5,5}, {"magma_cube",80,3,4,4}
}};

inline constexpr int total=[] {
    int sum=0;
    for (const auto& group : groups) sum+=group.weight;
    return sum;
}();

constexpr const Group& pick(std::uint64_t value) {
    int index=static_cast<int>(value%total);
    for (const auto& group : groups) {
        if (index<group.weight) return group;
        index-=group.weight;
    }
    return groups.back();
}

inline constexpr int swordsman=146;
// WitherSkeleton.finalizeSpawn assigns 4 base, the stone sword adds 4.
inline constexpr float sword_damage=8.f;
} // namespace mc::mobs::fortress
