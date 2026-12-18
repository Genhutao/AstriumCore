// ============================================================================
//  运行时注册表/标签快照（第 32 轮）：供 tags_runtime.cpp 构建 mod 命名空间 Update Tags
// ============================================================================
#pragma once

#include <string>
#include <vector>

namespace mc::net {

struct ModTagSnapshot {
    std::string registry_id;
    std::string tag_id;
    std::vector<std::string> entries;  // 原始值："ns:path" 或 "#ns:tag"
    bool replace = false;
};

// 全部运行时模组标签（按 registry key、tag id 排序）。
void registry_runtime_tag_snapshot(std::vector<ModTagSnapshot>& out);

// 某注册表的运行时条目（按登记顺序）。
void registry_runtime_entry_snapshot(const char* registry_id, std::vector<std::string>& out);

}  // namespace mc::net
