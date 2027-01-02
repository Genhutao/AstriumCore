#pragma once

#include "mob_types.h"
#include <cstdint>
#include <string_view>

// Only unmodified living templates whose SPAWNER checks are implemented.
// Keep this allow-list independent from /summon, which also accepts special
// encounters and runtime entities. Names always come from the 774 registry.
namespace mc::spawners {
inline constexpr int kEmptyType = -1, kUnsupported = -2, kBlazeType = 14;

enum class Rule : std::uint8_t { unsupported, any_light, dark, pasture, piglin };

inline constexpr Rule rule(int id) noexcept {
    switch (id) {
        case kBlazeType:
        case 114: // silverfish (no player exclusion for SPAWNER)
            return Rule::any_light;
        case 26:  // chicken
        case 30:  // cow
        case 100: // pig
        case 111: // sheep
            return Rule::pasture;
        case 16:  // bogged
        case 22:  // cave spider
        case 32:  // creeper
        case 41:  // enderman
        case 67:  // husk
        case 97:  // parched
        case 115: // skeleton
        case 124: // spider
        case 128: // stray
        case 144: // witch
        case 146: // wither skeleton
        case 150: // zombie
        case 153: // zombie villager
            // Surface monsters and strays waive the sky exposure check for
            // an ordinary spawner, but not the local brightness requirement.
            return Rule::dark;
        case 154:
            return Rule::piglin;
        default:
            return Rule::unsupported;
    }
}

inline int plain_type(const char* id) noexcept {
    const auto* def = mc_mob_type_find(id);
    if (!def || rule(def->id)==Rule::unsupported) return kUnsupported;
    std::string_view name(id);
    if (name.starts_with("minecraft:")) name.remove_prefix(10);
    return name == def->name ? def->id : kUnsupported;
}

inline constexpr bool visible_type(int id, int protocol) noexcept {
    return (id != 16 || protocol >= 767) && (id != 97 || protocol >= 774);
}

} // namespace mc::spawners
