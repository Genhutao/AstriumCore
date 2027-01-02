// Included by acceptor.cpp, host tick only. Reserve before cancellable events,
// then expose the entity only after both callbacks and exact hand validation.
namespace firework {
constexpr int rocket_type=53, rocket_item=1242, launch_sound=601;
constexpr int angled=512, duration_mask=angled-1;
struct Boost {
    PlaySlotPtr owner;
    std::uint64_t epoch{};
    int wire{},dimension{},item{};
    bool ready{},burst{},fresh{true};
    double x{},y{},z{};

    bool live() const {
        return available_for_combat(owner) && owner->player_ready && owner->dimension==dimension &&
               owner->player_epoch==epoch;
    }
};

thread_local std::vector<Boost> boosts;
thread_local bool refresh=false;

// Item encoding: 0 = unpatched, otherwise duration + 1; bit 9 is shot_at_angle.
int stage(int owner,int wire,int dimension,int action,int item) {
    if (owner<=0 || owner==std::numeric_limits<int>::max() || wire<0 ||
        dimension<0 || dimension>2 || item<0 || item>=angled*2 || (item&duration_mask)>256) return 0;
    if (action==0) {
        if (wire || boosts.size()>=4096) return 0;
        int count=0;
        for (const auto& b:boosts) if (b.owner->entity_id==owner && ++count>=16) return 0;
        Boost created{};
        created.owner=play_slot_by_entity(owner);
        if (!created.owner) return 0;
        created.dimension=dimension;
        created.epoch=created.owner->player_epoch.load(std::memory_order_acquire);
        if (!created.live() || combat_has_pending_teleport(owner)) return 0;
        created.wire=static_cast<int>(mc_entity_alloc_id());
        if (created.wire<=0) return 0;
        boosts.push_back(std::move(created));
        return boosts.back().wire;
    }
    auto found=std::lower_bound(boosts.begin(),boosts.end(),wire,
        [](const Boost& b,int id){return b.wire<id;});
    if (found==boosts.end() || found->wire!=wire || found->owner->entity_id!=owner ||
        found->dimension!=dimension || found->burst) return 0;
    if (action==2) {
        refresh|=found->ready;
        boosts.erase(found);
        return wire;
    }
    if (!found->live()) return 0;
    if (action==3 && found->ready) found->burst=true;
    else if (action==1) {
        if (!found->ready && combat_has_pending_teleport(owner)) return 0;
        found->ready=true;
        found->item=item;
    } else return 0;
    return wire;
}

void forget(WriteBuffer& frame,std::vector<RocketWatch>& prior) {
    if (prior.empty()) return;
    static thread_local std::vector<std::int32_t> removed;
    removed.clear();
    for (const auto& watch:prior) removed.push_back(watch.wire);
    append_play_remove_entities(frame,removed.data(),removed.size());
    prior.clear();
}

void spawn(WriteBuffer& frame,const Boost& b) {
    std::uint8_t uuid[16]{};
    mob_views::mob_entity_uuid(static_cast<std::uint32_t>(b.wire),uuid);
    uuid[2]='R'; uuid[3]='O'; uuid[4]='C'; uuid[5]='K';
    WriteBuffer data;
    data.append_varint(b.wire);
    data.append(uuid,sizeof(uuid));
    data.append_varint(rocket_type);
    end_world::write_number(data,b.x);
    end_world::write_number(data,b.y);
    end_world::write_number(data,b.z);
    append_play_lp_vec3(data,0.,0.,0.);
    data.append_u8(0); data.append_u8(0); data.append_u8(0);
    data.append_varint(b.owner->entity_id);
    packet_append(frame,kPlayClientboundAddEntity,data.raw());
}

void metadata(WriteBuffer& frame,const Boost& b) {
    WriteBuffer data;
    data.append_varint(b.wire);
    data.append_u8(8); data.append_varint(7); // displayed rocket
    data.append_varint(1); data.append_varint(rocket_item);
    const int duration=b.item&duration_mask;
    data.append_varint(duration ? 1 : 0);
    data.append_varint(0);
    if (duration) {
        data.append_varint(67);
        data.append_varint(duration-1);
        data.append_varint(0); // no explosion patterns
    }
    // The vanilla client attaches to the owner's authoritative entity and
    // applies its boost in tick(). A second velocity packet doubles the impulse.
    data.append_u8(9); data.append_varint(19); data.append_varint(b.owner->entity_id+1);
    data.append_u8(10); data.append_varint(8); data.append_u8((b.item&angled) ? 1 : 0);
    data.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,data.raw());
}

bool publish(const PlaySlotPtr& peer) {
    if (!peer || peer->closed) return false;
    std::lock_guard guard(peer->mob_publish_mutex);
    auto& prior=peer->published_rockets;
    if (!peer->player_ready || peer->respawning || peer->portal_travel_pending || peer->mob_scope.radius<=0)
        return !prior.empty();
    static thread_local std::vector<RocketWatch> next;
    static thread_local std::vector<std::int32_t> removed;
    static thread_local WriteBuffer frame;
    frame.clear(); next.clear(); removed.clear();
    std::size_t i=0;
    for (const auto& b:boosts) {
        if (peer->dimension!=b.dimension ||
            (peer!=b.owner && !player_pair_locked(*peer,*b.owner)) ||
            !peer->mob_scope.contains(static_cast<int>(std::floor(b.x))>>4,
                                      static_cast<int>(std::floor(b.z))>>4)) continue;
        while (i<prior.size() && prior[i].wire<b.wire) removed.push_back(prior[i++].wire);
        const auto* was=i<prior.size() && prior[i].wire==b.wire ? &prior[i++] : nullptr;
        if (b.burst) {
            if (was) {
                append_play_entity_status(frame,b.wire,17);
                removed.push_back(b.wire);
            }
            continue;
        }
        next.push_back({b.wire,b.item});
        if (!was) spawn(frame,b);
        if (!was || was->item!=b.item) metadata(frame,b);
        if (!was && b.fresh)
            append_play_sound_effect(frame,launch_sound,b.x,b.y,b.z,3.f,1.f,kPlaySoundSourceAmbient);
    }
    while (i<prior.size()) removed.push_back(prior[i++].wire);
    append_play_remove_entities(frame,removed.data(),removed.size());
    if (!frame.empty() && !play_slot_send_frame(peer,frame)) return !prior.empty();
    prior.swap(next);
    return false;
}

void tick() {
    if (boosts.empty() && !refresh) return;
    std::erase_if(boosts,[](const Boost& b){ return !b.ready || !b.live(); });
    for (auto& b:boosts) {
        const auto p=play_slot_position(b.owner);
        b.x=p.x; b.y=p.y; b.z=p.z;
    }
    refresh=false;
    for (const auto& peer:play_slots_snapshot_all()) refresh|=publish(peer);
    std::erase_if(boosts,[](const Boost& b){return b.burst;});
    for (auto& b:boosts) b.fresh=false;
}
} // namespace firework
