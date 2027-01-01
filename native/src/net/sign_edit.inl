// Included once in acceptor.cpp, alongside the block interaction handlers.
namespace sign_edit {
using mc::signs::Pos;
using mc::signs::Sign;

bool eligible(const PlaySlotPtr& slot, int dimension, Pos p, ServerMoveOrigin* origin = nullptr) {
    if (!available_for_combat(slot) || slot->gamemode > 1 || slot->plugin_closed ||
        slot->dimension != dimension || slot->java_teleport_ready) return false;
    const auto point = play_slot_position(slot, origin);
    const auto square = [](double a, int low) {
        const auto delta = a - std::clamp(a, static_cast<double>(low), low + 1.);
        return delta * delta;
    };
    return square(point.x, p.x) + square(point.y + point.eye_height, p.y) + square(point.z, p.z)
        < kPlayBlockInteractionMax * kPlayBlockInteractionMax;
}

// Standing signs have 16 rotations, wall signs face away from their support.
// Select the side from the player's position; the client cannot choose an
// arbitrary side in its eventual Update Sign packet.
bool front_side(std::uint32_t state, Pos p, const PlayPosition& position) {
    const char* keys[8]{};
    const char* values[8]{};
    auto n = mc_reg_state_props(state, keys, values, 8);
    const double dx = position.x - (p.x + .5), dz = position.z - (p.z + .5);
    for (unsigned i = 0; i < n && i < 8; ++i) {
        const std::string_view key(keys[i]), value(values[i]);
        if (key == "rotation") {
            int rotation = 0;
            for (const char c : value) rotation = rotation * 10 + c - '0';
            const double yaw = rotation * (3.14159265358979323846 / 8.);
            return dz * std::cos(yaw) - dx * std::sin(yaw) >= -1e-9;
        }
        if (key == "facing") {
            if (value == "north") return dz <= .4375;
            if (value == "south") return dz >= -.4375;
            if (value == "east") return dx >= -.4375;
            if (value == "west") return dx <= .4375;
        }
    }
    return false;
}

bool current(const PlaySlotPtr& slot, const SignEditor& editor) {
    const auto& row = editor.expected;
    ServerMoveOrigin origin{};
    return editor.expires > std::chrono::steady_clock::now() &&
        slot->dimension_epoch == editor.dimension_epoch &&
        eligible(slot, editor.dimension, {row.x, row.y, row.z}, &origin) && origin.revision == editor.teleport;
}

void correct(const PlaySlotPtr& slot, mc_chunk_store* store, Pos p) {
    if (!slot || !store || !mc::signs::valid(p)) return;
    const int dimension = mc_store_dimension(store);
    if (slot->dimension != dimension) return;
    WriteBuffer result;
    const auto state = play_store_read_block(store, p.x, p.y, p.z);
    append_play_block_update(result, p.x, p.y, p.z, state);
    Sign sign;
    if (mc::signs::read(store, p, state, sign))
        append_play_sign_data(result, p.x, p.y, p.z, *sign.display);
    (void)send_in_view(slot, result, dimension, p.x >> 4, p.z >> 4);
}

bool open(const PlaySlotPtr& slot, mc_chunk_store* store, Pos p, std::uint32_t state, bool placed) {
    const int dimension = mc_store_dimension(store);
    ServerMoveOrigin origin{};
    Sign sign;
    if (!eligible(slot, dimension, p, &origin) || !mc::signs::read(store, p, state, sign) || !sign.editable)
        return false;
    const bool front = placed || front_side(state, p, play_slot_position(slot));
    if (!front && slot->codec && slot->codec->compatibility && slot->codec->compatibility->protocol() < 763)
        return false;
    // Only this tick thread grants editors. A vanished connection cannot
    // retain a reservation and a replacement block has a different identity.
    for (const auto& other : play_slots_snapshot_all()) {
        if (!other || other == slot) continue;
        const auto active = other->sign_editor.load();
        if (active && active->expected.data == sign.data && current(other, *active)) return false;
    }
    auto editor = std::make_shared<const SignEditor>(SignEditor{sign, state, slot->dimension_epoch.load(),
        origin.revision, dimension, front, std::chrono::steady_clock::now() + std::chrono::minutes(2)});
    WriteBuffer frame;
    append_play_open_sign_editor(frame, p.x, p.y, p.z, front);
    slot->sign_editor.store(editor);
    if (!send_in_view(slot, frame, dimension, p.x >> 4, p.z >> 4)) {
        slot->sign_editor.compare_exchange_strong(editor, {});
        return false;
    }
    return true;
}

void activate(const PlaySlotPtr& slot, const ManagedPlacement& request) {
    const auto [x, y, z] = request.position;
    auto* store = request.store;
    const Pos p{x, y, z};
    const bool allowed = eligible(slot, mc_store_dimension(store), p) &&
        play_store_read_block(store, x, y, z) == request.before && allow_block_open(request);
    // Clear placement prediction before the editor can trigger a reply.
    reply_block_interaction(slot, store, x, y, z, request.face, request.sequence, !allowed, nullptr);
    if (!allowed || !open(slot, store, p, request.before, false)) correct(slot, store, p);
}

void reject(const PlaySlotPtr& slot, mc_chunk_store* store, Pos p, const char* why) {
    log_net_hot("play conn=%llu Update Sign(0x3B) pos=(%d,%d,%d) REJECTED: %s",
                static_cast<unsigned long long>(slot->conn_index), p.x, p.y, p.z, why);
    correct(slot, store, p);
}

void submit(PlayRuntime& runtime, PlaySignUpdate update) {
    const auto& slot = runtime.slot;
    auto* store = mc_store_current();
    if (!slot || !store) return;
    const Pos p{update.x, update.y, update.z};
    const auto target = play_validate_block_target(runtime.position, runtime.chunk_view, store, p.x, p.y, p.z);
    if (target.status != PlayBlockTargetStatus::ok) {
        // Do not reveal the contents of a remote or unloaded chunk.
        slot->sign_editor.store({});
        return;
    }
    auto ticket = slot->sign_editor.load();
    if (!ticket || ticket->dimension != runtime.dimension ||
        ticket->front != update.front_text || ticket->expected.x != p.x ||
        ticket->expected.y != p.y || ticket->expected.z != p.z) {
        if (ticket) slot->sign_editor.compare_exchange_strong(ticket, {});
        reject(slot, store, p, "no editor for position and face");
        return;
    }
    ManagedPlacement request{store, {p.x, p.y, p.z}, 0, ticket->state, ticket->state,
        slot->entity_id, 0, 0, 0, false};
    request.sign = std::make_shared<const SignSubmission>(SignSubmission{ticket, std::move(update)});
    if (!enqueue_managed_placement(std::move(request))) {
        slot->sign_editor.compare_exchange_strong(ticket, {});
        reject(slot, store, p, "edit queue full");
    }
}

void commit(const PlaySlotPtr& slot, mc_chunk_store* store, const SignSubmission& request) {
    const auto& input = request.input;
    const Pos p{input.x, input.y, input.z};
    auto ticket = request.editor;
    // A duplicated packet, an old connection, a changed dimension or a
    // superseded request must never consume a newer editor.
    if (!ticket || !slot->sign_editor.compare_exchange_strong(ticket, {}) ||
        !current(slot, *ticket) || ticket->dimension != mc_store_dimension(store)) {
        reject(slot, store, p, "expired editor");
        return;
    }
    mc::signs::Lines lines;
    for (std::size_t i = 0; i < lines.size(); ++i) lines[i] = play_sign_line_nbt(input.texts[i]);
    Sign updated;
    if (!mc::signs::edit(ticket->expected, ticket->front, lines, updated) ||
        !mc::signs::write(store, ticket->state, ticket->expected, updated)) {
        reject(slot, store, p, "sign changed or unwritable");
        return;
    }
    WriteBuffer frame;
    append_play_sign_data(frame, p.x, p.y, p.z, *updated.display);
    int sent = 0;
    for (const auto& peer : play_slots_snapshot_all()) {
        if (send_in_view(peer, frame, ticket->dimension, p.x >> 4, p.z >> 4)) ++sent;
    }
    log_net("play conn=%llu Update Sign(0x3B) pos=(%d,%d,%d) front=%d -> Tile Entity Data(0x6) "
            "committed recipients=%d", static_cast<unsigned long long>(slot->conn_index),
            p.x, p.y, p.z, ticket->front ? 1 : 0, sent);
}
} // namespace sign_edit
