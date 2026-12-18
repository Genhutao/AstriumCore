// ============================================================================
//  native/src/net/tags_runtime.cpp —— 运行时 Update Tags(0x0D) 构建（第 32 轮）
//
//  目标：把模组 jar / 世界数据包里 data/<ns>/tags/<registry-folder>/<tag>.json 的模组命名
//  空间标签（以及模组动态注册表条目）真实合并进配置阶段下发的 Update Tags 包，使客户端看到
//  与原版/模组数据一致的 tag 绑定。
//
//  做法（不伪造）：
//    1) 解析 tags_data 的预序列化原版帧（core / minimal）：得到 vanilla 注册表顺序、每个
//       registry 的 tag -> entry id 列表（嵌套 tag 在生成期已展开为 id）。
//    2) 对每个涉及模组 tag 的注册表建立 name -> id 表：
//         · 23 个原版同步动态注册表：生成表条目（id 0..N-1）+ 运行时条目（N..，含数据包
//           扫描出的模组动态条目，见 ModRegistrySync）；
//         · 模组自定义同步动态注册表（如 fishofthieves:pondie_variant）：全部为运行时条目；
//         · 静态注册表：block / entity_type / fluid / game_event / point_of_interest_type
//           用 registry_names.gen（客户端静态 id 顺序）；item 用 furnace 物品名称表。
//    3) 解析模组 tag 的 values：
//         · "ns:entry"  → name -> id；查不到（如静态注册表里的模组条目——客户端静态 id 由
//           Fabric registry sync 决定，本运行时未实现该载荷）跳过并计数；
//         · "#ns:tag"   → 先查模组 tag（递归展开，防环）；否则查原版帧里的同名 tag（其 id
//           列表已展开）；都查不到则跳过并计数。
//       replace=true 覆盖同名 tag；否则合并去重（原版条目在前）。
//    4) 重新序列化完整 Update Tags 帧（原版注册表顺序在前，自定义注册表追加在后）。
//  结果按 client_has_core 缓存；无模组标签时返回 false（调用方走原版预序列化帧，字节不变）。
// ============================================================================
#include "config_state.h"
#include "registry_names.gen.h"
#include "registry_runtime.h"
#include "tags_data.h"

#include <cstdint>
#include <cstring>
#include <map>
#include <mutex>
#include <string>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace mc::net {
extern "C" {
const char* furnace_item_name_by_id(int item_id);
int furnace_item_id_by_name(const char* item);
uint32_t mc_reg_runtime_registry_count(const char* registry_id);
const char* mc_reg_runtime_registry_entry(const char* registry_id, uint32_t index);
}
}  // namespace mc::net

namespace {

using mc::net::ModTagSnapshot;

struct RegTags {
    std::string key;
    std::map<std::string, std::vector<int>> tags;
};

struct ParsedFrame {
    std::vector<RegTags> regs;
    std::unordered_map<std::string, std::size_t> index_by_key;
};

struct Reader {
    const std::uint8_t* data = nullptr;
    std::size_t size = 0;
    std::size_t pos = 0;

    bool varint(std::uint32_t& out) {
        std::uint32_t value = 0;
        int shift = 0;
        while (pos < size) {
            const std::uint8_t b = data[pos++];
            value |= static_cast<std::uint32_t>(b & 0x7Fu) << shift;
            if ((b & 0x80u) == 0u) {
                out = value;
                return true;
            }
            shift += 7;
            if (shift > 35) return false;
        }
        return false;
    }

    bool string(std::string& out) {
        std::uint32_t len = 0;
        if (!varint(len) || len > size - pos) return false;
        out.assign(reinterpret_cast<const char*>(data + pos), len);
        pos += len;
        return true;
    }
};

std::string normalize_id(const std::string& raw) {
    if (raw.empty()) return raw;
    if (raw.find(':') == std::string::npos) return "minecraft:" + raw;
    return raw;
}

bool parse_generated_frame(const std::uint8_t* frame, std::size_t frame_size, ParsedFrame& out) {
    out = ParsedFrame{};
    if (frame == nullptr || frame_size == 0) return false;
    Reader r{frame, frame_size, 0};
    std::uint32_t len = 0;
    std::uint32_t pid = 0;
    if (!r.varint(len) || !r.varint(pid)) return false;
    std::uint32_t reg_count = 0;
    if (!r.varint(reg_count)) return false;
    out.regs.reserve(reg_count);
    for (std::uint32_t i = 0; i < reg_count; ++i) {
        RegTags reg;
        if (!r.string(reg.key)) return false;
        std::uint32_t tag_count = 0;
        if (!r.varint(tag_count)) return false;
        for (std::uint32_t t = 0; t < tag_count; ++t) {
            std::string tag_id;
            if (!r.string(tag_id)) return false;
            std::uint32_t entry_count = 0;
            if (!r.varint(entry_count)) return false;
            std::vector<int> ids;
            ids.reserve(entry_count);
            for (std::uint32_t e = 0; e < entry_count; ++e) {
                std::uint32_t id = 0;
                if (!r.varint(id)) return false;
                ids.push_back(static_cast<int>(id));
            }
            reg.tags[tag_id] = std::move(ids);
        }
        out.index_by_key[reg.key] = out.regs.size();
        out.regs.push_back(std::move(reg));
    }
    return r.pos == r.size;
}

bool is_core_dynamic(const std::string& key) {
    const std::size_t n = mc::net::tags_generated_core_registry_count();
    const auto* regs = mc::net::tags_generated_core_registries();
    for (std::size_t i = 0; i < n; ++i) {
        if (key == regs[i].key) return true;
    }
    return false;
}

const mc::net::GeneratedRegistry* find_core_dynamic(const std::string& key) {
    const std::size_t n = mc::net::tags_generated_core_registry_count();
    const auto* regs = mc::net::tags_generated_core_registries();
    for (std::size_t i = 0; i < n; ++i) {
        if (key == regs[i].key) return &regs[i];
    }
    return nullptr;
}

/** 为某个 registry 构建 name -> wire id 表；不在网络注册表空间时返回 false。 */
bool build_name_index(const std::string& key,
                      std::unordered_map<std::string, int>& out,
                      std::vector<std::string>* out_order) {
    out.clear();
    if (out_order != nullptr) out_order->clear();

    auto add = [&](const char* name, int id) {
        if (name == nullptr || name[0] == '\0') return;
        const std::string full = normalize_id(name);
        out.emplace(full, id);
        if (out_order != nullptr) out_order->push_back(full);
    };

    // 1) 原版同步动态注册表：生成表（vanilla 线缆 id 0..N-1）+ 运行时条目（N..）。
    if (const auto* core = find_core_dynamic(key)) {
        for (std::size_t i = 0; i < core->entry_count; ++i) {
            add(core->entries[i], static_cast<int>(i));
        }
        std::vector<std::string> runtime;
        mc::net::registry_runtime_entry_snapshot(key.c_str(), runtime);
        for (std::size_t i = 0; i < runtime.size(); ++i) {
            add(runtime[i].c_str(),
                static_cast<int>(core->entry_count + i));
        }
        return true;
    }

    // 2) 模组自定义同步动态注册表：全部为运行时条目（id = 登记顺序）。
    {
        std::vector<std::string> runtime;
        mc::net::registry_runtime_entry_snapshot(key.c_str(), runtime);
        if (!runtime.empty()) {
            for (std::size_t i = 0; i < runtime.size(); ++i) {
                add(runtime[i].c_str(), static_cast<int>(i));
            }
            return true;
        }
    }

    // 3) 静态注册表。
    std::size_t static_count = 0;
    const auto* statics = mc::net::registry_static_names(&static_count);
    for (std::size_t s = 0; s < static_count; ++s) {
        if (key != statics[s].key) continue;
        for (std::size_t i = 0; i < statics[s].count; ++i) {
            add(statics[s].names[i], static_cast<int>(i));
        }
        return true;
    }
    if (key == "minecraft:item") {
        // 物品静态 id = network item registry id（furnace 名称表 0..1504）。
        for (int id = 0; id < 4096; ++id) {
            const char* name = mc::net::furnace_item_name_by_id(id);
            if (name == nullptr) {
                if (id > 0) break;
                continue;
            }
            add(name, id);
        }
        return !out.empty();
    }
    return false;
}

struct BuildContext {
    ParsedFrame base;
    std::vector<ModTagSnapshot> mod_tags;
    std::map<std::string, std::map<std::string, ModTagSnapshot>> mod_by_registry;
    std::map<std::string, std::unordered_map<std::string, int>> name_index;
    std::unordered_set<std::string> building;
    std::size_t skipped_entries = 0;
    std::size_t skipped_tags = 0;

    const std::unordered_map<std::string, int>* index_for(const std::string& key, bool* known) {
        auto it = name_index.find(key);
        if (it != name_index.end()) {
            *known = true;
            return &it->second;
        }
        std::unordered_map<std::string, int> map;
        const bool ok = build_name_index(key, map, nullptr);
        *known = ok;
        if (!ok) return nullptr;
        auto res = name_index.emplace(key, std::move(map));
        return &res.first->second;
    }

    std::vector<int> resolve_entries(const std::string& registry_key,
                                     const ModTagSnapshot& tag,
                                     int depth) {
        std::vector<int> out;
        if (depth > 12) return out;
        bool known = false;
        const auto* index = index_for(registry_key, &known);
        auto push_unique = [&out](int id) {
            for (int existing : out) {
                if (existing == id) return;
            }
            out.push_back(id);
        };
        for (const std::string& raw : tag.entries) {
            if (raw.empty()) continue;
            if (raw[0] == '#') {
                const std::string nested = normalize_id(raw.substr(1));
                const std::string visit_key = registry_key + "|" + nested;
                if (building.count(visit_key) != 0) continue;
                // 模组 tag 优先（递归展开）。
                auto reg_it = mod_by_registry.find(registry_key);
                if (reg_it != mod_by_registry.end()) {
                    auto tag_it = reg_it->second.find(nested);
                    if (tag_it != reg_it->second.end()) {
                        building.insert(visit_key);
                        const std::vector<int> child =
                            resolve_entries(registry_key, tag_it->second, depth + 1);
                        building.erase(visit_key);
                        for (int id : child) push_unique(id);
                        continue;
                    }
                }
                // 原版 tag（生成帧里的 id 列表已展开）。
                auto base_it = base.index_by_key.find(registry_key);
                if (base_it != base.index_by_key.end()) {
                    const RegTags& reg = base.regs[base_it->second];
                    auto tag_it = reg.tags.find(nested);
                    if (tag_it != reg.tags.end()) {
                        for (int id : tag_it->second) push_unique(id);
                        continue;
                    }
                }
                ++skipped_tags;
                continue;
            }
            if (!known || index == nullptr) {
                ++skipped_entries;
                continue;
            }
            const std::string entry = normalize_id(raw);
            auto it = index->find(entry);
            if (it == index->end()) {
                ++skipped_entries;  // 例如静态注册表里的模组条目（需 Fabric registry sync）
                continue;
            }
            push_unique(it->second);
        }
        return out;
    }
};

struct BuildResult {
    std::vector<std::uint8_t> frame;
    std::size_t mod_registries = 0;
    std::size_t mod_tags = 0;
    std::size_t skipped_entries = 0;
    std::size_t skipped_tags = 0;
    bool built = false;
};

struct StatsCache {
    std::mutex mutex;
    bool built[2] = {false, false};
    BuildResult results[2];
};

StatsCache& stats_cache() {
    static StatsCache cache;
    return cache;
}

bool build_frame(bool client_has_core, BuildResult& result) {
    std::size_t vanilla_size = 0;
    const std::uint8_t* vanilla =
        mc::net::tags_generated_update_tags_frame(client_has_core, vanilla_size);
    BuildContext ctx;
    if (!parse_generated_frame(vanilla, vanilla_size, ctx.base)) {
        return false;
    }
    mc::net::registry_runtime_tag_snapshot(ctx.mod_tags);
    if (ctx.mod_tags.empty()) {
        return false;  // 无模组标签：调用方使用原版预序列化帧（字节不变）
    }
    for (const ModTagSnapshot& tag : ctx.mod_tags) {
        ctx.mod_by_registry[tag.registry_id][tag.tag_id] = tag;
    }

    // 需要新增的注册表（原版帧里没有、但有模组标签）：按 key 排序追加。
    std::map<std::string, RegTags> extra_regs;
    for (const auto& reg_entry : ctx.mod_by_registry) {
        const std::string& registry_key = reg_entry.first;
        bool known = false;
        const auto* index = ctx.index_for(registry_key, &known);
        if (!known) {
            // 不在网络注册表空间（如 worldgen/structure、模组私有注册表）：跳过并计数。
            ctx.skipped_tags += reg_entry.second.size();
            continue;
        }
        auto base_it = ctx.base.index_by_key.find(registry_key);
        RegTags* target = nullptr;
        if (base_it != ctx.base.index_by_key.end()) {
            target = &ctx.base.regs[base_it->second];
        } else {
            target = &extra_regs[registry_key];
            target->key = registry_key;
        }
        for (const auto& tag_entry : reg_entry.second) {
            const ModTagSnapshot& tag = tag_entry.second;
            ctx.building.clear();
            const std::vector<int> resolved = ctx.resolve_entries(registry_key, tag, 0);
            auto existing = target->tags.find(tag.tag_id);
            if (tag.replace || existing == target->tags.end()) {
                target->tags[tag.tag_id] = resolved;
            } else {
                for (int id : resolved) {
                    bool dup = false;
                    for (int old : existing->second) {
                        if (old == id) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) existing->second.push_back(id);
                }
            }
            ++result.mod_tags;
        }
        ++result.mod_registries;
    }
    for (auto& kv : extra_regs) {
        ctx.base.index_by_key[kv.first] = ctx.base.regs.size();
        ctx.base.regs.push_back(std::move(kv.second));
    }

    // 序列化：registry count + 每个 registry（key + tag count + tag 列表）。
    mc::net::WriteBuffer payload;
    payload.append_varint(static_cast<std::int32_t>(ctx.base.regs.size()));
    for (const RegTags& reg : ctx.base.regs) {
        payload.append_string(reg.key.c_str());
        payload.append_varint(static_cast<std::int32_t>(reg.tags.size()));
        for (const auto& tag : reg.tags) {
            payload.append_string(tag.first.c_str());
            payload.append_varint(static_cast<std::int32_t>(tag.second.size()));
            for (int id : tag.second) {
                payload.append_varint(static_cast<std::int32_t>(id));
            }
        }
    }
    result.frame.clear();
    result.skipped_entries = ctx.skipped_entries;
    result.skipped_tags = ctx.skipped_tags;
    mc::net::WriteBuffer full;
    mc::net::packet_append(full, mc::net::kConfigClientboundUpdateTags,
                           payload.data(), payload.size());
    result.frame.assign(full.data(), full.data() + full.size());
    result.built = true;
    return true;
}

}  // namespace

namespace mc::net {

bool tags_runtime_append_update_tags(WriteBuffer& out, bool client_has_core) {
    const int slot = client_has_core ? 0 : 1;
    StatsCache& cache = stats_cache();
    {
        std::lock_guard<std::mutex> lock(cache.mutex);
        if (!cache.built[slot]) {
            BuildResult r;
            cache.results[slot] = std::move(r);
            cache.built[slot] = true;
            BuildResult built;
            if (build_frame(client_has_core, built)) {
                cache.results[slot] = std::move(built);
            }
        }
        if (!cache.results[slot].built) {
            return false;
        }
        out.append(cache.results[slot].frame.data(), cache.results[slot].frame.size());
    }
    return true;
}

TagsRuntimeStats tags_runtime_stats() noexcept {
    TagsRuntimeStats stats{};
    StatsCache& cache = stats_cache();
    std::lock_guard<std::mutex> lock(cache.mutex);
    for (int i = 0; i < 2; ++i) {
        if (cache.results[i].built) {
            stats.built = true;
            stats.mod_registries = cache.results[i].mod_registries;
            stats.mod_tags = cache.results[i].mod_tags;
            stats.skipped_entries = cache.results[i].skipped_entries;
            stats.skipped_tags = cache.results[i].skipped_tags;
            stats.frame_bytes = cache.results[i].frame.size();
            break;
        }
    }
    return stats;
}

}  // namespace mc::net
