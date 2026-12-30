#include "../src/net/preview_navigation.h"

#include <atomic>
#include <cstdio>
#include <stdexcept>
#include <thread>
#include <vector>

namespace {
using namespace mc::net::preview;
using namespace std::chrono_literals;

void check(bool valid, const char* reason) {
    if (!valid) throw std::runtime_error(reason);
}

PlayerId id(unsigned number) {
    PlayerId player{};
    player[0] = static_cast<std::uint8_t>(number);
    player[1] = static_cast<std::uint8_t>(number >> 8U);
    return player;
}

void bounded_marks() {
    const auto now = Clock::time_point{};
    const Pose spot{-0.125, 64.5, -16.125, 22.25F, -14.5F};
    const Pose spawn{8.5, 65, 8.5, 0, 0};
    Bookmarks marks;
    check(coordinates(spot) == "x=-0.125 y=64.500 z=-16.125 chunk=(-1,-2)", "negative chunk floor");
    check(navigate("preview2", marks, id(0), spot, spawn, true, now).reply.empty(), "command prefix");
    check(!navigate("preview back 100 2 100", marks, id(0), spot, spawn, true, now).destination,
          "coordinate arguments must not teleport");
    navigate("preview mark", marks, id(0), spot, spawn, false, now);
    check(!marks.get(id(0), now), "stored a mark during synchronization");
    for (unsigned i = 0; i < Bookmarks::capacity; ++i) marks.set(id(i), spawn, now);
    marks.set(id(0), spot, now + 1s);
    marks.set(id(200), spawn, now + 2s);
    check(!marks.get(id(1), now + 2s), "oldest unrefreshed mark was not evicted");
    check(marks.get(id(2), now + 2s).has_value(), "evicted multiple marks");
    check(!navigate("preview back", marks, id(0), spawn, spawn, false, now + 2s).destination,
          "moved during synchronization");
    const auto jump = navigate("preview back", marks, id(0), spawn, spawn, true, now + 2s);
    check(jump.destination && jump.destination->x == spot.x && jump.destination->yaw == spot.yaw &&
              jump.destination->pitch == spot.pitch, "stored pose was altered");
    check(marks.get(id(0), now + Bookmarks::lifetime).has_value(), "mark expired early");
    check(!marks.get(id(0), now + Bookmarks::lifetime + 1s), "target not expired at deadline");
    check(marks.clear(id(200), now + Bookmarks::lifetime + 1s), "clear did not find an active target");
    check(!marks.clear(id(200), now + Bookmarks::lifetime + 1s), "clear was not idempotent");
}

void concurrent_profiles() {
    Bookmarks marks;
    const auto now = Clock::time_point{};
    std::atomic<bool> okay{true};
    std::vector<std::thread> sessions;
    for (unsigned profile = 0; profile != 8; ++profile) {
        sessions.emplace_back([&, profile] {
            const auto player = id(profile);
            for (unsigned i = 0; i != 1000; ++i) {
                const Pose target{double(profile), 64.0, double(i), 0, 0};
                marks.set(player, target, now);
                const auto result = marks.get(player, now);
                if (!result || result->x != target.x || result->z != target.z ||
                    !marks.clear(player, now) || marks.get(player, now)) okay.store(false);
            }
        });
    }
    for (auto& session : sessions) session.join();
    check(okay.load(), "parallel profile isolation");
}
}  // namespace

int main() {
    try {
        bounded_marks();
        concurrent_profiles();
        std::puts("PASS preview navigation capacity expiry and concurrent isolation");
        return 0;
    } catch (const std::exception& error) {
        std::fprintf(stderr, "FAIL %s\n", error.what());
        return 1;
    }
}
