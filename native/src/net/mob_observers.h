#pragma once

#include <algorithm>
#include <cstdint>
#include <iterator>
#include <map>
#include <memory>
#include <span>
#include <unordered_map>
#include <vector>

#include "play_chunk_scope.h"
#include "play_state.h"
#include "../world/mobs.h"
#include "../world/mob_head.h"
#include "../world/mob_identity.h"
#include "../world/villager.h"
#include "../world/wither.h"
#include <bit>
#include "../world/skeleton.h"
#include "../world/enderman.h"
#include "../world/blaze.h"
#include "../world/creeper.h"

namespace mc::net::mob_views {

using IdList = std::vector<std::int32_t>;
using Membership = std::shared_ptr<const IdList>;

struct Track {
    double x = 0, y = 0, z = 0;
    float yaw = 0, health = 0;
    std::uint32_t flags = 0;
    bool seen = false;
    int cx = 0, cz = 0;
    std::size_t row = 0;
    std::size_t offset = 0, length = 0;
    mc::mobs::HeadItem head;
    mc::mobs::villager::Appearance resident;
    mc::mobs::wither::Meta boss;
};

struct Registry {
    std::unordered_map<std::uint32_t, Track> entries;
    std::uint64_t generation = 1;
    bool deferred = false;
};

inline bool contains(const Membership& ids, std::int32_t id) {
    return ids && std::binary_search(ids->begin(), ids->end(), id);
}

using mc::mobs::mob_entity_uuid;

inline void append_shulker(WriteBuffer& frame,const mc_mob_view& mob) {
    WriteBuffer payload;
    payload.append_varint(static_cast<int>(mob.wire_id));
    payload.append_u8(17); // Shulker.DATA_PEEK_ID, vanilla byte interpolated by the client
    payload.append_varint(0);
    payload.append_u8(mob.flags & MC_MOB_SHULKER_OPEN ? 100 : 0);
    payload.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

inline void append_ghast_charging(WriteBuffer& frame, std::int32_t wire, bool charging) {
    // This type's slot 16 has the same Boolean serializer as AgeableMob.
    append_play_mob_age(frame,wire,charging);
}

inline void append_blaze_charging(WriteBuffer& frame, std::int32_t wire, bool charging) {
    WriteBuffer payload;
    payload.append_varint(wire);
    payload.append_u8(16); // Blaze.DATA_FLAGS_ID, bit 0
    payload.append_varint(0); // byte
    payload.append_u8(charging ? 1 : 0);
    payload.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

inline constexpr std::uint32_t entity_flag_mask =
    MC_MOB_FLAG_GLOWING | MC_MOB_FLAG_BURNING | MC_MOB_FLAG_INVISIBLE;

inline constexpr std::uint32_t dragon_phase(std::uint32_t flags) noexcept {
    return (flags >> MC_MOB_DRAGON_PHASE_SHIFT) & 255u;
}

inline std::uint8_t entity_flags(std::uint32_t flags) noexcept {
    return static_cast<std::uint8_t>(((flags & MC_MOB_FLAG_GLOWING) ? kPlayEntityFlagGlowing : 0) |
                                     ((flags & MC_MOB_FLAG_INVISIBLE) ? kPlayEntityFlagInvisible : 0) |
                                     ((flags & MC_MOB_FLAG_BURNING) ? kPlayEntityFlagOnFire : 0));
}

inline constexpr unsigned enderman_flags=MC_MOB_FLAG_SCREAMING | MC_MOB_FLAG_STARED;
inline void append_enderman(WriteBuffer& frame,const mc_mob_view& v) {
    WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(v.wire_id));
    payload.append_u8(17); // DATA_CREEPY
    payload.append_varint(8);
    payload.append_u8((v.flags & MC_MOB_FLAG_SCREAMING) ? 1 : 0);
    payload.append_u8(18); // DATA_STARED_AT
    payload.append_varint(8);
    payload.append_u8((v.flags & MC_MOB_FLAG_STARED) ? 1 : 0);
    payload.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

inline constexpr unsigned bow_flags=MC_MOB_FLAG_DRAWING | MC_MOB_FLAG_AGGRESSIVE;
inline void append_bow_pose(WriteBuffer& frame,const mc_mob_view& v) {
    WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(v.wire_id));
    payload.append_u8(8); // LivingEntity using main hand
    payload.append_varint(0);
    payload.append_u8((v.flags & MC_MOB_FLAG_DRAWING) ? 1 : 0);
    payload.append_u8(15); // Mob.DATA_MOB_FLAGS_ID, aggressive
    payload.append_varint(0);
    payload.append_u8((v.flags & MC_MOB_FLAG_AGGRESSIVE) ? 4 : 0);
    payload.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

inline constexpr unsigned creeper_flags = MC_MOB_FLAG_SWELLING | MC_MOB_FLAG_POWERED | MC_MOB_FLAG_IGNITED;
inline void append_creeper(WriteBuffer& frame,const mc_mob_view& v) {
    WriteBuffer payload;
    payload.append_varint(static_cast<int>(v.wire_id));
    payload.append_u8(16);
    payload.append_varint(1);
    payload.append_varint((v.flags & MC_MOB_FLAG_SWELLING) ? 1 : -1);
    payload.append_u8(17);
    payload.append_varint(8);
    payload.append_u8((v.flags & MC_MOB_FLAG_POWERED) ? 1 : 0);
    payload.append_u8(18);
    payload.append_varint(8);
    payload.append_u8((v.flags & MC_MOB_FLAG_IGNITED) ? 1 : 0);
    payload.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

inline void append_head(WriteBuffer& frame, std::int32_t wire, const mc::mobs::HeadItem& item) {
    WriteBuffer payload;
    payload.append_varint(wire);
    payload.append_u8(5); // EquipmentSlot.HEAD, final entry
    if (item) payload.append(item->data(), item->size());
    else payload.append_u8(0);
    packet_append(frame,kPlayClientboundSetEquipment,payload.data(),payload.size());
}

inline void append_villager(WriteBuffer& frame, std::uint32_t wire, const mc::mobs::villager::Appearance& data) {
    WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(wire));
    payload.append_u8(17); // AbstractVillager.DATA_UNHAPPY_COUNTER
    payload.append_varint(1);
    payload.append_varint(data.shake);
    payload.append_u8(18); // Villager.DATA_VILLAGER_DATA
    payload.append_varint(18);
    payload.append_varint(data.kind);
    payload.append_varint(data.job);
    payload.append_varint(data.level);
    payload.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

inline void append_wither(WriteBuffer& frame,std::uint32_t wire,float health,const mc::mobs::wither::Meta& boss) {
    WriteBuffer payload;
    payload.append_varint(static_cast<int>(wire));
    payload.append_u8(9);
    payload.append_varint(3);
    payload.append_i32(std::bit_cast<std::int32_t>(health));
    for (int i=0;i<4;++i) {
        payload.append_u8(static_cast<std::uint8_t>(16+i));
        payload.append_varint(1);
        payload.append_varint(i==3 ? boss.ticks : boss.targets[i]);
    }
    payload.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
}

inline bool append_mob_spawn_frame(mc::net::WriteBuffer& frame, const mc_mob_view& v,
                                   const mc::mobs::villager::Appearance& resident = {},
                                   const mc::mobs::wither::Meta& boss = {}) {
    if (v.wire_id == 0U || v.wire_id > 0x7FFFFFFFU || v.net_type <= 0) {
        return false;
    }
    std::uint8_t uuid[16] = {};
    if (resident.id) resident.uuid(uuid);
    else mob_entity_uuid(v.wire_id, uuid);
    mc::net::PlayAddEntityTemplate tpl;
    if (!mc::net::play_add_entity_template_init(
            tpl, static_cast<std::int32_t>(v.wire_id), uuid, v.net_type)) {
        return false;
    }
    mc::net::append_play_add_entity(frame, tpl, v.x, v.y, v.z, v.yaw, v.pitch);
    if (resident.id) append_villager(frame,v.wire_id,resident);
    if (v.net_type==mc::mobs::wither::type) append_wither(frame,v.wire_id,static_cast<float>(v.health),boss);
    if (v.net_type == 117 && (v.flags & MC_MOB_SLIME_MEDIUM)) {
        WriteBuffer payload;
        payload.append_varint(static_cast<std::int32_t>(v.wire_id));
        payload.append_u8(16); // Slime.DATA_SIZE_ID
        payload.append_varint(1); // VarInt
        payload.append_varint(2);
        payload.append_u8(0xff);
        packet_append(frame,kPlayClientboundSetEntityData,payload.data(),payload.size());
    }
    if (v.net_type == 43) {
        append_play_dragon(frame, static_cast<int>(v.wire_id), static_cast<float>(v.health),
                           static_cast<int>(dragon_phase(v.flags)));
    }
    if (v.net_type==mc::mobs::enderman::type && (v.flags & enderman_flags))
        append_enderman(frame,v);
    if (v.net_type==146) {
        constexpr PlayEquipmentItem sword{0,-1,1,921}; // stone_sword, main hand, registry 774
        const auto id=static_cast<std::int32_t>(v.wire_id);
        append_play_set_equipment_for(id,frame,id,&sword,1);
    } else if (mc::mobs::skeleton::archer(v.net_type)) {
        constexpr PlayEquipmentItem bow{0,-1,1,894}; // main hand, registry 774
        const auto id=static_cast<std::int32_t>(v.wire_id);
        append_play_set_equipment_for(id,frame,id,&bow,1);
        if (v.flags & bow_flags) append_bow_pose(frame,v);
    }
    if (v.net_type == mc::mobs::creeper::type && (v.flags & creeper_flags)) append_creeper(frame,v);
    if (v.net_type == 112 && (v.flags & MC_MOB_SHULKER_OPEN)) append_shulker(frame,v);
    if (v.net_type == 57 && (v.flags & MC_MOB_FLAG_CHARGING))
        append_ghast_charging(frame,static_cast<int>(v.wire_id),true);
    if (v.net_type == mc::mobs::blaze::type && (v.flags & MC_MOB_FLAG_CHARGING))
        append_blaze_charging(frame,static_cast<int>(v.wire_id),true);
    if (const auto flags=entity_flags(v.flags))
        append_play_entity_flags(frame,static_cast<std::int32_t>(v.wire_id),flags);
    if (v.flags & (MC_MOB_FLAG_BABY | MC_MOB_FLAG_COLD_CHICKEN | MC_MOB_FLAG_WARM_CHICKEN)) {
        const int variant = (v.flags & MC_MOB_FLAG_COLD_CHICKEN) ? 0 :
                            (v.flags & MC_MOB_FLAG_WARM_CHICKEN) ? 2 : -1;
        append_play_mob_age(frame,static_cast<std::int32_t>(v.wire_id),(v.flags & MC_MOB_FLAG_BABY) != 0,variant);
    }
    return true;
}

// The host writes each movement/status packet once. Observers with equal
// published chunk scopes share the filtered output and immutable membership.
// On most ticks neither the observer nor a mob has changed chunk. In that
// case the previous membership remains valid, including an empty one.
class Publication {
    struct Group {
        Membership current, previous;
        WriteBuffer frame;
        bool built = false;
    };
    const Registry& registry_;
    const std::span<const mc_mob_view> views_;
    const WriteBuffer& changes_;
    std::map<PlayChunkScope, Group> groups_;

    Membership collect(PlayChunkScope scope) const {
        auto ids = std::make_shared<IdList>();
        for (const auto& [id, track] : registry_.entries) {
            if (scope.contains(track.cx, track.cz)) ids->push_back(static_cast<std::int32_t>(id));
        }
        std::sort(ids->begin(), ids->end());
        return ids;
    }

public:
    Publication(const Registry& registry, std::span<const mc_mob_view> views, const WriteBuffer& changes)
        : registry_(registry), views_(views), changes_(changes) {}

    const WriteBuffer& frame(PlayChunkScope scope, const Membership& previous, bool rescan,
                             Membership& next) {
        if (!rescan && previous && previous->size() == views_.size()) {
            next = previous;
            return changes_;
        }
        auto& group = groups_[scope];
        if (!group.current) group.current = !rescan && previous ? previous : collect(scope);
        next = group.current;
        const bool same = previous == next || (previous && *previous == *next);
        if (same && (changes_.size() == 0 || next->size() == views_.size())) return changes_;
        if (group.built && (group.previous == previous ||
                (same && group.previous == next))) return group.frame;

        auto& output = group.frame;
        output.clear();
        if (!same && previous && !previous->empty()) {
            IdList removed;
            std::set_difference(previous->begin(), previous->end(), next->begin(), next->end(),
                                std::back_inserter(removed));
            if (!removed.empty()) append_play_remove_entities(output, removed.data(), removed.size());
        }
        for (const auto id : *next) {
            const auto& track = registry_.entries.at(static_cast<std::uint32_t>(id));
            if (!same && !contains(previous, id)) {
                append_mob_spawn_frame(output, views_[track.row], track.resident, track.boss);
                if (track.head) append_head(output, id, track.head);
            } else if (track.length != 0) {
                output.append(changes_.data() + track.offset, track.length);
            }
        }
        group.built = true;
        group.previous = same ? next : previous;
        return output;
    }
};

} // namespace mc::net::mob_views
