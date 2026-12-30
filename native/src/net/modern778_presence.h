#pragma once

#include <algorithm>
#include <array>
#include <bit>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <limits>
#include <mutex>
#include <optional>

#include "modern778_preview.h"
#include "preview_presence.h"

namespace mc::net::modern778 {

class PresenceRoom final : public preview::PresenceRoom {};
static_assert(PresenceRoom::max_sessions == kMaxPreviewSessions);

class Presence {
    friend class preview::Presence;
    using Peer = PresenceRoom::Peer;
    using Clock = std::chrono::steady_clock;

public:
    explicit Presence(PresenceRoom& room, GameMode mode = GameMode::spectator, Release release = Release::v264)
        : tracker_(room), mode_(mode), release_(release) {}

    bool join(const GameProfile& profile, bool listed) {
        return tracker_.join(profile.id, profile.name, listed);
    }
    void set_listed(bool listed) { tracker_.set_listed(listed); }
    void swing(preview::Hand hand, Clock::time_point now) { tracker_.swing(hand, now); }

    void shift(WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
        tracker_.prune(*this, out, [&](const preview::Pose& p) { return in_window(p, cx, cz, {}, true); });
    }

    void sync(WriteBuffer& out, Clock::time_point now, bool ready, const preview::Pose& pose,
              std::int32_t center_x, std::int32_t center_z, const preview::Hands& held = {}) {
        tracker_.sync(*this, out, now, ready, pose, center_x, center_z, nullptr, held);
    }

private:
    static bool in_window(const preview::Pose& p, std::int32_t cx, std::int32_t cz,
                          const preview::Pose&, bool) {
        return std::abs(std::floor(p.x / 16.0) - cx) <= kPreviewRadius &&
               std::abs(std::floor(p.z / 16.0) - cz) <= kPreviewRadius;
    }

    void update_listing(WriteBuffer& out, const Peer& peer, bool add) const {
        WriteBuffer body;
        // 26.4 action bits: ADD_PLAYER, UPDATE_GAME_MODE, UPDATE_LISTED.
        body.append_u8(add ? 0x0d : 0x08);
        body.append_varint(1);
        body.append(peer.id.data(), peer.id.size());
        if (add) {
            body.append_varint(peer.length);
            body.append(peer.name.data(), peer.length);
            body.append_varint(0);
            body.append_varint(static_cast<std::int32_t>(mode_));
        }
        body.append_u8(peer.listed ? 1 : 0);
        packet_append(out, clientbound_play(release_, 0x48), body.raw());
    }

    void remove_info(WriteBuffer& out, const Peer& peer) const {
        WriteBuffer body;
        body.append_varint(1);
        body.append(peer.id.data(), peer.id.size());
        packet_append(out, clientbound_play(release_, 0x47), body.raw());
    }

    static void coordinates(WriteBuffer& body, const preview::Pose& p) {
        body.append_i64(std::bit_cast<std::int64_t>(p.x));
        body.append_i64(std::bit_cast<std::int64_t>(p.y));
        body.append_i64(std::bit_cast<std::int64_t>(p.z));
    }

    static std::uint8_t angle(float degrees) {
        const auto turn = std::fmod(static_cast<double>(degrees), 360.0);
        return static_cast<std::uint8_t>(static_cast<int>(std::floor(turn * (256.0 / 360.0))));
    }

    void add_entity(WriteBuffer& out, const Peer& peer) const {
        WriteBuffer body;
        body.append_varint(peer.entity);
        body.append(peer.id.data(), peer.id.size());
        body.append_varint(release_ == Release::v263 ? 159 : 161);  // EntityTypes.PLAYER
        coordinates(body, peer.pose);
        body.append_u8(0);  // LpVec3.ZERO
        body.append_u8(angle(peer.pose.pitch));
        body.append_u8(angle(peer.pose.yaw));
        body.append_u8(angle(peer.pose.yaw));
        body.append_varint(0);
        packet_append(out, 0x01, body.raw());
    }

    void sync_entity(WriteBuffer& out, const Peer& peer, const preview::Pose& previous) const {
        WriteBuffer body;
        body.append_varint(peer.entity);
        body.append_varint(0);  // PositionPath.Type.LINEAR
        coordinates(body, peer.pose);
        body.append_i32(std::bit_cast<std::int32_t>(peer.pose.yaw));
        body.append_i32(std::bit_cast<std::int32_t>(peer.pose.pitch));
        if (release_ == Release::v264) body.append_i32(std::bit_cast<std::int32_t>(peer.pose.yaw));  // head yaw
        body.append_u8(0);  // airborne preview player
        packet_append(out, clientbound_play(release_, 0x24), body.raw());
        if (release_ == Release::v263 && angle(peer.pose.yaw) != angle(previous.yaw)) {
            body.clear();
            body.append_varint(peer.entity);
            body.append_u8(angle(peer.pose.yaw));
            packet_append(out, 0x55, body.raw());
        }
    }

    void equipment(WriteBuffer& out, const Peer& peer, const Peer& previous, bool visible,
                   Clock::time_point now) const {
        preview::append_equipment(out, static_cast<std::int32_t>(release_), clientbound_play(release_, 0x69),
                                  clientbound_play(release_, 0x7c), peer, previous, visible, now);
    }

    void remove_entity(WriteBuffer& out, const Peer& peer) const {
        WriteBuffer body;
        body.append_varint(1);
        body.append_varint(peer.entity);
        packet_append(out, clientbound_play(release_, 0x4f), body.raw());
    }

    preview::Presence tracker_;
    const GameMode mode_;
    const Release release_;
};

}  // namespace mc::net::modern778
