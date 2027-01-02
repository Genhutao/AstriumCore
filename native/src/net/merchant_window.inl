// Protocol 774. The native side owns the two temporary inputs and the
// cursor. The Java book provides a revisioned list of costs and a preview.
EnderRead read_merchant(int entity, const MerchantWindow& window, StoredWindow& view,
                         mc::containers::Revision previous = 0) {
    auto& jni = inventory_jni();
    if (!jni.read_merchant || !jni.close_merchant || !jni.select_trade || !jni.commit_trade)
        return EnderRead::failed;
    // Normal polling only compares the book revision. Do not serialize the
    // player's items or allocate Java byte arrays on every movement packet.
    if (previous) {
        bool attached = false;
        auto* env = inventory_attach(jni, attached);
        if (!env) return EnderRead::failed;
        auto data = static_cast<jbyteArray>(env->CallStaticObjectMethod(
            jni.cls, jni.read_merchant, entity, static_cast<jlong>(previous), static_cast<jbyteArray>(nullptr)));
        const bool failed = env->ExceptionCheck() || !data;
        const bool changed = !failed && env->GetArrayLength(data) != 0;
        if (data) env->DeleteLocalRef(data);
        inventory_jni_note_exception(env, "merchantRevision");
        inventory_detach(jni, attached);
        if (failed) return EnderRead::failed;
        if (!changed) return EnderRead::unchanged;
        previous = 0;
    }
    std::vector<mc::containers::SlotEdit> slots;
    for (int i = 0; i < 2; ++i)
        if (window.inputs[i].count) slots.push_back({i, window.inputs[i]});
    WriteBuffer input;
    if (!mc::net::ender::encode(slots, input, 2)) return EnderRead::failed;
    bool attached = false;
    auto* env = inventory_attach(jni, attached);
    if (!env) return EnderRead::failed;
    struct Scope {
        InventoryJni& jni;
        JNIEnv* env;
        bool attached;
        bool pushed;
        ~Scope() {
            inventory_jni_note_exception(env, "readMerchant");
            if (pushed) env->PopLocalFrame(nullptr);
            inventory_detach(jni, attached);
        }
    } scope{jni, env, attached, env->PushLocalFrame(3) >= 0};
    if (!scope.pushed) return EnderRead::failed;
    const auto n = static_cast<jsize>(input.size());
    auto pair = env->NewByteArray(n);
    if (!pair) return EnderRead::failed;
    if (n) env->SetByteArrayRegion(pair, 0, n, reinterpret_cast<const jbyte*>(input.data()));
    if (env->ExceptionCheck()) return EnderRead::failed;
    auto data = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        jni.cls, jni.read_merchant, entity, static_cast<jlong>(previous), pair));
    if (env->ExceptionCheck() || !data) return EnderRead::failed;
    const auto length = env->GetArrayLength(data);
    if (length < 13 || static_cast<std::size_t>(length) > mc::net::ender::kMaxBytes)
        return EnderRead::failed;
    std::vector<std::uint8_t> bytes(length);
    env->GetByteArrayRegion(data, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) return EnderRead::failed;
    mc::net::Reader reader(bytes.data(), bytes.size());
    using mc::net::CodecError;
    std::int64_t revision;
    std::int32_t size;
    const std::uint8_t* offers;
    if (reader.read_i64(revision) != CodecError::none || revision < 1 ||
        reader.read_i32(size) != CodecError::none || size < 1 || size > 2'000'000 ||
        reader.read_bytes(static_cast<std::size_t>(size), offers) != CodecError::none)
        return EnderRead::failed;
    view.storage.revision = static_cast<mc::containers::Revision>(revision);
    view.storage.slot_count = 3;
    view.forced_menu = container_slots::MenuKind::merchant;
    view.trade_offers.assign(offers, offers + size);
    for (int i = 0; i < 2; ++i) view.storage.slots[i] = window.inputs[i];
    if (!reader.empty()) {
        mc::containers::SlotEdit result;
        std::uint64_t seen = 0;
        if (!mc::net::ender::read_entry(reader, 3, false, seen, result) ||
            result.slot != 2 || !reader.empty()) return EnderRead::failed;
        view.storage.slots[2] = std::move(result.after);
    }
    return EnderRead::changed;
}

// Called with both menu and inventory locks held. A rejected purchase or
// selection needs a complete correction, including the offer's usage count.
bool sync_merchant(PlayRuntime& r, const mc::net::PlayWindowClick* click, bool force = false) {
    const int entity = r.slot->entity_id;
    const InventoryEntityScope scope(entity);
    StoredWindow view;
    auto read = read_merchant(entity, r.merchant, view, click || force ? 0 : r.stored_window_revision);
    if (read == EnderRead::unchanged) return true;
    if (read != EnderRead::changed || !encode_stored_window(view)) return close_stored_window(r);
    if (click) {
        const auto player = play_slot_position(r.slot);
        mc::containers::Position pos{static_cast<int>(std::floor(player.x)),
                                     static_cast<int>(std::floor(player.y)),
                                     static_cast<int>(std::floor(player.z))};
        container_tx::PreparedClick prepared;
        const bool accepted = click->state_id == r.window_state_id &&
            view.storage.revision == r.stored_window_revision && click->slot != 2 &&
            supported_click(*click) && refresh_runtime_gamemode(r, r.slot->conn_index) != 3 &&
            apply_menu_click(entity, *click, prepared, &view, mc_store_current(), pos, false, nullptr,
                &r.menu_cursor, &r.cursor_drop, nullptr, nullptr, nullptr, nullptr, nullptr, &r.merchant);
        if (!accepted) ++r.window_click_rejected;
        else {
            if (prepared.transaction.change_count) ++r.window_click_set_slots;
            view = {};
            if (read_merchant(entity, r.merchant, view) != EnderRead::changed ||
                !encode_stored_window(view)) return close_stored_window(r);
            if (view.storage.revision == r.stored_window_revision) view.trade_offers.clear();
        }
    }
    mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(inventory)) return close_stored_window(r);
    WriteBuffer frame;
    const int state = (r.window_state_id + 1) & 0x7fff;
    if (!append_stored_window(frame, entity, r.open_window_id, state, view, inventory, &r.menu_cursor))
        return close_stored_window(r);
    if (!play_slot_send_frame(r.slot, frame)) return false;
    r.window_state_id = state;
    r.stored_window_revision = view.storage.revision;
    return true;
}

bool handle_select_trade(const mc::net::PacketView& packet, PlayRuntime& runtime, std::string& why) {
    mc::net::Reader reader(packet.payload, packet.length);
    std::int32_t index = -1;
    if (reader.read_varint(index) != mc::net::CodecError::none || !reader.empty()) {
        why = "play: invalid Select Trade payload";
        return false;
    }
    std::uint64_t generation;
    {
        std::lock_guard guard(runtime.menu_mutex);
        if (!runtime.slot || runtime.open_window_kind != kOpenWindowMerchant) return true;
        generation = runtime.menu_generation;
    }
    // A listener may close the window, replace the merchant or change stock.
    auto& jni = inventory_jni();
    if (index >= 0 && index < 255 && jni.select_trade) {
        bool attached = false;
        if (auto* env = inventory_attach(jni, attached)) {
            const auto ok = env->CallStaticBooleanMethod(jni.cls, jni.select_trade,
                                                        runtime.slot->entity_id, index);
            const bool failed = env->ExceptionCheck();
            inventory_jni_note_exception(env, "selectTrade");
            inventory_detach(jni, attached);
            if (!failed && ok) return true;
        }
    }
    std::lock_guard guard(runtime.menu_mutex);
    if (runtime.menu_generation != generation || runtime.open_window_kind != kOpenWindowMerchant) return true;
    std::lock_guard lock(runtime.slot->inventory_sync_mutex);
    return sync_merchant(runtime, nullptr, true);
}
