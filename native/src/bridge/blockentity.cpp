// ============================================================================
//  方块实体（P4b-2）：容器 / 告示牌读取
//  契约：docs/contracts/blockentity-v1.md（冻结）
//
//  实现说明
//  ---------------------------------------------------------------------------
//  * chunk_metadata.cpp 负责已加载区块的选取、读取和解码，支持与 attrs 单次扫描。
//  * 读取区块 NBT 的 block_entities（1.18+）或旧字段 TileEntities 列表。
//  * 每条实体读取 id(string)、x/y/z(int)；容器类数 `Items` 列表长度；
//    告示牌数 `front_text.messages` 列表长度（旧版退化为 Text1..4）。
//  * 每个 store 单独发布结果，和运行时容器状态分离。
//  * id 截断到 63 字符 + NUL，避免溢出 mc_be_info::id[64]。
// ============================================================================
#include "blockentity.h"
#include "command_blocks.h"
#include "chunk_metadata.h"
#include "store.h"

#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <type_traits>
#include <utility>
#include <vector>

#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "nbt.h"
#include "worldsave.h"
#include "itemdrop.h"
#include "../world/furnace_data.h"
#include "../world/item_stack_limits.h"
#include "../world/furnace_rules.h"
#include "../datapack/cooking_index.h"
#include <random>
#include <chrono>
#include <cmath>
#include "../world/brewing_rules.h"
#include "../world/compost.h"

// 数据表：无参 BlockState.canBeReplaced()（native/gen/block_replaceable.gen.cpp）。
extern "C" int mc_reg_gen_state_replaceable(std::uint32_t state);

namespace {

bool int_like_value(mc_nbt_tag* t, std::int64_t& v) {
    if (t == nullptr) {
        return false;
    }
    const int type = mc_nbt_type(t);
    if (type != MC_NBT_BYTE && type != MC_NBT_SHORT && type != MC_NBT_INT &&
        type != MC_NBT_LONG) {
        return false;
    }
    v = mc_nbt_get_int(t, 0);
    return true;
}

void copy_id(char (&dst)[64], const std::string& s) {
    std::size_t n = s.size();
    if (n > 63) { n = 63; }
    if (n > 0) { std::memcpy(dst, s.data(), n); }
    dst[n] = '\0';
}

// 定位区块里的方块实体列表：优先 block_entities，兼容旧 TileEntities（可位于 Level 下）。
mc_nbt_tag* find_block_entity_list(mc_nbt_tag* root) {
    mc_nbt_tag* list = mc_nbt_find(root, "block_entities");
    if (list != nullptr && mc_nbt_type(list) == MC_NBT_LIST) { return list; }
    list = mc_nbt_find(root, "TileEntities");
    if (list != nullptr && mc_nbt_type(list) == MC_NBT_LIST) { return list; }
    mc_nbt_tag* level = mc_nbt_find(root, "Level");
    if (level != nullptr && mc_nbt_type(level) == MC_NBT_COMPOUND) {
        list = mc_nbt_find(level, "block_entities");
        if (list != nullptr && mc_nbt_type(list) == MC_NBT_LIST) { return list; }
        list = mc_nbt_find(level, "TileEntities");
        if (list != nullptr && mc_nbt_type(list) == MC_NBT_LIST) { return list; }
    }
    return nullptr;
}

// 告示牌文本行数：front_text.messages 列表长度；旧版退化为非空 Text1..4 计数。
std::uint32_t sign_line_count(mc_nbt_tag* entity) {
    mc_nbt_tag* front = mc_nbt_find(entity, "front_text");
    if (front != nullptr && mc_nbt_type(front) == MC_NBT_COMPOUND) {
        mc_nbt_tag* messages = mc_nbt_find(front, "messages");
        if (messages != nullptr && mc_nbt_type(messages) == MC_NBT_LIST) {
            return static_cast<std::uint32_t>(mc_nbt_count(messages));
        }
    }
    std::uint32_t lines = 0;
    for (int i = 1; i <= 4; ++i) {
        char key[8];
        std::snprintf(key, sizeof(key), "Text%d", i);
        const char* text = mc_nbt_get_string(mc_nbt_find(entity, key));
        if (text != nullptr && text[0] != '\0') {
            ++lines;
        }
    }
    return lines;
}

} // namespace

void mc::metadata::append_entities(std::vector<mc_be_info>& entities, mc_nbt_tag* root,
                                   const mc_chunk_store* s, mc_be_stats& stats) {
    mc_nbt_tag* list = find_block_entity_list(root);
    if (list == nullptr) { return; }

    const std::size_t entity_count = mc_nbt_count(list);
    for (std::size_t ei = 0; ei < entity_count; ++ei) {
        mc_nbt_tag* entity = mc_nbt_at(list, ei);
        if (entity == nullptr || mc_nbt_type(entity) != MC_NBT_COMPOUND) { continue; }

        std::int64_t x = 0;
        std::int64_t y = 0;
        std::int64_t z = 0;
        (void)int_like_value(mc_nbt_find(entity, "x"), x);
        (void)int_like_value(mc_nbt_find(entity, "y"), y);
        (void)int_like_value(mc_nbt_find(entity, "z"), z);

        // 只保留落在已装载区块内的实体（防御：坐标可能跨区块）。
        const int ex = static_cast<int>(x);
        const int ez = static_cast<int>(z);
        if (!mc_store_has_chunk(s, ex >> 4, ez >> 4)) { continue; }

        mc_be_info info{};
        const char* id = mc_nbt_get_string(mc_nbt_find(entity, "id"));
        if (id != nullptr) {
            copy_id(info.id, std::string(id));
        }
        info.x = static_cast<std::int32_t>(x);
        info.y = static_cast<std::int32_t>(y);
        info.z = static_cast<std::int32_t>(z);

        mc_nbt_tag* items = mc_nbt_find(entity, "Items");
        if (items != nullptr && mc_nbt_type(items) == MC_NBT_LIST) {
            info.item_count = static_cast<std::uint32_t>(mc_nbt_count(items));
        }
        info.line_count = sign_line_count(entity);

        if (info.item_count > 0) { ++stats.with_items; }
        if (info.line_count > 0) { ++stats.with_text; }
        ++stats.total;

        entities.push_back(info);
    }
}

extern "C" uint64_t mc_be_count(const mc_chunk_store* s) {
    if (!s) return 0;
    const auto& state = mc::metadata::state(s);
    std::shared_lock guard(state.mutex);
    return state.entities.size();
}

extern "C" int mc_be_at(const mc_chunk_store* s, uint64_t i, mc_be_info* out) {
    if (!s || !out) return -1;
    const auto& state = mc::metadata::state(s);
    std::shared_lock guard(state.mutex);
    if (i >= state.entities.size()) return -1;
    *out = state.entities[static_cast<std::size_t>(i)];
    return 0;
}

namespace mc::containers {
namespace {

using Tag = std::unique_ptr<mc_nbt_tag, decltype(&mc_nbt_free)>;
Tag tag(mc_nbt_tag* node = nullptr) { return Tag(node, mc_nbt_free); }

struct Entry {
    Snapshot snapshot;
    Status status = Status::absent;
    std::vector<std::uint8_t> entity;
    bool changed = false;
    bool check_lit = true;
    Revision brew_checked_revision = 0;
    std::uint32_t brew_checked_state = 0;
    std::array<std::size_t, 4> clock_offsets{};
    // task-190 运行时状态（不持久化；方块状态/NBT 为权威）：
    bool powered_prev = false;  // dispenser/dropper 红石上升沿检测
    int action_delay = 0;       // 4gt 触发延迟
    bool action_fired = false;  // 本次充能周期是否已发射
    std::string brew_ingredient;  // Item at start, not a reference to the mutable slot.
};
using Chunk = std::map<Position, Entry>;
using World = std::map<std::pair<int, int>, Chunk>;
std::mutex repository_mutex;
std::map<const mc_chunk_store*, World> repository;
std::map<const mc_chunk_store*, std::set<std::pair<int, int>>> discovered_chunks;
Revision next_revision = 1;

std::pair<int, int> chunk_of(Position pos) { return {pos.x >> 4, pos.z >> 4}; }

bool loaded(const mc_chunk_store* store, Position pos) {
    const auto [cx, cz] = chunk_of(pos);
    return store != nullptr && pos.y >= -64 && pos.y < 320 &&
           cx >= -MC_WS_MAX_CHUNK_COORD && cx <= MC_WS_MAX_CHUNK_COORD &&
           cz >= -MC_WS_MAX_CHUNK_COORD && cz <= MC_WS_MAX_CHUNK_COORD &&
           mc_store_has_chunk(store, cx, cz);
}

const char* entity_id(Kind kind) {
    switch (kind) {
        case Kind::chest: return "minecraft:chest";
        case Kind::trapped_chest: return "minecraft:trapped_chest";
        case Kind::barrel: return "minecraft:barrel";
        case Kind::shulker_box: return "minecraft:shulker_box";
        case Kind::furnace: return "minecraft:furnace";
        case Kind::blast_furnace: return "minecraft:blast_furnace";
        case Kind::smoker: return "minecraft:smoker";
        case Kind::hopper: return "minecraft:hopper";
        case Kind::dispenser: return "minecraft:dispenser";
        case Kind::dropper: return "minecraft:dropper";
        case Kind::brewing_stand: return "minecraft:brewing_stand";
        case Kind::none: return nullptr;
    }
    return nullptr;
}

bool furnace(Kind kind) {
    return kind == Kind::furnace || kind == Kind::blast_furnace || kind == Kind::smoker;
}

bool hopper_kind(Kind kind) { return kind == Kind::hopper; }
// Box insertion is restricted per stack. Extraction is allowed on every side.
bool hopper_container(Kind kind) { return kind != Kind::none; }
bool single_chest_window_kind(Kind kind) {
    return kind == Kind::barrel || kind == Kind::shulker_box;
}
bool dispenser_kind(Kind kind) {
    return kind == Kind::dispenser || kind == Kind::dropper;
}
bool brewing_kind(Kind kind) { return kind == Kind::brewing_stand; }

int container_slots(Kind kind) {
    switch (kind) {
        case Kind::furnace:
        case Kind::blast_furnace:
        case Kind::smoker: return 3;
        case Kind::brewing_stand: return BREWING_SLOT_COUNT;
        case Kind::hopper: return 5;
        case Kind::dispenser:
        case Kind::dropper: return 9;
        case Kind::chest:
        case Kind::trapped_chest:
        case Kind::barrel:
        case Kind::shulker_box: return kMaxSlots;
        case Kind::none: return 0;
    }
    return 0;
}

bool append(mc_nbt_tag* parent, Tag child) {
    if (!child || !mc_nbt_append(parent, child.get())) return false;
    (void)child.release();
    return true;
}

bool set(mc_nbt_tag* parent, Tag child) {
    if (!child || !mc_nbt_set(parent, child.get())) return false;
    (void)child.release();
    return true;
}

Tag parse(const std::vector<std::uint8_t>& bytes) {
    return bytes.empty() ? tag() : tag(mc_nbt_parse(bytes.data(), bytes.size()));
}

constexpr int kMissing = -1;
int integer(mc_nbt_tag* root, const char* name, int type, int fallback = kMissing) {
    auto* value = mc_nbt_find(root, name);
    return mc_nbt_type(value) == type ? static_cast<int>(mc_nbt_get_int(value, fallback))
                                      : fallback;
}

bool same_position(mc_nbt_tag* entity, Position pos) {
    auto* x = mc_nbt_find(entity, "x");
    auto* y = mc_nbt_find(entity, "y");
    auto* z = mc_nbt_find(entity, "z");
    return mc_nbt_type(x) == MC_NBT_INT && mc_nbt_type(y) == MC_NBT_INT &&
           mc_nbt_type(z) == MC_NBT_INT && mc_nbt_get_int(x, 0) == pos.x &&
           mc_nbt_get_int(y, 0) == pos.y && mc_nbt_get_int(z, 0) == pos.z;
}

bool valid_id(const std::string& id);  // 定义见下（stack id 合法性）

// ---------------------------------------------------------------------------
// task-190：方块状态属性读写 / 红石邻居信号 / 物品堆叠辅助
// ---------------------------------------------------------------------------
struct PropLayout {
    uint32_t block = 0, min_state = 0, pc = 0;
    uint32_t nv[8] = {};
    uint32_t stride[8] = {};
    bool ok = false;
};

bool layout_init(uint32_t block, PropLayout* out) {
    *out = PropLayout{};
    out->block = block;
    out->min_state = mc_reg_block_min_state(block);
    const uint32_t pc = mc_reg_prop_count(block);
    if (pc == 0u || pc > 8u) return false;
    out->pc = pc;
    for (uint32_t i = 0; i < pc; ++i) {
        mc_reg_prop_desc d{};
        if (mc_reg_prop_at(block, i, &d) != 0 || d.name == nullptr || d.num_values == 0u) {
            return false;
        }
        out->nv[i] = d.num_values;
    }
    uint32_t stride = 1u;
    for (uint32_t i = pc; i-- > 0;) {
        out->stride[i] = stride;
        stride *= out->nv[i];
        if (stride > 65536u) return false;
    }
    if (mc_reg_block_max_state(block) - out->min_state + 1u != stride) return false;
    out->ok = true;
    return true;
}

int prop_index(const PropLayout& l, const char* name) {
    for (uint32_t i = 0; i < l.pc; ++i) {
        mc_reg_prop_desc d{};
        if (mc_reg_prop_at(l.block, i, &d) == 0 && d.name != nullptr &&
            std::strcmp(d.name, name) == 0) {
            return static_cast<int>(i);
        }
    }
    return -1;
}

uint32_t digit_of(const PropLayout& l, uint32_t pi, uint32_t state) {
    return ((state - l.min_state) / l.stride[pi]) % l.nv[pi];
}

uint32_t compose_state(const PropLayout& l, const uint32_t* digits) {
    uint32_t state = l.min_state;
    for (uint32_t i = 0; i < l.pc; ++i) state += digits[i] * l.stride[i];
    return state;
}

bool state_prop_value(uint32_t state, const char* prop, char* out, std::size_t cap) {
    if (out == nullptr || cap == 0) return false;
    const uint32_t block = mc_reg_block_of_state(state & 0xFFFFu);
    PropLayout l;
    if (!layout_init(block, &l)) return false;
    const int pi = prop_index(l, prop);
    if (pi < 0) return false;
    const uint32_t d = digit_of(l, static_cast<uint32_t>(pi), state);
    const char* v = mc_reg_prop_value_name(block, static_cast<uint32_t>(pi), d);
    if (v == nullptr) return false;
    std::strncpy(out, v, cap - 1);
    out[cap - 1] = '\0';
    return true;
}

bool state_prop_is(uint32_t state, const char* prop, const char* value) {
    char buf[32];
    return state_prop_value(state, prop, buf, sizeof(buf)) && std::strcmp(buf, value) == 0;
}

int state_prop_int(uint32_t state, const char* prop, int fallback) {
    char buf[32];
    if (!state_prop_value(state, prop, buf, sizeof(buf))) return fallback;
    char* end = nullptr;
    const long v = std::strtol(buf, &end, 10);
    return end == buf ? fallback : static_cast<int>(v);
}

bool state_with_prop_value(uint32_t state, const char* prop, const char* value, uint32_t* out) {
    const uint32_t block = mc_reg_block_of_state(state & 0xFFFFu);
    PropLayout l;
    if (!layout_init(block, &l)) return false;
    int pi = -1, want = -1;
    for (uint32_t i = 0; i < l.pc && (pi < 0 || want < 0); ++i) {
        mc_reg_prop_desc d{};
        if (mc_reg_prop_at(block, i, &d) != 0 || d.name == nullptr) continue;
        if (std::strcmp(d.name, prop) != 0) continue;
        pi = static_cast<int>(i);
        for (uint32_t v = 0; v < d.num_values; ++v) {
            const char* vn = mc_reg_prop_value_name(block, i, v);
            if (vn != nullptr && std::strcmp(vn, value) == 0) {
                want = static_cast<int>(v);
                break;
            }
        }
    }
    if (pi < 0 || want < 0) return false;
    uint32_t digits[8] = {};
    for (uint32_t i = 0; i < l.pc; ++i) digits[i] = digit_of(l, i, state);
    digits[static_cast<uint32_t>(pi)] = static_cast<uint32_t>(want);
    *out = compose_state(l, digits);
    return true;
}

// facing 属性 -> 方向向量（north=-z / south=+z / west=-x / east=+x / up=+y / down=-y）。
bool facing_delta(uint32_t state, int* dx, int* dy, int* dz) {
    char v[16];
    if (!state_prop_value(state, "facing", v, sizeof(v))) return false;
    *dx = *dy = *dz = 0;
    if (std::strcmp(v, "down") == 0) {
        *dy = -1;
    } else if (std::strcmp(v, "up") == 0) {
        *dy = 1;
    } else if (std::strcmp(v, "north") == 0) {
        *dz = -1;
    } else if (std::strcmp(v, "south") == 0) {
        *dz = 1;
    } else if (std::strcmp(v, "west") == 0) {
        *dx = -1;
    } else if (std::strcmp(v, "east") == 0) {
        *dx = 1;
    } else {
        return false;
    }
    return true;
}

// 单个方块状态是否向相邻容器发出红石信号（近似 Level.hasNeighborSignal 的源侧）：
// 红石块；红石线 power>0；拉杆/按钮/压力板/绊线钩/探测铁轨/避雷针 powered；
// 红石火把 lit；中继器/比较器/观察者 powered；阳光传感器/标靶 power>0。
bool state_emits_signal(uint32_t state) {
    if (state == 0u) return false;
    const uint32_t block = mc_reg_block_of_state(state & 0xFFFFu);
    const char* name = mc_reg_block_name(block);
    if (name == nullptr) return false;
    if (std::strcmp(name, "redstone_block") == 0) return true;
    if (std::strcmp(name, "redstone_wire") == 0) {
        return state_prop_int(state, "power", 0) > 0;
    }
    if (std::strcmp(name, "lever") == 0 || std::strstr(name, "button") != nullptr ||
        std::strcmp(name, "tripwire_hook") == 0 || std::strcmp(name, "detector_rail") == 0 ||
        std::strcmp(name, "lightning_rod") == 0) {
        return state_prop_is(state, "powered", "true");
    }
    if (std::strstr(name, "redstone_torch") != nullptr) {
        return state_prop_is(state, "lit", "true");
    }
    if (std::strcmp(name, "repeater") == 0 || std::strcmp(name, "comparator") == 0 ||
        std::strcmp(name, "observer") == 0) {
        return state_prop_is(state, "powered", "true");
    }
    if (std::strstr(name, "_pressure_plate") != nullptr) {
        return state_prop_is(state, "powered", "true");
    }
    if (std::strcmp(name, "daylight_detector") == 0 || std::strcmp(name, "target") == 0) {
        return state_prop_int(state, "power", 0) > 0;
    }
    return false;
}

bool neighbor_signal(const mc_chunk_store* store, int x, int y, int z) {
    static const int d[6][3] = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
    for (int i = 0; i < 6; ++i) {
        const int ny = y + d[i][1];
        if (ny < -64 || ny > 319) continue;
        const uint32_t ns = mc_store_get(store, x + d[i][0], ny, z + d[i][2]);
        if (state_emits_signal(ns)) return true;
    }
    return false;
}

bool canonical_item_id(const char* in, std::string& out) {
    if (in == nullptr || in[0] == '\0') return false;
    out = std::strchr(in, ':') != nullptr ? std::string(in) : (std::string("minecraft:") + in);
    return valid_id(out);
}

// Enforce at the shared commit boundary as well as during hopper selection.
// A box already in a legacy save can still be removed. A new nested box,
// including a dyed variant or a patched container on another item, cannot enter.
bool accepts_shulker_item(const Stack& item) {
    if (item.count == 0) return true;
    const std::string_view id{item.id};
    if (id == "minecraft:shulker_box" || id == "shulker_box" || id.ends_with("_shulker_box"))
        return false;
    if (!item.payload.empty()) {
        const auto body = parse(item.payload);
        if (!body) return false;
        auto* keys = mc_nbt_find(body.get(), "components");
        if (keys && (mc_nbt_find(keys, "minecraft:container") || mc_nbt_find(keys, "container")))
            return false;
    }
    return true;
}

// Select a single changed slot without copying every unrelated item and its NBT.
// Keep the original image intact until both ends of a transfer have validated.
std::optional<SlotEdit> insert_one(const Snapshot& snap, const int* allowed, int count,
                                   const Stack& item) {
    if (item.count <= 0 || (snap.kind == Kind::shulker_box && !accepts_shulker_item(item)))
        return std::nullopt;
    const int limit = mc::item_limits::by_name(item.id);
    int first_empty = -1;
    for (int i = 0; i < count; ++i) {
        const int slot = allowed[i];
        if (slot < 0 || slot >= snap.slot_count) continue;
        const Stack& old = snap.slots[slot];
        if (brewing_kind(snap.kind) && (!brewing::may_place(slot, item.id.c_str()) ||
                (slot < BREWING_BOTTLES && old.count))) continue;
        if (furnace(snap.kind) && slot != 0) {
            if (slot != 1) continue;
            const bool bucket = item.id == "minecraft:bucket" && !old.count;
            if (!bucket && !furnace_item_is_fuel_id(furnace_item_id_by_name(item.id.c_str()))) continue;
        }
        if (old.count >= limit) continue;
        // Keep filling a compatible stack even when a player moved it past
        // an empty slot. Retain the first eligible empty slot as a fallback.
        if (!old.count) {
            if (first_empty < 0) first_empty = slot;
        } else if (old.id == item.id && old.payload == item.payload) {
            return SlotEdit{slot, {item.id, old.count + 1, item.payload}};
        }
    }
    if (first_empty < 0) return std::nullopt;
    return SlotEdit{first_empty, {item.id, 1, item.payload}};
}

bool snapshot_full(const Snapshot& snap) {
    for (int s = 0; s < snap.slot_count; ++s) {
        const Stack& st = snap.slots[static_cast<std::size_t>(s)];
        if (st.count <= 0) return false;
        if (st.count < mc::item_limits::by_name(st.id)) return false;
    }
    return true;
}

void decrement_slot(Stack& st) {
    if (st.count <= 0) return;
    --st.count;
    if (st.count <= 0) st = Stack{};
}

constexpr std::array kTimers{
    std::pair{"lit_time_remaining", &FurnaceTimers::lit_time_remaining},
    std::pair{"lit_total_time", &FurnaceTimers::lit_total_time},
    std::pair{"cooking_time_spent", &FurnaceTimers::cooking_time_spent},
    std::pair{"cooking_total_time", &FurnaceTimers::cooking_total_time},
};

// Cache only direct, fixed-width integer children of the document that we
// actually serialized. Never search the byte stream for field names: an item
// component or a plugin compound can contain the same key. Offsets belong to
// this exact entity image and are rebuilt after each structural edit.
void index_clock_fields(Entry& entry, mc_nbt_tag* root) {
    entry.clock_offsets = {};
    entry.snapshot.has_recipe_history = furnace(entry.snapshot.kind) &&
        mc_nbt_count(mc_nbt_find(root, "RecipesUsed")) > 0;
    const auto kind = entry.snapshot.kind;
    if (!furnace(kind) && !hopper_kind(kind) && !brewing_kind(kind)) return;
    const auto& bytes = entry.entity;
    if (bytes.size() < 4 || bytes[0] != MC_NBT_COMPOUND || bytes.back() != MC_NBT_END) return;
    std::size_t pos = 3u + (static_cast<unsigned>(bytes[1]) << 8) + bytes[2];
    decltype(entry.clock_offsets) found{};
    for (std::size_t i = 0; i < mc_nbt_count(root); ++i) {
        auto* node = mc_nbt_at(root, i);
        const std::size_t n = mc_nbt_serialized_size(node);
        if (!n || pos >= bytes.size() || n >= bytes.size() - pos) return;
        pos += n;
        const auto type = mc_nbt_type(node);
        if (type != MC_NBT_BYTE && type != MC_NBT_SHORT && type != MC_NBT_INT) continue;
        const std::string_view key(mc_nbt_name(node));
        std::size_t index = found.size(), width = 0;
        if (furnace(kind) && type == MC_NBT_SHORT) {
            for (std::size_t j = 0; j < kTimers.size(); ++j) {
                if (key == kTimers[j].first) { index = j; width = 2; break; }
            }
        } else if (hopper_kind(kind) && key == "TransferCooldown" && type == MC_NBT_INT) {
            index = 0;
            width = 4;
        } else if (brewing_kind(kind) && key == "BrewTime" && type == MC_NBT_SHORT) {
            index = 0;
            width = 2;
        } else if (brewing_kind(kind) && key == "Fuel" && type == MC_NBT_BYTE) {
            index = 1;
            width = 1;
        }
        if (index == found.size()) continue;
        if (found[index] || n != 3u + key.size() + width) return;
        found[index] = pos - width;
    }
    if (pos + 1 == bytes.size()) entry.clock_offsets = found;
}

struct ClockEdit {
    std::size_t offset;
    int* value;
    int after;
    unsigned width;
};

// Caller holds repository_mutex. Validate *all* old bytes before modifying
// anything. Missing fields, unusual legacy types and ambiguous documents use
// the normal parse/edit/serialize path instead.
bool patch_clock(Entry& entry, std::span<const ClockEdit> edits) {
    auto& bytes = entry.entity;
    bool changed = false;
    for (const auto& edit : edits) {
        if (edit.after == *edit.value) continue;
        if (!edit.offset || edit.offset >= bytes.size() || edit.width >= bytes.size() - edit.offset ||
            edit.after < 0 || edit.after > (edit.width == 1 ? INT8_MAX :
                edit.width == 2 ? INT16_MAX : INT32_MAX)) return false;
        std::uint32_t before = 0;
        for (unsigned i = 0; i < edit.width; ++i) before = (before << 8) | bytes[edit.offset + i];
        if (before != static_cast<std::uint32_t>(*edit.value)) return false;
        changed = true;
    }
    if (!changed) return true;
    for (const auto& edit : edits) {
        if (edit.after == *edit.value) continue;
        auto raw = static_cast<std::uint32_t>(edit.after);
        for (unsigned i = edit.width; i != 0; --i) {
            bytes[edit.offset + i - 1] = static_cast<std::uint8_t>(raw);
            raw >>= 8;
        }
        *edit.value = edit.after;
    }
    entry.snapshot.revision = next_revision++;
    entry.changed = true;
    return true;
}

bool patch_furnace(Entry& entry, const FurnaceTimers& after) {
    std::array<ClockEdit, kTimers.size()> edits{};
    for (std::size_t i = 0; i < edits.size(); ++i) {
        const auto key = kTimers[i].second;
        edits[i] = {entry.clock_offsets[i], &(entry.snapshot.timers.*key), after.*key, 2};
    }
    return patch_clock(entry, edits);
}

int furnace_family(Kind kind) {
    if (kind == Kind::furnace) return 0;
    if (kind == Kind::blast_furnace) return 1;
    if (kind == Kind::smoker) return 2;
    return -1;
}

int cook_ticks(const mc::recipes::CookingRecipe* recipe, double speed) {
    if (speed == 0) return INT16_MAX;
    return static_cast<int>(std::clamp(std::ceil((recipe ? recipe->ticks : 200) / speed),
                                       1.0, static_cast<double>(INT16_MAX)));
}

bool valid_id(const std::string& id) {
    const auto separator = id.find(':');
    if (id.empty() || id.size() > 65535 || separator == 0 || separator == id.size() - 1) {
        return false;
    }
    for (std::size_t i = 0; i < id.size(); ++i) {
        const char c = id[i];
        if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' ||
            c == '-' || c == '.' || (c == ':' && i == separator) ||
            (c == '/' && (separator == std::string::npos || i > separator))) {
            continue;
        }
        return false;
    }
    return id != "minecraft:air" && id != "air";
}

Tag encode_stack(const Stack& stack, int slot) {
    if (stack.count <= 0 || !valid_id(stack.id)) return tag();
    Tag item = stack.payload.empty() ? tag(mc_nbt_new_compound(nullptr)) : parse(stack.payload);
    if (!item || mc_nbt_name(item.get())[0] != '\0' ||
        mc_nbt_find(item.get(), "Slot") || mc_nbt_find(item.get(), "id") ||
        mc_nbt_find(item.get(), "count")) {
        return tag();
    }
    if (!stack.payload.empty()) {
        std::vector<std::uint8_t> checked;
        // The shared NBT reader can accept a valid prefix. Reject extra bytes here.
        if (!mc_nbt::serialize_to(item.get(), checked) || checked != stack.payload) return tag();
    }
    if (!append(item.get(), tag(mc_nbt_new_byte("Slot", static_cast<std::int8_t>(slot)))) ||
        !append(item.get(), tag(mc_nbt_new_string("id", stack.id.c_str()))) ||
        !append(item.get(), tag(mc_nbt_new_int("count", stack.count)))) {
        return tag();
    }
    return item;
}

bool decode_stack(mc_nbt_tag* item, Stack& out) {
    const char* id = mc_nbt_get_string(mc_nbt_find(item, "id"));
    const auto* count_tag = mc_nbt_find(item, "count");
    const int count = count_tag == nullptr ? 1 : integer(item, "count", MC_NBT_INT);
    if (id == nullptr || count <= 0 || !valid_id(id)) return false;
    out.id = id;
    out.count = count;
    (void)mc_nbt_remove(item, "Slot");
    (void)mc_nbt_remove(item, "id");
    (void)mc_nbt_remove(item, "count");
    if (mc_nbt_find(item, "Slot") || mc_nbt_find(item, "id") || mc_nbt_find(item, "count")) {
        return false;
    }
    return mc_nbt_count(item) == 0 || mc_nbt::serialize_to(item, out.payload);
}

bool read_presentation(mc_nbt_tag* root, Snapshot& result) {
    result.presentation.reset();
    Tag fields = tag();
    for (const char* key : {"CustomName", "lock", "Lock"}) {
        auto* field = mc_nbt_find(root, key);
        if (!field) continue;
        if (!fields) fields = tag(mc_nbt_new_compound(nullptr));
        if (!fields || !append(fields.get(), tag(mc_nbt::clone(field)))) return false;
    }
    if (!fields) return true;
    auto payload = std::make_shared<std::vector<std::uint8_t>>();
    if (!mc_nbt::serialize_to(fields.get(), *payload)) return false;
    result.presentation = std::move(payload);
    return true;
}

Status decode_entity(mc_nbt_tag* entity, Entry& entry) {
    if (!mc_nbt::serialize_to(entity, entry.entity)) return Status::unreadable;
    if (mc_nbt_find(entity, "LootTable")) return Status::loot_pending;
    index_clock_fields(entry, entity);
    if (!read_presentation(entity, entry.snapshot)) return Status::unreadable;
    const Kind kind = entry.snapshot.kind;
    entry.snapshot.slot_count = container_slots(kind);
    if (furnace(kind)) {
        const double speed = mc_nbt_get_double(mc_nbt_find(entity, "Paper.CookSpeedMultiplier"), 1.0);
        if (speed >= 0 && speed <= 200) entry.snapshot.cook_speed = speed;
        for (const auto& [name, member] : kTimers) {
            const int value = integer(entity, name, MC_NBT_SHORT, 0);
            entry.snapshot.timers.*member = value;
        }
    }
    if (hopper_kind(kind)) {
        // vanilla HopperBlockEntity: TransferCooldown 为 int（兼容旧 short）；默认 0。
        int cooldown = 0;
        if (auto* t = mc_nbt_find(entity, "TransferCooldown");
            mc_nbt_type(t) == MC_NBT_INT || mc_nbt_type(t) == MC_NBT_SHORT) {
            cooldown = static_cast<int>(mc_nbt_get_int(t, 0));
        }
        entry.snapshot.transfer_cooldown = cooldown < 0 ? 0 : cooldown;
    }
    if (dispenser_kind(kind)) {
        // 部分存档/工具会在 BE 里带 Triggered（vanilla 以方块状态为准）；读作兼容镜像。
        if (auto* t = mc_nbt_find(entity, "Triggered"); mc_nbt_type(t) == MC_NBT_BYTE) {
            entry.snapshot.triggered = mc_nbt_get_int(t, 0) != 0;
        }
    }
    if (brewing_kind(kind)) {
        // vanilla BrewingStandBlockEntity: BrewTime (short) / Fuel (byte)。
        int brew_time = 0;
        if (auto* t = mc_nbt_find(entity, "BrewTime");
            mc_nbt_type(t) == MC_NBT_SHORT || mc_nbt_type(t) == MC_NBT_INT) {
            brew_time = static_cast<int>(mc_nbt_get_int(t, 0));
        }
        entry.snapshot.brew_time = brew_time < 0 ? 0 : brew_time;
        const auto length = integer(entity, "Astrium.RecipeBrewTime", MC_NBT_INT, BREWING_TICKS_PER_BREW);
        if (length > 0 && length <= INT16_MAX) entry.snapshot.brew_length = length;
        int fuel = 0;
        if (auto* t = mc_nbt_find(entity, "Fuel");
            mc_nbt_type(t) == MC_NBT_BYTE || mc_nbt_type(t) == MC_NBT_INT) {
            fuel = static_cast<int>(mc_nbt_get_int(t, 0));
        }
        entry.snapshot.brew_fuel = fuel < 0 ? 0 : fuel;
    }
    auto* items = mc_nbt_find(entity, "Items");
    if (items == nullptr) return Status::ok;
    if (mc_nbt_type(items) != MC_NBT_LIST) return Status::unreadable;
    for (std::size_t i = 0; i < mc_nbt_count(items); ++i) {
        auto* item = mc_nbt_at(items, i);
        const int slot = integer(item, "Slot", MC_NBT_BYTE);
        if (slot < 0 || slot >= entry.snapshot.slot_count) return Status::unreadable;
        auto& stack = entry.snapshot.slots[slot];
        if (stack.count != 0 || !decode_stack(item, stack)) return Status::unreadable;
    }
    if (brewing_kind(kind) && entry.snapshot.brew_time > 0) {
        // Vanilla persists no separate recipe. Never infer a legacy layout from slots 1/2:
        // those are real bottle slots, including when slots 3/4 are empty.
        entry.brew_ingredient = entry.snapshot.slots[BREWING_SLOT_INGREDIENT].id;
    }
    return Status::ok;
}

Entry load(const mc_chunk_store* store, Position pos, Kind kind) {
    Entry entry;
    entry.snapshot.kind = kind;
    entry.snapshot.revision = next_revision++;
    entry.snapshot.incarnation = entry.snapshot.revision;
    const auto [cx, cz] = chunk_of(pos);
    std::vector<std::uint8_t> bytes;
    std::string error;
    const int rc = mc::worldsave::read_chunk_nbt(store, cx, cz, bytes, error);
    if (rc == MC_WS_ERR_DATA) return entry;
    Tag root = parse(bytes);
    if (rc != MC_WS_OK || !root) {
        entry.status = Status::unreadable;
        return entry;
    }
    auto* list = mc_nbt_find(root.get(), "block_entities");
    if (list == nullptr) return entry;
    if (mc_nbt_type(list) != MC_NBT_LIST) {
        entry.status = Status::unreadable;
        return entry;
    }
    mc_nbt_tag* found = nullptr;
    for (std::size_t i = 0; i < mc_nbt_count(list); ++i) {
        auto* entity = mc_nbt_at(list, i);
        if (!same_position(entity, pos)) continue;
        const char* id = mc_nbt_get_string(mc_nbt_find(entity, "id"));
        bool id_ok = id != nullptr && std::strcmp(id, entity_id(kind)) == 0;
        if (!id_ok && id != nullptr && kind == Kind::shulker_box) {
            // 存档里潜影盒 BE id 是具体颜色变体（minecraft:red_shulker_box 等）。
            const char* short_id = id;
            if (std::strncmp(short_id, "minecraft:", 10) == 0) short_id += 10;
            const std::size_t n = std::strlen(short_id);
            id_ok = std::strcmp(short_id, "shulker_box") == 0 ||
                    (n > 12 && std::strcmp(short_id + n - 12, "_shulker_box") == 0);
        }
        if (found || !id_ok) {
            entry.status = Status::unreadable;
            return entry;
        }
        found = entity;
    }
    if (found) entry.status = decode_entity(found, entry);
    return entry;
}

Entry* find_entry(const mc_chunk_store* store, Position pos) {
    const auto world = repository.find(store);
    if (world == repository.end()) return nullptr;
    const auto chunk = world->second.find(chunk_of(pos));
    if (chunk == world->second.end()) return nullptr;
    const auto entry = chunk->second.find(pos);
    return entry == chunk->second.end() ? nullptr : &entry->second;
}

Tag new_entity(Position pos, Kind kind) {
    auto entity = tag(mc_nbt_new_compound(nullptr));
    if (!entity || !append(entity.get(), tag(mc_nbt_new_string("id", entity_id(kind)))) ||
        !append(entity.get(), tag(mc_nbt_new_int("x", pos.x))) ||
        !append(entity.get(), tag(mc_nbt_new_int("y", pos.y))) ||
        !append(entity.get(), tag(mc_nbt_new_int("z", pos.z))) ||
        !append(entity.get(), tag(mc_nbt_new_list("Items", MC_NBT_COMPOUND)))) {
        return tag();
    }
    return entity;
}

bool valid_brewing_slot(int slot, const Stack& stack) {
    if (stack.count == 0) return true;
    if (slot == BREWING_SLOT_INGREDIENT && stack.id == "minecraft:glass_bottle" && stack.count == 1) {
        return true;
    }
    return brewing::may_place(slot, stack.id.c_str()) && (slot >= BREWING_BOTTLES || stack.count == 1);
}

// The patch is a named compound, never the replacement for a whole entity.
// A selected, absent key removes only that key. Preserve other owners' data.
bool apply_tile_fields(mc_nbt_tag* entity, const TilePatch& patch, Snapshot& snapshot) {
    Tag values = parse(patch.values);
    std::vector<std::uint8_t> checked;
    if (!values || !mc_nbt::serialize_to(values.get(), checked) || checked != patch.values ||
        *mc_nbt_name(values.get()) != '\0') return false;
    std::size_t supplied = 0;
    for (const auto& [bit, name] : std::array{
            std::pair{TilePatch::persistent_data, "PublicBukkitValues"},
            std::pair{TilePatch::custom_name, "CustomName"},
            std::pair{TilePatch::lock, "lock"}}) {
        if (!(patch.fields & bit)) continue;
        if (auto* next = mc_nbt_find(values.get(), name)) {
            ++supplied;
            const int type = mc_nbt_type(next);
            if (type != MC_NBT_COMPOUND &&
                !(bit == TilePatch::custom_name && (type == MC_NBT_STRING || type == MC_NBT_LIST)))
                return false;
            if (!set(entity, tag(mc_nbt::clone(next)))) return false;
        } else {
            (void)mc_nbt_remove(entity, name);
            if (mc_nbt_find(entity, name)) return false;
        }
        if (bit == TilePatch::lock) (void)mc_nbt_remove(entity, "Lock");
    }
    if (patch.fields & TilePatch::cooking) {
        const auto original = supplied;
        for (const char* field : {"RecipesUsed", "Paper.CookSpeedMultiplier", "Astrium.RecipeBrewTime"}) {
            auto* next = mc_nbt_find(values.get(), field);
            if (!next) continue;
            ++supplied;
            const std::string_view key(field);
            if (key == "Astrium.RecipeBrewTime") {
                if (!brewing_kind(snapshot.kind) || mc_nbt_type(next) != MC_NBT_INT) return false;
                const auto ticks = mc_nbt_get_int(next, 0);
                if (ticks <= 0 || ticks > INT16_MAX) return false;
                snapshot.brew_length = static_cast<int>(ticks);
            } else if (!furnace(snapshot.kind)) {
                return false;
            } else if (key == "Paper.CookSpeedMultiplier") {
                if (mc_nbt_type(next) != MC_NBT_DOUBLE) return false;
                const double speed = mc_nbt_get_double(next, -1);
                if (!(speed >= 0 && speed <= 200)) return false;
                snapshot.cook_speed = speed;
            } else {
                if (mc_nbt_type(next) != MC_NBT_COMPOUND || mc_nbt_count(next) > 65536) return false;
                std::set<std::string_view> keys;
                for (std::size_t i = 0; i < mc_nbt_count(next); ++i) {
                    const auto* row = mc_nbt_at(next, i);
                    if (mc_nbt_type(row) != MC_NBT_INT || mc_nbt_get_int(row, 0) <= 0 ||
                        !valid_id(mc_nbt_name(row)) || !keys.insert(mc_nbt_name(row)).second) return false;
                }
            }
            if (!set(entity, tag(mc_nbt::clone(next)))) return false;
        }
        if (original == supplied) return false;
    }
    return supplied == mc_nbt_count(values.get());
}

// Reads and edits use the same compound as Anvil. Preserve unresolved keys
// so a temporarily absent datapack does not erase its outstanding recipes.
bool record_or_collect(mc_nbt_tag* root, const Edit& edit) {
    auto* history = mc_nbt_find(root, "RecipesUsed");
    if (history && mc_nbt_type(history) != MC_NBT_COMPOUND) return false;
    if (edit.finished_recipe) {
        if (edit.earned_xp) return false;
        if (!history) {
            if (!append(root, tag(mc_nbt_new_compound("RecipesUsed")))) return false;
            history = mc_nbt_find(root, "RecipesUsed");
        }
        const auto* id = edit.finished_recipe;
        auto* previous = mc_nbt_find(history, id);
        if (previous && mc_nbt_type(previous) != MC_NBT_INT) return false;
        const int count = static_cast<int>(mc_nbt_get_int(previous, 0));
        if (count < 0 || count == INT32_MAX) return false;
        if (previous) return mc_nbt_set_int(previous, count + 1) != 0;
        return append(history, tag(mc_nbt_new_int(id, count + 1)));
    }
    if (!edit.earned_xp || !history) return true;
    int total = 0;
    auto kept = tag(mc_nbt_new_compound("RecipesUsed"));
    if (!kept) return false;
    static thread_local std::minstd_rand rng(static_cast<unsigned>(
        std::chrono::steady_clock::now().time_since_epoch().count()));
    for (std::size_t i = 0; i < mc_nbt_count(history); ++i) {
        const auto* child = mc_nbt_at(history, i);
        const auto* recipe = mc::recipes::cooking_index().named(mc_nbt_name(child));
        if (!recipe || mc_nbt_type(child) != MC_NBT_INT) {
            if (!append(kept.get(), tag(mc_nbt::clone(child)))) return false;
            continue;
        }
        const int count = static_cast<int>(mc_nbt_get_int(child, 0));
        if (count <= 0) continue;
        // Vanilla rounds the product once per key, not once per item.
        const float raw = static_cast<float>(count) * recipe->experience;
        if (static_cast<double>(raw) >= static_cast<double>(INT32_MAX - total)) {
            total = INT32_MAX;
            continue;
        }
        int whole = static_cast<int>(raw);
        const float fraction = raw - static_cast<float>(whole);
        if (fraction > 0 && std::generate_canonical<float, 24>(rng) < fraction) ++whole;
        total += whole;
    }
    *edit.earned_xp = total;
    return set(root, std::move(kept));
}

Status update_entity(const Edit& edit, Entry& next) {
    std::array<const Stack*, kMaxSlots> slot_updates{};
    bool changed_slots = false;
    for (const auto& update : edit.slots) {
        if (update.slot < 0 || update.slot >= next.snapshot.slot_count ||
            slot_updates[update.slot] != nullptr ||
            (update.after.count <= 0 && update.after != Stack{})) {
            return Status::invalid;
        }
        if (brewing_kind(next.snapshot.kind) && !valid_brewing_slot(update.slot, update.after)) {
            return Status::invalid;
        }
        if (next.snapshot.kind == Kind::shulker_box &&
            next.snapshot.slots[update.slot] != update.after && !accepts_shulker_item(update.after))
            return Status::invalid;
        slot_updates[update.slot] = &update.after;
        changed_slots |= next.snapshot.slots[update.slot] != update.after;
    }
    if (edit.timers != nullptr && !furnace(next.snapshot.kind)) return Status::invalid;
    if (edit.transfer_cooldown != nullptr && !hopper_kind(next.snapshot.kind)) {
        return Status::invalid;
    }
    if (edit.triggered != nullptr && !dispenser_kind(next.snapshot.kind)) {
        return Status::invalid;
    }
    if ((edit.brew_time != nullptr || edit.brew_fuel != nullptr) &&
        !brewing_kind(next.snapshot.kind)) {
        return Status::invalid;
    }
    const double old_speed = next.snapshot.cook_speed;
    auto entity = tag();
    if (edit.tile) {
        entity = parse(next.entity);
        if (!entity || !apply_tile_fields(entity.get(), *edit.tile, next.snapshot)) return Status::invalid;
    }
    auto automatic = next.snapshot.timers;
    const auto* timers = edit.timers;
    if (!timers && furnace(next.snapshot.kind) && (slot_updates[0] || old_speed != next.snapshot.cook_speed)) {
        const auto& old = next.snapshot.slots[0];
        const auto& input = slot_updates[0] ? *slot_updates[0] : old;
        const bool replaced = input.id != old.id || input.payload != old.payload;
        if (replaced || old_speed != next.snapshot.cook_speed) {
            const auto* recipe = mc::recipes::cooking_index().find(
                furnace_family(next.snapshot.kind), input.id.c_str());
            if (replaced) automatic.cooking_time_spent = 0;
            automatic.cooking_total_time = cook_ticks(recipe, next.snapshot.cook_speed);
            timers = &automatic;
        }
    }
    const bool changed_timers = timers && *timers != next.snapshot.timers;
    const bool changed_cooldown =
        edit.transfer_cooldown && *edit.transfer_cooldown != next.snapshot.transfer_cooldown;
    const bool changed_triggered =
        edit.triggered && *edit.triggered != next.snapshot.triggered;
    const bool changed_brew_time =
        edit.brew_time && *edit.brew_time != next.snapshot.brew_time;
    const bool changed_brew_fuel =
        edit.brew_fuel && *edit.brew_fuel != next.snapshot.brew_fuel;
    if (!changed_slots && !changed_timers && !changed_cooldown && !changed_triggered &&
        !changed_brew_time && !changed_brew_fuel && !edit.tile) {
        return Status::ok;
    }
    if (!entity) entity = parse(next.entity);
    if (!entity) return Status::unreadable;
    if ((edit.finished_recipe || edit.earned_xp) && (!changed_slots || !furnace(next.snapshot.kind) ||
        !record_or_collect(entity.get(), edit))) return Status::invalid;
    if (edit.tile && (edit.tile->fields & (TilePatch::custom_name | TilePatch::lock)) &&
        !read_presentation(entity.get(), next.snapshot)) return Status::invalid;
    if (changed_slots) {
        // This parse tree is already private to the candidate. Update only
        // affected nodes. Iterate backwards so removing an exhausted stack
        // never moves an item we still have to inspect.
        auto* items = mc_nbt_find(entity.get(), "Items");
        if (!items) {
            if (!append(entity.get(), tag(mc_nbt_new_list("Items", MC_NBT_COMPOUND))))
                return Status::unreadable;
            items = mc_nbt_find(entity.get(), "Items");
        }
        if (mc_nbt_type(items) != MC_NBT_LIST) return Status::unreadable;
        for (std::size_t i = mc_nbt_count(items); i > 0; --i) {
            auto* item = mc_nbt_at(items, i - 1);
            const int slot = integer(item, "Slot", MC_NBT_BYTE);
            if (slot < 0 || slot >= next.snapshot.slot_count) return Status::unreadable;
            const Stack* update = std::exchange(slot_updates[slot], nullptr);
            if (!update) continue;
            const auto& old = next.snapshot.slots[slot];
            if (update->count && update->id == old.id && update->payload == old.payload) {
                if (old.count == update->count) continue;
                if (auto* count = mc_nbt_find(item, "count")) {
                    if (!mc_nbt_set_int(count, update->count)) return Status::invalid;
                } else if (!append(item, tag(mc_nbt_new_int("count", update->count)))) {
                    return Status::unreadable;
                }
                continue;
            }
            auto replacement = update->count ? encode_stack(*update, slot) : tag();
            if ((update->count && !replacement) || !mc_nbt::edit_list(items, i - 1, replacement.get()))
                return Status::invalid;
            (void)replacement.release();
        }
        for (int slot = 0; slot < next.snapshot.slot_count; ++slot) {
            const Stack* update = slot_updates[slot];
            if (update && update->count && !append(items, encode_stack(*update, slot)))
                return Status::invalid;
        }
    }
    if (changed_timers) {
        for (const auto& [name, member] : kTimers) {
            const int value = timers->*member;
            auto* existing = mc_nbt_find(entity.get(), name);
            if (value == next.snapshot.timers.*member && existing) continue;
            if (value < 0 || value > INT16_MAX) return Status::invalid;
            if (mc_nbt_type(existing) == MC_NBT_SHORT && mc_nbt_set_int(existing, value)) continue;
            if (!set(entity.get(), tag(mc_nbt_new_short(name, static_cast<std::int16_t>(value))))) {
                return Status::invalid;
            }
        }
        if ((timers->lit_time_remaining > 0) != (next.snapshot.timers.lit_time_remaining > 0))
            next.check_lit = true;
        next.snapshot.timers = *timers;
    }
    if (changed_cooldown) {
        if (!set(entity.get(),
                 tag(mc_nbt_new_int("TransferCooldown", *edit.transfer_cooldown)))) {
            return Status::invalid;
        }
        next.snapshot.transfer_cooldown = *edit.transfer_cooldown;
    }
    if (changed_triggered) {
        if (!set(entity.get(),
                 tag(mc_nbt_new_byte("Triggered", *edit.triggered ? 1 : 0)))) {
            return Status::invalid;
        }
        next.snapshot.triggered = *edit.triggered;
    }
    if (changed_brew_time) {
        if (*edit.brew_time < 0 || *edit.brew_time > INT16_MAX ||
            !set(entity.get(), tag(mc_nbt_new_short("BrewTime",
                                                    static_cast<std::int16_t>(*edit.brew_time))))) {
            return Status::invalid;
        }
        next.snapshot.brew_time = *edit.brew_time;
    }
    if (changed_brew_fuel) {
        if (*edit.brew_fuel < 0 || *edit.brew_fuel > 127 ||
            !set(entity.get(), tag(mc_nbt_new_byte("Fuel",
                                                    static_cast<std::int8_t>(*edit.brew_fuel))))) {
            return Status::invalid;
        }
        next.snapshot.brew_fuel = *edit.brew_fuel;
    }
    for (const auto& update : edit.slots) next.snapshot.slots[update.slot] = update.after;
    if (changed_brew_time) {
        if (!next.snapshot.brew_time) next.brew_ingredient.clear();
        else if (next.brew_ingredient.empty() || (edit.tile && (edit.tile->fields & TilePatch::brewing_time)))
            next.brew_ingredient = next.snapshot.slots[BREWING_SLOT_INGREDIENT].id;
    }
    if (!mc_nbt::serialize_to(entity.get(), next.entity)) return Status::unreadable;
    index_clock_fields(next, entity.get());
    next.snapshot.revision = next_revision++;
    if (changed_slots || (edit.tile && (edit.tile->fields & TilePatch::cooking)))
        next.snapshot.slot_revision = next.snapshot.revision;
    next.changed = true;
    return Status::ok;
}

Position chest_partner(Position pos, int dx, int dz, bool left) {
    return {pos.x + (left ? -dz : dz), pos.y, pos.z + (left ? dx : -dx)};
}

// 仅沿 type 指向的方向查找，不扫描周围的同名方块。left 顺时针找 right；
// right 逆时针找 left。相邻 single、同侧、异向、异类和未加载的邻块都不拼接。
ChestLayout chest_layout_locked(const mc_chunk_store* store, Position pos, Kind kind) {
    if (!loaded(store, pos)) return {};
    if (!chest_kind(kind)) {
        // 第 45 轮：木桶/潜影盒复用箱子单窗口布局（永不拼接双箱）。
        if (!single_chest_window_kind(kind)) return {};
        if (kind_of_state(mc_store_get(store, pos.x, pos.y, pos.z)) != kind) return {};
        return ChestLayout{kind, pos, std::nullopt};
    }
    const auto state = mc_store_get(store, pos.x, pos.y, pos.z);
    if (kind_of_state(state) != kind) return {};
    const ChestLayout single{kind, pos, std::nullopt};
    const bool left = state_prop_is(state, "type", "left");
    if (!left && !state_prop_is(state, "type", "right")) return single;
    int dx, dy, dz;
    if (!facing_delta(state, &dx, &dy, &dz) || dy != 0) return single;
    const Position partner = chest_partner(pos, dx, dz, left);
    if (!loaded(store, partner)) return single;
    const auto other = mc_store_get(store, partner.x, partner.y, partner.z);
    int ox, oy, oz;
    if (kind_of_state(other) != kind || !state_prop_is(other, "type", left ? "right" : "left") ||
        !facing_delta(other, &ox, &oy, &oz) || ox != dx || oy != dy || oz != dz) return single;
    return left ? ChestLayout{kind, partner, pos} : ChestLayout{kind, pos, partner};
}

// ChestBlock.getStateForPlacement：普通放置先顺时针，潜行只看点中的侧面。
// 只保留本次会改写的邻格；对它不作 NBT 反序列化或槽位复制。
bool chest_action_locked(const mc_chunk_store* store, Position pos, std::uint32_t before,
                         std::uint32_t& after, ChestAction& action) {
    action.neighbor.reset();
    const auto change_type = [&](Position other, std::uint32_t old, const char* type) {
        std::uint32_t updated;
        if (!state_with_prop_value(old, "type", type, &updated)) return false;
        const Entry* entry = find_entry(store, other);
        action.neighbor = ChestNeighbor{other, old, updated, entry ? entry->snapshot.revision : 0};
        return true;
    };
    if (after == 0) {
        const auto layout = chest_layout_locked(store, pos, kind_of_state(before));
        if (!layout.second) return layout.kind != Kind::none;
        const auto other = pos == layout.first ? *layout.second : layout.first;
        return change_type(other, mc_store_get(store, other.x, other.y, other.z), "single");
    }

    const Kind kind = kind_of_state(after);
    if (!chest_kind(kind) || !std::isfinite(action.yaw)) return false;
    // Direction.fromYRot 的反向；先取余，避免极大但有限的网络 yaw 转 int 越界。
    constexpr const char* facings[] = {"north", "east", "south", "west"};
    const int bucket = static_cast<int>(std::floor(std::fmod(action.yaw, 360.0) / 90.0 + 0.5)) & 3;
    const auto water = mc_reg_find_block("water");
    const bool wet = (water >= 0 && mc_reg_block_of_state_exact(before) == static_cast<uint32_t>(water) &&
                      state_prop_is(before, "level", "0")) || state_prop_is(before, "waterlogged", "true");
    if (!state_with_prop_value(after, "facing", facings[bucket], &after) ||
        !state_with_prop_value(after, "type", "single", &after) ||
        !state_with_prop_value(after, "waterlogged", wet ? "true" : "false", &after)) return false;
    int dx, dy, dz;
    if (!facing_delta(after, &dx, &dy, &dz) || dy != 0) return false;
    for (bool left : {true, false}) {
        const auto other = action.secondary_hit.value_or(chest_partner(pos, dx, dz, left));
        if (other.y != pos.y || !loaded(store, other)) continue;
        const auto state = mc_store_get(store, other.x, other.y, other.z);
        if (kind_of_state(state) != kind || !state_prop_is(state, "type", "single")) continue;
        char facing[16];
        if (!state_prop_value(state, "facing", facing, sizeof(facing))) return false;
        if (action.secondary_hit) {
            if (!facing_delta(state, &dx, &dy, &dz) || dy != 0) return false;
            if (other != chest_partner(pos, dx, dz, left)) continue;
        } else if (std::strcmp(facing, facings[bucket]) != 0) {
            continue;
        }
        return state_with_prop_value(after, "facing", facing, &after) &&
               state_with_prop_value(after, "type", left ? "left" : "right", &after) &&
               change_type(other, state, left ? "right" : "left");
    }
    return true;
}

Status read_locked(const mc_chunk_store* store, Position pos, Kind kind, Snapshot& out) {
    if (kind_of_state(mc_store_get(store, pos.x, pos.y, pos.z)) != kind) return Status::stale;
    auto& entries = repository[store][chunk_of(pos)];
    auto it = entries.find(pos);
    if (it == entries.end()) it = entries.emplace(pos, load(store, pos, kind)).first;
    if (it->second.status == Status::absent) return Status::absent;
    if (it->second.snapshot.kind != kind) return Status::stale;
    if (it->second.status == Status::ok) out = it->second.snapshot;
    return it->second.status;
}

Status commit_many_locked(const mc_chunk_store* store, std::span<const Edit> edits,
                          Kind create_missing = Kind::none) {
    std::set<Position> seen;
    struct Candidate {
        Position position;
        Entry* current;
        Entry next;
    };
    std::vector<Candidate> candidates;
    candidates.reserve(edits.size());
    for (const auto& edit : edits) {
        if (!loaded(store, edit.position) || !seen.insert(edit.position).second ||
            edit.expected == 0) {
            return Status::invalid;
        }
        Entry* current = find_entry(store, edit.position);
        if (!current || current->snapshot.revision != edit.expected) return Status::stale;
        const bool create = current->status == Status::absent && create_missing != Kind::none;
        if (!create && current->status != Status::ok) return current->status;
        const auto [x, y, z] = edit.position;
        const Kind kind = create ? create_missing : current->snapshot.kind;
        if (kind_of_state(mc_store_get(store, x, y, z)) != kind) return Status::stale;
        if (edit.slots.empty() && !edit.timers && !edit.tile && !edit.transfer_cooldown &&
            !edit.triggered && !edit.brew_time && !edit.brew_fuel) continue;
        Entry next = *current;
        if (create) {
            // 仅命令允许在已有容器方块上补建缺失的 BE。先备好候选，失败绝不发布空实体。
            next = {};
            next.snapshot.kind = kind;
            next.snapshot.slot_count = container_slots(kind);
            next.snapshot.incarnation = next_revision++;
            next.snapshot.revision = edit.expected;
            auto entity = new_entity(edit.position, kind);
            if (!entity || !mc_nbt::serialize_to(entity.get(), next.entity)) {
                return Status::unreadable;
            }
            next.status = Status::ok;
        }
        const Status status = update_entity(edit, next);
        if (status != Status::ok) return status;
        if (next.snapshot.revision != edit.expected) {
            candidates.push_back({edit.position, current, std::move(next)});
        }
    }
    // A saver can take its dirty snapshot now. It waits for this repository lock
    // before assembling the changed NBT, by which time every candidate is published.
    if (candidates.empty()) return Status::ok;
    std::vector<ChunkCoordinate> dirty_chunks;
    dirty_chunks.reserve(candidates.size());
    for (const auto& candidate : candidates) dirty_chunks.push_back(chunk_of(candidate.position));
    const int dimension = mc_store_dimension(store);
    if (dimension < 0) return Status::invalid;
    mc::worldsave::mark_dirty_chunks(dimension, dirty_chunks);
    for (auto& candidate : candidates) *candidate.current = std::move(candidate.next);
    return Status::ok;
}

// An absent record is a virtual empty container. Keep its version as a CAS
// token so replacing the block (even with one of the same type) invalidates reads.
Status command_snapshot(const mc_chunk_store* store, Position pos, Kind kind, Snapshot& out) {
    if (!loaded(store, pos) || kind == Kind::none) return Status::invalid;
    std::lock_guard guard(repository_mutex);
    const Status status = read_locked(store, pos, kind, out);
    if (status == Status::absent) {
        const auto* entry = find_entry(store, pos);
        if (!entry || entry->snapshot.revision == 0) return Status::stale;
        out = {};
        out.kind = kind;
        out.slot_count = container_slots(kind);
        out.revision = entry->snapshot.revision;
    }
    return status;
}

// A snapshot token is usable only while its entry and the underlying block still match.
// All callers hold repository_mutex, including both ends of a block-to-block copy.
Status command_entry_locked(const mc_chunk_store* store, Position pos, Revision revision,
                            const Entry*& entry, Kind& kind) {
    if (revision == 0 || !loaded(store, pos)) return Status::invalid;
    entry = find_entry(store, pos);
    if (!entry || revision != entry->snapshot.revision) return Status::stale;
    kind = kind_of_state(mc_store_get(store, pos.x, pos.y, pos.z));
    if (kind == Kind::none || (entry->status == Status::ok && entry->snapshot.kind != kind)) {
        return Status::stale;
    }
    if (entry->status != Status::ok && entry->status != Status::absent) return entry->status;
    return Status::ok;
}

Status command_read_slot_locked(const mc_chunk_store* store, Position pos, Revision revision,
                                int slot, const Stack*& result) {
    const Entry* entry = nullptr;
    Kind kind{};
    const Status status = command_entry_locked(store, pos, revision, entry, kind);
    if (status != Status::ok) return status;
    if (slot < 0 || slot >= container_slots(kind)) return Status::invalid;
    result = &entry->snapshot.slots[slot];
    return Status::ok;
}

Status command_write_slot_locked(const mc_chunk_store* store, Position pos, Revision revision,
                                 int slot, const Stack& stack) {
    const Entry* entry = nullptr;
    Kind kind{};
    const Status status = command_entry_locked(store, pos, revision, entry, kind);
    if (status != Status::ok) return status;
    if (slot < 0 || slot >= container_slots(kind) || stack.count < 0 || stack.count > 64) {
        return Status::invalid;
    }
    if (stack == entry->snapshot.slots[slot]) return Status::ok;
    const SlotEdit update{slot, stack};
    const Edit edit{pos, revision, std::span(&update, 1)};
    return commit_many_locked(store, std::span(&edit, 1), kind);
}

Status command_commit(const mc_chunk_store* store, Position pos, Revision revision,
                      std::span<const mc_container_command_slot> slots,
                      std::span<const mc_container_component_view> payloads = {}) {
    if (!payloads.empty()) {
        if (payloads.size() != slots.size()) return Status::invalid;
        int budget = MC_CONTAINER_COMMAND_MAX_PAYLOAD;
        for (std::size_t i = 0; i < slots.size(); ++i) {
            const auto& data = payloads[i];
            if (data.length < 0 || data.length > budget || (data.length > 0 &&
                    (!data.bytes || slots[i].count <= 0 || slots[i].source != -1))) return Status::invalid;
            budget -= data.length;
        }
    }
    std::lock_guard guard(repository_mutex);
    const Entry* entry = nullptr;
    Kind kind{};
    const Status status = command_entry_locked(store, pos, revision, entry, kind);
    if (status != Status::ok) return status;
    const int size = container_slots(kind);
    if (size != static_cast<int>(slots.size())) return Status::invalid;

    // All sources refer to the *same* old snapshot. Treating them as unique
    // prevents a move from accidentally cloning an opaque component payload.
    std::array<bool, kMaxSlots> used{};
    std::vector<SlotEdit> edits;
    edits.reserve(slots.size());
    for (int i = 0; i < size; ++i) {
        const auto& in = slots[i];
        Stack stack;
        if (in.count == 0) {
            if (in.source != -1 || (in.item && *in.item)) return Status::invalid;
        } else {
            if (in.count < 1 || in.count > 64 || !canonical_item_id(in.item, stack.id)) {
                return Status::invalid;
            }
            stack.count = in.count;
            if (!payloads.empty() && in.source == -1 && stack.count > mc::item_limits::by_name(stack.id)) {
                return Status::invalid;
            }
            if (in.source != -1) {
                if (in.source < 0 || in.source >= size || used[in.source]) return Status::invalid;
                const auto& source = entry->snapshot.slots[in.source];
                std::string source_id;
                if (source.count <= 0 || !canonical_item_id(source.id.c_str(), source_id)
                        || source_id != stack.id) return Status::invalid;
                used[in.source] = true;
                stack.id = source.id;
                stack.payload = source.payload;
            } else if (!payloads.empty() && payloads[i].length > 0) {
                const auto& data = payloads[i];
                stack.payload.assign(data.bytes, data.bytes + data.length);
            }
        }
        if (stack != entry->snapshot.slots[i]) edits.push_back({i, std::move(stack)});
    }
    const Edit edit{pos, revision, edits};
    return commit_many_locked(store, std::span(&edit, 1), kind);
}

}  // namespace

// No commands, events or mutations while comparing. A cold read may populate the regular
// immutable snapshot cache, but must never generate loot or materialize a missing container.
int compare_command_data(const mc_chunk_store* store, Kind kind, Position a, Position b,
                         CommandCompareBudget& budget) {
    std::lock_guard guard(repository_mutex);
    const auto resolve = [&](Position pos) -> const Entry* {
        auto* entry = find_entry(store, pos);
        if (!entry) {
            if (budget.cold_reads <= 0) return nullptr;
            --budget.cold_reads;
            auto& entries = repository[store][chunk_of(pos)];
            entry = &entries.emplace(pos, load(store, pos, kind)).first->second;
        }
        if (entry->snapshot.kind != kind || entry->status != Status::ok ||
            entry->entity.size() > budget.bytes) return nullptr;
        budget.bytes -= entry->entity.size();
        return entry;
    };
    const auto* left = resolve(a);
    const auto* right = resolve(b);
    if (!left || !right) return -1;
    const auto& x = left->snapshot;
    const auto& y = right->snapshot;
    if (x.slot_count != y.slot_count || x.slots != y.slots || x.timers != y.timers ||
        x.transfer_cooldown != y.transfer_cooldown || x.triggered != y.triggered ||
        x.brew_time != y.brew_time || x.brew_fuel != y.brew_fuel) return 0;
    // Slot order in a disk list is irrelevant. Keep all remaining fields, including custom
    // names, locks and mod-owned metadata. Compare opaque fields conservatively byte-for-byte.
    const auto extras = [](const Entry& entry, std::vector<std::uint8_t>& out) {
        auto data = parse(entry.entity);
        if (!data) return false;
        for (const char* field : {"x", "y", "z", "Items"}) (void)mc_nbt_remove(data.get(), field);
        return mc_nbt::serialize_to(data.get(), out);
    };
    std::vector<std::uint8_t> l, r;
    if (!extras(*left, l) || !extras(*right, r)) return -1;
    return l == r ? 1 : 0;
}

// Keep opaque components and entity-level fields intact. The three coordinates
// always belong to the destination, including when the template has been rotated.
static bool decode_template(const mc::command::Edit& row, Entry& next) {
    const auto bytes = row.template_payload;
    if (bytes.size() < 4) return false;
    Tag entity = tag(mc_nbt_parse(bytes.data(), bytes.size()));
    if (!entity || bytes[1] != 0 || bytes[2] != 0 || mc_nbt_find(entity.get(), "LootTable")) return false;
    const char* id = mc_nbt_get_string(mc_nbt_find(entity.get(), "id"));
    const char* expected = entity_id(row.new_kind);
    if (!id || !expected || std::strcmp(id, expected) != 0) return false;

    // The generic parser accepts trailing bytes for streaming callers. A template
    // sidecar is exactly one compound, with unambiguous keys at each edited level.
    const auto unique_keys = [](mc_nbt_tag* tag) {
        std::set<std::string> keys;
        if (mc_nbt_type(tag) != MC_NBT_COMPOUND || mc_nbt_count(tag) > 512) return false;
        for (std::size_t i = 0; i < mc_nbt_count(tag); ++i) {
            const char* name = mc_nbt_name(mc_nbt_at(tag, i));
            if (!name || !keys.emplace(name).second) return false;
        }
        return true;
    };
    if (!unique_keys(entity.get()) || !mc_nbt::serialize_to(entity.get(), next.entity) ||
        next.entity.size() != bytes.size() ||
        !std::equal(bytes.begin(), bytes.end(), next.entity.begin())) return false;
    if (auto* items = mc_nbt_find(entity.get(), "Items")) {
        if (mc_nbt_type(items) != MC_NBT_LIST ||
            mc_nbt_count(items) > static_cast<std::size_t>(container_slots(row.new_kind))) return false;
        for (std::size_t i = 0; i < mc_nbt_count(items); ++i) {
            auto* item = mc_nbt_at(items, i);
            if (!unique_keys(item) || mc_nbt_find(item, "Count")) return false;
            const auto* components = mc_nbt_find(item, "components");
            if (components && mc_nbt_type(components) != MC_NBT_COMPOUND) return false;
        }
    }
    const auto [x, y, z] = row.position;
    if (!set(entity.get(), tag(mc_nbt_new_int("x", x))) ||
        !set(entity.get(), tag(mc_nbt_new_int("y", y))) ||
        !set(entity.get(), tag(mc_nbt_new_int("z", z))) ||
        decode_entity(entity.get(), next) != Status::ok) return false;
    for (int slot = 0; slot < next.snapshot.slot_count; ++slot) {
        const auto& stack = next.snapshot.slots[slot];
        if (stack.count == 0) continue;
        if (stack.count > 64 || stack.id.size() > 255 || stack.id.find(':') == std::string::npos) return false;
        if (brewing_kind(row.new_kind) && !valid_brewing_slot(slot, stack)) return false;
        if (row.new_kind == Kind::shulker_box && !accepts_shulker_item(stack)) return false;
    }
    next.status = Status::ok;
    return true;
}

int commit_command_blocks(mc_chunk_store* store, std::span<const mc::command::Edit> edits,
                          bool destroy) {
    namespace cmd = mc::command;
    // Keep the same lock order as live block writes and dirty snapshots. Java has
    // already fired all events. The sequence below never calls back into a plugin.
    std::lock_guard guard(repository_mutex);
    const auto generation = [&](Position pos, Kind kind, Revision expected) {
        if (kind == Kind::none) return expected == 0;
        const auto* current = find_entry(store, pos);
        return (current ? current->snapshot.revision : 0) == expected;
    };
    // A lazily loaded clone source can be another row's destination. Check all
    // versions before resolving any cold entity and before taking any copies.
    for (const auto& row : edits) {
        if (!generation(row.position, row.old_kind, row.generation) ||
            (row.copy && !generation(row.source, row.new_kind, row.source_generation))) {
            return cmd::stale;
        }
    }

    int cold = 32;
    std::size_t budget = 32U * 1024U * 1024U;
    const auto resolve = [&](Position pos, Kind kind) -> const Entry* {
        auto* entry = find_entry(store, pos);
        if (!entry) {
            if (cold <= 0) return nullptr;
            --cold;
            auto& entries = repository[store][chunk_of(pos)];
            entry = &entries.emplace(pos, load(store, pos, kind)).first->second;
        }
        if (entry->snapshot.kind != kind ||
            (entry->status != Status::ok && entry->status != Status::absent) ||
            entry->entity.size() > budget) return nullptr;
        budget -= entry->entity.size();
        return entry;
    };

    // Allocate map nodes before the first CAS. On success the prepared nodes
    // are spliced into their final chunks without allocation.
    Chunk staged;
    std::vector<std::pair<int, int>> dirty;
    for (const auto& row : edits) {
        const auto pos = row.position;
        // A state-only edit (e.g. waterlogging a sign) retains its opaque
        // block entity. Clear old data when replacing the underlying block.
        const bool replace = !row.template_payload.empty() || row.old_kind != row.new_kind ||
                // All colors share one shulker storage shape. A material
                // change still creates a fresh block entity and invalidates
                // old inventory handles. Property changes retain the entity.
                ((row.unmanaged_before || row.old_kind != Kind::none) && row.before != row.after &&
                 mc_reg_block_of_state_exact(row.before) != mc_reg_block_of_state_exact(row.after)) ||
                (row.old_kind != Kind::none && (destroy || (row.copy && row.source != pos)));
        if (!replace && row.before == row.after) continue;
        const auto chunk = chunk_of(pos);
        if (dirty.empty() || dirty.back() != chunk) dirty.push_back(chunk);
        if (!replace) continue;

        if (row.old_kind != Kind::none) {
            const auto* old = resolve(pos, row.old_kind);
            if (!old) return cmd::unavailable;
            // /destroy currently spawns the broken block, not its inventory.
            // Never acknowledge a destructive command that would lose items.
            if (destroy && std::any_of(old->snapshot.slots.begin(), old->snapshot.slots.end(),
                    [](const Stack& stack) { return stack.count != 0; })) return cmd::occupied;
        } else if (const auto* previous = find_entry(store, pos); previous &&
                   (previous->changed || previous->status == Status::ok ||
                    previous->status == Status::loot_pending) && previous->snapshot.kind != Kind::none) {
            return cmd::stale;
        }
        auto& next = staged.try_emplace(pos).first->second;
        next.snapshot.kind = row.new_kind;
        if (!row.template_payload.empty()) {
            if (!decode_template(row, next)) return cmd::invalid_entity;
        } else if (row.new_kind != Kind::none) {
            Tag entity = tag();
            const auto* source = row.copy ? resolve(row.source, row.new_kind) : nullptr;
            if (row.copy && !source) return cmd::unavailable;
            if (source && source->status == Status::ok) {
                entity = parse(source->entity);
                if (!entity || !set(entity.get(), tag(mc_nbt_new_int("x", pos.x))) ||
                        !set(entity.get(), tag(mc_nbt_new_int("y", pos.y))) ||
                        !set(entity.get(), tag(mc_nbt_new_int("z", pos.z)))) return cmd::unavailable;
                next.snapshot = source->snapshot;
                next.snapshot.slot_revision = 0;
                next.brew_ingredient = source->brew_ingredient;
            } else {
                entity = new_entity(pos, row.new_kind);
                next.snapshot.slot_count = container_slots(row.new_kind);
            }
            if (!entity || !mc_nbt::serialize_to(entity.get(), next.entity)) return cmd::unavailable;
            next.status = Status::ok;
        }
        next.snapshot.revision = next_revision++;
        next.snapshot.incarnation = next.snapshot.revision;
        next.changed = true;
        (void)repository[store].try_emplace(chunk);
    }
    mc::worldsave::mark_dirty_chunks(mc_store_dimension(store), dirty);
    const auto change = [&](const mc::command::Edit& row, bool undo) {
        const auto [x, y, z] = row.position;
        return row.before == row.after || mc::store_detail::compare_exchange(
                store, x, y, z, undo ? row.after : row.before, undo ? row.before : row.after) != 0;
    };
    for (std::size_t i = 0; i < edits.size(); ++i) {
        if (change(edits[i], false)) continue;
        while (i > 0) (void)change(edits[--i], true);
        return cmd::stale;
    }
    static_assert(std::is_nothrow_move_assignable_v<Entry>);
    while (!staged.empty()) {
        auto node = staged.extract(staged.begin());
        auto& chunk = repository.find(store)->second.find(chunk_of(node.key()))->second;
        auto result = chunk.insert(std::move(node));
        if (!result.inserted) result.position->second = std::move(result.node.mapped());
    }
    return static_cast<int>(edits.size());
}

// The inventory may be read through either half. Recompute the ordering on
// every commit and compare both incarnations before publishing either half.
// No object pointer, directory or JNI reference escapes the repository lock.
Status tile_inventory(const mc_chunk_store* store, Position hit, const TileRequest& request,
                      TileView& result) {
    result = {};
    if (!loaded(store, hit)) return Status::invalid;
    std::lock_guard guard(repository_mutex);
    const Kind kind = kind_of_state(mc_store_get(store, hit.x, hit.y, hit.z));
    if (kind == Kind::none) return Status::absent;
    auto layout = ChestLayout{kind, hit, std::nullopt};
    if (request.joined) {
        if (!chest_kind(kind)) return Status::invalid;
        layout = chest_layout_locked(store, hit, kind);
        if (layout.kind == Kind::none) return Status::stale;
    }
    const int count = layout.second ? 2 : 1;
    const int size = container_slots(kind);
    const auto* change = request.change;
    if (change && ((count == 2) != (request.revisions[1] != 0) ||
        (change->fields && request.joined))) return Status::stale;
    bool unchanged = !change && (count == 2 || !request.revisions[1]);
    std::array<Entry*, 2> entries{};
    for (int i = 0; i < count; ++i) {
        auto& part = result.parts[i];
        part.position = i == 0 ? layout.first : *layout.second;
        const auto [x, y, z] = part.position;
        part.state = mc_store_get(store, x, y, z);
        if (kind_of_state(part.state) != kind) return Status::stale;
        auto& chunk = repository[store][chunk_of(part.position)];
        auto it = chunk.find(part.position);
        if (it == chunk.end()) it = chunk.emplace(part.position, load(store, part.position, kind)).first;
        auto& entry = it->second;
        if (entry.status != Status::ok && entry.status != Status::absent) return entry.status;
        const auto& current = entry.snapshot;
        if (current.kind != kind || !current.revision) return Status::stale;
        entries[i] = &entry;
        unchanged &= current.revision == request.revisions[i];
        if (!change) continue;
        if (current.incarnation != request.incarnations[i] || !request.revisions[i]) return Status::stale;
        // Furnace, brewing and hopper timers tick independently of the slots.
        // Permit a slot-only mutation across those ticks without rewinding them.
        if (current.revision != request.revisions[i] &&
            (change->fields || current.slot_revision != request.slot_revisions[i])) return Status::stale;
    }
    if (unchanged) return Status::ok;
    if (change) {
        auto slots = request.slots;
        for (const auto& slot : slots) if (slot.slot < 0 || slot.slot >= size * count) return Status::invalid;
        const auto split = std::partition(slots.begin(), slots.end(),
            [size](const SlotEdit& slot) { return slot.slot < size; });
        auto n = static_cast<std::size_t>(split - slots.begin());
        for (auto& slot : slots.subspan(n)) slot.slot -= size;
        Edit edits[2]{{layout.first, entries[0]->snapshot.revision, slots.first(n)},
                      {layout.second.value_or(Position{}), count == 2 ? entries[1]->snapshot.revision : 0,
                       slots.subspan(n)}};
        if (change->fields & TilePatch::metadata) edits[0].tile = change;
        if (change->fields & TilePatch::furnace_timers) edits[0].timers = &change->timers;
        if (change->fields & TilePatch::cooldown) edits[0].transfer_cooldown = &change->transfer_cooldown;
        if (change->fields & TilePatch::brewing_time) edits[0].brew_time = &change->brew_time;
        if (change->fields & TilePatch::fuel) edits[0].brew_fuel = &change->brew_fuel;
        const auto status = commit_many_locked(store, std::span(edits).first(count), kind);
        if (status != Status::ok) return status;
    }
    for (int i = 0; i < count; ++i) {
        auto& part = result.parts[i];
        const auto& entry = *entries[i];
        part.size = size;
        part.revision = entry.snapshot.revision;
        part.incarnation = entry.snapshot.incarnation;
        part.slot_revision = entry.snapshot.slot_revision;
        part.entity = entry.entity;
    }
    result.count = count;
    return Status::ok;
}

Status read(const mc_chunk_store* store, Position pos, Kind kind, Snapshot& out) {
    out = {};
    if (!loaded(store, pos) || entity_id(kind) == nullptr) return Status::invalid;
    std::lock_guard guard(repository_mutex);
    return read_locked(store, pos, kind, out);
}

Status commit(const mc_chunk_store* store, Position pos, Revision expected,
              std::span<const SlotEdit> slots, const FurnaceTimers* timers) {
    const Edit edit{pos, expected, slots, timers};
    return commit_many(store, std::span(&edit, 1));
}

Status commit_many(const mc_chunk_store* store, std::span<const Edit> edits) {
    std::lock_guard guard(repository_mutex);
    return commit_many_locked(store, edits);
}

Status read_chest(const mc_chunk_store* store, Position hit, Kind kind, ChestBinding& binding,
                  Snapshot& first, std::optional<Snapshot>& second) {
    binding = {};
    second.reset();
    std::lock_guard guard(repository_mutex);
    const auto layout = chest_layout_locked(store, hit, kind);
    if (layout.kind == Kind::none) return Status::stale;
    auto status = read_locked(store, layout.first, kind, first);
    if (status != Status::ok) return status;
    if (layout.second) {
        status = read_locked(store, *layout.second, kind, second.emplace());
        if (status != Status::ok) return status;
    }
    binding = {layout, {first.incarnation, second ? second->incarnation : 0},
                       {first.revision, second ? second->revision : 0}};
    return Status::ok;
}

bool chest_current(const mc_chunk_store* store, const ChestBinding& binding) {
    std::lock_guard guard(repository_mutex);
    const auto& layout = binding.layout;
    if (layout.kind == Kind::none || chest_layout_locked(store, layout.first, layout.kind) != layout)
        return false;
    const auto matches = [&](Position pos, int i) {
        const Entry* entry = find_entry(store, pos);
        return entry && entry->status == Status::ok &&
               entry->snapshot.incarnation == binding.incarnations[i] &&
               entry->snapshot.revision == binding.revisions[i];
    };
    return matches(layout.first, 0) && (!layout.second || matches(*layout.second, 1));
}

Status commit_chest(const mc_chunk_store* store, const ChestBinding& binding,
                    std::span<SlotEdit> slots) {
    const auto& layout = binding.layout;
    const int count = layout.second ? 2 * kMaxSlots : kMaxSlots;
    for (const auto& edit : slots) {
        if (edit.slot < 0 || edit.slot >= count) return Status::invalid;
    }
    const auto split = std::partition(slots.begin(), slots.end(),
        [](const SlotEdit& edit) { return edit.slot < kMaxSlots; });
    const auto n = static_cast<std::size_t>(split - slots.begin());
    for (auto& edit : slots.subspan(n)) edit.slot -= kMaxSlots;
    const Edit edits[] = {{layout.first, binding.revisions[0], slots.first(n)},
                          {layout.second.value_or(Position{}), binding.revisions[1], slots.subspan(n)}};
    // 属性变更未必使实体换代，必须在发布两半的同一把锁内再检查连接关系。
    // revision 由仓库全局单调分配，替换同类型实体也不能复用旧 revision。
    std::lock_guard guard(repository_mutex);
    if (layout.kind == Kind::none || chest_layout_locked(store, layout.first, layout.kind) != layout)
        return Status::stale;
    return commit_many_locked(store, std::span(edits).first(layout.second ? 2 : 1));
}

Kind kind_of_state(std::uint32_t state) {
    struct BlockKind { std::int32_t index; Kind kind; };
    static const BlockKind kinds[] = {
        {mc_reg_find_block("chest"), Kind::chest},
        {mc_reg_find_block("trapped_chest"), Kind::trapped_chest},
        {mc_reg_find_block("furnace"), Kind::furnace},
        {mc_reg_find_block("blast_furnace"), Kind::blast_furnace},
        {mc_reg_find_block("smoker"), Kind::smoker},
        {mc_reg_find_block("hopper"), Kind::hopper},
        {mc_reg_find_block("dispenser"), Kind::dispenser},
        {mc_reg_find_block("dropper"), Kind::dropper},
        {mc_reg_find_block("brewing_stand"), Kind::brewing_stand},
        {mc_reg_find_block("barrel"), Kind::barrel},
    };
    const auto block = mc_reg_block_of_state_exact(state);
    for (const auto& type : kinds) {
        if (type.index >= 0 && block == static_cast<std::uint32_t>(type.index)) return type.kind;
    }
    // 潜影盒 17 种颜色变体（shulker_box / <color>_shulker_box）共用同一 BE 类型。
    if (block < mc_reg_block_count()) {
        const char* name = mc_reg_block_name(block);
        if (name != nullptr) {
            const std::size_t len = std::strlen(name);
            if (std::strcmp(name, "shulker_box") == 0 ||
                (len > 12 && std::strcmp(name + len - 12, "_shulker_box") == 0)) {
                return Kind::shulker_box;
            }
        }
    }
    return Kind::none;
}

Revision menu_generation(const mc_chunk_store* store, Position pos, MenuProgress* progress) {
    std::lock_guard guard(repository_mutex);
    const Entry* entry = find_entry(store, pos);
    if (progress) *progress = entry ? entry->snapshot.progress() : MenuProgress{};
    return entry ? entry->snapshot.menu_revision() : 0;
}

Status commit_ticking_menu(const mc_chunk_store* store, Position pos, const Snapshot& seen,
                           std::span<const SlotEdit> slots, int* earned_xp) {
    std::lock_guard guard(repository_mutex);
    const Entry* current = find_entry(store, pos);
    if (!current || !seen.incarnation || !seen.ticking_menu() ||
        current->snapshot.kind != seen.kind || current->snapshot.incarnation != seen.incarnation)
        return Status::stale;
    // Returning the cursor to a player slot has no dependency on the fuel
    // being consumed between snapshot and commit. Still verify the lifetime
    // of this block and reject every stale storage edit or reward claim.
    if ((!slots.empty() || earned_xp) && current->snapshot.menu_revision() != seen.menu_revision())
        return Status::stale;
    // Merge slots with current progress, never restore timers seen before JNI validation.
    Edit edit{pos, current->snapshot.revision, slots};
    if (earned_xp) {
        const auto& output = current->snapshot.slots[2];
        if (!furnace(seen.kind) || !current->snapshot.has_recipe_history ||
            std::none_of(slots.begin(), slots.end(), [&](const SlotEdit& row) {
                return row.slot == 2 && row.after.count < output.count;
            })) return Status::stale;
        edit.earned_xp = earned_xp;
    }
    return commit_many_locked(store, std::span(&edit, 1));
}

Revision block_generation(const mc_chunk_store* store, Position pos) {
    std::lock_guard guard(repository_mutex);
    const Entry* entry = find_entry(store, pos);
    return entry ? entry->snapshot.revision : 0;
}

bool preview_chest_action(const mc_chunk_store* store, Position pos, std::uint32_t before,
                          std::uint32_t& after, ChestAction& action) {
    std::lock_guard guard(repository_mutex);
    return loaded(store, pos) && mc_store_get(store, pos.x, pos.y, pos.z) == before &&
           chest_action_locked(store, pos, before, after, action);
}

static Status apply_block_locked(mc_chunk_store* store, Position pos, std::uint32_t expected_state,
                   std::uint32_t new_state, std::optional<Revision> expected_generation,
                   Snapshot* removed, const ChestAction* chest,
                   std::span<const std::uint8_t> shulker = {}) {
    if (removed) *removed = {};
    if (!loaded(store, pos) || expected_state > 0xFFFFU || new_state > 0xFFFFU) {
        return Status::invalid;
    }
    const Kind before = kind_of_state(expected_state);
    const Kind after = kind_of_state(new_state);
    if (!shulker.empty() && (after != Kind::shulker_box || before != Kind::none ||
                            shulker.size() > 2u * 1024u * 1024u)) return Status::invalid;
    Entry* previous = find_entry(store, pos);
    const Revision generation = previous ? previous->snapshot.revision : 0;
    if ((expected_generation && generation != *expected_generation) ||
        mc_store_get(store, pos.x, pos.y, pos.z) != expected_state) {
        return Status::stale;
    }
    // 事件可以改动任一半。即使预览为 single，也要复算，不能提交过期的连接布局。
    if (chest) {
        ChestAction current = *chest;
        auto state = new_state;
        if (!chest_action_locked(store, pos, expected_state, state, current) ||
            state != new_state || current.neighbor != chest->neighbor) return Status::stale;
    }
    if (removed && (before == Kind::none || before == after || !expected_generation ||
                    !previous || previous->snapshot.kind != before || previous->status != Status::ok)) {
        return Status::invalid;
    }
    const auto replace_state = [&] {
        return mc::store_detail::compare_exchange(store, pos.x, pos.y, pos.z,
                                                  expected_state, new_state) != 0;
    };
    if (before == after && (before == Kind::none ||
            mc_reg_block_of_state_exact(expected_state) == mc_reg_block_of_state_exact(new_state))) {
        if (!replace_state()) return Status::stale;
        if (previous && furnace(before)) previous->check_lit = true;
        return Status::ok;
    }
    if (previous && (previous->changed || previous->status == Status::ok ||
                     previous->status == Status::loot_pending) && previous->snapshot.kind != before) {
        return Status::stale;
    }
    Entry next;
    next.snapshot.kind = after;
    next.snapshot.revision = next_revision++;
    next.snapshot.incarnation = next.snapshot.revision;
    next.changed = true;
    if (!shulker.empty()) {
        // The entity, all of its stacks and metadata are prepared before
        // publishing the block. A failed slot or coordinate check is atomic.
        mc::command::Edit data{};
        data.position = pos;
        data.new_kind = after;
        data.template_payload = shulker;
        if (!decode_template(data, next)) return Status::invalid;
    } else if (after != Kind::none) {
        next.snapshot.slot_count = container_slots(after);
        Tag entity = new_entity(pos, after);
        if (!entity || !mc_nbt::serialize_to(entity.get(), next.entity)) return Status::unreadable;
        next.status = Status::ok;
    }
    // Prepare everything that can allocate before writing the block. A save starting
    // from the mark waits for this lock before taking its container snapshot.
    const auto [cx, cz] = chunk_of(pos);
    auto& entries = repository[store][{cx, cz}];
    const auto* neighbor = chest && chest->neighbor ? &*chest->neighbor : nullptr;
    (void)mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), cx, cz);
    if (neighbor && chunk_of(neighbor->position) != chunk_of(pos)) {
        const auto [x, y, z] = neighbor->position;
        (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), x, y, z);
    }
    const auto [entry, inserted] = entries.try_emplace(pos);
    // 先 CAS 邻箱属性，主格失败则只撤销自己的写入；绝不把新 NBT 发布给失败的操作。
    const auto change_neighbor = [&](std::uint32_t from, std::uint32_t to) {
        const auto [x, y, z] = neighbor->position;
        return mc::store_detail::compare_exchange(store, x, y, z, from, to) != 0;
    };
    const bool ready = !neighbor || change_neighbor(neighbor->before, neighbor->after);
    if (!ready || !replace_state()) {
        if (ready && neighbor) (void)change_neighbor(neighbor->after, neighbor->before);
        if (inserted) entries.erase(entry);
        return Status::stale;
    }
    if (removed) *removed = std::move(entry->second.snapshot);
    entry->second = std::move(next);
    return Status::ok;
}

Status apply_block(mc_chunk_store* store, Position pos, std::uint32_t expected_state,
                   std::uint32_t new_state, std::optional<Revision> expected_generation,
                   Snapshot* removed, const ChestAction* chest, std::span<const std::uint8_t> shulker) {
    std::lock_guard guard(repository_mutex);
    return apply_block_locked(store, pos, expected_state, new_state, expected_generation, removed, chest, shulker);
}

Status block_changed(const mc_chunk_store* store, Position pos, Kind before, Kind after,
                     Revision expected, Snapshot* removed) {
    if (removed) *removed = {};
    if (!loaded(store, pos) || (before != Kind::none && entity_id(before) == nullptr) ||
        (after != Kind::none && entity_id(after) == nullptr)) {
        return Status::invalid;
    }
    std::lock_guard guard(repository_mutex);
    Entry* previous = find_entry(store, pos);
    if (expected != 0 && (!previous || previous->snapshot.revision != expected)) return Status::stale;
    if (before == after) {
        if (previous && furnace(before)) previous->check_lit = true;
        return Status::ok;
    }
    if (removed && (expected == 0 || before == Kind::none)) return Status::invalid;
    if (removed && previous->status != Status::ok) return previous->status;
    // Ordered writes normally match the current generation. Ignore duplicate recording
    // of an already applied transition. Cached failed reads do not represent a live entity.
    if (previous && (previous->changed || previous->status == Status::ok ||
                     previous->status == Status::loot_pending) && previous->snapshot.kind != before) {
        return previous->snapshot.kind == after ? Status::ok : Status::stale;
    }
    Entry next;
    next.snapshot.kind = after;
    next.snapshot.revision = next_revision++;
    next.snapshot.incarnation = next.snapshot.revision;
    next.changed = true;
    if (after != Kind::none) {
        next.snapshot.slot_count = container_slots(after);
        Tag entity = new_entity(pos, after);
        if (!entity || !mc_nbt::serialize_to(entity.get(), next.entity)) return Status::unreadable;
        next.status = Status::ok;
    }
    if (removed) *removed = std::move(previous->snapshot);
    repository[store][chunk_of(pos)].insert_or_assign(pos, std::move(next));
    (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), pos.x, pos.y, pos.z);
    return Status::ok;
}

int tick_furnaces(mc_chunk_store* store, std::vector<FurnaceTickChange>& out,
                  const CookingOutputs* components) {
    out.clear();
    if (!store) return 0;
    std::lock_guard guard(repository_mutex);
    auto world = repository.find(store);
    if (world == repository.end()) return 0;
    int changed = 0;
    for (auto& [chunk, entries] : world->second) {
        bool dirty = false;
        for (auto& [pos, entry] : entries) {
            const auto& before = entry.snapshot;
            const int family = furnace_family(before.kind);
            if (family < 0 || entry.status != Status::ok) continue;
            const auto& input = before.slots[0];
            const auto& fuel = before.slots[1];
            const auto& output = before.slots[2];
            auto timers = before.timers;
            if (!timers.lit_time_remaining && !timers.cooking_time_spent &&
                (!input.count || !fuel.count) && !entry.check_lit) continue;
            if (!loaded(store, pos)) continue;
            const auto state = mc_store_get(store, pos.x, pos.y, pos.z);
            if (kind_of_state(state) != before.kind) continue;
            const bool was_lit = entry.check_lit ? state_prop_is(state, "lit", "true")
                                                : timers.lit_time_remaining > 0;
            if (timers.lit_time_remaining > 0) --timers.lit_time_remaining;

            std::vector<SlotEdit> edits;
            const char* completed = nullptr;
            if (before.cook_speed == 0) {
                // Paused by a plugin. Existing fuel still runs down.
            } else if (timers.lit_time_remaining > 0 || (fuel.count > 0 && input.count > 0)) {
                const auto* recipe = input.count == 0 ? nullptr :
                    mc::recipes::cooking_index().find(family, input.id.c_str());
                const std::vector<std::uint8_t>* payload = nullptr;
                if (recipe && recipe->has_components) {
                    // The host resolves recipe JSON via the same item codec as
                    // crafting before taking the repository lock. A failed codec
                    // must never silently smelt a different, component-free item.
                    if (components) {
                        const auto it = components->find(recipe->info->id);
                        if (it != components->end()) payload = &it->second;
                    }
                    if (!payload) recipe = nullptr;
                }
                const bool fits = recipe && recipe->count() <= recipe->stack_limit - output.count &&
                    (output.count == 0 || (output.id == recipe->info->result &&
                        (payload ? output.payload == *payload : output.payload.empty())));
                if (timers.lit_time_remaining <= 0 && fits && fuel.count > 0) {
                    int burn = furnace_item_burn_ticks(furnace_item_id_by_name(fuel.id.c_str()));
                    if (family != 0) burn /= 2;
                    if (burn > 0) {
                        timers.lit_time_remaining = timers.lit_total_time = burn;
                        auto& consumed = edits.emplace_back(SlotEdit{1, fuel}).after;
                        decrement_slot(consumed);
                        if (consumed.count == 0) {
                            if (const auto* remainder = furnace_fuel_remainder(fuel.id.c_str()))
                                consumed = Stack{remainder, 1, {}};
                        }
                    }
                }
                if (timers.lit_time_remaining > 0 && fits) {
                    if (timers.cooking_total_time <= 0)
                        timers.cooking_total_time = cook_ticks(recipe, before.cook_speed);
                    if (++timers.cooking_time_spent >= timers.cooking_total_time) {
                        timers.cooking_time_spent = 0;
                        timers.cooking_total_time = cook_ticks(recipe, before.cook_speed);
                        edits.reserve(3);
                        if (input.id == "minecraft:wet_sponge") {
                            const auto& current = edits.empty() ? fuel : edits.front().after;
                            if (current.id == "minecraft:bucket" && current.count == 1) {
                                if (edits.empty()) edits.emplace_back(SlotEdit{1, {}});
                                edits.front().after = Stack{"minecraft:water_bucket", 1, {}};
                            }
                        }
                        decrement_slot(edits.emplace_back(SlotEdit{0, input}).after);
                        auto& result = edits.emplace_back(SlotEdit{2, output}).after;
                        if (result.count == 0) {
                            result.id = recipe->info->result;
                            if (payload) result.payload = *payload;
                        }
                        result.count += recipe->count();
                        completed = recipe->info->id;
                    }
                } else {
                    timers.cooking_time_spent = 0;
                }
            } else if (timers.cooking_time_spent > 0) {
                timers.cooking_time_spent = std::max(0, timers.cooking_time_spent - 2);
            }

            const bool lit = timers.lit_time_remaining > 0;
            const bool modified = !edits.empty() || timers != before.timers;
            if (modified) {
                if (!edits.empty() || !patch_furnace(entry, timers)) {
                    Entry next = entry;
                    Edit edit{pos, before.revision, edits, &timers};
                    edit.finished_recipe = completed;
                    if (update_entity(edit, next) != Status::ok) continue;
                    entry = std::move(next);
                }
                dirty = true;
            }
            entry.check_lit = false;
            bool toggled = false;
            auto final_state = state;
            if (lit != was_lit) {
                const auto after = furnace_lit_state(state, lit ? 1 : 0);
                if (after != 0 && mc::store_detail::compare_exchange(
                        store, pos.x, pos.y, pos.z, state, after) != 0) {
                    (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), pos.x, pos.y, pos.z);
                    final_state = after;
                    toggled = true;
                } else {
                    entry.check_lit = true;
                }
            }
            if (modified || toggled) ++changed;
            if (!edits.empty() || toggled) out.push_back({pos, !edits.empty(), toggled, final_state});
        }
        if (dirty) (void)mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), chunk.first, chunk.second);
    }
    return changed;
}

// ===========================================================================
//  task-190：hopper / dispenser / dropper tick
// ===========================================================================
namespace {

// 在 repository_mutex 持有期间取得（不存在则按需加载/创建）指定坐标容器 BE。
Entry* ensure_entry_locked(const mc_chunk_store* store, Position pos) {
    if (!loaded(store, pos)) return nullptr;
    const Kind kind = kind_of_state(mc_store_get(store, pos.x, pos.y, pos.z));
    if (kind == Kind::none) return nullptr;
    auto& entries = repository[store][chunk_of(pos)];
    auto it = entries.find(pos);
    if (it != entries.end()) {
        if (it->second.snapshot.kind != kind) return nullptr;
        if (it->second.status == Status::ok) return &it->second;
        if (it->second.status != Status::absent) return nullptr;
    }
    Entry entry = (it != entries.end()) ? it->second : load(store, pos, kind);
    if (entry.status == Status::absent) {
        // 测试/程序化写入（如 apply_silent）未走 apply_block 时，按"放置即新建空 BE"补齐。
        Entry fresh;
        fresh.snapshot.kind = kind;
        fresh.snapshot.revision = next_revision++;
        fresh.snapshot.incarnation = fresh.snapshot.revision;
        fresh.snapshot.slot_count = container_slots(kind);
        Tag entity = new_entity(pos, kind);
        if (!entity || !mc_nbt::serialize_to(entity.get(), fresh.entity)) return nullptr;
        fresh.status = Status::ok;
        fresh.changed = true;
        entry = std::move(fresh);
    }
    if (entry.status != Status::ok) return nullptr;
    auto [ins, inserted] = entries.insert_or_assign(pos, std::move(entry));
    (void)inserted;
    return &ins->second;
}

// Pull through the bottom face. Furnace outputs have priority over empty
// buckets and the water bucket produced by drying a wet sponge.
int source_slots_for(const Snapshot& source, int* out) {
    const Kind kind = source.kind;
    if (brewing_kind(kind)) {
        for (int i = 0; i < BREWING_BOTTLES; ++i) out[i] = i;
        const auto& remainder = source.slots[BREWING_SLOT_INGREDIENT].id;
        if (remainder != "minecraft:glass_bottle" && remainder != "glass_bottle") return BREWING_BOTTLES;
        out[3] = BREWING_SLOT_INGREDIENT;
        return 4;
    }
    if (furnace(kind)) {
        out[0] = 2;
        const auto& id = source.slots[1].id;
        if (id != "minecraft:bucket" && id != "minecraft:water_bucket") return 1;
        out[1] = 1;
        return 2;
    }
    const int n = std::min(container_slots(kind), kMaxSlots);
    for (int i = 0; i < n; ++i) out[i] = i;
    return n;
}

int dest_slots_for(Kind kind, int dy, int* out) {
    if (brewing_kind(kind)) {
        if (dy < 0) {
            out[0] = BREWING_SLOT_INGREDIENT;
            return 1;
        }
        for (int i = 0; i < BREWING_BOTTLES; ++i) out[i] = i;
        out[3] = dy == 0 ? BREWING_SLOT_FUEL : BREWING_SLOT_INGREDIENT;
        return 4;
    }
    if (furnace(kind)) {
        if (dy > 0) return 0;
        out[0] = dy < 0 ? 0 : 1;
        return 1;
    }
    const int n = std::min(container_slots(kind), kMaxSlots);
    for (int i = 0; i < n; ++i) out[i] = i;
    return n;
}

std::vector<SlotEdit> diff_slot_edits(const Snapshot& before, const Snapshot& after) {
    std::vector<SlotEdit> edits;
    for (int s = 0; s < after.slot_count && s < kMaxSlots; ++s) {
        if (!(before.slots[static_cast<std::size_t>(s)] ==
              after.slots[static_cast<std::size_t>(s)])) {
            edits.push_back(SlotEdit{s, after.slots[static_cast<std::size_t>(s)]});
        }
    }
    return edits;
}

// 在锁内把 edit 应用到 entry（直接 update_entity，不重复加锁）；返回是否产生变更。
bool apply_edits_locked(mc_chunk_store* store, Entry& entry, Position pos, const Snapshot& before,
                        const Snapshot& after, const int* cooldown, const bool* triggered,
                        const int* brew_time = nullptr, const int* brew_fuel = nullptr) {
    const std::vector<SlotEdit> edits = diff_slot_edits(before, after);
    const bool same_slots = edits.empty();
    const bool same_cd = cooldown == nullptr || *cooldown == before.transfer_cooldown;
    const bool same_trig = triggered == nullptr || *triggered == before.triggered;
    const bool same_brew_time = brew_time == nullptr || *brew_time == before.brew_time;
    const bool same_brew_fuel = brew_fuel == nullptr || *brew_fuel == before.brew_fuel;
    if (same_slots && same_cd && same_trig && same_brew_time && same_brew_fuel) return false;
    Entry next = entry;
    const Edit edit{pos, entry.snapshot.revision, edits, nullptr, cooldown, triggered,
                    brew_time, brew_fuel};
    if (update_entity(edit, next) != Status::ok) return false;
    if (next.snapshot.revision == entry.snapshot.revision) return false;
    entry = std::move(next);
    (void)mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), pos.x >> 4, pos.z >> 4);
    return true;
}

void emit_entry_change(std::vector<ContainerTickChange>& out, const Entry& entry, Position pos,
                       bool slots_changed, bool state_changed, std::uint32_t block_state) {
    ContainerTickChange change;
    change.position = pos;
    change.kind = entry.snapshot.kind;
    change.revision = entry.snapshot.revision;
    change.slots_changed = slots_changed;
    change.state_changed = state_changed;
    change.block_state = block_state;
    out.push_back(std::move(change));
}

constexpr int kHopperCooldown = 8;

// 一刻可先推再拉（例如箱子→漏斗→堆肥桶）。每一程都提交两端，后一次失败不能
// 撤销已提交的投料，也不能把已推入箱子的物品留在漏斗内。
bool transfer_container_locked(mc_chunk_store* store, Position hopper_pos, Entry& hopper,
                               Position other_pos, Entry& other, bool push, int dy) {
    auto& source = push ? hopper : other;
    auto& dest = push ? other : hopper;
    int from[kMaxSlots], to[kMaxSlots];
    const int n = source_slots_for(source.snapshot, from);
    const int m = dest_slots_for(dest.snapshot.kind, dy, to);
    for (int i = 0; i < n; ++i) {
        const int s = from[i];
        if (s < 0 || s >= source.snapshot.slot_count) continue;
        const auto& stack = source.snapshot.slots[s];
        if (stack.count <= 0) continue;
        const auto added = insert_one(dest.snapshot, to, m, stack);
        if (!added) continue;
        SlotEdit remove{s, stack};
        decrement_slot(remove.after);
        const auto& add = *added;
        const Edit edits[]{
            {hopper_pos, hopper.snapshot.revision, {push ? &remove : &add, 1}, nullptr, &kHopperCooldown},
            {other_pos, other.snapshot.revision, {push ? &add : &remove, 1}}};
        return commit_many_locked(store, edits) == Status::ok;
    }
    return false;
}

// 堆肥桶是按面提供槽位的方块，不是持久 BE。先编码漏斗（含冷却）并预留定时和
// 通知记录；只有桶状态 CAS 成功才无抛出地发布漏斗。存档在同一把仓库锁下拍快照。
bool transfer_compost_locked(mc_chunk_store* store, Position hopper_pos, Entry& hopper,
                             Position bin, std::uint32_t before, bool push,
                             compost::HopperFills& fills, std::vector<ContainerTickChange>& out) {
    const int current = compost::level(before);
    if (push ? (current < 0 || current >= 7) : current != 8) return false;
    SlotEdit slot{-1, {}};
    auto after = before;
    if (push) {
        for (int i = 0; i < hopper.snapshot.slot_count; ++i) {
            const auto& stack = hopper.snapshot.slots[i];
            if (stack.count <= 0) continue;
            const auto probability = compost::chance(furnace_item_id_by_name(stack.id.c_str()));
            if (probability <= 0.0F) continue;
            slot = {i, stack};
            decrement_slot(slot.after);
            if (compost::raises(current, probability)) ++after;
            break;
        }
        if (slot.slot < 0) return false;
    } else {
        int allowed[kMaxSlots];
        const int n = dest_slots_for(hopper.snapshot.kind, -1, allowed);
        auto added = insert_one(hopper.snapshot, allowed, n, {"minecraft:bone_meal", 1, {}});
        if (!added) return false;
        slot = std::move(*added);
        after -= 8;
    }
    Entry next = hopper;
    const Edit edit{hopper_pos, hopper.snapshot.revision, {&slot, 1}, nullptr, &kHopperCooldown};
    if (update_entity(edit, next) != Status::ok) return false;
    // 上下方向的两个坐标必在同一区块；即便概率未中，扣料与冷却也要保存。
    if (mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), bin.x >> 4, bin.z >> 4) != MC_WS_OK) return false;
    auto& change = out.emplace_back();
    change.block_changed = true;
    change.block_position = bin;
    change.block_old_state = before;
    change.block_new_state = after;
    const bool filled = compost::level(after) == 7;
    if (filled) fills.try_emplace(bin, 0);
    if (!mc::store_detail::compare_exchange(store, bin.x, bin.y, bin.z, before, after)) {
        if (filled) fills.erase(bin);
        out.pop_back();
        return false;
    }
    static_assert(std::is_nothrow_move_assignable_v<Entry>);
    hopper = std::move(next);
    return true;
}

// BrewingStandBlockEntity.serverTick. Hold the repository lock from recipe selection
// through publication: either all matching bottles, the reagent and the timers change,
// or none do. A failed remainder reservation leaves the last tick retryable.
void tick_brewing_stand(mc_chunk_store* store, Position pos, std::uint32_t state, Entry& entry,
                        std::vector<ContainerTickChange>& out) {
    // Only a successful recipe check on this exact image permits skipping it.
    // Any menu, plugin or hopper edit allocates a new revision. BrewTime == 1
    // always goes through the full mix and item/remainder transaction.
    if (entry.brew_checked_revision == entry.snapshot.revision && entry.brew_checked_state == state) {
        auto& time = entry.snapshot.brew_time;
        if (time == 0) return;
        const ClockEdit step{entry.clock_offsets[0], &time, time - 1, 2};
        if (time > 1 && patch_clock(entry, std::span(&step, 1))) {
            entry.brew_checked_revision = entry.snapshot.revision;
            (void)mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), pos.x >> 4, pos.z >> 4);
            return;
        }
    }
    const Snapshot before = entry.snapshot;
    Snapshot next = before;
    auto& fuel = next.slots[BREWING_SLOT_FUEL];
    auto& ingredient = next.slots[BREWING_SLOT_INGREDIENT];
    if (next.brew_fuel <= 0 && fuel.count > 0 && brewing_is_fuel(fuel.id.c_str())) {
        decrement_slot(fuel);
        next.brew_fuel = BREWING_FUEL_USES;
    }
    bool brewable = false;
    const bool same = !before.brew_time || ingredient.id == entry.brew_ingredient;
    for (int slot = 0; same && slot < BREWING_BOTTLES && ingredient.count > 0; ++slot) {
        auto& bottle = next.slots[slot];
        char potion[96], item[64], result[96];
        if (bottle.count != 1 || !brewing_potion_from_payload(bottle.id.c_str(),
                bottle.payload.data(), bottle.payload.size(), potion, sizeof(potion)) ||
            !brewing_find_recipe(bottle.id.c_str(), potion, ingredient.id.c_str(), item,
                                 sizeof(item), result, sizeof(result))) continue;
        brewable = true;
        if (before.brew_time != 1) break;
        // Vanilla mix creates a new potion; non-matching slots retain their exact NBT.
        std::array<unsigned char, 512> bytes{};
        const auto n = brewing_build_payload(item, result, bytes.data(), bytes.size());
        if (!n) return;
        bottle.id = item;
        bottle.payload.assign(bytes.data(), bytes.data() + n);
    }
    std::optional<mc_itemdrop_batch> remainder;
    if (next.brew_time > 0) {
        --next.brew_time;
        if (!next.brew_time && brewable) {
            const bool returns_glass = ingredient.id == "minecraft:dragon_breath" ||
                                       ingredient.id == "dragon_breath";
            decrement_slot(ingredient);
            if (returns_glass) {
                if (ingredient.count == 0) {
                    ingredient = Stack{"minecraft:glass_bottle", 1, {}};
                } else {
                    const mc_itemdrop_batch_entry glass{
                        furnace_item_id_by_name("minecraft:glass_bottle"), 1, nullptr, 0};
                    if (remainder.emplace().reserve(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5,
                                                    &glass, 1) != MC_ITEMDROP_OK) return;
                }
            }
        } else if (!brewable) {
            next.brew_time = 0;
        }
    } else if (brewable && next.brew_fuel > 0) {
        --next.brew_fuel;
        next.brew_time = before.brew_length;
    }
    const bool slots_changed = before.slots != next.slots;
    const bool changed = slots_changed || before.brew_time != next.brew_time ||
                         before.brew_fuel != next.brew_fuel;
    if (changed) {
        if (!apply_edits_locked(store, entry, pos, before, next, nullptr, nullptr,
                                &next.brew_time, &next.brew_fuel)) return;
        if (remainder) remainder->publish(mc_store_dimension(store));
    }
    constexpr const char* names[] = {"has_bottle_0", "has_bottle_1", "has_bottle_2"};
    auto updated = state;
    for (int i = 0; i < BREWING_BOTTLES; ++i) {
        (void)state_with_prop_value(updated, names[i], next.slots[i].count ? "true" : "false", &updated);
    }
    const bool toggled = updated != state && mc::store_detail::compare_exchange(
        store, pos.x, pos.y, pos.z, state, updated) != 0;
    if (toggled) (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), pos.x, pos.y, pos.z);
    // A completion or interruption can expose another valid recipe immediately.
    // Spending the last charge must also allow a refill on the following tick.
    if ((toggled || updated == state) && (next.brew_time || !before.brew_time) &&
        (next.brew_fuel || !fuel.count || !brewing_is_fuel(fuel.id.c_str()))) {
        entry.brew_checked_revision = entry.snapshot.revision;
        entry.brew_checked_state = updated;
    }
    if (slots_changed || toggled) emit_entry_change(out, entry, pos, slots_changed, toggled, updated);
}

// 物品名 -> 可放置方块（dispenser 的"可放置方块"行为）：先同名方块，再少量特殊映射。
const char* dispenser_special_block(const char* short_name) {
    if (std::strcmp(short_name, "redstone") == 0) return "redstone_wire";
    if (std::strcmp(short_name, "wheat_seeds") == 0) return "wheat";
    if (std::strcmp(short_name, "carrot") == 0) return "carrots";
    if (std::strcmp(short_name, "potato") == 0) return "potatoes";
    if (std::strcmp(short_name, "beetroot_seeds") == 0) return "beetroots";
    if (std::strcmp(short_name, "string") == 0) return "tripwire";
    return nullptr;
}

std::int32_t dispenser_block_for_item(const std::string& item_id) {
    const char* short_name = item_id.c_str();
    if (std::strncmp(short_name, "minecraft:", 10) == 0) short_name += 10;
    std::int32_t block = mc_reg_find_block(short_name);
    if (block >= 0) return block;
    const char* special = dispenser_special_block(short_name);
    return special != nullptr ? mc_reg_find_block(special) : -1;
}

void discover_visitor(void* ctx, int cx, int cz) {
    mc_chunk_store* store = static_cast<mc_chunk_store*>(ctx);
    const std::pair<int, int> key{cx, cz};
    auto& seen = discovered_chunks[store];
    if (seen.find(key) != seen.end()) return;
    seen.insert(key);
    const std::uint32_t mask = mc_store_chunk_section_mask(store, cx, cz);
    if (mask == 0u) return;
    for (int sy = 0; sy < 24; ++sy) {
        if ((mask & (1u << static_cast<unsigned>(sy))) == 0u) continue;
        const std::uint16_t* section = mc_store_section_ptr(store, cx, cz, sy);
        if (section == nullptr) continue;
        for (int i = 0; i < 4096; ++i) {
            const std::uint32_t state = section[i];
            if (state == 0u) continue;
            const Kind kind = kind_of_state(state);
            if (!hopper_kind(kind) && !dispenser_kind(kind) && !brewing_kind(kind) &&
                !furnace(kind)) continue;
            // local = (ly*16 + lz)*16 + lx
            const int lx = i & 15;
            const int lz = (i >> 4) & 15;
            const int ly = (i >> 8) & 15;
            const Position pos{cx * 16 + lx, sy * 16 - 64 + ly, cz * 16 + lz};
            Snapshot probe_snapshot;
            if (read(store, pos, kind, probe_snapshot) == Status::absent) {
                (void)block_changed(store, pos, Kind::none, kind);
            }
        }
    }
}

// Prepare the source image before touching the destination. A blocked container
// is still a container, so a rejected insertion never falls through to ejection.
bool dispense_locked(mc_chunk_store* store, Position pos, Entry& source, int dx, int dy, int dz,
                     std::vector<ContainerTickChange>& out) {
    const Position dest{pos.x + dx, pos.y + dy, pos.z + dz};
    if (!loaded(store, dest) || pos == dest) return false;
    int slot = 0;
    const auto& snap = source.snapshot;
    while (slot < snap.slot_count && !snap.slots[slot].count) ++slot;
    if (slot == snap.slot_count) return false;
    const auto& item = snap.slots[slot];
    const auto state = mc_store_get(store, dest.x, dest.y, dest.z);
    const auto kind = kind_of_state(state);
    SlotEdit remove{slot, item};
    decrement_slot(remove.after);
    const Edit consume{pos, snap.revision, {&remove, 1}};
    if (snap.kind == Kind::dropper && kind != Kind::none) {
        Entry* target = ensure_entry_locked(store, dest);
        if (!target || target->snapshot.kind != kind) return false;
        int allowed[kMaxSlots];
        const int count = dest_slots_for(kind, dy, allowed);
        const auto add = insert_one(target->snapshot, allowed, count, item);
        if (!add) return false;
        const Edit edits[]{consume, {dest, target->snapshot.revision, {&*add, 1}}};
        if (commit_many_locked(store, edits) != Status::ok) return false;
        emit_entry_change(out, *target, dest, true, false, 0);
        return true;
    }
    // Disk stack NBT is not a network component patch. Keep unsupported items
    // intact rather than spawning a stripped entity or placing a bare block.
    if (!item.payload.empty()) return false;
    Entry next = source;
    if (update_entity(consume, next) != Status::ok) return false;
    const auto block = snap.kind == Kind::dispenser && kind == Kind::none &&
            (state == 0 || mc_reg_gen_state_replaceable(state))
        ? dispenser_block_for_item(item.id) : -1;
    const auto placed = block < 0 ? 0u : mc_reg_block_default_state(static_cast<std::uint32_t>(block));
    const ChunkCoordinate chunks[]{chunk_of(pos), chunk_of(dest)};
    mc::worldsave::mark_dirty_chunks(mc_store_dimension(store), chunks);
    if (placed) {
        auto& change = out.emplace_back();
        change.block_changed = true;
        change.position = pos;
        change.kind = Kind::dispenser;
        change.block_position = dest;
        change.block_old_state = state;
        change.block_new_state = placed;
        if (apply_block_locked(store, dest, state, placed, std::nullopt, nullptr, nullptr) != Status::ok) {
            out.pop_back();
            return false;
        }
    } else {
        const int id = furnace_item_id_by_name(item.id.c_str());
        if (id <= 0) return false;
        const int spawned = mc_itemdrop_spawn(store, dest.x + 0.5, dest.y + 0.5, dest.z + 0.5, id, 1);
        if (spawned < 0) return false;
        (void)mc_itemdrop_set_velocity(spawned, dx * 0.25, dy * 0.25 + 0.05, dz * 0.25);
    }
    static_assert(std::is_nothrow_move_assignable_v<Entry>);
    source = std::move(next);
    return true;
}

}  // namespace

int tick_containers(mc_chunk_store* store, std::vector<ContainerTickChange>& out) {
    out.clear();
    if (store == nullptr) return 0;
    // 1) 已装载区块懒发现：每个 (store, chunk) 首次 tick 扫一次段内 hopper/dispenser/dropper。
    mc_store_visit_chunks(store, &discover_visitor, store);

    compost::HopperFills fills;
    // Lazily snapshot candidate indices once per tick. Each transfer still validates
    // the live entity. New drops outside this snapshot are eligible next tick.
    std::vector<std::int32_t> drops;
    bool scanned_drops = false;
    {
        std::lock_guard guard(repository_mutex);
        auto world = repository.find(store);
        if (world == repository.end()) return 0;
        std::vector<Position> todo;
        for (auto& [chunk, entries] : world->second) {
            (void)chunk;
            for (auto& [pos, entry] : entries) {
                if (entry.status != Status::ok) continue;
                if (!hopper_kind(entry.snapshot.kind) && !dispenser_kind(entry.snapshot.kind) &&
                    !brewing_kind(entry.snapshot.kind)) {
                    continue;
                }
                if (loaded(store, pos)) todo.push_back(pos);
            }
        }
        for (const Position pos : todo) {
            Entry* ep = find_entry(store, pos);
            if (ep == nullptr || ep->status != Status::ok) continue;
            const Kind kind = ep->snapshot.kind;
            std::uint32_t state = mc_store_get(store, pos.x, pos.y, pos.z);
            if (kind_of_state(state) != kind) continue;

            if (brewing_kind(kind)) {
                tick_brewing_stand(store, pos, state, *ep, out);
                continue;
            }

            // ============================ hopper ============================
            if (hopper_kind(kind)) {
                int dx = 0, dy = 0, dz = 0;
                const bool facing_ok = facing_delta(state, &dx, &dy, &dz);
                const bool powered = neighbor_signal(store, pos.x, pos.y, pos.z);

                // 方块状态 enabled 镜像（充能 -> enabled=false 停止传输）。
                bool state_changed = false;
                {
                    const char* want = powered ? "false" : "true";
                    std::uint32_t toggled = state;
                    if (state_with_prop_value(state, "enabled", want, &toggled) &&
                        toggled != state &&
                        mc::store_detail::compare_exchange(store, pos.x, pos.y, pos.z, state,
                                                           toggled) != 0) {
                        state = toggled;
                        state_changed = true;
                        (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), pos.x, pos.y, pos.z);
                    }
                }

                int cooldown = ep->snapshot.transfer_cooldown;
                if (cooldown > 0) --cooldown;
                bool moved = false;
                if (!powered && cooldown <= 0 && facing_ok) {
                    cooldown = 0;
                    const Position dest_pos{pos.x + dx, pos.y + dy, pos.z + dz};
                    // Push through the destination face selected by the hopper.
                    if (dest_pos != pos) {
                        const auto dest = mc_store_get(store, dest_pos.x, dest_pos.y, dest_pos.z);
                        if (dy == -1 && compost::level(dest) >= 0) {
                            moved = transfer_compost_locked(store, pos, *ep, dest_pos, dest, true,
                                                            fills, out);
                        } else if (hopper_container(kind_of_state(dest))) {
                            Entry* dep = ensure_entry_locked(store, dest_pos);
                            if (dep && transfer_container_locked(store, pos, *ep, dest_pos, *dep,
                                                                true, dy)) {
                                emit_entry_change(out, *dep, dest_pos, true, false, 0);
                                moved = true;
                            }
                        }
                    }
                    // ---- pull（每一级堆肥桶都是容器，即使没有输出槽也不能穿透吸物）----
                    if (!snapshot_full(ep->snapshot)) {
                        const Position src_pos{pos.x, pos.y + 1, pos.z};
                        const auto src = mc_store_get(store, src_pos.x, src_pos.y, src_pos.z);
                        if (compost::level(src) >= 0) {
                            if (transfer_compost_locked(store, pos, *ep, src_pos, src, false,
                                                        fills, out)) moved = true;
                        } else if (hopper_container(kind_of_state(src))) {
                            Entry* sep = ensure_entry_locked(store, src_pos);
                            if (sep && transfer_container_locked(store, pos, *ep, src_pos, *sep,
                                                                false, -1)) {
                                emit_entry_change(out, *sep, src_pos, true, false, 0);
                                moved = true;
                            }
                        } else {
                            // 物品实体（上方 1 格范围内；近似 Hopper.getSuckAabb）。
                            if (!scanned_drops) {
                                const int active = mc_itemdrop_active_count();
                                if (active > 0) {
                                    drops.resize(static_cast<std::size_t>(active));
                                    drops.resize(mc_itemdrop_active_slots(drops.data(),
                                        static_cast<std::uint32_t>(drops.size())));
                                }
                                scanned_drops = true;
                            }
                            for (const auto index : drops) {
                                mc_itemdrop_view view{};
                                // mc_itemdrop_view_at: 1 = 有效，0 = 空槽/无效。
                                if (mc_itemdrop_view_at(index, &view) <= 0) continue;
                                if (mcchajian::bridge::hot::itemdrop_dimension(index, view.entity_id)
                                        != mc_store_dimension(store)) continue;
                                // A wire DataComponentPatch is not a disk stack payload. Leave
                                // patched drops intact for normal pickup instead of stripping NBT.
                                if (view.item_id <= 0 || view.count <= 0 || view.nbt_len != 0) continue;
                                const bool in_x = view.x >= static_cast<double>(pos.x) &&
                                                  view.x < static_cast<double>(pos.x + 1);
                                const bool in_z = view.z >= static_cast<double>(pos.z) &&
                                                  view.z < static_cast<double>(pos.z + 1);
                                const bool in_y = view.y >= static_cast<double>(pos.y) + 0.9 &&
                                                  view.y <= static_cast<double>(pos.y) + 2.0;
                                if (!in_x || !in_y || !in_z) continue;
                                const char* name = furnace_item_name_by_id(view.item_id);
                                if (name == nullptr) continue;
                                int allowed[kMaxSlots];
                                const int n = dest_slots_for(kind, -1, allowed);
                                const auto added = insert_one(ep->snapshot, allowed, n, {name, 1, {}});
                                if (!added) continue;
                                Entry next = *ep;
                                const Edit edit{pos, ep->snapshot.revision, {&*added, 1}, nullptr,
                                                &kHopperCooldown};
                                if (update_entity(edit, next) != Status::ok ||
                                    mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), pos.x >> 4, pos.z >> 4) != MC_WS_OK ||
                                    !mcchajian::bridge::hot::itemdrop_take_one(view)) break;
                                *ep = std::move(next);
                                moved = true;
                                break;
                            }
                        }
                    }
                }
                if (!moved && cooldown != ep->snapshot.transfer_cooldown) {
                    const ClockEdit change{ep->clock_offsets[0], &ep->snapshot.transfer_cooldown, cooldown, 4};
                    if (patch_clock(*ep, std::span(&change, 1))) {
                        (void)mc_world_dirty_mark_chunk_dim(mc_store_dimension(store), pos.x >> 4, pos.z >> 4);
                    } else {
                        (void)apply_edits_locked(store, *ep, pos, ep->snapshot, ep->snapshot, &cooldown, nullptr);
                    }
                }
                if (moved || state_changed) {
                    emit_entry_change(out, *ep, pos, moved, state_changed, state);
                }
                continue;
            }

            // ========================= dispenser / dropper =========================
            if (dispenser_kind(kind)) {
                int dx = 0, dy = 0, dz = 0;
                const bool facing_ok = facing_delta(state, &dx, &dy, &dz);
                // DispenserBlock.neighborChanged: hasNeighborSignal(pos) || hasNeighborSignal(pos.above())
                const bool powered = neighbor_signal(store, pos.x, pos.y, pos.z) ||
                                     neighbor_signal(store, pos.x, pos.y + 1, pos.z);
                bool triggered = state_prop_is(state, "triggered", "true");
                bool state_changed = false;
                if (powered && !ep->powered_prev) {
                    ep->powered_prev = true;
                    ep->action_fired = false;
                    ep->action_delay = 4;  // vanilla: scheduleTick(4) before dispenseFrom
                    if (!triggered) {
                        std::uint32_t toggled = state;
                        if (state_with_prop_value(state, "triggered", "true", &toggled) &&
                            toggled != state &&
                            mc::store_detail::compare_exchange(store, pos.x, pos.y, pos.z,
                                                               state, toggled) != 0) {
                            state = toggled;
                            triggered = true;
                            state_changed = true;
                            (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), pos.x, pos.y, pos.z);
                        }
                    }
                } else if (!powered) {
                    ep->powered_prev = false;
                    ep->action_fired = false;
                    ep->action_delay = 0;
                    if (triggered) {
                        std::uint32_t toggled = state;
                        if (state_with_prop_value(state, "triggered", "false", &toggled) &&
                            toggled != state &&
                            mc::store_detail::compare_exchange(store, pos.x, pos.y, pos.z,
                                                               state, toggled) != 0) {
                            state = toggled;
                            triggered = false;
                            state_changed = true;
                            (void)mc_world_dirty_mark_block_dim(mc_store_dimension(store), pos.x, pos.y, pos.z);
                        }
                    }
                }
                bool fire_now = false;
                if (ep->action_delay > 0 && powered) {
                    --ep->action_delay;
                    if (ep->action_delay == 0 && !ep->action_fired) {
                        ep->action_fired = true;
                        fire_now = true;
                    }
                }
                const bool slots_changed = fire_now && facing_ok &&
                    dispense_locked(store, pos, *ep, dx, dy, dz, out);
                if (slots_changed || state_changed) {
                    emit_entry_change(out, *ep, pos, slots_changed, state_changed, state);
                }
            }
        }
    }

    // 玩家/熟成路径按 compost → repository 取锁；此处绝不可在仓库锁内进入定时表。
    compost::schedule_hopper_fills(store, fills);

    // Keep bridge notifications outside the repository lock. The exact target
    // and its optional block entity have already been published together.
    for (const auto& change : out) {
        if (!change.block_changed || change.kind != Kind::dispenser) continue;
        const auto [x, y, z] = change.block_position;
        mc::store_detail::announce_block(store, x, y, z, change.block_old_state, change.block_new_state);
    }
    return static_cast<int>(out.size());
}

void forget(const mc_chunk_store* store) {
    std::lock_guard guard(repository_mutex);
    repository.erase(store);
    discovered_chunks.erase(store);
}

SaveUpdates capture_for_save(const mc_chunk_store* store, void* context,
                             CaptureBlockStates capture_states) {
    SaveUpdates out;
    std::lock_guard guard(repository_mutex);
    const auto chunks = capture_states(context);
    const auto world = repository.find(store);
    if (world == repository.end()) return out;
    for (const auto& coordinate : chunks) {
        const auto found = world->second.find(coordinate);
        if (found == world->second.end()) continue;
        for (const auto& [position, entry] : found->second) {
            if (entry.changed) out[coordinate].emplace(position, entry.entity);
        }
    }
    return out;
}

bool apply_chunk(const ChunkUpdates& updates, mc_nbt_tag* chunk, std::string& error) {
    if (updates.empty()) return true;
    error = "cannot apply container changes to chunk block_entities";
    const auto* old_list = mc_nbt_find(chunk, "block_entities");
    if (old_list && mc_nbt_type(old_list) != MC_NBT_LIST) return false;
    auto* source = mc_nbt_find(chunk, "block_entities");
    Tag list = tag(mc_nbt_new_list("block_entities", MC_NBT_COMPOUND));
    if (!list) return false;
    std::set<Position> replaced;
    for (std::size_t i = 0; i < mc_nbt_count(source); ++i) {
        auto* entity = mc_nbt_at(source, i);
        const Position pos{integer(entity, "x", MC_NBT_INT), integer(entity, "y", MC_NBT_INT),
                           integer(entity, "z", MC_NBT_INT)};
        const auto edit = updates.find(pos);
        if (edit == updates.end() || !same_position(entity, pos)) {
            if (!append(list.get(), tag(mc_nbt::clone(entity)))) return false;
        } else if (replaced.insert(pos).second && !edit->second.empty()) {
            if (!append(list.get(), parse(edit->second))) return false;
        }
    }
    for (const auto& [pos, entity] : updates) {
        if (!entity.empty() && !replaced.contains(pos) && !append(list.get(), parse(entity))) {
            return false;
        }
    }
    if (!set(chunk, std::move(list))) return false;
    error.clear();
    return true;
}

}  // namespace mc::containers

// ===========================================================================
//  /data get block 辅助（round 134）：容器 BE 快照 -> SNBT
// ===========================================================================
namespace {

const char* be_container_kind_id(mc::containers::Kind kind) noexcept {
    switch (kind) {
        case mc::containers::Kind::chest: return "minecraft:chest";
        case mc::containers::Kind::trapped_chest: return "minecraft:trapped_chest";
        case mc::containers::Kind::furnace: return "minecraft:furnace";
        case mc::containers::Kind::blast_furnace: return "minecraft:blast_furnace";
        case mc::containers::Kind::smoker: return "minecraft:smoker";
        case mc::containers::Kind::hopper: return "minecraft:hopper";
        case mc::containers::Kind::dispenser: return "minecraft:dispenser";
        case mc::containers::Kind::dropper: return "minecraft:dropper";
        case mc::containers::Kind::brewing_stand: return "minecraft:brewing_stand";
        case mc::containers::Kind::barrel: return "minecraft:barrel";
        case mc::containers::Kind::shulker_box: return "minecraft:shulker_box";
        default: return nullptr;
    }
}


std::string be_snbt_string(const std::string& v) {
    std::string out = "\"";
    for (const char c : v) {
        if (c == '"' || c == '\\') out.push_back('\\');
        out.push_back(c);
    }
    out.push_back('"');
    return out;
}

}  // namespace

// ===========================================================================
//  C API：容器 tick / 槽位辅助（task-190；供 acceptor 与无客户端探针使用）
// ===========================================================================
extern "C" {

int mc_container_tick(struct mc_chunk_store* store) {
    std::vector<mc::containers::ContainerTickChange> changes;
    return mc::containers::tick_containers(store, changes);
}

int mc_container_set_slot(struct mc_chunk_store* store, int x, int y, int z, int slot,
                          const char* item, int count) {
    if (store == nullptr || slot < 0 || count < 0 || count > 64) return -1;
    const mc::containers::Position pos{x, y, z};
    const mc::containers::Kind kind = mc::containers::kind_of_state(mc_store_get(store, x, y, z));
    if (kind == mc::containers::Kind::none) return -1;
    std::string id;
    if (count > 0) {
        if (item == nullptr || item[0] == '\0') return -1;
        id = std::strchr(item, ':') != nullptr ? std::string(item)
                                               : (std::string("minecraft:") + item);
    }
    for (int attempt = 0; attempt < 2; ++attempt) {
        mc::containers::Snapshot snap;
        auto status = mc::containers::read(store, pos, kind, snap);
        if (status == mc::containers::Status::absent) {
            if (mc::containers::block_changed(store, pos, mc::containers::Kind::none, kind) !=
                mc::containers::Status::ok) {
                return -1;
            }
            status = mc::containers::read(store, pos, kind, snap);
        }
        if (status != mc::containers::Status::ok) return -1;
        if (slot >= snap.slot_count) return -1;
        mc::containers::Stack next;
        if (count > 0) {
            next.id = id;
            next.count = count;
        }
        const mc::containers::SlotEdit edit{slot, next};
        const auto rc = mc::containers::commit(store, pos, snap.revision,
                                               std::span<const mc::containers::SlotEdit>(&edit, 1),
                                               nullptr);
        if (rc == mc::containers::Status::ok) return 0;
        if (rc != mc::containers::Status::stale) return -1;
    }
    return -1;
}

int mc_container_get_slot(struct mc_chunk_store* store, int x, int y, int z, int slot,
                          char* item_out, int item_cap, int* count_out) {
    if (store == nullptr || slot < 0) return -1;
    if (count_out != nullptr) *count_out = 0;
    if (item_out != nullptr && item_cap > 0) item_out[0] = '\0';
    const mc::containers::Position pos{x, y, z};
    const mc::containers::Kind kind = mc::containers::kind_of_state(mc_store_get(store, x, y, z));
    if (kind == mc::containers::Kind::none) return -1;
    mc::containers::Snapshot snap;
    if (mc::containers::read(store, pos, kind, snap) != mc::containers::Status::ok) return -1;
    if (slot >= snap.slot_count) return -1;
    const mc::containers::Stack& st = snap.slots[static_cast<std::size_t>(slot)];
    if (count_out != nullptr) *count_out = st.count;
    if (item_out != nullptr && item_cap > 0) {
        const std::size_t len = st.id.size();
        if (len >= static_cast<std::size_t>(item_cap)) {
            std::strncpy(item_out, st.id.c_str(), static_cast<std::size_t>(item_cap - 1));
            item_out[item_cap - 1] = '\0';
            return -2;
        }
        std::memcpy(item_out, st.id.c_str(), len + 1);
    }
    return 0;
}

// task-193：带磁盘 NBT 载荷的槽位读写（药水等带组件物品）。
int mc_container_set_slot_nbt(struct mc_chunk_store* store, int x, int y, int z, int slot,
                              const char* item, int count, const unsigned char* payload,
                              int payload_len) {
    if (store == nullptr || slot < 0 || count < 0 || count > 64 || payload_len < 0 ||
        (payload_len > 0 && payload == nullptr)) {
        return -1;
    }
    const mc::containers::Position pos{x, y, z};
    const mc::containers::Kind kind = mc::containers::kind_of_state(mc_store_get(store, x, y, z));
    if (kind == mc::containers::Kind::none) return -1;
    std::string id;
    if (count > 0) {
        if (item == nullptr || item[0] == '\0') return -1;
        id = std::strchr(item, ':') != nullptr ? std::string(item)
                                               : (std::string("minecraft:") + item);
    }
    for (int attempt = 0; attempt < 2; ++attempt) {
        mc::containers::Snapshot snap;
        auto status = mc::containers::read(store, pos, kind, snap);
        if (status == mc::containers::Status::absent) {
            if (mc::containers::block_changed(store, pos, mc::containers::Kind::none, kind) !=
                mc::containers::Status::ok) {
                return -1;
            }
            status = mc::containers::read(store, pos, kind, snap);
        }
        if (status != mc::containers::Status::ok) return -1;
        if (slot >= snap.slot_count) return -1;
        mc::containers::Stack next;
        if (count > 0) {
            next.id = id;
            next.count = count;
            if (payload_len > 0) {
                next.payload.assign(payload, payload + payload_len);
            }
        }
        const mc::containers::SlotEdit edit{slot, next};
        const auto rc = mc::containers::commit(store, pos, snap.revision,
                                               std::span<const mc::containers::SlotEdit>(&edit, 1),
                                               nullptr);
        if (rc == mc::containers::Status::ok) return 0;
        if (rc != mc::containers::Status::stale) return -1;
    }
    return -1;
}

int mc_container_get_slot_nbt(struct mc_chunk_store* store, int x, int y, int z, int slot,
                              char* item_out, int item_cap, int* count_out,
                              unsigned char* payload_out, int payload_cap,
                              int* payload_len_out) {
    if (count_out != nullptr) *count_out = 0;
    if (payload_len_out != nullptr) *payload_len_out = 0;
    if (item_out != nullptr && item_cap > 0) item_out[0] = '\0';
    if (store == nullptr || slot < 0) return -1;
    const mc::containers::Position pos{x, y, z};
    const mc::containers::Kind kind = mc::containers::kind_of_state(mc_store_get(store, x, y, z));
    if (kind == mc::containers::Kind::none) return -1;
    mc::containers::Snapshot snap;
    if (mc::containers::read(store, pos, kind, snap) != mc::containers::Status::ok) return -1;
    if (slot >= snap.slot_count) return -1;
    const mc::containers::Stack& st = snap.slots[static_cast<std::size_t>(slot)];
    if (count_out != nullptr) *count_out = st.count;
    int rc = 0;
    if (item_out != nullptr && item_cap > 0) {
        const std::size_t len = st.id.size();
        if (len >= static_cast<std::size_t>(item_cap)) {
            std::strncpy(item_out, st.id.c_str(), static_cast<std::size_t>(item_cap - 1));
            item_out[item_cap - 1] = '\0';
            rc = -2;
        } else {
            std::memcpy(item_out, st.id.c_str(), len + 1);
        }
    }
    if (payload_len_out != nullptr) {
        *payload_len_out = static_cast<int>(st.payload.size());
    }
    if (!st.payload.empty()) {
        if (payload_out != nullptr && payload_cap > 0) {
            const std::size_t n = std::min(st.payload.size(),
                                           static_cast<std::size_t>(payload_cap));
            std::memcpy(payload_out, st.payload.data(), n);
        }
        if (payload_out == nullptr || payload_cap < static_cast<int>(st.payload.size())) rc = -2;
    }
    return rc;
}

int mc_brewing_state(struct mc_chunk_store* store, int x, int y, int z, int* brew_time_out,
                     int* fuel_out) {
    if (store == nullptr) return -1;
    const mc::containers::Position pos{x, y, z};
    const mc::containers::Kind kind = mc::containers::kind_of_state(mc_store_get(store, x, y, z));
    if (kind != mc::containers::Kind::brewing_stand) return -1;
    mc::containers::Snapshot snap;
    if (mc::containers::read(store, pos, kind, snap) != mc::containers::Status::ok) return -1;
    if (brew_time_out != nullptr) *brew_time_out = snap.brew_time;
    if (fuel_out != nullptr) *fuel_out = snap.brew_fuel;
    return 0;
}

int mc_brewing_potion(struct mc_chunk_store* store, int x, int y, int z, int slot,
                      char* potion_out, int cap) {
    if (store == nullptr || potion_out == nullptr || cap <= 0 || slot < 0 || slot > 2) return -1;
    potion_out[0] = '\0';
    const mc::containers::Position pos{x, y, z};
    const mc::containers::Kind kind = mc::containers::kind_of_state(mc_store_get(store, x, y, z));
    if (kind != mc::containers::Kind::brewing_stand) return -1;
    mc::containers::Snapshot snap;
    if (mc::containers::read(store, pos, kind, snap) != mc::containers::Status::ok) return -1;
    const mc::containers::Stack& st = snap.slots[static_cast<std::size_t>(slot)];
    if (brewing_potion_from_payload(st.id.c_str(), st.payload.data(), st.payload.size(),
                                    potion_out, static_cast<std::size_t>(cap)) != 1) {
        potion_out[0] = '\0';
        return -1;
    }
    return 0;
}

int mc_be_data_snbt(const struct mc_chunk_store* store, int x, int y, int z,
                    char* out, int cap, char* id_out, int id_cap,
                    char* err_out, int err_cap) {
    return mc_be_data_snbt_versioned(store, x, y, z, out, cap, id_out, id_cap, err_out, err_cap,
                                     nullptr, nullptr);
}

static int command_slot_result(mc::containers::Status status) {
    if (status == mc::containers::Status::stale) return -2;
    return status == mc::containers::Status::ok ? 0 : -1;
}

int mc_container_command_payload(const mc_chunk_store* store, int x, int y, int z,
                                 std::uint64_t revision, int slot, unsigned char* out, int capacity) {
    if (capacity < 0 || (capacity != 0 && !out)) return -1;
    std::lock_guard guard(mc::containers::repository_mutex);
    const mc::containers::Stack* stack = nullptr;
    const auto status = mc::containers::command_read_slot_locked(store, {x, y, z}, revision, slot, stack);
    if (status != mc::containers::Status::ok) return command_slot_result(status);
    if (stack->payload.size() > MC_CONTAINER_COMMAND_MAX_PAYLOAD) return -1;
    const auto size = static_cast<int>(stack->payload.size());
    if (size > 0 && size <= capacity) std::memcpy(out, stack->payload.data(), stack->payload.size());
    return size;
}

int mc_container_command_replace(const mc_chunk_store* store, int x, int y, int z,
                                 std::uint64_t revision, int slot, const char* item, int count,
                                 const unsigned char* payload, int payload_len) {
    if (count < 0 || count > 64 || payload_len < 0 || payload_len > MC_CONTAINER_COMMAND_MAX_PAYLOAD
            || (payload_len > 0 && !payload)) return -1;
    mc::containers::Stack stack;
    if (count == 0) {
        if ((item && *item) || payload_len != 0) return -1;
    } else {
        if (!mc::containers::canonical_item_id(item, stack.id)) return -1;
        stack.count = count;
        if (payload_len > 0) stack.payload.assign(payload, payload + payload_len);
    }
    std::lock_guard guard(mc::containers::repository_mutex);
    return command_slot_result(mc::containers::command_write_slot_locked(
            store, {x, y, z}, revision, slot, stack));
}

int mc_container_command_copy(const mc_chunk_store* store, int x, int y, int z,
                              std::uint64_t revision, int slot, int sx, int sy, int sz,
                              std::uint64_t source_revision, int source_slot) {
    std::lock_guard guard(mc::containers::repository_mutex);
    const mc::containers::Stack* source = nullptr;
    const auto status = mc::containers::command_read_slot_locked(
            store, {sx, sy, sz}, source_revision, source_slot, source);
    if (status != mc::containers::Status::ok) return command_slot_result(status);
    return command_slot_result(mc::containers::command_write_slot_locked(
            store, {x, y, z}, revision, slot, *source));
}

int mc_container_commit_items(const mc_chunk_store* store, int x, int y, int z,
                              std::uint64_t revision, const mc_container_command_slot* slots,
                              int slot_count) {
    if (!slots || slot_count <= 0 || slot_count > mc::containers::kMaxSlots) return -1;
    const auto status = mc::containers::command_commit(store, {x, y, z}, revision,
            std::span(slots, static_cast<std::size_t>(slot_count)));
    return command_slot_result(status);
}

int mc_container_commit_items_with_payloads(const mc_chunk_store* store, int x, int y, int z,
        std::uint64_t revision, const mc_container_command_slot* slots, int slot_count,
        const mc_container_component_view* payloads) {
    if (!slots || !payloads || slot_count <= 0 || slot_count > mc::containers::kMaxSlots) return -1;
    const auto n = static_cast<std::size_t>(slot_count);
    return command_slot_result(mc::containers::command_commit(store, {x, y, z}, revision,
            std::span(slots, n), std::span(payloads, n)));
}

int mc_be_data_snbt_versioned(const mc_chunk_store* store, int x, int y, int z,
                              char* out, int cap, char* id_out, int id_cap,
                              char* err_out, int err_cap, std::uint64_t* revision,
                              int* slot_count) {
    if (revision) *revision = 0;
    if (slot_count) *slot_count = 0;
    auto set_text = [](char* buf, int buf_cap, const std::string& text) {
        if (buf == nullptr || buf_cap <= 0) return;
        const std::size_t room = static_cast<std::size_t>(buf_cap - 1);
        const std::size_t n = text.size() < room ? text.size() : room;
        std::memcpy(buf, text.data(), n);
        buf[n] = '\0';
    };
    if (out != nullptr && cap > 0) out[0] = '\0';
    if (id_out != nullptr && id_cap > 0) id_out[0] = '\0';
    if (err_out != nullptr && err_cap > 0) err_out[0] = '\0';
    if (store == nullptr || out == nullptr || cap <= 0) {
        set_text(err_out, err_cap, "invalid arguments");
        return -1;
    }
    if (!mc_store_has_chunk(store, x >> 4, z >> 4)) {
        set_text(err_out, err_cap, "chunk not loaded");
        return -1;
    }
    const std::uint32_t state = mc_store_get(store, x, y, z);
    const mc::containers::Kind kind = mc::containers::kind_of_state(state);
    const std::uint32_t block = mc_reg_block_of_state_exact(state);
    const char* block_name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    if (kind == mc::containers::Kind::none) {
        std::string be_id;
        {
            const auto& saved = mc::metadata::state(store);
            std::shared_lock guard(saved.mutex);
            for (const auto& info : saved.entities) {
                if (info.x == x && info.y == y && info.z == z) {
                    be_id = info.id;
                    break;
                }
            }
        }
        if (be_id.empty() && mc::command::unmanaged_entity(block_name)) {
            be_id = std::string("minecraft:") + block_name;
        }
        if (!be_id.empty()) {
            set_text(id_out, id_cap, be_id);
            return 2;
        }
        return 1;
    }
    const std::string id =
        (kind == mc::containers::Kind::shulker_box && block_name != nullptr)
            ? (std::string("minecraft:") + block_name)
            : std::string(be_container_kind_id(kind) != nullptr ? be_container_kind_id(kind)
                                                                : "minecraft:chest");
    mc::containers::Snapshot snap;
    const auto status =
        mc::containers::command_snapshot(store, mc::containers::Position{x, y, z}, kind, snap);
    const int slots = snap.slot_count;
    if (status != mc::containers::Status::ok && status != mc::containers::Status::absent) {
        set_text(err_out, err_cap, "block entity data unreadable or stale");
        return -1;
    }
    std::string s = "{id:" + be_snbt_string(id) + ",x:" + std::to_string(x)
                  + ",y:" + std::to_string(y) + ",z:" + std::to_string(z) + ",Items:[";
    bool first = true;
    if (status == mc::containers::Status::ok) {
        for (int i = 0; i < slots && i < mc::containers::kMaxSlots; ++i) {
            const auto& st = snap.slots[static_cast<std::size_t>(i)];
            if (st.count <= 0 || st.id.empty()) continue;
            if (!first) s.push_back(',');
            first = false;
            s += "{Slot:" + std::to_string(i) + "b,id:" + be_snbt_string(st.id)
               + ",count:" + std::to_string(st.count) + "}";
        }
    }
    s += "]";
    const bool have = status == mc::containers::Status::ok;
    if (kind == mc::containers::Kind::hopper) {
        s += ",TransferCooldown:" + std::to_string(have ? snap.transfer_cooldown : 0);
    } else if (kind == mc::containers::Kind::dispenser ||
               kind == mc::containers::Kind::dropper) {
        s += std::string(",Triggered:") + (have && snap.triggered ? "1b" : "0b");
    } else if (kind == mc::containers::Kind::furnace ||
               kind == mc::containers::Kind::blast_furnace ||
               kind == mc::containers::Kind::smoker) {
        s += ",BurnTime:" + std::to_string(have ? snap.timers.lit_time_remaining : 0);
        s += ",CookTime:" + std::to_string(have ? snap.timers.cooking_time_spent : 0);
        s += ",CookTimeTotal:" +
             std::to_string(have ? snap.timers.cooking_total_time : 0);
    } else if (kind == mc::containers::Kind::brewing_stand) {
        s += ",BrewTime:" + std::to_string(have ? snap.brew_time : 0);
        s += ",Fuel:" + std::to_string(have ? snap.brew_fuel : 0);
    }
    s += "}";
    if (static_cast<int>(s.size()) + 1 > cap) {
        set_text(err_out, err_cap, "output buffer too small");
        return -2;
    }
    std::memcpy(out, s.data(), s.size());
    out[s.size()] = '\0';
    if (revision) *revision = snap.revision;
    if (slot_count) *slot_count = slots;
    return 0;
}

}  // extern "C"
