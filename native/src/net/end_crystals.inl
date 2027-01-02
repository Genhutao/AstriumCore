// Primary thread only, except the view fields guarded by mob_publish_mutex.
namespace end_world {

struct Reservation {
    Crystal crystal;
    int actor, dimension, before;
};
thread_local std::vector<Reservation> pending;
thread_local std::array<std::uint64_t,3> revisions{1,1,1};
thread_local std::array<bool,3> sent{};
thread_local bool in_transition = false;

bool known(const PlaySlotPtr& player, int dim, int wire) {
    if (!player || player->closed || player->dimension != dim) return false;
    std::lock_guard guard(player->mob_publish_mutex);
    const auto& ids = player->published_crystals;
    return player->player_ready && player->dimension == dim && !player->respawning &&
        !player->portal_travel_pending && player->mob_scope.radius > 0 &&
        std::binary_search(ids.begin(),ids.end(),wire);
}

void append_crystal(WriteBuffer& frame, const Crystal& c, bool spawn) {
    if (spawn) {
        std::uint8_t uuid[16]{};
        mob_views::mob_entity_uuid(static_cast<std::uint32_t>(c.wire),uuid);
        uuid[2]='C'; uuid[3]='R'; uuid[4]='Y';
        PlayAddEntityTemplate tpl{};
        if (!play_add_entity_template_init(tpl,c.wire,uuid,45)) return;
        append_play_add_entity(frame,tpl,c.x+.5,c.y+1.,c.z+.5,0.f,0.f);
    }
    WriteBuffer fields;
    fields.append_varint(c.wire);
    fields.append_u8(8); fields.append_varint(11);
    fields.append_u8((c.flags & Beam) ? 1 : 0);
    if (c.flags & Beam) fields.append_i64(packed(c.bx,c.by,c.bz));
    fields.append_u8(9); fields.append_varint(8);
    fields.append_u8((c.flags & Base) ? 1 : 0);
    fields.append_u8(0xff);
    packet_append(frame,kPlayClientboundSetEntityData,fields.data(),fields.size());
}

// Like vanilla ClientboundAddEntityPacket(Entity, int, BlockPos), a
// hanging entity sends its integer attachment cell and face, not its AABB.
void append_ship_frame(WriteBuffer& frame,const ShipFrame& item,bool spawn) {
    if (spawn) {
        std::uint8_t uuid[16]{};
        mob_views::mob_entity_uuid(static_cast<std::uint32_t>(item.wire),uuid);
        uuid[2]='F'; uuid[3]='R'; uuid[4]='A'; uuid[5]='M';
        WriteBuffer data;
        data.append_varint(item.wire);
        data.append(uuid,sizeof uuid);
        data.append_varint(ShipFrame::entity);
        for (auto pos : {ShipFrame::x,ShipFrame::y,ShipFrame::z})
            data.append_i64(std::bit_cast<std::int64_t>(static_cast<double>(pos)));
        data.append_u8(0); // LpVec3
        data.append_u8(0); data.append_u8(128); data.append_u8(128);
        data.append_varint(ShipFrame::face);
        packet_append(frame,kPlayClientboundAddEntity,data.data(),data.size());
    }
    WriteBuffer fields;
    fields.append_varint(item.wire);
    fields.append_u8(8); fields.append_varint(7);
    if (item.stage==ShipFrame::Mounted) {
        fields.append_varint(1);
        fields.append_varint(ShipFrame::elytra);
        fields.append_varint(0); fields.append_varint(0);
    } else fields.append_varint(0);
    fields.append_u8(9); fields.append_varint(1); fields.append_varint(item.rotation);
    fields.append_u8(255);
    packet_append(frame,kPlayClientboundSetEntityData,fields.data(),fields.size());
}

void publish(const PlaySlotPtr& peer, int dim) {
    std::lock_guard guard(peer->mob_publish_mutex);
    if (peer->dimension != dim || peer->respawning || peer->portal_travel_pending ||
        peer->closed || !peer->player_ready || peer->mob_scope.radius <= 0) return;
    const bool changed = peer->crystal_revision != revisions[dim];
    if (!changed && peer->crystal_scope == peer->mob_scope) return;
    static thread_local std::vector<std::int32_t> next, removed;
    static thread_local WriteBuffer frame;
    auto& prior = peer->published_crystals;
    next.clear(); removed.clear(); frame.clear();
    for (const auto& c : arena(dim).crystals) {
        if (!peer->mob_scope.contains(c.x>>4,c.z>>4)) continue;
        const bool spawn = !std::binary_search(prior.begin(),prior.end(),c.wire);
        if (spawn || changed) append_crystal(frame,c,spawn);
        next.push_back(c.wire);
    }
    if (dim==2) {
        const auto& item=arena().ship_frame;
        if (item.wire>0 && peer->mob_scope.contains(item.x>>4,item.z>>4)) {
            const bool spawn=!std::binary_search(prior.begin(),prior.end(),item.wire);
            if (spawn || changed) append_ship_frame(frame,item,spawn);
            next.push_back(item.wire);
        }
    }
    std::sort(next.begin(),next.end());
    std::set_difference(prior.begin(),prior.end(),next.begin(),next.end(),std::back_inserter(removed));
    append_play_remove_entities(frame,removed.data(),removed.size());
    if (frame.empty() || play_slot_send_frame(peer,frame)) {
        prior.swap(next);
        peer->crystal_revision = revisions[dim];
        peer->crystal_scope = peer->mob_scope;
    }
}

bool vacant(mc_chunk_store* store, int dim, const Crystal& c, int expected, int actor) {
    const auto player = play_slot_by_entity(actor);
    if (!store || !available_for_combat(player) || player->dimension != dim ||
        !player->player_ready || combat_has_pending_teleport(actor) ||
        arena(dim).crystals.size() >= kMaxCrystals || !c.valid(dim) ||
        !mc_store_has_chunk(store,c.x>>4,c.z>>4)) return false;
    const int slot = host_player_slot(actor);
    if (slot < 0 || mc_entity_health(slot) <= 0) return false;
    const auto at = play_slot_position(player);
    const double dx = c.x+.5-at.x, dz = c.z+.5-at.z, dy = c.y+.5-at.y-at.eye_height;
    if (dx*dx+dy*dy+dz*dz > 49.) return false;
    const auto state_id = mc_store_get(store,c.x,c.y,c.z);
    if (state_id != static_cast<std::uint32_t>(expected) ||
        (state_id != dim_block_state("bedrock") && state_id != dim_block_state("obsidian")) ||
        mc_store_get(store,c.x,c.y+1,c.z)) return false;
    for (const auto& other : arena(dim).crystals)
        if (other.overlaps(c.x,c.y,c.z)) return false;
    // EndCrystalItem queries the one-block column over the base, two blocks high.
    const auto inside = [&](double x, double y, double z, double w, double height) {
        return x+w*.5 > c.x && x-w*.5 < c.x+1 && z+w*.5 > c.z && z-w*.5 < c.z+1 &&
               y+height > c.y+1 && y < c.y+3;
    };
    for (const auto& p : play_slots_snapshot_all()) {
        if (p && p->dimension == dim && available_for_combat(p)) {
            const auto pos = play_slot_position(p);
            if (inside(pos.x,pos.y,pos.z,.6,1.8)) return false;
        }
    }
    static thread_local mc_mob_view rows[mc::mobs::kCapacity];
    const int n = mc::mobs::snapshot(dim,rows,mc::mobs::kCapacity);
    for (int i=0; i<n; ++i) {
        const auto& m = rows[i];
        const auto* type = mc_mobs_type_by_id(m.net_type);
        const double scale = mc::mobs::size_scale(m);
        if (type && inside(m.x,m.y,m.z,type->width*scale,type->height*scale)) return false;
    }
    return true;
}

int place(int op, int actor, int dim, int x, int y, int z, int expected,
          int wire, int flags, int bx, int by, int bz) {
    if (dim < 0 || dim > 2 || actor <= 0) return 0;
    const auto match = [&](const Reservation& r) {
        return r.crystal.wire == wire && r.actor == actor && r.dimension == dim;
    };
    if (op == 2) return std::erase_if(pending,match) ? wire : 0;
    if (flags < 0 || flags > 7 || !writable(dim) || in_transition) return 0;
    Crystal c{x,y,z,static_cast<unsigned char>(flags),1,bx,by,bz,wire};
    if (!(flags & Beam)) c.clear_beam();
    auto* store = mc_store_dimension_store(dim);
    if (!vacant(store,dim,c,expected,actor)) return 0;
    if (op == 0) {
        if (pending.size() >= 64) return 0;
        c.wire = static_cast<int>(mc_entity_alloc_id());
        pending.push_back({c,actor,dim,expected});
        return c.wire;
    }
    if (op != 1 || wire <= 0) return 0;
    auto it = std::find_if(pending.begin(),pending.end(),match);
    if (it == pending.end() || it->before != expected ||
        it->crystal.x != x || it->crystal.y != y || it->crystal.z != z) return 0;
    auto& a = arena(dim);
    if (dim == 2) {
        for (const auto& s : map::spikes(mc_store_worldgen_seed(store))) {
            if (x == s.x && z == s.z && y == s.height) c.flags |= Tower;
        }
    }
    a.crystals.push_back(c);
    pending.erase(it);
    ++revisions[dim];
    if (dim == 2 && a.phase == None && state().defeated && a.open) a.check_ritual = true;
    return wire;
}

bool erase(int dim, int wire) {
    auto& a = arena(dim);
    auto* c = a.find(wire);
    if (!c) return false;
    const auto removed = *c;
    const bool interrupted = c->flags & Ritual;
    std::erase_if(a.crystals,[&](const Crystal& v) { return v.wire == wire; });
    if (interrupted) {
        a.abort();
        (void)podium(true);
    }
    if (dim == 2) {
        Builder builder{mc_store_dimension_store(dim)};
        if (mc_store_get(builder.store,removed.x,removed.y+1,removed.z) == dim_block_state("fire"))
            (void)builder.put(removed.x,removed.y+1,removed.z,0);
    }
    ++revisions[dim];
    return true;
}

bool begin_ritual(const std::int32_t* ids, int count) {
    auto& a = arena();
    if (!state().defeated || !a.podium || a.death.remaining || a.phase != None) return false;
    std::vector<Crystal*> chosen;
    if (count < 0) {
        if (!a.open) return false;
        for (const auto p : {Pos{-3,64,0},Pos{3,64,0},Pos{0,64,-3},Pos{0,64,3}}) {
            const auto it = std::find_if(a.crystals.begin(),a.crystals.end(),[&](const Crystal& c) {
                return c.x==p.x && c.y==p.y && c.z==p.z;
            });
            if (it == a.crystals.end()) return false;
            chosen.push_back(&*it);
        }
    } else {
        if (count < 4) return false;
        for (int i=0; i<count; ++i) {
            auto* c = a.find(ids[i]);
            if (!c || (c->flags & Tower) || std::find(chosen.begin(),chosen.end(),c) != chosen.end()) return false;
            chosen.push_back(c);
        }
    }
    if (!podium(false)) return false;
    for (auto* c : chosen) c->flags |= Ritual;
    a.phase = Start;
    a.elapsed = 0;
    a.check_ritual = false;
    ++revisions[2];
    return true;
}

bool action(int op, const std::int32_t* args, int count) {
    if (in_transition) return false;
    if (op == 7 || op == 8) {
        if (count != (op == 7 ? 6 : 2) || !writable(args[0])) return false;
        const auto dim = args[0];
        if (op == 8) return erase(dim,args[1]);
        auto* c = arena(dim).find(args[1]);
        if (!c || args[2] < 0 || args[2] > 7) return false;
        auto proposed = *c;
        proposed.flags = static_cast<unsigned char>((c->flags & ~7) | args[2]);
        if (args[2] & Beam) proposed.aim(args[3],args[4],args[5]);
        else proposed.clear_beam();
        if (!proposed.valid(dim)) return false;
        *c = proposed;
        ++revisions[dim];
        return true;
    }
    if (!writable()) return false;
    auto& a = arena();
    switch (op) {
        case 1:
            if (count != 1 || (args[0] != 0 && args[0] != 1)) return false;
            a.previous = args[0] != 0;
            return true;
        case 2: return count == 1 && (args[0]==0 || args[0]==1) && podium(args[0] != 0);
        case 3: return begin_ritual(args,count);
        case 4:
            if (count != 1 || a.phase == None || args[0] < Start || args[0] >= None) return false;
            a.phase = static_cast<Phase>(args[0]); a.elapsed = 0;
            return true;
        case 5: a.reset_towers(); ++revisions[2]; return true;
        case 6: return count == 0 ? next_gateway() : count == 3 && place_gateway({args[0],args[1],args[2]});
        case 9: return count == 2 && change_phase(args[0],args[1]);
        default: return false;
    }
}

} // namespace end_world
