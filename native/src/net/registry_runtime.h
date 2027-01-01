// ============================================================================
//  运行时注册表/标签快照（第 32 轮）：供 tags_runtime.cpp 构建 mod 命名空间 Update Tags
// ============================================================================
#pragma once

#include <map>
#include <memory>
#include <string>
#include <vector>

namespace mc::net {

struct ModTagSnapshot {
    std::string registry_id;
    std::string tag_id;
    std::vector<std::string> entries;  // 原始值："ns:path" 或 "#ns:tag"
    bool replace = false;
};

// One client must resolve its tags against the exact registry list it was
// sent. A reset or an add can run while the configuration is being built.
// Entries keep registration order within each registry, keys are sorted.
struct RuntimeRegistries {
    std::map<std::string, std::vector<std::string>, std::less<>> entries;
    std::vector<ModTagSnapshot> tags;
};
using RegistrySnapshot = std::shared_ptr<const RuntimeRegistries>;
RegistrySnapshot registry_runtime_snapshot();

class WriteBuffer;
bool tags_runtime_append_snapshot(WriteBuffer& out, bool client_has_core, const RegistrySnapshot& snapshot);

}  // namespace mc::net
