// Called inside the existing menu_bridge::Access lock order. The Java plan
// owns the player slots. The native side owns both inputs and the cursor.
namespace menu_bridge {
bool trade_edit(JNIEnv* env, Access& access, const StoredWindow& view,
                std::span<const std::uint8_t> edits, jobject plan, int xp, bool& committed) {
    auto& r = *access.owner;
    if (r.open_window_kind != kOpenWindowMerchant || xp < 0 ||
        (plan && view.storage.revision != r.stored_window_revision)) return false;
    const auto pos = play_slot_position(r.slot);
    InventoryClickRequest request;
    request.entity_id = access.slot->entity_id;
    request.position = {static_cast<int>(std::floor(pos.x)), static_cast<int>(std::floor(pos.y)),
                        static_cast<int>(std::floor(pos.z))};
    request.cursor = &r.menu_cursor;
    request.next_cursor = r.menu_cursor;
    request.merchant = &r.merchant;
    request.store = access.store;
    request.snapshot.menu = container_slots::MenuKind::merchant;
    request.snapshot.top_count = 3;
    auto& changes = request.slot_edits.emplace();
    mc::net::Reader input(edits.data(), edits.size());
    std::uint64_t seen = 0;
    while (!input.empty()) {
        SlotEdit entry;
        if (!mc::net::ender::read_entry(input, cursor + 1, true, seen, entry)) return false;
        if (entry.slot == cursor) {
            request.next_cursor = std::move(entry.after);
        } else {
            if (entry.slot < 0 || entry.slot >= 2) return false;
            if (entry.after != r.merchant.inputs[entry.slot])
                changes[request.slot_edit_count++] = std::move(entry);
        }
    }
    if (plan && seen != (std::uint64_t{3} | (std::uint64_t{1} << cursor))) return false;
    if (!reserve_menu_drops(request)) return false;
    mc::experience::RewardTicket reward;
    if (xp > 0 && !reward.reserve(r.slot->dimension.load(std::memory_order_acquire),
            r.slot->uuid, pos.x, pos.y + .5, pos.z)) return false;
    if (plan) {
        auto& jni = inventory_jni();
        if (!jni.commit_trade || env->CallStaticBooleanMethod(jni.cls, jni.commit_trade, plan) != JNI_TRUE ||
            env->ExceptionCheck()) return false;
    }
    // Everything needed after publication has been reserved. Never charge
    // twice because a disconnect raced the response.
    for (std::size_t i = 0; i < request.slot_edit_count; ++i) {
        auto& edit = changes[i];
        r.merchant.inputs[edit.slot] = std::move(edit.after);
        r.merchant.drops[edit.slot] = std::move(request.next_table_drops[edit.slot]);
    }
    if (r.menu_cursor != request.next_cursor) {
        r.menu_cursor = std::move(request.next_cursor);
        r.cursor_drop = std::move(request.next_cursor_drop);
    }
    committed = true;
    if (xp > 0) reward.commit(xp, mc::experience::SpawnReason::villager_trade);
    if (!sync_merchant(r, nullptr, true))
        r.slot->inventory_view_dirty.store(true, std::memory_order_release);
    return true;
}
} // namespace menu_bridge

jboolean JNICALL exchange_trade(JNIEnv* env, jclass, jint entity, jbyteArray expected,
                                 jbyteArray edits, jobject plan, jint xp) {
    bool committed = false;
    try {
        std::vector<std::uint8_t> before, changes;
        if (!plan || !menu_bridge::get_bytes(env, expected, before) ||
            !menu_bridge::get_bytes(env, edits, changes)) return JNI_FALSE;
        menu_bridge::Access access;
        if (!access.begin(entity) || access.owner->open_window_kind != kOpenWindowMerchant) return JNI_FALSE;
        const InventoryEntityScope scope(entity);
        StoredWindow view;
        WriteBuffer bytes;
        if (!access.image(view, bytes) || bytes.size() != before.size() ||
            !std::equal(before.begin(), before.end(), bytes.data())) return JNI_FALSE;
        return menu_bridge::trade_edit(env, access, view, changes, plan, xp, committed)
            ? JNI_TRUE : JNI_FALSE;
    } catch (...) { return committed ? JNI_TRUE : JNI_FALSE; }
}
