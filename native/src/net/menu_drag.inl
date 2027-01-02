// QUICK_CRAFT spans several packets but is a single transaction. Only slot
// numbers are accumulated. Never retain a client item, count or component.
enum class DragStatus { invalid, pending, complete };

DragStatus collect_drag(PlayRuntime& r, mc::net::PlayWindowClick& click) {
    std::lock_guard menu_lock(r.menu_mutex);
    std::lock_guard inventory_lock(r.slot->inventory_sync_mutex);
    auto& drag = r.drag;
    const int phase = click.button & 3;
    const int kind = static_cast<unsigned>(click.button) >> 2;
    const int state = r.open_window_kind == kOpenWindowNone
        ? (r.slot->next_inventory_state_id - 1) & 0x7fff : r.window_state_id;
    const auto reject = [&]() {
        drag.kind = -1;
        return DragStatus::invalid;
    };
    if (kind > 2 || phase == 3 || state != click.state_id || click.window_id != r.open_window_id ||
        !r.menu_cursor.count || r.slot->death_event_reported.load(std::memory_order_acquire) ||
        r.slot->respawning.load(std::memory_order_acquire)) return reject();
    if (phase == 0) {
        if (click.slot != container_slots::kOutsideSlot) return reject();
        drag.kind = kind;
        drag.generation = r.menu_generation;
        drag.state = state;
        drag.window = click.window_id;
        drag.count = 0;
        return DragStatus::pending;
    }
    if (drag.kind != kind || drag.generation != r.menu_generation ||
        drag.window != click.window_id || drag.state != state) return reject();
    if (phase == 1) {
        if (click.slot < 0 || static_cast<std::size_t>(click.slot) >= drag.slots.size()) return reject();
        for (std::size_t i = 0; i < drag.count; ++i)
            if (drag.slots[i] == click.slot) return DragStatus::pending;
        if (drag.count == drag.slots.size()) return reject();
        drag.slots[drag.count++] = click.slot;
        return DragStatus::pending;
    }
    if (click.slot != container_slots::kOutsideSlot || !drag.count) return reject();
    click.drag_slots = std::span(drag.slots).first(drag.count);
    click.button = kind;
    drag.kind = -1;
    return DragStatus::complete;
}

namespace menu_bridge {
struct DragPreview {
    std::int64_t revision = 0;
    int remaining = 0;
    std::array<jint, (container_slots::kMaxTopSlots + 36) * 2> slots{};
    int count = 0;

    bool prepare(int entity, const mc::net::PlayWindowClick& click) {
        Access access;
        if (!access.begin(entity)) return false;
        const InventoryEntityScope scope(entity);
        auto& r = *access.owner;
        StoredWindow view;
        if (!access.read_top(view) || !encode_stored_window(view) || !r.menu_cursor.count) return false;
        const int kind = r.open_window_kind;
        container_tx::PreparedClick plan;
        if (!apply_menu_click(entity, click, plan, &view, access.store, access.pos, false,
                kind == kOpenWindowNone || r.stored_crafting_window ? &r.crafting_window : nullptr,
                &r.menu_cursor, nullptr, kind == kOpenWindowStonecutter ? &r.cutter : nullptr,
                kind == kOpenWindowSmithing ? &r.smithing : nullptr,
                kind == kOpenWindowEnchanting ? &r.enchanting : nullptr,
                is_repair_window(kind) ? &r.repair : nullptr, &revision,
                kind == kOpenWindowMerchant ? &r.merchant : nullptr,
                kind == kOpenWindowBeacon ? &r.beacon : nullptr)) return false;
        remaining = plan.transaction.cursor.after.count;
        for (std::size_t i = 0; i < plan.transaction.change_count; ++i) {
            const auto& change = plan.transaction.changes[i];
            const int local = change.address.index;
            int raw = local;
            if (change.address.owner == container_slots::Owner::player) {
                raw = kind == kOpenWindowNone ? mc::net::play_inventory_menu_slot(local)
                    : view.top_count() + (local < 9 ? local + 27 : local - 9);
            }
            if (count + 2 > static_cast<int>(slots.size()) || raw < 0 ||
                change.after.count <= change.before.count) return false;
            slots[count++] = raw;
            slots[count++] = change.after.count;
        }
        return count > 0;
    }
};
} // namespace menu_bridge

std::int64_t before_menu_drag(PlayRuntime& runtime, mc::net::PlayWindowClick& click,
                              std::vector<std::uint8_t>& cursor) {
    if (!inventory_jni_ensure()) return -1;
    auto& jni = inventory_jni();
    if (!jni.observes_drag || !jni.preview_drag || !jni.menu_drag) return 0;
    bool attached = false;
    auto* env = inventory_attach(jni, attached);
    if (!env) return -1;
    struct Exit {
        InventoryJni& jni;
        JNIEnv* env;
        bool attached;
        ~Exit() {
            inventory_jni_note_exception(env, "beforeMenuDrag");
            inventory_detach(jni, attached);
        }
    } detach{jni, env, attached};
    if (!env->CallStaticBooleanMethod(jni.cls, jni.observes_drag)) return env->ExceptionCheck() ? -1 : 0;
    const auto& slot = runtime.slot;
    const int entity = slot->entity_id;
    const int mode = refresh_runtime_gamemode(runtime, slot->conn_index);
    if (mode == 3) return -1;
    click.creative = mode == 1;
    menu_bridge::DragPreview preview;
    if (!preview.prepare(entity, click)) return -1;
    // The preview lock scope must have ended before a listener can query this view.
    auto changes = env->NewIntArray(preview.count);
    if (!changes) return -1;
    env->SetIntArrayRegion(changes, 0, preview.count, preview.slots.data());
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(changes);
        return -1;
    }
    auto result = static_cast<jbyteArray>(env->CallStaticObjectMethod(jni.cls, jni.menu_drag,
        entity, click.window_id, click.state_id, click.button, preview.remaining, changes,
        static_cast<jlong>(preview.revision)));
    env->DeleteLocalRef(changes);
    if (env->ExceptionCheck() || !result) return -1;
    const bool ok = env->GetArrayLength(result) == 0 || menu_bridge::get_bytes(env, result, cursor);
    env->DeleteLocalRef(result);
    if (!ok) return -1;
    click.drag_cursor = cursor;
    return preview.revision;
}
