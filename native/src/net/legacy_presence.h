#pragma once

#include <bit>
#include <cmath>
#include <cstdint>
#include <string_view>

#include "preview_presence.h"

namespace mc::net::legacy340 {

struct PresencePackets {
    std::int32_t update, unlist, spawn, remove, relative, absolute, head, player_type;
    std::int32_t equipment, animation, swing;
};

// Packet IDs from the pinned packet catalog. Player type IDs are validated
// independently against each matching stock JAR's built-in registry.
constexpr PresencePackets presence_packets(std::int32_t protocol) noexcept {
    switch (protocol) {
    case 340:
        return {0x2E, 0x00, 0x05, 0x32, 0x27, 0x4C, 0x36, 0, 0x3F, 0x06, 0x1D};
    case 393: case 401: case 404:
        return {0x30, 0x00, 0x05, 0x35, 0x29, 0x50, 0x39, 0, 0x42, 0x06, 0x27};
    case 477: case 480: case 485: case 490: case 498:
        return {0x33, 0x00, 0x05, 0x37, 0x29, 0x56, 0x3B, 0, 0x46, 0x06, 0x2A};
    case 573: case 575: case 578:
        return {0x34, 0x00, 0x05, 0x38, 0x2A, 0x57, 0x3C, 0, 0x47, 0x06, 0x2A};
    case 735: case 736:
        return {0x33, 0x00, 0x04, 0x37, 0x29, 0x56, 0x3B, 0, 0x47, 0x05, 0x2B};
    case 751: case 753: case 754:
        return {0x32, 0x00, 0x04, 0x36, 0x28, 0x56, 0x3A, 0, 0x47, 0x05, 0x2C};
    case 755: case 756:
        return {0x36, 0x00, 0x04, 0x3A, 0x2A, 0x61, 0x3E, 0, 0x50, 0x06, 0x2C};
    case 757: case 758:
        return {0x36, 0x00, 0x04, 0x3A, 0x2A, 0x62, 0x3E, 0, 0x50, 0x06, 0x2C};
    case 759:
        return {0x34, 0x00, 0x02, 0x38, 0x27, 0x63, 0x3C, 0, 0x50, 0x03, 0x2E};
    case 760:
        return {0x37, 0x00, 0x02, 0x3B, 0x29, 0x66, 0x3F, 0, 0x53, 0x03, 0x2F};
    case 761:
        return {0x36, 0x35, 0x02, 0x3A, 0x28, 0x64, 0x3E, 0, 0x51, 0x03, 0x2F};
    case 762: case 763:
        return {0x3A, 0x39, 0x03, 0x3E, 0x2C, 0x68, 0x42, 0, 0x55, 0x04, 0x2F};
    case 764:
        return {0x3C, 0x3B, 0x01, 0x40, 0x2D, 0x6B, 0x44, 122, 0x57, 0x03, 0x32};
    case 765:
        return {0x3C, 0x3B, 0x01, 0x40, 0x2D, 0x6D, 0x46, 124, 0x59, 0x03, 0x33};
    case 766: case 767:
        return {0x3E, 0x3D, 0x01, 0x42, 0x2F, 0x70, 0x48, 128, 0x5B, 0x03, 0x36};
    case 768:
        return {0x40, 0x3F, 0x01, 0x47, 0x30, 0x20, 0x4D, 148, 0x60, 0x03, 0x38};
    case 769:
        return {0x40, 0x3F, 0x01, 0x47, 0x30, 0x20, 0x4D, 147, 0x60, 0x03, 0x3A};
    case 770:
        return {0x3F, 0x3E, 0x01, 0x46, 0x2F, 0x1F, 0x4C, 148, 0x5F, 0x02, 0x3B};
    case 771: case 772:
        return {0x3F, 0x3E, 0x01, 0x46, 0x2F, 0x1F, 0x4C, 149, 0x5F, 0x02, 0x3C};
    case 773:
        return {0x44, 0x43, 0x01, 0x4B, 0x34, 0x23, 0x51, 151, 0x64, 0x02, 0x3C};
    case 774:
        return {0x44, 0x43, 0x01, 0x4B, 0x34, 0x23, 0x51, 155, 0x64, 0x02, 0x3C};
    case 775:
        return {0x46, 0x45, 0x01, 0x4D, 0x36, 0x23, 0x53, 155, 0x66, 0x02, 0x3F};
    case 776:
        return {0x46, 0x45, 0x01, 0x4D, 0x36, 0x23, 0x53, 156, 0x66, 0x02, 0x3F};
    case 777:
        return {0x47, 0x46, 0x01, 0x4E, 0x37, 0x23, 0x55, 159, 0x68, 0x7B, -1};
    case 778:
        return {0x48, 0x47, 0x01, 0x4F, 0x38, 0x24, 0x56, 161, 0x69, 0x7C, -1};
    default: return {};
    }
}

class Presence {
    friend class preview::Presence;
    using Peer = preview::PresenceRoom::Peer;
    using Pose = preview::Pose;
    using Clock = std::chrono::steady_clock;

public:
    Presence(preview::PresenceRoom& room, std::int32_t protocol)
        : tracker_(room), protocol_(protocol), packets_(presence_packets(protocol)) {}

    bool join(const preview::PlayerId& id, std::string_view name) {
        if (!packets_.update || !tracker_.join(id, name, protocol_ < 757)) return false;
        self_.id = id;
        self_.length = static_cast<std::uint8_t>(name.size());
        std::copy(name.begin(), name.end(), self_.name.begin());
        return true;
    }

    void spawn(WriteBuffer& out) const { update_listing(out, self_, true); }
    void settings(bool listed, bool chat) {
        tracker_.set_listed(listed);
        if (!chat && chat_) tracker_.mute();
        chat_ = chat;
    }

    std::string say(std::string_view text, Clock::time_point now) const {
        return tracker_.say(text, now);
    }

    void shift(WriteBuffer& out, std::int32_t cx, std::int32_t cz) {
        tracker_.prune(*this, out, [&](const Pose& p) { return in_terrain(p, cx, cz); });
    }

    bool is_swing(std::int32_t packet) const noexcept {
        return packets_.swing >= 0 && packet == packets_.swing;
    }

    void swing(preview::Hand hand, Clock::time_point now) {
        tracker_.swing(hand, now);
    }

    preview::PresenceRoom::Chat::Inbox sync(WriteBuffer& out, Clock::time_point now, bool ready, const Pose& pose,
                                           std::int32_t cx = 0, std::int32_t cz = 0, preview::Hands held = {}) {
        preview::PresenceRoom::Chat::Inbox messages;
        tracker_.sync(*this, out, now, ready, pose, cx, cz, chat_ ? &messages : nullptr, held);
        return messages;
    }

private:
    static bool in_terrain(const Pose& p, std::int32_t cx, std::int32_t cz) {
        return std::abs(std::floor(p.x / 16.0) - cx) <= 1 &&
               std::abs(std::floor(p.z / 16.0) - cz) <= 1;
    }

    static bool in_window(const Pose& p, std::int32_t cx, std::int32_t cz, const Pose& viewer, bool visible) {
        if (!in_terrain(p, cx, cz)) return false;
        // A four-block hysteresis band prevents churn at the visibility edge.
        const double dx = p.x - viewer.x, dy = p.y - viewer.y, dz = p.z - viewer.z;
        const double range = visible ? 28.0 : 24.0;
        return dx*dx + dy*dy + dz*dz <= range*range;
    }

    void update_listing(WriteBuffer& out, const Peer& peer, bool add) const {
        // Older clients have no local UPDATE_LISTED action. The local profile
        // stays present on that client while privacy still applies to peers.
        if (!add && protocol_ < 761) return;
        WriteBuffer body;
        body.append_u8(protocol_ < 761 ? 0 : add ? 0x0d : 0x08);
        body.append_varint(1);
        body.append(peer.id.data(), peer.id.size());
        if (add) {
            body.append_varint(peer.length);
            body.append(peer.name.data(), peer.length);
            body.append_varint(0);  // offline, no profile properties
            body.append_varint(1);  // creative
        }
        if (protocol_ >= 761) {
            body.append_u8(peer.listed ? 1 : 0);
        } else {
            body.append_varint(0);  // ping
            body.append_u8(0);      // no display name
            if (protocol_ >= 759) body.append_u8(0);  // no profile key
        }
        packet_append(out, packets_.update, body.raw());
    }

    void remove_info(WriteBuffer& out, const Peer& peer) const {
        WriteBuffer body;
        if (protocol_ < 761) body.append_varint(4);  // REMOVE_PLAYER
        body.append_varint(1);
        body.append(peer.id.data(), peer.id.size());
        packet_append(out, protocol_ < 761 ? packets_.update : packets_.unlist, body.raw());
    }

    static void coordinates(WriteBuffer& body, const Pose& p) {
        body.append_i64(std::bit_cast<std::int64_t>(p.x));
        body.append_i64(std::bit_cast<std::int64_t>(p.y));
        body.append_i64(std::bit_cast<std::int64_t>(p.z));
    }

    static std::uint8_t angle(float degrees) {
        return static_cast<std::uint8_t>(static_cast<int>(
            std::floor(std::fmod(static_cast<double>(degrees), 360.0) * (256.0 / 360.0))));
    }

    void add_entity(WriteBuffer& out, const Peer& peer) const {
        WriteBuffer body;
        body.append_varint(peer.entity);
        body.append(peer.id.data(), peer.id.size());
        if (protocol_ >= 764) body.append_varint(packets_.player_type);
        coordinates(body, peer.pose);
        if (protocol_ < 764) {
            body.append_u8(angle(peer.pose.yaw));
            body.append_u8(angle(peer.pose.pitch));
            if (protocol_ < 573) body.append_u8(0xff);  // end of entity metadata
        } else {
            if (protocol_ >= 773) body.append_u8(0);  // LpVec3.ZERO
            body.append_u8(angle(peer.pose.pitch));
            body.append_u8(angle(peer.pose.yaw));
            body.append_u8(angle(peer.pose.yaw));
            body.append_varint(0);
            if (protocol_ < 773) {
                for (int i = 0; i < 3; ++i) body.append_u16(0);
            }
        }
        packet_append(out, packets_.spawn, body.raw());
    }

    void sync_entity(WriteBuffer& out, const Peer& peer, const Pose& previous) const {
        const auto& p = peer.pose;
        const auto fixed = [](double value) { return std::floor(value * 4096.0 + .5); };
        const std::array delta{fixed(p.x) - fixed(previous.x), fixed(p.y) - fixed(previous.y),
                               fixed(p.z) - fixed(previous.z)};
        const bool relative = std::ranges::all_of(delta, [](double d) { return d >= -32768 && d <= 32767; });
        const bool turn = angle(p.yaw) != angle(previous.yaw);
        if (!turn && angle(p.pitch) == angle(previous.pitch) &&
            delta[0] == 0 && delta[1] == 0 && delta[2] == 0) return;
        WriteBuffer body;
        body.append_varint(peer.entity);
        if (relative) {
            if (protocol_ >= 777) body.append_varint(0);  // airborne, linear delta without steps
            for (const auto d : delta) body.append_u16(static_cast<std::uint16_t>(static_cast<int>(d)));
        } else {
            if (protocol_ >= 777) body.append_varint(0);  // PositionPath.LINEAR
            coordinates(body, p);
            if (protocol_ >= 768 && protocol_ < 777) {
                for (int i = 0; i < 3; ++i) body.append_i64(0);  // zero velocity
            }
        }
        if (!relative && protocol_ >= 768) {
            body.append_i32(std::bit_cast<std::int32_t>(p.yaw));
            body.append_i32(std::bit_cast<std::int32_t>(p.pitch));
            if (protocol_ >= 778) body.append_i32(std::bit_cast<std::int32_t>(p.yaw));
        } else {
            body.append_u8(angle(p.yaw));
            body.append_u8(angle(p.pitch));
        }
        if (!relative || protocol_ < 777) body.append_u8(0);  // onGround
        packet_append(out, relative ? packets_.relative : packets_.absolute, body.raw());
        if (turn && (relative || protocol_ < 778)) {
            body.clear();
            body.append_varint(peer.entity);
            body.append_u8(angle(p.yaw));
            packet_append(out, packets_.head, body.raw());
        }
    }

    void equipment(WriteBuffer& out, const Peer& peer, const Peer& previous, bool visible,
                   Clock::time_point now) const {
        preview::append_equipment(out, protocol_, packets_.equipment, packets_.animation, peer, previous, visible, now);
    }

    void remove_entity(WriteBuffer& out, const Peer& peer) const {
        WriteBuffer body;
        if (protocol_ != 755) body.append_varint(1);  // 1.17 removed one entity per frame
        body.append_varint(peer.entity);
        packet_append(out, packets_.remove, body.raw());
    }

    preview::Presence tracker_;
    const std::int32_t protocol_;
    const PresencePackets packets_;
    Peer self_{};
    bool chat_ = true;
};

}  // namespace mc::net::legacy340
