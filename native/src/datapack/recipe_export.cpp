// ============================================================================
//  datapack / 配方扁平化导出（0 JNI）
//
//  把现有解析器（recipe.cpp）的结果整理成一块**进程内稳定、定长、可直读**的
//  扁平表：header + mc_recipe_record[] + mc_recipe_unsupported_type[]，并把表
//  基址写进环境变量 MCCHAJIAN_RECIPE_TABLE，Java 侧用 Unsafe 直读同一块内存
//  （0 拷贝、0 JNI）；同时提供 C 访问器（_count/_get/_ingredient）按需拷贝。
//
//  不伪造：
//    - 只收录 C++ 真正解析成功的 3 种类型；其它类型只按 type 名累计计数，
//      由调用方（host/Java）打印「类型 X 未支持」。
//    - 解析失败（JSON 非法/缺字段）与未支持类型分开统计：前者静默跳过（与旧
//      行为一致），后者绝不静默。
//
//  线程模型：load 只在宿主初始化阶段（JVM 创建前）单线程调用一次；表构建完成
//  后只读。重复 load 会重建并重新发布（旧块释放），因此不在运行期调用。
// ============================================================================
#include "datapack.h"
#include "crafting_index.h"
#include "cooking_index.h"
#include "miniz.h"
#include "pack.h"
#include "recipe.h"
#include "ziprd.h"

#include <algorithm>
#include <chrono>
#include <cstdint>
#include <filesystem>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>
#include <unordered_map>
#include <vector>

// 内嵌原版配方数据（由 tools/codegen/gen-vanilla-recipes.py 从 1.21.11 jar 导出）。
// 单块 zlib 压缩条目流：magic/count 后逐条 name_len+name+json_len+json。
extern const unsigned char kVanillaRecipesDeflate[];
extern const unsigned long long kVanillaRecipesDeflateBytes;
extern const unsigned long long kVanillaRecipesPlainBytes;

namespace {

// 原版配方数据块格式（与 gen-vanilla-recipes.py 一致）。
static const uint32_t kVanillaBlobMagic = 0x4D435242u; // "MCRB"（小端字节序）
static const uint32_t kVanillaBlobMaxCount = 1470u * 4u;

// 结构化 ABI 冻结：Java 侧按这些数字节偏移直读，任何一个变化都必须同步 Java。
static_assert(sizeof(mc_recipe_info) == 320u, "mc_recipe_info ABI 漂移");
static_assert(sizeof(mc_recipe_record) == 896u, "mc_recipe_record ABI 漂移");
static_assert(sizeof(mc_recipe_unsupported_type) == 56u,
              "mc_recipe_unsupported_type ABI 漂移");
static_assert(sizeof(mc_recipe_table_header) == 64u, "mc_recipe_table_header ABI 漂移");

struct UnsupportedType {
    std::string type;
    uint32_t    count = 0;
};

struct BuildContext {
    mc::recipes::DetailsById details;
    std::vector<mc_recipe_record>* records = nullptr;
    std::vector<UnsupportedType>*  unsupported = nullptr;
    std::unordered_map<std::string, size_t>* index = nullptr; // id -> records 下标（同 id 去重）
};

struct ExportState {
    mc::recipes::CraftingIndex crafting;
    mc::recipes::CookingIndex cooking;
    bool                           loaded = false;
    unsigned char*                 block = nullptr;
    uint64_t                       block_bytes = 0;
    mc_recipe_table_header*        header = nullptr;
    mc_recipe_record*              records = nullptr;
    mc_recipe_unsupported_type*    unsupported = nullptr;
};

ExportState& state() {
    static ExportState s;
    return s;
}

void copy_str(char* dst, size_t cap, const char* src) {
    if (!dst || cap == 0) return;
    const size_t len = src ? std::strlen(src) : 0;
    size_t n = len;
    if (n > cap - 1u) n = cap - 1u;
    if (n != 0) std::memcpy(dst, src, n);
    dst[n] = '\0';
}

void bump_unsupported(std::vector<UnsupportedType>* list, const char* type) {
    if (!list || !type || type[0] == '\0') return;
    for (UnsupportedType& item : *list) {
        if (item.type == type) {
            ++item.count;
            return;
        }
    }
    UnsupportedType item;
    item.type = type;
    item.count = 1;
    list->push_back(item);
}

// 记录入表：同 id 后者覆盖前者（datapack 覆盖原版），避免 getRecipesFor 重复项。
void add_record(BuildContext* context, const mc_recipe_record& record) {
    if (!context || !context->records || !context->index) return;
    std::string id(record.info.id);
    const auto existing = context->index->find(id);
    if (existing != context->index->end()) {
        (*context->records)[existing->second] = record;
        return;
    }
    context->index->emplace(std::move(id), context->records->size());
    context->records->push_back(record);
}

// 把一条配方文件解析成扁平记录（原版内嵌数据与世界 datapack 共用同一解析路径）。
void emit_recipe(BuildContext* context, const char* relative_path,
                 const unsigned char* data, size_t size) {
    if (!context || !context->records || !context->unsupported) return;

    char id[MC_DP_RECIPE_ID_MAX] = {};
    if (!mc_datapack_recipe_path_to_id(relative_path, id, sizeof(id))) return;

    mc_recipe parsed{};
    char unsupported_type[MC_DP_RECIPE_TYPE_MAX] = {};
    mc::recipes::Details details;
    const int status = mc::recipes::parse(
        data, size, &parsed, unsupported_type, sizeof(unsupported_type), details);
    if (status == MC_RECIPE_PARSE_UNSUPPORTED) {
        bump_unsupported(context->unsupported, unsupported_type);
        return;
    }
    if (status != MC_RECIPE_PARSE_OK) return; // 格式错误：与旧行为一致，静默跳过

    mc_recipe_record record{};
    copy_str(record.info.id, sizeof(record.info.id), id);
    copy_str(record.info.type, sizeof(record.info.type), parsed.type);
    {
        // id 形如 "ns:path"，namespace = 冒号前部分（无冒号时整串）。
        const char* colon = std::strchr(id, ':');
        if (colon != nullptr) {
            const size_t ns_len = static_cast<size_t>(colon - id);
            const size_t copy = (ns_len < sizeof(record.info.namespace_id))
                                    ? ns_len
                                    : sizeof(record.info.namespace_id) - 1u;
            if (copy != 0) std::memcpy(record.info.namespace_id, id, copy);
            record.info.namespace_id[copy] = '\0';
        } else {
            copy_str(record.info.namespace_id, sizeof(record.info.namespace_id), id);
        }
    }
    copy_str(record.info.result, sizeof(record.info.result), parsed.result_item);
    record.info.result_count = parsed.result_count;
    record.info.ingredient_count = parsed.ingredient_count;
    record.info.supported = 1;
    record.info.reserved = 0;
    for (int slot = 0; slot < MC_DP_RECIPE_SLOTS; ++slot) {
        copy_str(record.ingredients[slot], sizeof(record.ingredients[slot]),
                 parsed.ingredients[slot]);
    }
    // Datapack replacements remove the old extra fields even when the new
    // recipe only has literal ingredients.
    if (details.empty()) context->details.erase(id);
    else context->details.insert_or_assign(id, std::move(details));
    add_record(context, record);
}

// 世界 datapack 文件访问回调（mc_datapack_visit_files 的签名）。
void export_visit(void* user, const char* relative_path,
                  const unsigned char* data, size_t size) {
    emit_recipe(static_cast<BuildContext*>(user), relative_path, data, size);
}

// 读 u32（小端）；越界/参数非法返回 false（绝不越界读）。
bool read_u32(const unsigned char* data, size_t size, size_t* cursor, uint32_t* out) {
    if (!data || !cursor || !out || *cursor > size || size - *cursor < 4u) return false;
    const uint32_t value = static_cast<uint32_t>(data[*cursor])
                         | (static_cast<uint32_t>(data[*cursor + 1]) << 8)
                         | (static_cast<uint32_t>(data[*cursor + 2]) << 16)
                         | (static_cast<uint32_t>(data[*cursor + 3]) << 24);
    *cursor += 4u;
    *out = value;
    return true;
}

// 解压内嵌原版 blob 并逐条解析进 BuildContext。
// 返回 false = 数据块损坏/格式漂移（调用方把整体装载判为失败，不静默降级成空表）。
bool load_vanilla_records(BuildContext* context) {
    const auto stage_begin = std::chrono::steady_clock::now();
    const uint64_t plain_bytes = kVanillaRecipesPlainBytes;
    if (context == nullptr || plain_bytes < 8ull || plain_bytes > (16ull * 1024ull * 1024ull)) {
        return false;
    }
    std::vector<unsigned char> plain(static_cast<size_t>(plain_bytes));
    mz_ulong out_len = static_cast<mz_ulong>(plain.size());
    const int rc = mz_uncompress(plain.data(), &out_len, kVanillaRecipesDeflate,
                                 static_cast<mz_ulong>(kVanillaRecipesDeflateBytes));
    if (rc != MZ_OK || out_len != plain.size()) return false;
    const auto stage_decompressed = std::chrono::steady_clock::now();

    uint32_t count = 0u;
    size_t cursor = 0u;
    uint32_t magic = 0u;
    if (!read_u32(plain.data(), plain.size(), &cursor, &magic)) return false;
    if (!read_u32(plain.data(), plain.size(), &cursor, &count)) return false;
    if (magic != kVanillaBlobMagic || count == 0u || count > kVanillaBlobMaxCount) return false;

    for (uint32_t i = 0; i < count; ++i) {
        uint32_t name_len = 0u;
        if (!read_u32(plain.data(), plain.size(), &cursor, &name_len)) return false;
        if (name_len == 0u || name_len > 512u || plain.size() - cursor < name_len) return false;
        const std::string name(reinterpret_cast<const char*>(plain.data()) + cursor, name_len);
        cursor += name_len;

        uint32_t json_len = 0u;
        if (!read_u32(plain.data(), plain.size(), &cursor, &json_len)) return false;
        if (json_len == 0u || json_len > (4u * 1024u * 1024u) ||
            plain.size() - cursor < json_len) {
            return false;
        }
        emit_recipe(context, name.c_str(), plain.data() + cursor, json_len);
        cursor += json_len;
    }
    if (std::getenv("MCCHAJIAN_RECIPE_TIMING") != nullptr) {
        const double decompress_ms = std::chrono::duration<double, std::milli>(
            stage_decompressed - stage_begin).count();
        const double parse_ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - stage_decompressed).count();
        std::fprintf(stderr, "[recipe] stage decompress_ms=%.2f parse_ms=%.2f\n",
                     decompress_ms, parse_ms);
    }
    // 严格：整块必须恰好消费完（尾部多余/截断都说明数据与代码格式漂移）。
    return cursor == plain.size();
}

void publish_env(const unsigned char* block, uint64_t recipe_count,
                 uint64_t unsupported_count, uint64_t bytes) {
    char table_buf[64] = {};
    char count_buf[32] = {};
    char unsupported_buf[32] = {};
    char bytes_buf[32] = {};
    std::snprintf(table_buf, sizeof(table_buf), "%llu",
                  static_cast<unsigned long long>(
                      reinterpret_cast<std::uintptr_t>(block)));
    std::snprintf(count_buf, sizeof(count_buf), "%llu",
                  static_cast<unsigned long long>(recipe_count));
    std::snprintf(unsupported_buf, sizeof(unsupported_buf), "%llu",
                  static_cast<unsigned long long>(unsupported_count));
    std::snprintf(bytes_buf, sizeof(bytes_buf), "%llu",
                  static_cast<unsigned long long>(bytes));
#ifdef _WIN32
    _putenv_s("MCCHAJIAN_RECIPE_TABLE", table_buf);
    _putenv_s("MCCHAJIAN_RECIPE_COUNT", count_buf);
    _putenv_s("MCCHAJIAN_RECIPE_UNSUPPORTED", unsupported_buf);
    _putenv_s("MCCHAJIAN_RECIPE_BYTES", bytes_buf);
#else
    setenv("MCCHAJIAN_RECIPE_TABLE", table_buf, 1);
    setenv("MCCHAJIAN_RECIPE_COUNT", count_buf, 1);
    setenv("MCCHAJIAN_RECIPE_UNSUPPORTED", unsupported_buf, 1);
    setenv("MCCHAJIAN_RECIPE_BYTES", bytes_buf, 1);
#endif
}

// 诊断/自测钩子：MCCHAJIAN_RECIPE_DUMP=<文件> 时把整块表原样落盘，供**独立 JVM**
// 进程（读不到宿主地址空间时）用同一份字节验证 Java 侧读取器。默认关闭，无 I/O。
void dump_if_requested(const unsigned char* block, uint64_t bytes) {
    const char* path = std::getenv("MCCHAJIAN_RECIPE_DUMP");
    if (path == nullptr || path[0] == '\0') return;
    std::FILE* file = std::fopen(path, "wb");
    if (file == nullptr) return;
    (void)std::fwrite(block, 1, static_cast<size_t>(bytes), file);
    (void)std::fclose(file);
}

// 由记录集合构建扁平表并发布 MCCHAJIAN_RECIPE_TABLE（原版内嵌 + 世界 datapack 共用）。
int publish_records(const std::vector<mc_recipe_record>& records,
                    const std::vector<UnsupportedType>& unsupported,
                    mc::recipes::DetailsById details) {
    const uint64_t header_bytes = sizeof(mc_recipe_table_header);
    const uint64_t record_bytes = sizeof(mc_recipe_record);
    const uint64_t record_span = static_cast<uint64_t>(records.size()) * record_bytes;
    const uint64_t unsupported_span =
        static_cast<uint64_t>(unsupported.size()) * sizeof(mc_recipe_unsupported_type);
    const uint64_t total = header_bytes + record_span + unsupported_span;
    if (total == 0 || total > (64ULL * 1024ULL * 1024ULL)) return -1; // 防御性上限

    unsigned char* block = static_cast<unsigned char*>(std::calloc(1, total));
    if (block == nullptr) return -1;

    mc_recipe_table_header* header = reinterpret_cast<mc_recipe_table_header*>(block);
    header->magic = MC_DP_RECIPE_TABLE_MAGIC;
    header->abi = MC_DP_RECIPE_TABLE_ABI;
    header->recipe_count = static_cast<uint64_t>(records.size());
    header->unsupported_count = static_cast<uint64_t>(unsupported.size());
    header->record_bytes = record_bytes;
    header->header_bytes = header_bytes;

    mc_recipe_record* block_records =
        reinterpret_cast<mc_recipe_record*>(block + header_bytes);
    if (record_span != 0) {
        std::memcpy(block_records, records.data(), static_cast<size_t>(record_span));
    }
    mc_recipe_unsupported_type* block_unsupported =
        reinterpret_cast<mc_recipe_unsupported_type*>(block + header_bytes + record_span);
    for (size_t i = 0; i < unsupported.size(); ++i) {
        copy_str(block_unsupported[i].type, sizeof(block_unsupported[i].type),
                 unsupported[i].type.c_str());
        block_unsupported[i].count = unsupported[i].count;
        block_unsupported[i].reserved = 0;
    }

    // 发布：先替换表指针，再写环境变量（单线程初始化阶段调用，无需加锁）。
    ExportState& st = state();
    try {
        mc::recipes::CookingIndex cooking({block_records, records.size()}, details);
        mc::recipes::CraftingIndex crafting({block_records, records.size()}, std::move(details));
        st.crafting = std::move(crafting);
        st.cooking = std::move(cooking);
    } catch (const std::bad_alloc&) {
        std::free(block);
        return -1;
    }
    std::free(st.block);
    st.block = block;
    st.block_bytes = total;
    st.header = header;
    st.records = block_records;
    st.unsupported = block_unsupported;
    st.loaded = true;

    publish_env(block, header->recipe_count, header->unsupported_count, total);
    dump_if_requested(block, total);
    return static_cast<int>(header->recipe_count);
}

// 第 50 轮（B3-4）：扫描 mods 目录里的模组 jar，收录 data/<ns>/recipe(s)/**.json。
// 只读中央目录里匹配配方路径的条目（ziprd 有 64MB/4096 条目安全上限，超限 jar 跳过并
// 不影响其它 jar）；同 id 后者覆盖前者（模组按文件名排序，确定性）。结果进入同一张
// C++ 配方表 → native 合成台匹配 / 熔炉族查找自动支持模组配方。
void load_mod_recipes(BuildContext* context, const char* mods_dir) {
    if (context == nullptr || mods_dir == nullptr || mods_dir[0] == '\0') return;
    std::error_code ec;
    std::filesystem::directory_iterator it(mods_dir, ec);
    if (ec) return;
    std::vector<std::filesystem::path> jars;
    for (const auto& entry : it) {
        std::error_code fec;
        if (entry.is_regular_file(fec) && entry.path().extension() == ".jar") {
            jars.push_back(entry.path());
        }
    }
    std::sort(jars.begin(), jars.end());
    for (const auto& jar : jars) {
        mc_dp_zip zip;
        std::memset(&zip, 0, sizeof(zip));
        const std::string path = jar.string();
        if (mc_dp_zip_open_file(&zip, path.c_str()) != MC_DP_ZIP_OK) {
            mc_dp_zip_close(&zip);
            continue;  // 超限/坏 zip：跳过（不阻断其它模组）
        }
        for (uint32_t i = 0; i < zip.entry_count; ++i) {
            const mc_dp_zip_entry& e = zip.entries[i];
            char id[MC_DP_RECIPE_ID_MAX] = {};
            if (!mc_datapack_recipe_path_to_id(e.name, id, sizeof(id))) continue;
            unsigned char* bytes = nullptr;
            size_t size = 0;
            if (mc_dp_zip_read_entry(&zip, &e, &bytes, &size) != MC_DP_ZIP_OK) continue;
            if (bytes != nullptr && size > 0) emit_recipe(context, e.name, bytes, size);
            if (bytes != nullptr) std::free(bytes);
        }
        mc_dp_zip_close(&zip);
    }
}

// 装载实现：**始终**装载内嵌原版 1470 条；world_dir 非空时再叠加 world/datapacks，
// mods_dir 非空时再叠加模组 jar 配方（同 id 后者覆盖前者：数据包/模组可覆盖原版，
// 不会产生重复 getRecipesFor 项）。
int recipes_load_impl(const char* world_dir, const char* mods_dir) {
    std::vector<mc_recipe_record> records;
    records.reserve(2048u);
    std::vector<UnsupportedType> unsupported;
    std::unordered_map<std::string, size_t> index;

    BuildContext context;
    context.records = &records;
    context.unsupported = &unsupported;
    context.index = &index;
    if (!load_vanilla_records(&context)) return -1;

    if (world_dir != nullptr) {
        mc_datapack_packs packs{};
        if (mc_datapack_find_packs(world_dir, &packs) < 0) return -1;
        for (uint32_t i = 0; i < packs.count; ++i) {
            char err[256] = {};
            (void)mc_datapack_visit_files(&packs.packs[i], export_visit, &context, err,
                                          sizeof(err));
        }
    }
    load_mod_recipes(&context, mods_dir);
    return publish_records(records, unsupported, std::move(context.details));
}

} // namespace

const mc::recipes::CookingIndex& mc::recipes::cooking_index() noexcept {
    return state().cooking;
}

const mc::recipes::CraftingIndex& mc::recipes::crafting_index() noexcept {
    return state().crafting;
}

int mc_datapack_recipes_load(const char* world_dir) {
    if (world_dir == nullptr) return -1;
    std::string mods;
    const char* mods_env = std::getenv("MCCHAJIAN_MODS_DIR");
    if (mods_env != nullptr) mods = mods_env;
    return recipes_load_impl(world_dir, mods.empty() ? nullptr : mods.c_str());
}

int mc_datapack_recipes_load_vanilla(void) {
    // 宿主在加载配方前已把 --mods 目录写进 MCCHAJIAN_MODS_DIR（main.cpp）：
    // 无模组启动（REL/自测）时仍 1470 条原版；重型宿主自动叠加模组 jar 配方。
    const char* mods_env = std::getenv("MCCHAJIAN_MODS_DIR");
    return recipes_load_impl(nullptr, (mods_env != nullptr && mods_env[0] != '\0') ? mods_env : nullptr);
}

int mc_datapack_recipe_count(void) {
    const ExportState& st = state();
    if (!st.loaded || st.header == nullptr) return 0;
    return static_cast<int>(st.header->recipe_count);
}

int mc_datapack_recipe_get(int index, mc_recipe_info* out) {
    const ExportState& st = state();
    if (!out || !st.loaded || index < 0 ||
        static_cast<uint64_t>(index) >= st.header->recipe_count) {
        return 0;
    }
    *out = st.records[index].info;
    return 1;
}

int mc_datapack_recipe_ingredient(int index, int slot, char* out, size_t cap) {
    const ExportState& st = state();
    if (!out || cap == 0 || !st.loaded || index < 0 || slot < 0 ||
        slot >= MC_DP_RECIPE_SLOTS ||
        static_cast<uint64_t>(index) >= st.header->recipe_count) {
        return 0;
    }
    copy_str(out, cap, st.records[index].ingredients[slot]);
    return 1;
}

int mc_datapack_recipe_unsupported_count(void) {
    const ExportState& st = state();
    if (!st.loaded || st.header == nullptr) return 0;
    return static_cast<int>(st.header->unsupported_count);
}

int mc_datapack_recipe_unsupported_get(int index, mc_recipe_unsupported_type* out) {
    const ExportState& st = state();
    if (!out || !st.loaded || index < 0 ||
        static_cast<uint64_t>(index) >= st.header->unsupported_count) {
        return 0;
    }
    *out = st.unsupported[index];
    return 1;
}

const mc_recipe_table_header* mc_datapack_recipe_table(void) {
    const ExportState& st = state();
    return st.loaded ? st.header : nullptr;
}

const mc_recipe_record* mc_datapack_recipe_records(void) {
    const ExportState& st = state();
    return st.loaded ? st.records : nullptr;
}

const mc_recipe_unsupported_type* mc_datapack_recipe_unsupported_table(void) {
    const ExportState& st = state();
    return st.loaded ? st.unsupported : nullptr;
}

uint64_t mc_datapack_recipe_table_bytes(void) {
    const ExportState& st = state();
    return st.loaded ? st.block_bytes : 0ull;
}
