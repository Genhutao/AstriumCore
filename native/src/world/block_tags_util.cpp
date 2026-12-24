// 第 137 轮（round 99）：block tag 查询的方块名规整辅助。
#include "block_tags.h"

#include <cstdio>
#include <cstring>

extern "C" int mc_block_tag_contains_name(const char* tag_id, const char* block_name) {
    if (tag_id == nullptr || block_name == nullptr) {
        return 0;
    }
    if (std::strchr(block_name, ':') != nullptr) {
        return mc_block_tag_contains(tag_id, block_name);
    }
    char full[160];
    const int n = std::snprintf(full, sizeof(full), "minecraft:%s", block_name);
    if (n <= 0 || static_cast<std::size_t>(n) >= sizeof(full)) {
        return 0;
    }
    return mc_block_tag_contains(tag_id, full);
}
