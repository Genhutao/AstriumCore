// Standalone regression: player registry has no fixed 512/64 cap; max-players is enforced.
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include "login.h"

int main() {
    std::uint8_t uuid[16];
    for (int i = 0; i < 16; ++i) uuid[i] = static_cast<std::uint8_t>(i);
    // 700 online names (past the old 512 registration / 64 legacy limits).
    for (int i = 0; i < 700; ++i) {
        const std::string name = "Player" + std::to_string(i);
        assert(mc::net::mc_net_player_register_limited(name.c_str(), uuid, -1) == 0);
    }
    assert(mc::net::mc_net_player_count() == 700);
    // max-players parameter: explicit limit 700 rejects the 701st, 701 admits it.
    assert(mc::net::mc_net_player_register_limited("Overflow", uuid, 700) == -4);
    assert(mc::net::mc_net_player_register_limited("Overflow", uuid, 701) == 0);
    assert(mc::net::mc_net_player_count() == 701);
    // duplicate / invalid still rejected.
    assert(mc::net::mc_net_player_register_limited("Player0", uuid, -1) == -1);
    assert(mc::net::mc_net_player_register_limited("bad name", uuid, -1) == -3);
    for (int i = 0; i < 700; ++i) {
        const std::string name = "Player" + std::to_string(i);
        assert(mc::net::mc_net_player_unregister(name.c_str()) == 0);
    }
    assert(mc::net::mc_net_player_unregister("Overflow") == 0);
    assert(mc::net::mc_net_player_count() == 0);
    // Refill after erase: vector capacity reused, still accepts >512.
    for (int i = 0; i < 600; ++i) {
        const std::string name = "Again" + std::to_string(i);
        assert(mc::net::mc_net_player_register_limited(name.c_str(), uuid, -1) == 0);
    }
    assert(mc::net::mc_net_player_count() == 600);
    for (int i = 0; i < 600; ++i) {
        const std::string name = "Again" + std::to_string(i);
        assert(mc::net::mc_net_player_unregister(name.c_str()) == 0);
    }
    assert(mc::net::mc_net_player_count() == 0);
    std::printf("PASS player registry 700 online, max-players enforced, 600 refill\n");
    return 0;
}
