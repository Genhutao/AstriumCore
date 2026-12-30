#pragma once

#include <algorithm>
#include <array>
#include <chrono>
#include <cstdint>
#include <limits>
#include <mutex>
#include <optional>
#include <string_view>

#include "packet.h"
#include "preview_chat.h"
#include "preview_item.h"
#include "preview_navigation.h"

namespace mc::net::preview {

// Per-preview state only. Never publish a socket, Session pointer, or mutable
// reference to another thread. The owner encodes packets after releasing the lock.
class PresenceRoom {
public:
    static constexpr std::size_t max_sessions = 4;
    struct Peer {
        std::int32_t entity = 0;
        PlayerId id{};
        std::array<char, 16> name{};
        std::uint8_t length = 0;
        Pose pose{};
        Equipment equipment{};
        bool listed = false;
    };
    using Frame = std::array<Peer, max_sessions>;
    using Chat = RoomChat<max_sessions>;

private:
    friend class Presence;
    static bool same_name(const Peer& a, std::string_view name) {
        if (a.length != name.size()) return false;
        const auto lower = [](char c) { return c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : int(c); };
        return std::equal(name.begin(), name.end(), a.name.begin(),
                          [&](char x, char y) { return lower(x) == lower(y); });
    }

    std::optional<std::size_t> claim(const PlayerId& id, std::string_view name) {
        if (name.empty() || name.size() > 16) return {};
        std::lock_guard guard(mutex_);
        std::optional<std::size_t> vacant;
        for (std::size_t i = 0; i < peers_.size(); ++i) {
            const auto& p = peers_[i];
            if (!p.entity) {
                if (!vacant) vacant = i;
            } else if (p.id == id || same_name(p, name)) {
                return {};
            }
        }
        if (!vacant) return {};
        // Each local client uses entity 1 for itself. Reusing a room slot must
        // replace the old remote entity even on an immediate same-UUID rejoin.
        do {
            serial_ = serial_ == std::numeric_limits<std::int32_t>::max() ? 2 : serial_ + 1;
        } while (std::any_of(peers_.begin(), peers_.end(), [&](const Peer& p) { return p.entity == serial_; }));
        auto& peer = peers_[*vacant];
        peer.entity = serial_;
        peer.id = id;
        peer.length = static_cast<std::uint8_t>(name.size());
        std::copy(name.begin(), name.end(), peer.name.begin());
        return vacant;
    }

    void release(std::size_t slot) {
        std::lock_guard guard(mutex_);
        chat_.disable(slot, true);
        peers_[slot] = {};
    }

    void hide(std::size_t slot) {
        std::lock_guard guard(mutex_);
        peers_[slot].listed = false;
        chat_.disable(slot);
    }

    Frame exchange(std::size_t slot, bool listed, bool ready, const Pose& pose,
                   Chat::Inbox* messages, Clock::time_point now, const Equipment& equipment) {
        std::lock_guard guard(mutex_);
        auto& peer = peers_[slot];
        // While a teleport or batch is in flight, retain only the last
        // confirmed pose. Revoking visibility never waits for that ACK.
        if (!listed) peer.listed = false;
        else if (ready) {
            peer.pose = pose;
            peer.equipment = equipment;
            peer.listed = true;
            if (messages) chat_.take(slot, *messages, now);
        }
        return peers_;
    }

    std::mutex mutex_;
    Frame peers_{};
    Chat chat_;
    std::int32_t serial_ = 1;
};

// The packet IDs differ by release, but a projected and a natural world
// must agree on the same client's equipment and gesture layout.
inline void append_equipment(WriteBuffer& out, std::int32_t protocol, std::int32_t equipment_packet,
                             std::int32_t swing_packet, const PresenceRoom::Peer& peer,
                             const PresenceRoom::Peer& previous, bool visible,
                             std::chrono::steady_clock::time_point now) {
    const auto& gear = peer.equipment;
    const auto before = visible ? previous.equipment.held : Hands{};
    if (gear.held != before) {
        // 1.16 merged consecutive slot updates into a high-bit-terminated list.
        const bool list = protocol >= 735;
        WriteBuffer body;
        for (std::size_t i = 0; i < 2; ++i) {
            if (before[i] == gear.held[i]) continue;
            if (body.empty()) body.append_varint(peer.entity);
            const bool more = list && !i && before[1] != gear.held[1];
            body.append_u8(static_cast<std::uint8_t>(i | (more ? 0x80U : 0U)));
            write_stack(body, protocol, gear.held[i]);
            if (!more) {
                packet_append(out, equipment_packet, body.raw());
                body.clear();
            }
        }
    }
    // No animation replay after visibility changes or a stalled recipient.
    if (!visible || gear.swing == previous.equipment.swing || !gear.swing ||
        now - gear.started > std::chrono::milliseconds{350}) return;
    WriteBuffer body;
    body.append_varint(peer.entity);
    if (protocol >= 777) {
        body.append_u8(static_cast<std::uint8_t>(gear.hand));
        body.append_u8(1);  // SwingAnimationType.WHACK
        body.append_u8(6);  // default duration in ticks for these materials
    } else {
        body.append_u8(gear.hand == Hand::off ? 3 : 0);
    }
    packet_append(out, swing_packet, body.raw());
}

class Presence {
    using Peer = PresenceRoom::Peer;
    using Clock = std::chrono::steady_clock;

public:
    explicit Presence(PresenceRoom& room) : room_(room) {}
    ~Presence() { if (slot_) room_.release(*slot_); }
    Presence(const Presence&) = delete;
    Presence& operator=(const Presence&) = delete;

    bool join(const PlayerId& id, std::string_view name, bool listed) {
        if (slot_) return false;
        slot_ = room_.claim(id, name);
        listed_ = listed;
        return slot_.has_value();
    }

    void set_listed(bool listed) {
        if (listed == listed_) return;
        listed_ = listed;
        pending_swing_.reset();
        if (!listed && slot_) room_.hide(*slot_);
        next_sync_ = {};
    }

    void swing(Hand hand, Clock::time_point now) {
        if (!listed_ || pending_swing_ ||
            (gear_.swing && now - gear_.started < std::chrono::milliseconds{100})) return;
        pending_swing_ = hand;
        next_sync_ = {};
    }

    void mute() {
        if (!slot_) return;
        std::lock_guard guard(room_.mutex_);
        room_.chat_.disable(*slot_);
        next_sync_ = {};
    }

    std::string say(std::string_view text, Clock::time_point now) const {
        if (!slot_) return {};
        std::lock_guard guard(room_.mutex_);
        const auto& peer = room_.peers_[*slot_];
        return room_.chat_.send(*slot_, {peer.name.data(), peer.length}, text, now);
    }

    template<class Wire, class Retain>
    void prune(const Wire& wire, WriteBuffer& out, Retain retain) {
        // A peer whose chunk was unloaded must respawn on re-entry, even
        // when two view shifts happen between successive presence ticks.
        for (std::size_t i = 0; i < seen_.size(); ++i) {
            if (spawned_[i] && !retain(seen_[i].pose)) {
                wire.remove_entity(out, seen_[i]);
                spawned_[i] = false;
            }
        }
    }

    template<class Wire>
    void sync(const Wire& wire, WriteBuffer& out, Clock::time_point now, bool ready, const Pose& pose,
              std::int32_t center_x, std::int32_t center_z, PresenceRoom::Chat::Inbox* messages = nullptr,
              const Hands& held = {}) {
        if (!slot_ || now < next_sync_) return;
        next_sync_ = now + std::chrono::milliseconds{50};
        gear_.held = held;
        if (pending_swing_) {
            // Start the short visibility lifetime when the committed edit
            // reaches the room, not before a potentially slow disk flush.
            if (ready && listed_) {
                if (!++gear_.swing) ++gear_.swing;
                gear_.hand = *pending_swing_;
                gear_.started = now;
            }
            pending_swing_.reset();
        }
        const auto current = room_.exchange(*slot_, listed_, ready, pose, messages, now, gear_);
        // Remove departures across all slots before any addition. A reconnect
        // can claim a different slot with the same UUID between two snapshots.
        for (std::size_t i = 0; i < current.size(); ++i) {
            auto& previous = seen_[i];
            if (!previous.entity ||
                (current[i].listed && current[i].entity == previous.entity)) continue;
            if (spawned_[i]) wire.remove_entity(out, previous);
            wire.remove_info(out, previous);
            previous = {};
            spawned_[i] = false;
        }
        if (!ready) return;
        if (self_listed_ != listed_) {
            wire.update_listing(out, current[*slot_], false);
            self_listed_ = listed_;
        }
        for (std::size_t i = 0; i < current.size(); ++i) {
            const auto& peer = current[i];
            if (i == *slot_ || !peer.listed) continue;
            auto& previous = seen_[i];
            if (!previous.entity) wire.update_listing(out, peer, true);
            const bool inside = wire.in_window(peer.pose, center_x, center_z, pose, spawned_[i]);
            if (!inside && spawned_[i]) wire.remove_entity(out, peer);
            if (inside && !spawned_[i]) wire.add_entity(out, peer);
            if (inside && spawned_[i] && changed(previous.pose, peer.pose)) wire.sync_entity(out, peer, previous.pose);
            if constexpr (requires { wire.equipment(out, peer, previous, true, now); }) {
                if (inside) wire.equipment(out, peer, previous, spawned_[i], now);
            }
            spawned_[i] = inside;
            previous = peer;
        }
    }

private:
    static bool changed(const Pose& a, const Pose& b) {
        return a.x != b.x || a.y != b.y || a.z != b.z || a.yaw != b.yaw || a.pitch != b.pitch;
    }

    PresenceRoom& room_;
    std::optional<std::size_t> slot_;
    bool listed_ = false;
    bool self_listed_ = false;
    Clock::time_point next_sync_{};
    Equipment gear_{};
    std::optional<Hand> pending_swing_;
    PresenceRoom::Frame seen_{};
    std::array<bool, PresenceRoom::max_sessions> spawned_{};
};

}  // namespace mc::net::preview
