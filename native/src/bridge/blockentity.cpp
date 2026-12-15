// ============================================================================
//  方块实体（P4b-2）：容器 / 告示牌读取
//  契约：docs/contracts/blockentity-v1.md（冻结）
//
//  实现说明
//  ---------------------------------------------------------------------------
//  * 本文件自带一套轻量 region 解析（位置表 + miniz 解压 + NBT 遍历），
//    不依赖 anvil.cpp / attrs.cpp 的内部实现。
//  * 只处理 store 中**已装载**的区块（mc_store_has_chunk），逐区块读取其
//    区块 NBT 的 `block_entities`（1.18+）或旧字段 `TileEntities` 列表。
//  * 每条实体读取 id(string)、x/y/z(int)；容器类数 `Items` 列表长度；
//    告示牌数 `front_text.messages` 列表长度（旧版退化为 Text1..4）。
//  * 结果缓存在模块内单实例 side 表 g_be 中；mc_be_load 每次调用清空重建。
//    （与 attrs 一致的“单 store”限制。）
//  * id 截断到 63 字符 + NUL，避免溢出 mc_be_info::id[64]。
// ============================================================================
#include "blockentity.h"
#include "store.h"

#include <algorithm>
#include <cstddef>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <utility>
#include <vector>

#include "miniz.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "nbt.h"
#include "worldsave.h"
#include "../world/furnace_rules.h"

namespace {

// ------------------------------------------------------------------ 常量
constexpr std::size_t kSectorSize = 4096;
constexpr std::size_t kLocationBytes = 4096;
constexpr std::size_t kTimestampBytes = 4096;
constexpr std::size_t kHeaderBytes = kLocationBytes + kTimestampBytes;

std::uint32_t read_be32(const std::uint8_t* p) {
    return (static_cast<std::uint32_t>(p[0]) << 24) |
           (static_cast<std::uint32_t>(p[1]) << 16) |
           (static_cast<std::uint32_t>(p[2]) << 8) |
           static_cast<std::uint32_t>(p[3]);
}

bool read_whole_file(const std::string& path, std::vector<std::uint8_t>& out) {
    std::FILE* fp = std::fopen(path.c_str(), "rb");
    if (fp == nullptr) { return false; }
    if (std::fseek(fp, 0, SEEK_END) != 0) { std::fclose(fp); return false; }
    const long sz = std::ftell(fp);
    if (sz < 0) { std::fclose(fp); return false; }
    std::rewind(fp);
    out.resize(static_cast<std::size_t>(sz));
    bool ok = true;
    if (sz > 0) {
        const std::size_t got = std::fread(out.data(), 1, out.size(), fp);
        ok = (got == out.size());
    }
    std::fclose(fp);
    return ok;
}

// ------------------------------------------------------------------ 实体提取
// 单实例 side 表：最近一次 mc_be_load 的结果。
std::vector<mc_be_info> g_be;

void set_error(mc_be_stats* out, const char* msg) {
    if (out != nullptr) {
        std::snprintf(out->error, sizeof(out->error), "%s", msg);
    }
}

// 整数型标签（byte/short/int/long）统一取值；其它类型返回 false。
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

void extract_entities(mc_nbt_tag* root, int cx, int cz,
                      const struct mc_chunk_store* s,
                      mc_be_stats* stats) {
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

        if (info.item_count > 0) { ++stats->with_items; }
        if (info.line_count > 0) { ++stats->with_text; }
        ++stats->total;

        g_be.push_back(info);
    }
    (void)cx;
    (void)cz;
}

mc_nbt_tag* parse_chunk_from_region(const std::vector<std::uint8_t>& file, int local_index) {
    if (file.size() < kHeaderBytes) { return nullptr; }
    const std::uint32_t entry = read_be32(file.data() +
                                          static_cast<std::size_t>(local_index) * 4);
    const std::uint32_t sector_offset = entry >> 8;
    if (sector_offset == 0) { return nullptr; }
    const std::size_t chunk_off = static_cast<std::size_t>(sector_offset) * kSectorSize;
    if (chunk_off + 5 > file.size()) { return nullptr; }
    const std::uint32_t payload_len = read_be32(file.data() + chunk_off);
    const std::uint8_t comp = file[chunk_off + 4];
    if (payload_len < 1) { return nullptr; }
    const std::size_t data_len = static_cast<std::size_t>(payload_len - 1);
    const std::size_t data_off = chunk_off + 5;
    if (data_off + data_len > file.size()) { return nullptr; }
    std::vector<std::uint8_t> nbt;
    struct OnceError {
        std::string msg;
    } err;
    if (!mc_nbt::decompress_payload(file.data() + data_off, data_len, comp, nbt, err.msg)) {
        return nullptr;
    }
    return mc_nbt_parse(nbt.data(), nbt.size());
}

} // namespace

// ------------------------------------------------------------------ 对外接口
extern "C" int mc_be_load(struct mc_chunk_store* s, const char* region_dir,
                          mc_be_stats* out) {
    if (out != nullptr) { *out = mc_be_stats{}; }
    if (s == nullptr) { set_error(out, "store is null"); return 1; }
    if (region_dir == nullptr) { set_error(out, "region_dir is null"); return 1; }

    g_be.clear();

    namespace fs = std::filesystem;
    std::error_code ec;
    fs::directory_iterator it;
    try {
        it = fs::directory_iterator(fs::path(region_dir), ec);
    } catch (...) {
        set_error(out, "cannot open region_dir");
        return 1;
    }
    if (ec) { set_error(out, "cannot open region_dir"); return 1; }

    // 汇总 region 文件并按名排序，保证多次运行统计顺序一致。
    struct RegionFile {
        std::string path;
        int rx = 0;
        int rz = 0;
    };
    std::vector<RegionFile> regions;
    for (const fs::directory_entry& entry : it) {
        std::error_code fec;
        if (!entry.is_regular_file(fec) || fec) { continue; }
        const std::string name = entry.path().filename().string();
        int region_x = 0;
        int region_z = 0;
        if (std::sscanf(name.c_str(), "r.%d.%d.mca", &region_x, &region_z) != 2) {
            continue;
        }
        regions.push_back(RegionFile{entry.path().string(), region_x, region_z});
    }
    std::sort(regions.begin(), regions.end(), [](const RegionFile& a, const RegionFile& b) {
        if (a.rx != b.rx) { return a.rx < b.rx; }
        return a.rz < b.rz;
    });

    mc_be_stats stats{};
    for (const RegionFile& rf : regions) {
        std::vector<std::uint8_t> file;
        if (!read_whole_file(rf.path, file)) {
            g_be.clear();
            set_error(out, "cannot read region file");
            return 1;
        }

        for (int lz = 0; lz < 32; ++lz) {
            for (int lx = 0; lx < 32; ++lx) {
                const int cx = rf.rx * 32 + lx;
                const int cz = rf.rz * 32 + lz;
                if (!mc_store_has_chunk(s, cx, cz)) { continue; }

                const int local_index = lx + lz * 32;
                mc_nbt_tag* root = parse_chunk_from_region(file, local_index);
                if (root == nullptr) {
                    // 已装载但无法解析：跳过该区块，不影响其它区块统计。
                    continue;
                }
                struct RootGuard {
                    mc_nbt_tag* t;
                    ~RootGuard() { mc_nbt_free(t); }
                } root_guard{root};
                extract_entities(root, cx, cz, s, &stats);
            }
        }
    }

    if (out != nullptr) {
        out->total = stats.total;
        out->with_items = stats.with_items;
        out->with_text = stats.with_text;
    }
    return 0;
}

extern "C" uint64_t mc_be_count(const struct mc_chunk_store* s) {
    (void)s; // 单 store 限制：side 表对应最近一次 mc_be_load。
    return static_cast<uint64_t>(g_be.size());
}

extern "C" int mc_be_at(const struct mc_chunk_store* s, uint64_t i, mc_be_info* out) {
    (void)s;
    if (out == nullptr) { return -1; }
    if (i >= static_cast<uint64_t>(g_be.size())) { return -1; }
    *out = g_be[static_cast<std::size_t>(i)];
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
};
using Chunk = std::map<Position, Entry>;
using World = std::map<std::pair<int, int>, Chunk>;
std::mutex repository_mutex;
std::map<const mc_chunk_store*, World> repository;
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
        case Kind::furnace: return "minecraft:furnace";
        case Kind::blast_furnace: return "minecraft:blast_furnace";
        case Kind::smoker: return "minecraft:smoker";
        case Kind::none: return nullptr;
    }
    return nullptr;
}

bool furnace(Kind kind) {
    return kind == Kind::furnace || kind == Kind::blast_furnace || kind == Kind::smoker;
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

// Copy an unnamed compound, preserving the original serialized child payloads.
Tag copy_compound(const mc_nbt_tag* compound) {
    std::vector<std::uint8_t> bytes;
    if (!mc_nbt::serialize_to(compound, bytes)) return tag();
    return parse(bytes);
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

constexpr std::array kTimers{
    std::pair{"lit_time_remaining", &FurnaceTimers::lit_time_remaining},
    std::pair{"lit_total_time", &FurnaceTimers::lit_total_time},
    std::pair{"cooking_time_spent", &FurnaceTimers::cooking_time_spent},
    std::pair{"cooking_total_time", &FurnaceTimers::cooking_total_time},
};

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

Status decode_entity(mc_nbt_tag* entity, Entry& entry) {
    if (!mc_nbt::serialize_to(entity, entry.entity)) return Status::unreadable;
    if (mc_nbt_find(entity, "LootTable")) return Status::loot_pending;
    const Kind kind = entry.snapshot.kind;
    entry.snapshot.slot_count = furnace(kind) ? 3 : kMaxSlots;
    if (furnace(kind)) {
        for (const auto& [name, member] : kTimers) {
            const int value = integer(entity, name, MC_NBT_SHORT, 0);
            entry.snapshot.timers.*member = value;
        }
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
        if (found || id == nullptr || std::strcmp(id, entity_id(kind)) != 0) {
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

Status update_entity(const Edit& edit, Entry& next) {
    std::array<const Stack*, kMaxSlots> slot_updates{};
    bool changed_slots = false;
    for (const auto& update : edit.slots) {
        if (update.slot < 0 || update.slot >= next.snapshot.slot_count ||
            slot_updates[update.slot] != nullptr ||
            (update.after.count <= 0 && update.after != Stack{})) {
            return Status::invalid;
        }
        slot_updates[update.slot] = &update.after;
        changed_slots |= next.snapshot.slots[update.slot] != update.after;
    }
    if (edit.timers != nullptr && !furnace(next.snapshot.kind)) return Status::invalid;
    const bool changed_timers = edit.timers && *edit.timers != next.snapshot.timers;
    if (!changed_slots && !changed_timers) return Status::ok;
    Tag entity = parse(next.entity);
    if (!entity) return Status::unreadable;
    if (changed_slots) {
        Tag items = tag(mc_nbt_new_list("Items", MC_NBT_COMPOUND));
        if (!items) return Status::unreadable;
        auto* original = mc_nbt_find(entity.get(), "Items");
        for (std::size_t i = 0; i < mc_nbt_count(original); ++i) {
            auto* item = mc_nbt_at(original, i);
            const int slot = integer(item, "Slot", MC_NBT_BYTE);
            if (slot < 0 || slot >= next.snapshot.slot_count) return Status::unreadable;
            const Stack* update = slot_updates[slot];
            if (update == nullptr || next.snapshot.slots[slot] == *update) {
                if (!append(items.get(), copy_compound(item))) return Status::unreadable;
            } else if (update->count != 0 && !append(items.get(), encode_stack(*update, slot))) {
                return Status::invalid;
            }
            slot_updates[slot] = nullptr;
        }
        for (int slot = 0; slot < next.snapshot.slot_count; ++slot) {
            const Stack* update = slot_updates[slot];
            if (update && update->count != 0 && !append(items.get(), encode_stack(*update, slot))) {
                return Status::invalid;
            }
        }
        if (!set(entity.get(), std::move(items))) return Status::unreadable;
    }
    if (changed_timers) {
        for (const auto& [name, member] : kTimers) {
            const int value = edit.timers->*member;
            if (value == next.snapshot.timers.*member) continue;
            if (value < 0 || value > INT16_MAX ||
                !set(entity.get(), tag(mc_nbt_new_short(name, static_cast<std::int16_t>(value))))) {
                return Status::invalid;
            }
        }
        next.snapshot.timers = *edit.timers;
    }
    for (const auto& update : edit.slots) next.snapshot.slots[update.slot] = update.after;
    if (!mc_nbt::serialize_to(entity.get(), next.entity)) return Status::unreadable;
    next.snapshot.revision = next_revision++;
    next.changed = true;
    return Status::ok;
}

}  // namespace

Status read(const mc_chunk_store* store, Position pos, Kind kind, Snapshot& out) {
    out = {};
    if (!loaded(store, pos) || entity_id(kind) == nullptr) return Status::invalid;
    std::lock_guard guard(repository_mutex);
    if (kind_of_state(mc_store_get(store, pos.x, pos.y, pos.z)) != kind) return Status::stale;
    auto& entries = repository[store][chunk_of(pos)];
    auto it = entries.find(pos);
    if (it == entries.end()) it = entries.emplace(pos, load(store, pos, kind)).first;
    if (it->second.status == Status::absent) return Status::absent;
    if (it->second.snapshot.kind != kind) return Status::stale;
    if (it->second.status == Status::ok) out = it->second.snapshot;
    return it->second.status;
}

Status commit(const mc_chunk_store* store, Position pos, Revision expected,
              std::span<const SlotEdit> slots, const FurnaceTimers* timers) {
    const Edit edit{pos, expected, slots, timers};
    return commit_many(store, std::span(&edit, 1));
}

Status commit_many(const mc_chunk_store* store, std::span<const Edit> edits) {
    std::lock_guard guard(repository_mutex);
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
        if (current->status != Status::ok) return current->status;
        const auto [x, y, z] = edit.position;
        if (kind_of_state(mc_store_get(store, x, y, z)) != current->snapshot.kind) {
            return Status::stale;
        }
        if (edit.slots.empty() && !edit.timers) continue;
        Entry next = *current;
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
    mc::worldsave::mark_dirty_chunks(dirty_chunks);
    for (auto& candidate : candidates) *candidate.current = std::move(candidate.next);
    return Status::ok;
}

Kind kind_of_state(std::uint32_t state) {
    struct BlockKind { std::int32_t index; Kind kind; };
    static const BlockKind kinds[] = {
        {mc_reg_find_block("chest"), Kind::chest},
        {mc_reg_find_block("trapped_chest"), Kind::trapped_chest},
        {mc_reg_find_block("furnace"), Kind::furnace},
        {mc_reg_find_block("blast_furnace"), Kind::blast_furnace},
        {mc_reg_find_block("smoker"), Kind::smoker},
    };
    const auto block = mc_reg_block_of_state_exact(state);
    for (const auto& type : kinds) {
        if (type.index >= 0 && block == static_cast<std::uint32_t>(type.index)) return type.kind;
    }
    return Kind::none;
}

Revision block_generation(const mc_chunk_store* store, Position pos) {
    std::lock_guard guard(repository_mutex);
    const Entry* entry = find_entry(store, pos);
    return entry ? entry->snapshot.revision : 0;
}

Status apply_block(mc_chunk_store* store, Position pos, std::uint32_t expected_state,
                   std::uint32_t new_state, std::optional<Revision> expected_generation,
                   Snapshot* removed) {
    if (removed) *removed = {};
    if (!loaded(store, pos) || expected_state > 0xFFFFU || new_state > 0xFFFFU) {
        return Status::invalid;
    }
    const Kind before = kind_of_state(expected_state);
    const Kind after = kind_of_state(new_state);
    std::lock_guard guard(repository_mutex);
    Entry* previous = find_entry(store, pos);
    const Revision generation = previous ? previous->snapshot.revision : 0;
    if ((expected_generation && generation != *expected_generation) ||
        mc_store_get(store, pos.x, pos.y, pos.z) != expected_state) {
        return Status::stale;
    }
    if (removed && (before == Kind::none || before == after || !expected_generation ||
                    !previous || previous->snapshot.kind != before || previous->status != Status::ok)) {
        return Status::invalid;
    }
    const auto replace_state = [&] {
        return mc::store_detail::compare_exchange(store, pos.x, pos.y, pos.z,
                                                  expected_state, new_state) != 0;
    };
    if (before == after) {
        return replace_state() ? Status::ok : Status::stale;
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
    if (after != Kind::none) {
        next.snapshot.slot_count = furnace(after) ? 3 : kMaxSlots;
        Tag entity = new_entity(pos, after);
        if (!entity || !mc_nbt::serialize_to(entity.get(), next.entity)) return Status::unreadable;
        next.status = Status::ok;
    }
    // Prepare everything that can allocate before writing the block. A save starting
    // from the mark waits for this lock before taking its container snapshot.
    const auto [cx, cz] = chunk_of(pos);
    auto& entries = repository[store][{cx, cz}];
    const auto [entry, inserted] = entries.try_emplace(pos);
    (void)mc_world_dirty_mark_chunk(cx, cz);
    if (!replace_state()) {
        if (inserted) entries.erase(entry);
        return Status::stale;
    }
    if (removed) *removed = std::move(entry->second.snapshot);
    entry->second = std::move(next);
    return Status::ok;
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
    if (before == after) return Status::ok;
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
        next.snapshot.slot_count = furnace(after) ? 3 : kMaxSlots;
        Tag entity = new_entity(pos, after);
        if (!entity || !mc_nbt::serialize_to(entity.get(), next.entity)) return Status::unreadable;
        next.status = Status::ok;
    }
    if (removed) *removed = std::move(previous->snapshot);
    repository[store][chunk_of(pos)].insert_or_assign(pos, std::move(next));
    (void)mc_world_dirty_mark_block(pos.x, pos.y, pos.z);
    return Status::ok;
}

int tick_furnaces(mc_chunk_store* store, std::vector<FurnaceTickChange>& out) {
    out.clear();
    if (store == nullptr) return 0;
    std::lock_guard guard(repository_mutex);
    auto world = repository.find(store);
    if (world == repository.end()) return 0;
    const auto furnace_kind = [](Kind kind) -> int {
        switch (kind) {
            case Kind::furnace: return 0;
            case Kind::blast_furnace: return 1;
            case Kind::smoker: return 2;
            default: return -1;
        }
    };
    for (auto& [chunk, entries] : world->second) {
        (void)chunk;
        for (auto& [pos, entry] : entries) {
            if (entry.status != Status::ok || !loaded(store, pos)) continue;
            const int kind = furnace_kind(entry.snapshot.kind);
            if (kind < 0) continue;
            const std::uint32_t state_before = mc_store_get(store, pos.x, pos.y, pos.z);
            if (kind_of_state(state_before) != entry.snapshot.kind) continue;

            const Snapshot before = entry.snapshot;
            Snapshot next = before;
            FurnaceTimers timers = before.timers;
            const bool was_lit = timers.lit_time_remaining > 0;
            if (timers.lit_time_remaining > 0) --timers.lit_time_remaining;

            Stack& input = next.slots[0];
            Stack& fuel = next.slots[1];
            Stack& output = next.slots[2];
            bool recipe_ok = false;
            char result_item[64] = {};
            int result_count = 0;
            if (input.count > 0) {
                recipe_ok = furnace_find_recipe(kind, input.id.c_str(), result_item,
                                                sizeof(result_item), &result_count) != 0;
            }
            const auto can_burn = [&]() -> bool {
                if (input.count <= 0 || !recipe_ok) return false;
                if (output.count <= 0) return true;
                return output.id == result_item && output.count + result_count <= 64;
            };

            bool slots_changed = false;
            bool lit_changed = false;
            if (timers.lit_time_remaining > 0 || (fuel.count > 0 && input.count > 0)) {
                // Ignite: vanilla only lights when the recipe can currently burn.
                if (timers.lit_time_remaining <= 0 && can_burn() && fuel.count > 0) {
                    int burn = 0;
                    if (furnace_fuel_ticks(fuel.id.c_str(), &burn) != 0 && burn > 0) {
                        timers.lit_time_remaining = burn;
                        timers.lit_total_time = burn;
                        fuel.count -= 1;
                        if (fuel.count <= 0) {
                            const char* remainder = furnace_fuel_remainder(fuel.id.c_str());
                            if (remainder != nullptr) {
                                fuel.id = remainder;
                                fuel.count = 1;
                                fuel.payload.clear();
                            } else {
                                fuel = Stack{};
                            }
                        }
                        slots_changed = true;
                    }
                }
                if (timers.lit_time_remaining > 0 && can_burn()) {
                    if (timers.cooking_total_time <= 0) {
                        timers.cooking_total_time = furnace_cook_time(kind);
                    }
                    ++timers.cooking_time_spent;
                    if (timers.cooking_time_spent >= timers.cooking_total_time) {
                        timers.cooking_time_spent = 0;
                        timers.cooking_total_time = furnace_cook_time(kind);
                        if (output.count <= 0) {
                            output.id = result_item;
                            output.count = result_count;
                            output.payload.clear();
                        } else {
                            output.count += result_count;
                        }
                        input.count -= 1;
                        if (input.count <= 0) input = Stack{};
                        slots_changed = true;
                    }
                } else {
                    timers.cooking_time_spent = 0;
                }
            } else if (timers.lit_time_remaining <= 0 && timers.cooking_time_spent > 0) {
                timers.cooking_time_spent = std::max(0, timers.cooking_time_spent - 2);
            }

            const bool now_lit = timers.lit_time_remaining > 0;
            lit_changed = was_lit != now_lit;
            const bool timers_changed = !(timers == before.timers);
            if (!slots_changed && !timers_changed && !lit_changed) continue;

            std::vector<SlotEdit> edits;
            if (slots_changed) {
                for (int slot = 0; slot < 3; ++slot) {
                    if (!(next.slots[slot] == before.slots[slot])) {
                        edits.push_back(SlotEdit{slot, next.slots[slot]});
                    }
                }
            }
            Entry next_entry = entry;
            const Edit edit{pos, before.revision, edits, &timers};
            const Status status = update_entity(edit, next_entry);
            if (status != Status::ok) continue;  // unreadable block entity: keep old state
            if (slots_changed || timers_changed) {
                (void)mc_world_dirty_mark_chunk(pos.x >> 4, pos.z >> 4);
            }
            entry = std::move(next_entry);

            std::uint32_t state_after = state_before;
            if (lit_changed) {
                const std::uint32_t toggled = furnace_lit_state(state_before, now_lit ? 1 : 0);
                if (toggled != 0 &&
                    mc::store_detail::compare_exchange(store, pos.x, pos.y, pos.z,
                                                       state_before, toggled) != 0) {
                    (void)mc_world_dirty_mark_block(pos.x, pos.y, pos.z);
                    state_after = toggled;
                } else {
                    lit_changed = false;  // block state could not be updated; do not claim it
                }
            }
            FurnaceTickChange change;
            change.position = pos;
            change.snapshot = entry.snapshot;
            change.before_timers = before.timers;
            change.slots_changed = slots_changed;
            change.lit_changed = lit_changed;
            change.block_state = state_after;
            out.push_back(std::move(change));
        }
    }
    return static_cast<int>(out.size());
}

void forget(const mc_chunk_store* store) {
    std::lock_guard guard(repository_mutex);
    repository.erase(store);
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
            if (!append(list.get(), copy_compound(entity))) return false;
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
