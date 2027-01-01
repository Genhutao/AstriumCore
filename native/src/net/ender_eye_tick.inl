// Included in acceptor.cpp's host-tick namespace. The JNI entry only stages
// an eye. Socket writes and returns take place outside the inventory monitor.
namespace eye_tick {
using namespace mc::ender_eye;
constexpr int kEyeItem = 1128;
constexpr int kEyeEntity = 50;
constexpr std::size_t kLimit = mc::ender_eye::kStorageCapacity;

struct Eye {
    Flight flight;
    int id;
    float pitch;
    PlayAddEntityTemplate spawn;
    Result result = Result::flying;
    bool delivered = false;
};

thread_local std::vector<Eye> active;
thread_local bool writable = true;

bool assign_id(Eye& eye) {
    eye.id = static_cast<int>(mc_entity_alloc_id());
    if (eye.id <= 0) return false;
    std::uint8_t uuid[16]{};
    mob_views::mob_entity_uuid(static_cast<std::uint32_t>(eye.id),uuid);
    uuid[2]='E'; uuid[3]='Y'; uuid[4]='E'; uuid[5]='S';
    return play_add_entity_template_init(eye.spawn,eye.id,uuid,kEyeEntity);
}

bool admit(int actor, int dimension, double x, double y, double z, int tx, int ty, int tz) {
    if (!writable || dimension != 0 || active.size() >= kLimit || !mc_store_current()) return false;
    const auto player = play_slot_by_entity(actor);
    if (!available_for_combat(player) || player->dimension != dimension ||
        combat_has_pending_teleport(actor)) return false;
    const auto pos = play_slot_position(player);
    if (std::abs(pos.x-x) > 1. || std::abs(pos.z-z) > 1. || std::abs(pos.y-y) > 2.) return false;
    static thread_local std::mt19937 random(static_cast<unsigned>(
        std::chrono::steady_clock::now().time_since_epoch().count()));
    Eye eye{};
    if (!launch(eye.flight,x,y,z,tx,ty,tz,std::uniform_int_distribution<int>(0,4)(random)))
        return false;
    eye.pitch = std::uniform_real_distribution<float>(.33f,.5f)(random);
    if (!assign_id(eye)) return false;
    active.push_back(eye);
    return true;
}

bool publish(const PlaySlotPtr& peer, bool& running) {
    if (!peer || peer->closed) return false;
    std::lock_guard lock(peer->mob_publish_mutex);
    auto& prior = peer->published_eyes;
    if (!peer->player_ready || peer->respawning || peer->portal_travel_pending || peer->dimension != 0)
        return !prior.empty();
    running = true;
    static thread_local std::vector<std::int32_t> next, removed;
    static thread_local WriteBuffer frame;
    next.clear();
    removed.clear();
    frame.clear();
    std::size_t i = 0;
    for (const auto& eye : active) {
        const auto& f = eye.flight;
        while (i < prior.size() && prior[i] < eye.id) removed.push_back(prior[i++]);
        const bool seen = i < prior.size() && prior[i] == eye.id;
        if (seen) ++i;
        const bool visible = peer->mob_scope.contains(static_cast<int>(std::floor(f.x)) >> 4,
                                                       static_cast<int>(std::floor(f.z)) >> 4);
        if (eye.result != Result::flying || !visible) {
            if (seen) removed.push_back(eye.id);
            if (seen && visible && f.life == kLifetime) {
                append_play_sound_effect(frame,561,f.x,f.y,f.z,1.f,1.f,kPlaySoundSourceNeutral,eye.id);
                if (eye.result == Result::shatter) {
                    append_level_event(frame, {static_cast<int>(std::floor(f.x)),static_cast<int>(std::floor(f.y)),
                                               static_cast<int>(std::floor(f.z))},2003,0);
                }
            }
            continue;
        }
        if (!seen) {
            append_play_add_entity(frame,eye.spawn,f.x,f.y,f.z,f.yaw,f.pitch);
            if (f.life == 0)
                append_play_sound_effect(frame,562,f.x,f.y,f.z,1.f,eye.pitch,kPlaySoundSourceNeutral,eye.id);
        }
        if (f.life > 0)
            append_play_sync_entity_position(frame,eye.id,f.x,f.y,f.z,f.vx,f.vy,f.vz,f.yaw,f.pitch,false);
        next.push_back(eye.id);
    }
    while (i < prior.size()) removed.push_back(prior[i++]);
    append_play_remove_entities(frame,removed.data(),removed.size());
    if (!frame.empty() && !play_slot_send_frame(peer,frame)) return !prior.empty();
    prior.swap(next);
    return false;
}

void tick() {
    static thread_local bool pending = false;
    if (active.empty() && !pending) return;
    // Emit the exact launch point first. The terminal frame is sent 81 ticks
    // later. A full item pool retries delivery without replaying any effects.
    bool running = false;
    pending = false;
    for (const auto& peer : play_slots_snapshot_all()) pending |= publish(peer, running);
    for (auto& eye : active) {
        auto& f = eye.flight;
        if (eye.result == Result::flying) {
            if (!running) continue;
            eye.result = step(f);
            if (eye.result == Result::invalid) eye.result = Result::drop;
            continue;
        }
        if (eye.result == Result::drop) {
            eye.delivered = mc_itemdrop_spawn(mc_store_current(),f.x,f.y,f.z,kEyeItem,1) >= 0;
        } else {
            eye.delivered = true;
        }
    }
    std::erase_if(active, [](const Eye& eye) { return eye.delivered; });
}
} // namespace eye_tick
