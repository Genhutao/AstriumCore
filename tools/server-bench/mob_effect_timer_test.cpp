// Compile as C++20. No server process or imported bridge is required.
#include "../../native/src/world/mob_potions.h"

#include <cstdio>
#include <cstdlib>
#include <limits>

namespace {
using namespace mc::mobs;
using T = PotionTimers;
constexpr auto flags = PotionState::defaults;
unsigned checks{};
void check(bool value, const char* label, int line) {
    ++checks;
    if (!value) {
        std::fprintf(stderr,"FAIL line %d: %s\n",line,label);
        std::exit(1);
    }
}
#define REQUIRE(...) check((__VA_ARGS__), #__VA_ARGS__, __LINE__)

void encode() {
    T timers;
    REQUIRE(timers.valid() && !timers.active && timers.entries.capacity() == 0);
    REQUIRE(!timers.put(T::speed, 0, 0));
    REQUIRE(!timers.put(T::speed, 9601, 0));
    REQUIRE(!timers.put(T::speed, 200, 6));
    REQUIRE(!timers.put(T::instant_health, 1, 0));
    REQUIRE(!timers.set({T::speed, 3, 0, -2}));
    REQUIRE(!timers.set({255, 0, 0, 2}));
    REQUIRE(!timers.set({T::speed, 0, 8, 2}));
    REQUIRE(timers.entries.empty());
    REQUIRE(timers.set({T::instant_damage, 5, PotionState::deferred, 0}));
    std::vector<PotionPulse> pending;
    timers.advance(7, 3, 100, false, false, pending);
    REQUIRE(pending.size() == 1 && !pending.front().apply && !timers.active);
    for (int id = 0; id < T::count; ++id) {
        if (!T::supported(id)) continue;
        for (auto remaining : {-1, 1, 9600, 65536, (std::numeric_limits<int>::max)()}) {
            for (std::uint8_t f = 0; f < 8; ++f) {
                const PotionState row{static_cast<std::uint8_t>(id),255,f,remaining};
                const auto packed = row.pack();
                REQUIRE(row.pack() == PotionState::unpack(packed).pack());
                REQUIRE(timers.set(row));
                REQUIRE(timers.query(id) == packed && timers.level(id) == 256 && timers.valid());
                REQUIRE(row.due(50, 7) && timers.wide() && timers.extended());
                REQUIRE(timers.erase(id) && !timers.has(id) && !timers.query(id));
            }
        }
    }
    REQUIRE(!timers.active && timers.valid());
    REQUIRE(timers.put(T::weakness, 600, 0));
    REQUIRE(timers.put(T::poison, 100, 0));
    REQUIRE(timers.put(T::slowness, 599, 0));
    REQUIRE(!timers.extended() && !timers.wide() && timers.valid());
    REQUIRE(timers.packed() == (599ull | 100ull << 16 | 600ull << 32));
    REQUIRE(timers.put(T::poison, 101, 0) && timers.extended() && !timers.wide());
    REQUIRE(timers.set({T::poison,0,flags,-1}) && timers.wide());
    REQUIRE(timers.duration16(T::poison) == 65535);
}

void advance() {
    T timers;
    std::vector<PotionPulse> pulses;
    REQUIRE(timers.set({T::glowing,0,0,1}));
    REQUIRE(timers.set({T::speed,2,flags,-1}));
    REQUIRE(timers.set({T::instant_damage,0,flags,1}));
    REQUIRE(timers.set({T::wither,0,flags,40}));
    REQUIRE(timers.set({T::weakness,0,flags,1}));
    REQUIRE(timers.set({T::regeneration,0,flags,2}));
    timers.advance(17, 22, 0, false, true, pulses);
    REQUIRE(timers.valid() && timers.entries.size() == 3);
    REQUIRE(timers.level(T::speed) == 3 && timers.get(T::speed)->ticks == -1);
    REQUIRE(pulses.size() == 5);
    for (const auto& p : pulses) {
        REQUIRE(p.wire == 17 && p.slot == 22);
        REQUIRE(timers.query(p.effect.id) == p.effect.after_tick());
        REQUIRE(p.apply == (p.effect.id == T::instant_damage || p.effect.id == T::wither ||
                            p.effect.id == T::regeneration));
    }
    pulses.clear();
    timers.advance(18, 23, 1, false, false, pulses);
    REQUIRE(pulses.size() == 1 && !pulses[0].apply && pulses[0].effect.id == T::regeneration);
    REQUIRE(timers.valid() && timers.entries.size() == 2);
    REQUIRE(!timers.due(T::wither, 40, 0));
    REQUIRE(timers.set({T::wither,0,flags,-1}));
    REQUIRE(timers.due(T::wither, 40, 40) && !timers.due(T::wither, 40, 39));
    REQUIRE(timers.set({T::wither,255,flags,1}) && timers.due(T::wither, 40, 21));
}
} // namespace

int main() {
    encode();
    advance();
    std::printf("PASS %u native potion checks, timer bytes=%zu, entry bytes=%zu\n",
        checks, sizeof(PotionTimers), sizeof(PotionState));
}
