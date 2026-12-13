// ============================================================================
//  datapack / 汇总扫描实现
//  见 datapack.h 顶部说明。
// ============================================================================
#include "datapack.h"

#include "pack.h"

#include <cstdarg>
#include <cstdio>
#include <cstring>

namespace {

void set_error(char* err, size_t err_cap, const char* fmt, ...) {
    if (!err || err_cap == 0) return;
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(err, err_cap, fmt, ap);
    va_end(ap);
}

bool starts_with(const char* text, const char* prefix) {
    if (!text || !prefix) return false;
    const size_t n = std::strlen(prefix);
    return std::strncmp(text, prefix, n) == 0;
}

bool ends_with(const char* text, const char* suffix) {
    if (!text || !suffix) return false;
    const size_t n = std::strlen(text);
    const size_t m = std::strlen(suffix);
    return n >= m && std::strcmp(text + n - m, suffix) == 0;
}

// rest 以 "<segment>/" 开头时返回 true 并给出 segment 之后的部分。
bool starts_with_segment(const char* rest, const char* segment, const char** after) {
    const size_t n = std::strlen(segment);
    if (std::strncmp(rest, segment, n) != 0 || rest[n] != '/') return false;
    *after = rest + n + 1;
    return true;
}

bool is_recipe(const char* relative) {
    const char* after = nullptr;
    if (!starts_with_segment(relative, "recipe", &after) &&
        !starts_with_segment(relative, "recipes", &after)) {
        return false;
    }
    return ends_with(relative, ".json");
}

bool is_loot_table(const char* relative) {
    const char* after = nullptr;
    if (!starts_with_segment(relative, "loot_table", &after) &&
        !starts_with_segment(relative, "loot_tables", &after)) {
        return false;
    }
    return ends_with(relative, ".json");
}

bool is_tags(const char* relative) {
    const char* after = nullptr;
    if (!starts_with_segment(relative, "tags", &after) &&
        !starts_with_segment(relative, "tag", &after)) {
        return false;
    }
    return ends_with(relative, ".json");
}

bool is_function(const char* relative) {
    const char* after = nullptr;
    if (!starts_with_segment(relative, "function", &after) &&
        !starts_with_segment(relative, "functions", &after)) {
        return false;
    }
    return ends_with(relative, ".mcfunction");
}

// 分类模板：relative = "data/<ns>/<kind>/..."
enum class FileKind { kNone, kRecipe, kLootTable, kTags, kFunction };

FileKind classify(const char* relative) {
    if (!relative || !starts_with(relative, "data/")) return FileKind::kNone;
    const char* namespace_part = relative + 5;
    const char* slash = std::strchr(namespace_part, '/');
    if (!slash || slash == namespace_part) return FileKind::kNone;
    const char* rest = slash + 1;
    if (is_recipe(rest)) return FileKind::kRecipe;
    if (is_loot_table(rest)) return FileKind::kLootTable;
    if (is_tags(rest)) return FileKind::kTags;
    if (is_function(rest)) return FileKind::kFunction;
    return FileKind::kNone;
}

struct ScanContext {
    mc_datapack_stats* stats;
};

void scan_visit(void* user, const char* relative_path,
                const unsigned char* data, size_t size) {
    (void)data;
    (void)size;
    ScanContext* context = static_cast<ScanContext*>(user);
    if (!context || !context->stats) return;
    switch (classify(relative_path)) {
        case FileKind::kRecipe:    ++context->stats->recipes; break;
        case FileKind::kLootTable: ++context->stats->loot_tables; break;
        case FileKind::kTags:      ++context->stats->tags; break;
        case FileKind::kFunction:  ++context->stats->functions; break;
        case FileKind::kNone:      break;
    }
}

void copy_error(char* dst, size_t dst_cap, const char* src) {
    if (!dst || dst_cap == 0 || !src) return;
    const size_t n = std::strlen(src);
    const size_t copy = (n < dst_cap - 1u) ? n : dst_cap - 1u;
    if (copy != 0) std::memcpy(dst, src, copy);
    dst[copy] = '\0';
}

} // namespace

int mc_datapack_scan(const char* world_dir, mc_datapack_stats* out) {
    if (!out) return -1;
    std::memset(out, 0, sizeof(*out));
    if (!world_dir) {
        set_error(out->error, sizeof(out->error), "null world_dir");
        return -1;
    }

    mc_datapack_packs packs;
    const int found = mc_datapack_find_packs(world_dir, &packs);
    if (found < 0) {
        copy_error(out->error, sizeof(out->error), packs.error);
        return -1;
    }
    out->packs_loaded = packs.count;
    copy_error(out->error, sizeof(out->error), packs.error);

    ScanContext context{out};
    for (uint32_t i = 0; i < packs.count; ++i) {
        char pack_err[256] = {};
        if (mc_datapack_visit_files(&packs.packs[i], scan_visit, &context, pack_err,
                                    sizeof(pack_err)) != 0) {
            if (out->error[0] == '\0') {
                std::snprintf(out->error, sizeof(out->error), "pack '%s': %s",
                              packs.packs[i].name, pack_err);
            }
        }
    }
    return 0;
}
