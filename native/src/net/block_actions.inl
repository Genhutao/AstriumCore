// The event ring is multi-producer, single-consumer. Publication of the
// Minecraft packet and the Java verdict may occur in either order. Pair them
// using the monotonic ring position, then settle the action on the tick thread.
// Never infer a refund by polling the block. Other edits can restore its state.
namespace block_actions {
// Protocol 758 has no sequence acknowledgement. Use the actual result of
// the operation on this connection, including deferred plugin decisions.
bool needs_break_reply(const PlaySlotPtr& slot) {
    return slot && slot->codec && slot->codec->compatibility &&
           slot->codec->compatibility->protocol() <= 758;
}

void break_reply(const PlaySlotPtr& slot, mc_chunk_store* store, int x, int y, int z,
                 int action, bool accepted) {
    if (action < 0 || !needs_break_reply(slot) || slot->closed ||
        (store && slot->dimension != mc_store_dimension(store))) return;
    WriteBuffer reply;
    const auto state = store ? mc::net::play_store_read_block(store, x, y, z) : 0U;
    mc::net::protocol_compat::append_break_result(reply, x, y, z, state, action, accepted && store);
    (void)play_slot_send_frame(slot, reply);
}

enum class Result : int { waiting=0, accepted=1, no_drops=2, restored=3, conflict=4 };

struct Action {
    int dimension{}, x{}, y{}, z{};
    std::uint32_t written_state{},restore_state{};
    int actor{},slot=-1;
    jlong debit{};
    int drop_amount{};
    std::vector<PendingContainerDrop> container_drops;
    bool published{};
    bool hand_waiting{};
    Result result=Result::waiting;
    bool legacy{};
    int break_action = -1; // START/STOP to echo, separate from legacy event delivery
    std::chrono::steady_clock::time_point deadline{};
    std::array<int,4> position() const { return {dimension,x,y,z}; }
};

struct Refund {
    int actor,slot,state;
    jlong debit;
    int attempts{};
};

std::mutex mutex;
std::condition_variable settled,cell_available,break_decided;
std::atomic<bool> enabled{false};
std::map<std::uint64_t,Action> pending;
std::map<std::array<int,4>,std::uint64_t> cells;
std::unordered_map<int,std::size_t> outstanding;
std::vector<Refund> retries;
constexpr std::size_t max_total=8192;
constexpr std::size_t max_per_actor=256;

mc::net::PlayStoreWriteResult write(mc_chunk_store* store, Action& action,
                                    const mc::net::PlayPlaceEventContext* place) {
    if (!store || action.actor<=0 || !mc_bridge_current())
        return mc::net::play_store_write_block(store,action.x,action.y,action.z,
                action.restore_state,action.written_state,place,action.actor);
    action.dimension=mc_store_dimension(store);
    const auto key=action.position();
    // A second speculative edit in the same cell could make the first CAS
    // roll back an unrelated, identical block. Other cells remain independent.
    std::unique_lock guard(mutex);
    if (cells.contains(key)) {
        // A different client can see the speculative Block Update before the
        // tick has called its listeners. Serialize just this cell. Neither a
        // menu lock nor the store write mutex is held during the wait.
        const auto ready=cell_available.wait_for(guard,std::chrono::seconds(2),
            [&]{ return !cells.contains(key); });
        guard.unlock();
        const auto owner=play_slot_by_entity(action.actor);
        const int mode=(action.slot>=0 || action.drop_amount>0) ? 0 : 1;
        if (!ready || !owner || owner->closed || owner->dimension!=action.dimension ||
            owner->gamemode!=mode || owner->portal_travel_pending || owner->respawning ||
            owner->death_event_reported || !owner->player_ready) {
            mc::net::PlayStoreWriteResult denied;
            denied.reason="prior block decision timed out or the player left the interaction";
            return denied;
        }
        const auto pos=play_slot_position(owner);
        const auto dx=pos.x-(action.x+.5),dy=pos.y+1.62-(action.y+.5),dz=pos.z-(action.z+.5);
        if (dx*dx+dy*dy+dz*dz>36.) {
            mc::net::PlayStoreWriteResult denied;
            denied.reason="target out of reach after prior block decision";
            return denied;
        }
        guard.lock();
    }
    // Still require the original state CAS, including when the first edit
    // was vetoed, its block was changed, or a competing waiter won the cell.
    if (pending.size()+retries.size()>=max_total || cells.contains(key) ||
        (outstanding.contains(action.actor) && outstanding.at(action.actor)>=max_per_actor)) {
        mc::net::PlayStoreWriteResult denied;
        denied.reason="another block decision is pending or the action queue is full";
        return denied;
    }
    auto result=mc::net::play_store_write_block(store,action.x,action.y,action.z,
                action.restore_state,action.written_state,place,action.actor);
    if (result.event_queued) {
        action.legacy=!enabled;
        if (action.legacy) action.deadline=std::chrono::steady_clock::now()+std::chrono::milliseconds(600);
        ++outstanding[action.actor];
        cells.emplace(key,result.event_sequence);
        pending.emplace(result.event_sequence,std::move(action));
    }
    return result;
}

void published(std::uint64_t sequence) {
    if (!sequence) return;
    std::lock_guard guard(mutex);
    const auto found=pending.find(sequence);
    if (found!=pending.end()) found->second.published=true;
}

std::int64_t receive(std::uint64_t sequence, int code) {
    std::lock_guard guard(mutex);
    const auto found=pending.find(sequence);
    if (found==pending.end() || found->second.result!=Result::waiting) return -1;
    auto& action=found->second;
    if (!code) return action.slot<0 ? -2 : action.debit;
    if (code<1 || code>4) return -1;
    action.result=static_cast<Result>(code);
    if (action.hand_waiting) break_decided.notify_all();
    return 1;
}

// Hand callbacks run at the start of a host tick, before the event ring.
// Preserve the order of a completed dig and a subsequent inventory mutation
// even when both packets arrive before that tick. Only the connection waits,
// never with an inventory, menu, store or publication lock held.
bool await_break(std::uint64_t& latest) {
    if (!latest) return true;
    const auto sequence=latest;
    std::unique_lock guard(mutex);
    const auto decided=[&] {
        auto it=pending.find(sequence);
        if (it==pending.end() || it->second.legacy || it->second.result!=Result::waiting)
            return true;
        it->second.hand_waiting=true;
        return false;
    };
    if (!decided() && !break_decided.wait_for(guard,std::chrono::seconds(5),decided)) return false;
    latest=0;
    return true;
}

bool needs_mining_order(int id) {
    using namespace mc::net;
    switch (id) {
        case kPlayServerboundSetCarriedItem:
        case kPlayServerboundPickItemFromBlock:
        case kPlayServerboundPickItemFromEntity:
        case kPlayServerboundChangeGameMode:
        case kPlayServerboundSetCreativeModeSlot:
        case kPlayServerboundWindowClick:
        case kPlayServerboundContainerButtonClick:
        case kPlayServerboundSelectTrade:
        case kPlayServerboundContainerClose:
        case kPlayServerboundUseItem:
        case kPlayServerboundUseItemOn:
        case kPlayServerboundUseEntity:
            return true;
        default:
            return false;
    }
}

// Compatibility with an older runtime which only calls the rollback JNI.
// A successful *explicit* rollback is required even on that path.
void legacy_rollback(int dim,int x,int y,int z,int expected,int prior) {
    if (enabled.load(std::memory_order_acquire)) return;
    std::lock_guard guard(mutex);
    const auto cell=cells.find({dim,x,y,z});
    // Zero is a multi-cell reservation, not an event ring sequence.
    if (cell==cells.end() || !cell->second) return;
    const auto receipt=pending.find(cell->second);
    if (receipt==pending.end()) return;
    auto& action=receipt->second;
    if (action.legacy && action.written_state==static_cast<std::uint32_t>(expected) &&
        action.restore_state==static_cast<std::uint32_t>(prior))
        action.result=Result::restored;
}

void completed(int actor) {
    std::lock_guard guard(mutex);
    auto found=outstanding.find(actor);
    if (found!=outstanding.end() && !--found->second) {
        outstanding.erase(found);
        settled.notify_all();
    }
}

void before_disconnect(int actor) {
    std::unique_lock guard(mutex);
    if (!outstanding.contains(actor)) return;
    // Never hold a menu or inventory lock while waiting on the primary thread.
    if (!settled.wait_for(guard,std::chrono::seconds(5),[&]{return !outstanding.contains(actor);}))
        log_net("block action settlement timed out before disconnect: player=%d",actor);
}

int refund(Refund r,bool tracked) {
    const int result=finish_placement_debit(r.actor,r.slot,r.state,r.debit,true);
    if (result>0) {
        refresh_inventory_view(play_slot_by_entity(r.actor),result==1 ? r.slot : -1);
    } else if (result<0 && ++r.attempts<=80) {
        std::lock_guard guard(mutex);
        if (retries.size()<max_total) {
            if (!tracked) ++outstanding[r.actor];
            retries.push_back(r);
            return -1;
        }
    }
    if (result<=0) {
        if (r.debit) (void)finish_placement_debit(r.actor,r.slot,r.state,r.debit,false);
        log_net("play placement refund failed player=%d slot=%d state=%d result=%d attempts=%d",
                r.actor,r.slot,r.state,result,r.attempts);
    }
    if (tracked) completed(r.actor);
    return result;
}

void drops(const Action& entry) {
    if (entry.result==Result::no_drops || (entry.legacy &&
        mc::net::play_break_drop_suppressed(entry.x,entry.y,entry.z,entry.dimension))) {
        log_net_hot("play Block Break drop SUPPRESSED by BlockBreakEvent#setDropItems(false): "
                    "pos=(%d,%d,%d) state=%u",entry.x,entry.y,entry.z,entry.restore_state);
        return;
    }
    if (entry.result!=Result::accepted) return;
    const InventoryEntityScope scope(entry.actor);
    if (mc::net::g_do_tile_drops.load(std::memory_order_relaxed)) {
        const int state=static_cast<int>(entry.restore_state);
        int ids[32],counts[32];
        // Zero is an explicit empty loot table. Only a missing or unsupported
        // table falls back to the matching registry item.
        int count=inventory_block_drop_stacks(state,entry.actor,ids,counts,32,
                                               entry.dimension,entry.x,entry.y,entry.z);
        if (count<0) {
            ids[0]=inventory_network_item_id_of_state(state);
            counts[0]=entry.drop_amount;
            count=1;
        }
        int queued=0;
        for (int i=0;i<count;++i) {
            if (ids[i]<=0 || counts[i]<=0) continue;
            queue_itemdrop_spawn(entry.x,entry.y,entry.z,ids[i],counts[i],entry.dimension);
            ++queued;
        }
        log_net_hot("play Block Break drop CONFIRMED: pos=(%d,%d,%d) state=%u stacks=%d",
                    entry.x,entry.y,entry.z,entry.restore_state,queued);
    }
    if (!entry.container_drops.empty())
        (void)queue_container_drops(entry.x,entry.y,entry.z,entry.container_drops,entry.dimension);
}

void drain() {
    std::vector<Action> ready;
    std::vector<Refund> retry;
    {
        std::lock_guard guard(mutex);
        if (pending.empty() && retries.empty()) return;
        retry.swap(retries);
        const auto now=std::chrono::steady_clock::now();
        for (auto it=pending.begin(); it!=pending.end();) {
            auto& action=it->second;
            if (action.legacy && action.result==Result::waiting && now>=action.deadline)
                action.result=Result::accepted;
            if (!action.published || action.result==Result::waiting) { ++it; continue; }
            cells.erase(action.position());
            ready.push_back(std::move(action));
            it=pending.erase(it);
        }
    }
    if (!ready.empty()) cell_available.notify_all();
    // Never call Java, query the store, or write a network frame with the
    // action table locked. A slow or re-entrant listener cannot block writers.
    for (auto r:retry) (void)refund(r,true);
    for (const auto& action:ready) {
        if (action.result==Result::restored || action.result==Result::conflict) {
            auto* store=mc_store_dimension_store(action.dimension);
            if (store) {
                const auto actual=mc::net::play_store_read_block(store,action.x,action.y,action.z);
                (void)broadcast_play_block_update(action.x,action.y,action.z,actual,action.dimension);
            }
        }
        if (action.break_action >= 0) {
            auto* store = mc_store_dimension_store(action.dimension);
            if (store) break_reply(play_slot_by_entity(action.actor), store, action.x, action.y, action.z,
                                   action.break_action,
                                   action.result == Result::accepted || action.result == Result::no_drops);
        }
        if (action.slot>=0 && action.result==Result::restored) {
            const auto result=refund({action.actor,action.slot,static_cast<int>(action.written_state),
                                      action.debit},true);
            log_net_hot("play Place REFUND: pos=(%d,%d,%d) state=%u slot=%d entity_id=%d refunded=%d",
                        action.x,action.y,action.z,action.written_state,action.slot,action.actor,result);
            continue;
        }
        if (action.debit && finish_placement_debit(action.actor,action.slot,
                static_cast<int>(action.written_state),action.debit,false)!=1)
            log_net("play placement debit release failed: player=%d slot=%d",action.actor,action.slot);
        if (action.drop_amount>0) drops(action);
        if (action.break_action<0 && action.result==Result::accepted)
            wither_ritual::placed(action.dimension,action.x,action.y,action.z,action.written_state);
        completed(action.actor);
    }
}
} // namespace block_actions
