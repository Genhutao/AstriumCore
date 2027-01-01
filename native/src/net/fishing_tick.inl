// Included by acceptor.cpp. Casts and their Java callbacks run on the host
// tick. Build no socket frames until the player and chunk trackers have run.
namespace fishing {
constexpr int bobber_type=156;

struct Motion {
    double x,y,z,vx,vy,vz;
    bool operator==(const Motion&) const = default;
    bool valid() const {
        return std::abs(x)<30000000. && std::abs(z)<30000000. && std::abs(y)<30000000. &&
               std::abs(vx)<100. && std::abs(vy)<100. && std::abs(vz)<100.;
    }
};

struct Line {
    PlaySlotPtr owner;
    std::uint64_t epoch{};
    int wire{},dimension{},hooked{};
    bool ready{},biting{},pulled{},awarded{};
    Motion motion{};
    std::uint64_t revision{};
    PlaySlotPtr target;

    bool live() const {
        return available_for_combat(owner) && owner->player_ready && owner->dimension==dimension &&
               owner->player_epoch==epoch && !combat_has_pending_teleport(owner->entity_id);
    }
    bool in_range(const Motion& pos) const {
        const auto p=play_slot_position(owner);
        const auto x=pos.x-p.x,y=pos.y-p.y,z=pos.z-p.z;
        // One flight step of tolerance before the Java distance check retires a line.
        return x*x+y*y+z*z<=36.*36.;
    }
};

thread_local std::vector<Line> lines;
thread_local bool refresh=false;

Line* get(int owner) {
    for (auto& line:lines) if (line.owner->entity_id==owner) return &line;
    return nullptr;
}

int stage(int owner,int wire,int dimension,const Motion& at,int hooked,bool biting) {
    if (owner<=0 || wire<0 || dimension<0 || dimension>2 || hooked< -2 ||
        hooked==owner || hooked==std::numeric_limits<int>::max()) return 0;
    auto* line=get(owner);
    if (hooked==-1) {
        if (!line || wire<=0 || line->wire!=wire) return 0;
        // A listener may cast again within this same tick. Retire the old
        // identity immediately but let the normal viewer pass remove it.
        lines.erase(lines.begin()+(line-lines.data()));
        refresh=true;
        return wire;
    }
    if (!at.valid()) return 0;
    if (!wire) {
        if (line) return 0;
        Line created{};
        created.owner=play_slot_by_entity(owner);
        if (!created.owner) return 0;
        created.epoch=created.owner->player_epoch.load(std::memory_order_acquire);
        created.dimension=dimension;
        if (!created.live() || !created.in_range(at)) return 0;
        created.wire=static_cast<int>(mc_entity_alloc_id());
        if (created.wire<=0) return 0;
        lines.push_back(std::move(created));
        line=&lines.back();
        if (hooked==-2) return line->wire; // reservation during cancellable events only
    } else if (!line || line->wire!=wire || hooked==-2 || dimension!=line->dimension ||
               !line->live() || !line->in_range(at)) return 0;
    if (!line->ready || at!=line->motion) ++line->revision;
    if (line->hooked!=hooked) {
        line->target=hooked>0 ? play_slot_by_entity(hooked) : PlaySlotPtr{};
        line->hooked=hooked;
        line->pulled=false;
    }
    line->biting=biting;
    line->motion=at;
    line->ready=true;
    return line->wire;
}

void forget(WriteBuffer& frame,std::vector<FishingWatch>& prior) {
    if (prior.empty()) return;
    static thread_local std::vector<std::int32_t> removed;
    removed.clear();
    for (const auto& watch:prior) removed.push_back(watch.wire);
    append_play_remove_entities(frame,removed.data(),removed.size());
    prior.clear();
}

bool sees_target(const PlaySlot& peer,const Line& line) {
    if (line.target) return &peer==line.target.get() || player_pair_locked(peer,*line.target);
    return sees_mob_locked(peer,line.dimension,line.hooked) ||
           item_views::contains(peer.visible_items,line.hooked);
}

void spawn(WriteBuffer& frame,const Line& line) {
    std::uint8_t uuid[16]{};
    mob_views::mob_entity_uuid(static_cast<std::uint32_t>(line.wire),uuid);
    uuid[2]='F'; uuid[3]='I'; uuid[4]='S'; uuid[5]='H';
    const auto& p=line.motion;
    WriteBuffer data;
    data.append_varint(line.wire);
    data.append(uuid,sizeof(uuid));
    data.append_varint(bobber_type);
    end_world::write_number(data,p.x);
    end_world::write_number(data,p.y);
    end_world::write_number(data,p.z);
    append_play_lp_vec3(data,p.vx,p.vy,p.vz);
    data.append_u8(0); data.append_u8(0); data.append_u8(0);
    data.append_varint(line.owner->entity_id);
    packet_append(frame,kPlayClientboundAddEntity,data.raw());
}

void metadata(WriteBuffer& frame,const FishingWatch& watch) {
    WriteBuffer data;
    data.append_varint(watch.wire);
    data.append_u8(8); data.append_varint(1); data.append_varint(watch.hooked ? watch.hooked+1 : 0);
    data.append_u8(9); data.append_varint(8); data.append_u8(watch.biting ? 1 : 0);
    data.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,data.raw());
}

// Return true when the final removal still needs to reach this viewer.
bool publish(const PlaySlotPtr& peer) {
    if (!peer || peer->closed) return false;
    std::lock_guard guard(peer->mob_publish_mutex);
    auto& prior=peer->published_bobbers;
    if (!peer->player_ready || peer->respawning || peer->portal_travel_pending || peer->mob_scope.radius<=0)
        return !prior.empty();
    static thread_local std::vector<FishingWatch> next;
    static thread_local std::vector<std::int32_t> removed;
    static thread_local WriteBuffer frame;
    frame.clear(); next.clear(); removed.clear();
    std::size_t i=0;
    // IDs are allocated in increasing order. Each viewer and active set is
    // traversed once. A hidden owner or target never leaks its wire ID.
    for (const auto& line:lines) {
        const auto& p=line.motion;
        if (peer->dimension!=line.dimension ||
            (peer!=line.owner && !player_pair_locked(*peer,*line.owner)) ||
            !peer->mob_scope.contains(static_cast<int>(std::floor(p.x))>>4,
                                      static_cast<int>(std::floor(p.z))>>4)) continue;
        while (i<prior.size() && prior[i].wire<line.wire) removed.push_back(prior[i++].wire);
        const auto* was=i<prior.size() && prior[i].wire==line.wire ? &prior[i++] : nullptr;
        const int target=line.hooked && sees_target(*peer,line) ? line.hooked : 0;
        auto& watch=next.emplace_back(FishingWatch{line.wire,target,line.revision,line.biting});
        if (!was) spawn(frame,line);
        else if (was->revision!=watch.revision)
            append_play_sync_entity_position(frame,line.wire,p.x,p.y,p.z,p.vx,p.vy,p.vz,0,0,false);
        if (!was || was->hooked!=target || was->biting!=line.biting) metadata(frame,watch);
    }
    while (i<prior.size()) removed.push_back(prior[i++].wire);
    append_play_remove_entities(frame,removed.data(),removed.size());
    if (!frame.empty() && !play_slot_send_frame(peer,frame)) return !prior.empty();
    prior.swap(next);
    return false;
}

void tick() {
    if (lines.empty() && !refresh) return;
    std::erase_if(lines,[](const Line& l){ return !l.ready || !l.live() || !l.in_range(l.motion); });
    refresh=false;
    for (const auto& peer:play_slots_snapshot_all()) refresh |= publish(peer);
}

bool pull(int owner,int target,double ax,double ay,double az) {
    auto* line=get(owner);
    if (!line || !line->ready || line->pulled || !line->live() || !line->in_range(line->motion) ||
        target<=0 || line->hooked!=target || !(std::abs(ax)<=4. && std::abs(ay)<=4. && std::abs(az)<=4.))
        return false;
    const auto nearby=[&](double x,double y,double z) {
        const auto& p=line->motion;
        return std::abs(x-p.x)<=4. && std::abs(y-p.y)<=8. && std::abs(z-p.z)<=4.;
    };
    if (const auto& player=line->target) {
        if (!available_for_combat(player) || player->dimension!=line->dimension ||
            combat_has_pending_teleport(target)) return false;
        const auto at=play_slot_position(player);
        if (!nearby(at.x,at.y,at.z)) return false;
        {
            std::lock_guard guard(line->owner->mob_publish_mutex);
            if (!player_pair_locked(*line->owner,*player)) return false;
        }
        const int slot=host_player_slot(target);
        if (slot<0 || !(mc_entity_health(slot)>0)) return false;
        const auto old=read_player_motion(slot);
        const CombatMotion motion{old.x+ax,old.y+ay,old.z+az};
        write_player_motion(slot,motion);
        entity_track_knockback(target,owner,motion);
    } else {
        const auto id=static_cast<std::uint32_t>(target);
        int world=-1;
        mc_mob_view mob{};
        if (mc::mobs::lookup(id,world,mob)) {
            if (world!=line->dimension || !(mob.health>0) || !nearby(mob.x,mob.y,mob.z) ||
                !sees_mob(line->owner,world,target) ||
                !mc::mobs::replace_motion(mob,mob.vx+ax,mob.vy+ay,mob.vz+az)) return false;
        } else {
            const auto slot=mc_itemdrop_slot_of_entity_id(id);
            mc_itemdrop_view drop{};
            if (slot<0 || !mc_itemdrop_view_at(slot,&drop) || drop.entity_id!=id ||
                drop_dimension(drop)!=line->dimension || !nearby(drop.x,drop.y,drop.z)) return false;
            {
                std::lock_guard guard(line->owner->mob_publish_mutex);
                if (!item_views::contains(line->owner->visible_items,target)) return false;
            }
            if (mc_itemdrop_set_velocity(slot,drop.vx+ax,drop.vy+ay,drop.vz+az)!=MC_ITEMDROP_OK) return false;
        }
    }
    line->pulled=true;
    return true;
}

bool award(int owner,int amount) {
    auto* line=get(owner);
    if (!line || !line->ready || line->awarded || !line->live() || amount<=0) return false;
    const auto pos=play_slot_position(line->owner);
    experience::RewardTicket ticket;
    if (!ticket.reserve(line->dimension,line->owner->uuid,pos.x,pos.y+.5,pos.z)) return false;
    ticket.commit(amount,experience::SpawnReason::fishing);
    line->awarded=true;
    return true;
}
} // namespace fishing
