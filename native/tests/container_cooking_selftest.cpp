// Link against the matching C++ bridge DLL. The argument is the fixture's
// region directory. Every case loads a fresh copy of chunk (0,0) in memory.
// No world save, Java runtime or running server is needed.
#include "bridge/blockentity.h"
#include "bridge/itemdrop.h"
#include "bridge/nbt.h"
#include "bridge/store.h"
#include "datapack/datapack.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "world/brewing_rules.h"
#include "world/furnace_rules.h"

#include <array>
#include <cstdio>
#include <initializer_list>
#include <memory>
#include <stdexcept>
#include <string_view>
#include <vector>

namespace {
using namespace mc::containers;
using Bytes = std::vector<std::uint8_t>;
using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
constexpr Position center{8, 200, 8}, over{8, 201, 8}, under{8, 199, 8};
constexpr Position west{7, 200, 8}, east{9, 200, 8};

void require(bool ok, const char* message) {
    if (!ok) throw std::runtime_error(message);
}

std::uint32_t state(const char* name, const char* facing = nullptr) {
    const auto index = mc_reg_find_block(name);
    require(index >= 0, "unknown fixture block");
    const auto block = static_cast<std::uint32_t>(index);
    if (!facing) return mc_reg_block_default_state(block);
    const bool hopper = std::string_view(name) == "hopper";
    const char* keys[]{"facing", hopper ? "enabled" : "triggered"};
    const char* values[]{facing, hopper ? "true" : "false"};
    const auto result = mc_reg_state_of(block, keys, values, 2);
    require(mc_reg_block_of_state(result) == block, "invalid directional fixture");
    return result;
}

Bytes encode(const mc_nbt_tag* tag) {
    Bytes data(mc_nbt_serialized_size(tag));
    require(!data.empty() && mc_nbt_serialize(tag, data.data(), data.size()) == data.size(),
            "NBT encoding failed");
    return data;
}

Bytes marker() {
    // Timers are also valid keys inside custom data. Cached offsets must
    // resolve only the direct children of the block entity.
    const auto add = [](mc_nbt_tag* parent, mc_nbt_tag* node) {
        Tag child(node, mc_nbt_free);
        require(child && mc_nbt_append(parent, child.get()), "NBT fixture construction failed");
        child.release();
    };
    Tag data(mc_nbt_new_compound("minecraft:custom_data"), mc_nbt_free);
    add(data.get(), mc_nbt_new_short("lit_time_remaining", 1234));
    add(data.get(), mc_nbt_new_short("cooking_time_spent", 4321));
    add(data.get(), mc_nbt_new_int("TransferCooldown", 123456));
    Tag components(mc_nbt_new_compound("components"), mc_nbt_free);
    add(components.get(), data.release());
    Tag root(mc_nbt_new_compound(nullptr), mc_nbt_free);
    add(root.get(), components.release());
    return encode(root.get());
}

struct World {
    std::unique_ptr<mc_chunk_store, decltype(&mc_store_destroy)> owner{mc_store_create(), mc_store_destroy};
    mc_chunk_store* store = owner.get();
    std::vector<FurnaceTickChange> cooking;

    explicit World(const char* region) {
        mc_store_stats stats{};
        require(store && !mc_store_load_region(store, region, 0, 0, 1, 1, &stats) && stats.chunks_loaded,
                "fixture must include chunk (0,0)");
    }
    ~World() { forget(store); }

    std::uint32_t block(Position p) const { return mc_store_get(store, p.x, p.y, p.z); }

    void place(Position p, const char* name, const char* facing = nullptr) const {
        require(apply_block(store, p, 0, state(name, facing)) == Status::ok, "could not place block in air");
    }

    Snapshot get(Position p = center) const {
        Snapshot snapshot;
        require(read(store, p, kind_of_state(block(p)), snapshot) == Status::ok, "missing container");
        return snapshot;
    }

    void put(Position p, std::initializer_list<SlotEdit> edits) const {
        require(commit(store, p, get(p).revision, std::span(edits.begin(), edits.size())) == Status::ok,
                "slot mutation failed");
    }

    void transport(int ticks = 1) {
        for (int i = 0; i < ticks; ++i)
            require(mc_container_tick(store) >= 0, "transport tick failed");
    }

    void cook(int ticks, int changed = 1) {
        for (int i = 0; i < ticks; ++i)
            require(tick_furnaces(store, cooking) == changed, "unexpected number of advancing furnaces");
    }

    // Inspect the serialized image separately, rather than trusting the
    // snapshot and progress mirror to agree with their underlying bytes.
    void verify_image(Position p, int tagged_slot) const {
        const auto snapshot = get(p);
        TileView tile;
        require(tile_inventory(store, p, {}, tile) == Status::ok && tile.count == 1 &&
                tile.parts[0].revision == snapshot.revision, "stale tile image");
        const auto& bytes = tile.parts[0].entity;
        Tag root(mc_nbt_parse(bytes.data(), bytes.size()), mc_nbt_free);
        require(root && encode(root.get()) == bytes, "corrupt tile NBT");
        if (snapshot.kind == Kind::hopper) {
            const auto* cooldown = mc_nbt_find(root.get(), "TransferCooldown");
            require(mc_nbt_type(cooldown) == MC_NBT_INT &&
                    mc_nbt_get_int(cooldown, -1) == snapshot.transfer_cooldown, "serialized cooldown mismatch");
        } else if (snapshot.progress().count == 4) {
            const char* names[]{"lit_time_remaining", "lit_total_time", "cooking_time_spent", "cooking_total_time"};
            MenuProgress progress;
            require(menu_generation(store, p, &progress) == snapshot.menu_revision() && progress.count == 4 &&
                    progress.values == snapshot.progress().values, "wrong menu timer values");
            for (int i = 0; i < 4; ++i) {
                const auto* timer = mc_nbt_find(root.get(), names[i]);
                require(mc_nbt_type(timer) == MC_NBT_SHORT &&
                        mc_nbt_get_int(timer, -1) == progress.values[i], "serialized furnace timer mismatch");
            }
        }
        auto* items = mc_nbt_find(root.get(), "Items");
        int found = 0;
        for (std::size_t i = 0; i < mc_nbt_count(items); ++i) {
            auto* item = mc_nbt_at(items, i);
            if (mc_nbt_get_int(mc_nbt_find(item, "Slot"), -1) != tagged_slot) continue;
            const auto& stack = snapshot.slots[tagged_slot];
            const char* id = mc_nbt_get_string(mc_nbt_find(item, "id"));
            require(id && id == stack.id && mc_nbt_get_int(mc_nbt_find(item, "count"), -1) == stack.count &&
                    mc_nbt_remove(item, "Slot") && mc_nbt_remove(item, "id") && mc_nbt_remove(item, "count") &&
                    encode(item) == marker() && stack.payload == marker(), "item data changed in tile image");
            ++found;
        }
        require(found == 1, "missing or duplicated tagged item");
    }
};

void relight(World& w) {
    w.place(center, "furnace");
    const auto cold = w.block(center);
    const auto lit = furnace_lit_state(cold, 1);
    const auto identity = w.get().incarnation;
    w.cook(2, 0);
    const auto force = [&](std::uint32_t value) {
        require(mc_store_set(w.store, center.x, center.y, center.z, value) &&
                mc_store_commit(w.store) == 1 && w.block(center) == value, "external block write failed");
    };
    force(lit);
    w.cook(1);
    require(w.block(center) == cold, "idle furnace stayed lit");
    w.put(center, {{0, {"minecraft:raw_iron", 1, {}}}, {1, {"minecraft:coal", 1, {}}}});
    w.cook(1);
    force(cold);
    w.cook(1);
    require(w.block(center) == lit && w.get().incarnation == identity &&
            w.get().timers.cooking_time_spent == 2, "active furnace did not relight or lost contents");
}

void list_edits(World& w) {
    w.place(center, "barrel");
    w.put(center, {{2, {"minecraft:coal", 2, marker()}}, {5, {"minecraft:stone", 4, {}}},
                   {7, {"minecraft:dirt", 1, marker()}}, {8, {"minecraft:coal", 1, {}}},
                   {12, {"minecraft:stone", 16, {}}}});
    w.put(center, {{2, {"minecraft:coal", 1, marker()}}, {5, {}}, {8, {}},
                   {12, {"minecraft:iron_ingot", 3, marker()}}, {1, {"minecraft:apple", 2, {}}}});
    for (const int slot : {2, 7, 12}) w.verify_image(center, slot);
    TileView before, after;
    require(tile_inventory(w.store, center, {}, before) == Status::ok, "missing edited image");
    const auto& image = before.parts[0].entity;
    Tag root(mc_nbt_parse(image.data(), image.size()), mc_nbt_free);
    auto* items = mc_nbt_find(root.get(), "Items");
    require(mc_nbt_count(items) == 4, "unexpected edited item count");
    const int expected[]{2, 7, 12, 1};
    for (int i = 0; i < 4; ++i)
        require(mc_nbt_get_int(mc_nbt_find(mc_nbt_at(items, i), "Slot"), -1) == expected[i],
                "unrelated slots reordered or removed");
    const auto snapshot = w.get();
    const SlotEdit invalid[]{{12, {}}, {2, {"minecraft:coal", 3, {10, 0, 0, 0, 12}}}};
    require(commit(w.store, center, snapshot.revision, invalid) == Status::invalid &&
            tile_inventory(w.store, center, {}, after) == Status::ok &&
            after.parts[0].revision == snapshot.revision && after.parts[0].entity == image &&
            w.get().slots == snapshot.slots, "malformed replacement partially committed");
}

void family(World& w, const char* name, const char* input, const char* result, int duration) {
    w.place(center, name);
    const auto cold = w.block(center);
    w.cook(2, 0);
    w.put(center, {{0, {input, 2, marker()}}, {1, {"minecraft:coal", 2, {}}}});
    const int burn = duration * 8;
    const auto before_ignition = w.get();
    w.cook(1);
    const auto started = w.get();
    require(before_ignition.menu_revision() != started.menu_revision() &&
            commit_ticking_menu(w.store, center, before_ignition, {}) == Status::ok &&
            started.revision == w.get().revision && started.slots == w.get().slots,
            "ignition rejected a player-only cursor return or rewound the fuel");
    const SlotEdit restore_fuel{1, before_ignition.slots[1]};
    require(commit_ticking_menu(w.store, center, before_ignition, {&restore_fuel, 1}) == Status::stale,
            "a stale fuel edit restored consumed fuel");
    require(started.timers == FurnaceTimers{burn, burn, 1, duration} && started.slots[1].count == 1 &&
            w.cooking.size() == 1 && w.cooking[0].lit_changed && w.cooking[0].slots_changed &&
            w.cooking[0].block_state == w.block(center) && w.block(center) != cold, "wrong ignition");
    w.cook(duration - 2);
    const auto near = w.get();
    require(near.timers == FurnaceTimers{burn - duration + 2, burn, duration - 1, duration} &&
            near.slots[2] == Stack{} && w.cooking.empty() && near.revision != started.revision &&
            near.menu_revision() == started.menu_revision(), "progress changed inventory or notified early");
    w.verify_image(center, 0);
    w.cook(1);
    const auto done = w.get();
    require(done.slots[0] == Stack{input, 1, marker()} && done.slots[2] == Stack{result, 1, {}} &&
            done.has_recipe_history && done.timers == FurnaceTimers{burn - duration + 1, burn, 0, duration} &&
            done.menu_revision() != near.menu_revision() && w.cooking.size() == 1 &&
            w.cooking[0].slots_changed && !w.cooking[0].lit_changed, "wrong finish or recipe history");
    w.cook(5);
    w.verify_image(center, 0);
    const SlotEdit clear{2, {}};
    int xp = -1;
    require(commit_ticking_menu(w.store, center, near, {&clear, 1}, &xp) == Status::stale && xp == -1,
            "outdated result click accepted");
    require(commit_ticking_menu(w.store, center, done, {&clear, 1}, &xp) == Status::ok &&
            xp >= 0 && xp <= 1 && !w.get().has_recipe_history && w.get().timers.cooking_time_spent == 5,
            "result click lost progress or retained XP");
    require(commit_ticking_menu(w.store, center, done, {&clear, 1}, &xp) == Status::stale,
            "double result claim");
}

void menu(World& w) {
    w.place(center, "furnace");
    w.put(center, {{0, {"minecraft:raw_iron", 2, {}}}, {1, {"minecraft:coal", 2, {}}}});
    w.cook(1);
    const auto seen = w.get();
    w.cook(14);
    const auto latest = w.get();
    const SlotEdit add{1, {"minecraft:coal", 3, marker()}};
    require(commit(w.store, center, seen.revision, {&add, 1}) == Status::stale, "stale whole tile commit");
    require(commit_ticking_menu(w.store, center, seen, {&add, 1}) == Status::ok &&
            w.get().timers == latest.timers, "slot commit rewound newer timers");
    w.cook(2);
    w.verify_image(center, 1);
    w.put(center, {{1, seen.slots[1]}});
    require(w.get().slots == seen.slots &&
            commit_ticking_menu(w.store, center, seen, {&add, 1}) == Status::stale, "slot ABA accepted");
    const auto current = w.get();
    require(apply_block(w.store, center, w.block(center), 0) == Status::ok, "remove furnace");
    w.place(center, "furnace");
    require(w.get().incarnation != current.incarnation &&
            commit_ticking_menu(w.store, center, current, {&add, 1}) == Status::stale &&
            commit_ticking_menu(w.store, center, current, {}) == Status::stale &&
            w.get().slots[1] == Stack{}, "replaced furnace accepted a previous menu");
}

void guarded_output(World& w) {
    w.place(center, "furnace");
    w.put(center, {{0, {"minecraft:raw_iron", 2, {}}}, {1, {"minecraft:coal", 1, {}}},
                   {2, {"minecraft:iron_ingot", 1, marker()}}});
    const auto blocked = w.get();
    w.cook(205, 0);
    require(w.get().revision == blocked.revision && w.get().slots == blocked.slots,
            "plain recipe overwrote tagged result or consumed fuel");
    w.put(center, {{2, {"minecraft:iron_ingot", 63, {}}}});
    w.cook(200);
    require(w.get().slots[2] == Stack{"minecraft:iron_ingot", 64, {}}, "last free output space not used");
    w.cook(10);
    require(!w.get().timers.cooking_time_spent && w.get().slots[0].count == 1, "smelted into a full output");
}

void sponge(World& w) {
    w.place(center, "furnace");
    w.put(center, {{0, {"minecraft:wet_sponge", 1, {}}}, {1, {"minecraft:lava_bucket", 1, {}}}});
    w.cook(199);
    require(w.get().slots[1] == Stack{"minecraft:bucket", 1, {}} && !w.get().slots[2].count,
            "lava fuel did not leave an empty bucket before completion");
    w.cook(1);
    const auto done = w.get();
    require(done.slots[0] == Stack{} && done.slots[1] == Stack{"minecraft:water_bucket", 1, {}} &&
            done.slots[2] == Stack{"minecraft:sponge", 1, {}} && done.timers.lit_time_remaining == 19801,
            "wet sponge did not fill remaining bucket");
}

void feed(World& w, const char* block, const char* ingredient) {
    w.place(center, block);
    w.place(over, "hopper", "down");
    w.place(west, "hopper", "east");
    w.put(over, {{0, {ingredient, 2, marker()}}});
    w.put(west, {{0, {"minecraft:coal", 2, marker()}}});
    w.transport();
    const auto loaded = w.get();
    require(loaded.slots[0] == Stack{ingredient, 1, marker()}, "top hopper missed input slot");
    require(loaded.slots[1] == Stack{"minecraft:coal", 1, marker()}, "side hopper missed fuel slot");
    const auto waiting = w.get(west);
    require(waiting.transfer_cooldown == 8 && waiting.slots[0] == loaded.slots[1] &&
            w.get(over).slots[0] == loaded.slots[0], "wrong hopper cooldown or source count");
    w.transport(7);
    const auto ready = w.get(west);
    require(ready.revision != waiting.revision && ready.menu_revision() == waiting.menu_revision() &&
            ready.transfer_cooldown == 1 && w.get().slots == loaded.slots, "cooldown caused an early transfer");
    w.verify_image(west, 0);
    w.verify_image(center, 0);
    w.verify_image(center, 1);
    w.transport();
    const auto twice = w.get();
    require(twice.slots[0] == Stack{ingredient, 2, marker()} &&
            twice.slots[1] == Stack{"minecraft:coal", 2, marker()} &&
            w.get(over).slots[0] == Stack{} && w.get(west).slots[0] == Stack{}, "lost item on second transfer");
    const SlotEdit restore{0, waiting.slots[0]};
    require(commit_ticking_menu(w.store, west, waiting, {&restore, 1}) == Status::stale,
            "stale hopper menu restored moved fuel");
}

void merge_after_move(World& w) {
    w.place(center, "hopper");
    w.place(over, "chest");
    w.put(over, {{0, {"minecraft:stone", 3, {}}}});
    w.transport();
    require(w.get().slots[0] == Stack{"minecraft:stone", 1, {}}, "initial pull");
    w.put(center, {{0, {}}, {1, {"minecraft:stone", 1, marker()}}, {2, w.get().slots[0]}});
    w.transport(16);
    const auto after = w.get();
    require(after.slots[0] == Stack{} && after.slots[1] == Stack{"minecraft:stone", 1, marker()} &&
            after.slots[2] == Stack{"minecraft:stone", 3, {}} && w.get(over).slots[0] == Stack{},
            "pull split the moved stack or merged different payloads");
    w.verify_image(center, 1);
}

void reject_fuel(World& w) {
    w.place(center, "furnace");
    w.place(west, "hopper", "east");
    w.put(west, {{0, {"minecraft:raw_iron", 3, marker()}}});
    const auto before = w.get(west);
    const auto empty = w.get();
    w.transport(9);
    require(w.get().revision == empty.revision && w.get(west).slots == before.slots &&
            !w.get(west).transfer_cooldown, "invalid side fuel entered the furnace");
    w.put(west, {{1, {"minecraft:coal", 1, {}}}});
    w.transport();
    require(w.get().slots[0] == Stack{} && w.get().slots[1] == Stack{"minecraft:coal", 1, {}} &&
            w.get(west).slots[0] == before.slots[0] && !w.get(west).slots[1].count,
            "invalid first candidate blocked a valid fuel stack");
}

void drain(World& w, const char* fuel, bool drainable) {
    w.place(center, "furnace");
    w.place(under, "hopper", "down");
    const Stack input{"minecraft:raw_iron", 3, {}}, remainder{fuel, 1, {}};
    const Stack output{"minecraft:iron_ingot", 1, marker()};
    w.put(center, {{0, input}, {1, remainder}, {2, output}});
    w.transport();
    require(w.get().slots[2] == Stack{} && w.get().slots[1] == remainder && w.get(under).slots[0] == output,
            "bottom hopper did not take result first");
    w.transport(8);
    w.verify_image(under, 0);
    require(w.get().slots[0] == input && w.get().slots[1] == (drainable ? Stack{} : remainder) &&
            w.get(under).slots[1] == (drainable ? remainder : Stack{}), "incorrect fuel/remainder extraction");
}

void dropper(World& w, bool full) {
    w.place(center, "dropper", "east");
    w.place(east, "barrel");
    // Use a plain stack for the blocked case: the general NBT ejection
    // guard must not mask a fallback-to-world bug on a full destination.
    const auto source = Stack{"minecraft:iron_ingot", 2, full ? Bytes{} : marker()};
    w.put(center, {{0, source}});
    if (full) {
        std::array<SlotEdit, 27> fill{};
        for (int i = 0; i < 27; ++i) fill[i] = {i, {"minecraft:stone", 64, {}}};
        require(commit(w.store, east, w.get(east).revision, fill) == Status::ok, "fill target");
    } else {
        w.put(east, {{0, {"minecraft:iron_ingot", 3, {}}}});
    }
    const auto before = w.get(east);
    const auto drops = mc_itemdrop_active_count();
    w.place(west, "redstone_block");
    w.transport(3);
    require(w.get().slots[0] == source && w.get(east).slots == before.slots &&
            mc_itemdrop_active_count() == drops, "dropper fired before its delay");
    w.transport(5);
    if (full) {
        const bool retained = w.get().slots[0] == source && w.get(east).slots == before.slots;
        const bool no_drops = mc_itemdrop_active_count() == drops;
        require(retained || no_drops, "full destination ejected source item into world");
        require(retained, "full destination swallowed source item");
        require(no_drops, "full destination duplicated item into world");
    } else {
        require(w.get().slots[0] == Stack{"minecraft:iron_ingot", 1, marker()} &&
                w.get(east).slots[0] == before.slots[0] && w.get(east).slots[1] == w.get().slots[0] &&
                mc_itemdrop_active_count() == drops, "dropper lost data or retriggered while powered");
        w.verify_image(east, 1);
    }
}
void dispense_barrel(World& w) {
    w.place(center, "dispenser", "east");
    w.put(center, {{0, {"minecraft:barrel", 2, {}}}});
    const int drops = mc_itemdrop_active_count();
    w.place(west, "redstone_block");
    w.transport(3);
    require(!w.block(east) && w.get().slots[0].count == 2, "early dispenser placement");
    w.transport();
    require(w.block(east) == state("barrel") && w.get().slots[0].count == 1 &&
            mc_itemdrop_active_count() == drops, "placement did not move exactly one barrel");
    // Check the entity immediately, before the next discovery pass could
    // hide a missing block entity by constructing it lazily.
    const auto created = w.get(east);
    require(created.kind == Kind::barrel && created.incarnation && created.slot_count == 27 &&
            created.slots == Snapshot{}.slots, "placed barrel missing a fresh inventory");
    w.put(east, {{26, {"minecraft:iron_ingot", 2, marker()}}});
    w.transport(8);
    w.verify_image(east, 26);
    require(w.get(east).incarnation == created.incarnation && w.get().slots[0].count == 1 &&
            mc_itemdrop_active_count() == drops, "held signal dispensed twice");
}

void reject_ejection(World& w, const char* machine, bool blocked) {
    w.place(center, machine, "east");
    if (blocked) w.place(east, "stone");
    w.put(center, {{0, {"minecraft:barrel", 2, marker()}}});
    const auto before = w.get();
    const auto target = w.block(east);
    const int drops = mc_itemdrop_active_count();
    w.place(west, "redstone_block");
    w.transport(8);
    require(w.get().slots == before.slots && w.block(east) == target && mc_itemdrop_active_count() == drops,
            "unsupported item became a block, lost its payload or was ejected");
    w.verify_image(center, 0);
}

Stack potion(const char* id) {
    Bytes data(512);
    const auto size = brewing_build_payload("minecraft:potion", id, data.data(), data.size());
    require(size && size <= data.size(), "cannot encode potion");
    data.resize(size);
    return {"minecraft:potion", 1, std::move(data)};
}

void brew_swap(World& w) {
    w.place(center, "brewing_stand");
    const auto awkward = potion("minecraft:awkward");
    const Stack replacement{"minecraft:magma_cream", 1, {}};
    w.put(center, {{0, awkward}, {3, {"minecraft:sugar", 1, {}}}, {4, {"minecraft:blaze_powder", 1, {}}}});
    w.transport();
    const auto started = w.get();
    require(started.brew_time == 400 && started.brew_fuel == 19 && !started.slots[4].count,
            "first potion did not start");
    w.transport(399);
    const auto last = w.get();
    require(last.brew_time == 1 && last.slots == started.slots && last.menu_revision() == started.menu_revision(),
            "brewing did not reach its last tick without changing slots");
    w.put(center, {{3, replacement}});
    w.transport();
    const auto cancelled = w.get();
    require(!cancelled.brew_time && cancelled.brew_fuel == 19 && cancelled.slots[0] == awkward &&
            cancelled.slots[3] == replacement, "last-tick ingredient swap inherited the old recipe progress");
    w.transport();
    require(w.get().brew_time == 400 && w.get().brew_fuel == 18, "replacement recipe did not start from zero");
    w.transport(399);
    require(w.get().brew_time == 1 && w.get().slots[0] == awkward, "replacement potion finished early");
    w.transport();
    const auto result = w.get();
    require(!result.brew_time && result.brew_fuel == 18 && result.slots[3] == Stack{} &&
            result.slots[0] == potion("minecraft:fire_resistance"), "wrong replacement potion or ingredient count");
}
} // namespace

int main(int argc, char** argv) try {
    require(argc == 2, "pass the fixture region directory");
    require(mc_datapack_recipes_load_vanilla() > 0, "vanilla recipe load failed");
    mc_itemdrop_ensure_init();
    int passed = 0, failed = 0;
    const auto test = [&](const char* name, auto body, auto... args) {
        try {
            World w(argv[1]);
            body(w, args...);
            std::printf("PASS %s\n", name);
            ++passed;
        } catch (const std::exception& e) {
            std::fprintf(stderr, "FAIL %s: %s\n", name, e.what());
            ++failed;
        }
    };
    test("smelting", family, "furnace", "minecraft:raw_iron", "minecraft:iron_ingot", 200);
    test("blasting", family, "blast_furnace", "minecraft:raw_iron", "minecraft:iron_ingot", 100);
    test("smoking", family, "smoker", "minecraft:beef", "minecraft:cooked_beef", 100);
    test("lit property after external writes", relight);
    test("sparse list edits and rollback", list_edits);
    test("menu transactions", menu);
    test("result stacking", guarded_output);
    test("wet sponge", sponge);
    test("last tick ingredient change", brew_swap);
    test("furnace hoppers", feed, "furnace", "minecraft:raw_iron");
    test("blast furnace hoppers", feed, "blast_furnace", "minecraft:raw_iron");
    test("smoker hoppers", feed, "smoker", "minecraft:beef");
    test("merge after hopper GUI move", merge_after_move);
    test("invalid fuel", reject_fuel);
    test("bottom keeps coal", drain, "minecraft:coal", false);
    test("bottom takes bucket", drain, "minecraft:bucket", true);
    test("bottom takes water bucket", drain, "minecraft:water_bucket", true);
    test("dropper into barrel", dropper, false);
    test("dispenser creates container", dispense_barrel);
    test("dispenser rejects tagged placement", reject_ejection, "dispenser", false);
    test("dispenser rejects tagged ejection", reject_ejection, "dispenser", true);
    test("dropper rejects tagged ejection", reject_ejection, "dropper", false);
    test("dropper into full barrel", dropper, true);
    std::printf("container cooking: %d passed, %d failed\n", passed, failed);
    return failed ? 1 : 0;
} catch (const std::exception& e) {
    std::fprintf(stderr, "FAIL setup: %s\n", e.what());
    return 1;
}
