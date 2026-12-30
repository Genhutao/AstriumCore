#include "modern778_presence.h"

#include <array>
#include <barrier>
#include <chrono>
#include <cstdlib>
#include <initializer_list>
#include <iostream>
#include <memory>
#include <thread>

namespace {
using namespace mc::net;
using namespace mc::net::modern778;
using namespace std::chrono_literals;
using Time = std::chrono::steady_clock::time_point;
using Pose = preview::Pose;

void check(bool result, const char* message) {
    if (result) return;
    std::cerr << message << '\n';
    std::exit(1);
}

GameProfile player(int id, const std::string& name) {
    GameProfile profile;
    profile.id[15] = static_cast<std::uint8_t>(id);
    profile.name = name;
    return profile;
}

int observe(Presence& viewer, Time now, std::initializer_list<int> expected,
            std::int32_t cx = 0, std::int32_t cz = 0) {
    WriteBuffer out;
    viewer.sync(out, now, true, {}, cx, cz);
    Reader reader(out.raw());
    int spawned = 0;
    for (int id : expected) {
        PacketView packet;
        check(packet_next(reader, packet) == FrameStatus::ok && packet.id == id, "wrong peer update order");
        if (id == 1) {
            Reader body(packet.payload, packet.length);
            check(body.read_varint(spawned) == CodecError::none && spawned > 1, "invalid remote entity");
        }
    }
    check(reader.empty(), "unexpected peer frame");
    return spawned;
}

void membership() {
    PresenceRoom room, other;
    Presence observer(room), outsider(other), duplicate(room), a(room), b(room), c(room);
    check(observer.join(player(1, "Spectator"), false), "observer join");
    check(!duplicate.join(player(1, "ClashingId"), true) &&
          !duplicate.join(player(2, "sPECTATOR"), true), "duplicate offline identity");
    check(!duplicate.join(player(8, ""), true) && !duplicate.join(player(8, std::string(17, 'x')), true),
          "name bounds");
    check(outsider.join(player(1, "Spectator"), true), "independent room must accept this identity");
    check(a.join(player(2, "A"), true) && b.join(player(3, "B"), false) &&
          c.join(player(4, "C"), false), "all four slots");
    check(!duplicate.join(player(5, "Extra"), true), "room full");
    Time t{};
    observe(outsider, t, {0x48});
    observe(observer, t, {});
    WriteBuffer out;
    a.sync(out, t, false, {-32, 9, 0, 0, 0}, 0, 0);
    check(out.empty(), "unconfirmed session must stay hidden");
    observe(observer, t += 50ms, {});
    a.sync(out, t, true, {-32, 9, 0, 0, 0}, 0, 0);
    const int initial = observe(observer, t += 50ms, {0x48, 1});
    observe(outsider, t, {});
    a.sync(out, t, false, {-32.125, 10, 0, 0, 0}, 0, 0);
    observe(observer, t += 50ms, {});  // unconfirmed transition keeps the old position
    a.sync(out, t, true, {-32.125, 10, 0, 0, 0}, 0, 0);
    observe(observer, t += 50ms, {0x4f});
    check(observe(observer, t += 50ms, {1}, -1) == initial, "re-enter with same entity ID");
    a.sync(out, t, true, {-32.125, 10, 0, 90, 15}, 0, 0);
    observe(observer, t + 49ms, {}, -1);  // coalescing
    observe(observer, t += 50ms, {0x24}, -1);
    observe(observer, t += 50ms, {}, -1);
    a.set_listed(false);
    observe(observer, t += 50ms, {0x4f, 0x47}, -1);
    observe(outsider, t, {});
}

void reconnect() {
    PresenceRoom room;
    Presence observer(room);
    check(observer.join(player(1, "Observer"), false), "observer join");
    auto first = std::make_unique<Presence>(room);
    auto second = std::make_unique<Presence>(room);
    check(first->join(player(2, "First"), true) && second->join(player(3, "Second"), true),
          "set up peers");
    Time now{};
    WriteBuffer discard;
    first->sync(discard, now, true, {}, 0, 0);
    second->sync(discard, now, true, {}, 0, 0);
    const auto last = observe(observer, now, {0x48, 1, 0x48, 1});
    first.reset();
    second.reset();
    // The same name rejoins in an earlier free slot before the observer ticks.
    auto again = std::make_unique<Presence>(room);
    check(again->join(player(3, "Second"), true), "released slot");
    again->sync(discard, now, true, {}, 0, 0);
    const auto replacement = observe(observer, now += 50ms, {0x4f, 0x47, 0x4f, 0x47, 0x48, 1});
    check(replacement != last, "rapid reconnect must invalidate previous entity");
    again.reset();
    observe(observer, now += 50ms, {0x4f, 0x47});
    observe(observer, now + 50ms, {});
}

void concurrent_sessions() {
    PresenceRoom room;
    std::barrier gate(kMaxPreviewSessions);
    std::array<std::thread, kMaxPreviewSessions> threads;
    for (int i = 0; i < kMaxPreviewSessions; ++i) {
        threads[static_cast<std::size_t>(i)] = std::thread([&, i] {
            const auto identity = player(i + 1, "Probe" + std::to_string(i));
            for (int cycle = 0; cycle < 120; ++cycle) {
                {
                    Presence peer(room);
                    check(peer.join(identity, true), "concurrent join");
                    gate.arrive_and_wait();
                    WriteBuffer out;
                    const auto t = Time{} + cycle * 100ms;
                    peer.sync(out, t, true, {}, 0, 0);
                    gate.arrive_and_wait();
                    peer.sync(out, t + 50ms, true, {}, 0, 0);
                    Reader frames(out.raw());
                    int count = 0;
                    while (!frames.empty()) {
                        PacketView packet;
                        check(packet_next(frames, packet) == FrameStatus::ok, "concurrent snapshot");
                        ++count;
                    }
                    check(count == 1 + 2 * (kMaxPreviewSessions - 1), "all peers appear exactly once");
                    gate.arrive_and_wait();
                }
                gate.arrive_and_wait();
            }
        });
    }
    for (auto& thread : threads) thread.join();
}
}  // namespace

int main() {
    membership();
    reconnect();
    concurrent_sessions();
    std::cout << "778 shared preview passed room isolation, rejoin, boundaries and 480 concurrent session cycles\n";
}
