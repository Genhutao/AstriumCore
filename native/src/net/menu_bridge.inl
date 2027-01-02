// Included in acceptor.cpp, after the native menu implementations.
// No live native addresses cross into a tick-thread callback. The byte image
// doubles as an optimistic compare token for plugin writes.
namespace menu_bridge {
using namespace mc::containers;
constexpr int cursor = mc::net::ender::kMenuSlots - 1;
constexpr auto frame_limit = mc::net::ender::kMaxBytes + 1024;

struct Access {
    PlaySlotPtr slot;
    std::shared_ptr<PlayRuntime> owner;
    std::unique_lock<std::mutex> menu;
    std::unique_lock<std::mutex> inventory;
    mc_chunk_store* store = nullptr;
    Position pos{};

    bool begin(int entity) {
        slot = play_slot_by_entity(entity);
        if (!slot) return false;
        owner = slot->runtime.lock();
        if (!owner) return false;
        menu = std::unique_lock(owner->menu_mutex, std::try_to_lock);
        if (!menu || owner->slot != slot) return false;
        inventory = std::unique_lock(slot->inventory_sync_mutex, std::try_to_lock);
        if (!inventory || slot->death_event_reported.load(std::memory_order_acquire) ||
            slot->respawning.load(std::memory_order_acquire)) return false;
        const int dimension = slot->dimension.load(std::memory_order_acquire);
        store = mc_store_dimension_store(dimension);
        if (!store && dimension == 0) store = mc_store_current();
        pos = {owner->open_window_x, owner->open_window_y, owner->open_window_z};
        return true;
    }

    static std::string_view type(int kind, Kind stored) {
        switch (kind) {
            case kOpenWindowNone: return "CRAFTING";
            case kOpenWindowCrafting: return "WORKBENCH";
            case kOpenWindowEnder: return "ENDER_CHEST";
            case kOpenWindowBeacon: return "BEACON";
            case kOpenWindowMerchant: return "MERCHANT";
            case kOpenWindowStonecutter: return "STONECUTTER";
            case kOpenWindowSmithing: return "SMITHING";
            case kOpenWindowEnchanting: return "ENCHANTING";
            case kOpenWindowAnvil: return "ANVIL";
            case kOpenWindowGrindstone: return "GRINDSTONE";
        }
        switch (stored) {
            case Kind::barrel: return "BARREL";
            case Kind::shulker_box: return "SHULKER_BOX";
            case Kind::furnace: return "FURNACE";
            case Kind::blast_furnace: return "BLAST_FURNACE";
            case Kind::smoker: return "SMOKER";
            case Kind::hopper: return "HOPPER";
            case Kind::dispenser: return "DISPENSER";
            case Kind::dropper: return "DROPPER";
            case Kind::brewing_stand: return "BREWING";
            case Kind::chest: case Kind::trapped_chest: return "CHEST";
            default: return {};
        }
    }

    bool read_top(StoredWindow& view) const {
        const auto& r = *owner;
        switch (r.open_window_kind) {
            case kOpenWindowNone:
            case kOpenWindowCrafting:
                view = r.crafting_window.view;
                if (!view.top_count() && r.open_window_kind == kOpenWindowNone) {
                    view.storage.slot_count = mc::net::PlayerGridView::kSlots;
                    view.forced_menu = container_slots::MenuKind::inventory;
                    view.descriptors.menu = *view.forced_menu;
                    view.descriptors.top_count = view.storage.slot_count;
                }
                return view.top_count() == (r.open_window_kind == kOpenWindowNone
                    ? mc::net::PlayerGridView::kSlots : mc::net::kPlayCraftingContainerSlots);
            case kOpenWindowMerchant:
                return read_merchant(slot->entity_id, r.merchant, view) == EnderRead::changed;
            case kOpenWindowPlugin:
                return read_plugin_inventory(slot->entity_id, view, r.protocol_menu) == EnderRead::changed;
            case kOpenWindowEnder:
                return read_ender_view(slot->entity_id, view, 0) == EnderRead::changed;
            case kOpenWindowStonecutter: return stonecutter_view(r.cutter, view);
            case kOpenWindowSmithing: return smithing_view(r.smithing, view);
            case kOpenWindowBeacon: return beacon_menu::snapshot(store,pos,r.beacon,view);
            case kOpenWindowEnchanting: return enchanting_view(r.enchanting, view);
            case kOpenWindowAnvil:
            case kOpenWindowGrindstone:
                view.forced_menu = r.repair.grindstone ? container_slots::MenuKind::grindstone
                                                     : container_slots::MenuKind::anvil;
                view.storage.slot_count = 3;
                view.storage.slots[0] = r.repair.left;
                view.storage.slots[1] = r.repair.right;
                view.storage.slots[2] = r.repair.result;
                return true;
            case kOpenWindowChest:
                return store && read_chest(store, pos, r.stored_window_kind, view.chest, view.storage,
                    view.second) == Status::ok && view.chest.layout == r.chest_binding.layout &&
                    view.chest.incarnations == r.chest_binding.incarnations;
            default:
                return store && mc::containers::read(store, pos, r.stored_window_kind, view.storage)
                    == Status::ok && view.storage.incarnation == r.stored_window_incarnation;
        }
    }

    static bool encode_image(const StoredWindow& view, WriteBuffer& bytes, std::string_view name,
                             Position location, std::uint64_t generation, int window, int state,
                             const Stack& carried) {
        if (name.empty() || view.top_count() < 1 || view.top_count() > cursor)
            return false;
        const auto text = [&](std::string_view value) {
            bytes.append_u16(static_cast<std::uint16_t>(value.size()));
            if (!value.empty()) bytes.append(value.data(), value.size());
        };
        bytes.append_i64(static_cast<std::int64_t>(generation));
        bytes.append_i32(window);
        bytes.append_i32(state);
        bytes.append_i64(static_cast<std::int64_t>(view.storage.menu_revision()));
        bytes.append_i64(static_cast<std::int64_t>(view.second ? view.second->revision : 0));
        bytes.append_i32(location.x);
        bytes.append_i32(location.y);
        bytes.append_i32(location.z);
        bytes.append_i32(view.top_count());
        text(name);
        text(view.recipe);
        std::vector<SlotEdit> records;
        for (int i = 0; i < view.top_count(); ++i)
            if (view.top(i).count) records.push_back({i, view.top(i)});
        if (carried.count) records.push_back({cursor, carried});
        WriteBuffer payload;
        if (!mc::net::ender::encode(records, payload, cursor + 1)) return false;
        if (payload.size()) bytes.append(payload.data(), payload.size());
        // Optional, after every stack. This data stays inside the host.
        for (const auto* part : {&view.storage, view.second ? &*view.second : nullptr}) {
            if (!part || !part->presentation) continue;
            const auto& field = *part->presentation;
            if (field.size() > 262144) return false;
            bytes.append_u8(255);
            bytes.append_i32(static_cast<std::int32_t>(field.size()));
            bytes.append(field.data(), field.size());
        }
        return bytes.size() <= frame_limit;
    }

    bool image(StoredWindow& view, WriteBuffer& bytes) const {
        if (!read_top(view)) return false;
        const auto& r = *owner;
        const auto name = view.custom_type.empty() ? type(r.open_window_kind, r.stored_window_kind)
                                                    : std::string_view(view.custom_type);
        return encode_image(view, bytes, name, pos, r.menu_generation, r.open_window_id,
            r.open_window_kind == kOpenWindowNone ? (slot->next_inventory_state_id - 1) & 0x7fff
                                                  : r.window_state_id, r.menu_cursor);
    }
};

bool get_bytes(JNIEnv* env, jbyteArray source, std::vector<std::uint8_t>& bytes) {
    if (!source) return false;
    auto length = env->GetArrayLength(source);
    if (length <= 0 || static_cast<std::size_t>(length) > frame_limit) return false;
    bytes.resize(length);
    env->GetByteArrayRegion(source, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
    return !env->ExceptionCheck();
}

bool send(PlayRuntime& r, StoredWindow& view) {
    const auto entity = r.slot->entity_id;
    if (r.open_window_kind == kOpenWindowNone)
        return publish_player_grid(r) &&
            inventory_send_container_sync_locked(r.slot, r.slot->conn_index, "plugin inventory edit");
    mc::net::PlayInventoryItem bottom[mc::net::kPlayInventorySyncSlots];
    if (!inventory_read_snapshot(bottom)) return false;
    const auto state = (r.window_state_id + 1) & 0x7fff;
    WriteBuffer frame;
    if (!append_stored_window(frame, entity, r.open_window_id, state, view, bottom, &r.menu_cursor) ||
        !play_slot_send_frame(r.slot, frame)) return false;
    r.window_state_id = state;
    if (r.open_window_kind == kOpenWindowChest) r.chest_binding = view.chest;
    if (r.stored_window_kind != Kind::none || r.open_window_kind == kOpenWindowEnder ||
            r.open_window_kind == kOpenWindowPlugin || r.open_window_kind == kOpenWindowMerchant) {
        r.stored_window_revision = view.storage.menu_revision();
        r.stored_progress = view.storage.progress();
    }
    return true;
}

bool apply(Access& access, StoredWindow& view, std::span<const std::uint8_t> edits) {
    auto& r = *access.owner;
    InventoryClickRequest request;
    request.entity_id = access.slot->entity_id;
    request.store = access.store;
    request.position = access.pos;
    request.cursor = &r.menu_cursor;
    request.next_cursor = r.menu_cursor;
    // Plugin cursor changes also need an item-return reservation in menus
    // whose ordinary clicks do not support a carried stack.
    request.snapshot.menu = container_slots::MenuKind::chest;
    request.snapshot.top_count = view.top_count();
    request.slot_edits.emplace();
    const bool craft = r.open_window_kind == kOpenWindowNone || r.stored_crafting_window;
    if (r.open_window_kind == kOpenWindowBeacon) request.beacon = &r.beacon;
    if (craft) request.crafting = &r.crafting_window;
    if (r.open_window_kind == kOpenWindowNone) {
        const auto position = play_slot_position(access.slot);
        request.position = {static_cast<int>(std::floor(position.x)),
                            static_cast<int>(std::floor(position.y)),
                            static_cast<int>(std::floor(position.z))};
    }
    std::uint64_t seen = 0;
    mc::net::Reader input(edits.data(), edits.size());
    std::optional<Stack> result;
    while (!input.empty()) {
        SlotEdit entry;
        if (!mc::net::ender::read_entry(input, cursor + 1, true, seen, entry)) return false;
        if (entry.slot == cursor) {
            request.next_cursor = std::move(entry.after);
            continue;
        }
        if (entry.slot >= view.top_count()) return false;
        if (craft && entry.slot == 0) {
            result = std::move(entry.after);
            continue;
        }
        if (!craft && !request.beacon && r.stored_window_kind == Kind::none) return false;
        auto& after = entry.slot < view.storage.slot_count ? view.storage.slots[entry.slot]
            : view.second->slots[entry.slot - view.storage.slot_count];
        after = entry.after;
        (*request.slot_edits)[request.slot_edit_count++] = std::move(entry);
    }
    const auto changes = std::span(*request.slot_edits).first(request.slot_edit_count);
    if (!reserve_menu_drops(request)) return false;
    if (craft) {
        if (!changes.empty()) recompute_crafting_result(view);
        if (result) {
            if (result->count && view.recipe.empty()) return false;
            view.storage.slots[0] = std::move(*result);
        }
        if (!changes.empty() || result) ++view.storage.revision;
    }
    if (!encode_stored_window(view)) return false;
    if (craft) {
        for (const auto& change : changes)
            r.crafting_window.drops[change.slot] = std::move(request.next_grid_drops[change.slot]);
        r.crafting_window.view = view;
    } else if (request.beacon && !changes.empty()) {
        if (!r.beacon.present(access.store,access.pos)) return false;
        r.beacon.payment = std::move(changes[0].after);
        r.beacon.drop = std::move(request.next_input_drop);
    } else if (!changes.empty()) {
        const auto status = r.open_window_kind == kOpenWindowChest
            ? commit_chest(access.store, view.chest, changes)
            : view.storage.ticking_menu()
            ? commit_ticking_menu(access.store, access.pos, view.storage, changes)
            : commit(access.store, access.pos, view.storage.revision, changes);
        if (status != Status::ok) return false;
    }
    if (r.menu_cursor != request.next_cursor) {
        r.menu_cursor = std::move(request.next_cursor);
        r.cursor_drop = std::move(request.next_cursor_drop);
    }
    // Once committed, a connection failure must never cause a plugin to
    // retry the edit. The regular menu sync will re-read authoritative data.
    if (!craft && !changes.empty()) {
        if (!access.read_top(view) || !encode_stored_window(view)) return true;
    }
    (void)send(r, view);
    return true;
}
} // namespace menu_bridge

#include "beacon_commit.inl"
#include "merchant_commit.inl"

jbyteArray JNICALL read_menu_view(JNIEnv* env, jclass, jint entity) {
    try {
        menu_bridge::Access access;
        if (!access.begin(entity)) return nullptr;
        const InventoryEntityScope scope(entity);
        StoredWindow view;
        WriteBuffer bytes;
        if (!access.image(view, bytes)) return nullptr;
        const auto size = static_cast<jsize>(bytes.size());
        auto result = env->NewByteArray(size);
        if (result) env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(bytes.data()));
        return result;
    } catch (...) { return nullptr; }
}

jboolean JNICALL edit_menu_view(JNIEnv* env, jclass, jint entity, jbyteArray expected, jbyteArray edits) {
    try {
        std::vector<std::uint8_t> before, changes;
        if (!menu_bridge::get_bytes(env, expected, before) ||
            !menu_bridge::get_bytes(env, edits, changes)) return JNI_FALSE;
        menu_bridge::Access access;
        if (!access.begin(entity)) return JNI_FALSE;
        const InventoryEntityScope scope(entity);
        StoredWindow view;
        WriteBuffer bytes;
        if (!access.image(view, bytes) || bytes.size() != before.size() ||
            !std::equal(before.begin(), before.end(), bytes.data())) return JNI_FALSE;
        if (access.owner->open_window_kind == kOpenWindowMerchant) {
            bool committed = false;
            return menu_bridge::trade_edit(env, access, view, changes, nullptr, 0, committed)
                ? JNI_TRUE : JNI_FALSE;
        }
        return menu_bridge::apply(access, view, changes) ? JNI_TRUE : JNI_FALSE;
    } catch (...) { return JNI_FALSE; }
}

jboolean JNICALL close_menu_view(JNIEnv*, jclass, jint entity, jlong generation) {
    try {
        menu_bridge::Access access;
        if (!access.begin(entity) ||
            static_cast<std::uint64_t>(generation) != access.owner->menu_generation) return JNI_FALSE;
        const InventoryEntityScope scope(entity);
        return close_stored_window(*access.owner) ? JNI_TRUE : JNI_FALSE;
    } catch (...) { return JNI_FALSE; }
}

std::int64_t before_menu_click(int entity, const mc::net::PlayWindowClick& click) {
    if (!inventory_jni_ensure()) return -1;
    auto& jni = inventory_jni();
    if (!jni.menu_click) return 0;
    bool attached = false;
    auto* env = inventory_attach(jni, attached);
    if (!env) return -1;
    const auto result = env->CallStaticLongMethod(jni.cls, jni.menu_click, entity,
        click.window_id, click.state_id, click.slot, click.button, click.mode);
    const bool failed = env->ExceptionCheck();
    inventory_jni_note_exception(env, "beforeMenuClick");
    inventory_detach(jni, attached);
    return failed ? -1 : result;
}

void notify_menu_close(int entity, int window) {
    if (!inventory_jni_ensure()) return;
    auto& jni = inventory_jni();
    if (!jni.menu_closed) return;
    bool attached = false;
    auto* env = inventory_attach(jni, attached);
    if (!env) return;
    env->CallStaticVoidMethod(jni.cls, jni.menu_closed, entity, window);
    inventory_jni_note_exception(env, "beforeMenuClose");
    inventory_detach(jni, attached);
}

namespace menu_bridge {
bool title_packet(JNIEnv* env, jbyteArray title, int window, int protocol, WriteBuffer& frame) {
    std::vector<std::uint8_t> nbt;
    if (!get_bytes(env, title, nbt) || nbt.size() > 262144 ||
        (nbt[0] != 8 && nbt[0] != 10) || protocol < 0 || protocol > 24) return false;
    WriteBuffer payload;
    payload.append_varint(window);
    payload.append_varint(protocol);
    payload.append(nbt.data(), nbt.size());
    packet_append(frame, mc::net::kPlayClientboundOpenWindow, payload.data(), payload.size());
    return true;
}
} // namespace menu_bridge

jboolean JNICALL open_custom_menu(JNIEnv* env, jclass, jint entity, jlong expected,
                                   jint protocol, jbyteArray title) {
    try {
        if (protocol == mc::net::kPlayMenuTypeMerchant && pending_villager &&
            pending_villager->actor == entity && !pending_villager->current(pending_villager->context))
            return JNI_FALSE;
        menu_bridge::Access access;
        if (!access.begin(entity)) return JNI_FALSE;
        const InventoryEntityScope scope(entity);
        auto& r = *access.owner;
        if (r.open_window_kind != kOpenWindowNone ||
            static_cast<std::uint64_t>(expected) != r.menu_generation) return JNI_FALSE;
        int window = r.next_window_id;
        if (window < 1 || window > 100) window = 1;
        StoredWindow view;
        WriteBuffer frame;
        const bool merchant = protocol == mc::net::kPlayMenuTypeMerchant;
        const auto opened = merchant ? read_merchant(entity, r.merchant, view)
                                     : read_plugin_inventory(entity, view, protocol);
        if (opened != EnderRead::changed ||
            !encode_stored_window(view) || !menu_bridge::title_packet(env, title, window, protocol, frame))
            return JNI_FALSE;
        // A player may have unreturned ingredients in their personal grid.
        if (!settle_menu_items(r)) return JNI_FALSE;
        mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
        if (!inventory_read_snapshot(inventory) ||
            !append_stored_window(frame, entity, window, 1, view, inventory) ||
            !play_slot_send_frame(r.slot, frame)) return JNI_FALSE;
        r.next_window_id = window >= 100 ? 1 : window + 1;
        r.protocol_menu = protocol;
        r.stored_window_kind = mc::containers::Kind::none;
        r.stored_window_revision = view.storage.revision;
        r.stored_window_incarnation = 0;
        r.open_window_kind = merchant ? kOpenWindowMerchant : kOpenWindowPlugin;
        r.stored_crafting_window = false;
        r.open_window_id = window;
        r.window_state_id = 1;
        r.open_window_x = r.open_window_y = r.open_window_z = 0;
        ++r.menu_generation;
        return JNI_TRUE;
    } catch (...) { return JNI_FALSE; }
}

jboolean JNICALL update_menu_title(JNIEnv* env, jclass, jint entity, jlong expected, jbyteArray title) {
    try {
        menu_bridge::Access access;
        if (!access.begin(entity)) return JNI_FALSE;
        const InventoryEntityScope scope(entity);
        auto& r = *access.owner;
        if (!r.open_window_id || r.menu_generation != static_cast<std::uint64_t>(expected)) return JNI_FALSE;
        StoredWindow view;
        WriteBuffer frame;
        mc::net::PlayInventoryItem inventory[mc::net::kPlayInventorySyncSlots];
        const int state = (r.window_state_id + 1) & 0x7fff;
        if (!menu_bridge::title_packet(env, title, r.open_window_id, r.protocol_menu, frame) ||
            !access.read_top(view) || !encode_stored_window(view) || !inventory_read_snapshot(inventory) ||
            !append_stored_window(frame, entity, r.open_window_id, state, view, inventory, &r.menu_cursor) ||
            !play_slot_send_frame(r.slot, frame)) return JNI_FALSE;
        r.window_state_id = state;
        return JNI_TRUE;
    } catch (...) { return JNI_FALSE; }
}

jboolean JNICALL update_menu_property(JNIEnv*, jclass, jint entity, jlong expected, jint key, jint value) {
    try {
        menu_bridge::Access access;
        if (!access.begin(entity)) return JNI_FALSE;
        auto& r = *access.owner;
        if (!r.open_window_id || r.menu_generation != static_cast<std::uint64_t>(expected) ||
            key < 0 || key > 9) return JNI_FALSE;
        WriteBuffer frame;
        mc::net::append_play_container_set_data(frame, r.open_window_id, key, value);
        return play_slot_send_frame(r.slot, frame) ? JNI_TRUE : JNI_FALSE;
    } catch (...) { return JNI_FALSE; }
}

// Construct the proposed view only if there are subscribers. In particular,
// cancelling InventoryOpenEvent must emit neither an Open Screen packet nor a
// lid animation. The normal opening path re-reads the world after the callback.
bool OpenAttempt::begin(PlayRuntime& r, const mc::net::PlayUseItemOn& use, std::uint32_t hit, int kind) {
    if (!inventory_jni_ensure()) return false;
    auto& jni = inventory_jni();
    if (kind == kOpenWindowBeacon && !jni.select_beacon) return false;
    if (!jni.open_listener || !jni.before_open || !jni.finish_open) return kind != kOpenWindowBeacon;
    bool attached = false;
    auto* env = inventory_attach(jni, attached);
    if (!env) return false;
    struct Exit {
        InventoryJni& jni;
        JNIEnv* env;
        bool attached;
        ~Exit() {
            inventory_jni_note_exception(env, "beforeMenuOpen");
            inventory_detach(jni, attached);
        }
    } detach{jni, env, attached};
    const bool observed = env->CallStaticBooleanMethod(jni.cls, jni.open_listener) == JNI_TRUE;
    if (env->ExceptionCheck()) return false;
    using namespace mc::containers;
    StoredWindow view;
    const Position pos{use.x, use.y, use.z};
    const auto stored = kind_of_state(hit);
    if (!observed && stored == Kind::none && kind != kOpenWindowBeacon) return true;
    auto* store = mc_store_current();
    {
        std::lock_guard lock(r.menu_mutex);
        expected = r.menu_generation;
        epoch = r.slot->dimension_epoch.load(std::memory_order_acquire);
    }
    switch (kind) {
        case kOpenWindowBeacon:
            if (!beacon_menu::snapshot(store,pos,{},view)) return false;
            break;
        case kOpenWindowChest:
            if (read_chest(store, pos, stored, view.chest, view.storage, view.second) != Status::ok)
                return false;
            if (chest_kind(stored)) {
                const auto blocked = [store](Position p) {
                    return mc::support::conductor(mc::net::play_store_read_block(store, p.x, p.y + 1, p.z));
                };
                const auto& layout = view.chest.layout;
                if (blocked(layout.first) || (layout.second && blocked(*layout.second))) return false;
            }
            break;
        case kOpenWindowFurnace: case kOpenWindowHopper:
        case kOpenWindowBrewing: case kOpenWindowDispenser:
            if (const auto status = mc::containers::read(store, pos, stored, view.storage);
                status != Status::ok) {
                if (status != Status::absent || kind == kOpenWindowFurnace) return false;
                if (!observed) return true; // Lazily initialized when opening.
                view.storage.slot_count = container_window_container_slots(kind);
            }
            break;
        case kOpenWindowEnder: view.storage.slot_count = mc::net::ender::kSlots; break;
        default: view.storage.slot_count = container_window_container_slots(kind); break;
    }
    if (view.storage.incarnation) {
        bound = true;
        incarnations[0] = view.storage.incarnation;
        presentation[0] = view.storage.presentation;
        if (view.second) {
            incarnations[1] = view.second->incarnation;
            presentation[1] = view.second->presentation;
        }
    }
    if (!observed && !presentation[0] && !presentation[1]) return true;
    WriteBuffer bytes;
    if (!menu_bridge::Access::encode_image(view, bytes, menu_bridge::Access::type(kind, stored),
            pos, expected + 1, -1, 0, {})) return false;
    const auto n = static_cast<jsize>(bytes.size());
    auto data = env->NewByteArray(n);
    if (!data) return false;
    env->SetByteArrayRegion(data, 0, n, reinterpret_cast<const jbyte*>(bytes.data()));
    if (env->ExceptionCheck()) {
        env->DeleteLocalRef(data);
        return false;
    }
    auto reply = static_cast<jbyteArray>(env->CallStaticObjectMethod(
        jni.cls, jni.before_open, r.slot->entity_id, data));
    env->DeleteLocalRef(data);
    if (env->ExceptionCheck() || !reply) return false;
    entity = r.slot->entity_id;
    bool valid_reply = env->GetArrayLength(reply) == 0 ||
        (menu_bridge::get_bytes(env, reply, title) && title.size() <= 262144 &&
         (title[0] == 8 || title[0] == 10));
    env->DeleteLocalRef(reply);
    return valid_reply;
}

bool OpenAttempt::valid(const PlayRuntime& r, const mc::net::PlayUseItemOn& use,
                        std::uint32_t hit) const {
    return !entity || (r.slot && entity == r.slot->entity_id && r.menu_generation == expected &&
        !r.slot->death_event_reported.load(std::memory_order_acquire) &&
        epoch == r.slot->dimension_epoch.load(std::memory_order_acquire) &&
        mc::net::play_store_read_block(mc_store_current(), use.x, use.y, use.z) == hit);
}

void OpenAttempt::append(WriteBuffer& frame, int window, int protocol, const char* key) const {
    if (title.empty()) {
        mc::net::append_play_open_window(frame, window, protocol, key);
        return;
    }
    WriteBuffer payload;
    payload.append_varint(window);
    payload.append_varint(protocol);
    payload.append(title.data(), title.size());
    packet_append(frame, mc::net::kPlayClientboundOpenWindow, payload.data(), payload.size());
}

OpenAttempt::~OpenAttempt() {
    if (!entity) return;
    auto& jni = inventory_jni();
    bool attached = false;
    if (auto* env = inventory_attach(jni, attached)) {
        env->CallStaticVoidMethod(jni.cls, jni.finish_open, entity,
            static_cast<jlong>(expected + 1), sent ? JNI_TRUE : JNI_FALSE);
        inventory_jni_note_exception(env, "finishMenuOpen");
        inventory_detach(jni, attached);
    }
}
