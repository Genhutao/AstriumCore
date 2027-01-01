// Included by acceptor.cpp. All writes use the target store explicitly, so
// callbacks from another dimension never dirty the player's current world.
namespace end_world {
using namespace mc::mobs::end;
namespace map = mc::end_layout;
using Pos = map::Pos;

std::int64_t packed(int x, int y, int z) noexcept {
    return static_cast<std::int64_t>(((static_cast<std::uint64_t>(x) & 0x3ffffffu) << 38) |
        ((static_cast<std::uint64_t>(z) & 0x3ffffffu) << 12) | (static_cast<unsigned>(y) & 0xfffu));
}

bool area(mc_chunk_store* store, Pos center, int radius) {
    if (!store || center.x < -30000000 + radius || center.x >= 30000000 - radius ||
        center.z < -30000000 + radius || center.z >= 30000000 - radius) return false;
    for (int cx=(center.x-radius)>>4; cx<=((center.x+radius)>>4); ++cx)
        for (int cz=(center.z-radius)>>4; cz<=((center.z+radius)>>4); ++cz)
            if (!dim_load_chunk(store,cx,cz)) return false;
    return true;
}

void send_near(const WriteBuffer& frame, int dim, int x, int z, const PlaySlotPtr& traveller = {}) {
    for (const auto& peer : play_slots_snapshot_all()) {
        if (!peer || !peer->player_ready || peer->dimension != dim || peer->closed) continue;
        std::lock_guard guard(peer->mob_publish_mutex);
        if (!peer->portal_travel_pending && !peer->respawning && peer->dimension == dim &&
            (peer == traveller || (peer->mob_scope.radius > 0 && peer->mob_scope.contains(x>>4,z>>4))))
            (void)play_slot_send_frame(peer,frame);
    }
}

void effect(Pos p, int event, int data = 0, int dim = 2) {
    WriteBuffer frame;
    append_level_event(frame,{p.x,p.y,p.z},event,data);
    send_near(frame,dim,p.x,p.z);
}

struct Builder {
    mc_chunk_store* store;
    // Only default states repeat thousands of times in restored spikes.
    // Cache the most recent one without memoizing properties or registry IDs.
    std::string_view last{};
    std::uint32_t cached = 0;

    bool put(int x, int y, int z, std::uint32_t value) const {
        const auto before = mc_store_get(store,x,y,z);
        if (before == value) return true;
        if (!play_store_write_state_silent(store,x,y,z,before,value)) return false;
        play_light_mark_change_dim(mc_store_dimension(store),x,y,z,before,value);
        play_broadcast_block_update(x,y,z,value,mc_store_dimension(store));
        return true;
    }
    bool operator()(int x,int y,int z,const char* name,const char* const* keys = nullptr,
                    const char* const* vals = nullptr,int count = 0) {
        if (!std::strcmp(name,"air")) return put(x,y,z,0);
        std::uint32_t state;
        if (!count && last == name) state = cached;
        else {
            state = dim_block_state(name,keys,vals,count);
            if (!count) { last = name; cached = state; }
        }
        return state && put(x,y,z,state);
    }
};

bool podium(bool active, bool egg = false) {
    Builder build{mc_store_dimension_store(2)};
    if (!area(build.store,map::kExit,4) || !map::for_podium(active,egg,build)) return false;
    auto& a = arena();
    a.podium = true;
    a.open = active;
    return true;
}

bool prepare(mc_chunk_store* store) {
    auto& a = arena();
    if (a.ready) return true;
    if (!writable() || !area(store,map::kExit,47)) return false;
    // A v6 survival world can have a return block on the old high platform.
    // Leave its floor and any later player structures intact.
    if (a.legacy && mc_store_get(store,0,100,0) == dim_block_state("end_portal") &&
        mc_store_get(store,0,99,0) == dim_block_state("obsidian")) {
        if (!Builder{store}.put(0,100,0,0)) return false;
    }
    if (a.legacy && state().defeated) {
        a.seeded = true;
        if (!podium(true)) return false;
    }
    a.ready = true;
    a.legacy = false;
    return true;
}

bool tower(mc_chunk_store* store, const map::Spike& spike, bool regenerating) {
    auto& a = arena();
    const auto same = [&](const Crystal& c) { return c.overlaps(spike.x,spike.height,spike.z); };
    const auto old = std::find_if(a.crystals.begin(),a.crystals.end(),same);
    const bool replace = old != a.crystals.end();
    if (replace && !regenerating) return true;
    if (!replace && a.crystals.size() >= kMaxCrystals) return false;
    Builder build{store};
    if (regenerating || mc_store_get(store,spike.x,spike.height,spike.z) != dim_block_state("bedrock")) {
        if (!map::for_spike(spike,build)) return false;
    }
    if (!build(spike.x,spike.height+1,spike.z,"fire")) return false;
    Crystal c{spike.x,spike.height,spike.z,Base|Tower};
    c.wire = static_cast<int>(mc_entity_alloc_id());
    if (regenerating) {
        c.flags |= Invulnerable;
        c.origin = 2;
        c.aim(0,128,0);
    }
    if (replace) *old = c;
    else a.crystals.push_back(c);
    return true;
}

bool seed_towers(mc_chunk_store* store) {
    auto& a = arena();
    if (a.seeded) return true;
    for (const auto& spike : map::spikes(mc_store_worldgen_seed(store)))
        if (!tower(store,spike,false)) return false;
    a.seeded = true;
    return true;
}

bool arrival(mc_chunk_store* store, bool survival, double* x, double* y, double* z) {
    if (!store || !x || !y || !z || !prepare(store)) return false;
    auto& a = arena();
    Builder build{store};
    if (!area(store,map::kSpawn,2) || !map::for_platform(build)) return false;
    if (survival && !state().defeated) {
        if (!seed_towers(store) || ((!a.podium || a.open) && !podium(false))) return false;
        // A plugin veto must not strand the traveller in a sealed dimension.
        if (!enter(approve_creature_spawn) && !state().wire && !podium(true)) return false;
    } else if (!a.podium && !state().wire && !a.death.remaining) {
        if (!podium(true)) return false;
    }
    *x = map::kSpawn.x + .5; *y = map::kSpawn.y + 1.; *z = map::kSpawn.z + .5;
    return true;
}

void publish_gateway(int dim, Pos p, const PlaySlotPtr& traveller = {}) {
    mc::chunkdata::Bytes disk;
    if (!mc::gateways::read(mc_store_dimension_store(dim),p,disk)) return;
    const auto tag=mc::gateways::wire(disk);
    if (tag.empty()) return;
    WriteBuffer payload,frame;
    payload.append_i64(packed(p.x,p.y,p.z));
    payload.append_varint(mc::gateways::kType);
    payload.append(tag.data(),tag.size());
    packet_append(frame,0x06,payload.data(),payload.size());
    if (traveller) {
        // A player may have just been teleported beside the gate, while their
        // observed chunk scope still describes the previous position.
        payload.clear();
        payload.append_i64(packed(p.x,p.y,p.z));
        payload.append_u8(1); payload.append_u8(0);
        payload.append_varint(665); // 774 minecraft:block
        packet_append(frame,0x07,payload.data(),payload.size());
    }
    send_near(frame,dim,p.x,p.z,traveller);
}

bool place_gateway(Pos pos) {
    Builder build{mc_store_dimension_store(2)};
    if (pos.y < 2 || pos.y > 253 || !area(build.store,pos,2) || !map::for_gateway(pos,build)) return false;
    publish_gateway(2,pos);
    effect(pos,3000);
    return true;
}

bool next_gateway() {
    auto& a = arena();
    if (a.gateways >= kMaxGateways) return false;
    Builder build{mc_store_dimension_store(2)};
    const auto slot = map::gateway_order(mc_store_worldgen_seed(build.store))[a.gateways];
    const auto p = map::gateway(slot);
    // The generated gate hangs over the gap. Supply a landing ledge on its
    // inward side so the return trip is safe for players without an elytra.
    const int dx = p.x > 0 ? -1 : 1;
    if (!area(build.store,p,5)) return false;
    for (int i=2;i<=4;++i) for (int j=-1;j<=1;++j) {
        const int x = p.x+dx*i;
        if (!mc_store_get(build.store,x,p.y-2,p.z+j) && !build(x,p.y-2,p.z+j,"end_stone")) return false;
    }
    if (!place_gateway(p)) return false;
    ++a.gateways;
    return true;
}

bool landing(mc_chunk_store* store, Pos p) {
    if (p.y <= -64 || p.y >= 319 || mc_store_get(store,p.x,p.y,p.z) ||
        mc_store_get(store,p.x,p.y+1,p.z)) return false;
    const auto below = mc_store_get(store,p.x,p.y-1,p.z);
    if (!below) return false;
    const auto top = mc::collision::bounds(below,p.x,p.y-1,p.z)
        .surface(p.x+.2,p.z+.2,p.x+.8,p.z+.8,p.y+1e-6);
    return std::abs(top-p.y) < 1e-6;
}

std::optional<Pos> find_landing(mc_chunk_store* store, Pos center) {
    if (!area(store,center,5)) return {};
    std::optional<Pos> best;
    for (int dx=-5;dx<=5;++dx) for (int dz=-5;dz<=5;++dz) {
        if (!dx && !dz) continue;
        for (int y=318;y>(best ? best->y : -64);--y) {
            const Pos p{center.x+dx,y,center.z+dz};
            if (landing(store,p)) { best=p; break; }
        }
    }
    return best;
}

bool gateway_event(const PlaySlotPtr& peer, Pos hit, PortalTravelTarget& target) {
    HostActionCall call;
    if (!call.env || !call.jni.end_gateway) return true;
    const auto result = static_cast<jdoubleArray>(call.env->CallStaticObjectMethod(
        call.jni.bootstrap_cls,call.jni.end_gateway,peer->entity_id,target.dimension,
        hit.x,hit.y,hit.z,target.x,target.y,target.z));
    if (call.failed("networkEndGateway") || !result) return false;
    const bool ok = call.env->GetArrayLength(result) == 5;
    double args[5]{};
    if (ok) call.env->GetDoubleArrayRegion(result,0,5,args);
    call.env->DeleteLocalRef(result);
    if (call.failed("networkEndGateway") || !ok) return false;
    for (auto v : args) if (!std::isfinite(v)) return false;
    if (std::abs(args[0]) >= 30000000. || std::abs(args[2]) >= 30000000. ||
        args[1] < -64 || args[1] >= 319 || std::abs(args[3]) > 1e9 || std::abs(args[4]) > 90.) return false;
    target={target.dimension,args[0],args[1],args[2],true,static_cast<float>(args[3]),static_cast<float>(args[4])};
    return true;
}

bool gateway(const PlaySlotPtr& peer, Pos hit, int tick) {
    if (!peer || !peer->player_ready || peer->closed || peer->respawning ||
        peer->portal_travel_pending || peer->portal_cooldown_until > tick) return false;
    const int dim=peer->dimension;
    auto* store=mc_store_dimension_store(dim);
    mc::chunkdata::Bytes original;
    mc::gateways::Target config;
    if (!mc::gateways::read(store,hit,original) ||
        !mc::gateways::decode(original,hit,config) || !config.exit) return false;
    // Throttle blocked exits and reentrant plugin cancellations, too.
    peer->portal_cooldown_until.store(tick+40,std::memory_order_release);
    auto dest=*config.exit;
    if (!area(store,dest,2)) return false;
    if (dim == 2) {
        const auto link=mc::gateways::generated(hit);
        if (link && link->outbound && dest == link->to) {
            const auto outer=map::outer_gateway(link->index);
            if (!area(store,outer,12)) return false;
            if (mc_store_get(store,outer.x,outer.y,outer.z) != mc::gateways::state()) {
                Builder build{store};
                if (!map::for_outer_island(link->index,build) || !place_gateway(outer)) return false;
            }
        }
    }
    if (!config.exact) {
        const auto found=find_landing(store,dest);
        if (!found) return false;
        dest=*found;
    }
    if (!landing(store,dest)) return false;
    PortalTravelTarget target{dim,dest.x+.5,static_cast<double>(dest.y),dest.z+.5};
    if (!gateway_event(peer,hit,target)) return false;
    // Event callbacks may remove or retarget a gateway, kill the traveller,
    // or schedule a different teleport. Never overwrite those changes.
    mc::chunkdata::Bytes now;
    if (!peer->player_ready || peer->closed || peer->respawning || peer->dimension != dim ||
        peer->portal_travel_pending || combat_has_pending_teleport(peer->entity_id) ||
        !mc::gateways::read(store,hit,now) || now != original) return false;
    const Pos arrival_pos{static_cast<int>(std::floor(target.x)),static_cast<int>(std::floor(target.y)),
                          static_cast<int>(std::floor(target.z))};
    if (!area(store,arrival_pos,1) || !landing(store,arrival_pos)) return false;
    publish_gateway(dim,hit,peer);
    peer->queue_portal_target(target,tick+40);
    return true;
}

} // namespace end_world
