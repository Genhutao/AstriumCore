#include "legacy_presence.h"
#include "preview_text.h"

#include <array>
#include <chrono>
#include <cstdlib>
#include <iostream>
#include <memory>
#include <string>

namespace {
using namespace mc::net;
using namespace std::chrono_literals;
using Time = std::chrono::steady_clock::time_point;
using Peer = legacy340::Presence;
using Chat = preview::PresenceRoom::Chat;

void check(bool ok, const char* reason) {
    if (ok) return;
    std::cerr << reason << '\n';
    std::exit(1);
}

void text() {
    for (const std::string& bad : {std::string(), std::string(193, 'x'), std::string("   "),
                                   std::string("x\r\n"), std::string("x\0", 2), std::string("\xC0\x80"),
                                   std::string("\xED\xA0\x80"), std::string("\xC2\xA7"),
                                   std::string("\xE2\x80\xAE"), std::string("\xE2\x81\xA7")}) {
        check(!Chat::valid(bad), "unsafe or oversized text");
    }
    check(Chat::valid(std::string(192, 'x')) && Chat::valid("一起建设🧱\"\\<>&"), "plain UTF-8 rejected");
    WriteBuffer bytes;
    preview::append_modified_utf_bytes(bytes, std::string("A\0", 2) + "🧱");
    const std::array<std::uint8_t, 9> expected{65, 0xC0, 0x80, 0xED, 0xA0, 0xBE, 0xED, 0xB7, 0xB1};
    check(std::ranges::equal(bytes.raw(), expected), "modified UTF-8 encoding");
}

void chat() {
    preview::PresenceRoom room, outside;
    Time now{};
    WriteBuffer discard;
    auto sender = std::make_unique<Peer>(room, 340);
    auto receiver = std::make_unique<Peer>(room, 778);
    Peer outsider(outside, 340);
    check(sender->join({1}, "North") && receiver->join({2}, "South") &&
          outsider.join({1}, "North"), "join");
    sender->sync(discard, now, false, {});
    receiver->sync(discard, now, true, {});
    outsider.sync(discard, now, true, {});
    check(!sender->say("early", now).starts_with('[') &&
          !receiver->say("unlisted", now).starts_with('['), "unready or hidden publication");
    receiver->settings(true, true);
    sender->sync(discard, now += 50ms, true, {});
    receiver->sync(discard, now, true, {});
    check(sender->say("one", now) == "[North] one", "sender identity");
    check(!sender->say("too fast", now + 499ms).starts_with('['), "cooldown");
    check(outsider.sync(discard, now + 50ms, true, {}).empty(), "outside delivery");
    auto received = receiver->sync(discard, now + 50ms, true, {});
    check(received.size() == 1 && received.front().text == "[North] one", "delivery");
    check(receiver->sync(discard, now + 100ms, true, {}).empty(), "duplicate delivery");
    for (int i = 0; i < 9; ++i) {
        const auto line = "bounded" + std::to_string(i);
        check(sender->say(line, now += 500ms) == "[North] " + line, "send cooldown boundary");
    }
    received = receiver->sync(discard, now, true, {});
    check(received.size() == Chat::max_pending && received.front().text == "[North] bounded1" &&
          received.back().text == "[North] bounded8", "queue cap");
    sender->say("expired", now += 500ms);
    check(receiver->sync(discard, now += 5s, true, {}).empty(), "message lifetime");
    sender->say("hidden", now);
    sender->settings(false, true);
    check(receiver->sync(discard, now += 50ms, true, {}).empty(), "sender revocation");
    sender->settings(true, true);
    sender->sync(discard, now, true, {});
    check(!sender->say("toggle", now).starts_with('['), "toggle bypassed cooldown");
    sender->say("filtered", now += 500ms);
    receiver->settings(true, false);
    check(receiver->sync(discard, now, true, {}).empty(), "recipient filter");
    receiver->settings(true, true);
    check(receiver->sync(discard, now += 50ms, true, {}).empty(), "filter lifted");
    sender->say("stale", now += 500ms);
    receiver.reset();
    receiver = std::make_unique<Peer>(room, 340);
    check(receiver->join({2}, "South") && receiver->sync(discard, now, true, {}).empty(),
          "old room mail leaked into a new connection");
    sender->say("departed", now += 500ms);
    sender.reset();
    check(receiver->sync(discard, now += 50ms, true, {}).empty(), "stale sender mail");
}

void equipment() {
    preview::PresenceRoom room;
    Peer classic(room, 340), latest(room, 778);
    check(classic.join({1}, "Classic") && latest.join({2}, "Latest"), "equipment peers");
    check(classic.is_swing(0x1d) && !latest.is_swing(0x1d), "version-specific swings");
    latest.settings(true, true);
    Time now{};
    WriteBuffer discard, receive;
    classic.sync(discard, now, true, {});
    latest.sync(discard, now, true, {});
    classic.sync(discard, now += 50ms, true, {});
    const preview::Hands held{{{1, 64}, {6, 3}}};
    classic.swing(preview::Hand::off, now += 50ms);
    classic.sync(discard, now, true, {}, 0, 0, held);
    latest.sync(receive, now, true, {});
    const std::array<std::uint8_t, 19> modern{
        12, 0x69, 2, 0x80, 64, 1, 0, 0, 1, 3, 6, 0, 0,
        5, 0x7c, 2, 1, 1, 6};
    check(std::ranges::equal(receive.raw(), modern), "combined equipment and modern swing");
    receive.clear();
    classic.swing(preview::Hand::main, now += 50ms);
    classic.sync(discard, now, true, {}, 0, 0, held);
    latest.sync(receive, now, true, {});
    check(receive.empty(), "swing cooldown or redundant held stack");
    latest.swing(preview::Hand::off, now += 50ms);
    latest.sync(discard, now, true, {}, 0, 0, held);
    classic.sync(receive, now, true, {}, 0, 0, held);
    const std::array<std::uint8_t, 24> old{
        9, 0x3f, 3, 0, 0, 1, 64, 0, 0, 0,
        9, 0x3f, 3, 1, 0, 1, 3, 0, 5, 0,
        3, 6, 3, 3};
    check(std::ranges::equal(receive.raw(), old), "separate equipment, damage and offhand");
    receive.clear();
    latest.swing(preview::Hand::main, now += 100ms);
    latest.sync(discard, now, true, {}, 0, 0, held);
    classic.sync(receive, now += 351ms, true, {}, 0, 0, held);
    check(receive.empty(), "stale swing after receiver stall");
    latest.sync(discard, now, true, {});
    classic.sync(receive, now += 50ms, true, {}, 0, 0, held);
    const std::array<std::uint8_t, 12> cleared{
        5, 0x3f, 3, 0, 0xff, 0xff, 5, 0x3f, 3, 1, 0xff, 0xff};
    check(std::ranges::equal(receive.raw(), cleared), "equipment cleanup");
    receive.clear();
    latest.swing(preview::Hand::main, now);
    latest.sync(discard, now += 1s, true, {});  // delayed commit
    classic.sync(receive, now += 50ms, true, {}, 0, 0, held);
    const std::array<std::uint8_t, 4> gesture{3, 6, 3, 0};
    check(std::ranges::equal(receive.raw(), gesture), "gesture aged before publication");
    receive.clear();
    latest.swing(preview::Hand::off, now += 100ms);
    latest.settings(false, true);
    latest.settings(true, true);
    latest.sync(discard, now, true, {});
    classic.sync(receive, now, true, {}, 0, 0, held);
    check(receive.empty(), "pending gesture survived a privacy change");
}
}  // namespace

int main() {
    text();
    chat();
    equipment();
    std::cout << "Mixed room passed chat, privacy, pacing, reconnect, held items and gesture checks\n";
}
