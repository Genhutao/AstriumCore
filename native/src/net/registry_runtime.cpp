// ============================================================================
//  运行时注册表条目：让模组在 Java 注册表里登记的动态内容进入 config Registry Data
//
//  背景（docs/audits/2026-12-17-content-layer-diagnosis.md）：config 阶段的 Registry Data
//  帧由 append_known_pack_registry_data() 逐注册表生成，条目来自
//  native/src/net/tags_data.cpp 的生成表 —— 全是原版数据。模组通过 Java 注册表登记的动态
//  内容（biome / dimension_type / damage_type / trim_* 等 23 个动态注册表）因此到不了客户端：
//  heavy_join_probe 实测 non_minecraft=0。
//
//  与方块/物品层的区别：方块和物品是**静态**注册表，客户端只认 core pack 里的 id，运行时
//  扩展在协议上做不到；而 biome 这类是**动态**注册表，客户端会按收到的 Registry Data 现建
//  注册表，所以追加条目是真实可行的 —— 本模块就补这一段。
//
//  约束：每个注册表在 config 阶段只发**一帧**。同注册表发第二帧会让客户端覆盖前一帧，因此
//  运行时条目必须在同一帧内与生成表条目合并，不能另发帧。合并点见 config_state.cpp。
// ============================================================================
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace {

struct RuntimeRegistryEntry {
    std::string registry_id;  // 如 "minecraft:worldgen/biome"
    std::string entry_id;     // 如 "biomeswevegone:baobab_forest"
};

std::mutex g_mutex;
// registry_id -> entry ids（按登记顺序，同一注册表内去重）
std::unordered_map<std::string, std::vector<std::string>> g_entries;

} // namespace

extern "C" {

// 追加一条运行时注册表条目。成功返回 1，失败返回 0（参数非法/重复）。
// 重复是幂等成功之外的错误：同一 (registry, entry) 出现两次会让客户端看到重复条目。
int mc_reg_runtime_registry_add(const char* registry_id, const char* entry_id) {
    if (registry_id == nullptr || registry_id[0] == '\0'
            || entry_id == nullptr || entry_id[0] == '\0') {
        return 0;
    }
    // 两侧都必须是带命名空间的完整 id：客户端按 Identifier 解析，裸名会被拒。
    if (std::strchr(registry_id, ':') == nullptr || std::strchr(entry_id, ':') == nullptr) {
        return 0;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    std::vector<std::string>& list = g_entries[registry_id];
    for (const std::string& existing : list) {
        if (existing == entry_id) {
            return 0;  // 重复：拒绝而不是静默忽略，调用方可据此发现逻辑错误
        }
    }
    list.emplace_back(entry_id);
    return 1;
}

// 某注册表的运行时条目数（0 表示没有追加）。
uint32_t mc_reg_runtime_registry_count(const char* registry_id) {
    if (registry_id == nullptr) {
        return 0u;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    const auto it = g_entries.find(registry_id);
    return it == g_entries.end() ? 0u : static_cast<uint32_t>(it->second.size());
}

// 取某注册表第 index 条运行时条目；越界返回 nullptr。指针在 reset 前有效。
const char* mc_reg_runtime_registry_entry(const char* registry_id, uint32_t index) {
    if (registry_id == nullptr) {
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(g_mutex);
    const auto it = g_entries.find(registry_id);
    if (it == g_entries.end() || index >= it->second.size()) {
        return nullptr;
    }
    return it->second[index].c_str();
}

// 有运行时条目的注册表总数（自检/日志用）。
uint32_t mc_reg_runtime_registry_total(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return static_cast<uint32_t>(g_entries.size());
}

// 清空（测试/重启用）。
void mc_reg_runtime_registry_reset(void) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_entries.clear();
}

} // extern "C"
