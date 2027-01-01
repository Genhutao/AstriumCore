#pragma once

#include <bit>
#include <cmath>
#include "play_state.h"
#include "packet.h"
#include "../world/projectiles.h"

namespace mc::net::arrow_packets {
using projectiles::Arrow;

inline float yaw(const Arrow& a) {
    return static_cast<float>(std::atan2(a.vx,a.vz) * 57.29577951308232);
}
inline float pitch(const Arrow& a) {
    return static_cast<float>(std::atan2(a.vy,std::hypot(a.vx,a.vz)) * 57.29577951308232);
}

inline void metadata(WriteBuffer& frame, const Arrow& a) {
    WriteBuffer data;
    data.append_varint(a.id);
    data.append_u8(0); data.append_u8(0); data.append_u8((a.flags & projectiles::kBurning) ? 1 : 0);
    if (a.egg() && (a.flags & (projectiles::kColdEgg | projectiles::kWarmEgg))) {
        // ThrownItemProjectile.DATA_ITEM_STACK. Ordinary eggs use the prototype.
        data.append_u8(8); data.append_varint(7);
        data.append_varint(1);
        data.append_varint((a.flags & projectiles::kColdEgg) ? 1032 : 1033);
        data.append_varint(0); data.append_varint(0);
    } else if (!a.throwable()) {
        data.append_u8(8); data.append_u8(0); data.append_u8((a.flags & projectiles::kCritical) ? 1 : 0);
        if (a.pierce_level() || a.clear_pierce) {
            data.append_u8(9); data.append_u8(0); data.append_u8(static_cast<std::uint8_t>(a.pierce_level()));
        }
        data.append_u8(10); data.append_u8(8); data.append_u8(a.grounded() ? 1 : 0);
        if (a.mob_effect>=1 && a.mob_effect<=3) {
            constexpr int colors[]={0,9154528,8889187,4738376};
            data.append_u8(11); data.append_varint(1); data.append_varint(colors[a.mob_effect]);
        }
    }
    data.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,data.raw());
}

// Water-coloured glass splash. Send together with removal to the viewers
// that actually saw this projectile, respecting world and plugin visibility.
inline void bottle_splash(WriteBuffer& frame, const Arrow& a) {
    const auto coordinate = [](double x) {
        return static_cast<std::uint64_t>(static_cast<int>(std::floor(x)));
    };
    const auto pos = ((coordinate(a.x) & 0x3ffffffULL) << 38)
                   | ((coordinate(a.z) & 0x3ffffffULL) << 12) | (coordinate(a.y) & 0xfffULL);
    WriteBuffer event;
    event.append_i32(2002);
    event.append_i64(std::bit_cast<std::int64_t>(pos));
    event.append_i32(-13083194);
    event.append_u8(0);
    packet_append(frame, 0x2d, event.raw());
}

inline void spawn(WriteBuffer& frame, const Arrow& a, int owner) {
    WriteBuffer data;
    data.append_varint(a.id);
    data.append(a.uuid.data(),a.uuid.size());
    data.append_varint(a.type());
    data.append_i64(std::bit_cast<std::int64_t>(a.x));
    data.append_i64(std::bit_cast<std::int64_t>(a.y));
    data.append_i64(std::bit_cast<std::int64_t>(a.z));
    if (a.grounded()) data.append_u8(0);
    else append_play_lp_vec3(data,a.vx,a.vy,a.vz);
    data.append_u8(static_cast<std::uint8_t>(play_pack_degrees(pitch(a))));
    data.append_u8(static_cast<std::uint8_t>(play_pack_degrees(yaw(a))));
    data.append_u8(static_cast<std::uint8_t>(play_pack_degrees(yaw(a))));
    data.append_varint(owner);
    packet_append(frame,kPlayClientboundAddEntity,data.raw());
    metadata(frame,a);
}

inline void sync(WriteBuffer& frame, const Arrow& a) {
    const double v = a.grounded() ? 0.0 : 1.0;
    append_play_sync_entity_position(frame,a.id,a.x,a.y,a.z,v*a.vx,v*a.vy,v*a.vz,
                                     yaw(a),pitch(a),a.grounded());
}
} // namespace mc::net::arrow_packets
