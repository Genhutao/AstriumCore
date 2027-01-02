// ============================================================================
//  JVM 宿主封装实现。所有失败都通过返回值/错误串上报，不向 JNI 边界抛异常。
// ============================================================================
#include "jvm_host.h"
#include "lite.h"

#include <array>
#include <cstddef>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>   // 异常护栏：std::exception 捕获（JNI 热入口）
#include <stdexcept>   // 异常护栏测试注入：std::runtime_error
#include <string>
#include <utility>
#include <vector>

#include <atomic>
#include <cmath>
#include <cstdint>
#include <limits>
#include <map>
#include <thread>

#include "../world/block_items.h"
#include "../world/block_tags.h"
#include "../world/item_tags.h"
#include "../world/worldtime.h"
#include "../world/worldplay.h"
#include "mcchajian/registry/api.h"

#include "../world/forceload.h"

extern "C" {
int           mc_reg_runtime_registry_add(const char* registry_id, const char* entry_id);
std::uint32_t mc_reg_runtime_registry_total(void);
int mc_reg_runtime_tag_add(const char* registry_id, const char* tag_id,
                           const char* const* entries, int entry_count, int replace);
std::uint32_t mc_reg_runtime_tag_count(void);
std::uint32_t mc_reg_runtime_extra_registry_count(void);
std::uint32_t mc_reg_runtime_extend_states(uint32_t block_index, uint32_t count);
std::uint32_t mc_reg_runtime_state_count(uint32_t block_index);
}
#include "../world/experience_orbs.h"
#include "../world/projectiles.h"
#include "../world/mob_identity.h"
#include "../world/skeleton.h"
#include "../world/mob_worlds.h"
#include "../world/villager.h"
#include "../world/wither.h"
#include "../world/blast_exposure.h"
#include "../world/blast_trace.h"
#include "mcchajian/registry/state.h"
#include "../world/mob_head.h"
#include "../world/creeper.h"
#include "../world/end_battle.h"
#include "../world/mob_types.h"
#include "../world/mobs.h"       // /summon -> native 生物子系统（mc_mobs_summon）
#include "tick_control.h"          // /tick：冻结/单步/冲刺/目标速率
#include "../world/worldsave.h"  // P0：World.save() -> 脏区块落盘（mc_world_dirty_flush）
#include "../world/sky_exposure.h"
#include "../world/worldgen.h"   // /fillbiome：群系 key -> 线缆 biome id
#include "../bridge/biome_overrides.h" // /fillbiome：群系覆盖 + 区块重发 + biomes.dat
#include "../world/light.h"   // P1-12：worldLightAt 的逐区块 BFS 光照（mc_light_*）
#include "../world/packet_light_cache.h"
#include "../../gen/light_data.gen.h"
#include "../bridge/chunk_extras.h"
#include "../world/end_gateway.h"
#include "../world/blaze_spawner.h"
#include "../world/beacon.h"
#include "../world/nether_portal.h"
#include "structure_starts.h"
#include "../net/play_chunk_scope.h"
#include "../net/chunk_packet.h"
#include "../net/acceptor.h"
#include "../bridge/itemdrop_dimension.h"
#include "../net/dimension_bridge.h"  // B2：/execute in ... run tp → 维度切换请求
#include "../net/play_state.h"  // P0：World.save() 落盘期间持 store 写锁
#include "attrs.h" // P1-12：mc_attrs_biome / mc_attrs_biome_name（群系数据）
#include "command_blocks.h"
#include "../net/natural_break.h"
#include "store.h" // P1-12：mc_store_has_chunk / mc_store_chunk_bounds（光照/群系数据源）
#include "../net/tile_inventory.h"
#include "../datapack/crafting_index.h"
#include <bit>
#include "../world/furnace_rules.h"
#include "../bridge/blockentity.h" // round 134：mc_be_data_snbt（/data get block）
#include "mcchajian/bridge/natives.h"
#include "mcchajian/registry/state.h"
#include "shadowmem.h"
#include "shadowdispatch.h"

#if defined(_WIN32)
#include <windows.h>
#endif

// jvm.dll 位于 <JDK>\bin\server，通常不在 PATH 上。用动态加载避免进程启动即
// 因找不到 jvm.dll 而失败（0xC0000135），并在 create() 里显式定位并加载。

// ---------------------------------------------------------------------------
//  伤害事件生产者（EV_ENTITY_DAMAGE，type 7）的 Java 侧配合入口
//
//  native 网络层在 tick 线程用 mc_combat_attack 结算"真实客户端攻击实体"后推事件；
//  Java dispatch 后若被插件取消，需要把 C++ 结算**回滚**（血量/死亡位/无敌帧/计数）。
//  为了从网络 entity_id 找到 Java McPlayer 的实体池槽，这里维护一张绑定表：
//    · McPlayer 构造时（Java）经 JNI playerBindSlot(entityId, poolSlot) 登记；
//    · McPlayer.remove() 时（Java）以 poolSlot=-1 解绑；
//    · tick 线程（acceptor 的 combat_net_tick）经 mc_host_player_pool_slot() 读取。
//  连接线程登记 / tick 线程读取 → 普通互斥表（低频、非热路径）。
// ---------------------------------------------------------------------------
static std::mutex g_player_slot_mutex;
static std::map<int, int> g_player_slots;  // 网络 entity_id → Java 侧实体池槽

// 供 acceptor（连接线程攻击排队 → tick 线程结算）与 JNI 回滚入口共用。
// 返回 -1 = 未绑定/未知（绝不猜槽号）。
int mc_host_player_pool_slot(int entity_id) {
    if (entity_id <= 0) {
        return -1;
    }
    std::lock_guard<std::mutex> guard(g_player_slot_mutex);
    const auto it = g_player_slots.find(entity_id);
    return (it == g_player_slots.end()) ? -1 : it->second;
}

// C++ 战斗侧车的取消回滚原语（定义在 native/src/bridge/combat.cpp，C 链接）。
extern "C" int mc_combat_restore_health(int slot, double health, int was_killed);

// bridge（mcchajian_bridge.dll）的 host→bridge 注入点：把"网络 entity_id → Java
// McPlayer 实体池槽"的查询函数交给网络层的攻击结算（acceptor.cpp 的 combat_net_tick）。
// 方向只能 host → bridge（bridge 不能反向链接 host 符号），定义在 native/src/net/acceptor.cpp。
extern "C" void mc_bridge_set_host_player_slot_provider(int (*fn)(int entity_id));

namespace mcchajian::host {
namespace {
std::atomic<bool> g_shutdown_requested{false};
}

bool shutdown_requested() noexcept {
    return g_shutdown_requested.load(std::memory_order_relaxed);
}

namespace {

#if defined(_WIN32)
bool file_exists(const std::string& path) {
    const DWORD attrs = ::GetFileAttributesA(path.c_str());
    return attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_DIRECTORY) == 0;
}

// 依次用 JAVA_HOME、PATH 上的 java.exe 推导 jvm.dll 所在目录。
bool locate_jvm_dir(std::string& dir_out) {
    char buffer[4096] = {};
    const DWORD len = ::GetEnvironmentVariableA("JAVA_HOME", buffer, static_cast<DWORD>(sizeof(buffer)));
    if (len > 0 && static_cast<std::size_t>(len) < sizeof(buffer)) {
        std::string home(buffer, static_cast<std::size_t>(len));
        while (!home.empty() && (home.back() == '\\' || home.back() == '/')) {
            home.pop_back();
        }
        const char* const rels[] = {"\\bin\\server", "\\jre\\bin\\server", "\\bin\\client"};
        for (const char* rel : rels) {
            const std::string candidate = home + rel;
            if (file_exists(candidate + "\\jvm.dll")) {
                dir_out = candidate;
                return true;
            }
        }
    }

    char found[4096] = {};
    char* file_part = nullptr;
    const DWORD n = ::SearchPathA(nullptr, "java.exe", nullptr,
                                  static_cast<DWORD>(sizeof(found)), found, &file_part);
    if (n > 0 && static_cast<std::size_t>(n) < sizeof(found)) {
        const std::string exe(found);
        const std::size_t slash = exe.find_last_of("\\/");
        if (slash != std::string::npos) {
            const std::string bin = exe.substr(0, slash);
            const std::string server = bin + "\\server";
            if (file_exists(server + "\\jvm.dll")) {
                dir_out = server;
                return true;
            }
            const std::string client = bin + "\\client";
            if (file_exists(client + "\\jvm.dll")) {
                dir_out = client;
                return true;
            }
        }
    }
    return false;
}
#endif

// ============================================================================
//  AppCDS（Application Class Data Sharing）：路径 / stat / 元数据 / 归档校验
//
//  背景（实测结论，详见 native/src/host/jvm_host.h 顶部注释）：
//   * HotSpot 的 CDS 只归档 JAR/module 里的类；目录 classpath 里的类会被跳过，
//     且 dynamic dump 遇到**已被使用**的非空目录会直接失败
//     （"Cannot have non-empty directory in paths"）。
//   * 因此构建期把 java/rt/build/classes、java/demo/build/classes 各打成一个
//     jar（rt.jar / demo.jar），用 jar 布局生成 dynamic 归档（app.jsa）。
//   * 运行期只有"归档存在且头部合法 + meta 与当前 cwd/classpath/依赖快照一致 +
//     java 源码不比归档旧"全部成立时才切换到 jar 布局 + 归档；否则回退目录
//     classpath（与无 CDS 逐字一致），并给出明确的 stderr 说明。
// ============================================================================
#if defined(_WIN32)
namespace {

constexpr const char* kCdsMetaHeader = "mcchajian-cds-meta 1";
// JSA 文件头 magic 的高 3 字节（低字节随归档种类/版本变化，实测 0xA8/0xA2）。
constexpr std::uint64_t kCdsArchiveMagicPrefix = 0xF00BAB00ull;
// 小于该尺寸的归档必然损坏（正常归档 >= 1 MB）。
constexpr std::uint64_t kCdsMinArchiveBytes = 4096ull;

struct CdsFileStat {
    bool exists = false;
    std::uint64_t size = 0;
    std::uint64_t mtime = 0;   // FILETIME（100ns since 1601 UTC）
};

struct CdsEntryStat {
    std::string path;
    CdsFileStat stat;
};

struct CdsMeta {
    std::string cwd;
    std::string cp;
    std::string jdk;
    std::uint64_t rt_time = 0;        // java/rt/build/classes 目录创建时间
    std::uint64_t demo_time = 0;      // java/demo/build/classes 目录创建时间
    std::uint64_t genapi_time = 0;    // tools/codegen/gen-api-classes 目录创建时间
    std::uint64_t src_count = 0;      // 归档时的 .java 文件数（清单行：src=）
    std::uint64_t genc_count = 0;     // 归档时的生成类 .class 文件数（清单行：genc=）
    CdsFileStat archive;              // app.jsa 的 size/mtime（dump 成功时记录）
    std::vector<CdsEntryStat> entries;
};

struct CdsPaths {
    bool ok = false;
    std::string exe_dir;
    std::string repo_root;
    std::string cds_dir;
    std::string archive;
    std::string meta;
    std::string rt_jar;
    std::string demo_jar;
    std::string rt_classes;
    std::string demo_classes;
    std::string genapi_classes;
    std::string rt_src;
    std::string demo_src;
};

std::uint64_t filetime_ticks(const FILETIME& ft) noexcept {
    return (static_cast<std::uint64_t>(ft.dwHighDateTime) << 32) |
           static_cast<std::uint64_t>(ft.dwLowDateTime);
}

bool stat_file(const std::string& path, CdsFileStat& out) noexcept {
    out = CdsFileStat{};
    WIN32_FILE_ATTRIBUTE_DATA data{};
    if (::GetFileAttributesExA(path.c_str(), GetFileExInfoStandard, &data) == 0) {
        return false;
    }
    if ((data.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
        return false;
    }
    out.exists = true;
    out.size = (static_cast<std::uint64_t>(data.nFileSizeHigh) << 32) |
               static_cast<std::uint64_t>(data.nFileSizeLow);
    out.mtime = filetime_ticks(data.ftLastWriteTime);
    return true;
}

// 目录存在性 + 创建时间（build-*-rt 用"整目录 rename 换入"，因此创建时间 =
// 该次构建时间；用它判断 java class 是否比源码新）。
bool stat_dir_ctime(const std::string& path, std::uint64_t& ctime_out) noexcept {
    WIN32_FILE_ATTRIBUTE_DATA data{};
    if (::GetFileAttributesExA(path.c_str(), GetFileExInfoStandard, &data) == 0) {
        return false;
    }
    if ((data.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) == 0) {
        return false;
    }
    ctime_out = filetime_ticks(data.ftCreationTime);
    return true;
}

std::string module_dir() {
    char buf[4096] = {};
    const DWORD n = ::GetModuleFileNameA(nullptr, buf, static_cast<DWORD>(sizeof(buf)));
    if (n == 0 || static_cast<std::size_t>(n) >= sizeof(buf)) {
        return std::string();
    }
    std::string path(buf, static_cast<std::size_t>(n));
    const std::size_t slash = path.find_last_of("\\/");
    if (slash == std::string::npos) {
        return std::string();
    }
    return path.substr(0, slash);
}

std::string full_path(const std::string& path) {
    char buf[4096] = {};
    const DWORD n = ::GetFullPathNameA(path.c_str(), static_cast<DWORD>(sizeof(buf)), buf, nullptr);
    if (n == 0 || static_cast<std::size_t>(n) >= sizeof(buf)) {
        return path;
    }
    return std::string(buf, static_cast<std::size_t>(n));
}

std::string leaf_name(const std::string& path) {
    const std::size_t slash = path.find_last_of("\\/");
    return (slash == std::string::npos) ? path : path.substr(slash + 1);
}

std::string current_dir() {
    char buf[4096] = {};
    const DWORD n = ::GetCurrentDirectoryA(static_cast<DWORD>(sizeof(buf)), buf);
    if (n == 0 || static_cast<std::size_t>(n) >= sizeof(buf)) {
        return std::string();
    }
    return std::string(buf, static_cast<std::size_t>(n));
}

bool ci_equal(const std::string& a, const std::string& b) noexcept {
    return a.size() == b.size() && ::_stricmp(a.c_str(), b.c_str()) == 0;
}

void normalize_win_separators(std::string& path) noexcept {
    for (char& ch : path) {
        if (ch == '/') {
            ch = '\\';
        }
    }
}

std::string env_or_empty(const char* name) {
    const char* value = std::getenv(name);
    return (value != nullptr) ? std::string(value) : std::string();
}

// 递归求目录下最新 .java 的 mtime（编译产物一定不比源码旧才算"归档未过期"）。
// 注意：本仓库的 gen-registry / gen-api 会**用相同内容重写**源文件（mtime 变化、
// 内容不变），因此内容是否变化必须用下面的 FNV 指纹判定，不能只看 mtime。

// 文件条目：rel = 相对仓库根（或生成类根）的路径（'\\' 分隔），abs = 绝对路径。
struct CdsFileEntry {
    std::string rel;
    std::string abs;
    std::uint64_t size = 0;
    std::uint64_t mtime = 0;
};

bool walk_files(const std::string& root, const std::string& rel_prefix,
                const char* extension, std::vector<CdsFileEntry>& out) {
    std::string pattern = root;
    pattern += "\\*";
    WIN32_FIND_DATAA data{};
    HANDLE find = ::FindFirstFileA(pattern.c_str(), &data);
    if (find == INVALID_HANDLE_VALUE) {
        return false;
    }
    bool ok = true;
    do {
        const std::string name(data.cFileName);
        if (name == "." || name == "..") {
            continue;
        }
        const std::string abs = root + "\\" + name;
        const std::string rel = rel_prefix.empty() ? name : (rel_prefix + "\\" + name);
        if ((data.dwFileAttributes & FILE_ATTRIBUTE_DIRECTORY) != 0) {
            if (!walk_files(abs, rel, extension, out)) {
                ok = false;
                break;
            }
            continue;
        }
        if (extension != nullptr) {
            const std::string suffix(extension);
            if (name.size() < suffix.size() ||
                ::_stricmp(name.c_str() + (name.size() - suffix.size()), suffix.c_str()) != 0) {
                continue;
            }
        }
        CdsFileEntry entry;
        entry.rel = rel;
        entry.abs = abs;
        entry.size = (static_cast<std::uint64_t>(data.nFileSizeHigh) << 32) |
                     static_cast<std::uint64_t>(data.nFileSizeLow);
        entry.mtime = filetime_ticks(data.ftLastWriteTime);
        out.push_back(entry);
    } while (::FindNextFileA(find, &data) != 0);
    const DWORD err = ::GetLastError();
    ::FindClose(find);
    if (!ok) {
        return false;
    }
    return err == ERROR_NO_MORE_FILES;
}

std::uint64_t fnv1a64_update(std::uint64_t hash, const unsigned char* data,
                             std::size_t size) noexcept {
    for (std::size_t i = 0; i < size; ++i) {
        hash ^= static_cast<std::uint64_t>(data[i]);
        hash *= 1099511628211ull;
    }
    return hash;
}

bool hash_file_64(const std::string& path, std::uint64_t& hash_out,
                  std::uint64_t& size_out) {
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (file == nullptr) {
        return false;
    }
    std::uint64_t hash = 1469598103934665603ull;
    std::uint64_t total = 0;
    unsigned char buf[65536];
    std::size_t got = 0;
    while ((got = std::fread(buf, 1, sizeof(buf), file)) > 0) {
        hash = fnv1a64_update(hash, buf, got);
        total += got;
    }
    const bool ok = std::ferror(file) == 0;
    std::fclose(file);
    if (!ok) {
        return false;
    }
    hash_out = hash;
    size_out = total;
    return true;
}

std::string hex64(std::uint64_t value) {
    char buf[32] = {};
    std::snprintf(buf, sizeof(buf), "%016llx", static_cast<unsigned long long>(value));
    return std::string(buf);
}

bool parse_hex64(const char* text, std::size_t size, std::uint64_t& value) noexcept {
    if (size != 16) {
        return false;
    }
    std::uint64_t parsed = 0;
    for (std::size_t i = 0; i < size; ++i) {
        const char c = text[i];
        std::uint64_t digit = 0;
        if (c >= '0' && c <= '9') {
            digit = static_cast<std::uint64_t>(c - '0');
        } else if (c >= 'a' && c <= 'f') {
            digit = static_cast<std::uint64_t>(c - 'a' + 10);
        } else {
            return false;
        }
        parsed = (parsed << 4) | digit;
    }
    value = parsed;
    return true;
}

// java/rt/src + java/demo/src 的 .java 文件清单（rel 形如 java\\rt\\src\\....java）。
bool collect_source_files(const CdsPaths& paths, std::vector<CdsFileEntry>& out) {
    out.clear();
    if (!walk_files(paths.rt_src, "java\\rt\\src", ".java", out)) {
        return false;
    }
    if (!walk_files(paths.demo_src, "java\\demo\\src", ".java", out)) {
        return false;
    }
    return true;
}

bool collect_genapi_files(const CdsPaths& paths, std::vector<CdsFileEntry>& out) {
    out.clear();
    return walk_files(paths.genapi_classes, "", ".class", out);
}

bool read_all_text(const std::string& path, std::string& out) {
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (file == nullptr) {
        return false;
    }
    out.clear();
    char buf[8192];
    std::size_t got = 0;
    while ((got = std::fread(buf, 1, sizeof(buf), file)) > 0) {
        out.append(buf, got);
    }
    const bool ok = std::ferror(file) == 0;
    std::fclose(file);
    return ok;
}

bool write_text_atomic(const std::string& path, const std::string& content) {
    const std::string tmp = path + ".tmp-write-" +
                            std::to_string(static_cast<unsigned long>(::GetCurrentProcessId()));
    std::FILE* file = std::fopen(tmp.c_str(), "wb");
    if (file == nullptr) {
        return false;
    }
    bool ok = std::fwrite(content.data(), 1, content.size(), file) == content.size();
    ok = (std::fclose(file) == 0) && ok;
    if (!ok) {
        std::remove(tmp.c_str());
        return false;
    }
    if (::MoveFileExA(tmp.c_str(), path.c_str(),
                      MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH) == 0) {
        std::remove(tmp.c_str());
        return false;
    }
    return true;
}

// JSA 头 4 字节为 little-endian magic；高 3 字节固定（低字节随版本变化）。
bool archive_header_ok(const std::string& path) {
    std::FILE* file = std::fopen(path.c_str(), "rb");
    if (file == nullptr) {
        return false;
    }
    unsigned char bytes[4] = {};
    const std::size_t got = std::fread(bytes, 1, sizeof(bytes), file);
    std::fclose(file);
    if (got != sizeof(bytes)) {
        return false;
    }
    std::uint64_t magic = 0;
    for (int i = 3; i >= 0; --i) {
        magic = (magic << 8) | static_cast<std::uint64_t>(bytes[i]);
    }
    return (magic & 0xFFFFFF00ull) == kCdsArchiveMagicPrefix;
}

CdsPaths resolve_cds_paths() {
    CdsPaths paths;
    const std::string dir = module_dir();
    if (dir.empty()) {
        return paths;
    }
    paths.exe_dir = full_path(dir);
    paths.repo_root = full_path(paths.exe_dir + "\\..\\..\\..");
    const std::string dir_env = env_or_empty("MCCHAJIAN_CDS_DIR");
    if (!dir_env.empty()) {
        paths.cds_dir = full_path(dir_env);
    } else {
        paths.cds_dir = full_path(paths.exe_dir + "\\..\\cds\\" + leaf_name(paths.exe_dir));
    }
    paths.archive = paths.cds_dir + "\\app.jsa";
    paths.meta = paths.cds_dir + "\\app.meta";
    paths.rt_jar = paths.cds_dir + "\\rt.jar";
    paths.demo_jar = paths.cds_dir + "\\demo.jar";
    paths.rt_classes = paths.repo_root + "\\java\\rt\\build\\classes";
    paths.demo_classes = paths.repo_root + "\\java\\demo\\build\\classes";
    paths.genapi_classes = paths.repo_root + "\\tools\\codegen\\gen-api-classes";
    paths.rt_src = paths.repo_root + "\\java\\rt\\src";
    paths.demo_src = paths.repo_root + "\\java\\demo\\src";
    paths.ok = true;
    return paths;
}

std::vector<std::string> split_classpath(const std::string& cp) {
    std::vector<std::string> entries;
    std::size_t start = 0;
    while (start <= cp.size()) {
        const std::size_t semi = cp.find(';', start);
        const std::string part = cp.substr(
            start, (semi == std::string::npos) ? std::string::npos : semi - start);
        if (!part.empty()) {
            entries.push_back(part);
        }
        if (semi == std::string::npos) {
            break;
        }
        start = semi + 1;
    }
    return entries;
}

bool parse_u64(const std::string& text, std::uint64_t& value) noexcept {
    if (text.empty()) {
        return false;
    }
    char* end = nullptr;
    const unsigned long long parsed = std::strtoull(text.c_str(), &end, 10);
    if (end == nullptr || *end != '\0') {
        return false;
    }
    value = static_cast<std::uint64_t>(parsed);
    return true;
}

bool parse_meta(const std::string& text, CdsMeta& meta) {
    meta = CdsMeta{};
    bool header_seen = false;
    std::size_t pos = 0;
    while (pos < text.size()) {
        const std::size_t nl = text.find('\n', pos);
        std::string line = text.substr(
            pos, (nl == std::string::npos) ? std::string::npos : nl - pos);
        pos = (nl == std::string::npos) ? text.size() : nl + 1;
        if (!line.empty() && line.back() == '\r') {
            line.pop_back();
        }
        if (line.empty()) {
            continue;
        }
        if (!header_seen) {
            if (line != kCdsMetaHeader) {
                return false;
            }
            header_seen = true;
            continue;
        }
        const std::size_t eq = line.find('=');
        if (eq == std::string::npos) {
            return false;
        }
        const std::string key = line.substr(0, eq);
        const std::string value = line.substr(eq + 1);
        if (key == "cwd") {
            meta.cwd = value;
        } else if (key == "cp") {
            meta.cp = value;
        } else if (key == "jdk") {
            meta.jdk = value;
        } else if (key == "rt_time") {
            if (!parse_u64(value, meta.rt_time)) { return false; }
        } else if (key == "demo_time") {
            if (!parse_u64(value, meta.demo_time)) { return false; }
        } else if (key == "genapi_time") {
            if (!parse_u64(value, meta.genapi_time)) { return false; }
        } else if (key == "src_count") {
            if (!parse_u64(value, meta.src_count)) { return false; }
        } else if (key == "genc_count") {
            if (!parse_u64(value, meta.genc_count)) { return false; }
        } else if (key == "archive") {
            const std::size_t bar = value.find('|');
            if (bar == std::string::npos) { return false; }
            if (!parse_u64(value.substr(0, bar), meta.archive.size)) { return false; }
            if (!parse_u64(value.substr(bar + 1), meta.archive.mtime)) { return false; }
            meta.archive.exists = true;
        } else if (key == "entry") {
            const std::size_t bar2 = value.find_last_of('|');
            if (bar2 == std::string::npos || bar2 == 0) { return false; }
            const std::size_t bar1 = value.find_last_of('|', bar2 - 1);
            if (bar1 == std::string::npos) { return false; }
            CdsEntryStat entry;
            entry.path = value.substr(0, bar1);
            if (!parse_u64(value.substr(bar1 + 1, bar2 - bar1 - 1), entry.stat.size)) {
                return false;
            }
            if (!parse_u64(value.substr(bar2 + 1), entry.stat.mtime)) {
                return false;
            }
            entry.stat.exists = true;
            meta.entries.push_back(entry);
        }
        // 未知键忽略（向前兼容）
    }
    return header_seen && !meta.cp.empty() && !meta.cwd.empty() &&
           meta.rt_time != 0 && meta.demo_time != 0 && meta.genapi_time != 0 &&
           meta.src_count != 0 && meta.genc_count != 0 &&
           meta.archive.exists && !meta.entries.empty();
}

std::string meta_entry_line(const std::string& path, const CdsFileStat& stat) {
    std::string line = "entry=";
    line += path;
    line += '|';
    line += std::to_string(stat.size);
    line += '|';
    line += std::to_string(stat.mtime);
    line += '\n';
    return line;
}

std::string build_meta_text(const CdsPaths& paths, const std::string& cwd,
                            const std::string& cp, const std::string& jdk,
                            std::uint64_t rt_time, std::uint64_t demo_time,
                            std::uint64_t genapi_time,
                            const std::vector<std::string>& entries) {
    std::string out = kCdsMetaHeader;
    out += '\n';
    out += "cwd=" + cwd + '\n';
    out += "cp=" + cp + '\n';
    out += "jdk=" + jdk + '\n';
    out += "rt_time=" + std::to_string(rt_time) + '\n';
    out += "demo_time=" + std::to_string(demo_time) + '\n';
    out += "genapi_time=" + std::to_string(genapi_time) + '\n';

    // 源码内容清单（gen-registry/gen-api 会用相同内容重写文件，mtime 会变；
    // 运行期只有"文件比 class 目录新"时才用这份指纹确认内容未变 → 归档仍有效）。
    std::vector<CdsFileEntry> sources;
    if (!collect_source_files(paths, sources)) {
        return std::string();
    }
    out += "src_count=" + std::to_string(sources.size()) + '\n';
    for (const CdsFileEntry& source : sources) {
        std::uint64_t hash = 0;
        std::uint64_t size = 0;
        if (!hash_file_64(source.abs, hash, size)) {
            return std::string();
        }
        out += "src=" + source.rel + "|" + std::to_string(size) + "|" + hex64(hash) + '\n';
    }

    std::vector<CdsFileEntry> gen_classes;
    if (!collect_genapi_files(paths, gen_classes)) {
        return std::string();
    }
    out += "genc_count=" + std::to_string(gen_classes.size()) + '\n';
    for (const CdsFileEntry& gen : gen_classes) {
        std::uint64_t hash = 0;
        std::uint64_t size = 0;
        if (!hash_file_64(gen.abs, hash, size)) {
            return std::string();
        }
        out += "genc=" + gen.rel + "|" + std::to_string(size) + "|" + hex64(hash) + '\n';
    }

    for (const std::string& entry : entries) {
        CdsFileStat stat;
        (void)stat_file(entry, stat);
        if (stat.exists) {
            out += meta_entry_line(entry, stat);
        }
    }
    return out;
}

// 在 meta 文本里查找 "<key><rel>|<size>|<hex64>" 并校验当前文件内容。
bool verify_recorded_file(const std::string& meta_text, const char* key,
                          const CdsFileEntry& file, std::string& reason) {
    const std::string needle = std::string(key) + file.rel + "|";
    const std::size_t pos = meta_text.find(needle);
    if (pos == std::string::npos) {
        reason = "file not in archive manifest: " + file.rel;
        return false;
    }
    const std::size_t size_begin = pos + needle.size();
    const std::size_t bar = meta_text.find('|', size_begin);
    const std::size_t nl = meta_text.find('\n', size_begin);
    if (bar == std::string::npos || nl == std::string::npos || bar > nl) {
        reason = "archive manifest entry invalid: " + file.rel;
        return false;
    }
    std::uint64_t recorded_size = 0;
    if (!parse_u64(meta_text.substr(size_begin, bar - size_begin), recorded_size)) {
        reason = "archive manifest size invalid: " + file.rel;
        return false;
    }
    std::uint64_t recorded_hash = 0;
    const std::size_t hash_begin = bar + 1;
    if (nl - hash_begin != 16 ||
        !parse_hex64(meta_text.c_str() + hash_begin, 16, recorded_hash)) {
        reason = "archive manifest hash invalid: " + file.rel;
        return false;
    }
    if (recorded_size != file.size) {
        reason = "file size changed: " + file.rel;
        return false;
    }
    std::uint64_t hash = 0;
    std::uint64_t size = 0;
    if (!hash_file_64(file.abs, hash, size) || size != file.size) {
        reason = "cannot hash file: " + file.rel;
        return false;
    }
    if (hash != recorded_hash) {
        reason = "file content changed: " + file.rel;
        return false;
    }
    return true;
}

// 源码是否与归档时一致：mtime 更新的文件用内容指纹确认（相同内容的重写不算变化）。
bool sources_match_meta(const CdsPaths& paths, const CdsMeta& meta,
                        const std::string& meta_text, std::string& reason) {
    std::vector<CdsFileEntry> sources;
    if (!collect_source_files(paths, sources)) {
        reason = "cannot scan java sources (" + paths.rt_src + ")";
        return false;
    }
    if (sources.size() != meta.src_count) {
        reason = "java source file set changed since archive build";
        return false;
    }
    const std::string demo_prefix = "java\\demo\\src\\";
    for (const CdsFileEntry& source : sources) {
        const bool is_demo = source.rel.compare(0, demo_prefix.size(), demo_prefix) == 0;
        const std::uint64_t built_time = is_demo ? meta.demo_time : meta.rt_time;
        if (source.mtime <= built_time) {
            continue;
        }
        if (!verify_recorded_file(meta_text, "src=", source, reason)) {
            return false;
        }
    }
    return true;
}

// 生成类（tools/codegen/gen-api-classes）是否与归档时一致。
bool genapi_matches_meta(const CdsPaths& paths, const CdsMeta& meta,
                         const std::string& meta_text, std::string& reason) {
    std::uint64_t genapi_time = 0;
    const bool same_generation = stat_dir_ctime(paths.genapi_classes, genapi_time) &&
                                 genapi_time == meta.genapi_time;
    std::vector<CdsFileEntry> gen_classes;
    if (!collect_genapi_files(paths, gen_classes)) {
        reason = "cannot scan generated api classes (" + paths.genapi_classes + ")";
        return false;
    }
    if (gen_classes.size() != meta.genc_count) {
        reason = "generated api class set changed since archive build";
        return false;
    }
    for (const CdsFileEntry& gen : gen_classes) {
        // An edit to a class inside the directory doesn't change its creation time.
        if (same_generation && gen.mtime <= meta.rt_time) {
            continue;
        }
        if (!verify_recorded_file(meta_text, "genc=", gen, reason)) {
            return false;
        }
    }
    return true;
}

// dump 前置检查用：当前源码/生成类是否与上一份归档清单内容一致（mtime 变动但内容相同
// 的重写——例如 gen-registry -Verify——不应阻止重新 dump）。

bool same_file_stat(const CdsFileStat& a, const CdsFileStat& b) noexcept {
    if (a.exists != b.exists) {
        return false;
    }
    if (!a.exists) {
        return true;
    }
    return a.size == b.size && a.mtime == b.mtime;
}

// 正常模式完整校验：任一条件不满足都回退（reason 说明具体原因）。
bool cds_assets_usable(const CdsPaths& paths, const std::string& base_classpath,
                       const std::string& runtime_classpath, std::string& final_cp,
                       std::string& reason) {
    final_cp.clear();
    std::uint64_t rt_time = 0;
    std::uint64_t demo_time = 0;
    if (!stat_dir_ctime(paths.rt_classes, rt_time)) {
        reason = "class dir missing (" + paths.rt_classes + ")";
        return false;
    }
    if (!stat_dir_ctime(paths.demo_classes, demo_time)) {
        reason = "class dir missing (" + paths.demo_classes + ")";
        return false;
    }

    CdsFileStat archive_stat;
    if (!stat_file(paths.archive, archive_stat) || !archive_stat.exists) {
        reason = "archive missing (" + paths.archive + ")";
        return false;
    }
    if (archive_stat.size < kCdsMinArchiveBytes) {
        reason = "archive too small (corrupt?)";
        return false;
    }
    if (!archive_header_ok(paths.archive)) {
        reason = "archive header invalid (corrupt)";
        return false;
    }

    std::string meta_text;
    if (!read_all_text(paths.meta, meta_text)) {
        reason = "metadata missing (" + paths.meta + ")";
        return false;
    }
    CdsMeta meta;
    if (!parse_meta(meta_text, meta)) {
        reason = "metadata invalid";
        return false;
    }
    // 归档 size/mtime 必须与 dump 成功时记录的一致：能发现截断/覆盖等损坏，
    // 无需在启动路径上重放 JVM 的完整归档校验。
    if (!same_file_stat(archive_stat, meta.archive)) {
        reason = "archive modified since archive build (corrupt?)";
        return false;
    }
    if (!ci_equal(current_dir(), meta.cwd)) {
        reason = "cwd changed since archive build";
        return false;
    }
    if (runtime_classpath.size() <= base_classpath.size() ||
        runtime_classpath.compare(0, base_classpath.size(), base_classpath) != 0) {
        reason = "base classpath prefix mismatch";
        return false;
    }
    std::string jar_cp = paths.rt_jar + ";" + paths.demo_jar +
                         runtime_classpath.substr(base_classpath.size());
    normalize_win_separators(jar_cp);
    std::string recorded_cp = meta.cp;
    normalize_win_separators(recorded_cp);
    if (jar_cp != recorded_cp) {
        reason = "classpath changed since archive build";
        return false;
    }
    const std::vector<std::string> entries = split_classpath(jar_cp);
    if (entries.size() != meta.entries.size()) {
        reason = "classpath entry count changed since archive build";
        return false;
    }
    for (std::size_t i = 0; i < entries.size(); ++i) {
        normalize_win_separators(meta.entries[i].path);
        if (entries[i] != meta.entries[i].path) {
            reason = "classpath item changed: " + entries[i];
            return false;
        }
        CdsFileStat stat;
        (void)stat_file(entries[i], stat);
        if (!same_file_stat(stat, meta.entries[i].stat)) {
            reason = "classpath item modified: " + entries[i];
            return false;
        }
    }

    // 构建目录换入后，旧 JAR 与当前 Java 类可能不再一致。
    if (rt_time != meta.rt_time || demo_time != meta.demo_time) {
        reason = "java class directories rebuilt since archive build";
        return false;
    }
    // 常规启动只查源码和生成类的文件元数据。文件被原样重写时，再比较内容指纹。
    std::string content_reason;
    if (!sources_match_meta(paths, meta, meta_text, content_reason)) {
        reason = content_reason;
        return false;
    }
    if (!genapi_matches_meta(paths, meta, meta_text, content_reason)) {
        reason = content_reason;
        return false;
    }
    std::string jvm_dir;
    if (!meta.jdk.empty() && locate_jvm_dir(jvm_dir)) {
        normalize_win_separators(jvm_dir);
        normalize_win_separators(meta.jdk);
        if (!ci_equal(jvm_dir, meta.jdk)) {
            reason = "JDK changed since archive build";
            return false;
        }
    }
    // HotSpot validates the archived classpath spelling. Reuse it after validating
    // that the current paths and the archived paths resolve to the same entries.
    final_cp = std::move(meta.cp);
    return true;
}

} // namespace
#endif // _WIN32

#if defined(_WIN32)
using CreateJavaVmFn = jint(JNICALL*)(JavaVM**, void**, void*);
#endif

// 把函数指针转成 RegisterNatives 需要的 void*。
// 用 memcpy 而非 reinterpret_cast，避免 MSVC /W4 的 C4191 不安全转换告警。
template <typename Fn>
void* to_jni_fn(Fn fn) noexcept {
    static_assert(sizeof(Fn) == sizeof(void*), "function pointer must fit in void*");
    void* raw = nullptr;
    std::memcpy(&raw, &fn, sizeof(raw));
    return raw;
}

// ---------------------------------------------------------------------------
//  JNI 异常护栏（审计 §5.2 / 判据 3）
//
//  铁律（仓库自述，bridge/jni_exports.cpp 同款）：任何 C++ 异常都不得越过 JNI 边界
//  （未定义行为）。jvm_host 的 mc_jni_* 热入口原先 catch 计数 = 0 ——
//  std::vector::resize / std::string / 日志格式化等抛出的异常会穿过 JNI（UB）或撞上
//  std::terminate。这里统一护栏：
//    捕获 → 明确记录（入口名 + what + 累计次数，stderr）→ ThrowNew
//    java/lang/IllegalStateException（Java 侧明确失败，不静默吞掉）；若 ThrowNew
//    自身失败（类缺失/无堆）则返回调用方给出的 fallback，但日志已记录。
//  性能：零成本异常模型 —— 正常路径上 try/catch 不产生任何指令（只有展开表信息）。
// ---------------------------------------------------------------------------
std::atomic<unsigned long long> g_jni_cpp_exceptions{0};

// 测试注入：`MCCHAJIAN_TEST_INJECT_JNI_EXCEPTION=1` 时，从 worldtimeSetDayTime（冷路径，
// /time 命令触发）抛 std::runtime_error —— 验证 JNI 护栏：宿主不崩、日志明确、异常被
// 转成 Java IllegalStateException（不越过 JNI 边界）。默认关闭（静态缓存一次读）。
bool jni_test_exception_injected() {
    static const bool enabled = []() {
        const char* value = std::getenv("MCCHAJIAN_TEST_INJECT_JNI_EXCEPTION");
        return value != nullptr && value[0] != '\0' && std::strcmp(value, "0") != 0;
    }();
    return enabled;
}

void jni_report_cpp_exception(JNIEnv* env, const char* entry, const char* what) noexcept {
    const unsigned long long n =
        g_jni_cpp_exceptions.fetch_add(1, std::memory_order_relaxed) + 1;
    std::fprintf(stderr, "[host] JNI exception guard: entry=%s what=%s count=%llu\n",
                 (entry != nullptr) ? entry : "(unknown)",
                 (what != nullptr) ? what : "(null)", n);
    if (env == nullptr) {
        return;
    }
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls == nullptr) {
        return;  // FindClass 已挂起异常：保留它（调用方能看到明确失败）
    }
    char message[512];
    std::snprintf(message, sizeof(message),
                  "native %s 捕获 C++ 异常（已记录日志，不让异常越过 JNI 边界）：%s",
                  (entry != nullptr) ? entry : "(unknown)",
                  (what != nullptr) ? what : "(null)");
    env->ThrowNew(cls, message);
    env->DeleteLocalRef(cls);
}

// 不配对大括号宏（与 shadowdispatch 的 MC_SHADOW_DISPATCH_VALUE 同款写法）：
// 每个入口 = 守卫开始宏 + 原函数体 + 守卫结束宏（结束宏带入口名与 fallback 参数）。
#define MC_JNI_GUARD_BEGIN try {
#define MC_JNI_GUARD_END(env, entry, fallback)                                      \
    } catch (const std::exception& e) {                                             \
        jni_report_cpp_exception((env), (entry), e.what());                         \
        return (fallback);                                                          \
    } catch (...) {                                                                 \
        jni_report_cpp_exception((env), (entry), "non-standard C++ exception");     \
        return (fallback);                                                          \
    }
#define MC_JNI_GUARD_END_VOID(env, entry)                                           \
    } catch (const std::exception& e) {                                             \
        jni_report_cpp_exception((env), (entry), e.what());                         \
    } catch (...) {                                                                 \
        jni_report_cpp_exception((env), (entry), "non-standard C++ exception");     \
    }

// ---------------------------------------------------------------------------
//  影子内存 JNI 包装（RegisterNatives 绑定到 gen_nms.shadow.ShadowMemory）
// ---------------------------------------------------------------------------
jlong JNICALL mc_jni_shadowAlloc(JNIEnv* env, jclass, jint bytes) {
    MC_JNI_GUARD_BEGIN
    mc_shadow_note_jni_call();
    if (bytes <= 0) {
        return 0;
    }
    return static_cast<jlong>(reinterpret_cast<std::uintptr_t>(
        mc_shadow_obj_alloc(static_cast<std::size_t>(bytes))));
    MC_JNI_GUARD_END(env, "mc_jni_shadowAlloc", 0)
}
void JNICALL mc_jni_shadowFree(JNIEnv* env, jclass, jlong ptr) {
    MC_JNI_GUARD_BEGIN
    mc_shadow_note_jni_call();
    if (ptr != 0) {
        mc_shadow_obj_free(reinterpret_cast<void*>(static_cast<std::uintptr_t>(ptr)));
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_shadowFree")
}
jlong JNICALL mc_jni_shadowPoolUsed(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_used());
    MC_JNI_GUARD_END(env, "mc_jni_shadowPoolUsed", 0)
}
jlong JNICALL mc_jni_shadowPoolPeak(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_peak());
    MC_JNI_GUARD_END(env, "mc_jni_shadowPoolPeak", 0)
}
jlong JNICALL mc_jni_shadowPoolAllocs(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_allocs());
    MC_JNI_GUARD_END(env, "mc_jni_shadowPoolAllocs", 0)
}
jlong JNICALL mc_jni_shadowPoolFrees(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    mc_shadow_note_jni_call();
    return static_cast<jlong>(mc_shadow_pool_frees());
    MC_JNI_GUARD_END(env, "mc_jni_shadowPoolFrees", 0)
}
jlong JNICALL mc_jni_shadowJniCalls(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    // 采样探针本身不计数（与 shadowmem.cpp 语义一致）
    return static_cast<jlong>(mc_shadow_jni_calls());
    MC_JNI_GUARD_END(env, "mc_jni_shadowJniCalls", 0)
}

// ---------------------------------------------------------------------------
//  世界时间 / 天气 JNI 包装（RegisterNatives 绑定到 com.mcchajian.rt.NativeBridge）
//
//  数据源 = 宿主 tick 线程独占的 mc_worldtime 状态机（native/src/world/worldtime.h）。
//  网络层的 Set Time(0x6F) 同步由 Acceptor::tick_world 按 change_seq/should_sync 驱动，
//  因此 Java 侧 /time set day 只要写进同一个状态机，下一 tick 就会广播给所有 PLAY
//  连接 —— 客户端时钟真实变化（不是 Java 侧覆盖值）。
//
//  线程约束（硬）：mc_worldtime 无锁、单写者（tick 线程）。每个 JNI 入口都校验调用
//  线程 == set_host_worldtime() 记录的 tick 线程；不等则抛 IllegalStateException 且
//  不碰状态机（绝不制造数据竞争）。未接线时同样显式抛错，绝不返回编造的时间。
//
//  热路径成本（getTime）：1 次 JNI + 1 次 acquire 指针加载 + 1 次 thread id 比较 +
//  1 次字段读（直接读结构体字段，省一次跨 TU 调用）。
// ---------------------------------------------------------------------------
std::atomic<struct mc_worldtime*> g_host_worldtime{nullptr};
std::atomic<std::thread::id> g_host_worldtime_thread{std::thread::id{}};

/** 抛 IllegalStateException（只在失败路径调用；消息写明方法名与原因）。 */
void worldtime_throw(JNIEnv* env, const char* method, const char* reason) noexcept {
    if (env == nullptr) {
        return;
    }
    std::string message = "worldtime native ";
    message += method;
    message += " 失败：";
    message += reason;
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls == nullptr) {
        return;  // FindClass 已挂起异常：保留它
    }
    env->ThrowNew(cls, message.c_str());
    env->DeleteLocalRef(cls);
}

/** 取状态机指针；未接线 / 非 tick 线程 -> 抛异常并返回 nullptr。 */
struct mc_worldtime* worldtime_for_java(JNIEnv* env, const char* method) noexcept {
    struct mc_worldtime* const wt = g_host_worldtime.load(std::memory_order_acquire);
    if (wt == nullptr) {
        worldtime_throw(env, method,
                        "宿主 set_host_worldtime 未被调用（本进程没有 mc_worldtime 状态机）");
        return nullptr;
    }
    if (g_host_worldtime_thread.load(std::memory_order_acquire) != std::this_thread::get_id()) {
        worldtime_throw(env, method,
                        "只允许在 tick 线程调用（mc_worldtime 是单写者无锁状态机；连接线程/"
                        "异步线程越界调用会与 tick 线程竞争）");
        return nullptr;
    }
    return wt;
}

void JNICALL mc_jni_worldtimeSetDayTime(JNIEnv* env, jclass, jlong day_time) {
    MC_JNI_GUARD_BEGIN
    if (jni_test_exception_injected()) {
        throw std::runtime_error(
            "TEST INJECTION MCCHAJIAN_TEST_INJECT_JNI_EXCEPTION=1: forced C++ exception "
            "in JNI entry mc_jni_worldtimeSetDayTime");
    }
    struct mc_worldtime* const wt = worldtime_for_java(env, "worldtimeSetDayTime(long)");
    if (wt != nullptr) {
        mc_worldtime_set_day_time(wt, static_cast<std::int64_t>(day_time));
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldtimeSetDayTime")
}

void JNICALL mc_jni_worldtimeSetFullTime(JNIEnv* env, jclass, jlong full_time) {
    MC_JNI_GUARD_BEGIN
    struct mc_worldtime* const wt = worldtime_for_java(env, "worldtimeSetFullTime(long)");
    if (wt != nullptr) {
        mc_worldtime_set_full_time(wt, static_cast<std::int64_t>(full_time));
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldtimeSetFullTime")
}

jlong JNICALL mc_jni_worldtimeDayTime(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    struct mc_worldtime* const wt = worldtime_for_java(env, "worldtimeDayTime()");
    // 直接读状态机字段（单写者 tick 线程；入口已校验线程），省一次跨 TU 调用。
    return wt == nullptr ? 0 : static_cast<jlong>(wt->day_time);
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeDayTime", 0)
}

jlong JNICALL mc_jni_worldtimeFullTime(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    struct mc_worldtime* const wt = worldtime_for_java(env, "worldtimeFullTime()");
    return wt == nullptr ? 0 : static_cast<jlong>(wt->time);
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeFullTime", 0)
}

// P17 补口：原版 gameTime（level.dat `Time`，每 tick +1、不受 doDaylightCycle 影响）。
// **不是** total dayTime（= worldtimeFullTime / Bukkit getFullTime）；两者是独立字段。
// 低危 #1 修复：McWorld.getGameTime() 之前与 getFullTime() 同源，现在直读状态机的
// game_time 字段（与 getFullTime 同一数据源、不同字段，0 编造）。
jlong JNICALL mc_jni_worldtimeGameTime(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    struct mc_worldtime* const wt = worldtime_for_java(env, "worldtimeGameTime()");
    return wt == nullptr ? 0 : static_cast<jlong>(wt->game_time);
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeGameTime", 0)
}

jboolean JNICALL mc_jni_worldtimeAdvanceTime(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    const auto* wt = worldtime_for_java(env, "worldtimeAdvanceTime()");
    return wt != nullptr && wt->daylight_cycle != 0 ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeAdvanceTime", JNI_FALSE)
}

void JNICALL mc_jni_worldtimeSetAdvanceTime(JNIEnv* env, jclass, jboolean advance) {
    MC_JNI_GUARD_BEGIN
    if (auto* wt = worldtime_for_java(env, "worldtimeSetAdvanceTime(...)")) {
        mc_worldtime_set_daylight_cycle(wt, advance == JNI_TRUE ? 1 : 0);
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldtimeSetAdvanceTime")
}

jboolean JNICALL mc_jni_worldtimeWeatherCycle(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    const auto* wt = worldtime_for_java(env, "worldtimeWeatherCycle()");
    return wt != nullptr && mc_worldtime_weather_cycle(wt) != 0 ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeWeatherCycle", JNI_FALSE)
}

void JNICALL mc_jni_worldtimeSetWeatherCycle(JNIEnv* env, jclass, jboolean enable) {
    MC_JNI_GUARD_BEGIN
    if (auto* wt = worldtime_for_java(env, "worldtimeSetWeatherCycle(...)")) {
        mc_worldtime_set_weather_cycle(wt, enable == JNI_TRUE ? 1 : 0);
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldtimeSetWeatherCycle")
}

jint JNICALL mc_jni_worldtimeWeatherFlags(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    const auto* wt = worldtime_for_java(env, "worldtimeWeatherFlags()");
    if (!wt) return 0;
    return (mc_worldtime_raining(wt) ? 1 : 0) | (mc_worldtime_thundering(wt) ? 2 : 0);
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeWeatherFlags", 0)
}

jlong JNICALL mc_jni_worldtimeWeatherDuration(JNIEnv* env, jclass, jint mode) {
    MC_JNI_GUARD_BEGIN
    const auto* wt = worldtime_for_java(env, "worldtimeWeatherDuration(...)");
    if (!wt) return -1;
    switch (mode) {
        case MC_WORLD_TIME_WEATHER_CLEAR: return mc_worldtime_clear_weather_time(wt);
        case MC_WORLD_TIME_WEATHER_RAIN: return mc_worldtime_rain_time(wt);
        case MC_WORLD_TIME_WEATHER_THUNDER: return mc_worldtime_thunder_time(wt);
        default: return -1;
    }
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeWeatherDuration", -1)
}

jboolean JNICALL mc_jni_worldtimeApplyWeather(JNIEnv* env, jclass, jint flags, jlong clear_time,
                                              jlong rain_time, jlong thunder_time) {
    MC_JNI_GUARD_BEGIN
    auto* wt = worldtime_for_java(env, "worldtimeApplyWeather(...)");
    return mc_worldtime_apply_weather(wt, flags, clear_time, rain_time, thunder_time)
            ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldtimeApplyWeather", JNI_FALSE)
}

void JNICALL mc_jni_worldtimeCommandWeather(JNIEnv* env, jclass, jint mode, jint duration) {
    MC_JNI_GUARD_BEGIN
    if (auto* wt = worldtime_for_java(env, "worldtimeCommandWeather(...)")) {
        mc_worldtime_command_weather(wt, mode, duration);
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldtimeCommandWeather")
}

jint JNICALL mc_jni_worldDifficulty(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return mc::net::play_difficulty_state().difficulty;
    MC_JNI_GUARD_END(env, "mc_jni_worldDifficulty", 0)
}

jdoubleArray JNICALL mc_jni_worldSpawn(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    const auto spawn = mc::net::play_world_spawn();
    const jdouble values[]{static_cast<double>(spawn.x), static_cast<double>(spawn.y),
                           static_cast<double>(spawn.z), spawn.yaw, spawn.pitch};
    jdoubleArray result = env->NewDoubleArray(5);
    if (result) env->SetDoubleArrayRegion(result, 0, 5, values);
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldSpawn", nullptr)
}

jboolean JNICALL mc_jni_worldSetSpawn(JNIEnv* env, jclass, jint x, jint y, jint z,
                                      jfloat yaw, jfloat pitch) {
    MC_JNI_GUARD_BEGIN
    return mc::net::play_change_world_spawn({x, y, z, yaw, pitch}) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldSetSpawn", JNI_FALSE)
}

void JNICALL mc_jni_worldSetDifficulty(JNIEnv* env, jclass, jint difficulty) {
    MC_JNI_GUARD_BEGIN
    (void)mc::net::play_change_world_difficulty(difficulty);
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldSetDifficulty")
}

// ---------------------------------------------------------------------------
//  伤害事件生产者（EV_ENTITY_DAMAGE，type 7）的 JNI 入口
//  （绑定表 / 回滚原语定义见文件顶部；此处只做 JNI 参数搬运与异常护栏）
// ---------------------------------------------------------------------------
void JNICALL mc_jni_playerBindSlot(JNIEnv* env, jclass, jint entity_id, jint pool_slot) {
    MC_JNI_GUARD_BEGIN
    if (entity_id > 0) {
        std::lock_guard<std::mutex> guard(g_player_slot_mutex);
        if (pool_slot < 0) {
            g_player_slots.erase(static_cast<int>(entity_id));
        } else {
            g_player_slots[static_cast<int>(entity_id)] = static_cast<int>(pool_slot);
        }
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_playerBindSlot")
}

void JNICALL mc_jni_combatRestoreHealth(JNIEnv* env, jclass, jint entity_id, jdouble health,
                                        jboolean was_killed) {
    MC_JNI_GUARD_BEGIN
    const int slot = mc_host_player_pool_slot(static_cast<int>(entity_id));
    if (slot >= 0) {
        (void)mc_combat_restore_health(slot, static_cast<double>(health),
                                       was_killed == JNI_TRUE ? 1 : 0);
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_combatRestoreHealth")
}

void JNICALL mc_jni_worldtimeSetWeather(JNIEnv* env, jclass, jboolean raining,
                                        jboolean thundering, jlong rain_time,
                                        jlong thunder_time) {
    MC_JNI_GUARD_BEGIN
    struct mc_worldtime* const wt = worldtime_for_java(env, "worldtimeSetWeather(...)");
    if (wt != nullptr) {
        mc_worldtime_set_weather(wt, raining != JNI_FALSE ? 1 : 0,
                                 thundering != JNI_FALSE ? 1 : 0,
                                 static_cast<std::int64_t>(rain_time),
                                 static_cast<std::int64_t>(thunder_time));
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldtimeSetWeather")
}

void JNICALL mc_jni_worldtimeClearWeather(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    struct mc_worldtime* const wt = worldtime_for_java(env, "worldtimeClearWeather()");
    if (wt != nullptr) {
        mc_worldtime_clear_weather(wt);
    }
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldtimeClearWeather")
}

// ---------------------------------------------------------------------------
//  P0 持久化：Java World.save() JNI 入口（NativeBridge.worldSave）
//
//  语义：把当前权威 store 的**脏区块**落盘（worldsave 事务写回：只写脏区块、
//  其余槽位逐字节保留、.tmp + fsync + rename 原子替换）。与停服清理链调用的是
//  同一条路径（world/worldsave.cpp 的 mc_world_dirty_flush），数据源/落盘位置
//  完全一致。
//
//  · 脏区块集合由写路径登记（放块/破块/红石/方块刻引擎，O(1) 不写盘）；
//  · 本入口在 tick 线程被 Java 调用时，持网络层 store 写锁，避免连接线程写者
//    与本线程并发读写 store 段（Java 侧从异步线程调用 World.save() 属越界用法，
//    仍与 tick 线程写者有竞争风险 —— 这是运行时既有的 store 并发模型限制）。
//  · 返回值：>=0 = 本次写回的区块数（0 = 无脏区块/无 store，均为"无需写盘"）；
//    负值 = MC_WS_ERR_*（Java 侧抛 IllegalStateException，绝不静默当成功）。
// ---------------------------------------------------------------------------
static jint save_world_store(mc_chunk_store* store) {
    // The shared level.dat is owned by the primary dimension.
    {
        mc_ws_leveldat_stats metadata{};
        const int dim = store ? mc_store_dimension(store) : 0;
        const int save_rc = mc::net::play_save_world_metadata(metadata, nullptr, dim);
        if (save_rc != MC_WS_OK) {
            std::fprintf(stderr, "[worldsave] World.save() level.dat rc=%d: %s\n", save_rc, metadata.error);
            return static_cast<jint>(save_rc);
        }
    }
    if (store == nullptr) {
        return 0;  // 本进程没有权威 store（无 --store-attach）：没有可落盘的世界
    }
    const char* const src_dir = mc_store_source_dir(store);
    if (src_dir == nullptr || src_dir[0] == '\0') {
        return 0;  // 未从存档装载（无源 region 目录）：不伪造写回目标
    }
    // 先把通知环里尚未 drain 的 Java 直写登记为脏（Bukkit 直写不经过 C++ store
    // 写函数，环是唯一痕迹；save 语义要求"刚写的方块此刻就落盘"）。
    (void)mc_world_dirty_mark_from_ring();
    std::lock_guard<std::mutex> guard(mc::net::play_store_write_mutex());
    mc_ws_stats stats{};
    const int rc = mc_world_dirty_flush(store, src_dir, MC_WS_COMPRESS_ZLIB, &stats);
    if (rc != MC_WS_OK) {
        std::fprintf(stderr, "[worldsave] World.save() 写回失败 rc=%d: %s\n", rc,
                     stats.error);
        return static_cast<jint>(rc);
    }
    if (stats.chunks_written > 0) {
        std::printf("[worldsave] World.save()：写回 %llu 个脏区块（%llu 段, %llu bytes）"
                    " -> %s\n",
                    static_cast<unsigned long long>(stats.chunks_written),
                    static_cast<unsigned long long>(stats.sections_replaced),
                    static_cast<unsigned long long>(stats.bytes_out), src_dir);
        std::fflush(stdout);
    }
    std::string error;
    if (!mc::tickets::flush(store, error)) {
        std::fprintf(stderr, "[forceload] dim=%d save failed: %s\n", mc_store_dimension(store), error.c_str());
        return MC_WS_ERR_IO;
    }
    return static_cast<jint>(stats.chunks_written);
}

jint JNICALL mc_jni_worldSave(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return save_world_store(mc_store_current());
    MC_JNI_GUARD_END(env, "mc_jni_worldSave", -1)
}

// ---------------------------------------------------------------------------
//  运行时方块表：Java 注册的模组方块 -> C++ 世界层
//
//  诊断见 docs/audits/2026-12-17-content-layer-diagnosis.md：生成表冻结 1166 个原版方块，
//  模组方块进不了世界层。这里把 Java 侧登记过的方块写进运行时表
//  （native/src/bridge/regstate_runtime.cpp），世界层查表时先查生成表、未命中再查运行时表。
//
//  返回分配的 block_index（> 0 成功，0 失败）；失败原因写进日志，不静默成功。
jint JNICALL mc_jni_regRegisterRuntimeBlock(JNIEnv* env, jclass, jstring name, jint flags,
                                            jint light_emit, jint light_filter) {
    MC_JNI_GUARD_BEGIN
    if (name == nullptr) {
        return 0;
    }
    const char* utf = env->GetStringUTFChars(name, nullptr);
    if (utf == nullptr) {
        return 0;
    }
    const char* reason = nullptr;
    const uint32_t index = mc_reg_runtime_register_block(
            utf, static_cast<uint32_t>(flags), static_cast<uint32_t>(light_emit),
            static_cast<uint32_t>(light_filter), &reason);
    env->ReleaseStringUTFChars(name, utf);
    if (index == 0u) {
        std::fprintf(stderr, "[reg-runtime] register failed: %s\n",
                     reason != nullptr ? reason : "unknown");
        return 0;
    }
    return static_cast<jint>(index);
    MC_JNI_GUARD_END(env, "mc_jni_regRegisterRuntimeBlock", 0)
}

// ---------------------------------------------------------------------------
//  运行时注册表条目：模组登记的动态内容（biome / dimension_type / ...）-> config Registry Data
//
//  与方块层的区别：方块/物品是静态注册表，客户端只认 core pack 的 id；biome 这类是动态
//  注册表，客户端按收到的 Registry Data 现建注册表，所以追加条目是真实可行的。
//  实现见 native/src/net/registry_runtime.cpp，合并点见 config_state.cpp。
jint JNICALL mc_jni_regAddRuntimeRegistryEntry(JNIEnv* env, jclass, jstring registry_id,
                                               jstring entry_id) {
    MC_JNI_GUARD_BEGIN
    if (registry_id == nullptr || entry_id == nullptr) {
        return 0;
    }
    const char* reg = env->GetStringUTFChars(registry_id, nullptr);
    if (reg == nullptr) {
        return 0;
    }
    const char* entry = env->GetStringUTFChars(entry_id, nullptr);
    if (entry == nullptr) {
        env->ReleaseStringUTFChars(registry_id, reg);
        return 0;
    }
    const int ok = mc_reg_runtime_registry_add(reg, entry);
    env->ReleaseStringUTFChars(registry_id, reg);
    env->ReleaseStringUTFChars(entry_id, entry);
    return static_cast<jint>(ok);
    MC_JNI_GUARD_END(env, "mc_jni_regAddRuntimeRegistryEntry", 0)
}

// 已追加运行时条目的注册表数（自检用）。
jint JNICALL mc_jni_regRuntimeRegistryTotal(JNIEnv*, jclass) {
    return static_cast<jint>(mc_reg_runtime_registry_total());
}

// 运行时模组标签登记（第 32 轮）：registry + tag + String[] 原始值 + replace。
jint JNICALL mc_jni_regAddRuntimeTag(JNIEnv* env, jclass, jstring registry_id,
                                     jstring tag_id, jobjectArray entries, jboolean replace) {
    MC_JNI_GUARD_BEGIN
    if (registry_id == nullptr || tag_id == nullptr || entries == nullptr) {
        return 0;
    }
    const char* reg = env->GetStringUTFChars(registry_id, nullptr);
    if (reg == nullptr) return 0;
    const char* tag = env->GetStringUTFChars(tag_id, nullptr);
    if (tag == nullptr) {
        env->ReleaseStringUTFChars(registry_id, reg);
        return 0;
    }
    const jsize count = env->GetArrayLength(entries);
    std::vector<std::string> owned;
    std::vector<const char*> ptrs;
    owned.reserve(static_cast<std::size_t>(count));
    ptrs.reserve(static_cast<std::size_t>(count));
    for (jsize i = 0; i < count; ++i) {
        jstring item = static_cast<jstring>(env->GetObjectArrayElement(entries, i));
        if (item == nullptr) {
            continue;
        }
        const char* utf = env->GetStringUTFChars(item, nullptr);
        if (utf != nullptr) {
            owned.emplace_back(utf);
            env->ReleaseStringUTFChars(item, utf);
        }
        env->DeleteLocalRef(item);
    }
    if (env->ExceptionCheck() == JNI_TRUE) {
        env->ExceptionClear();
        env->ReleaseStringUTFChars(registry_id, reg);
        env->ReleaseStringUTFChars(tag_id, tag);
        return 0;
    }
    for (const std::string& s : owned) ptrs.push_back(s.c_str());
    const int ok = mc_reg_runtime_tag_add(reg, tag, ptrs.data(),
                                          static_cast<int>(ptrs.size()),
                                          replace == JNI_TRUE ? 1 : 0);
    env->ReleaseStringUTFChars(registry_id, reg);
    env->ReleaseStringUTFChars(tag_id, tag);
    return static_cast<jint>(ok);
    MC_JNI_GUARD_END(env, "mc_jni_regAddRuntimeTag", 0)
}

jint JNICALL mc_jni_regRuntimeTagCount(JNIEnv*, jclass) {
    return static_cast<jint>(mc_reg_runtime_tag_count());
}

jint JNICALL mc_jni_regRuntimeExtraRegistryCount(JNIEnv*, jclass) {
    return static_cast<jint>(mc_reg_runtime_extra_registry_count());
}

// 运行时方块变体 state 扩展（第 34 轮）：返回 (alloc << 16) | first_state。
jint JNICALL mc_jni_regExtendRuntimeBlockStates(JNIEnv*, jclass, jint block_index,
                                                jint count) {
    if (block_index <= 0 || count <= 0) return 0;
    return static_cast<jint>(mc_reg_runtime_extend_states(
        static_cast<std::uint32_t>(block_index), static_cast<std::uint32_t>(count)));
}

jint JNICALL mc_jni_regRuntimeBlockStateCount(JNIEnv*, jclass, jint block_index) {
    if (block_index <= 0) return 0;
    return static_cast<jint>(
        mc_reg_runtime_state_count(static_cast<std::uint32_t>(block_index)));
}

// ---------------------------------------------------------------------------
//  /forceload：按坐标强制加载区块并记住（native/src/world/forceload.cpp）
//
//  store 没有卸载机制，所以「保持加载」天然满足；缺的是按坐标装载的入口与一份记录。
//  记录是进程内的，重启恢复需要写 level.dat，尚未实现——不要声称重启后仍生效。
jint JNICALL mc_jni_forceloadAdd(JNIEnv* env, jclass, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    char err[192] = {0};
    const int ok = mc_forceload_add(mc_store_current(), static_cast<int>(cx),
                                    static_cast<int>(cz), err, sizeof(err));
    if (ok == 0) {
        std::fprintf(stderr, "[forceload] add (%d,%d) failed: %s\n", static_cast<int>(cx),
                     static_cast<int>(cz), err[0] != '\0' ? err : "unknown");
        // 原因只写日志：worldLastError 绑的是 mobs 的错误槽，借用会让 /summon 的失败原因
        // 串到 forceload 上。命令层用固定文案，不伪造具体原因。
    }
    return static_cast<jint>(ok);
    MC_JNI_GUARD_END(env, "mc_jni_forceloadAdd", 0)
}

jint JNICALL mc_jni_forceloadRemove(JNIEnv*, jclass, jint cx, jint cz) {
    return static_cast<jint>(mc_forceload_remove(static_cast<int>(cx), static_cast<int>(cz)));
}

jint JNICALL mc_jni_forceloadCount(JNIEnv*, jclass) {
    return static_cast<jint>(mc_forceload_count());
}

// 取第 index 个已 forceload 区块；返回打包的 (cx<<32|cz)，越界返回 Long.MIN_VALUE。
jlong JNICALL mc_jni_forceloadAt(JNIEnv*, jclass, jint index) {
    int cx = 0;
    int cz = 0;
    if (mc_forceload_at(static_cast<std::uint32_t>(index), &cx, &cz) == 0) {
        return static_cast<jlong>(std::numeric_limits<std::int64_t>::min());
    }
    return static_cast<jlong>((static_cast<std::int64_t>(cx) << 32)
                              ^ (static_cast<std::int64_t>(cz) & 0xFFFFFFFFLL));
}

// 运行时方块的默认 state（世界层写方块要 state，不是 block_index）。
jint JNICALL mc_jni_regRuntimeDefaultState(JNIEnv*, jclass, jint block_index) {
    if (block_index <= 0) {
        return 0;
    }
    return static_cast<jint>(mc_reg_runtime_default_state(static_cast<uint32_t>(block_index)));
}

// 已注册的运行时方块数。
jint JNICALL mc_jni_regRuntimeBlockCount(JNIEnv*, jclass) {
    return static_cast<jint>(mc_reg_runtime_block_count());
}

// 第 133 轮：state 的实心碰撞/支撑模型（SOLID 且非 TRANSPARENT；运行时方块用 runtime flags）。
jint JNICALL mc_jni_stateSupportFull(JNIEnv*, jclass, jint state) {
    if (state < 0) {
        return 0;
    }
    const uint32_t s = static_cast<uint32_t>(state);
    if (s >= mc_reg_state_count()) {
        return 0;
    }
    const uint32_t b = mc_reg_block_of_state(s);
    const uint32_t flags = (b < mc_reg_block_count())
            ? mc_reg_flags(b) : mc_reg_runtime_flags(b);
    return ((flags & MC_REG_FLAG_SOLID) != 0U && (flags & MC_REG_FLAG_TRANSPARENT) == 0U)
            ? 1 : 0;
}

// 第 133 轮：生成表方块总数（mc_reg_block_count）与 block+属性 → 精确 stateId
// （mc_reg_state_of，供模组 BlockState 属性态解析真实 stateId，不伪造占位 -1）。
jint JNICALL mc_jni_regBlockCount(JNIEnv*, jclass) {
    return static_cast<jint>(mc_reg_block_count());
}

jint JNICALL mc_jni_regStateOf(JNIEnv* env, jclass, jint block_index, jobjectArray keys,
                               jobjectArray vals) {
    MC_JNI_GUARD_BEGIN
    if (block_index < 0 || keys == nullptr || vals == nullptr) {
        return -1;
    }
    const jsize n = env->GetArrayLength(keys);
    if (n != env->GetArrayLength(vals) || n > 64) {
        return -1;
    }
    jstring ks[64] = {};
    jstring vs[64] = {};
    const char* kp[64] = {};
    const char* vp[64] = {};
    for (jsize i = 0; i < n; ++i) {
        ks[i] = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
        vs[i] = static_cast<jstring>(env->GetObjectArrayElement(vals, i));
        if (ks[i] != nullptr) {
            kp[i] = env->GetStringUTFChars(ks[i], nullptr);
        }
        if (vs[i] != nullptr) {
            vp[i] = env->GetStringUTFChars(vs[i], nullptr);
        }
    }
    const uint32_t state = mc_reg_state_of(static_cast<uint32_t>(block_index), kp, vp,
                                           static_cast<uint32_t>(n));
    for (jsize i = 0; i < n; ++i) {
        if (kp[i] != nullptr) {
            env->ReleaseStringUTFChars(ks[i], kp[i]);
        }
        if (vp[i] != nullptr) {
            env->ReleaseStringUTFChars(vs[i], vp[i]);
        }
        if (ks[i] != nullptr) {
            env->DeleteLocalRef(ks[i]);
        }
        if (vs[i] != nullptr) {
            env->DeleteLocalRef(vs[i]);
        }
    }
    return static_cast<jint>(state);
    MC_JNI_GUARD_END(env, "mc_jni_regStateOf", -1)
}

// 第 133 轮：以 baseStateId 真实默认位为基线合并属性（增量 setValue 精确解析）。
extern "C" {
uint32_t mc_reg_gen_prop_count(uint32_t block_index);
int mc_reg_gen_prop_at(uint32_t block_index, uint32_t i, const char** name,
                       uint32_t* num_values);
const char* mc_reg_gen_prop_value_name(uint32_t block_index, uint32_t prop_index,
                                       uint32_t value_index);
}

jint JNICALL mc_jni_regStateMerge(JNIEnv* env, jclass, jint base_state, jint block_index,
                                  jobjectArray keys, jobjectArray vals) {
    MC_JNI_GUARD_BEGIN
    if (keys == nullptr || vals == nullptr) {
        return 0;
    }
    const jsize n = env->GetArrayLength(keys);
    if (n != env->GetArrayLength(vals) || n > 64) {
        return 0;
    }
    jstring ks[64] = {};
    jstring vs[64] = {};
    const char* kp[64] = {};
    const char* vp[64] = {};
    for (jsize i = 0; i < n; ++i) {
        ks[i] = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
        vs[i] = static_cast<jstring>(env->GetObjectArrayElement(vals, i));
        if (ks[i] != nullptr) {
            kp[i] = env->GetStringUTFChars(ks[i], nullptr);
        }
        if (vs[i] != nullptr) {
            vp[i] = env->GetStringUTFChars(vs[i], nullptr);
        }
    }
    jint result = 0;
    const uint32_t gen_count = mc_reg_block_count();
    const uint32_t state_count = mc_reg_state_count();
    uint32_t block = 0;
    uint32_t base = 0;
    bool ok = false;
    if (base_state > 0 && static_cast<uint32_t>(base_state) < state_count) {
        block = mc_reg_block_of_state(static_cast<uint32_t>(base_state));
        if (block < gen_count) {
            if (block_index > 0 && static_cast<uint32_t>(block_index) != block) {
                if (static_cast<uint32_t>(block_index) < gen_count) {
                    block = static_cast<uint32_t>(block_index);
                    base = 0;
                    ok = true;
                }
            } else {
                base = static_cast<uint32_t>(base_state);
                ok = true;
            }
        }
    } else if (block_index > 0 && static_cast<uint32_t>(block_index) < gen_count) {
        block = static_cast<uint32_t>(block_index);
        ok = true;
    }
    if (ok && block < gen_count) {
        const uint32_t prop_count = mc_reg_gen_prop_count(block);
        const uint32_t min_s = mc_reg_block_min_state(block);
        const uint32_t max_s = mc_reg_block_max_state(block);
        if (prop_count <= 32 && max_s >= min_s) {
            if (base < min_s || base > max_s) {
                base = mc_reg_block_default_state(block);
            }
            uint32_t u = base - min_s;
            uint32_t digits[32] = {};
            uint32_t nums[32] = {};
            bool shape_ok = true;
            for (int i = static_cast<int>(prop_count) - 1; i >= 0; --i) {
                const char* pn = nullptr;
                uint32_t nv = 0;
                if (mc_reg_gen_prop_at(block, static_cast<uint32_t>(i), &pn, &nv) != 0
                        || nv == 0) {
                    shape_ok = false;
                    break;
                }
                nums[i] = nv;
                digits[i] = u % nv;
                u /= nv;
            }
            if (shape_ok && u == 0) {
                for (jsize k = 0; k < n; ++k) {
                    if (kp[k] == nullptr || vp[k] == nullptr) {
                        continue;
                    }
                    for (uint32_t pi = 0; pi < prop_count; ++pi) {
                        const char* pn = nullptr;
                        uint32_t nv = 0;
                        if (mc_reg_gen_prop_at(block, pi, &pn, &nv) != 0
                                || pn == nullptr) {
                            continue;
                        }
                        if (std::strcmp(pn, kp[k]) != 0) {
                            continue;
                        }
                        for (uint32_t vi = 0; vi < nv; ++vi) {
                            const char* vn = mc_reg_gen_prop_value_name(block, pi, vi);
                            if (vn != nullptr && std::strcmp(vn, vp[k]) == 0) {
                                digits[pi] = vi;
                                break;
                            }
                        }
                        break;
                    }
                }
                uint32_t idx = 0;
                for (uint32_t pi = 0; pi < prop_count; ++pi) {
                    idx = idx * nums[pi] + digits[pi];
                }
                const uint32_t span = max_s - min_s + 1u;
                if (idx < span) {
                    result = static_cast<jint>(min_s + idx);
                }
            }
        }
    }
    for (jsize i = 0; i < n; ++i) {
        if (kp[i] != nullptr) {
            env->ReleaseStringUTFChars(ks[i], kp[i]);
        }
        if (vp[i] != nullptr) {
            env->ReleaseStringUTFChars(vs[i], vp[i]);
        }
        if (ks[i] != nullptr) {
            env->DeleteLocalRef(ks[i]);
        }
        if (vs[i] != nullptr) {
            env->DeleteLocalRef(vs[i]);
        }
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_regStateMerge", -1)
}

// 按完整 id 查运行时方块索引；未注册返回 -1。
jint JNICALL mc_jni_regFindRuntimeBlock(JNIEnv* env, jclass, jstring name) {
    MC_JNI_GUARD_BEGIN
    if (name == nullptr) {
        return -1;
    }
    const char* utf = env->GetStringUTFChars(name, nullptr);
    if (utf == nullptr) {
        return -1;
    }
    const int32_t index = mc_reg_runtime_find_block(utf);
    env->ReleaseStringUTFChars(name, utf);
    return static_cast<jint>(index);
    MC_JNI_GUARD_END(env, "mc_jni_regFindRuntimeBlock", -1)
}

// ---------------------------------------------------------------------------
//  P0 持久化：Java 直写 store 时的脏区块登记（World.save()/停服写回只写脏区块）
//
//  Java 的 Bukkit 方块直写有两条路径：
//    1) StoreView.setState（0 JNI 直写段内存 + 通知环发布）—— 唯一留下痕迹的是
//       通知环；消费记录时登记脏区块，显式保存时也检查待消费的通知。
//    2) storeSet 慢路径同步写入后登记脏区块。
// ---------------------------------------------------------------------------

int ensure_store_chunk(mc_chunk_store* store, jint x, jint z) {
    char error[256]{};
    const int status = mc_store_load_chunk(store, x >> 4, z >> 4, error, sizeof(error));
    if (status == MC_STORE_CHUNK_ERROR) {
        throw std::runtime_error(error[0] ? error : "Could not load the saved chunk");
    }
    return status;
}

jint JNICALL mc_jni_storeGet_host(JNIEnv* env, jclass, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store = mc_store_current();
    if (!store || y < -64 || y >= 320 ||
        ensure_store_chunk(store, x, z) != MC_STORE_CHUNK_LOADED) {
        return 0;
    }
    return static_cast<jint>(mc_store_get(store, x, y, z));
    MC_JNI_GUARD_END(env, "mc_jni_storeGet_host", 0)
}

// 第 134 轮（round 96）：真实 store 区块加载状态（含 forceload/懒加载）。
// BlockStates.loadState 原先沿用启动时 StoreView 静态矩形（默认 16 chunks / 0 原点），
// 会拒绝负坐标与动态装载区块，使 /fill|/place|/setblock 在真实世界负坐标区报
// "That position is not loaded"。这里直接查询权威 store（lookup_chunk）。
extern "C" int mc_store_chunk_is_loaded(const mc_chunk_store* s, int cx, int cz);
// 第 137 轮（round 99）：BlockStateBase#is(TagKey) 真实 vanilla block tag 成员查询。
// stateId → 生成表方块名 → native/src/world/block_tags_data.cpp（204 block tag / 4494 成员
// + 5 个影子 BlockTags 字段名别名）。运行时模组方块/未知 state/tag 返回 0（不伪造）。
jint JNICALL mc_jni_blockTagContains(JNIEnv* env, jclass, jint state_id, jstring tag_id) {
    MC_JNI_GUARD_BEGIN
    if (tag_id == nullptr || state_id < 0) {
        return 0;
    }
    const uint32_t sid = static_cast<uint32_t>(state_id);
    if (sid >= mc_reg_state_count()) {
        return 0; // 运行时模组方块 state 不在 vanilla 生成表/标签表内
    }
    const char* tag = env->GetStringUTFChars(tag_id, nullptr);
    if (tag == nullptr) {
        return 0;
    }
    jint result = 0;
    const uint32_t block = mc_reg_block_of_state(sid);
    const char* name = block < mc_reg_block_count() ? mc_reg_block_name(block) : nullptr;
    if (name != nullptr && mc_block_tag_contains_name(tag, name) != 0) {
        result = 1;
    }
    env->ReleaseStringUTFChars(tag_id, tag);
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_blockTagContains", -1)
}

// 第 138 轮（round 100）：ItemStack.is(TagKey) 真实 vanilla item tag 成员查询。
// itemId 为完整物品 id（"minecraft:oak_log"，由 ShadowItemNames 映射得到）；tagId 为
// "minecraft:logs" 或影子 ItemTags 字段名别名。非 minecraft/未知 tag/未知物品返回 0。
jint JNICALL mc_jni_itemTagContains(JNIEnv* env, jclass, jstring item_id, jstring tag_id) {
    MC_JNI_GUARD_BEGIN
    if (item_id == nullptr || tag_id == nullptr) {
        return 0;
    }
    const char* item = env->GetStringUTFChars(item_id, nullptr);
    if (item == nullptr) {
        return 0;
    }
    const char* tag = env->GetStringUTFChars(tag_id, nullptr);
    if (tag == nullptr) {
        env->ReleaseStringUTFChars(item_id, item);
        return 0;
    }
    const jint hit = mc_item_tag_contains(tag, item) != 0 ? 1 : 0;
    env->ReleaseStringUTFChars(tag_id, tag);
    env->ReleaseStringUTFChars(item_id, item);
    return hit;
    MC_JNI_GUARD_END(env, "mc_jni_itemTagContains", -1)
}

// 第 139 轮（round 101）：Block.asItem() / Item.byBlock 真实 block→item 映射。
// blockIndex → 生成表方块短名 → C++ block_items_data（1166 方块：1025 BlockItem + 141 air；
// 14 个不同名别名如 redstone_wire→redstone、wheat→wheat_seeds）。
// 返回完整物品 id（"minecraft:oak_log" / 无 BlockItem 时 "minecraft:air"）；运行时模组
// 方块/越界返回 NULL（调用方回落 AIR / 模组 BlockItem 关联）。
jstring JNICALL mc_jni_blockItemId(JNIEnv* env, jclass, jint block_index) {
    MC_JNI_GUARD_BEGIN
    if (block_index < 0) {
        return nullptr;
    }
    const uint32_t idx = static_cast<uint32_t>(block_index);
    if (idx >= mc_reg_block_count()) {
        return nullptr;
    }
    const char* short_name = mc_reg_block_name(idx);
    if (short_name == nullptr) {
        return nullptr;
    }
    const char* item = mc_block_item_id(short_name);
    if (item == nullptr) {
        return nullptr;
    }
    return env->NewStringUTF(item);
    MC_JNI_GUARD_END(env, "mc_jni_blockItemId", nullptr)
}

jint JNICALL mc_jni_storeChunkLoaded(JNIEnv* env, jclass, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    const mc_chunk_store* store = mc_store_current();
    if (store == nullptr) {
        return 0;
    }
    return mc_store_chunk_is_loaded(store, static_cast<int>(cx), static_cast<int>(cz)) > 0
               ? 1
               : 0;
    MC_JNI_GUARD_END(env, "mc_jni_storeChunkLoaded", -1)
}

jint JNICALL mc_jni_storeSet_host(JNIEnv* env, jclass cls, jint x, jint y, jint z,
                                  jint state) {
    MC_JNI_GUARD_BEGIN
    if (auto* store = mc_store_current(); store && y >= -64 && y < 320 &&
        state >= 0 && state <= 0xFFFF &&
        ensure_store_chunk(store, x, z) != MC_STORE_CHUNK_LOADED) {
        return 0;
    }
    const jint rc = mc_jni_storeSet(env, cls, x, y, z, state);
    if (rc != 0) {
        (void)mc_world_dirty_mark_block(static_cast<int>(x), static_cast<int>(y),
                                        static_cast<int>(z));
    }
    return rc;
    MC_JNI_GUARD_END(env, "mc_jni_storeSet_host", -1)
}

// ---------------------------------------------------------------------------
//  P1-12：世界群系 / 光照 JNI 接线（NativeBridge.worldBiome* / world*LightAt）
//
//  数据源（都是 native 已有子系统，Java 侧原本读不到的那一段在这里打通）：
//    · 群系：bridge/attrs.cpp 的 mc_attrs_biome()/mc_attrs_biome_name()
//      （mc_attrs_load 解析区块 sections[].biomes 的 4×4×4 单元）。
//      id 0 = 未知/未装载；id→key 反查同一份装载表。
//    · 光照：world/light.cpp 的 mc_light_compute()（读 store 已提交方块的 BFS）。
//      单区块结果 ≈107 KB，按区块**懒计算 + 固定直接映射槽位缓存**：首次查询
//      0.267 ms，之后每次查询只做「槽位比较 + nibble 解包」。绝不每格重算。
//      数据源选择与 chunk_packet 的 play_state 完全一致：存档 26+26 段光照全有
//      才直接用，否则用 store 的真实方块 BFS 重算（不伪造）。
//
//  线程约束（硬，与 worldtime 同款）：attrs 单实例 side 表 / store 覆盖层 / 光照
//  缓存都是 tick 线程独占（连接线程同时在读 store 段内存）。每个入口校验
//  调用线程 == set_host_world_data() 记录的 tick 线程；不等抛
//  IllegalStateException 且不碰任何数据（绝不制造数据竞争）。未接线（默认无
//  store 运行）同样抛 IllegalStateException，绝不返回编造值。
//
//  热路径（mc_jni_worldLightAt）：1 次 JNI + 1 次 acquire 指针加载 + 1 次
//  thread::id 比较 + 1 次槽位比较 + 1 次 light.cpp 的 nibble 读（跨 TU /O2）。
//  理论下限 ≈ 1 次 JNI（≈12 ns）+ 段指针/nibble 解包 ≈ 20~30 ns（实测见 P1-12 报告）。
// ---------------------------------------------------------------------------
// 宿主 Debug 目标是 /Od（逐语句落栈）。世界数据 JNI 包装是"每格/每查询一次"的热路径，
// 这里对这一段显式开优化（Release 下无影响；Debug 下把包装层压到接近裸调用）。
// 取舍声明：本段函数因此不参与 /RTC1 运行时检查（性能优先，语义不依赖 RTC）。
#if defined(_MSC_VER)
#pragma optimize("", on)
#endif
constexpr int kWorldLightSlots = 256; // 直接映射槽位数（2 的幂）

struct HostLightSlot {
    int cx = 0;
    int cz = 0;
    int used = 0;
    // 数据来源：0 = mc_light_compute（BFS），1 = 存档完整光照（load_region）。
    int source = 0;
    struct mc_light_chunk* lc = nullptr;
    mc::lighting::Revisions revisions{};
};

// Two small hot slots for Bukkit queries in DIM-1 and DIM1. Each is owned by
// the tick thread. A cached light field depends on the halo as well as the
// queried chunk. Reuse the exact stamp checked by network lighting.
struct SecondaryLightSlot {
    mc_light_chunk* light = nullptr;
    mc::lighting::LightStamp stamp{};
    int cx = 0, cz = 0;
    bool valid = false;
};

struct HostWorldData {
    SecondaryLightSlot secondary[2];
    struct mc_chunk_store* store = nullptr;
    std::string region_dir; // 光照存档数据源（"" = 只按 store 重算）
    HostLightSlot slots[kWorldLightSlots];
    // 诊断计数（tick 线程写、tick 线程读；只用于自检/证据输出）。
    unsigned long long light_hits = 0;
    unsigned long long light_computes = 0;
    unsigned long long light_from_save = 0;
    unsigned long long light_misses = 0;
    unsigned long long light_failures = 0;
    // 群系侧表装载状态：0 = 未装载（懒装载），1 = 已装载，2 = 装载失败（不再重试）。
    // 懒装载的原因：--store-attach 启动路径不应为"没人查群系"的进程白付 NBT 解析成本；
    // 第一次 worldBiomeAt 在 tick 线程上装载（mc_attrs_load 一次扫描 + 解析）。
    int biome_state = 0;
    int biome_rc = 0;
};

/** 进程内唯一的世界数据通道状态（函数内静态：首次使用时构造，避免全局构造顺序）。 */
HostWorldData& host_world_storage() {
    static HostWorldData data;
    return data;
}

std::atomic<HostWorldData*> g_host_world_data{nullptr};
std::atomic<std::thread::id> g_host_world_data_thread{std::thread::id{}};

// 宿主 Debug 目标是 /Od（逐语句落栈）：JNI 热路径上的普通函数调用每次多 ~5-10 ns。
// 因此对"每格/每次查询都会走"的小函数强制内联（Release 下等价于 inline）。
#if defined(_MSC_VER)
#define MC_HOST_FORCEINLINE __forceinline
#else
#define MC_HOST_FORCEINLINE inline
#endif

/** 抛 IllegalStateException（只在失败路径调用；消息写明方法名与原因）。 */
void world_data_throw(JNIEnv* env, const char* method, const char* reason) noexcept {
    if (env == nullptr) {
        return;
    }
    std::string message = "worldData native ";
    message += method;
    message += " 失败：";
    message += reason;
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls == nullptr) {
        return; // FindClass 已挂起异常：保留它
    }
    env->ThrowNew(cls, message.c_str());
    env->DeleteLocalRef(cls);
}

/** 取世界数据通道；未接线 / 非 tick 线程 -> 抛异常并返回 nullptr。 */
MC_HOST_FORCEINLINE HostWorldData* world_data_for_java(JNIEnv* env, const char* method) noexcept {
    HostWorldData* const wd = g_host_world_data.load(std::memory_order_acquire);
    if (wd == nullptr) {
        world_data_throw(env, method,
                         "宿主 set_host_world_data 未被调用（本进程没有 store 数据源；"
                         "默认无 --store-attach 运行不提供群系/光照数据）");
        return nullptr;
    }
    if (g_host_world_data_thread.load(std::memory_order_acquire) != std::this_thread::get_id()) {
        world_data_throw(env, method,
                         "只允许在 tick 线程调用（attrs side 表 / store / 光照缓存"
                         "都是 tick 线程独占；连接线程/异步线程越界调用会与 tick 线程竞争）");
        return nullptr;
    }
    return wd;
}

/** (cx,cz) -> 槽位下标（Knuth 乘法散列；负数坐标按 uint32 位型散列）。 */
MC_HOST_FORCEINLINE unsigned light_slot_index(int cx, int cz) noexcept {
    const unsigned h = static_cast<unsigned>(cx) * 0x9E3779B1u ^
                       static_cast<unsigned>(cz) * 0x85EBCA77u;
    return (h ^ (h >> 16)) & (kWorldLightSlots - 1);
}

/**
 * 光照查询热路径前半段：直接映射槽位命中检查（2 次 int 比较）。
 * 命中则返回缓存块（*err 不变）；未命中走 host_light_resolve（含 BFS/存档装载）。
 * 强制内联：宿主 Debug 是 /Od，普通函数调用在逐语句落栈下会有 ~10 ns 级开销。
 */
mc_light_chunk* host_light_resolve(HostWorldData& wd, int cx, int cz, int* err) noexcept;

MC_HOST_FORCEINLINE mc_light_chunk* host_light_fast(HostWorldData& wd, int cx, int cz,
                                                    int* err) noexcept {
    HostLightSlot& slot = wd.slots[light_slot_index(cx, cz)];
    if (slot.used != 0 && slot.cx == cx && slot.cz == cz) {
        mc::lighting::Revisions current;
        mc::lighting::revisions(wd.store, cx, cz, current);
        if (slot.revisions == current) {
            ++wd.light_hits;
            return slot.lc;
        }
    }
    return host_light_resolve(wd, cx, cz, err);
}

/**
 * 取 (cx,cz) 区块的逐区块光照缓存；未命中时按需装载/重算并写入槽位。
 * 返回 nullptr 时 *err 为负错误码（-2 = 区块未装载/无数据，-3 = 内部失败）。
 */
mc_light_chunk* host_light_resolve(HostWorldData& wd, int cx, int cz, int* err) noexcept {
    HostLightSlot& slot = wd.slots[light_slot_index(cx, cz)];
    ++wd.light_misses;
    if (wd.store == nullptr || mc_store_has_chunk(wd.store, cx, cz) == 0) {
        *err = MC_LIGHT_AT_NO_DATA;
        return nullptr;
    }
    // The light domain includes every neighbour. A changed or newly
    // resident neighbour can invalidate a previously complete centre.
    mc::lighting::Revisions before;
    mc::lighting::revisions(wd.store, cx, cz, before);
    bool pristine = true;
    for (auto revision : before) pristine &= revision <= 1;
    mc_light_chunk* const lc = mc_light_create();
    if (lc == nullptr) {
        *err = -3;
        ++wd.light_failures;
        return nullptr;
    }
    int source = 0;
    bool ready = false;
    if (pristine && !wd.region_dir.empty()) {
        const int load_rc = mc_light_load_region(lc, wd.region_dir.c_str(), cx, cz);
        const bool complete =
            load_rc == MC_LIGHT_OK &&
            (mc_light_flags(lc) & (MC_LIGHT_ALL_SKY | MC_LIGHT_ALL_BLOCK)) ==
                (MC_LIGHT_ALL_SKY | MC_LIGHT_ALL_BLOCK);
        if (complete) {
            source = 1;
            ready = true;
            ++wd.light_from_save;
        }
    }
    if (!ready) {
        // 存档光照不完整（fixture/Starlight 只写部分段）→ 用 store 真实方块 BFS 重算。
        if (mc_light_compute(lc, wd.store, cx, cz) != MC_LIGHT_OK) {
            mc_light_destroy(lc);
            *err = MC_LIGHT_AT_NO_DATA;
            ++wd.light_failures;
            return nullptr;
        }
        ++wd.light_computes;
    }
    if (slot.lc != nullptr) {
        mc_light_destroy(slot.lc); // 直接映射冲突：淘汰旧槽位（下次查询重算）
    }
    slot.cx = cx;
    slot.cz = cz;
    mc::lighting::revisions(wd.store, cx, cz, slot.revisions);
    slot.used = slot.revisions == before;
    slot.source = source;
    slot.lc = lc;
    return lc;
}

/** 群系 side 表懒装载：首次查询时 mc_attrs_load 一次（tick 线程）。 */
MC_HOST_FORCEINLINE bool host_biomes_ensure(HostWorldData& wd) noexcept {
    if (wd.biome_state == 1) {
        return true;
    }
    if (wd.biome_state == 2) {
        return false; // 已失败过：不每次查询都重扫 region 目录
    }
    if (wd.store == nullptr || wd.region_dir.empty()) {
        wd.biome_state = 2;
        wd.biome_rc = 1;
        return false;
    }
    mc_attrs_stats stats{};
    wd.biome_rc = mc_attrs_load(wd.store, wd.region_dir.c_str(), &stats);
    wd.biome_state = (wd.biome_rc == 0) ? 1 : 2;
    return wd.biome_state == 1;
}

// The attached primary store may be flat while DIM-1 and DIM1 are generated.
mc_chunk_store* locate_store(HostWorldData* wd, int dim) {
    if (!wd || !wd->store || dim < 0 || dim > 2) return nullptr;
    if (mc_store_dimension(wd->store) == dim) return wd->store;
    return mc_store_dimension_store(dim);
}

jlongArray JNICALL mc_jni_worldBiomeSource(JNIEnv* env, jclass, jint dimension) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldBiomeSource(...)"), dimension);
    int ids[mc::biomeoverrides::kBiomeCount]{};
    const int count = mc::worldgen::biome_source_ids(store, ids);
    if (count <= 0) return nullptr;
    jlong values[std::size(ids) + 1]{mc_store_worldgen_seed(store)};
    std::copy_n(ids, count, values + 1);
    const auto result = env->NewLongArray(count + 1);
    if (result) env->SetLongArrayRegion(result, 0, count + 1, values);
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldBiomeSource", nullptr)
}

jint JNICALL mc_jni_worldSampleBiome(JNIEnv* env, jclass, jlong seed, jint dim, jint x, jint z) {
    MC_JNI_GUARD_BEGIN
    return mc::worldgen::sample_biome_source(seed, dim, x, z);
    MC_JNI_GUARD_END(env, "mc_jni_worldSampleBiome", -1)
}

jintArray JNICALL mc_jni_worldFindBiome(JNIEnv* env, jclass, jlong seed, jint dim,
                                        jint x, jint z, jint radius, jint spacing, jintArray candidates) {
    MC_JNI_GUARD_BEGIN
    if (!candidates) return nullptr;
    const jsize count = env->GetArrayLength(candidates);
    if (count < 1 || count > mc::biomeoverrides::kBiomeCount) return nullptr;
    jint input[mc::biomeoverrides::kBiomeCount]{};
    env->GetIntArrayRegion(candidates, 0, count, input);
    if (env->ExceptionCheck()) return nullptr;
    int ids[mc::biomeoverrides::kBiomeCount]{}, found[3]{};
    std::copy_n(input, count, ids);
    if (!mc::worldgen::search_biome_source(seed, dim, x, z, radius, spacing,
            std::span<const int>(ids, static_cast<std::size_t>(count)), found)) return nullptr;
    const jint values[] = {found[0], found[1], found[2]};
    const auto result = env->NewIntArray(3);
    if (result) env->SetIntArrayRegion(result, 0, 3, values);
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldFindBiome", nullptr)
}

jintArray JNICALL mc_jni_worldLocateBiome(JNIEnv* env, jclass, jint wire_id, jint origin_x,
                                          jint origin_y, jint origin_z, jint radius, jint dim) {
    MC_JNI_GUARD_BEGIN
    auto* wd = world_data_for_java(env, "worldLocateBiome(...)");
    auto* store = locate_store(wd, dim);
    if (!store || radius < 16 || radius > 4096) return nullptr;
    if (dim == 0 && !host_biomes_ensure(*wd)) return nullptr;
    int result[4]{};
    const int rc = mc_worldgen_locate_biome_store(store, wire_id, origin_x, origin_y, origin_z,
                                                  radius, result);
    if (rc < 0) return nullptr;
    jintArray out = env->NewIntArray(5);
    if (!out) return nullptr;
    const jint vals[] = {rc == 0 ? 1 : 0, result[0], result[1], result[2], result[3]};
    env->SetIntArrayRegion(out, 0, 5, vals);
    return out;
    MC_JNI_GUARD_END(env, "mc_jni_worldLocateBiome", nullptr)
}

jstring JNICALL mc_jni_worldBiomeWireKey(JNIEnv* env, jclass, jint wire_id) {
    MC_JNI_GUARD_BEGIN
    const auto* key = mc_worldgen_biome_key(wire_id);
    return key ? env->NewStringUTF(key) : nullptr;
    MC_JNI_GUARD_END(env, "mc_jni_worldBiomeWireKey", nullptr)
}

jintArray JNICALL mc_jni_worldLocateStructure(JNIEnv* env, jclass, jint kind,
                                              jint origin_x, jint origin_z,
                                              jint radius, jint dimension) {
    MC_JNI_GUARD_BEGIN
    const int expected = mc_worldgen_locate_structure_dim(kind);
    if (expected < 0 || radius < 16 || radius > 4096 ||
        origin_x < -30000000 || origin_x > 30000000 || origin_z < -30000000 ||
        origin_z > 30000000) return nullptr;
    auto* store = locate_store(world_data_for_java(env, "worldLocateStructure(...)"), dimension);
    if (!store) return nullptr;
    const bool enabled = mc_store_worldgen_enabled(store) != 0;
    const bool matches = dimension == expected;
    int x = 0, z = 0;
    const bool found = enabled && matches &&
        mc_worldgen_locate_structure(mc_store_worldgen_seed(store), dimension, kind, origin_x,
                                     origin_z, radius, &x, &z) == 0;
    jintArray out = env->NewIntArray(4);
    if (!out) return nullptr;
    const jint flags = (enabled ? 1 : 0) | (matches ? 2 : 0) | (expected << 8);
    const jint vals[] = {found ? 1 : 0, x, z, flags};
    env->SetIntArrayRegion(out, 0, 4, vals);
    return out;
    MC_JNI_GUARD_END(env, "mc_jni_worldLocateStructure", nullptr)
}

jint JNICALL mc_jni_worldBiomeWireAt(JNIEnv* env, jclass, jint dimension, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldBiomeWireAt(...)"), dimension);
    return mc_worldgen_biome_at_store(store, x, y, z);
    MC_JNI_GUARD_END(env, "mc_jni_worldBiomeWireAt", -1)
}

jint JNICALL mc_jni_worldBiomeAt(JNIEnv* env, jclass, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldBiomeAt(int,int,int)");
    if (wd == nullptr) {
        return 0;
    }
    if (!host_biomes_ensure(*wd)) {
        return 0; // 无群系数据：Java 侧明确 UOE（0 = 未知，绝不是合法 biome id）
    }
    // Retain local IDs for custom saved biomes and the hot, unmodified path.
    if (mc::biomeoverrides::chunk_count(wd->store) == 0) {
        const auto local = mc_attrs_biome(wd->store, x, y, z);
        if (local) return static_cast<jint>(local);
    }
    const int wire = mc_worldgen_biome_at_store(wd->store, x, y, z);
    return static_cast<jint>(wire >= 0 ? mc_attrs_local_id_for_wire(wd->store, wire)
                                       : mc_attrs_biome(wd->store, x, y, z));
    MC_JNI_GUARD_END(env, "mc_jni_worldBiomeAt", 0)
}

// doMobSpawning（round 129）：自然刷怪门控 getter/setter。
// 只影响 mc_mobs_tick 的自然刷怪分支；/summon 与已有 mob 的 AI/近战不受影响。
jboolean JNICALL mc_jni_mobsNaturalSpawning(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return mc_mobs_natural_spawning() != 0 ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_mobsNaturalSpawning", JNI_FALSE)
}

void JNICALL mc_jni_mobsSetNaturalSpawning(JNIEnv* env, jclass, jboolean enable) {
    MC_JNI_GUARD_BEGIN
    mc_mobs_set_natural_spawning(enable == JNI_TRUE ? 1 : 0);
    MC_JNI_GUARD_END_VOID(env, "mc_jni_mobsSetNaturalSpawning")
}

// doMobLoot（round 130）：玩家击杀 mob 掉落门控 getter/setter。
// 只影响 spawn_drops_for；击杀/伤害/移除/击退/已有掉落物不变。
jboolean JNICALL mc_jni_mobsLootEnabled(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return mc_mobs_loot_enabled() != 0 ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_mobsLootEnabled", JNI_FALSE)
}

void JNICALL mc_jni_mobsSetLootEnabled(JNIEnv* env, jclass, jboolean enable) {
    MC_JNI_GUARD_BEGIN
    mc_mobs_set_loot_enabled(enable == JNI_TRUE ? 1 : 0);
    MC_JNI_GUARD_END_VOID(env, "mc_jni_mobsSetLootEnabled")
}

// doFireTick（round 131）：worldplay 火方块刻门控 getter/setter（仅 tick 线程）。
jboolean JNICALL mc_jni_worldplayDoFireTick(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return mc_worldplay_do_fire_tick() != 0 ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldplayDoFireTick", JNI_FALSE)
}

void JNICALL mc_jni_worldplaySetDoFireTick(JNIEnv* env, jclass, jboolean enable) {
    MC_JNI_GUARD_BEGIN
    mc_worldplay_set_do_fire_tick(enable == JNI_TRUE ? 1 : 0);
    mc::net::play_store_fire_spread_radius(mc_worldplay_fire_spread_radius());
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldplaySetDoFireTick")
}

static mc::rules::Id gameplay_rule_id(JNIEnv* env, jstring path) {
    if (!path || env->GetStringLength(path) > 96) return mc::rules::Id::Count;
    const char* utf = env->GetStringUTFChars(path, nullptr);
    if (!utf) return mc::rules::Id::Count;
    const auto id = mc::rules::find(utf);
    env->ReleaseStringUTFChars(path, utf);
    return id;
}

jint JNICALL mc_jni_worldLiveRule(JNIEnv* env, jclass, jstring path) {
    MC_JNI_GUARD_BEGIN
    return mc::rules::get(gameplay_rule_id(env, path));
    MC_JNI_GUARD_END(env, "mc_jni_worldLiveRule", -1)
}

jboolean JNICALL mc_jni_worldSetLiveRule(JNIEnv* env, jclass, jstring path, jint value) {
    MC_JNI_GUARD_BEGIN
    return mc::rules::set(gameplay_rule_id(env, path), value) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldSetLiveRule", JNI_FALSE)
}

jint JNICALL mc_jni_worldplayFireSpreadRadius(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return static_cast<jint>(mc_worldplay_fire_spread_radius());
    MC_JNI_GUARD_END(env, "mc_jni_worldplayFireSpreadRadius", 128)
}

jboolean JNICALL mc_jni_worldplaySetFireSpreadRadius(JNIEnv* env, jclass, jint radius) {
    MC_JNI_GUARD_BEGIN
    if (mc_worldplay_set_fire_spread_radius(radius) != 0) return JNI_FALSE;
    mc::net::play_store_fire_spread_radius(radius);
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldplaySetFireSpreadRadius", JNI_FALSE)
}

// randomTickSpeed（round 132）：worldplay 随机刻每段采样数 getter/setter。
jint JNICALL mc_jni_worldplayRandomTickSpeed(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return static_cast<jint>(mc_worldplay_random_tick_speed());
    MC_JNI_GUARD_END(env, "mc_jni_worldplayRandomTickSpeed", -1)
}

jboolean JNICALL mc_jni_worldplaySetRandomTickSpeed(JNIEnv* env, jclass, jint speed) {
    MC_JNI_GUARD_BEGIN
    return mc_worldplay_set_random_tick_speed(static_cast<int>(speed)) == 0
               ? JNI_TRUE
               : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldplaySetRandomTickSpeed", JNI_FALSE)
}

// pvp（round 133）：玩家间近战门控 getter/setter（真实 combat_net_tick 拦截）。
jboolean JNICALL mc_jni_worldPvpEnabled(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return mc_acceptor_pvp() != 0 ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldPvpEnabled", JNI_FALSE)
}

void JNICALL mc_jni_worldSetPvp(JNIEnv* env, jclass, jboolean enable) {
    MC_JNI_GUARD_BEGIN
    mc_acceptor_set_pvp(enable == JNI_TRUE ? 1 : 0);
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldSetPvp")
}

// doTileDrops（round 140）：玩家破坏方块的方块本体掉落门控 getter/setter。
jboolean JNICALL mc_jni_worldDoTileDrops(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return mc_acceptor_do_tile_drops() != 0 ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldDoTileDrops", JNI_FALSE)
}

void JNICALL mc_jni_worldSetDoTileDrops(JNIEnv* env, jclass, jboolean enable) {
    MC_JNI_GUARD_BEGIN
    mc_acceptor_set_do_tile_drops(enable == JNI_TRUE ? 1 : 0);
    MC_JNI_GUARD_END_VOID(env, "mc_jni_worldSetDoTileDrops")
}

// 运行期 gamerules 持久化（round 146）：max_block_modifications 镜像。
void JNICALL mc_jni_mirrorMaxBlockModifications(JNIEnv* env, jclass, jint limit) {
    MC_JNI_GUARD_BEGIN
    mc_acceptor_set_max_block_modifications(static_cast<int>(limit));
    MC_JNI_GUARD_END_VOID(env, "mc_jni_mirrorMaxBlockModifications")
}

// 运行期 gamerules 持久化（round 145）：Java 死亡规则镜像（关停写入 level.dat 用）。
void JNICALL mc_jni_mirrorDeathRules(JNIEnv* env, jclass, jboolean keep_inventory,
                                     jboolean immediate_respawn) {
    MC_JNI_GUARD_BEGIN
    mc_acceptor_set_death_rules(keep_inventory == JNI_TRUE ? 1 : 0,
                                immediate_respawn == JNI_TRUE ? 1 : 0);
    MC_JNI_GUARD_END_VOID(env, "mc_jni_mirrorDeathRules")
}

void JNICALL mc_jni_mirrorNaturalRegeneration(JNIEnv* env, jclass, jboolean enabled) {
    MC_JNI_GUARD_BEGIN
    mc::net::play_store_natural_regeneration(enabled == JNI_TRUE);
    MC_JNI_GUARD_END_VOID(env, "mc_jni_mirrorNaturalRegeneration")
}

// doImmediateRespawn（round 144）：Java 死亡处理完成后请求自动重生。
void JNICALL mc_jni_requestImmediateRespawn(JNIEnv* env, jclass, jint entity_id) {
    MC_JNI_GUARD_BEGIN
    mc_acceptor_request_immediate_respawn(static_cast<int>(entity_id));
    MC_JNI_GUARD_END_VOID(env, "mc_jni_requestImmediateRespawn")
}

// /tp 服务端位置持久化（round 143）：Java noteServerTeleport 主动推送坐标到 native
// 待采纳队列（tick_world 开头采纳进 PlaySlot::position + 连接线程同步 PlayRuntime）。
jint JNICALL mc_jni_sendServerTeleport(JNIEnv* env, jclass, jint entity, jint id,
        jdouble x, jdouble y, jdouble z, jfloat yaw, jfloat pitch, jint relatives) {
    MC_JNI_GUARD_BEGIN
    return id > 0 ? mc::net::send_server_teleport(entity, id, x, y, z, yaw, pitch, relatives) : -1;
    MC_JNI_GUARD_END(env, "mc_jni_sendServerTeleport", -1)
}

void JNICALL mc_jni_serverTeleport(JNIEnv* env, jclass, jint entity_id, jdouble x,
                                   jdouble y, jdouble z, jdouble yaw, jdouble pitch) {
    MC_JNI_GUARD_BEGIN
    mc_acceptor_note_server_teleport(static_cast<int>(entity_id), static_cast<double>(x),
                                     static_cast<double>(y), static_cast<double>(z),
                                     static_cast<double>(yaw), static_cast<double>(pitch));
    MC_JNI_GUARD_END_VOID(env, "mc_jni_serverTeleport")
}

// /data get block（round 134）：容器 BE 只读 NBT 视图（SNBT）。
// 返回 "OK:<snbt>" / "NOT_BE" / "UNSUPPORTED:<id>" / "ERROR:<msg>"。
mc_chunk_store* command_container_store(JNIEnv* env, const char* caller, jint dim,
                                        jint x, jint y, jint z) {
    if (dim < 0 || dim > 2 || y < (dim == 0 ? -64 : 0) || y >= (dim == 0 ? 320 : 256) ||
        x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000) return nullptr;
    return locate_store(world_data_for_java(env, caller), dim);
}

// A one-shot companion to the fixed ABI table. No additional bridge call
// is made when a plugin looks up a recipe or when a furnace advances.
jbyteArray JNICALL mc_jni_cookingRecipes(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    mc::net::WriteBuffer buffer;
    const auto text = [&](std::string_view value) {
        if (value.size() > UINT16_MAX) return false;
        buffer.append_u16(static_cast<std::uint16_t>(value.size()));
        if (!value.empty()) buffer.append(reinterpret_cast<const std::uint8_t*>(value.data()), value.size());
        return true;
    };
    const auto& index = mc::recipes::crafting_index();
    const auto* rows = mc_datapack_recipe_records();
    const int n = mc_datapack_recipe_count();
    if (n && !rows) return nullptr;
    for (int i = 0; i < n; ++i) {
        const auto& row = rows[i];
        std::string_view type(row.info.type);
        if (type.starts_with("minecraft:")) type.remove_prefix(10);
        if ((type != "smelting" && type != "blasting" && type != "smoking" &&
             type != "campfire_cooking") || row.info.ingredient_count != 1) continue;
        const auto* details = index.details(row.info);
        const int fallback = type == "campfire_cooking" ? 600 : type == "smelting" ? 200 : 100;
        if (!text(row.info.id)) return nullptr;
        buffer.append_i32(details && details->cooking_time ? details->cooking_time : fallback);
        buffer.append_i32(std::bit_cast<std::int32_t>(details ? details->experience : 0.0f));
        if (!text(details ? std::string_view(details->group) : std::string_view{}) ||
            !text(details ? std::string_view(details->category) : std::string_view{})) return nullptr;
        if (details && !details->choices[0].empty()) {
            const auto& options = details->choices[0];
            if (options.size() > UINT16_MAX) return nullptr;
            buffer.append_u16(static_cast<std::uint16_t>(options.size()));
            for (const auto& option : options) if (!text(option)) return nullptr;
        } else {
            buffer.append_u16(1);
            if (!text(row.ingredients[0])) return nullptr;
        }
        const auto json = index.result_components(row.info);
        buffer.append_i32(static_cast<std::int32_t>(json.size()));
        if (!json.empty()) buffer.append(reinterpret_cast<const std::uint8_t*>(json.data()), json.size());
        if (buffer.size() > 64U * 1024U * 1024U) return nullptr;
    }
    const auto size = static_cast<jsize>(buffer.size());
    auto result = env->NewByteArray(size);
    if (result && size) env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(buffer.data()));
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_cookingRecipes", nullptr)
}

jboolean JNICALL mc_jni_canCook(JNIEnv* env, jclass, jint item, jint kind) {
    MC_JNI_GUARD_BEGIN
    return furnace_item_is_smeltable_id(item, kind) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_canCook", JNI_FALSE)
}

jbyteArray JNICALL mc_jni_worldTileInventory(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                           jboolean joined, jlong first, jlong second, jbyteArray updates) {
    MC_JNI_GUARD_BEGIN
    auto* store = command_container_store(env, "worldTileInventory", dim, x, y, z);
    if (!store || first < 0 || second < 0 || (second && !joined)) return nullptr;
    mc::containers::TileRequest request{};
    request.joined = joined != JNI_FALSE;
    request.revisions = {static_cast<mc::containers::Revision>(first),
                         static_cast<mc::containers::Revision>(second)};
    std::optional<mc::net::tile::EditBuffer> buffer;
    if (updates) {
        const jsize n = env->GetArrayLength(updates);
        if (n <= 0 || static_cast<std::size_t>(n) > mc::net::tile::kEditLimit) return nullptr;
        std::vector<std::uint8_t> bytes(static_cast<std::size_t>(n));
        env->GetByteArrayRegion(updates, 0, n, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck() || !buffer.emplace().decode(bytes, request)) return nullptr;
    }
    mc::containers::TileView view;
    if (mc::containers::tile_inventory(store, {x, y, z}, request, view) != mc::containers::Status::ok)
        return nullptr;
    mc::net::WriteBuffer encoded;
    if (!mc::net::tile::encode(view, encoded)) return nullptr;
    const jsize n = static_cast<jsize>(encoded.size());
    auto result = env->NewByteArray(n);
    if (result && n) env->SetByteArrayRegion(result, 0, n, reinterpret_cast<const jbyte*>(encoded.data()));
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldTileInventory", nullptr)
}

jstring read_block_data(JNIEnv* env, jint dim, jint x, jint y, jint z, jlongArray version) {
    auto* store = command_container_store(env, "worldBlockData", dim, x, y, z);
    if (!store) return nullptr;
    char buf[8192];
    char id[128];
    char err[256];
    std::uint64_t revision = 0;
    int slots = 0;
    const auto read = [&](char* out, int capacity) {
        return mc_be_data_snbt_versioned(store, x, y, z, out, capacity, id,
                static_cast<int>(sizeof(id)), err, static_cast<int>(sizeof(err)),
                &revision, &slots);
    };
    int rc = read(buf, static_cast<int>(sizeof(buf)));
    std::vector<char> big;
    if (rc == -2) {
        big.resize(65536);
        rc = read(big.data(), static_cast<int>(big.size()));
    }
    if (rc == 0) {
        if (version != nullptr) {
            const jlong metadata[2] = {static_cast<jlong>(revision), static_cast<jlong>(slots)};
            env->SetLongArrayRegion(version, 0, 2, metadata);
            if (env->ExceptionCheck()) return nullptr;
        }
        std::string s = "OK:";
        s += big.empty() ? buf : big.data();
        return env->NewStringUTF(s.c_str());
    }
    if (rc == 1) {
        return env->NewStringUTF("NOT_BE");
    }
    if (rc == 2) {
        std::string s = "UNSUPPORTED:";
        s += id;
        return env->NewStringUTF(s.c_str());
    }
    std::string s = "ERROR:";
    s += err[0] != '\0' ? err : "read failed";
    return env->NewStringUTF(s.c_str());
}

jstring JNICALL mc_jni_worldBlockData(JNIEnv* env, jclass, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    return read_block_data(env, 0, x, y, z, nullptr);
    MC_JNI_GUARD_END(env, "mc_jni_worldBlockData", nullptr)
}

jstring JNICALL mc_jni_worldContainerReadInDimension(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                         jlongArray version) {
    MC_JNI_GUARD_BEGIN
    if (version && env->GetArrayLength(version) != 2) return nullptr;
    return read_block_data(env, dim, x, y, z, version);
    MC_JNI_GUARD_END(env, "mc_jni_worldContainerReadInDimension", nullptr)
}

jstring JNICALL mc_jni_worldContainerRead(JNIEnv* env, jclass klass, jint x, jint y, jint z,
                                         jlongArray version) {
    if (!version) return nullptr;
    return mc_jni_worldContainerReadInDimension(env, klass, 0, x, y, z, version);
}

jint command_container_commit(JNIEnv* env, jint dim, jint x, jint y, jint z, jlong revision,
                              jobjectArray ids, jintArray counts, jintArray sources,
                              jobjectArray payloads) {
    MC_JNI_GUARD_BEGIN
    constexpr int kSlots = mc::containers::kMaxSlots;
    if (!ids || !counts || !sources) return -1;
    const int n = env->GetArrayLength(ids);
    if (n <= 0 || n > kSlots || env->GetArrayLength(counts) != n ||
        env->GetArrayLength(sources) != n || (payloads && env->GetArrayLength(payloads) != n)) return -1;
    auto* store = command_container_store(env, "worldContainerCommit", dim, x, y, z);
    if (!store) return -1;
    std::array<jint, kSlots> amounts{}, origins{};
    env->GetIntArrayRegion(counts, 0, n, amounts.data());
    if (env->ExceptionCheck()) return -1;
    env->GetIntArrayRegion(sources, 0, n, origins.data());
    if (env->ExceptionCheck()) return -1;
    std::array<std::string, kSlots> names;
    std::array<mc_container_command_slot, kSlots> edits{};
    for (int i = 0; i < n; ++i) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(ids, i));
        if (env->ExceptionCheck()) return -1;
        if (item) {
            const auto length = env->GetStringLength(item);
            if (length > 65535) return -1;
            names[i].resize(static_cast<std::size_t>(env->GetStringUTFLength(item)));
            env->GetStringUTFRegion(item, 0, length, names[i].data());
            env->DeleteLocalRef(item);
            if (env->ExceptionCheck()) return -1;
        }
        edits[i] = {names[i].c_str(), amounts[i], origins[i]};
    }
    const auto version = static_cast<std::uint64_t>(revision);
    if (!payloads) return mc_container_commit_items(store, x, y, z, version, edits.data(), n);
    std::array<std::vector<unsigned char>, kSlots> buffers;
    std::array<mc_container_component_view, kSlots> views{};
    int budget = MC_CONTAINER_COMMAND_MAX_PAYLOAD;
    for (int i = 0; i < n; ++i) {
        auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(payloads, i));
        if (env->ExceptionCheck()) return -1;
        if (!bytes) continue;
        const int length = env->GetArrayLength(bytes);
        if (length > budget || (length > 0 && (amounts[i] <= 0 || origins[i] != -1))) {
            env->DeleteLocalRef(bytes);
            return -1;
        }
        budget -= length;
        if (length > 0) {
            buffers[i].resize(static_cast<std::size_t>(length));
            env->GetByteArrayRegion(bytes, 0, length, reinterpret_cast<jbyte*>(buffers[i].data()));
            views[i] = {buffers[i].data(), length};
        }
        env->DeleteLocalRef(bytes);
        if (env->ExceptionCheck()) return -1;
    }
    return mc_container_commit_items_with_payloads(store, x, y, z, version, edits.data(), n, views.data());
    MC_JNI_GUARD_END(env, "mc_jni_worldContainerCommitInDimension", -1)
}

jint JNICALL mc_jni_worldContainerCommitInDimension(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                         jlong revision, jobjectArray ids, jintArray counts,
                                         jintArray sources) {
    return command_container_commit(env, dim, x, y, z, revision, ids, counts, sources, nullptr);
}

jint JNICALL mc_jni_worldContainerCommitWithPayloads(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                         jlong revision, jobjectArray ids, jintArray counts,
                                         jintArray sources, jobjectArray payloads) {
    if (!payloads) return -1;
    return command_container_commit(env, dim, x, y, z, revision, ids, counts, sources, payloads);
}

jint JNICALL mc_jni_worldContainerCommit(JNIEnv* env, jclass klass, jint x, jint y, jint z,
                                         jlong revision, jobjectArray ids, jintArray counts,
                                         jintArray sources) {
    return mc_jni_worldContainerCommitInDimension(env, klass, 0, x, y, z, revision, ids, counts, sources);
}

jbyteArray JNICALL mc_jni_worldContainerPayloadInDimension(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                                jlong revision, jint slot) {
    MC_JNI_GUARD_BEGIN
    auto* store = command_container_store(env, "worldContainerPayload", dim, x, y, z);
    if (!store) return nullptr;
    const auto version = static_cast<std::uint64_t>(revision);
    std::array<unsigned char, 1024> local;
    const int n = mc_container_command_payload(store, x, y, z, version, slot, local.data(),
                                                static_cast<int>(local.size()));
    if (n < 0 || n > MC_CONTAINER_COMMAND_MAX_PAYLOAD) return nullptr;
    const unsigned char* data = local.data();
    std::vector<unsigned char> large;
    if (static_cast<std::size_t>(n) > local.size()) {
        large.resize(static_cast<std::size_t>(n));
        if (mc_container_command_payload(store, x, y, z, version, slot, large.data(), n) != n) {
            return nullptr;
        }
        data = large.data();
    }
    jbyteArray result = env->NewByteArray(n);
    if (result && n > 0) env->SetByteArrayRegion(result, 0, n, reinterpret_cast<const jbyte*>(data));
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldContainerPayloadInDimension", nullptr)
}

jbyteArray JNICALL mc_jni_worldContainerPayload(JNIEnv* env, jclass klass, jint x, jint y, jint z,
                                                jlong revision, jint slot) {
    return mc_jni_worldContainerPayloadInDimension(env, klass, 0, x, y, z, revision, slot);
}

jint JNICALL mc_jni_worldContainerReplaceInDimension(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                          jlong revision, jint slot, jstring id, jint count,
                                          jbyteArray payload) {
    MC_JNI_GUARD_BEGIN
    auto* store = command_container_store(env, "worldContainerReplace", dim, x, y, z);
    if (!store || !payload) return -1;
    const int n = env->GetArrayLength(payload);
    if (n < 0 || n > MC_CONTAINER_COMMAND_MAX_PAYLOAD) return -1;
    std::string name;
    if (id) {
        const auto length = env->GetStringLength(id);
        if (length > 65535) return -1;
        name.resize(static_cast<std::size_t>(env->GetStringUTFLength(id)));
        env->GetStringUTFRegion(id, 0, length, name.data());
        if (env->ExceptionCheck()) return -1;
    }
    std::vector<unsigned char> bytes(static_cast<std::size_t>(n));
    if (n > 0) {
        env->GetByteArrayRegion(payload, 0, n, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return -1;
    }
    return mc_container_command_replace(store, x, y, z, static_cast<std::uint64_t>(revision),
                                        slot, name.c_str(), count, bytes.data(), n);
    MC_JNI_GUARD_END(env, "mc_jni_worldContainerReplaceInDimension", -1)
}

jint JNICALL mc_jni_worldContainerReplace(JNIEnv* env, jclass klass, jint x, jint y, jint z,
                                          jlong revision, jint slot, jstring id, jint count,
                                          jbyteArray payload) {
    return mc_jni_worldContainerReplaceInDimension(env, klass, 0, x, y, z, revision, slot, id, count, payload);
}

jint JNICALL mc_jni_worldContainerCopyInDimension(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                       jlong revision, jint slot, jint sx, jint sy, jint sz,
                                       jlong source_revision, jint source_slot) {
    MC_JNI_GUARD_BEGIN
    auto* store = command_container_store(env, "worldContainerCopy", dim, x, y, z);
    if (!store) return -1;
    if (sy < (dim == 0 ? -64 : 0) || sy >= (dim == 0 ? 320 : 256) ||
        sx < -30000000 || sx >= 30000000 || sz < -30000000 || sz >= 30000000) return -1;
    return mc_container_command_copy(store, x, y, z, static_cast<std::uint64_t>(revision),
                                     slot, sx, sy, sz, static_cast<std::uint64_t>(source_revision),
                                     source_slot);
    MC_JNI_GUARD_END(env, "mc_jni_worldContainerCopyInDimension", -1)
}

jint JNICALL mc_jni_worldContainerCopy(JNIEnv* env, jclass klass, jint x, jint y, jint z,
                                       jlong revision, jint slot, jint sx, jint sy, jint sz,
                                       jlong source_revision, jint source_slot) {
    return mc_jni_worldContainerCopyInDimension(env, klass, 0, x, y, z, revision, slot, sx, sy, sz, source_revision, source_slot);
}

jint JNICALL mc_jni_blockTagKnown(JNIEnv* env, jclass, jstring tag_id) {
    MC_JNI_GUARD_BEGIN
    if (!tag_id) return 0;
    const char* tag = env->GetStringUTFChars(tag_id, nullptr);
    if (!tag) return 0;
    const auto known = mc_block_tag_is_known(tag);
    env->ReleaseStringUTFChars(tag_id, tag);
    return known;
    MC_JNI_GUARD_END(env, "mc_jni_blockTagKnown", -1)
}

jint JNICALL mc_jni_worldReadCommandBlocks(JNIEnv* env, jclass, jint dim,
        jint x, jint y, jint z, jint nx, jint ny, jint nz, jlongArray out) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldReadCommandBlocks"), dim);
    if (!store) return mc::command::unloaded;
    if (!out) return mc::command::invalid;
    const int length = env->GetArrayLength(out);
    if (length <= 0 || length > mc::command::kReadWords * mc::command::kMaxCells) {
        return mc::command::invalid;
    }
    std::vector<std::int64_t> data(static_cast<std::size_t>(length));
    const int count = mc_command_blocks_read(store, x, y, z, nx, ny, nz, data.data(), length);
    if (count > 0) {
        auto* target = env->GetPrimitiveArrayCritical(out, nullptr);
        if (!target) return mc::command::capacity;
        std::memcpy(target, data.data(),
                    static_cast<std::size_t>(count) * mc::command::kReadWords * sizeof(jlong));
        env->ReleasePrimitiveArrayCritical(out, target, 0);
    }
    return count;
    MC_JNI_GUARD_END(env, "mc_jni_worldReadCommandBlocks", mc::command::capacity)
}

static jint apply_command_batch(JNIEnv* env, jint dim, jlongArray rows, jint count,
                                jboolean destroy, jbyteArray entities) {
    auto* store = locate_store(world_data_for_java(env, "worldApplyCommandBlocks"), dim);
    if (!store) return mc::command::unloaded;
    if (!rows || count < 1 || count > mc::command::kMaxEdits ||
        env->GetArrayLength(rows) < count * mc::command::kEditWords) return mc::command::invalid;
    std::vector<std::int64_t> data(static_cast<std::size_t>(count) * mc::command::kEditWords);
    static_assert(sizeof(jlong) == sizeof(std::int64_t));
    auto* source = env->GetPrimitiveArrayCritical(rows, nullptr);
    if (!source) return mc::command::capacity;
    std::memcpy(data.data(), source, data.size() * sizeof(jlong));
    env->ReleasePrimitiveArrayCritical(rows, source, JNI_ABORT);
    if (!entities) {
        return mc_command_blocks_apply(store, data.data(), count, destroy == JNI_TRUE ? 1 : 0);
    }
    const auto size = env->GetArrayLength(entities);
    if (size < 1 || size > mc::command::kTemplateBytes) return mc::command::invalid_entity;
    std::vector<std::uint8_t> payload(static_cast<std::size_t>(size));
    env->GetByteArrayRegion(entities, 0, size, reinterpret_cast<jbyte*>(payload.data()));
    if (env->ExceptionCheck()) return mc::command::invalid_entity;
    return mc_command_templates_apply(store, data.data(), count, payload.data(), size);
}

jboolean JNICALL mc_jni_worldBreakNaturally(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
        jint before, jint after, jlong generation, jint sibling, jintArray stacks, jobjectArray patches,
        jint xp, jint effect) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldBreakNaturally"), dim);
    if (!store || !stacks || !patches || generation < 0) return JNI_FALSE;
    const int n = env->GetArrayLength(patches);
    if (n > mc::net::kMaxNaturalDrops || env->GetArrayLength(stacks) != 2 * n) return JNI_FALSE;
    std::array<jint, 2 * mc::net::kMaxNaturalDrops> rows;
    if (n) env->GetIntArrayRegion(stacks, 0, n * 2, rows.data());
    if (env->ExceptionCheck()) return JNI_FALSE;
    std::vector<mc::net::NaturalDrop> drops(static_cast<std::size_t>(n));
    for (int i = 0; i < n; ++i) {
        auto& drop = drops[i];
        drop.item = rows[i*2];
        drop.count = rows[i*2 + 1];
        auto patch = static_cast<jbyteArray>(env->GetObjectArrayElement(patches, i));
        if (env->ExceptionCheck()) return JNI_FALSE;
        if (!patch) continue;
        const auto size = env->GetArrayLength(patch);
        if (size > mc::net::kMaxNaturalPatch) {
            env->DeleteLocalRef(patch);
            return JNI_FALSE;
        }
        drop.patch.resize(static_cast<std::size_t>(size));
        if (size) env->GetByteArrayRegion(patch, 0, size, reinterpret_cast<jbyte*>(drop.patch.data()));
        env->DeleteLocalRef(patch);
        if (env->ExceptionCheck()) return JNI_FALSE;
    }
    return mc::net::break_naturally(store, x, y, z, before, after, generation,
                                    sibling, drops, xp, effect) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldBreakNaturally", JNI_FALSE)
}

jboolean JNICALL mc_jni_worldBlockExperience(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
        jint amount, jlong most, jlong least) {
    MC_JNI_GUARD_BEGIN
    if (amount <= 0 || !mc_acceptor_do_tile_drops()) return JNI_TRUE;
    // A block has no source entity. Keep the initiating player as the
    // trigger, in the same network byte order used by entity UUIDs.
    std::uint8_t actor[16];
    for (int i = 0; i < 8; ++i) {
        actor[i] = static_cast<std::uint8_t>(static_cast<std::uint64_t>(most) >> (56 - i * 8));
        actor[8 + i] = static_cast<std::uint8_t>(static_cast<std::uint64_t>(least) >> (56 - i * 8));
    }
    mc::experience::RewardTicket ticket;
    if (!ticket.reserve(dim, actor, x + .5, y + .5, z + .5)) return JNI_FALSE;
    ticket.commit(amount, mc::experience::SpawnReason::block_break);
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldBlockExperience", JNI_FALSE)
}

jint JNICALL mc_jni_worldApplyCommandBlocks(JNIEnv* env, jclass, jint dim,
        jlongArray rows, jint count, jboolean destroy) {
    MC_JNI_GUARD_BEGIN
    return apply_command_batch(env, dim, rows, count, destroy, nullptr);
    MC_JNI_GUARD_END(env, "mc_jni_worldApplyCommandBlocks", mc::command::capacity)
}

jint JNICALL mc_jni_worldApplyCommandTemplate(JNIEnv* env, jclass, jint dim,
        jlongArray rows, jint count, jbyteArray entities) {
    MC_JNI_GUARD_BEGIN
    if (!entities) return mc::command::invalid_entity;
    return apply_command_batch(env, dim, rows, count, JNI_FALSE, entities);
    MC_JNI_GUARD_END(env, "mc_jni_worldApplyCommandTemplate", mc::command::capacity)
}

jint JNICALL mc_jni_worldCompareBlocks(JNIEnv* env, jclass, jint dim,
                                        jint sx, jint sy, jint sz, jint dx, jint dy, jint dz,
                                        jint nx, jint ny, jint nz, jboolean masked) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldCompareBlocks"), dim);
    if (!store) return -3;
    std::lock_guard<std::mutex> guard(mc::net::play_store_write_mutex());
    return mc_store_compare_blocks(store, sx, sy, sz, dx, dy, dz, nx, ny, nz, masked == JNI_TRUE);
    MC_JNI_GUARD_END(env, "mc_jni_worldCompareBlocks", -4)
}

// /execute if loaded（round 136）：区块是否已在权威 store 加载（含 forceload /
// 懒加载；不触发加载）。tick 线程通过 world_data_for_java 取 store。
jboolean JNICALL mc_jni_worldChunkLoaded(JNIEnv* env, jclass, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldChunkLoaded(int,int)");
    if (wd == nullptr || wd->store == nullptr) {
        return JNI_FALSE;
    }
    return mc_store_chunk_is_loaded(wd->store, static_cast<int>(cx), static_cast<int>(cz)) > 0
               ? JNI_TRUE
               : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkLoaded", JNI_FALSE)
}

// /loot insert（round 138）：向容器 BE 槽位写入物品（真实 repository commit）。
// tick 线程经 world_data_for_java 取 store；返回 0 成功 / -1 失败。
jint JNICALL mc_jni_worldContainerSetSlot(JNIEnv* env, jclass, jint x, jint y, jint z,
                                          jint slot, jstring item, jint count) {
    MC_JNI_GUARD_BEGIN
    if (slot < 0 || count < 0 || count > 64 || item == nullptr) {
        return -1;
    }
    HostWorldData* const wd = world_data_for_java(env, "worldContainerSetSlot(...)");
    if (wd == nullptr || wd->store == nullptr) {
        return -1;
    }
    const char* id = env->GetStringUTFChars(item, nullptr);
    if (id == nullptr) {
        return -1;
    }
    const int rc = mc_container_set_slot(wd->store, static_cast<int>(x), static_cast<int>(y),
                                         static_cast<int>(z), static_cast<int>(slot), id,
                                         static_cast<int>(count));
    env->ReleaseStringUTFChars(item, id);
    return static_cast<jint>(rc);
    MC_JNI_GUARD_END(env, "mc_jni_worldContainerSetSlot", -1)
}

void JNICALL mc_jni_requestShutdown(JNIEnv*, jclass) {
    g_shutdown_requested.store(true, std::memory_order_relaxed);
}

// The generated emission table is immutable. Transfer it to Java in one
// call on first BlockData use, without looking up a world or taking a chunk lock.
jbyteArray JNICALL mc_jni_blockStateTraits(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    constexpr auto size = static_cast<jsize>(mc_light_data::kStateCount);
    jbyteArray result = env->NewByteArray(size);
    if (!result) return nullptr;
    std::vector<jbyte> values(mc_light_data::kStateCount);
    for (std::uint32_t state = 0; state < mc_light_data::kStateCount; ++state) {
        const auto light = mc_light_data::emission(mc_light_data::profile_for_state(state));
        values[state] = static_cast<jbyte>(light & 15);
    }
    env->SetByteArrayRegion(result, 0, size, values.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_blockStateTraits", nullptr)
}

jstring JNICALL mc_jni_blockStateString(JNIEnv* env, jclass, jint state) {
    MC_JNI_GUARD_BEGIN
    char text[256];
    const int size = mc_reg_state_string(static_cast<std::uint32_t>(state), text, sizeof(text));
    if (size < 0) {
        return nullptr;
    }
    if (static_cast<std::size_t>(size) < sizeof(text)) {
        return env->NewStringUTF(text);
    }
    std::vector<char> full(static_cast<std::size_t>(size) + 1);
    if (mc_reg_state_string(static_cast<std::uint32_t>(state), full.data(), full.size()) != size) {
        return nullptr;
    }
    return env->NewStringUTF(full.data());
    MC_JNI_GUARD_END(env, "mc_jni_blockStateString", nullptr)
}

jobject JNICALL mc_jni_worldBiomeKey(JNIEnv* env, jclass, jint biome_id) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldBiomeKey(int)");
    if (wd == nullptr) {
        return nullptr;
    }
    if (!host_biomes_ensure(*wd)) {
        return nullptr;
    }
    const char* const key = mc_attrs_biome_name(static_cast<std::uint32_t>(biome_id));
    if (key == nullptr || key[0] == '\0') {
        return nullptr; // 未知 id：Java 侧抛 UOE，绝不编一个 key 出来
    }
    return env->NewStringUTF(key);
    MC_JNI_GUARD_END(env, "mc_jni_worldBiomeKey", nullptr)
}

// Only the host tick thread reads the clock. The bridge keeps the same
// continuously changing weather levels as the PLAY weather packets.
MC_HOST_FORCEINLINE int host_sky_darken() noexcept {
    const auto* wt = g_host_worldtime.load(std::memory_order_acquire);
    return wt ? mc::net::world_sky_darken(*wt) : 0;
}

jint JNICALL mc_jni_worldSkyDarken(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    const auto* wt = worldtime_for_java(env, "worldSkyDarken()");
    return wt ? mc::net::world_sky_darken(*wt) : 0;
    MC_JNI_GUARD_END(env, "mc_jni_worldSkyDarken", 0)
}

jint JNICALL mc_jni_worldSkyLightAt(JNIEnv* env, jclass, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldSkyLightAt(int,int,int)");
    if (wd == nullptr) {
        return MC_LIGHT_AT_Y_OUT;
    }
    if (y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return MC_LIGHT_AT_Y_OUT;
    }
    int err = 0;
    mc_light_chunk* const lc = host_light_fast(*wd, x >> 4, z >> 4, &err);
    return lc == nullptr ? err : mc_light_sky_at(lc, x, y, z);
    MC_JNI_GUARD_END(env, "mc_jni_worldSkyLightAt", MC_LIGHT_AT_Y_OUT)
}

jint JNICALL mc_jni_worldBlockLightAt(JNIEnv* env, jclass, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldBlockLightAt(int,int,int)");
    if (wd == nullptr) {
        return MC_LIGHT_AT_Y_OUT;
    }
    if (y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return MC_LIGHT_AT_Y_OUT;
    }
    int err = 0;
    mc_light_chunk* const lc = host_light_fast(*wd, x >> 4, z >> 4, &err);
    return lc == nullptr ? err : mc_light_block_at(lc, x, y, z);
    MC_JNI_GUARD_END(env, "mc_jni_worldBlockLightAt", MC_LIGHT_AT_Y_OUT)
}

jint JNICALL mc_jni_worldLightAt(JNIEnv* env, jclass, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldLightAt(int,int,int)");
    if (wd == nullptr) {
        return MC_LIGHT_AT_Y_OUT;
    }
    if (y < MC_LIGHT_MIN_Y || y > MC_LIGHT_MAX_Y) {
        return MC_LIGHT_AT_Y_OUT;
    }
    int err = 0;
    mc_light_chunk* const lc = host_light_fast(*wd, x >> 4, z >> 4, &err);
    if (lc == nullptr) {
        return err;
    }
    const int packed = mc_light_at(lc, x, y, z);
    if (packed < 0) {
        return packed;
    }
    // 打包 sky | block<<4 | skyDarken<<8：Block#getLightLevel 一次 JNI 拿到
    // 「sky、block 与当前日光衰减」三要素（省掉第二次 JNI）。
    const int sky = packed & 0x0F;
    const int block = (packed >> 4) & 0x0F;
    return sky | (block << 4) | (host_sky_darken() << 8);
    MC_JNI_GUARD_END(env, "mc_jni_worldLightAt", MC_LIGHT_AT_Y_OUT)
}

/**
 * 光照缓存统计（诊断/证据）：4 个 16 位计数打包成一个 jlong：
 *   [0..15] hits / [16..31] misses / [32..47] computes / [48..63] from_save。
 * 失败返回 -1（未接线/非 tick 线程抛异常）。
 */
jlong JNICALL mc_jni_worldLightCacheStats(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldLightCacheStats()");
    if (wd == nullptr) {
        return -1;
    }
    auto clamp16 = [](unsigned long long v) -> unsigned long long {
        return v > 0xFFFFull ? 0xFFFFull : v;
    };
    const unsigned long long packed = clamp16(wd->light_hits) |
                                      (clamp16(wd->light_misses) << 16) |
                                      (clamp16(wd->light_computes) << 32) |
                                      (clamp16(wd->light_from_save) << 48);
    return static_cast<jlong>(packed);
    MC_JNI_GUARD_END(env, "mc_jni_worldLightCacheStats", -1)
}

/**
 * 光照缓存一致性自检：对 store 已装载的每个区块，把**缓存结果**与一次**同源重算**
 * 逐 nibble 比对（缓存来自存档 -> 重新 load_region；缓存来自 BFS -> 重新 compute）。
 *
 * 用途：证明 Java 侧读到的 mc_light_* 值与 light.cpp 的 BFS 引擎逐格一致
 * （缓存没有把坐标/段指针搞错），而不是"看起来合理"的数字。
 *
 * @return 成功 = (chunks << 32) | mismatched_cells；失败 -1（未接线/抛异常）
 */
jlong JNICALL mc_jni_worldLightVerify(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    HostWorldData* const wd = world_data_for_java(env, "worldLightVerify()");
    if (wd == nullptr || wd->store == nullptr) {
        return -1;
    }
    int cx0 = 0;
    int cz0 = 0;
    int cx1 = 0;
    int cz1 = 0;
    if (mc_store_chunk_bounds(wd->store, &cx0, &cz0, &cx1, &cz1) == 0) {
        return -1;
    }
    unsigned long long chunks = 0;
    unsigned long long mismatched = 0;
    auto count_diff = [](const std::uint8_t* a, const std::uint8_t* b) -> unsigned long long {
        if (a == nullptr && b == nullptr) {
            return 0;
        }
        if (a == nullptr || b == nullptr) {
            return MC_LIGHT_SECTION_BYTES * 2ull; // 一边无数据：整段都算不一致
        }
        unsigned long long n = 0;
        for (int i = 0; i < MC_LIGHT_SECTION_BYTES; ++i) {
            if (a[i] == b[i]) {
                continue;
            }
            n += ((a[i] & 0x0Fu) != (b[i] & 0x0Fu)) ? 1u : 0u;
            n += (((a[i] >> 4) & 0x0Fu) != ((b[i] >> 4) & 0x0Fu)) ? 1u : 0u;
        }
        return n;
    };
    for (int cz = cz0; cz < cz1; ++cz) {
        for (int cx = cx0; cx < cx1; ++cx) {
            if (mc_store_has_chunk(wd->store, cx, cz) == 0) {
                continue;
            }
            int err = 0;
            mc_light_chunk* const cached = host_light_fast(*wd, cx, cz, &err);
            if (cached == nullptr) {
                ++mismatched; // 缓存缺失本身计 1（调用方据此判失败）
                continue;
            }
            const HostLightSlot& slot = wd->slots[light_slot_index(cx, cz)];
            mc_light_chunk* const fresh = mc_light_create();
            if (fresh == nullptr) {
                ++mismatched;
                continue;
            }
            bool ok = false;
            if (slot.source == 1) {
                const int rc = mc_light_load_region(fresh, wd->region_dir.c_str(), cx, cz);
                ok = rc == MC_LIGHT_OK &&
                     (mc_light_flags(fresh) & (MC_LIGHT_ALL_SKY | MC_LIGHT_ALL_BLOCK)) ==
                         (MC_LIGHT_ALL_SKY | MC_LIGHT_ALL_BLOCK);
            } else {
                ok = mc_light_compute(fresh, wd->store, cx, cz) == MC_LIGHT_OK;
            }
            if (!ok) {
                mc_light_destroy(fresh);
                ++mismatched;
                continue;
            }
            for (int s = 0; s < MC_LIGHT_SECTIONS; ++s) {
                mismatched += count_diff(mc_light_sky(cached, s), mc_light_sky(fresh, s));
                mismatched += count_diff(mc_light_block(cached, s), mc_light_block(fresh, s));
            }
            mc_light_destroy(fresh);
            ++chunks;
        }
    }
    return static_cast<jlong>((chunks << 32) | (mismatched & 0xFFFFFFFFull));
    MC_JNI_GUARD_END(env, "mc_jni_worldLightVerify", -1)
}

// ---------------------------------------------------------------------------
//  /summon → 原生生物子系统（native/src/world/mobs.*）
//
//  worldSummon(type, x, y, z)：按实体类型名生成一只生物，返回 >0 的 wire
//  entity id；<=0 = 失败（-1 类型未知 / -2 池满 / -3 参数非法 / -4 未初始化 /
//  -5 目标区块未装载）。失败原因由 worldLastError() 取回（= mc_mobs_last_error）。
//  线程：命令在 JVM tick 线程执行（= 宿主 tick 线程，与 mc_mobs_tick 同一线程），
//  不需要额外锁。
// ---------------------------------------------------------------------------
int JNICALL mc_jni_worldSummon(JNIEnv* env, jclass, jstring type, jdouble x, jdouble y,
                               jdouble z) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"worldSummon")) return -4;
    if (type == nullptr) {
        return -3;
    }
    const char* utf = env->GetStringUTFChars(type, nullptr);
    if (utf == nullptr) {
        return -3;
    }
    const int wire = mc::mobs::summon(0,utf,x,y,z,mc::net::approve_creature_spawn);
    env->ReleaseStringUTFChars(type, utf);
    return wire;
    MC_JNI_GUARD_END(env, "mc_jni_worldSummon", -1)
}

int JNICALL mc_jni_worldSummonInDimension(JNIEnv* env, jclass, jstring type,
                                         jdouble x, jdouble y, jdouble z, jint dimension) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"worldSummonInDimension")) return -4;
    if (!type || dimension < 0 || dimension > 2) return -3;
    const char* utf = env->GetStringUTFChars(type, nullptr);
    if (!utf) return -3;
    const int wire = mc::mobs::summon(dimension,utf,x,y,z,mc::net::approve_creature_spawn);
    env->ReleaseStringUTFChars(type, utf);
    return wire;
    MC_JNI_GUARD_END(env, "mc_jni_worldSummonInDimension", -1)
}

jint JNICALL mc_jni_trialOffspring(JNIEnv* env, jclass, jint dimension, jint limit, jdouble x,
                                   jdouble y, jdouble z, jdouble width, jdouble height, jfloat yaw,
                                   jfloat pitch) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"trialOffspring")) return 0;
    return mc::mobs::trial_offspring(dimension,limit,x,y,z,width,height,yaw,pitch,mc::net::approve_creature_spawn);
    MC_JNI_GUARD_END(env,"mc_jni_trialOffspring",0)
}

#include "trial_wind.inl"
#include "villager_bridge.inl"

jintArray JNICALL mc_jni_witherState(JNIEnv* env,jclass,jint dim,jint wire) {
    MC_JNI_GUARD_BEGIN
    mc::mobs::wither::Meta data;
    bool portal=false;
    if (!world_data_for_java(env,"witherState") || !mc::mobs::wither::read(dim,wire,data,&portal)) return nullptr;
    const jint row[]{data.ticks,portal ? 1 : 0,data.targets[0],data.targets[1],data.targets[2]};
    auto out=env->NewIntArray(5);
    if (out) env->SetIntArrayRegion(out,0,5,row);
    return out;
    MC_JNI_GUARD_END(env,"mc_jni_witherState",nullptr)
}

jboolean JNICALL mc_jni_witherAction(JNIEnv* env,jclass,jint dim,jint wire,jint op,jint value) {
    MC_JNI_GUARD_BEGIN
    return world_data_for_java(env,"witherAction") && mc::mobs::wither::action(dim,wire,op,value)
        ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_witherAction",JNI_FALSE)
}

jstring JNICALL mc_jni_worldLastError(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    const char* err = mc_mobs_last_error();
    return env->NewStringUTF(err != nullptr ? err : "");
    MC_JNI_GUARD_END(env, "mc_jni_worldLastError", nullptr)
}

// 运行时模组实体类型：Java RealShadowRuntime 在 content 注册时调用
// regRegisterRuntimeMobType(name, width, height, maxHealth, hostile) -> net entity_type id。
// >0 = 分配/已有的 network entity_type id；<=0 = 参数非法/重名冲突/空间耗尽。
int JNICALL mc_jni_regRegisterRuntimeMobType(JNIEnv* env, jclass, jstring name, jfloat width,
                                             jfloat height, jfloat max_health, jint hostile) {
    MC_JNI_GUARD_BEGIN
    if (name == nullptr) {
        return -1;
    }
    const char* utf = env->GetStringUTFChars(name, nullptr);
    if (utf == nullptr) {
        return -1;
    }
    const int net = mc_mobs_register_runtime_type(utf, static_cast<float>(width),
                                                  static_cast<float>(height),
                                                  static_cast<float>(max_health),
                                                  static_cast<int>(hostile));
    env->ReleaseStringUTFChars(name, utf);
    return net;
    MC_JNI_GUARD_END(env, "mc_jni_regRegisterRuntimeMobType", -1)
}

// 第 51 轮：运行时模组实体真实属性回填（maxHealth, attackDamage）-> 1 已更新 / 0 未找到。
int JNICALL mc_jni_regRegisterRuntimeMobAttributes(JNIEnv* env, jclass, jstring name,
                                                   jfloat max_health, jfloat attack_damage) {
    MC_JNI_GUARD_BEGIN
    if (name == nullptr) {
        return 0;
    }
    const char* utf = env->GetStringUTFChars(name, nullptr);
    if (utf == nullptr) {
        return 0;
    }
    const int rc = mc_mobs_set_runtime_type_attributes(
            utf, static_cast<float>(max_health), static_cast<float>(attack_damage));
    env->ReleaseStringUTFChars(name, utf);
    return rc;
    MC_JNI_GUARD_END(env, "mc_jni_regRegisterRuntimeMobAttributes", 0)
}

// /tick 控制（native/src/host/tick_control.*）：查询 + 写状态；真实节拍由宿主 hold tick 循环执行。
jint JNICALL mc_jni_worldTickFrozen(JNIEnv*, jclass) {
    return mcchajian::host::tickctl::frozen() ? 1 : 0;
}
jint JNICALL mc_jni_worldTickRate(JNIEnv*, jclass) {
    return mcchajian::host::tickctl::rate();
}
jint JNICALL mc_jni_worldTickSprintRemaining(JNIEnv*, jclass) {
    return mcchajian::host::tickctl::sprint_remaining();
}
jint JNICALL mc_jni_worldTickPendingSteps(JNIEnv*, jclass) {
    return mcchajian::host::tickctl::pending_steps();
}
void JNICALL mc_jni_worldTickFreeze(JNIEnv*, jclass, jint frozen) {
    mcchajian::host::tickctl::set_frozen(frozen != 0);
}
jint JNICALL mc_jni_worldTickSetRate(JNIEnv*, jclass, jint rate) {
    mcchajian::host::tickctl::set_rate(static_cast<int>(rate));
    return mcchajian::host::tickctl::rate();
}
void JNICALL mc_jni_worldTickSprint(JNIEnv*, jclass, jint ticks) {
    mcchajian::host::tickctl::sprint(static_cast<int>(ticks));
}
void JNICALL mc_jni_worldTickStep(JNIEnv*, jclass, jint ticks) {
    mcchajian::host::tickctl::step(static_cast<int>(ticks));
}

// /setidletimeout：玩家空闲踢出阈值（分钟；0 = 关闭）；连接线程周期检查。
void JNICALL mc_jni_setIdleTimeoutMinutes(JNIEnv*, jclass, jint minutes) {
    mc::net::set_idle_timeout_minutes(static_cast<int>(minutes));
}

// /fillbiome：群系 key（namespace:path）→ 线缆 biome id（-1 = 未知）。
jint JNICALL mc_jni_worldFillBiomeInDimension(JNIEnv* env, jclass, jint dimension,
                                               jint x0, jint y0, jint z0, jint x1, jint y1,
                                               jint z1, jintArray targets, jintArray filters,
                                               jintArray out_counts) {
    MC_JNI_GUARD_BEGIN
    using namespace mc::biomeoverrides;
    if (!targets || (out_counts && env->GetArrayLength(out_counts) < 2)) return kInvalid;
    auto* store = locate_store(world_data_for_java(env, "worldFillBiomeInDimension(...)"), dimension);
    if (!store) return kNotLoaded;
    const jsize count = env->GetArrayLength(targets);
    const jsize filter_count = filters ? env->GetArrayLength(filters) : 0;
    if (count < 1 || count > kBiomeCount || filter_count > kBiomeCount) return kInvalid;
    std::array<jint, kBiomeCount> ids{};
    std::array<int, kBiomeCount> to{}, from{};
    env->GetIntArrayRegion(targets, 0, count, ids.data());
    if (env->ExceptionCheck()) return kInvalid;
    std::copy_n(ids.begin(), count, to.begin());
    if (filter_count) {
        env->GetIntArrayRegion(filters, 0, filter_count, ids.data());
        if (env->ExceptionCheck()) return kInvalid;
        std::copy_n(ids.begin(), filter_count, from.begin());
    }
    int cells = 0, chunks = 0;
    std::string err;
    const auto status = mc::biomeoverrides::fill(store, x0, y0, z0, x1, y1, z1, to.data(), count,
                                                   from.data(), filter_count, &cells, &chunks, &err);
    if (out_counts) {
        const jint vals[] = {static_cast<jint>(cells), static_cast<jint>(chunks)};
        env->SetIntArrayRegion(out_counts, 0, 2, vals);
    }
    if (!err.empty()) {
        std::fprintf(stderr, "[fillbiome] dimension=%d status=%d: %s\n",
                     static_cast<int>(dimension), static_cast<int>(status), err.c_str());
    }
    return static_cast<jint>(status);
    MC_JNI_GUARD_END(env, "mc_jni_worldFillBiomeInDimension", -2)
}

// /fillbiome 群系 tag：应用已量化区域，每个 cell 从 wire_ids 中确定性选一个。
// 返回 FillStatus（0 ok / -1 not loaded / -2 invalid / -3 persist failed）；outCounts[0]=cells。
jint JNICALL mc_jni_worldFillBiomeTags(JNIEnv* env, jclass, jint min_x, jint min_y, jint min_z,
                                       jint max_x, jint max_y, jint max_z, jintArray wire_ids,
                                       jintArray out_counts) {
    int cells = 0;
    int chunks = 0;
    std::string err;
    if (wire_ids == nullptr) return -2;
    const jsize n = env->GetArrayLength(wire_ids);
    if (n < 1 || n > mc::biomeoverrides::kBiomeCount) return -2;
    std::vector<jint> jids(static_cast<std::size_t>(n));
    env->GetIntArrayRegion(wire_ids, 0, n, jids.data());
    std::vector<int> ids(jids.begin(), jids.end());
    const mc::biomeoverrides::FillStatus st = mc::biomeoverrides::fill_region_multi(
        static_cast<int>(min_x), static_cast<int>(min_y), static_cast<int>(min_z),
        static_cast<int>(max_x), static_cast<int>(max_y), static_cast<int>(max_z),
        ids.data(), static_cast<int>(n), &cells, &chunks, &err);
    if (out_counts != nullptr) {
        const jint vals[2] = {static_cast<jint>(cells), static_cast<jint>(chunks)};
        env->SetIntArrayRegion(out_counts, 0, 2, vals);
    }
    if (st != mc::biomeoverrides::kOk) {
        std::fprintf(stderr, "[fillbiome] native tag fill failed (status=%d): %s\n",
                     static_cast<int>(st), err.c_str());
    }
    return static_cast<jint>(st);
}

jint JNICALL mc_jni_worldBiomeWireId(JNIEnv* env, jclass, jstring key) {
    if (key == nullptr) return -1;
    const char* raw = env->GetStringUTFChars(key, nullptr);
    if (raw == nullptr) return -1;
    const int id = mc_worldgen_biome_wire_id(raw);
    env->ReleaseStringUTFChars(key, raw);
    return static_cast<jint>(id);
}

// /fillbiome：应用已量化区域（min/max 为 4 的倍数）；返回 FillStatus（0 ok / -1 not
// loaded / -2 invalid / -3 persist failed），outCounts[0]=cells、[1]=chunks。
jint JNICALL mc_jni_worldFillBiome(JNIEnv* env, jclass, jint min_x, jint min_y, jint min_z,
                                   jint max_x, jint max_y, jint max_z, jint wire_id,
                                   jintArray out_counts) {
    int cells = 0;
    int chunks = 0;
    std::string err;
    const mc::biomeoverrides::FillStatus st = mc::biomeoverrides::fill_region(
        static_cast<int>(min_x), static_cast<int>(min_y), static_cast<int>(min_z),
        static_cast<int>(max_x), static_cast<int>(max_y), static_cast<int>(max_z),
        static_cast<int>(wire_id), &cells, &chunks, &err);
    if (out_counts != nullptr) {
        const jint vals[2] = {static_cast<jint>(cells), static_cast<jint>(chunks)};
        env->SetIntArrayRegion(out_counts, 0, 2, vals);
    }
    if (st != mc::biomeoverrides::kOk) {
        std::fprintf(stderr, "[fillbiome] native fill failed (status=%d): %s\n",
                     static_cast<int>(st), err.c_str());
    }
    return static_cast<jint>(st);
}

jint JNICALL mc_jni_playerDimension(JNIEnv*, jclass, jint entity_id) {
    return static_cast<jint>(mc_play_player_dimension(static_cast<int>(entity_id)));
}

bool valid_dimension_position(int dim, int x, int y, int z) {
    return dim >= 0 && dim < 3 && x >= -30000000 && x < 30000000 &&
           z >= -30000000 && z < 30000000 &&
           (dim == 0 ? y >= -64 && y < 320 : y >= 0 && y < 256);
}

jint JNICALL mc_jni_worldPrecipitation(JNIEnv* env,jclass,jint dim,jint x,jint y,jint z) {
    MC_JNI_GUARD_BEGIN
    if (!valid_dimension_position(dim,x,y,z)) return -1;
    auto* store=locate_store(world_data_for_java(env,"worldPrecipitation"),dim);
    if (!store || !mc_store_chunk_is_loaded(store,x>>4,z>>4)) return -1;
    if (dim!=0) return 0;
    const auto* wt=worldtime_for_java(env,"worldPrecipitation");
    if (!wt) return -1;
    if (!mc::net::world_raining(*wt)) return 0;
    return mc::sky::precipitation_at(store,x,y,z,mc_chunk_height_flags(),mc::net::biome_zoom_salt());
    MC_JNI_GUARD_END(env,"mc_jni_worldPrecipitation",-1)
}

jint JNICALL mc_jni_worldRollbackInDimension(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                              jint expected, jint prior) {
    MC_JNI_GUARD_BEGIN
    if (!valid_dimension_position(dim, x, y, z) || expected < 0 || expected > 0xffff ||
        prior < 0 || prior > 0xffff || expected == prior) return 0;
    auto* store = locate_store(world_data_for_java(env, "worldRollbackInDimension"), dim);
    const auto before = static_cast<std::uint32_t>(expected);
    const auto after = static_cast<std::uint32_t>(prior);
    if (!store || !mc::net::play_store_write_state_silent(store, x, y, z, before, after, true)) return 0;
    mc::net::legacy_block_rollback(dim,x,y,z,expected,prior);
    mc::net::play_light_mark_change_dim(dim, x, y, z, before, after);
    mc::net::play_broadcast_block_update(x, y, z, after, dim);
    return 1;
    MC_JNI_GUARD_END(env, "mc_jni_worldRollbackInDimension", 0)
}

jint JNICALL mc_jni_worldDimensionMask(JNIEnv*, jclass) {
    auto* wd = g_host_world_data.load(std::memory_order_acquire);
    if (!wd || g_host_world_data_thread.load(std::memory_order_acquire) != std::this_thread::get_id()) {
        return 0;
    }
    int mask = 0;
    for (int dim = 0; dim < 3; ++dim) if (locate_store(wd, dim)) mask |= 1 << dim;
    return mask;
}

jboolean JNICALL mc_jni_worldChunkLoadedInDimension(JNIEnv* env, jclass, jint dim, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldChunkLoadedInDimension"), dim);
    return mc_store_chunk_is_loaded(store, cx, cz) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkLoadedInDimension", JNI_FALSE)
}

static jlong bukkit_chunk_key(int cx, int cz) noexcept {
    return static_cast<jlong>(static_cast<std::uint32_t>(cx) |
        (static_cast<std::uint64_t>(static_cast<std::uint32_t>(cz)) << 32));
}

static jlongArray chunk_key_array(JNIEnv* env, const std::vector<jlong>& keys) {
    const auto count = static_cast<jsize>(keys.size());
    auto result = env->NewLongArray(count);
    if (result && count) env->SetLongArrayRegion(result, 0, count, keys.data());
    return result;
}

jlongArray JNICALL mc_jni_worldLoadedChunks(JNIEnv* env, jclass, jint dim) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldLoadedChunks"), dim);
    if (!store) return nullptr;
    std::vector<jlong> keys;
    keys.reserve(static_cast<std::size_t>(mc_store_resident_count(store)));
    mc_store_visit_chunks(store, [](void* ctx, int cx, int cz) {
        static_cast<std::vector<jlong>*>(ctx)->push_back(bukkit_chunk_key(cx, cz));
    }, &keys);
    return chunk_key_array(env, keys);
    MC_JNI_GUARD_END(env, "mc_jni_worldLoadedChunks", nullptr)
}

jboolean JNICALL mc_jni_worldChunkGenerated(JNIEnv* env, jclass, jint dim, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldChunkGenerated"), dim);
    return mc_store_chunk_exists(store, cx, cz) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkGenerated", JNI_FALSE)
}

jboolean JNICALL mc_jni_worldLoadChunk(JNIEnv* env, jclass, jint dim, jint cx, jint cz, jboolean generate) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldLoadChunk"), dim);
    if (!store) return JNI_FALSE;
    char error[256]{};
    auto load = generate == JNI_TRUE ? mc_store_load_chunk : mc_store_load_saved_chunk;
    const auto rc = load(store, cx, cz, error, sizeof(error));
    if (rc == MC_STORE_CHUNK_ERROR) world_data_throw(env, "worldLoadChunk", error);
    return rc == MC_STORE_CHUNK_LOADED ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldLoadChunk", JNI_FALSE)
}

jboolean JNICALL mc_jni_playerSeesChunk(JNIEnv* env, jclass, jint id, jint dim, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    mc::net::PublishedView view{};
    if (!mc::net::play_view_snapshot(id, view) || (dim >= 0 && dim != view.dimension)) return JNI_FALSE;
    return mc::net::PlayChunkScope{view.cx, view.cz, view.radius}.contains(cx, cz) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_playerSeesChunk", JNI_FALSE)
}

jlongArray JNICALL mc_jni_playerSentChunks(JNIEnv* env, jclass, jint id, jint dim) {
    MC_JNI_GUARD_BEGIN
    mc::net::PublishedView view{};
    std::vector<jlong> keys;
    if (mc::net::play_view_snapshot(id, view) && (dim < 0 || dim == view.dimension)) {
        const auto coords = mc::net::play_chunk_view_coordinates(view.cx, view.cz, view.radius);
        keys.reserve(coords.size());
        for (const auto& [x,z] : coords) keys.push_back(bukkit_chunk_key(x, z));
    }
    return chunk_key_array(env, keys);
    MC_JNI_GUARD_END(env, "mc_jni_playerSentChunks", nullptr)
}

jboolean JNICALL mc_jni_playerOnGround(JNIEnv* env, jclass, jint id) {
    MC_JNI_GUARD_BEGIN
    return mc::net::play_player_on_ground(id) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_playerOnGround", JNI_FALSE)
}

jint JNICALL mc_jni_playerViewDistance(JNIEnv* env, jclass, jint id, jboolean requested) {
    MC_JNI_GUARD_BEGIN
    mc::net::PublishedView view{};
    if (!mc::net::play_view_snapshot(id, view)) return 0;
    return requested == JNI_TRUE && view.requested > 0 ? view.requested : view.radius;
    MC_JNI_GUARD_END(env, "mc_jni_playerViewDistance", 0)
}

jint JNICALL mc_jni_serverViewDistance(JNIEnv* env, jclass, jboolean simulation) {
    MC_JNI_GUARD_BEGIN
    const auto config = mc::net::play_join_game_config();
    return simulation == JNI_TRUE ? config.simulation_distance : config.view_distance;
    MC_JNI_GUARD_END(env, "mc_jni_serverViewDistance", 0)
}

jint JNICALL mc_jni_worldChunkCount(JNIEnv* env, jclass, jint dim) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldChunkCount"), dim);
    return static_cast<jint>(mc_store_resident_count(store));
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkCount", 0)
}

jbyteArray JNICALL mc_jni_worldHeightFlags(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    auto result = env->NewByteArray(65536);
    if (result) env->SetByteArrayRegion(result, 0, 65536,
        reinterpret_cast<const jbyte*>(mc_chunk_height_flags()));
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldHeightFlags", nullptr)
}

jint JNICALL mc_jni_worldColumnHeightFor(JNIEnv* env, jclass, jint dim, jint x, jint z, jint mask) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldColumnHeightFor"), dim);
    const int bottom = dim ? 0 : -64;
    if (!store || !mc_store_chunk_is_loaded(store, x >> 4, z >> 4)) return bottom;
    const auto* flags = mc_chunk_height_flags();
    const int offset = (z & 15) * 16 + (x & 15);
    const int target = mask == 6 ? 2 : mask;
    for (int section = dim ? 19 : 23; section >= (dim ? 4 : 0); --section) {
        const auto* cells = mc_store_section_ptr(store, x >> 4, z >> 4, section);
        if (!cells) continue;
        for (int y = 15; y >= 0; --y) {
            const auto state = std::atomic_ref<const std::uint16_t>(cells[y * 256 + offset])
                .load(std::memory_order_relaxed);
            if ((flags[state] & mask) == target) return section * 16 + y - 64;
        }
    }
    return bottom - 1;
    MC_JNI_GUARD_END(env, "mc_jni_worldColumnHeightFor", -64)
}

jint JNICALL mc_jni_worldColumnHeight(JNIEnv* env, jclass, jint dim, jint x, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldColumnHeight"), dim);
    return mc_store_surface_y(store, x, z);
    MC_JNI_GUARD_END(env, "mc_jni_worldColumnHeight", -64)
}

static mc_light_chunk* host_secondary_light(HostWorldData& wd, mc_chunk_store* store,
                                            int dim, int cx, int cz) {
    auto& slot = wd.secondary[dim - 1];
    mc::lighting::LightStamp before;
    const bool reusable = before.read(store, cx, cz, false);
    if (!reusable || !slot.valid || slot.cx != cx || slot.cz != cz || slot.stamp != before) {
        slot.valid = false;
        if (!slot.light) slot.light = mc_light_create();
        if (!slot.light || mc_light_compute(slot.light, store, cx, cz) != MC_LIGHT_OK) {
            return nullptr;
        }
        slot.cx = cx;
        slot.cz = cz;
        mc::lighting::LightStamp after;
        slot.valid = reusable && after.read(store, cx, cz, false) && after == before;
        if (slot.valid) slot.stamp = after;
    }
    // Both dimensions have fixed time. The End retains its skylight layer.
    return slot.light;
}

// A JNI bulk copy keeps snapshots independent of section lifetimes. The store
// indexes sections from -64, even for the two 0..255 worlds. Light also has a
// one-section border. Four consecutive light nibbles are packed in one short,
// least significant first, independent of the native machine's byte order.
jint JNICALL mc_jni_worldSaveInDimension(JNIEnv* env, jclass, jint dim) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldSaveInDimension"), dim);
    return store ? save_world_store(store) : MC_WS_ERR_DATA;
    MC_JNI_GUARD_END(env, "mc_jni_worldSaveInDimension", MC_WS_ERR_IO)
}

jboolean JNICALL mc_jni_worldChunkForced(JNIEnv* env, jclass, jint dim, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldChunkForced"), dim);
    if (!store) return JNI_FALSE;
    std::string why;
    if (!mc::tickets::restore(store, why)) {
        world_data_throw(env, "worldChunkForced", why.c_str());
        return JNI_FALSE;
    }
    return mc::tickets::contains(store, cx, cz) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkForced", JNI_FALSE)
}

jboolean JNICALL mc_jni_worldSetChunkForced(JNIEnv* env, jclass, jint dim, jint cx, jint cz, jboolean force) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldSetChunkForced"), dim);
    if (!store) return JNI_FALSE;
    std::string why;
    if (!mc::tickets::update(store, cx, cz, force == JNI_TRUE, why)) {
        std::fprintf(stderr, "[forceload] dim=%d (%d,%d): %s\n", dim, cx, cz, why.c_str());
        return JNI_FALSE;
    }
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldSetChunkForced", JNI_FALSE)
}

jlongArray JNICALL mc_jni_worldForcedChunks(JNIEnv* env, jclass, jint dim) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldForcedChunks"), dim);
    std::vector<mc::tickets::Chunk> chunks;
    if (!mc::tickets::snapshot(store, chunks)) return nullptr;
    std::vector<jlong> keys;
    keys.reserve(chunks.size());
    for (const auto& [x,z] : chunks) keys.push_back(bukkit_chunk_key(x, z));
    return chunk_key_array(env, keys);
    MC_JNI_GUARD_END(env, "mc_jni_worldForcedChunks", nullptr)
}

jbyteArray chunk_document(JNIEnv* env, const std::shared_ptr<const mc::chunkdata::Bytes>& doc) {
    const auto size = static_cast<jsize>(doc ? doc->size() : 0);
    jbyteArray result = env->NewByteArray(size);
    if (result && size > 0) env->SetByteArrayRegion(
        result, 0, size, reinterpret_cast<const jbyte*>(doc->data()));
    return result;
}

jintArray JNICALL mc_jni_worldSearchStructures(JNIEnv* env, jclass, jint dim, jint x, jint z,
                                               jint radius, jboolean unexplored, jobjectArray keys) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldSearchStructures"), dim);
    if (!store || !keys) return nullptr;
    const jsize count = env->GetArrayLength(keys);
    if (count <= 0 || count > 64) return nullptr;
    int kinds[64]{};
    for (jsize i = 0; i < count; ++i) {
        jstring name = static_cast<jstring>(env->GetObjectArrayElement(keys, i));
        if (!name || env->GetStringUTFLength(name) > 255) return nullptr;
        char id[256]{};
        env->GetStringUTFRegion(name, 0, env->GetStringLength(name), id);
        env->DeleteLocalRef(name);
        if (env->ExceptionCheck()) return nullptr;
        kinds[i] = mc::structures::kind(id);
        if (kinds[i] < 0) return nullptr;
    }
    int found[3]{};
    if (!mc::structures::locate(store, x, z, radius, unexplored == JNI_TRUE,
            std::span<const int>(kinds, static_cast<std::size_t>(count)), found)) return nullptr;
    const jint values[] = {found[0], found[1], found[2]};
    auto result = env->NewIntArray(3);
    if (result) env->SetIntArrayRegion(result, 0, 3, values);
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldSearchStructures", nullptr)
}

jbyteArray JNICALL mc_jni_worldChunkStructures(JNIEnv* env, jclass, jint dim, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldChunkStructures"), dim);
    mc::chunkdata::Snapshot snapshot;
    if (!mc::chunkdata::read(store, cx, cz, snapshot) || snapshot.invalid_structures) return nullptr;
    return chunk_document(env, snapshot.structures);
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkStructures", nullptr)
}

bool copy_chunk_document(JNIEnv* env, jbyteArray data, mc::chunkdata::Bytes& bytes) {
    const jsize size = env->GetArrayLength(data);
    if (size < 0 || static_cast<std::size_t>(size) > mc::chunkdata::kMaxBytes) return false;
    bytes.resize(static_cast<std::size_t>(size));
    if (size > 0) {
        env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return false;
    }
    return true;
}

jboolean JNICALL mc_jni_worldSetStructureData(JNIEnv* env, jclass, jint dim, jint cx, jint cz,
                                              jstring key, jboolean generated, jbyteArray data) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldSetStructureData"), dim);
    if (!store || !key || env->GetStringUTFLength(key) > 255) return JNI_FALSE;
    char id[256]{};
    env->GetStringUTFRegion(key, 0, env->GetStringLength(key), id);
    if (env->ExceptionCheck()) return JNI_FALSE;
    mc::chunkdata::Bytes bytes;
    if (data && !copy_chunk_document(env, data, bytes)) return JNI_FALSE;
    return mc::chunkdata::set_structure_data(store, cx, cz, id, generated == JNI_TRUE,
                                             data == nullptr, bytes) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldSetStructureData", JNI_FALSE)
}

jint JNICALL mc_jni_playerSaveData(JNIEnv* env, jclass, jint id, jint dim, jdouble x, jdouble y,
                                  jdouble z, jfloat yaw, jfloat pitch, jint mode, jint held) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "playerSaveData")) return -6;
    return mc::net::play_save_player_data(id, dim, x, y, z, yaw, pitch, mode, held);
    MC_JNI_GUARD_END(env, "mc_jni_playerSaveData", -6)
}

jint JNICALL mc_jni_playerLoadData(JNIEnv* env, jclass, jint id) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "playerLoadData")) return -6;
    return mc::net::play_load_player_data(env, id);
    MC_JNI_GUARD_END(env, "mc_jni_playerLoadData", -6)
}

jbyteArray JNICALL mc_jni_worldPersistentData(JNIEnv* env, jclass, jint dim) {
    MC_JNI_GUARD_BEGIN
    if (!locate_store(world_data_for_java(env, "worldPersistentData"), dim)) return nullptr;
    mc::chunkdata::Bytes bytes;
    if (!mc::net::play_read_world_values(dim, bytes)) return nullptr;
    const auto size = static_cast<jsize>(bytes.size());
    auto result = env->NewByteArray(size);
    if (result && size) env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(bytes.data()));
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldPersistentData", nullptr)
}

jboolean JNICALL mc_jni_worldSetPersistentData(JNIEnv* env, jclass, jint dim, jbyteArray data) {
    MC_JNI_GUARD_BEGIN
    if (!locate_store(world_data_for_java(env, "worldSetPersistentData"), dim) || !data) return JNI_FALSE;
    mc::chunkdata::Bytes bytes;
    if (!copy_chunk_document(env, data, bytes)) return JNI_FALSE;
    return mc::net::play_set_world_values(dim, std::move(bytes)) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldSetPersistentData", JNI_FALSE)
}

jbyteArray JNICALL mc_jni_worldChunkData(JNIEnv* env, jclass, jint dim, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldChunkData"), dim);
    mc::chunkdata::Snapshot snapshot;
    if (!mc::chunkdata::read(store, cx, cz, snapshot) || snapshot.invalid_values) return nullptr;
    return chunk_document(env, snapshot.values);
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkData", nullptr)
}

jboolean JNICALL mc_jni_worldSetChunkData(JNIEnv* env, jclass, jint dim, jint cx, jint cz, jbyteArray data) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldSetChunkData"), dim);
    if (!store || !data) return JNI_FALSE;
    mc::chunkdata::Bytes bytes;
    if (!copy_chunk_document(env, data, bytes)) return JNI_FALSE;
    return mc::chunkdata::set_values(store, cx, cz, std::move(bytes)) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldSetChunkData", JNI_FALSE)
}

jlong JNICALL mc_jni_worldChunkInhabitedTime(JNIEnv* env, jclass, jint dim, jint cx, jint cz) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldChunkInhabitedTime"), dim);
    mc::chunkdata::Snapshot snapshot;
    if (!mc::chunkdata::read(store, cx, cz, snapshot) || snapshot.invalid_time) return -1;
    return snapshot.inhabited;
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkInhabitedTime", -1)
}

jboolean JNICALL mc_jni_worldSetChunkInhabitedTime(JNIEnv* env, jclass, jint dim, jint cx, jint cz, jlong ticks) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldSetChunkInhabitedTime"), dim);
    return mc::chunkdata::set_time(store, cx, cz, ticks) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldSetChunkInhabitedTime", JNI_FALSE)
}

jshortArray JNICALL mc_jni_worldChunkSnapshot(JNIEnv* env, jclass, jint dim,
                                             jint cx, jint cz, jint flags) {
    MC_JNI_GUARD_BEGIN
    auto* wd = world_data_for_java(env, "worldChunkSnapshot");
    auto* store = locate_store(wd, dim);
    if (!store || !mc_store_chunk_is_loaded(store, cx, cz)) return nullptr;
    const int sections = dim == 0 ? 24 : 16, base = dim == 0 ? 0 : 4;
    const bool biomes = (flags & 1) != 0, lights = (flags & 2) != 0;
    const int blocks = sections * 4096, quart_count = biomes ? sections * 64 : 0;
    const int layers = dim == 1 ? 1 : 2;
    const int size = blocks + quart_count + (lights ? layers * blocks / 4 : 0);
    std::vector<jshort> values(static_cast<std::size_t>(size));
    if (biomes && dim == 0) (void)host_biomes_ensure(*wd);
    {
        std::lock_guard<std::mutex> guard(mc::net::play_store_write_mutex());
        for (int i = 0; i < sections; ++i) {
            auto* src = mc_store_section_ptr(store, cx, cz, base + i);
            if (!src) continue;
            auto* dst = values.data() + 4096 * i;
            for (int n = 0; n < 4096; ++n) {
                dst[n] = static_cast<jshort>(std::atomic_ref<const std::uint16_t>(src[n])
                                                  .load(std::memory_order_relaxed));
            }
        }
        for (int i = 0; i < quart_count; ++i) {
            const int x = cx * 16 + (i & 3) * 4;
            const int z = cz * 16 + (i & 12);
            const int y = (dim == 0 ? -64 : 0) + (i >> 4) * 4;
            values[blocks + i] = static_cast<jshort>(mc_worldgen_biome_at_store(store, x, y, z));
        }
        if (lights) {
            int err = 0;
            auto* light = dim == 0 ? host_light_fast(*wd, cx, cz, &err)
                                   : host_secondary_light(*wd, store, dim, cx, cz);
            if (!light) return nullptr;
            auto* dst = values.data() + blocks + quart_count;
            for (int layer = 0; layer < layers; ++layer) {
                for (int i = 0; i < sections; ++i) {
                    const auto* data = layer ? mc_light_sky(light, base + i + 1)
                                             : mc_light_block(light, base + i + 1);
                    if (!data) return nullptr;
                    for (int j = 0; j < 2048; j += 2) {
                        *dst++ = static_cast<jshort>(data[j] | (data[j + 1] << 8));
                    }
                }
            }
        }
    }
    auto* result = env->NewShortArray(size);
    if (result) env->SetShortArrayRegion(result, 0, size, values.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldChunkSnapshot", nullptr)
}

jint JNICALL mc_jni_worldLightInDimension(JNIEnv* env, jclass cls, jint dim, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    if (dim == 0) return mc_jni_worldLightAt(env, cls, x, y, z);
    if (!valid_dimension_position(dim, x, y, z)) return MC_LIGHT_AT_Y_OUT;
    auto* wd = world_data_for_java(env, "worldLightInDimension");
    auto* store = locate_store(wd, dim);
    const int cx = x >> 4, cz = z >> 4;
    if (!store || !mc_store_chunk_is_loaded(store, cx, cz)) return MC_LIGHT_AT_NO_DATA;
    auto* light = host_secondary_light(*wd, store, dim, cx, cz);
    if (!light) return MC_LIGHT_AT_NO_DATA;
    if (dim == 2) return mc_light_at(light, x, y, z);
    const int block = mc_light_block_at(light, x, y, z);
    return block < 0 ? block : block << 4;
    MC_JNI_GUARD_END(env, "mc_jni_worldLightInDimension", MC_LIGHT_AT_NO_DATA)
}

jint JNICALL mc_jni_worldStateInDimension(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    if (!valid_dimension_position(dim, x, y, z)) return -1;
    auto* store = locate_store(world_data_for_java(env, "worldStateInDimension"), dim);
    if (!store) return -1;
    std::lock_guard<std::mutex> guard(mc::net::play_store_write_mutex());
    if (!mc_store_chunk_is_loaded(store, x >> 4, z >> 4)) return -1;
    return static_cast<jint>(mc::net::play_store_read_block(store, x, y, z));
    MC_JNI_GUARD_END(env, "mc_jni_worldStateInDimension", -1)
}

jint JNICALL mc_jni_worldAdjustRespawnAnchor(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                             jint expected, jint delta) {
    MC_JNI_GUARD_BEGIN
    if (!valid_dimension_position(dim, x, y, z)) return -1;
    auto* store = locate_store(world_data_for_java(env, "worldAdjustRespawnAnchor"), dim);
    return mc::net::play_adjust_respawn_anchor(store, dim, x, y, z, static_cast<std::uint32_t>(expected), delta);
    MC_JNI_GUARD_END(env, "mc_jni_worldAdjustRespawnAnchor", -1)
}

// Only extended rows enter JNI. Inline reads and writes keep their direct path.
jboolean JNICALL mc_jni_itemDropPatch(JNIEnv* env, jclass, jint slot, jint expected,
                                      jbyteArray patch, jboolean write) {
    const jsize len = patch ? env->GetArrayLength(patch) : 0;
    if (len < 0 || static_cast<std::uint32_t>(len) > mc::drops::kMaxPatchBytes) return JNI_FALSE;
    auto* raw = len ? env->GetByteArrayElements(patch, nullptr) : nullptr;
    if (len && !raw) return JNI_FALSE;
    auto* bytes = reinterpret_cast<std::uint8_t*>(raw);
    const auto id = static_cast<std::uint32_t>(expected);
    const bool ok = write ? mc_itemdrop_write_patch(slot, id, bytes, static_cast<std::uint32_t>(len))
                          : mc_itemdrop_read_patch(slot, id, bytes, static_cast<std::uint32_t>(len));
    if (raw) env->ReleaseByteArrayElements(patch, raw, write || !ok ? JNI_ABORT : 0);
    return ok ? JNI_TRUE : JNI_FALSE;
}

jboolean JNICALL mc_jni_itemDropDimension(JNIEnv*, jclass, jint slot, jint entity_id, jint dim) {
    return mc_itemdrop_assign_dimension(slot, entity_id, dim) ? JNI_TRUE : JNI_FALSE;
}

jboolean JNICALL mc_jni_itemDropOwner(JNIEnv*, jclass, jint slot, jint entity_id, jboolean claimed,
                                      jboolean assigned, jlong most, jlong least) {
    return mc_itemdrop_assign_owner(slot, entity_id, claimed != JNI_FALSE, assigned != JNI_FALSE,
        static_cast<std::uint64_t>(most), static_cast<std::uint64_t>(least)) ? JNI_TRUE : JNI_FALSE;
}

jintArray JNICALL mc_jni_playerTrackers(JNIEnv* env, jclass, jint entity_id) {
    MC_JNI_GUARD_BEGIN
    std::vector<std::int32_t> players;
    mc::net::player_tracking_players(entity_id, players);
    const auto count = static_cast<jsize>(players.size());
    auto result = env->NewIntArray(count);
    if (result && count) {
        const std::vector<jint> ids(players.begin(), players.end());
        env->SetIntArrayRegion(result, 0, count, ids.data());
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_playerTrackers", nullptr)
}

jboolean JNICALL mc_jni_worldBedSafe(JNIEnv* env, jclass, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    if (!valid_dimension_position(0, x, y, z) || !world_data_for_java(env, "worldBedSafe")) return JNI_FALSE;
    // Consult only loaded overworld mobs, once per actual sleep attempt.
    const int count = mc_mobs_count();
    if (count <= 0) return JNI_TRUE;
    std::vector<mc_mob_view> candidates(static_cast<std::size_t>(count));
    const int end = mc_mobs_snapshot(candidates.data(), count);
    for (int i = 0; i < end; ++i) {
        const auto& mob = candidates[i];
        if (!mob.hostile || mob.health <= 0.0) continue;
        const auto* type = mc_mobs_type_by_id(mob.net_type);
        const double radius = type ? type->width * 0.5 : 0.3;
        const double height = type ? type->height : 1.8;
        if (mob.x + radius > x - 7.5 && mob.x - radius < x + 8.5 &&
            mob.z + radius > z - 7.5 && mob.z - radius < z + 8.5 &&
            mob.y + height > y - 5.0 && mob.y < y + 5.0) return JNI_FALSE;
    }
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldBedSafe", JNI_FALSE)
}

jlong JNICALL mc_jni_worldSetBedOccupied(JNIEnv* env, jclass, jint x, jint y, jint z, jint head, jint foot,
                                         jboolean occupied) {
    MC_JNI_GUARD_BEGIN
    if (!valid_dimension_position(0, x, y, z)) return 0;
    auto* store = locate_store(world_data_for_java(env, "worldSetBedOccupied"), 0);
    return mc::net::play_set_bed_occupied(store, x, y, z, static_cast<std::uint32_t>(head),
            static_cast<std::uint32_t>(foot), occupied != JNI_FALSE);
    MC_JNI_GUARD_END(env, "mc_jni_worldSetBedOccupied", 0)
}

jboolean JNICALL mc_jni_publishPlayerBed(JNIEnv* env, jclass, jint entity_id, jlong position, jboolean sleeping) {
    MC_JNI_GUARD_BEGIN
    return mc::net::publish_player_bed(entity_id, position, sleeping != JNI_FALSE) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_publishPlayerBed", JNI_FALSE)
}

jboolean JNICALL mc_jni_publishPlayerMotion(JNIEnv* env, jclass, jint entity_id, jint flags, jboolean echo) {
    MC_JNI_GUARD_BEGIN
    return mc::net::publish_player_motion(entity_id, flags, echo != JNI_FALSE) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_publishPlayerMotion", JNI_FALSE)
}

jboolean JNICALL mc_jni_publishPlayerSwing(JNIEnv* env, jclass, jint entity_id, jboolean off_hand) {
    MC_JNI_GUARD_BEGIN
    return mc::net::publish_player_swing(entity_id, off_hand != JNI_FALSE) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_publishPlayerSwing", JNI_FALSE)
}

jboolean JNICALL mc_jni_publishActiveHand(JNIEnv* env, jclass, jint entity_id, jint flags) {
    MC_JNI_GUARD_BEGIN
    return mc::net::publish_player_hand(entity_id, flags) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_publishActiveHand", JNI_FALSE)
}

jboolean JNICALL mc_jni_playerVisibility(JNIEnv* env, jclass, jint viewer, jlong most, jlong least, jboolean visible) {
    MC_JNI_GUARD_BEGIN
    return mc::net::update_player_visibility(viewer, static_cast<std::uint64_t>(most),
                    static_cast<std::uint64_t>(least), visible != JNI_FALSE) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_playerVisibility", JNI_FALSE)
}

jintArray JNICALL mc_jni_itemDropTrackers(JNIEnv* env, jclass, jint dimension, jint entity_id) {
    MC_JNI_GUARD_BEGIN
    std::vector<std::int32_t> players;
    mc::net::item_tracking_players(dimension, entity_id, players);
    const auto count = static_cast<jsize>(players.size());
    auto result = env->NewIntArray(count);
    if (result && count) {
        const std::vector<jint> ids(players.begin(), players.end());
        env->SetIntArrayRegion(result, 0, count, ids.data());
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_itemDropTrackers", nullptr)
}

jboolean JNICALL mc_jni_splashPotion(JNIEnv* env,jclass,jint wire) {
    MC_JNI_GUARD_BEGIN
    if (wire<=0 || !world_data_for_java(env,"splashPotion")) return JNI_FALSE;
    auto* shot=mc::projectiles::by_id(wire);
    if (!shot || !shot->potion() || shot->area_cloud()) return JNI_FALSE;
    shot->bottle_effect=true;
    return mc::projectiles::update(wire,nullptr) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_splashPotion",JNI_FALSE)
}

jboolean JNICALL mc_jni_potionOnMob(JNIEnv* env,jclass,jint wire,jint target,jint effect,jint duration,
                                      jint amplifier,jdouble amount) {
    MC_JNI_GUARD_BEGIN
    return world_data_for_java(env,"potionOnMob") &&
        mc::net::potion_on_mob(wire,target,effect,duration,amplifier,amount) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_potionOnMob",JNI_FALSE)
}

jintArray JNICALL mc_jni_mobPotionEffects(JNIEnv* env,jclass,jint wire) {
    MC_JNI_GUARD_BEGIN
    if (wire<=0 || !world_data_for_java(env,"mobPotionEffects")) return nullptr;
    std::int32_t data[40]{};
    int n=mc::mobs::potion_snapshot(static_cast<std::uint32_t>(wire),data,static_cast<int>(std::size(data)));
    if (n<=0) return nullptr;
    auto result=env->NewIntArray(n);
    if (result) {
        jint elements[std::size(data)]{};
        std::copy_n(data,n,elements);
        env->SetIntArrayRegion(result,0,n,elements);
    }
    return result;
    MC_JNI_GUARD_END(env,"mc_jni_mobPotionEffects",nullptr)
}

jlong JNICALL mc_jni_mobPotionState(JNIEnv* env, jclass, jint dimension, jint wire, jint id) {
    MC_JNI_GUARD_BEGIN
    if (wire <= 0 || !world_data_for_java(env,"mobPotionState")) return -1;
    return mc::mobs::potion_state(dimension, static_cast<std::uint32_t>(wire), id);
    MC_JNI_GUARD_END(env,"mc_jni_mobPotionState",-1)
}

jlongArray JNICALL mc_jni_mobPotionStates(JNIEnv* env, jclass, jint dimension, jint wire) {
    MC_JNI_GUARD_BEGIN
    if (wire <= 0 || !world_data_for_java(env,"mobPotionStates")) return nullptr;
    std::int64_t rows[mc::mobs::PotionTimers::count]{};
    const int size = mc::mobs::potion_states(dimension,static_cast<std::uint32_t>(wire),rows,
                                             static_cast<int>(std::size(rows)));
    if (size <= 0) return nullptr;
    auto result = env->NewLongArray(size);
    if (result) {
        jlong values[std::size(rows)]{};
        std::copy_n(rows,size,values);
        env->SetLongArrayRegion(result,0,size,values);
    }
    return result;
    MC_JNI_GUARD_END(env,"mc_jni_mobPotionStates",nullptr)
}

jboolean JNICALL mc_jni_updateMobPotion(JNIEnv* env, jclass, jint dimension, jint wire, jint id,
                                       jlong expected, jlong next) {
    MC_JNI_GUARD_BEGIN
    return wire > 0 && world_data_for_java(env,"updateMobPotion") &&
        mc::mobs::update_potion(dimension,static_cast<std::uint32_t>(wire),id,
                               static_cast<std::uint64_t>(expected),static_cast<std::uint64_t>(next))
        ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_updateMobPotion",JNI_FALSE)
}

jint JNICALL mc_jni_reserveArrow(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    return world_data_for_java(env, "reserveArrow") ? mc::projectiles::reserve() : 0;
    MC_JNI_GUARD_END(env, "mc_jni_reserveArrow", 0)
}

jboolean JNICALL mc_jni_writeArrow(JNIEnv* env, jclass, jint id, jboolean launch, jlongArray fields) {
    MC_JNI_GUARD_BEGIN
    if (id <= 0 || !world_data_for_java(env, "writeArrow")) return JNI_FALSE;
    mc::projectiles::Words words{};
    if (fields) {
        if (env->GetArrayLength(fields) != static_cast<jsize>(words.size())) return JNI_FALSE;
        env->GetLongArrayRegion(fields, 0, static_cast<jsize>(words.size()), words.data());
        if (env->ExceptionCheck()) return JNI_FALSE;
    }
    int archer=0;
    if (launch && fields && (words[13] & mc::projectiles::kMobShot)) {
        std::uint8_t uuid[16];
        for (int i=0;i<16;++i)
            uuid[i]=static_cast<std::uint8_t>(static_cast<std::uint64_t>(words[4+i/8]) >> (56-8*(i%8)));
        const auto wire=mc::mobs::wire_from_uuid(uuid);
        mc_mob_view mob{};
        int dimension=-1;
        if (wire && wire<=INT32_MAX && mc::mobs::lookup(wire,dimension,mob) && dimension==words[1] &&
            mob.health>0 && mob.pool_slot>=0 && mc::mobs::skeleton::archer(mob.net_type))
            archer=static_cast<int>(wire);
        // finish consumes a pending ticket even on rejection.
    }
    const bool accepted = launch ? mc::projectiles::finish(id, fields ? &words : nullptr, archer)
                                 : mc::projectiles::update(id, fields ? &words : nullptr);
    return accepted ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_writeArrow", JNI_FALSE)
}

static jlongArray projectile_snapshot_rows(JNIEnv* env, const std::vector<std::int64_t>& rows) {
    if (rows.empty()) return nullptr;
    const auto count = static_cast<jsize>(rows.size());
    auto result = env->NewLongArray(count);
    if (result) env->SetLongArrayRegion(result, 0, count, rows.data());
    return result;
}

jlongArray JNICALL mc_jni_arrowSnapshot(JNIEnv* env, jclass, jint dimension, jint wanted) {
    MC_JNI_GUARD_BEGIN
    if (wanted < 0 || dimension < -1 || dimension > 2 ||
        !world_data_for_java(env, "arrowSnapshot")) return nullptr;
    std::vector<std::int64_t> rows;
    mc::projectiles::snapshot(dimension, wanted, rows);
    return projectile_snapshot_rows(env,rows);
    MC_JNI_GUARD_END(env, "mc_jni_arrowSnapshot", nullptr)
}

jlongArray JNICALL mc_jni_projectileByUuid(JNIEnv* env, jclass, jint dimension, jlong high, jlong low) {
    MC_JNI_GUARD_BEGIN
    if (dimension < 0 || dimension > 2 || !world_data_for_java(env,"projectileByUuid")) return nullptr;
    std::vector<std::int64_t> rows;
    mc::projectiles::snapshot_uuid(dimension,high,low,rows);
    return projectile_snapshot_rows(env,rows);
    MC_JNI_GUARD_END(env, "mc_jni_projectileByUuid", nullptr)
}

jlongArray JNICALL mc_jni_projectilesInBox(JNIEnv* env, jclass, jint dimension, jdouble x0, jdouble y0,
                                          jdouble z0, jdouble x1, jdouble y1, jdouble z1, jboolean anchors) {
    MC_JNI_GUARD_BEGIN
    if (dimension < 0 || dimension > 2 || !world_data_for_java(env,"projectilesInBox")) return nullptr;
    const mc::projectiles::QueryBox bounds{x0,y0,z0,x1,y1,z1,anchors == JNI_TRUE};
    std::vector<std::int64_t> rows;
    mc::projectiles::snapshot(dimension,0,rows,&bounds);
    return projectile_snapshot_rows(env,rows);
    MC_JNI_GUARD_END(env, "mc_jni_projectilesInBox", nullptr)
}

jlongArray JNICALL mc_jni_orbSnapshot(JNIEnv* env, jclass, jint dimension, jint wanted, jint hint) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "orbSnapshot")) return nullptr;
    std::vector<std::int64_t> rows;
    mc::experience::plugin_snapshot(dimension, wanted, hint, rows);
    const auto count = static_cast<jsize>(rows.size());
    auto result = env->NewLongArray(count);
    if (result && count) env->SetLongArrayRegion(result, 0, count, rows.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_orbSnapshot", nullptr)
}

jlongArray JNICALL mc_jni_orbsInBox(JNIEnv* env, jclass, jint dimension, jdouble x0, jdouble y0, jdouble z0,
                                   jdouble x1, jdouble y1, jdouble z1, jdouble radius, jdouble height) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "orbsInBox")) return nullptr;
    const mc::experience::QueryBox box{x0, y0, z0, x1, y1, z1, radius, height};
    std::vector<std::int64_t> rows;
    mc::experience::plugin_snapshot(dimension, 0, -1, rows, &box);
    if (rows.empty()) return nullptr;
    const auto count = static_cast<jsize>(rows.size());
    auto result = env->NewLongArray(count);
    if (result) env->SetLongArrayRegion(result, 0, count, rows.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_orbsInBox", nullptr)
}

jintArray JNICALL mc_jni_arrowTrackers(JNIEnv* env, jclass, jint dimension, jint entity_id) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "arrowTrackers")) return nullptr;
    std::vector<std::int32_t> players;
    mc::net::arrow_tracking_players(dimension, entity_id, players);
    const auto count = static_cast<jsize>(players.size());
    auto result = env->NewIntArray(count);
    if (result && count) {
        const std::vector<jint> ids(players.begin(), players.end());
        env->SetIntArrayRegion(result, 0, count, ids.data());
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_arrowTrackers", nullptr)
}

jintArray JNICALL mc_jni_orbTrackers(JNIEnv* env, jclass, jint dimension, jint entity_id) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "orbTrackers")) return nullptr;
    std::vector<std::int32_t> players;
    mc::net::orb_tracking_players(dimension, entity_id, players);
    const auto count = static_cast<jsize>(players.size());
    auto result = env->NewIntArray(count);
    if (result && count) {
        const std::vector<jint> ids(players.begin(), players.end());
        env->SetIntArrayRegion(result, 0, count, ids.data());
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_orbTrackers", nullptr)
}

static jlongArray mob_snapshot_rows(JNIEnv* env, jint dimension, jint wanted, bool traits) {
    MC_JNI_GUARD_BEGIN
    if (wanted < 0 || !world_data_for_java(env, "mobSnapshot")) return nullptr;
    std::vector<std::int64_t> rows;
    mc::mobs::plugin_snapshot(dimension, static_cast<std::uint32_t>(wanted), rows, traits);
    const auto count = static_cast<jsize>(rows.size());
    auto result = env->NewLongArray(count);
    if (result && count) env->SetLongArrayRegion(result, 0, count, rows.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_mobSnapshot", nullptr)
}

jlongArray JNICALL mc_jni_mobSnapshot(JNIEnv* env, jclass, jint dimension, jint wanted) {
    return mob_snapshot_rows(env,dimension,wanted,false);
}

jint JNICALL mc_jni_fireworkBoost(JNIEnv* env,jclass,jint owner,jint wire,jint dim,jint action,jint item) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"fireworkBoost")) return 0;
    return mc::net::firework_boost(owner,wire,dim,action,item);
    MC_JNI_GUARD_END(env,"mc_jni_fireworkBoost",0)
}

jint JNICALL mc_jni_fishHookPublish(JNIEnv* env,jclass,jint owner,jint wire,jint dim,
        jdouble x,jdouble y,jdouble z,jdouble vx,jdouble vy,jdouble vz,jint hooked,jboolean biting) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"fishHookPublish")) return 0;
    return mc::net::fish_hook_publish(owner,wire,dim,x,y,z,vx,vy,vz,hooked,biting==JNI_TRUE);
    MC_JNI_GUARD_END(env,"mc_jni_fishHookPublish",0)
}

jboolean JNICALL mc_jni_fishHookPull(JNIEnv* env,jclass,jint owner,jint target,jdouble x,jdouble y,jdouble z) {
    MC_JNI_GUARD_BEGIN
    return world_data_for_java(env,"fishHookPull") && mc::net::fish_hook_pull(owner,target,x,y,z)
            ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_fishHookPull",JNI_FALSE)
}

jboolean JNICALL mc_jni_fishHookXp(JNIEnv* env,jclass,jint owner,jint amount) {
    MC_JNI_GUARD_BEGIN
    return world_data_for_java(env,"fishHookXp") && mc::net::fish_hook_xp(owner,amount)
            ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_fishHookXp",JNI_FALSE)
}

jboolean JNICALL mc_jni_launchEnderEye(JNIEnv* env, jclass, jint actor, jint dimension,
        jdouble x, jdouble y, jdouble z, jint tx, jint ty, jint tz) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "launchEnderEye")) return JNI_FALSE;
    return mc::net::launch_ender_eye(actor,dimension,x,y,z,tx,ty,tz) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_launchEnderEye", JNI_FALSE)
}

jintArray JNICALL mc_jni_endState(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"endState") || !mc_store_dimension_store(2)) return nullptr;
    const auto& arena = mc::mobs::end::arena();
    const jint row[] = {arena.phase, arena.gateways, arena.death.remaining};
    auto out = env->NewIntArray(3);
    if (out) env->SetIntArrayRegion(out,0,3,row);
    return out;
    MC_JNI_GUARD_END(env, "mc_jni_endState", nullptr)
}

template <void (*Read)(int, int, std::vector<std::int32_t>&)>
jintArray JNICALL mc_jni_crystalRead(JNIEnv* env, jclass, jint dimension, jint wire) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"crystalRead") || dimension < 0 || dimension > 2 || wire < 0) return nullptr;
    std::vector<std::int32_t> rows;
    Read(dimension,wire,rows);
    const auto size = static_cast<jsize>(rows.size());
    auto out = env->NewIntArray(size);
    if (out && size) {
        std::vector<jint> fields(rows.begin(),rows.end());
        env->SetIntArrayRegion(out,0,size,fields.data());
    }
    return out;
    MC_JNI_GUARD_END(env, "mc_jni_crystalRead", nullptr)
}

jboolean JNICALL mc_jni_endAction(JNIEnv* env, jclass, jint action, jintArray args) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"endAction")) return JNI_FALSE;
    const auto size = args ? env->GetArrayLength(args) : -1;
    if (size > static_cast<jsize>(mc::mobs::end::kMaxCrystals)) return JNI_FALSE;
    std::vector<jint> fields(size > 0 ? size : 0);
    if (size > 0) {
        env->GetIntArrayRegion(args,0,size,fields.data());
        if (env->ExceptionCheck()) return JNI_FALSE;
    }
    const std::vector<std::int32_t> values(fields.begin(),fields.end());
    return mc::net::end_action(action,values.data(),size) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_endAction", JNI_FALSE)
}

jintArray JNICALL mc_jni_worldPortalFrame(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldPortalFrame"), dim);
    mc::nether_portal::Rows result;
    if (!store || !mc::nether_portal::frame(store,{x,y,z},result)) return nullptr;
    const std::vector<jint> data(result.begin(),result.end());
    const auto n = static_cast<jsize>(data.size());
    auto array = env->NewIntArray(n);
    if (array && n) env->SetIntArrayRegion(array,0,n,data.data());
    return array;
    MC_JNI_GUARD_END(env, "mc_jni_worldPortalFrame", nullptr)
}

jboolean JNICALL mc_jni_worldIgnitePortal(JNIEnv* env, jclass, jint dim, jintArray frame) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldIgnitePortal"), dim);
    if (!store || !frame) return JNI_FALSE;
    const auto n = env->GetArrayLength(frame);
    if (n <= 0 || n > mc::nether_portal::kWords * mc::nether_portal::kMaxCells ||
        n % mc::nether_portal::kWords) return JNI_FALSE;
    std::vector<jint> data(n);
    env->GetIntArrayRegion(frame,0,n,data.data());
    if (env->ExceptionCheck()) return JNI_FALSE;
    mc::nether_portal::Rows edits(data.begin(),data.end());
    return mc::nether_portal::ignite(store,edits) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldIgnitePortal", JNI_FALSE)
}

jbyteArray JNICALL mc_jni_mobHead(JNIEnv* env,jclass,jint dimension,jint wire,jint op,jbyteArray slot) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"mobHead") || (op==1)!=(slot!=nullptr)) return nullptr;
    mc::mobs::HeadBytes value;
    if (slot) {
        const auto n=env->GetArrayLength(slot);
        if (n<1 || static_cast<std::size_t>(n)>mc::mobs::max_head_bytes) return nullptr;
        value.resize(static_cast<std::size_t>(n));
        env->GetByteArrayRegion(slot,0,n,reinterpret_cast<jbyte*>(value.data()));
        if (env->ExceptionCheck()) return nullptr;
    }
    if (!mc::mobs::edit_head(dimension,wire,op,value)) return nullptr;
    const auto n=static_cast<jsize>(value.size());
    auto result=env->NewByteArray(n);
    if (result) env->SetByteArrayRegion(result,0,n,reinterpret_cast<const jbyte*>(value.data()));
    return result;
    MC_JNI_GUARD_END(env,"mc_jni_mobHead",nullptr)
}

jlong JNICALL mc_jni_blockEventReceipt(JNIEnv* env,jclass,jlong sequence,jint decision) {
    MC_JNI_GUARD_BEGIN
    if (sequence<=0 || decision<0 || decision>4) return -1;
    return mc::net::block_event_receipt(static_cast<std::uint64_t>(sequence),decision);
    MC_JNI_GUARD_END(env,"mc_jni_blockEventReceipt",-1)
}

jint JNICALL mc_jni_playerPortalCooldown(JNIEnv* env,jclass,jint player,jint value) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"playerPortalCooldown")) return -1;
    return mc::net::player_portal_cooldown(player,value);
    MC_JNI_GUARD_END(env,"mc_jni_playerPortalCooldown",-1)
}

jboolean JNICALL mc_jni_endermanAction(JNIEnv* env,jclass,jint wire,jint op,jint target) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"endermanAction")) return JNI_FALSE;
    return mc::net::enderman_action(wire,op,target) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_endermanAction",JNI_FALSE)
}

jlong JNICALL mc_jni_mobArrowEffects(JNIEnv* env,jclass,jint wire) {
    MC_JNI_GUARD_BEGIN
    if (wire<=0 || !world_data_for_java(env,"mobArrowEffects")) return 0;
    return static_cast<jlong>(mc::mobs::arrow_effects(static_cast<std::uint32_t>(wire)));
    MC_JNI_GUARD_END(env,"mc_jni_mobArrowEffects",0)
}

jintArray JNICALL mc_jni_creeperState(JNIEnv* env,jclass,jint dim,jint wire) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"creeperState") || dim<0 || dim>2 || wire<=0) return nullptr;
    mc::mobs::creeper::Row state{};
    if (!mc::mobs::creeper::read(dim,wire,state)) return nullptr;
    const jint values[]={state[0],state[1],state[2],state[3],state[4],state[5],state[6],state[7]};
    auto out=env->NewIntArray(8);
    if (out) env->SetIntArrayRegion(out,0,8,values);
    return out;
    MC_JNI_GUARD_END(env,"mc_jni_creeperState",nullptr)
}

jboolean JNICALL mc_jni_creeperAction(JNIEnv* env,jclass,jint dim,jint wire,jint op,jint value,jint revision) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"creeperAction") || dim<0 || dim>2 || wire<=0) return JNI_FALSE;
    return mc::net::creeper_action(dim,wire,op,value,revision) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env,"mc_jni_creeperAction",JNI_FALSE)
}

jdoubleArray JNICALL mc_jni_worldFireballs(JNIEnv* env, jclass, jint dim, jint wire) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "worldFireballs") || dim < 0 || dim > 2 || wire < 0) return nullptr;
    std::vector<double> rows;
    mc::net::fireball_snapshots(dim,wire,rows);
    const auto n = static_cast<jsize>(rows.size());
    auto result = env->NewDoubleArray(n);
    if (result && n) env->SetDoubleArrayRegion(result, 0, n, rows.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_worldFireballs", nullptr)
}

jdoubleArray JNICALL mc_jni_worldShulkerFlight(JNIEnv* env, jclass, jint wire) {
    MC_JNI_GUARD_BEGIN
    double values[6]{};
    if (!world_data_for_java(env,"worldShulkerFlight") || wire<=0 || !mc::net::shulker_flight(wire,values))
        return nullptr;
    auto result=env->NewDoubleArray(6);
    if (result) env->SetDoubleArrayRegion(result,0,6,values);
    return result;
    MC_JNI_GUARD_END(env,"mc_jni_worldShulkerFlight",nullptr)
}

jboolean JNICALL mc_jni_worldFireballAction(JNIEnv* env, jclass, jint wire, jint op, jdoubleArray values) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"worldFireballAction") || wire <= 0) return JNI_FALSE;
    const auto n = values ? env->GetArrayLength(values) : 0;
    if (n > 3) return JNI_FALSE;
    double buffer[3]{};
    if (n) env->GetDoubleArrayRegion(values,0,n,buffer);
    return !env->ExceptionCheck() && mc::net::fireball_action(wire,op,buffer,n) ? JNI_TRUE : JNI_FALSE;
    MC_JNI_GUARD_END(env, "mc_jni_worldFireballAction", JNI_FALSE)
}

static jbyteArray tile_bytes(JNIEnv* env, const mc::chunkdata::Bytes& bytes) {
    const auto n = static_cast<jsize>(bytes.size());
    auto result = env->NewByteArray(n);
    if (result) env->SetByteArrayRegion(result, 0, n, reinterpret_cast<const jbyte*>(bytes.data()));
    return result;
}

static bool read_tile_bytes(JNIEnv* env, jbyteArray input, mc::chunkdata::Bytes& bytes, std::size_t limit) {
    if (!input) return false;
    const auto n = env->GetArrayLength(input);
    if (n < 4 || static_cast<std::size_t>(n) > limit) return false;
    bytes.resize(n);
    env->GetByteArrayRegion(input, 0, n, reinterpret_cast<jbyte*>(bytes.data()));
    return !env->ExceptionCheck();
}

jbyteArray JNICALL mc_jni_worldBeacon(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store=locate_store(world_data_for_java(env,"worldBeacon"),dim);
    mc::chunkdata::Beacon row;
    if (!mc::beacons::read(store,{x,y,z},row)) return nullptr;
    return tile_bytes(env,*row.data);
    MC_JNI_GUARD_END(env, "mc_jni_worldBeacon", nullptr)
}

jlong JNICALL mc_jni_worldBeaconInstance(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                        jboolean validate_level) {
    MC_JNI_GUARD_BEGIN
    auto* store=locate_store(world_data_for_java(env,"worldBeaconInstance"),dim);
    mc::chunkdata::Beacon row;
    if (!mc::beacons::read(store,{x,y,z},row) ||
        (validate_level && row.levels!=mc::beacons::measure(store,{x,y,z}))) return 0;
    return static_cast<jlong>(row.instance);
    MC_JNI_GUARD_END(env, "mc_jni_worldBeaconInstance", 0)
}

jboolean JNICALL mc_jni_worldWriteBeacon(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                       jlong instance, jbyteArray expected, jbyteArray proposal) {
    MC_JNI_GUARD_BEGIN
    auto* store=locate_store(world_data_for_java(env,"worldWriteBeacon"),dim);
    mc::chunkdata::Bytes before, after;
    if (!store || !read_tile_bytes(env,expected,before,mc::beacons::kLimit) ||
        !read_tile_bytes(env,proposal,after,mc::beacons::kLimit) ||
        !mc::beacons::write(store,{x,y,z},static_cast<std::uint64_t>(instance),before,after)) return JNI_FALSE;
    mc::net::publish_beacon(dim,x,y,z);
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldWriteBeacon", JNI_FALSE)
}

jbyteArray JNICALL mc_jni_worldEndGateway(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldEndGateway"), dim);
    mc::chunkdata::Bytes bytes;
    if (!store || !mc::gateways::read(store, {x, y, z}, bytes)) return nullptr;
    return tile_bytes(env, bytes);
    MC_JNI_GUARD_END(env, "mc_jni_worldEndGateway", nullptr)
}

jboolean JNICALL mc_jni_worldWriteEndGateway(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                             jbyteArray expected, jbyteArray proposal) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldWriteEndGateway"), dim);
    mc::chunkdata::Bytes before, after;
    if (!store || !read_tile_bytes(env, expected, before, mc::gateways::kLimit) ||
        !read_tile_bytes(env, proposal, after, mc::gateways::kLimit) ||
        !mc::chunkdata::set_gateway(store, x, y, z, before, std::move(after))) return JNI_FALSE;
    mc::net::publish_end_gateway(dim, x, y, z);
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldWriteEndGateway", JNI_FALSE)
}

jbyteArray JNICALL mc_jni_worldSpawner(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldSpawner"), dim);
    mc::chunkdata::Bytes bytes;
    if (!store || !mc::spawners::read(store, {x, y, z}, bytes)) return nullptr;
    return tile_bytes(env, bytes);
    MC_JNI_GUARD_END(env, "mc_jni_worldSpawner", nullptr)
}

jboolean JNICALL mc_jni_worldWriteSpawner(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                             jbyteArray expected, jbyteArray proposal) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldWriteSpawner"), dim);
    mc::chunkdata::Bytes before, after;
    if (!store || !read_tile_bytes(env, expected, before, mc::chunkdata::kMaxBytes) ||
        !read_tile_bytes(env, proposal, after, mc::chunkdata::kMaxBytes) ||
        !mc::spawners::write(store, {x, y, z}, before, after)) return JNI_FALSE;
    mc::net::publish_spawner(dim, x, y, z);
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldWriteSpawner", JNI_FALSE)
}

jlong JNICALL mc_jni_worldTileInstance(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldTileInstance"), dim);
    return static_cast<jlong>(mc::chunkdata::tile_instance(store, x, y, z));
    MC_JNI_GUARD_END(env, "mc_jni_worldTileInstance", 0)
}

jboolean JNICALL mc_jni_worldWritePhysicalTile(JNIEnv* env, jclass, jint dim, jint x, jint y, jint z,
                                               jlong instance, jbyteArray expected, jbyteArray proposal) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "worldWritePhysicalTile"), dim);
    if (!store || instance <= 0) return JNI_FALSE;
    const auto state = mc_store_get(store, x, y, z);
    const bool gateway = state == mc::gateways::state();
    if (!gateway && state != mc::spawners::state()) return JNI_FALSE;
    const auto limit = gateway ? mc::gateways::kLimit : mc::chunkdata::kMaxBytes;
    mc::chunkdata::Bytes before, after;
    if (!read_tile_bytes(env, expected, before, limit) ||
        !read_tile_bytes(env, proposal, after, limit)) return JNI_FALSE;
    const auto owner = static_cast<std::uint64_t>(instance);
    if (gateway) {
        if (!mc::chunkdata::set_gateway(store, x, y, z, owner, before, std::move(after))) return JNI_FALSE;
        mc::net::publish_end_gateway(dim, x, y, z);
    } else {
        if (!mc::spawners::write(store, {x, y, z}, owner, before, after)) return JNI_FALSE;
        mc::net::publish_spawner(dim, x, y, z);
    }
    return JNI_TRUE;
    MC_JNI_GUARD_END(env, "mc_jni_worldWritePhysicalTile", JNI_FALSE)
}

jint JNICALL mc_jni_dragonBreath(JNIEnv* env, jclass, jint actor, jint expected) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"dragonBreath")) return -1;
    return mc::net::dragon_breath(actor,expected);
    MC_JNI_GUARD_END(env, "mc_jni_dragonBreath", -1)
}

jint JNICALL mc_jni_placeCrystal(JNIEnv* env, jclass, jint op, jint actor, jint dim,
        jint x, jint y, jint z, jint expected, jint wire, jint flags, jint bx, jint by, jint bz) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env,"placeCrystal")) return 0;
    return mc::net::place_crystal(op,actor,dim,x,y,z,expected,wire,flags,bx,by,bz);
    MC_JNI_GUARD_END(env, "mc_jni_placeCrystal", 0)
}

jlongArray JNICALL mc_jni_endDragonBattle(JNIEnv* env, jclass) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "endDragonBattle")) return nullptr;
    auto* store = mc_store_dimension_store(2);
    if (!store) return nullptr;
    const auto state = mc::mobs::end::state();
    const auto& arena = mc::mobs::end::arena();
    const jlong fields[] = {state.wire, arena.previous, arena.podium, 0, 64, 0, state.phase};
    const auto* viewers = mc::net::current_dragon_viewers();
    const auto extra = viewers ? (std::max)(std::size_t{1}, viewers->size()) : 0;
    auto result = env->NewLongArray(static_cast<jsize>(7 + extra));
    if (!result) return nullptr;
    env->SetLongArrayRegion(result,0,7,fields);
    if (viewers && !viewers->empty()) {
        static thread_local std::vector<jlong> ids;
        ids.assign(viewers->begin(),viewers->end());
        env->SetLongArrayRegion(result,7,static_cast<jsize>(ids.size()),ids.data());
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_endDragonBattle", nullptr)
}

jdoubleArray JNICALL mc_jni_endDragonParts(JNIEnv* env, jclass, jint dimension, jint wire) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "endDragonParts") || wire <= 0) return nullptr;
    int current = -1;
    mc_mob_view parent{};
    std::array<mc::mobs::HitBox,mc::mobs::kDragonParts> parts{};
    if (!mc::mobs::lookup(static_cast<std::uint32_t>(wire),current,parent) ||
        dimension != current || !mc::mobs::dragon_boxes(parent,parts)) return nullptr;
    std::array<jdouble,mc::mobs::kDragonParts * 5> buffer{};
    std::size_t off = 0;
    for (const auto& part : parts) {
        for (const auto d : {part.x,part.y,part.z,part.width,part.height}) buffer[off++] = d;
    }
    auto result = env->NewDoubleArray(static_cast<jsize>(off));
    if (result) env->SetDoubleArrayRegion(result,0,static_cast<jsize>(off),buffer.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_endDragonParts", nullptr)
}

jlongArray JNICALL mc_jni_mobBreedCause(JNIEnv* env, jclass, jint dimension, jint wire) {
    MC_JNI_GUARD_BEGIN
    std::uint8_t uuid[16]{};
    if (wire <= 0 || !world_data_for_java(env, "mobBreedCause") ||
        !mc::mobs::breed_cause(dimension, static_cast<std::uint32_t>(wire), uuid)) return nullptr;
    jlong halves[2]{};
    for (int i = 0; i < 16; ++i)
        halves[i / 8] = static_cast<jlong>((static_cast<std::uint64_t>(halves[i / 8]) << 8) | uuid[i]);
    auto result = env->NewLongArray(2);
    if (result) env->SetLongArrayRegion(result, 0, 2, halves);
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_mobBreedCause", nullptr)
}

jlongArray JNICALL mc_jni_mobSnapshotWithTraits(JNIEnv* env, jclass, jint dimension, jint wanted) {
    return mob_snapshot_rows(env,dimension,wanted,true);
}

jstring JNICALL mc_jni_mobType(JNIEnv* env, jclass, jint type, jfloatArray dimensions) {
    MC_JNI_GUARD_BEGIN
    if (!dimensions || env->GetArrayLength(dimensions) < 3 || !world_data_for_java(env, "mobType")) return nullptr;
    const auto* def = mc_mobs_type_by_id(type);
    if (!def || !def->name) return nullptr;
    const jfloat values[] = {def->width, def->height, def->max_health};
    env->SetFloatArrayRegion(dimensions, 0, 3, values);
    return env->ExceptionCheck() ? nullptr : env->NewStringUTF(def->name);
    MC_JNI_GUARD_END(env, "mc_jni_mobType", nullptr)
}

jintArray JNICALL mc_jni_mobTrackers(JNIEnv* env, jclass, jint dimension, jint entity_id) {
    MC_JNI_GUARD_BEGIN
    if (!world_data_for_java(env, "mobTrackers")) return nullptr;
    std::vector<std::int32_t> players;
    mc::net::mob_tracking_players(dimension, entity_id, players);
    const auto count = static_cast<jsize>(players.size());
    auto result = env->NewIntArray(count);
    if (result && count) {
        const std::vector<jint> ids(players.begin(), players.end());
        env->SetIntArrayRegion(result, 0, count, ids.data());
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_mobTrackers", nullptr)
}

jlongArray JNICALL mc_jni_itemDropSnapshot(JNIEnv* env, jclass, jint dimension, jint wanted) {
    MC_JNI_GUARD_BEGIN
    auto* store = locate_store(world_data_for_java(env, "itemDropSnapshot"), dimension);
    if (env->ExceptionCheck()) return nullptr;
    std::vector<std::int64_t> rows;
    mc_itemdrop_snapshot(store, dimension, static_cast<std::uint32_t>(wanted), rows);
    const auto count = static_cast<jsize>(rows.size());
    auto result = env->NewLongArray(count);
    if (result && count) env->SetLongArrayRegion(result, 0, count, rows.data());
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_itemDropSnapshot", nullptr)
}

jboolean JNICALL mc_jni_dimensionTeleportRelative(JNIEnv*, jclass, jint entity_id, jint dimension,
                                                  jdouble x, jdouble y, jdouble z,
                                                  jfloat yaw, jfloat pitch, jint relatives) {
    return mc_play_request_dimension_tp_relative(entity_id, dimension, x, y, z, yaw, pitch, relatives)
            ? JNI_TRUE : JNI_FALSE;
}

jboolean JNICALL mc_jni_dimensionTeleportFacing(JNIEnv*, jclass, jint entity_id, jint dimension,
                                                jdouble x, jdouble y, jdouble z, jfloat yaw, jfloat pitch) {
    return mc_play_request_dimension_tp_facing(entity_id, dimension, x, y, z, yaw, pitch)
            ? JNI_TRUE : JNI_FALSE;
}

// B2：/execute in <dimension> run tp —— 登记跨维度传送请求（连接线程消费）。
jboolean JNICALL mc_jni_dimensionTeleport(JNIEnv*, jclass, jint entity_id, jint dimension,
                                          jdouble x, jdouble y, jdouble z) {
    const int rc = mc_play_request_dimension_tp(static_cast<int>(entity_id),
                                                static_cast<int>(dimension),
                                                static_cast<double>(x),
                                                static_cast<double>(y),
                                                static_cast<double>(z));
    return rc == 1 ? JNI_TRUE : JNI_FALSE;
}

#if defined(_MSC_VER)
#pragma optimize("", off) // 恢复宿主 Debug 目标的默认 /Od（后续代码保持原行为）
#endif

// ---------------------------------------------------------------------------
//  P1-05：Java → C++ PLAY 发包
//
//  Java 侧（com.mcchajian.rt.chat.MessageBridge）把 Adventure Component 编码成
//  774 网络 NBT 字节后传进来，这里只加帧并写到目标连接。target=0 表示广播。
//  返回实际写出成功的连接数；-1 表示参数/编码错误（不静默）。
// ---------------------------------------------------------------------------
static std::vector<std::uint8_t>& play_payload_scratch() {
    static thread_local std::vector<std::uint8_t> bytes;
    return bytes;
}

template<class Route>
static jint send_play_payload(JNIEnv* env, jbyteArray payload, const Route& route) {
    MC_JNI_GUARD_BEGIN
    if (env == nullptr || payload == nullptr) {
        return -1;
    }
    // P-perf4-H4：0 连接快路 —— 没有任何 PLAY 连接时直接返回 0，连 Java byte[] 都不拷贝
    // （sendMessage 在无玩家/进服前窗口走这里；原实现仍付 GetArrayLength+Region+vector）。
    if (mc::net::play_slots_count() == 0) {
        return 0;
    }
    const jsize length = env->GetArrayLength(payload);
    // P-perf4-H4：thread-local 复用缓冲 —— 原实现每次调用都构造 std::vector
    // （一次堆分配）。PLAY 消息是小包高频路径，容量在这里只增不减，稳态零分配。
    auto& bytes = play_payload_scratch();
    bytes.resize(static_cast<std::size_t>(length));
    if (length > 0) {
        env->GetByteArrayRegion(payload, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
            return -1;
        }
    }
    const auto* data = bytes.empty() ? nullptr : bytes.data();
    const std::uint64_t sent = route(data, bytes.size());
    return static_cast<jint>(sent > 0x7FFFFFFF ? 0x7FFFFFFF : sent);
    MC_JNI_GUARD_END(env, "mc_jni_sendPlayPacket", -1)
}

jint JNICALL mc_jni_sendPlayPacket(JNIEnv* env, jclass, jint target, jint packet_id,
                                   jbyteArray payload) {
    return send_play_payload(env, payload, [=](const std::uint8_t* data, std::size_t length) {
        return mc::net::play_send_encoded_packet(target, packet_id, data, length);
    });
}

jint JNICALL mc_jni_openBookPreview(JNIEnv* env, jclass, jint target, jint item, jbyteArray patch) {
    return send_play_payload(env, patch, [=](const std::uint8_t* data, std::size_t length) {
        return mc::net::play_open_book_preview(target, item, data, length);
    });
}

jint JNICALL mc_jni_sendPlayPacketInDimension(JNIEnv* env, jclass, jint target, jint dimension,
                                              jint packet_id, jbyteArray payload) {
    if (target <= 0 || dimension < 0 || dimension > 2) return -1;
    return send_play_payload(env, payload, [=](const std::uint8_t* data, std::size_t length) {
        return mc::net::play_send_targeted_dimension_packet(target, dimension, packet_id, data, length);
    });
}

jint JNICALL mc_jni_sendPlayPacketInChunk(JNIEnv* env, jclass, jint target, jint dimension, jint cx, jint cz,
                                          jint packet_id, jbyteArray payload) {
    if (target <= 0 || dimension < 0 || dimension > 2 || packet_id < 0) return -1;
    return send_play_payload(env, payload, [=](const std::uint8_t* data, std::size_t length) {
        return mc::net::play_send_targeted_chunk_packet(target, dimension, cx, cz, packet_id, data, length);
    });
}

jint JNICALL mc_jni_sendPlayPacketInDimensionBatch(JNIEnv* env, jclass, jintArray targets,
                                                   jint count, jint dimension, jint packet_id,
                                                   jbyteArray payload) {
    if (!env || !targets || !payload || dimension < 0 || dimension > 2 || packet_id < 0 ||
            count < 0 || count > static_cast<jint>(mc::net::kPlayDimensionBatchLimit) ||
            count > env->GetArrayLength(targets)) return -1;
    if (!count || mc::net::play_slots_count() == 0) return 0;
    std::array<jint, mc::net::kPlayDimensionBatchLimit> input;
    env->GetIntArrayRegion(targets, 0, count, input.data());
    if (env->ExceptionCheck()) return -1;
    std::array<std::int32_t, mc::net::kPlayDimensionBatchLimit> ids;
    for (std::size_t i = 0; i < static_cast<std::size_t>(count); ++i) {
        if (input[i] <= 0) return -1;
        ids[i] = input[i];
    }
    return send_play_payload(env, payload, [&](const std::uint8_t* data, std::size_t length) {
        return mc::net::play_send_targeted_dimension_batch(
                ids.data(), static_cast<std::size_t>(count), dimension, packet_id, data, length);
    });
}

jint JNICALL mc_jni_storeRollback_host(JNIEnv* env, jclass cls, jint x, jint y, jint z,
                                       jint expected, jint prior) {
    const jint restored = mc_jni_storeRollback(env, cls, x, y, z, expected, prior);
    if (restored != 0) {
        mc::net::legacy_block_rollback(0,x,y,z,expected,prior);
        mc::net::play_light_mark_change_dim(0,x,y,z,expected,prior);
        mc::net::play_broadcast_block_update(x, y, z, static_cast<std::uint32_t>(prior));
    }
    return restored;
}

void JNICALL mc_jni_queueBlockUpdate(JNIEnv*, jclass, jint x, jint y, jint z, jint state) {
    if (state >= 0 && state <= 0xFFFF) {
        mc::net::play_broadcast_block_update(x, y, z, static_cast<std::uint32_t>(state));
    }
}

// Java StoreView / command writes (/setblock, /fill, plugin setType) bypass the C++
// play_store_write_block path; queue the old->new change into the same tick-thread
// pending ring so neighbour notifications (blockupdates engine), light rebuild and
// redstone on_world_change all observe the write.  Must run on the tick thread or
// before the tick drain; play_light_mark_change is ring/mutex protected.
void JNICALL mc_jni_queueEngineChange(JNIEnv*, jclass, jint x, jint y, jint z,
                                      jint old_state, jint new_state) {
    if (old_state >= 0 && old_state <= 0xFFFF && new_state >= 0 && new_state <= 0xFFFF) {
        mc::net::play_light_mark_change(x, y, z, static_cast<std::uint32_t>(old_state),
                                        static_cast<std::uint32_t>(new_state));
    }
}

void JNICALL mc_jni_setPlayPluginChannels(JNIEnv* env, jclass, jobjectArray channels) {
    MC_JNI_GUARD_BEGIN
    if (channels == nullptr) return;
    std::unordered_set<std::string> incoming;
    const jsize count = env->GetArrayLength(channels);
    for (jsize i = 0; i < count; ++i) {
        auto name = static_cast<jstring>(env->GetObjectArrayElement(channels, i));
        if (name == nullptr) return;
        const char* text = env->GetStringUTFChars(name, nullptr);
        if (text != nullptr) {
            try {
                incoming.emplace(text);
            } catch (...) {
                env->ReleaseStringUTFChars(name, text);
                env->DeleteLocalRef(name);
                throw;
            }
            env->ReleaseStringUTFChars(name, text);
        }
        env->DeleteLocalRef(name);
        if (text == nullptr) return;
    }
    mc::net::play_plugin_channels(std::move(incoming));
    MC_JNI_GUARD_END_VOID(env, "mc_jni_setPlayPluginChannels")
}

jobjectArray JNICALL mc_jni_getPlayPluginChannels(JNIEnv* env, jclass, jint target) {
    MC_JNI_GUARD_BEGIN
    const auto channels = mc::net::play_plugin_listening_channels(target);
    if (channels.empty()) return nullptr;
    jclass string_class = env->FindClass("java/lang/String");
    if (string_class == nullptr) return nullptr;
    jobjectArray result = env->NewObjectArray(static_cast<jsize>(channels.size()), string_class, nullptr);
    env->DeleteLocalRef(string_class);
    if (result == nullptr) return nullptr;
    for (std::size_t i = 0; i < channels.size(); ++i) {
        jstring name = env->NewStringUTF(channels[i].c_str());
        if (name == nullptr) return nullptr;
        env->SetObjectArrayElement(result, static_cast<jsize>(i), name);
        env->DeleteLocalRef(name);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
    MC_JNI_GUARD_END(env, "mc_jni_getPlayPluginChannels", nullptr)
}

void JNICALL mc_jni_sendPlayPluginMessage(JNIEnv* env, jclass, jint target,
                                         jstring channel, jbyteArray data) {
    MC_JNI_GUARD_BEGIN
    if (target <= 0 || channel == nullptr || data == nullptr || mc::net::play_slots_count() == 0) return;
    const jsize length = env->GetArrayLength(data);
    if (static_cast<std::size_t>(length) > mc::net::kPlayClientboundCustomPayloadMax) return;
    const char* text = env->GetStringUTFChars(channel, nullptr);
    if (text == nullptr) return;
    std::string key;
    try {
        key = text;
    } catch (...) {
        env->ReleaseStringUTFChars(channel, text);
        throw;
    }
    env->ReleaseStringUTFChars(channel, text);
    std::vector<std::uint8_t> bytes(static_cast<std::size_t>(length));
    if (length != 0) {
        env->GetByteArrayRegion(data, 0, length, reinterpret_cast<jbyte*>(bytes.data()));
        if (env->ExceptionCheck()) return;
    }
    (void)mc::net::play_plugin_send(target, key, bytes.data(), bytes.size());
    MC_JNI_GUARD_END_VOID(env, "mc_jni_sendPlayPluginMessage")
}

void drain_play_plugin_messages(JNIEnv* env) {
    struct Dispatch {
        JNIEnv* env;
        jclass bridge;
        jmethodID receive;
    } dispatch{env, env->FindClass("com/mcchajian/rt/messaging/PlayPluginMessaging"), nullptr};
    if (dispatch.bridge != nullptr) {
        dispatch.receive = env->GetStaticMethodID(dispatch.bridge, "receive", "(ILjava/lang/String;[B)V");
    }
    if (dispatch.receive == nullptr) {
        if (env->ExceptionCheck()) env->ExceptionDescribe();
        env->ExceptionClear();
    }
    mc::net::play_plugin_messages_drain([](void* ctx, std::int32_t target, const std::string& channel,
                                          const std::uint8_t* data, std::size_t length) {
        const auto& d = *static_cast<Dispatch*>(ctx);
        if (d.receive == nullptr) return;
        JNIEnv* jni = d.env;
        if (jni->PushLocalFrame(2) == JNI_OK) {
            const auto size = static_cast<jsize>(length);
            jstring name = jni->NewStringUTF(channel.c_str());
            jbyteArray bytes = name != nullptr ? jni->NewByteArray(size) : nullptr;
            if (bytes != nullptr && size != 0) {
                jni->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte*>(data));
            }
            if (bytes != nullptr && !jni->ExceptionCheck()) {
                jni->CallStaticVoidMethod(d.bridge, d.receive, static_cast<jint>(target), name, bytes);
            }
            jni->PopLocalFrame(nullptr);
        }
        if (jni->ExceptionCheck()) {
            jni->ExceptionDescribe();
            jni->ExceptionClear();
        }
    }, &dispatch);
    if (dispatch.bridge != nullptr) env->DeleteLocalRef(dispatch.bridge);
}

} // namespace

// ---------------------------------------------------------------------------
//  世界时间 JNI 接线（NativeBridge.worldtime* 的实现前提，声明见 jvm_host.h）
// ---------------------------------------------------------------------------
void set_host_worldtime(struct mc_worldtime* world_time) noexcept {
    // 调用线程 = 宿主 tick 线程（main.cpp 在世界时间初始化后、bind_bridge 之前调用）。
    // 先发布线程身份再发布指针：JNI 入口先读指针，读不到即判"未接线"。
    g_host_worldtime_thread.store(std::this_thread::get_id(), std::memory_order_release);
    g_host_worldtime.store(world_time, std::memory_order_release);
}

// ---------------------------------------------------------------------------
//  P1-12：世界数据通道接线（NativeBridge.worldBiome* / world*LightAt 的实现前提）
// ---------------------------------------------------------------------------
void set_host_world_data(struct mc_chunk_store* store, const char* region_dir) noexcept {
    HostWorldData& wd = host_world_storage();
    // 清空旧状态（幂等；重复调用以最后一次为准）：逐槽位释放 107 KB 光照块。
    for (auto& slot : wd.secondary) {
        mc_light_destroy(slot.light);
        slot = {};
    }
    for (HostLightSlot& slot : wd.slots) {
        if (slot.lc != nullptr) {
            mc_light_destroy(slot.lc);
        }
        slot = HostLightSlot{};
    }
    wd.light_hits = 0;
    wd.light_computes = 0;
    wd.light_from_save = 0;
    wd.light_misses = 0;
    wd.light_failures = 0;
    wd.biome_state = 0;
    wd.biome_rc = 0;
    wd.store = store;
    wd.region_dir = (region_dir == nullptr) ? std::string() : std::string(region_dir);
    // 调用线程 = 宿主 tick 线程（main.cpp 在 store 装载后、bind_bridge 之前调用）。
    // store == nullptr -> 不发布通道（JNI 一律抛"未接线"，绝不返回编造值）。
    g_host_world_data_thread.store(std::this_thread::get_id(), std::memory_order_release);
    g_host_world_data.store(store == nullptr ? nullptr : &wd, std::memory_order_release);
}

void host_world_invalidate_light() noexcept {
    HostWorldData* const wd = g_host_world_data.load(std::memory_order_acquire);
    if (wd == nullptr) {
        return;
    }
    // 只允许 tick 线程（写入路径本来就只在 tick 线程）：其它线程直接 no-op，
    // 绝不与 tick 线程的查询/重算并发改槽位。
    if (g_host_world_data_thread.load(std::memory_order_acquire) != std::this_thread::get_id()) {
        return;
    }
    for (auto& slot : wd->secondary) {
        mc_light_destroy(slot.light);
        slot = {};
    }
    for (HostLightSlot& slot : wd->slots) {
        if (slot.lc != nullptr) {
            mc_light_destroy(slot.lc);
        }
        slot = HostLightSlot{};
    }
}

void release_host_world_data() noexcept {
    host_world_invalidate_light();
    g_host_world_data.store(nullptr, std::memory_order_release);
}

// ---------------------------------------------------------------------------
//  对外：AppCDS 规划 / dump 前置检查 / dump 收尾
// ---------------------------------------------------------------------------
bool cds_dump_requested() noexcept {
#if defined(_WIN32)
    const char* value = std::getenv("MCCHAJIAN_CDS_DUMP");
    return value != nullptr && value[0] != '\0' && std::strcmp(value, "0") != 0;
#else
    return false;
#endif
}

bool cds_dump_preflight(std::string& message) {
    message.clear();
#if defined(_WIN32)
    if (env_or_empty("MCCHAJIAN_CDS") == "0") {
        message = "cds dump skipped: disabled by MCCHAJIAN_CDS=0";
        return false;
    }
    const CdsPaths paths = resolve_cds_paths();
    if (!paths.ok) {
        message = "cds dump skipped: cannot resolve module path";
        return false;
    }
    CdsFileStat rt_jar;
    CdsFileStat demo_jar;
    if (!stat_file(paths.rt_jar, rt_jar) || !stat_file(paths.demo_jar, demo_jar)) {
        message = "cds dump skipped: cds jars missing (" + paths.rt_jar + ")";
        return false;
    }
    std::uint64_t rt_time = 0;
    std::uint64_t demo_time = 0;
    std::uint64_t genapi_time = 0;
    if (!stat_dir_ctime(paths.rt_classes, rt_time)) {
        message = "cds dump skipped: java/rt classes missing (" + paths.rt_classes + ")";
        return false;
    }
    if (!stat_dir_ctime(paths.demo_classes, demo_time)) {
        message = "cds dump skipped: java/demo classes missing (" + paths.demo_classes + ")";
        return false;
    }
    if (!stat_dir_ctime(paths.genapi_classes, genapi_time)) {
        message = "cds dump skipped: generated api classes missing";
        return false;
    }

    // 快速判定：没有源码比 class 目录新、gen-api 目录未重建 → 直接 dump。
    std::vector<CdsFileEntry> sources;
    if (!collect_source_files(paths, sources)) {
        message = "cds dump skipped: cannot scan java sources";
        return false;
    }
    const std::string demo_prefix = "java\\demo\\src\\";
    bool source_newer = false;
    for (const CdsFileEntry& source : sources) {
        const bool is_demo = source.rel.compare(0, demo_prefix.size(), demo_prefix) == 0;
        if (source.mtime > (is_demo ? demo_time : rt_time)) {
            source_newer = true;
            break;
        }
    }
    if (source_newer || genapi_time != 0) {
        // 源码/gen-api 被重写过：用上一份归档清单里的内容指纹确认"内容没变"。
        // （gen-registry -Verify 会用相同内容重写 BlockRegistry.java，mtime 变化
        //   但内容不变 —— 这种情况必须允许重新 dump，否则 CDS 永远无法更新。）
        std::string meta_text;
        CdsMeta previous;
        const bool have_previous = read_all_text(paths.meta, meta_text) &&
                                   parse_meta(meta_text, previous);
        if (source_newer) {
            if (!have_previous) {
                message = "cds dump skipped: java classes older than sources "
                          "(run scripts/build-java-rt.ps1 before build-native)";
                return false;
            }
            std::string reason;
            if (!sources_match_meta(paths, previous, meta_text, reason)) {
                message = "cds dump skipped: java sources changed (" + reason + ")";
                return false;
            }
        }
        std::string reason;
        if (have_previous) {
            if (!genapi_matches_meta(paths, previous, meta_text, reason)) {
                message = "cds dump skipped: generated api classes changed (" + reason + ")";
                return false;
            }
        } else {
            // 首份归档：要求 gen-api 生成物比 java class 目录旧（即 java 构建在其后完成）。
            std::vector<CdsFileEntry> gen_classes;
            if (!collect_genapi_files(paths, gen_classes)) {
                message = "cds dump skipped: cannot scan generated api classes";
                return false;
            }
            for (const CdsFileEntry& gen : gen_classes) {
                if (gen.mtime > rt_time) {
                    message = "cds dump skipped: generated api classes newer than "
                              "java classes (run build-java-rt after gen-api)";
                    return false;
                }
            }
        }
    }
    if (::CreateDirectoryA(paths.cds_dir.c_str(), nullptr) == 0 &&
        ::GetLastError() != ERROR_ALREADY_EXISTS) {
        message = "cds dump skipped: cannot create " + paths.cds_dir;
        return false;
    }
    return true;
#else
    message = "cds not supported on this platform";
    return false;
#endif
}

CdsPlan plan_cds(const std::string& base_classpath,
                 const std::string& runtime_classpath,
                 bool custom_classpath,
                 bool classpath_extended,
                 bool dump_mode,
                 bool probe) {
    CdsPlan plan;
    plan.classpath = runtime_classpath;
#if defined(_WIN32)
    const CdsPaths paths = resolve_cds_paths();
    // 状态日志默认**完全静默**：默认 `40 --fast` 的 stdout+stderr 必须逐字不变
    // （回退无 CDS 是正常路径，不是错误）。仅 --probe / MCCHAJIAN_CDS_DEBUG=1
    // 时把启用/回退原因写到 stderr（不影响 stdout 行数）。
    const bool verbose = probe || env_or_empty("MCCHAJIAN_CDS_DEBUG") == "1";
    if (env_or_empty("MCCHAJIAN_CDS") == "0") {
        if (verbose) {
            plan.message = "[host] cds: disabled by MCCHAJIAN_CDS=0";
        }
        return plan;
    }
    if (custom_classpath) {
        if (verbose) {
            plan.message = "[host] cds: skipped (explicit --classes classpath)";
        }
        return plan;
    }
    if (classpath_extended) {
        if (verbose) {
            plan.message = "[host] cds: skipped (capability classpath extension)";
        }
        return plan;
    }
    if (!paths.ok) {
        if (verbose) {
            plan.message = "[host] cds fallback: cannot resolve module path";
        }
        return plan;
    }
    if (runtime_classpath.size() <= base_classpath.size() ||
        runtime_classpath.compare(0, base_classpath.size(), base_classpath) != 0) {
        if (verbose) {
            plan.message = "[host] cds fallback: base classpath prefix mismatch";
        }
        return plan;
    }
    std::string jar_cp = paths.rt_jar + ";" + paths.demo_jar +
                         runtime_classpath.substr(base_classpath.size());
    normalize_win_separators(jar_cp);
    const std::string log_env = env_or_empty("MCCHAJIAN_CDS_LOG");

    if (dump_mode) {
        std::uint64_t rt_time = 0;
        std::uint64_t demo_time = 0;
        std::uint64_t genapi_time = 0;
        std::string jvm_dir;
        if (!stat_dir_ctime(paths.rt_classes, rt_time) ||
            !stat_dir_ctime(paths.demo_classes, demo_time) ||
            !stat_dir_ctime(paths.genapi_classes, genapi_time) ||
            !locate_jvm_dir(jvm_dir)) {
            plan.message = "[host] cds dump skipped: cannot stat build dirs";
            return plan;
        }
        (void)::CreateDirectoryA(paths.cds_dir.c_str(), nullptr);
        plan.classpath = jar_cp;
        plan.options.dump_archive = true;
        plan.options.archive_path = paths.archive + ".tmp-" +
            std::to_string(static_cast<unsigned long>(::GetCurrentProcessId()));
        plan.options.jvm_log = !log_env.empty();
        if (plan.options.jvm_log) {
            plan.options.log_path = log_env;
        }
        plan.archive_final = paths.archive;
        plan.meta_path = paths.meta;
        plan.meta_text = build_meta_text(paths, current_dir(), jar_cp, jvm_dir, rt_time,
                                         demo_time, genapi_time,
                                         split_classpath(jar_cp));
        if (plan.meta_text.empty()) {
            plan.options.dump_archive = false;
            plan.message = "[host] cds dump skipped: cannot hash java sources/generated classes";
            return plan;
        }
        if (verbose) {
            plan.message = "[host] cds dump: archive=" + paths.archive;
        }
        return plan;
    }

    std::string reason;
    std::string final_cp;
    if (!cds_assets_usable(paths, base_classpath, runtime_classpath, final_cp, reason)) {
        if (verbose) {
            plan.message = "[host] cds fallback: " + reason;
        }
        return plan;
    }
    plan.classpath = final_cp;
    plan.options.use_archive = true;
    plan.options.archive_path = paths.archive;
    plan.options.jvm_log = !log_env.empty();
    if (plan.options.jvm_log) {
        plan.options.log_path = log_env;
    }
    if (verbose) {
        CdsFileStat archive_stat;
        (void)stat_file(paths.archive, archive_stat);
        plan.message = "[host] cds: enabled archive=" + paths.archive +
                       " (" + std::to_string(archive_stat.size) + " bytes)";
    }
    return plan;
#else
    (void)base_classpath;
    (void)custom_classpath;
    (void)classpath_extended;
    (void)dump_mode;
    (void)probe;
    return plan;
#endif
}

void cds_dump_finalize(const CdsPlan& plan) noexcept {
#if defined(_WIN32)
    if (!plan.options.dump_archive) {
        return;
    }
    CdsFileStat archive_stat;
    if (!stat_file(plan.options.archive_path, archive_stat) ||
        archive_stat.size < kCdsMinArchiveBytes) {
        std::fprintf(stderr, "[host] cds dump failed: archive not created (%s)\n",
                     plan.options.archive_path.c_str());
        std::remove(plan.options.archive_path.c_str());
        return;
    }
    if (!archive_header_ok(plan.options.archive_path)) {
        std::fprintf(stderr, "[host] cds dump failed: archive header invalid (%s)\n",
                     plan.options.archive_path.c_str());
        std::remove(plan.options.archive_path.c_str());
        return;
    }
    // JVM 会把生成的归档标记为只读（-r-xr-xr-x）；替换旧归档前先清掉只读属性。
    (void)::SetFileAttributesA(plan.archive_final.c_str(), FILE_ATTRIBUTE_NORMAL);
    if (::MoveFileExA(plan.options.archive_path.c_str(), plan.archive_final.c_str(),
                      MOVEFILE_REPLACE_EXISTING | MOVEFILE_WRITE_THROUGH) == 0) {
        std::fprintf(stderr, "[host] cds dump failed: cannot publish archive (%s, err=%lu)\n",
                     plan.archive_final.c_str(),
                     static_cast<unsigned long>(::GetLastError()));
        std::remove(plan.options.archive_path.c_str());
        return;
    }
    // 发布后记录归档的 size/mtime（运行期据此发现归档被截断/覆盖）。
    CdsFileStat published;
    std::string meta_text = plan.meta_text;
    if (stat_file(plan.archive_final, published)) {
        meta_text += "archive=" + std::to_string(published.size) + "|" +
                     std::to_string(published.mtime) + "\n";
    }
    if (!write_text_atomic(plan.meta_path, meta_text)) {
        std::fprintf(stderr, "[host] cds dump failed: cannot write metadata (%s)\n",
                     plan.meta_path.c_str());
        return;
    }
    std::fprintf(stderr, "[host] cds dump complete: archive=%s bytes=%llu\n",
                 plan.archive_final.c_str(),
                 static_cast<unsigned long long>(archive_stat.size));
#endif
}

JvmHost::~JvmHost() { destroy(); }

bool JvmHost::create(const std::string& classpath, const CdsOptions& cds, std::string& error) {
#if defined(_WIN32)
    std::string jvm_dir;
    if (!locate_jvm_dir(jvm_dir)) {
        error = "jvm.dll not found (checked JAVA_HOME and PATH)";
        return false;
    }
    const std::string jvm_path = jvm_dir + "/jvm.dll";
    HMODULE jvm_module = ::LoadLibraryExA(jvm_path.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
    if (jvm_module == nullptr) {
        error = "LoadLibrary(" + jvm_path + ") failed: " +
                std::to_string(static_cast<long>(::GetLastError()));
        return false;
    }
    const FARPROC proc = ::GetProcAddress(jvm_module, "JNI_CreateJavaVM");
    if (proc == nullptr) {
        error = "JNI_CreateJavaVM not exported by " + jvm_path;
        return false;
    }
    CreateJavaVmFn create_vm = nullptr;
    static_assert(sizeof(create_vm) == sizeof(proc), "function pointer size mismatch");
    std::memcpy(&create_vm, &proc, sizeof(create_vm));
#endif

    // 选项字符串必须在 JNI_CreateJavaVM 返回前保持有效。
    std::vector<std::string> option_strings;
    option_strings.reserve(3);
    option_strings.push_back("-Djava.class.path=" + classpath);
    option_strings.push_back("-Xmx256m");
    if (astrium::lite::enabled()) {
        // 限制非堆增长；存在用户 JVM 选项时不强加收集器和内存参数，避免互斥选项冲突。
        const auto configured = [](const char* key) {
            const char* value = std::getenv(key);
            return value && *value;
        };
        if (!configured("JAVA_TOOL_OPTIONS") && !configured("_JAVA_OPTIONS")) {
            option_strings.emplace_back("-Xms32m");
            option_strings.emplace_back("-XX:+UseSerialGC");
            option_strings.emplace_back("-XX:MaxMetaspaceSize=128m");
            option_strings.emplace_back("-XX:ReservedCodeCacheSize=64m");
            option_strings.emplace_back("-XX:MaxDirectMemorySize=64m");
            std::printf("[lite] heap_mib=32..256 metaspace_mib=128 code_mib=64 direct_mib=64 gc=Serial\n");
        } else {
            std::printf("[lite] external JVM options: additional JVM limits skipped\n");
        }
    }
    option_strings.push_back("-Dmcchajian.plugin.class=com.mcchajian.demo.DemoPlugin");
    // 宿主权威：ShadowMemory 只做 RegisterNatives 探针，不在 Java 侧加载库。
    option_strings.push_back("-Dmcchajian.shadow.native.bound=true");
    // 统一 UTF-8：C++ 侧 stdout 是 UTF-8，Java 侧默认跟随系统代码页（Windows 常为 GBK），
    // 不统一会让插件中文日志/异常消息在混合输出里乱码。JDK19+ 用 stdout/stderr.encoding，
    // 同时保留 file.encoding 兼容旧行为。
    option_strings.push_back("-Dfile.encoding=UTF-8");
    option_strings.push_back("-Dstdout.encoding=UTF-8");
    option_strings.push_back("-Dstderr.encoding=UTF-8");
    // 兼容层诊断：MCCHAJIAN_CLASSLOG=<file> 时把 JVM 类加载日志写到该文件
    // （-Xlog:class+load=info；默认不设置 → JVM 选项/输出/行为逐字不变）。
    // 用途：证明默认运行时 mixin/ASM/影子类根本没有被类加载。
    {
        const char* classlog = std::getenv("MCCHAJIAN_CLASSLOG");
        if (classlog != nullptr && classlog[0] != '\0') {
            option_strings.push_back(std::string("-Xlog:class+load=info:file=") + classlog);
        }
    }

    // AppCDS：归档由 build-native.ps1 在构建期用同一 classpath 生成（dump 模式），
    // 正常模式只有 plan_cds() 全部校验通过才会传 use_archive=true。
    // 默认用 -Xlog:cds=off 抑制 JVM 的 cds warning 打到 stdout，保证默认 stdout
    // 仍是 43 行；MCCHAJIAN_CDS_LOG=<file> 时才把 cds 日志写到该文件（诊断用）。
    if (cds.use_archive) {
        option_strings.push_back("-XX:SharedArchiveFile=" + cds.archive_path);
        option_strings.push_back("-Xshare:auto");
    }
    if (cds.dump_archive) {
        option_strings.push_back("-XX:ArchiveClassesAtExit=" + cds.archive_path);
    }
    if (cds.jvm_log) {
        option_strings.push_back("-Xlog:cds=info:file=" + cds.log_path);
    } else if (cds.use_archive) {
        option_strings.push_back("-Xlog:cds=off");
    }

    std::vector<JavaVMOption> options(option_strings.size());
    for (std::size_t i = 0; i < option_strings.size(); ++i) {
        options[i].optionString = option_strings[i].data();
        options[i].extraInfo = nullptr;
    }

    JavaVMInitArgs vm_args{};
    vm_args.version = JNI_VERSION_1_8;
    vm_args.nOptions = static_cast<jint>(options.size());
    vm_args.options = options.data();
    vm_args.ignoreUnrecognized = JNI_FALSE;

#if defined(_WIN32)
    jint rc = create_vm(&vm_, reinterpret_cast<void**>(&env_), &vm_args);
#else
    jint rc = JNI_CreateJavaVM(&vm_, reinterpret_cast<void**>(&env_), &vm_args);
#endif
    if (rc != JNI_OK) {
        vm_ = nullptr;
        env_ = nullptr;
        error = "JNI_CreateJavaVM returned " + std::to_string(static_cast<int>(rc));
        return false;
    }
    if (env_ == nullptr) {
        error = "JNI_CreateJavaVM returned null JNIEnv";
        return false;
    }
    return true;
}

bool JvmHost::bind_bridge(std::string& error) {
    if (env_ == nullptr) {
        error = "JVM not created";
        return false;
    }

    jclass local = env_->FindClass("com/mcchajian/rt/NativeBridge");
    if (local == nullptr) {
        error = "class com/mcchajian/rt/NativeBridge not found";
        return false;
    }

    JNINativeMethod methods[] = {
        {const_cast<char*>("abiVersion"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_abiVersion)},
        {const_cast<char*>("readTicks"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_readTicks)},
        {const_cast<char*>("storeGet"), const_cast<char*>("(III)I"), to_jni_fn(&mc_jni_storeGet_host)},
        {const_cast<char*>("storeSet"), const_cast<char*>("(IIII)I"), to_jni_fn(&mc_jni_storeSet_host)},
        {const_cast<char*>("storeApplySilent"), const_cast<char*>("(IIII)I"), to_jni_fn(&mc_jni_storeApplySilent)},
        {const_cast<char*>("storeChunkLoaded"), const_cast<char*>("(II)I"), to_jni_fn(&mc_jni_storeChunkLoaded)},
        {const_cast<char*>("blockTagContains"), const_cast<char*>("(ILjava/lang/String;)I"), to_jni_fn(&mc_jni_blockTagContains)},
        {const_cast<char*>("itemTagContains"), const_cast<char*>("(Ljava/lang/String;Ljava/lang/String;)I"), to_jni_fn(&mc_jni_itemTagContains)},
        {const_cast<char*>("blockItemId"), const_cast<char*>("(I)Ljava/lang/String;"), to_jni_fn(&mc_jni_blockItemId)},
        {const_cast<char*>("storeRollback"), const_cast<char*>("(IIIII)I"), to_jni_fn(&mc_jni_storeRollback_host)},
        {const_cast<char*>("queueBlockUpdate"), const_cast<char*>("(IIII)V"), to_jni_fn(&mc_jni_queueBlockUpdate)},
        {const_cast<char*>("queueEngineChange"), const_cast<char*>("(IIIII)V"), to_jni_fn(&mc_jni_queueEngineChange)},
        {const_cast<char*>("entitySpawn"), const_cast<char*>("(IDDDD)I"), to_jni_fn(&mc_jni_entitySpawn)},
        {const_cast<char*>("entityDamage"), const_cast<char*>("(ID)I"), to_jni_fn(&mc_jni_entityDamage)},
        {const_cast<char*>("entitySetHealth"), const_cast<char*>("(ID)V"), to_jni_fn(&mc_jni_entitySetHealth)},
        {const_cast<char*>("entityDespawn"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_entityDespawn)},
        // 事件生产者修复：网络 entity_id → Java 实体池槽绑定 / 伤害取消回滚
        {const_cast<char*>("playerBindSlot"), const_cast<char*>("(II)V"), to_jni_fn(&mc_jni_playerBindSlot)},
        {const_cast<char*>("combatRestoreHealth"), const_cast<char*>("(IDZ)V"), to_jni_fn(&mc_jni_combatRestoreHealth)},
        {const_cast<char*>("submit"), const_cast<char*>("(JJJ)J"), to_jni_fn(&mc_jni_submit)},
        // P16（R27）：Java 在 plugin.onTick 后、drainEvents 前显式 drain 直写通知环
        {const_cast<char*>("drainWrites"), const_cast<char*>("()V"), to_jni_fn(&mc_jni_storeDrainWrites)},
        // P0 持久化：Java World.save() -> 只写 store 脏区块（与停服写回同一路径）
        {const_cast<char*>("worldSave"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldSave)},
        {const_cast<char*>("regRegisterRuntimeBlock"),
         const_cast<char*>("(Ljava/lang/String;III)I"),
         to_jni_fn(&mc_jni_regRegisterRuntimeBlock)},
        {const_cast<char*>("regRuntimeBlockCount"), const_cast<char*>("()I"),
         to_jni_fn(&mc_jni_regRuntimeBlockCount)},
        {const_cast<char*>("regBlockCount"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_regBlockCount)},
        {const_cast<char*>("regStateOf"), const_cast<char*>("(I[Ljava/lang/String;[Ljava/lang/String;)I"), to_jni_fn(&mc_jni_regStateOf)},
        {const_cast<char*>("regStateMerge"), const_cast<char*>("(II[Ljava/lang/String;[Ljava/lang/String;)I"), to_jni_fn(&mc_jni_regStateMerge)},
        {const_cast<char*>("stateSupportFull"), const_cast<char*>("(I)I"), to_jni_fn(&mc_jni_stateSupportFull)},
        {const_cast<char*>("regAddRuntimeRegistryEntry"),
         const_cast<char*>("(Ljava/lang/String;Ljava/lang/String;)I"),
         to_jni_fn(&mc_jni_regAddRuntimeRegistryEntry)},
        {const_cast<char*>("regRuntimeRegistryTotal"), const_cast<char*>("()I"),
         to_jni_fn(&mc_jni_regRuntimeRegistryTotal)},
        {const_cast<char*>("regAddRuntimeTag"),
         const_cast<char*>("(Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;Z)I"),
         to_jni_fn(&mc_jni_regAddRuntimeTag)},
        {const_cast<char*>("regRuntimeTagCount"), const_cast<char*>("()I"),
         to_jni_fn(&mc_jni_regRuntimeTagCount)},
        {const_cast<char*>("regRuntimeExtraRegistryCount"), const_cast<char*>("()I"),
         to_jni_fn(&mc_jni_regRuntimeExtraRegistryCount)},
        {const_cast<char*>("regExtendRuntimeBlockStates"), const_cast<char*>("(II)I"),
         to_jni_fn(&mc_jni_regExtendRuntimeBlockStates)},
        {const_cast<char*>("regRuntimeBlockStateCount"), const_cast<char*>("(I)I"),
         to_jni_fn(&mc_jni_regRuntimeBlockStateCount)},
        {const_cast<char*>("regFindRuntimeBlock"), const_cast<char*>("(Ljava/lang/String;)I"),
         to_jni_fn(&mc_jni_regFindRuntimeBlock)},
        {const_cast<char*>("regRuntimeDefaultState"), const_cast<char*>("(I)I"),
         to_jni_fn(&mc_jni_regRuntimeDefaultState)},
        {const_cast<char*>("forceloadAdd"), const_cast<char*>("(II)I"),
         to_jni_fn(&mc_jni_forceloadAdd)},
        {const_cast<char*>("forceloadRemove"), const_cast<char*>("(II)I"),
         to_jni_fn(&mc_jni_forceloadRemove)},
        {const_cast<char*>("forceloadCount"), const_cast<char*>("()I"),
         to_jni_fn(&mc_jni_forceloadCount)},
        {const_cast<char*>("forceloadAt"), const_cast<char*>("(I)J"),
         to_jni_fn(&mc_jni_forceloadAt)},
        // P17：世界时间 / 天气（宿主 tick 线程独占的 mc_worldtime 状态机）
        {const_cast<char*>("worldtimeSetDayTime"), const_cast<char*>("(J)V"), to_jni_fn(&mc_jni_worldtimeSetDayTime)},
        {const_cast<char*>("worldtimeSetFullTime"), const_cast<char*>("(J)V"), to_jni_fn(&mc_jni_worldtimeSetFullTime)},
        {const_cast<char*>("worldtimeDayTime"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_worldtimeDayTime)},
        {const_cast<char*>("worldtimeFullTime"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_worldtimeFullTime)},
        // 低危 #1：原版 gameTime（level.dat Time；与 total dayTime 独立）
        {const_cast<char*>("worldtimeGameTime"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_worldtimeGameTime)},
        {const_cast<char*>("worldtimeSetWeather"), const_cast<char*>("(ZZJJ)V"), to_jni_fn(&mc_jni_worldtimeSetWeather)},
        {const_cast<char*>("worldtimeAdvanceTime"), const_cast<char*>("()Z"), to_jni_fn(&mc_jni_worldtimeAdvanceTime)},
        {const_cast<char*>("worldtimeSetAdvanceTime"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_worldtimeSetAdvanceTime)},
        {const_cast<char*>("worldtimeWeatherCycle"), const_cast<char*>("()Z"), to_jni_fn(&mc_jni_worldtimeWeatherCycle)},
        {const_cast<char*>("worldtimeSetWeatherCycle"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_worldtimeSetWeatherCycle)},
        {const_cast<char*>("worldtimeWeatherFlags"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldtimeWeatherFlags)},
        {const_cast<char*>("worldtimeWeatherDuration"), const_cast<char*>("(I)J"), to_jni_fn(&mc_jni_worldtimeWeatherDuration)},
        {const_cast<char*>("worldtimeApplyWeather"), const_cast<char*>("(IJJJ)Z"), to_jni_fn(&mc_jni_worldtimeApplyWeather)},
        {const_cast<char*>("worldtimeCommandWeather"), const_cast<char*>("(II)V"), to_jni_fn(&mc_jni_worldtimeCommandWeather)},
        {const_cast<char*>("worldDifficulty"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldDifficulty)},
        {const_cast<char*>("worldSetDifficulty"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_worldSetDifficulty)},
        {const_cast<char*>("worldtimeClearWeather"), const_cast<char*>("()V"), to_jni_fn(&mc_jni_worldtimeClearWeather)},
        // P1-05：Java → C++ PLAY 发包（target=0 广播；返回写出连接数；-1=参数错误）
        {const_cast<char*>("sendPlayPacket"), const_cast<char*>("(II[B)I"), to_jni_fn(&mc_jni_sendPlayPacket)},
        {const_cast<char*>("setPlayPluginChannels"), const_cast<char*>("([Ljava/lang/String;)V"), to_jni_fn(&mc_jni_setPlayPluginChannels)},
        {const_cast<char*>("getPlayPluginChannels"), const_cast<char*>("(I)[Ljava/lang/String;"), to_jni_fn(&mc_jni_getPlayPluginChannels)},
        {const_cast<char*>("sendPlayPluginMessage"), const_cast<char*>("(ILjava/lang/String;[B)V"), to_jni_fn(&mc_jni_sendPlayPluginMessage)},
        // P1-12：世界群系 / 光照（数据源 = store + attrs side 表 + light BFS 引擎）
        {const_cast<char*>("worldBiomeWireAt"), const_cast<char*>("(IIII)I"), to_jni_fn(&mc_jni_worldBiomeWireAt)},
        {const_cast<char*>("worldBiomeAt"), const_cast<char*>("(III)I"), to_jni_fn(&mc_jni_worldBiomeAt)},
        {const_cast<char*>("worldLocateBiomeInDimension"), const_cast<char*>("(IIIIII)[I"), to_jni_fn(&mc_jni_worldLocateBiome)},
        {const_cast<char*>("worldBiomeWireKey"), const_cast<char*>("(I)Ljava/lang/String;"), to_jni_fn(&mc_jni_worldBiomeWireKey)},
        // /locate structure（kind, originX, originZ, radius, dimension）-> [found,x,z,flags]
        {const_cast<char*>("worldLocateStructure"), const_cast<char*>("(IIIII)[I"), to_jni_fn(&mc_jni_worldLocateStructure)},
        {const_cast<char*>("requestShutdown"), const_cast<char*>("()V"), to_jni_fn(&mc_jni_requestShutdown)},
        {const_cast<char*>("blockStateString"), const_cast<char*>("(I)Ljava/lang/String;"), to_jni_fn(&mc_jni_blockStateString)},
        {const_cast<char*>("worldBiomeKey"), const_cast<char*>("(I)Ljava/lang/String;"), to_jni_fn(&mc_jni_worldBiomeKey)},
        {const_cast<char*>("worldSkyDarken"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldSkyDarken)},
        {const_cast<char*>("worldSkyLightAt"), const_cast<char*>("(III)I"), to_jni_fn(&mc_jni_worldSkyLightAt)},
        {const_cast<char*>("worldBlockLightAt"), const_cast<char*>("(III)I"), to_jni_fn(&mc_jni_worldBlockLightAt)},
        {const_cast<char*>("worldLightAt"), const_cast<char*>("(III)I"), to_jni_fn(&mc_jni_worldLightAt)},
        {const_cast<char*>("worldLightCacheStats"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_worldLightCacheStats)},
        {const_cast<char*>("worldLightVerify"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_worldLightVerify)},
        // /summon → 原生生物子系统（mobs.*）
        {const_cast<char*>("worldSummon"), const_cast<char*>("(Ljava/lang/String;DDD)I"), to_jni_fn(&mc_jni_worldSummon)},
        {const_cast<char*>("worldSummonInDimension"), const_cast<char*>("(Ljava/lang/String;DDDI)I"), to_jni_fn(&mc_jni_worldSummonInDimension)},
        {const_cast<char*>("mobsNaturalSpawning"), const_cast<char*>("()Z"), to_jni_fn(&mc_jni_mobsNaturalSpawning)},
        {const_cast<char*>("mobsSetNaturalSpawning"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_mobsSetNaturalSpawning)},
        {const_cast<char*>("mobsLootEnabled"), const_cast<char*>("()Z"), to_jni_fn(&mc_jni_mobsLootEnabled)},
        {const_cast<char*>("mobsSetLootEnabled"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_mobsSetLootEnabled)},
        {const_cast<char*>("worldplayDoFireTick"), const_cast<char*>("()Z"), to_jni_fn(&mc_jni_worldplayDoFireTick)},
        {const_cast<char*>("worldLiveRule"), const_cast<char*>("(Ljava/lang/String;)I"), to_jni_fn(&mc_jni_worldLiveRule)},
        {const_cast<char*>("worldSetLiveRule"), const_cast<char*>("(Ljava/lang/String;I)Z"), to_jni_fn(&mc_jni_worldSetLiveRule)},
        {const_cast<char*>("worldplayFireSpreadRadius"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldplayFireSpreadRadius)},
        {const_cast<char*>("worldplaySetFireSpreadRadius"), const_cast<char*>("(I)Z"), to_jni_fn(&mc_jni_worldplaySetFireSpreadRadius)},
        {const_cast<char*>("worldplaySetDoFireTick"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_worldplaySetDoFireTick)},
        {const_cast<char*>("worldplayRandomTickSpeed"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldplayRandomTickSpeed)},
        {const_cast<char*>("worldplaySetRandomTickSpeed"), const_cast<char*>("(I)Z"), to_jni_fn(&mc_jni_worldplaySetRandomTickSpeed)},
        {const_cast<char*>("worldPvpEnabled"), const_cast<char*>("()Z"), to_jni_fn(&mc_jni_worldPvpEnabled)},
        {const_cast<char*>("worldSetPvp"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_worldSetPvp)},
        {const_cast<char*>("worldDoTileDrops"), const_cast<char*>("()Z"), to_jni_fn(&mc_jni_worldDoTileDrops)},
        {const_cast<char*>("worldSetDoTileDrops"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_worldSetDoTileDrops)},
        {const_cast<char*>("worldBlockData"), const_cast<char*>("(III)Ljava/lang/String;"), to_jni_fn(&mc_jni_worldBlockData)},
        {const_cast<char*>("worldChunkLoaded"), const_cast<char*>("(II)Z"), to_jni_fn(&mc_jni_worldChunkLoaded)},
        {const_cast<char*>("worldContainerSetSlot"), const_cast<char*>("(IIIILjava/lang/String;I)I"), to_jni_fn(&mc_jni_worldContainerSetSlot)},
        {const_cast<char*>("worldContainerReadInDimension"), const_cast<char*>("(IIII[J)Ljava/lang/String;"), to_jni_fn(&mc_jni_worldContainerReadInDimension)},
        {const_cast<char*>("worldContainerCommitInDimension"), const_cast<char*>("(IIIIJ[Ljava/lang/String;[I[I)I"), to_jni_fn(&mc_jni_worldContainerCommitInDimension)},
        {const_cast<char*>("worldContainerPayloadInDimension"), const_cast<char*>("(IIIIJI)[B"), to_jni_fn(&mc_jni_worldContainerPayloadInDimension)},
        {const_cast<char*>("worldContainerReplaceInDimension"), const_cast<char*>("(IIIIJILjava/lang/String;I[B)I"), to_jni_fn(&mc_jni_worldContainerReplaceInDimension)},
        {const_cast<char*>("worldContainerCopyInDimension"), const_cast<char*>("(IIIIJIIIIJI)I"), to_jni_fn(&mc_jni_worldContainerCopyInDimension)},
        {const_cast<char*>("worldContainerRead"), const_cast<char*>("(III[J)Ljava/lang/String;"), to_jni_fn(&mc_jni_worldContainerRead)},
        {const_cast<char*>("worldContainerCommit"), const_cast<char*>("(IIIJ[Ljava/lang/String;[I[I)I"), to_jni_fn(&mc_jni_worldContainerCommit)},
        {const_cast<char*>("worldContainerPayload"), const_cast<char*>("(IIIJI)[B"), to_jni_fn(&mc_jni_worldContainerPayload)},
        {const_cast<char*>("worldContainerReplace"), const_cast<char*>("(IIIJILjava/lang/String;I[B)I"), to_jni_fn(&mc_jni_worldContainerReplace)},
        {const_cast<char*>("blockTagKnown"), const_cast<char*>("(Ljava/lang/String;)I"), to_jni_fn(&mc_jni_blockTagKnown)},
        {const_cast<char*>("worldReadCommandBlocks"), const_cast<char*>("(IIIIIII[J)I"), to_jni_fn(&mc_jni_worldReadCommandBlocks)},
        {const_cast<char*>("worldApplyCommandBlocks"), const_cast<char*>("(I[JIZ)I"), to_jni_fn(&mc_jni_worldApplyCommandBlocks)},
        {const_cast<char*>("worldApplyCommandTemplate"), const_cast<char*>("(I[JI[B)I"), to_jni_fn(&mc_jni_worldApplyCommandTemplate)},
        {const_cast<char*>("worldCompareBlocks"), const_cast<char*>("(IIIIIIIIIIZ)I"), to_jni_fn(&mc_jni_worldCompareBlocks)},
        {const_cast<char*>("worldContainerCopy"), const_cast<char*>("(IIIJIIIIJI)I"), to_jni_fn(&mc_jni_worldContainerCopy)},
        {const_cast<char*>("worldLastError"), const_cast<char*>("()Ljava/lang/String;"), to_jni_fn(&mc_jni_worldLastError)},
        {const_cast<char*>("regRegisterRuntimeMobType"), const_cast<char*>("(Ljava/lang/String;FFFI)I"), to_jni_fn(&mc_jni_regRegisterRuntimeMobType)},
        {const_cast<char*>("regRegisterRuntimeMobAttributes"), const_cast<char*>("(Ljava/lang/String;FF)I"), to_jni_fn(&mc_jni_regRegisterRuntimeMobAttributes)},
        // /tick 世界 tick 控制
        {const_cast<char*>("worldTickFrozen"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldTickFrozen)},
        {const_cast<char*>("worldTickRate"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldTickRate)},
        {const_cast<char*>("worldTickSprintRemaining"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldTickSprintRemaining)},
        {const_cast<char*>("worldTickPendingSteps"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldTickPendingSteps)},
        {const_cast<char*>("worldTickFreeze"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_worldTickFreeze)},
        {const_cast<char*>("worldTickSetRate"), const_cast<char*>("(I)I"), to_jni_fn(&mc_jni_worldTickSetRate)},
        {const_cast<char*>("worldTickSprint"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_worldTickSprint)},
        {const_cast<char*>("worldTickStep"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_worldTickStep)},
        // /setidletimeout 空闲踢出
        {const_cast<char*>("setIdleTimeoutMinutes"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_setIdleTimeoutMinutes)},
        // /fillbiome 群系覆盖（key -> wire id；区域覆盖 + 重发 + 侧车）
        {const_cast<char*>("worldBiomeWireId"), const_cast<char*>("(Ljava/lang/String;)I"), to_jni_fn(&mc_jni_worldBiomeWireId)},
        {const_cast<char*>("worldFillBiomeInDimension"), const_cast<char*>("(IIIIIII[I[I[I)I"), to_jni_fn(&mc_jni_worldFillBiomeInDimension)},
        {const_cast<char*>("worldFillBiome"), const_cast<char*>("(IIIIIII[I)I"), to_jni_fn(&mc_jni_worldFillBiome)},
        // B2：/execute in <dimension> run tp → 跨维度传送
        {const_cast<char*>("dimensionTeleportFacing"), const_cast<char*>("(IIDDDFF)Z"), to_jni_fn(&mc_jni_dimensionTeleportFacing)},
        {const_cast<char*>("dimensionTeleport"), const_cast<char*>("(IIDDD)Z"), to_jni_fn(&mc_jni_dimensionTeleport)},
        {const_cast<char*>("playerDimension"), const_cast<char*>("(I)I"), to_jni_fn(&mc_jni_playerDimension)},
        {const_cast<char*>("worldRollbackInDimension"), const_cast<char*>("(IIIIII)I"), to_jni_fn(&mc_jni_worldRollbackInDimension)},
        {const_cast<char*>("worldDimensionMask"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_worldDimensionMask)},
        {const_cast<char*>("worldChunkLoadedInDimension"), const_cast<char*>("(III)Z"), to_jni_fn(&mc_jni_worldChunkLoadedInDimension)},
        {const_cast<char*>("worldChunkGenerated"), const_cast<char*>("(III)Z"), to_jni_fn(&mc_jni_worldChunkGenerated)},
        {const_cast<char*>("worldLoadChunk"), const_cast<char*>("(IIIZ)Z"), to_jni_fn(&mc_jni_worldLoadChunk)},
        {const_cast<char*>("worldHeightFlags"), const_cast<char*>("()[B"), to_jni_fn(&mc_jni_worldHeightFlags)},
        {const_cast<char*>("worldColumnHeightFor"), const_cast<char*>("(IIII)I"), to_jni_fn(&mc_jni_worldColumnHeightFor)},
        {const_cast<char*>("worldChunkSnapshot"), const_cast<char*>("(IIII)[S"), to_jni_fn(&mc_jni_worldChunkSnapshot)},
        {const_cast<char*>("worldLoadedChunks"), const_cast<char*>("(I)[J"), to_jni_fn(&mc_jni_worldLoadedChunks)},
        {const_cast<char*>("playerSeesChunk"), const_cast<char*>("(IIII)Z"), to_jni_fn(&mc_jni_playerSeesChunk)},
        {const_cast<char*>("playerSentChunks"), const_cast<char*>("(II)[J"), to_jni_fn(&mc_jni_playerSentChunks)},
        {const_cast<char*>("playerViewDistance"), const_cast<char*>("(IZ)I"), to_jni_fn(&mc_jni_playerViewDistance)},
        {const_cast<char*>("serverViewDistance"), const_cast<char*>("(Z)I"), to_jni_fn(&mc_jni_serverViewDistance)},
        {const_cast<char*>("worldChunkCount"), const_cast<char*>("(I)I"), to_jni_fn(&mc_jni_worldChunkCount)},
        {const_cast<char*>("worldColumnHeight"), const_cast<char*>("(III)I"), to_jni_fn(&mc_jni_worldColumnHeight)},
        {const_cast<char*>("worldLightInDimension"), const_cast<char*>("(IIII)I"), to_jni_fn(&mc_jni_worldLightInDimension)},
        {const_cast<char*>("worldStateInDimension"), const_cast<char*>("(IIII)I"), to_jni_fn(&mc_jni_worldStateInDimension)},
        {const_cast<char*>("worldAdjustRespawnAnchor"), const_cast<char*>("(IIIIII)I"), to_jni_fn(&mc_jni_worldAdjustRespawnAnchor)},
        {const_cast<char*>("itemDropDimension"), const_cast<char*>("(III)Z"), to_jni_fn(&mc_jni_itemDropDimension)},
        {const_cast<char*>("itemDropOwner"), const_cast<char*>("(IIZZJJ)Z"), to_jni_fn(&mc_jni_itemDropOwner)},
        // Compatibility with runtimes that encode their own teleport packets.
        {const_cast<char*>("serverTeleport"), const_cast<char*>("(IDDDDD)V"), to_jni_fn(&mc_jni_serverTeleport)},
        // round 144：doImmediateRespawn（Java 死亡处理后请求自动重生）
        {const_cast<char*>("requestImmediateRespawn"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_requestImmediateRespawn)},
        // round 145：死亡规则镜像（keepInventory / doImmediateRespawn → 关停写 level.dat）
        {const_cast<char*>("mirrorDeathRules"), const_cast<char*>("(ZZ)V"), to_jni_fn(&mc_jni_mirrorDeathRules)},
        {const_cast<char*>("mirrorNaturalRegeneration"), const_cast<char*>("(Z)V"), to_jni_fn(&mc_jni_mirrorNaturalRegeneration)},
        // round 146：max_block_modifications 镜像（关停写 level.dat）
        {const_cast<char*>("mirrorMaxBlockModifications"), const_cast<char*>("(I)V"), to_jni_fn(&mc_jni_mirrorMaxBlockModifications)},
    };

    jint rc = env_->RegisterNatives(local, methods, static_cast<jint>(sizeof(methods) / sizeof(methods[0])));
    // These optional APIs landed independently. An older rt can expose any subset.
    JNINativeMethod optional_methods[] = {
        {const_cast<char*>("sendServerTeleport"), const_cast<char*>("(IIDDDFFI)I"),
         to_jni_fn(&mc_jni_sendServerTeleport)},
        {const_cast<char*>("worldContainerCommitWithPayloads"),
         const_cast<char*>("(IIIIJ[Ljava/lang/String;[I[I[[B)I"),
         to_jni_fn(&mc_jni_worldContainerCommitWithPayloads)},
        {const_cast<char*>("sendPlayPacketInDimension"), const_cast<char*>("(III[B)I"),
         to_jni_fn(&mc_jni_sendPlayPacketInDimension)},
        {const_cast<char*>("sendPlayPacketInChunk"), const_cast<char*>("(IIIII[B)I"),
         to_jni_fn(&mc_jni_sendPlayPacketInChunk)},
        {const_cast<char*>("sendPlayPacketInDimensionBatch"), const_cast<char*>("([IIII[B)I"),
         to_jni_fn(&mc_jni_sendPlayPacketInDimensionBatch)},
        {const_cast<char*>("playerOnGround"), const_cast<char*>("(I)Z"),
         to_jni_fn(&mc_jni_playerOnGround)},
        {const_cast<char*>("blockStateTraits"), const_cast<char*>("()[B"),
         to_jni_fn(&mc_jni_blockStateTraits)},
    };
    for (auto& method : optional_methods) {
        if (rc != JNI_OK) break;
        if (env_->GetStaticMethodID(local, method.name, method.signature)) {
            rc = env_->RegisterNatives(local, &method, 1);
            continue;
        }
        jthrowable pending = env_->ExceptionOccurred();
        env_->ExceptionClear();
        jclass missing = env_->FindClass("java/lang/NoSuchMethodError");
        if (!pending || !missing || !env_->IsInstanceOf(pending, missing)) {
            if (pending && missing) env_->Throw(pending);
            rc = JNI_ERR;
        }
        if (pending) env_->DeleteLocalRef(pending);
        if (missing) env_->DeleteLocalRef(missing);
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldForcedChunks", "(I)[J")) {
            JNINativeMethod tickets[] = {
                {const_cast<char*>("worldForcedChunks"), const_cast<char*>("(I)[J"), to_jni_fn(&mc_jni_worldForcedChunks)},
                {const_cast<char*>("worldChunkForced"), const_cast<char*>("(III)Z"), to_jni_fn(&mc_jni_worldChunkForced)},
                {const_cast<char*>("worldSetChunkForced"), const_cast<char*>("(IIIZ)Z"), to_jni_fn(&mc_jni_worldSetChunkForced)},
                {const_cast<char*>("worldSaveInDimension"), const_cast<char*>("(I)I"), to_jni_fn(&mc_jni_worldSaveInDimension)},
            };
            rc = env_->RegisterNatives(local, tickets, static_cast<jint>(std::size(tickets)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldBiomeSource", "(I)[J")) {
            JNINativeMethod biomes[] = {
                {const_cast<char*>("worldBiomeSource"), const_cast<char*>("(I)[J"), to_jni_fn(&mc_jni_worldBiomeSource)},
                {const_cast<char*>("worldSampleBiome"), const_cast<char*>("(JIII)I"), to_jni_fn(&mc_jni_worldSampleBiome)},
                {const_cast<char*>("worldFindBiome"), const_cast<char*>("(JIIIII[I)[I"), to_jni_fn(&mc_jni_worldFindBiome)},
            };
            rc = env_->RegisterNatives(local, biomes, static_cast<jint>(std::size(biomes)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldSearchStructures", "(IIIIZ[Ljava/lang/String;)[I")) {
            JNINativeMethod search[] = {
                {const_cast<char*>("worldSearchStructures"), const_cast<char*>("(IIIIZ[Ljava/lang/String;)[I"),
                 to_jni_fn(&mc_jni_worldSearchStructures)},
            };
            rc = env_->RegisterNatives(local, search, static_cast<jint>(std::size(search)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldChunkStructures", "(III)[B")) {
            JNINativeMethod structures[] = {
                {const_cast<char*>("worldChunkStructures"), const_cast<char*>("(III)[B"), to_jni_fn(&mc_jni_worldChunkStructures)},
                {const_cast<char*>("worldSetStructureData"), const_cast<char*>("(IIILjava/lang/String;Z[B)Z"),
                 to_jni_fn(&mc_jni_worldSetStructureData)},
            };
            rc = env_->RegisterNatives(local, structures, static_cast<jint>(std::size(structures)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "playerSaveData", "(IIDDDFFII)I")) {
            JNINativeMethod players[] = {
                {const_cast<char*>("playerSaveData"), const_cast<char*>("(IIDDDFFII)I"), to_jni_fn(&mc_jni_playerSaveData)},
                {const_cast<char*>("playerLoadData"), const_cast<char*>("(I)I"), to_jni_fn(&mc_jni_playerLoadData)},
            };
            rc = env_->RegisterNatives(local, players, static_cast<jint>(std::size(players)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldPersistentData", "(I)[B")) {
            JNINativeMethod data[] = {
                {const_cast<char*>("worldPersistentData"), const_cast<char*>("(I)[B"), to_jni_fn(&mc_jni_worldPersistentData)},
                {const_cast<char*>("worldSetPersistentData"), const_cast<char*>("(I[B)Z"), to_jni_fn(&mc_jni_worldSetPersistentData)},
            };
            rc = env_->RegisterNatives(local, data, static_cast<jint>(std::size(data)));
        } else {
            env_->ExceptionClear(); // Older runtime without level.dat plugin data.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "cookingRecipes", "()[B")) {
            JNINativeMethod method{const_cast<char*>("cookingRecipes"), const_cast<char*>("()[B"),
                                   to_jni_fn(&mc_jni_cookingRecipes)};
            rc = env_->RegisterNatives(local, &method, 1);
        } else {
            env_->ExceptionClear(); // Runtime predates the companion table.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldTileInventory", "(IIIIZJJ[B)[B")) {
            JNINativeMethod tiles[] = {
                {const_cast<char*>("canCook"), const_cast<char*>("(II)Z"), to_jni_fn(&mc_jni_canCook)},
                {const_cast<char*>("worldTileInventory"), const_cast<char*>("(IIIIZJJ[B)[B"), to_jni_fn(&mc_jni_worldTileInventory)},
            };
            rc = env_->RegisterNatives(local, tiles, static_cast<jint>(std::size(tiles)));
        } else {
            env_->ExceptionClear(); // Runtime predates tile inventory views.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldChunkData", "(III)[B")) {
            JNINativeMethod extras[] = {
                {const_cast<char*>("worldChunkData"), const_cast<char*>("(III)[B"), to_jni_fn(&mc_jni_worldChunkData)},
                {const_cast<char*>("worldSetChunkData"), const_cast<char*>("(III[B)Z"), to_jni_fn(&mc_jni_worldSetChunkData)},
                {const_cast<char*>("worldChunkInhabitedTime"), const_cast<char*>("(III)J"), to_jni_fn(&mc_jni_worldChunkInhabitedTime)},
                {const_cast<char*>("worldSetChunkInhabitedTime"), const_cast<char*>("(IIIJ)Z"), to_jni_fn(&mc_jni_worldSetChunkInhabitedTime)},
            };
            rc = env_->RegisterNatives(local, extras, static_cast<jint>(std::size(extras)));
        } else {
            env_->ExceptionClear(); // Older runtime without chunk metadata support.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "arrowTrackers", "(II)[I")) {
            JNINativeMethod tracker[] = {
                {const_cast<char*>("arrowTrackers"), const_cast<char*>("(II)[I"), to_jni_fn(&mc_jni_arrowTrackers)},
            };
            rc = env_->RegisterNatives(local, tracker, static_cast<jint>(std::size(tracker)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local,"splashPotion","(I)Z")) {
            JNINativeMethod method={const_cast<char*>("splashPotion"),const_cast<char*>("(I)Z"),
                                    to_jni_fn(&mc_jni_splashPotion)};
            rc=env_->RegisterNatives(local,&method,1);
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local,"potionOnMob","(IIIIID)Z") &&
            env_->GetStaticMethodID(local,"mobPotionEffects","(I)[I")) {
            JNINativeMethod potions[] = {
                {const_cast<char*>("potionOnMob"),const_cast<char*>("(IIIIID)Z"),to_jni_fn(&mc_jni_potionOnMob)},
                {const_cast<char*>("mobPotionEffects"),const_cast<char*>("(I)[I"),to_jni_fn(&mc_jni_mobPotionEffects)},
            };
            rc=env_->RegisterNatives(local,potions,static_cast<jint>(std::size(potions)));
        } else {
            env_->ExceptionClear(); // Older runtime with tipped arrows only.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "mobPotionState", "(III)J") &&
            env_->GetStaticMethodID(local, "mobPotionStates", "(II)[J") &&
            env_->GetStaticMethodID(local, "updateMobPotion", "(IIIJJ)Z")) {
            JNINativeMethod effects[] = {
                {const_cast<char*>("mobPotionState"),const_cast<char*>("(III)J"),to_jni_fn(&mc_jni_mobPotionState)},
                {const_cast<char*>("mobPotionStates"),const_cast<char*>("(II)[J"),to_jni_fn(&mc_jni_mobPotionStates)},
                {const_cast<char*>("updateMobPotion"),const_cast<char*>("(IIIJJ)Z"),to_jni_fn(&mc_jni_updateMobPotion)},
            };
            rc = env_->RegisterNatives(local,effects,static_cast<jint>(std::size(effects)));
        } else env_->ExceptionClear();
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local,"villagerMemory","(IIIIJ)J")) {
            JNINativeMethod method{const_cast<char*>("villagerMemory"),const_cast<char*>("(IIIIJ)J"),
                                   to_jni_fn(&mc_jni_villagerMemory)};
            rc=env_->RegisterNatives(local,&method,1);
        } else env_->ExceptionClear();
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local,"witherState","(II)[I")) {
            JNINativeMethod wither_methods[] = {
                {const_cast<char*>("witherState"),const_cast<char*>("(II)[I"),to_jni_fn(&mc_jni_witherState)},
                {const_cast<char*>("witherAction"),const_cast<char*>("(IIII)Z"),to_jni_fn(&mc_jni_witherAction)}
            };
            rc=env_->RegisterNatives(local,wither_methods,static_cast<jint>(std::size(wither_methods)));
        } else env_->ExceptionClear();
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local,"villagerInfo","(II)[J")) {
            JNINativeMethod residents[] = {
                {const_cast<char*>("villagerInfo"),const_cast<char*>("(II)[J"),to_jni_fn(&mc_jni_villagerInfo)},
                {const_cast<char*>("villagerWire"),const_cast<char*>("(IJJ)I"),to_jni_fn(&mc_jni_villagerWire)},
                {const_cast<char*>("villagerBook"),const_cast<char*>("(IIJ)[B"),to_jni_fn(&mc_jni_villagerBook)},
                {const_cast<char*>("villagerEdit"),const_cast<char*>("(IIJIIIII[B)J"),to_jni_fn(&mc_jni_villagerEdit)},
                {const_cast<char*>("villagerShake"),const_cast<char*>("(II)Z"),to_jni_fn(&mc_jni_villagerShake)},
                {const_cast<char*>("villagerTrading"),const_cast<char*>("(III)Z"),to_jni_fn(&mc_jni_villagerTrading)}
            };
            rc=env_->RegisterNatives(local,residents,static_cast<jint>(std::size(residents)));
        } else env_->ExceptionClear();
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local,"trialOffspring","(IIDDDDDFF)I")) {
            JNINativeMethod method{const_cast<char*>("trialOffspring"),const_cast<char*>("(IIDDDDDFF)I"),
                                   to_jni_fn(&mc_jni_trialOffspring)};
            rc=env_->RegisterNatives(local,&method,1);
        } else env_->ExceptionClear();
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "trialExposure", "(IDDDDDDDD)D") &&
            env_->GetStaticMethodID(local, "trialWindBlocks", "(IDDDFJ)[I") &&
            env_->GetStaticMethodID(local, "trialMobMotion", "(IIDDDDDD)Z")) {
            JNINativeMethod wind[] = {
                {const_cast<char*>("trialExposure"),const_cast<char*>("(IDDDDDDDD)D"),to_jni_fn(&mc_jni_trialExposure)},
                {const_cast<char*>("trialWindBlocks"),const_cast<char*>("(IDDDFJ)[I"),to_jni_fn(&mc_jni_trialWindBlocks)},
                {const_cast<char*>("trialMobMotion"),const_cast<char*>("(IIDDDDDD)Z"),to_jni_fn(&mc_jni_trialMobMotion)}
            };
            rc=env_->RegisterNatives(local,wind,static_cast<jint>(std::size(wind)));
        } else env_->ExceptionClear();
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "reserveArrow", "()I")) {
            JNINativeMethod arrows[] = {
                {const_cast<char*>("reserveArrow"), const_cast<char*>("()I"), to_jni_fn(&mc_jni_reserveArrow)},
                {const_cast<char*>("writeArrow"), const_cast<char*>("(IZ[J)Z"), to_jni_fn(&mc_jni_writeArrow)},
                {const_cast<char*>("arrowSnapshot"), const_cast<char*>("(II)[J"), to_jni_fn(&mc_jni_arrowSnapshot)},
            };
            rc = env_->RegisterNatives(local, arrows, static_cast<jint>(std::size(arrows)));
        } else {
            env_->ExceptionClear(); // Runtime without the projectile lifecycle.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local,"projectilesInBox","(IDDDDDDZ)[J") &&
            env_->GetStaticMethodID(local,"projectileByUuid","(IJJ)[J")) {
            JNINativeMethod query[] = {
                {const_cast<char*>("projectilesInBox"), const_cast<char*>("(IDDDDDDZ)[J"), to_jni_fn(&mc_jni_projectilesInBox)},
                {const_cast<char*>("projectileByUuid"), const_cast<char*>("(IJJ)[J"), to_jni_fn(&mc_jni_projectileByUuid)},
            };
            rc = env_->RegisterNatives(local, query, static_cast<jint>(std::size(query)));
        } else {
            env_->ExceptionClear(); // Older runtimes filter full projectile snapshots.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "orbsInBox", "(IDDDDDDDD)[J")) {
            JNINativeMethod query[] = {
                {const_cast<char*>("orbsInBox"), const_cast<char*>("(IDDDDDDDD)[J"), to_jni_fn(&mc_jni_orbsInBox)},
            };
            rc = env_->RegisterNatives(local, query, static_cast<jint>(std::size(query)));
        } else {
            env_->ExceptionClear(); // Earlier runtimes query all loaded orbs.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "orbSnapshot", "(III)[J")) {
            JNINativeMethod orbs[] = {
                {const_cast<char*>("orbSnapshot"), const_cast<char*>("(III)[J"), to_jni_fn(&mc_jni_orbSnapshot)},
                {const_cast<char*>("orbTrackers"), const_cast<char*>("(II)[I"), to_jni_fn(&mc_jni_orbTrackers)},
            };
            rc = env_->RegisterNatives(local, orbs, static_cast<jint>(std::size(orbs)));
        } else {
            env_->ExceptionClear(); // Older runtime with callback-only experience orbs.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "mobSnapshot", "(II)[J")) {
            JNINativeMethod mobs[] = {
                {const_cast<char*>("mobSnapshot"), const_cast<char*>("(II)[J"), to_jni_fn(&mc_jni_mobSnapshot)},
                {const_cast<char*>("mobType"), const_cast<char*>("(I[F)Ljava/lang/String;"), to_jni_fn(&mc_jni_mobType)},
                {const_cast<char*>("mobTrackers"), const_cast<char*>("(II)[I"), to_jni_fn(&mc_jni_mobTrackers)},
            };
            rc = env_->RegisterNatives(local, mobs, static_cast<jint>(std::size(mobs)));
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local, "openBookPreview", "(II[B)I")) {
                    JNINativeMethod preview = {const_cast<char*>("openBookPreview"),
                            const_cast<char*>("(II[B)I"), to_jni_fn(&mc_jni_openBookPreview)};
                    rc = env_->RegisterNatives(local, &preview, 1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"fireworkBoost","(IIIII)I")) {
                    JNINativeMethod rocket = {const_cast<char*>("fireworkBoost"),
                            const_cast<char*>("(IIIII)I"),to_jni_fn(&mc_jni_fireworkBoost)};
                    rc = env_->RegisterNatives(local,&rocket,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"fishHookPublish","(IIIDDDDDDIZ)I")) {
                    JNINativeMethod entries[] = {
                        {const_cast<char*>("fishHookPublish"),const_cast<char*>("(IIIDDDDDDIZ)I"),
                            to_jni_fn(&mc_jni_fishHookPublish)},
                        {const_cast<char*>("fishHookPull"),const_cast<char*>("(IIDDD)Z"),
                            to_jni_fn(&mc_jni_fishHookPull)},
                        {const_cast<char*>("fishHookXp"),const_cast<char*>("(II)Z"),
                            to_jni_fn(&mc_jni_fishHookXp)}
                    };
                    rc=env_->RegisterNatives(local, entries, static_cast<jint>(std::size(entries)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"launchEnderEye","(IIDDDIII)Z")) {
                    JNINativeMethod eye = {const_cast<char*>("launchEnderEye"),
                            const_cast<char*>("(IIDDDIII)Z"),to_jni_fn(&mc_jni_launchEnderEye)};
                    rc = env_->RegisterNatives(local,&eye,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"endDragonBattle","()[J")) {
                    JNINativeMethod dragon[] = {
                        {const_cast<char*>("endDragonBattle"),const_cast<char*>("()[J"),to_jni_fn(&mc_jni_endDragonBattle)},
                        {const_cast<char*>("endDragonParts"),const_cast<char*>("(II)[D"),to_jni_fn(&mc_jni_endDragonParts)}
                    };
                    rc = env_->RegisterNatives(local, dragon, static_cast<jint>(std::size(dragon)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldPortalFrame","(IIII)[I")) {
                    JNINativeMethod portal[] = {
                        {const_cast<char*>("worldPortalFrame"),const_cast<char*>("(IIII)[I"),
                            to_jni_fn(&mc_jni_worldPortalFrame)},
                        {const_cast<char*>("worldIgnitePortal"),const_cast<char*>("(I[I)Z"),
                            to_jni_fn(&mc_jni_worldIgnitePortal)}
                    };
                    rc = env_->RegisterNatives(local, portal, static_cast<jint>(std::size(portal)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"mobHead","(III[B)[B")) {
                    JNINativeMethod entry={const_cast<char*>("mobHead"),const_cast<char*>("(III[B)[B"),
                                           to_jni_fn(&mc_jni_mobHead)};
                    rc=env_->RegisterNatives(local,&entry,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldPrecipitation","(IIII)I")) {
                    JNINativeMethod entry={const_cast<char*>("worldPrecipitation"),const_cast<char*>("(IIII)I"),
                                          to_jni_fn(&mc_jni_worldPrecipitation)};
                    rc=env_->RegisterNatives(local,&entry,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                constexpr const char* signature = "(IIIIIIJI[I[[BII)Z";
                if (env_->GetStaticMethodID(local,"worldBreakNaturally",signature)) {
                    JNINativeMethod entry={const_cast<char*>("worldBreakNaturally"),const_cast<char*>(signature),
                                           to_jni_fn(&mc_jni_worldBreakNaturally)};
                    rc=env_->RegisterNatives(local,&entry,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldBlockExperience","(IIIIIJJ)Z")) {
                    JNINativeMethod entry={const_cast<char*>("worldBlockExperience"),const_cast<char*>("(IIIIIJJ)Z"),
                                           to_jni_fn(&mc_jni_worldBlockExperience)};
                    rc=env_->RegisterNatives(local,&entry,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"blockEventReceipt","(JI)J")) {
                    JNINativeMethod receipt={const_cast<char*>("blockEventReceipt"),const_cast<char*>("(JI)J"),
                                             to_jni_fn(&mc_jni_blockEventReceipt)};
                    rc=env_->RegisterNatives(local,&receipt,1);
                    if (rc==JNI_OK) mc::net::enable_block_receipts();
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"playerPortalCooldown","(II)I")) {
                    JNINativeMethod cooldown={const_cast<char*>("playerPortalCooldown"),const_cast<char*>("(II)I"),
                                              to_jni_fn(&mc_jni_playerPortalCooldown)};
                    rc=env_->RegisterNatives(local,&cooldown,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"endermanAction","(III)Z")) {
                    JNINativeMethod action={const_cast<char*>("endermanAction"),const_cast<char*>("(III)Z"),
                                            to_jni_fn(&mc_jni_endermanAction)};
                    rc=env_->RegisterNatives(local,&action,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"mobArrowEffects","(I)J")) {
                    JNINativeMethod effects={const_cast<char*>("mobArrowEffects"),const_cast<char*>("(I)J"),
                                             to_jni_fn(&mc_jni_mobArrowEffects)};
                    rc=env_->RegisterNatives(local,&effects,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"creeperState","(II)[I")) {
                    JNINativeMethod creepers[] = {
                        {const_cast<char*>("creeperState"),const_cast<char*>("(II)[I"),
                            to_jni_fn(&mc_jni_creeperState)},
                        {const_cast<char*>("creeperAction"),const_cast<char*>("(IIIII)Z"),
                            to_jni_fn(&mc_jni_creeperAction)}
                    };
                    rc=env_->RegisterNatives(local, creepers, static_cast<jint>(std::size(creepers)));
                } else env_->ExceptionClear();
            }
            // Older bridge classes already expose fireball tracking but not shulker bullets.
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldShulkerFlight","(I)[D")) {
                    JNINativeMethod flight = {const_cast<char*>("worldShulkerFlight"),
                        const_cast<char*>("(I)[D"), to_jni_fn(&mc_jni_worldShulkerFlight)};
                    rc = env_->RegisterNatives(local, &flight, 1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldFireballs","(II)[D")) {
                    JNINativeMethod fireballs[] = {
                        {const_cast<char*>("worldFireballs"),const_cast<char*>("(II)[D"),
                            to_jni_fn(&mc_jni_worldFireballs)},
                        {const_cast<char*>("worldFireballAction"),const_cast<char*>("(II[D)Z"),
                            to_jni_fn(&mc_jni_worldFireballAction)},
                        {const_cast<char*>("worldFireballTrackers"),const_cast<char*>("(II)[I"),
                            to_jni_fn(&mc_jni_crystalRead<mc::net::fireball_trackers>)}
                    };
                    rc = env_->RegisterNatives(local, fireballs, static_cast<jint>(std::size(fireballs)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldBeacon","(IIII)[B")) {
                    JNINativeMethod beacon[] = {
                        {const_cast<char*>("worldBeacon"),const_cast<char*>("(IIII)[B"),
                            to_jni_fn(&mc_jni_worldBeacon)},
                        {const_cast<char*>("worldBeaconInstance"),const_cast<char*>("(IIIIZ)J"),
                            to_jni_fn(&mc_jni_worldBeaconInstance)},
                        {const_cast<char*>("worldWriteBeacon"),const_cast<char*>("(IIIIJ[B[B)Z"),
                            to_jni_fn(&mc_jni_worldWriteBeacon)}
                    };
                    rc = env_->RegisterNatives(local, beacon, static_cast<jint>(std::size(beacon)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldEndGateway","(IIII)[B")) {
                    JNINativeMethod gateway[] = {
                        {const_cast<char*>("worldEndGateway"),const_cast<char*>("(IIII)[B"),
                            to_jni_fn(&mc_jni_worldEndGateway)},
                        {const_cast<char*>("worldWriteEndGateway"),const_cast<char*>("(IIII[B[B)Z"),
                            to_jni_fn(&mc_jni_worldWriteEndGateway)}
                    };
                    rc = env_->RegisterNatives(local, gateway, static_cast<jint>(std::size(gateway)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldSpawner","(IIII)[B")) {
                    JNINativeMethod spawner[] = {
                        {const_cast<char*>("worldSpawner"),const_cast<char*>("(IIII)[B"),
                            to_jni_fn(&mc_jni_worldSpawner)},
                        {const_cast<char*>("worldWriteSpawner"),const_cast<char*>("(IIII[B[B)Z"),
                            to_jni_fn(&mc_jni_worldWriteSpawner)}
                    };
                    rc = env_->RegisterNatives(local, spawner, static_cast<jint>(std::size(spawner)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"worldTileInstance","(IIII)J")) {
                    JNINativeMethod physical[] = {
                        {const_cast<char*>("worldTileInstance"),const_cast<char*>("(IIII)J"),
                            to_jni_fn(&mc_jni_worldTileInstance)},
                        {const_cast<char*>("worldWritePhysicalTile"),const_cast<char*>("(IIIIJ[B[B)Z"),
                            to_jni_fn(&mc_jni_worldWritePhysicalTile)}
                    };
                    rc = env_->RegisterNatives(local, physical, static_cast<jint>(std::size(physical)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"dragonBreath","(II)I")) {
                    JNINativeMethod breath = {const_cast<char*>("dragonBreath"),
                            const_cast<char*>("(II)I"),to_jni_fn(&mc_jni_dragonBreath)};
                    rc = env_->RegisterNatives(local,&breath,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"endState","()[I")) {
                    JNINativeMethod arena[] = {
                        {const_cast<char*>("endState"),const_cast<char*>("()[I"),to_jni_fn(&mc_jni_endState)},
                        {const_cast<char*>("endAction"),const_cast<char*>("(I[I)Z"),to_jni_fn(&mc_jni_endAction)},
                        {const_cast<char*>("crystalSnapshots"),const_cast<char*>("(II)[I"),
                             to_jni_fn(&mc_jni_crystalRead<mc::net::crystal_snapshots>)},
                        {const_cast<char*>("crystalTrackers"),const_cast<char*>("(II)[I"),
                             to_jni_fn(&mc_jni_crystalRead<mc::net::crystal_tracking_players>)},
                        {const_cast<char*>("placeCrystal"),const_cast<char*>("(IIIIIIIIIIII)I"),to_jni_fn(&mc_jni_placeCrystal)}
                    };
                    rc = env_->RegisterNatives(local,arena,static_cast<jint>(std::size(arena)));
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"shipFrameSnapshot","(II)[I")) {
                    JNINativeMethod frame = {const_cast<char*>("shipFrameSnapshot"),
                            const_cast<char*>("(II)[I"),to_jni_fn(&mc_jni_crystalRead<mc::net::ship_frame_snapshot>)};
                    rc = env_->RegisterNatives(local,&frame,1);
                } else env_->ExceptionClear();
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"mobBreedCause","(II)[J")) {
                    JNINativeMethod cause = {const_cast<char*>("mobBreedCause"),
                            const_cast<char*>("(II)[J"),to_jni_fn(&mc_jni_mobBreedCause)};
                    rc = env_->RegisterNatives(local,&cause,1);
                } else {
                    env_->ExceptionClear();
                }
            }
            if (rc == JNI_OK && !env_->ExceptionCheck()) {
                if (env_->GetStaticMethodID(local,"mobSnapshotWithTraits","(II)[J")) {
                    JNINativeMethod traits = {const_cast<char*>("mobSnapshotWithTraits"),
                            const_cast<char*>("(II)[J"),to_jni_fn(&mc_jni_mobSnapshotWithTraits)};
                    rc = env_->RegisterNatives(local,&traits,1);
                } else {
                    env_->ExceptionClear(); // Seven-word snapshot only.
                }
            }
        } else {
            env_->ExceptionClear(); // Older runtime with damage-event handles only.
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "itemDropPatch", "(II[BZ)Z")) {
            JNINativeMethod patch[] = {
                {const_cast<char*>("itemDropPatch"), const_cast<char*>("(II[BZ)Z"),
                 to_jni_fn(&mc_jni_itemDropPatch)},
            };
            rc = env_->RegisterNatives(local, patch, static_cast<jint>(std::size(patch)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "itemDropSnapshot", "(II)[J")) {
            JNINativeMethod drops[] = {
                {const_cast<char*>("itemDropSnapshot"), const_cast<char*>("(II)[J"),
                 to_jni_fn(&mc_jni_itemDropSnapshot)},
            };
            rc = env_->RegisterNatives(local, drops, static_cast<jint>(std::size(drops)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "itemDropTrackers", "(II)[I")) {
            JNINativeMethod trackers[] = {
                {const_cast<char*>("itemDropTrackers"), const_cast<char*>("(II)[I"),
                 to_jni_fn(&mc_jni_itemDropTrackers)},
            };
            rc = env_->RegisterNatives(local, trackers, static_cast<jint>(std::size(trackers)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "playerTrackers", "(I)[I")) {
            JNINativeMethod observer_methods[] = {
                {const_cast<char*>("playerTrackers"), const_cast<char*>("(I)[I"),
                 to_jni_fn(&mc_jni_playerTrackers)},
                {const_cast<char*>("publishActiveHand"), const_cast<char*>("(II)Z"),
                 to_jni_fn(&mc_jni_publishActiveHand)},
                {const_cast<char*>("playerVisibility"), const_cast<char*>("(IJJZ)Z"),
                 to_jni_fn(&mc_jni_playerVisibility)},
            };
            rc = env_->RegisterNatives(local, observer_methods,
                    static_cast<jint>(std::size(observer_methods)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "publishPlayerSwing", "(IZ)Z")) {
            JNINativeMethod animation = {const_cast<char*>("publishPlayerSwing"), const_cast<char*>("(IZ)Z"),
                                        to_jni_fn(&mc_jni_publishPlayerSwing)};
            rc = env_->RegisterNatives(local, &animation, 1);
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "publishPlayerMotion", "(IIZ)Z")) {
            JNINativeMethod movement = {const_cast<char*>("publishPlayerMotion"), const_cast<char*>("(IIZ)Z"),
                                       to_jni_fn(&mc_jni_publishPlayerMotion)};
            rc = env_->RegisterNatives(local, &movement, 1);
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldSetBedOccupied", "(IIIIIZ)J")) {
            JNINativeMethod bed[] = {
                {const_cast<char*>("worldSetBedOccupied"), const_cast<char*>("(IIIIIZ)J"),
                    to_jni_fn(&mc_jni_worldSetBedOccupied)},
                {const_cast<char*>("publishPlayerBed"), const_cast<char*>("(IJZ)Z"),
                    to_jni_fn(&mc_jni_publishPlayerBed)}
            };
            rc = env_->RegisterNatives(local, bed, static_cast<jint>(std::size(bed)));
        } else {
            env_->ExceptionClear();
        }
    }
    if (rc == JNI_OK && !env_->ExceptionCheck()) {
        if (env_->GetStaticMethodID(local, "worldBedSafe", "(III)Z")) {
            JNINativeMethod safety = {const_cast<char*>("worldBedSafe"), const_cast<char*>("(III)Z"),
                                     to_jni_fn(&mc_jni_worldBedSafe)};
            rc = env_->RegisterNatives(local, &safety, 1);
        } else {
            env_->ExceptionClear();
        }
    }
    // Optional so existing Java runtimes continue to load with the original facing API.
    if (rc == JNI_OK) {
        if (env_->GetStaticMethodID(local, "dimensionTeleportRelative", "(IIDDDFFI)Z")) {
            JNINativeMethod relative[] = {
                {const_cast<char*>("dimensionTeleportRelative"), const_cast<char*>("(IIDDDFFI)Z"),
                 to_jni_fn(&mc_jni_dimensionTeleportRelative)},
            };
            rc = env_->RegisterNatives(local, relative, static_cast<jint>(std::size(relative)));
        } else {
            jthrowable pending = env_->ExceptionOccurred();
            env_->ExceptionClear();
            jclass missing = env_->FindClass("java/lang/NoSuchMethodError");
            if (!pending || !missing || !env_->IsInstanceOf(pending, missing)) {
                if (pending && missing) env_->Throw(pending);
                rc = JNI_ERR;
            }
            if (missing) env_->DeleteLocalRef(missing);
            if (pending) env_->DeleteLocalRef(pending);
        }
    }
    // Old test runtimes have neither method. Do not let a missing optional pair
    // prevent boot, but fail a mismatched or incomplete new bridge registration.
    if (rc == JNI_OK) {
        if (env_->GetStaticMethodID(local, "worldSpawn", "()[D")) {
            JNINativeMethod spawn_methods[] = {
                {const_cast<char*>("worldSpawn"), const_cast<char*>("()[D"), to_jni_fn(&mc_jni_worldSpawn)},
                {const_cast<char*>("worldSetSpawn"), const_cast<char*>("(IIIFF)Z"), to_jni_fn(&mc_jni_worldSetSpawn)},
            };
            rc = env_->RegisterNatives(local, spawn_methods, static_cast<jint>(std::size(spawn_methods)));
        } else {
            jthrowable pending = env_->ExceptionOccurred();
            env_->ExceptionClear();
            jclass missing = env_->FindClass("java/lang/NoSuchMethodError");
            if (!pending || !missing || !env_->IsInstanceOf(pending, missing)) {
                if (pending && missing) env_->Throw(pending);
                rc = JNI_ERR;
            } else {
                std::fprintf(stderr, "[host] legacy NativeBridge: world spawn JNI unavailable\n");
            }
            if (missing) env_->DeleteLocalRef(missing);
            if (pending) env_->DeleteLocalRef(pending);
        }
    }
    // 可选：/fillbiome 群系 tag（新 Java 运行时提供；旧运行时缺方法时按 NoSuchMethodError 放行）。
    if (rc == JNI_OK) {
        if (env_->GetStaticMethodID(local, "worldFillBiomeTags", "(IIIIII[I[I)I")) {
            JNINativeMethod tag_methods[] = {
                {const_cast<char*>("worldFillBiomeTags"), const_cast<char*>("(IIIIII[I[I)I"), to_jni_fn(&mc_jni_worldFillBiomeTags)},
            };
            rc = env_->RegisterNatives(local, tag_methods, static_cast<jint>(std::size(tag_methods)));
        } else {
            jthrowable pending = env_->ExceptionOccurred();
            env_->ExceptionClear();
            jclass missing = env_->FindClass("java/lang/NoSuchMethodError");
            if (!pending || !missing || !env_->IsInstanceOf(pending, missing)) {
                if (pending && missing) env_->Throw(pending);
                rc = JNI_ERR;
            } else {
                std::fprintf(stderr, "[host] legacy NativeBridge: biome tag JNI unavailable\n");
            }
            if (missing) env_->DeleteLocalRef(missing);
            if (pending) env_->DeleteLocalRef(pending);
        }
    }
    env_->DeleteLocalRef(local);
    if (rc != JNI_OK) {
        error = "RegisterNatives returned " + std::to_string(static_cast<int>(rc));
        return false;
    }
    // 事件生产者修复：把 host 侧"网络 entity_id → Java McPlayer 池槽"查询注入 bridge
    // 的网络攻击结算路径（acceptor.cpp 的 combat_net_tick 用函数指针调用，不链接 host 符号）。
    mc_bridge_set_host_player_slot_provider(&mc_host_player_pool_slot);
    return true;
}

// 只在显式模组 + 挂载世界启动后取一次快照。旧 Java 运行时不含这个可选方法，
// 不能把它加入必需的 RegisterNatives 列表；也不允许插件线程在世界运行中改表。
static bool load_world_fire_odds(JNIEnv* env) {
    jclass loader = env->FindClass("com/mcchajian/rt/mod/ModLoader");
    if (!loader) return false;
    jmethodID snapshot = env->GetStaticMethodID(loader, "worldFireOdds", "()[S");
    if (!snapshot) {
        env->DeleteLocalRef(loader);
        return false;
    }
    auto pairs = static_cast<jshortArray>(env->CallStaticObjectMethod(loader, snapshot));
    env->DeleteLocalRef(loader);
    if (env->ExceptionCheck()) return false;
    if (!pairs) return true;
    const jsize count = env->GetArrayLength(pairs);
    // 与 worldplay 的 2048 个方块槽一致；拒绝异常长度，不在 JNI 边界动态分配。
    jshort values[4096];
    const bool valid = count > 0 && count <= 4096 && static_cast<uint32_t>(count) == mc_reg_block_count() * 2u;
    if (valid) env->GetShortArrayRegion(pairs, 0, count, values);
    env->DeleteLocalRef(pairs);
    if (!valid || env->ExceptionCheck() ||
        !mc::world::set_fire_odds({values, static_cast<std::size_t>(count)})) return false;
    std::printf("[worldplay] Fabric fire snapshot blocks=%d\n", static_cast<int>(count / 2));
    return true;
}

bool JvmHost::start(std::uint64_t base_address, bool prepare_network_dispatch, std::string& error) {
    if (env_ == nullptr) {
        error = "JVM not created";
        return false;
    }

    jclass local = env_->FindClass("com/mcchajian/rt/Bootstrap");
    if (local == nullptr) {
        error = "class com/mcchajian/rt/Bootstrap not found";
        return false;
    }
    bootstrap_class_ = static_cast<jclass>(env_->NewGlobalRef(local));
    env_->DeleteLocalRef(local);
    if (bootstrap_class_ == nullptr) {
        error = "NewGlobalRef(Bootstrap) failed";
        return false;
    }

    start_method_ = env_->GetStaticMethodID(bootstrap_class_, "start", "(J)V");
    if (start_method_ == nullptr) {
        error = "Bootstrap.start(J)V not found";
        return false;
    }
    on_tick_method_ = env_->GetStaticMethodID(bootstrap_class_, "onTick", "(J)V");
    if (on_tick_method_ == nullptr) {
        error = "Bootstrap.onTick(J)V not found";
        return false;
    }
    shutdown_method_ = env_->GetStaticMethodID(bootstrap_class_, "shutdown", "()V");
    if (shutdown_method_ == nullptr) {
        error = "Bootstrap.shutdown()V not found";
        return false;
    }

    env_->CallStaticVoidMethod(bootstrap_class_, start_method_, static_cast<jlong>(base_address));
    if (check_exception("exception from Bootstrap.start", error)) {
        return false;
    }
    const char* mods = std::getenv("MCCHAJIAN_MODS_DIR");
    if (mods && *mods && mc_store_current() && !load_world_fire_odds(env_)) {
        std::fprintf(stderr, "[worldplay] Fabric fire snapshot unavailable; keeping host defaults\n");
        describe_and_clear_exception();
    }
    if (prepare_network_dispatch) {
        const jmethodID prepare = env_->GetStaticMethodID(bootstrap_class_, "prepareNetworkDispatch", "()V");
        if (prepare == nullptr) {
            error = "Bootstrap.prepareNetworkDispatch()V not found";
            return false;
        }
        env_->CallStaticVoidMethod(bootstrap_class_, prepare);
        if (check_exception("exception from Bootstrap.prepareNetworkDispatch", error)) {
            return false;
        }
    }
    managed_placement_method_ = env_->GetStaticMethodID(bootstrap_class_,
        "allowManagedPlacement", "(IIIIIIIII)Z");
    if (env_->ExceptionCheck()) env_->ExceptionClear();
    managed_ready_method_ = env_->GetStaticMethodID(bootstrap_class_,
        "managedPlacementReady", "(I)Z");
    if (env_->ExceptionCheck()) env_->ExceptionClear();
    managed_break_method_ = env_->GetStaticMethodID(bootstrap_class_, "decideManagedBreak", "(IIIIIZ)I");
    if (env_->ExceptionCheck()) env_->ExceptionClear();
    after_managed_break_method_ = env_->GetStaticMethodID(bootstrap_class_, "afterManagedBreak", "()V");
    if (env_->ExceptionCheck()) env_->ExceptionClear();
    mc::net::managed_placement_enable(managed_placement_method_ != nullptr,
                                       managed_break_method_ != nullptr);
    return true;
}

void JvmHost::advance_worldtime(mc_worldtime* clock) noexcept {
    mc_worldtime_tick_guarded(clock, [](void* context, int32_t flags) -> int {
        auto* env = static_cast<JvmHost*>(context)->env_;
        if (env == nullptr) return 1;
        // Resolve lazily so the normal tick path needs neither a JNI call nor an
        // eager class load. The tick thread keeps no local refs after a transition.
        jclass weather = env->FindClass("com/mcchajian/rt/bukkit/WeatherChanges");
        jmethodID approve = weather ? env->GetStaticMethodID(weather, "natural", "(I)Z") : nullptr;
        const jboolean accepted = approve
                ? env->CallStaticBooleanMethod(weather, approve, static_cast<jint>(flags)) : JNI_FALSE;
        if (weather) env->DeleteLocalRef(weather);
        if (env->ExceptionCheck()) {
            env->ExceptionDescribe();
            env->ExceptionClear();
            return 0;
        }
        return accepted == JNI_TRUE ? 1 : 0;
    }, this);
}

bool JvmHost::tick(std::uint64_t tick_index, std::string& error) {
    if (env_ == nullptr || bootstrap_class_ == nullptr || on_tick_method_ == nullptr) {
        error = "JVM not ready for onTick";
        return false;
    }

    env_->CallStaticVoidMethod(bootstrap_class_, on_tick_method_, static_cast<jlong>(tick_index));
    if (check_exception("exception from Bootstrap.onTick", error)) {
        return false;
    }
    if ((managed_placement_method_ || managed_break_method_) && mc::net::managed_placement_pending()) {
        try {
            mc::net::managed_placement_drain([](void* context, int x, int y, int z,
                    int before, int after, int entity, int item, int face, int count) {
                auto& host = *static_cast<JvmHost*>(context);
                if (!host.managed_placement_method_) return false;
                JNIEnv* env = host.env_;
                const jvalue args[] = {{.i = x}, {.i = y}, {.i = z}, {.i = before},
                    {.i = after}, {.i = entity}, {.i = item}, {.i = face}, {.i = count}};
                const auto decision = env->CallStaticBooleanMethodA(host.bootstrap_class_,
                    host.managed_placement_method_, args);
                if (env->ExceptionCheck()) {
                    env->ExceptionDescribe();
                    env->ExceptionClear();
                    return false;
                }
                return decision == JNI_TRUE;
            }, [](void* context, int x, int y, int z, int before, int entity, bool creative) -> int {
                auto& host = *static_cast<JvmHost*>(context);
                if (!host.managed_break_method_) return 0;
                const jvalue args[] = {{.i = x}, {.i = y}, {.i = z}, {.i = before},
                    {.i = entity}, {.z = static_cast<jboolean>(creative ? JNI_TRUE : JNI_FALSE)}};
                const auto decision = host.env_->CallStaticIntMethodA(host.bootstrap_class_,
                    host.managed_break_method_, args);
                if (host.has_pending_exception()) {
                    host.describe_and_clear_exception();
                    return 0;
                }
                return static_cast<int>(decision);
            }, [](void* context) {
                auto& host = *static_cast<JvmHost*>(context);
                if (!host.after_managed_break_method_) return;
                host.env_->CallStaticVoidMethod(host.bootstrap_class_, host.after_managed_break_method_);
                host.describe_and_clear_exception();
            }, [](void* context, int entity) -> bool {
                auto& host = *static_cast<JvmHost*>(context);
                // 第 147 轮（round 109）：仅测试注入——前 N 次就绪检查强制 false，验证
                // 延迟重试路径（正常 host 不设 MCCHAJIAN_TEST_MANAGED_READY_FALSE 时无影响）。
                static std::atomic<int> test_ready_remaining{-1};
                int remaining = test_ready_remaining.load(std::memory_order_relaxed);
                if (remaining == -1) {
                    const char* value = std::getenv("MCCHAJIAN_TEST_MANAGED_READY_FALSE");
                    remaining = (value != nullptr && value[0] != '\0')
                                    ? std::atoi(value) : 0;
                    test_ready_remaining.store(remaining, std::memory_order_relaxed);
                }
                if (remaining > 0) {
                    test_ready_remaining.store(remaining - 1, std::memory_order_relaxed);
                    return false;
                }
                if (!host.managed_ready_method_) return true;
                JNIEnv* env = host.env_;
                const jvalue arg = {.i = entity};
                const auto ready_value = env->CallStaticBooleanMethodA(host.bootstrap_class_,
                    host.managed_ready_method_, &arg);
                if (env->ExceptionCheck()) {
                    env->ExceptionDescribe();
                    env->ExceptionClear();
                    return true;  // 判定本身异常时按就绪处理，走原有 decide/commit 诊断
                }
                return ready_value == JNI_TRUE;
            }, this);
        } catch (const std::exception& e) {
            std::fprintf(stderr, "[managed-block] tick dispatch failed: %s\n", e.what());
        }
    }
    if (mc::net::play_plugin_messages_pending()) {
        try {
            drain_play_plugin_messages(env_);
        } catch (const std::exception& e) {
            std::fprintf(stderr, "[plugin-message] tick dispatch failed: %s\n", e.what());
        }
    }
    return true;
}

bool JvmHost::run_world_api_probe(std::string& error) {
    if (env_ == nullptr) {
        error = "JVM not created";
        return false;
    }
    jclass local = env_->FindClass("com/mcchajian/rt/bukkit/McWorld");
    if (local == nullptr) {
        error = "class com.mcchajian.rt.bukkit.McWorld not found";
        return false;
    }
    const jmethodID probe = env_->GetStaticMethodID(local, "worldApiSelfTest", "()V");
    if (probe == nullptr) {
        env_->DeleteLocalRef(local);
        error = "McWorld.worldApiSelfTest()V not found";
        return false;
    }
    env_->CallStaticVoidMethod(local, probe);
    env_->DeleteLocalRef(local);
    if (env_->ExceptionCheck() == JNI_TRUE) {
        // 保留挂起异常交给 main.cpp 的 describe_and_clear_exception() 打印完整栈。
        error = "exception from McWorld.worldApiSelfTest";
        return false;
    }
    return true;
}

void JvmHost::finish_player_events() noexcept {
    if (!env_ || !bootstrap_class_) return;
    jclass players = env_->FindClass("com/mcchajian/rt/player/PlayerRegistry");
    if (players) {
        auto finalize = env_->GetStaticMethodID(players, "beforeNetworkShutdown", "()V");
        if (finalize) {
            env_->CallStaticVoidMethod(players, finalize);
            if (env_->ExceptionCheck()) describe_and_clear_exception();
        }
        env_->DeleteLocalRef(players);
    }
    if (env_->ExceptionCheck()) env_->ExceptionClear(); // Older runtime.
}

void JvmHost::shutdown() noexcept {
    mc::net::managed_placement_enable(false);
    if (env_ != nullptr && bootstrap_class_ != nullptr && shutdown_method_ != nullptr) {
        env_->CallStaticVoidMethod(bootstrap_class_, shutdown_method_);
        if (env_->ExceptionCheck() == JNI_TRUE) {
            env_->ExceptionClear();
        }
    }
    mc::net::play_plugin_messages_stop();
}

void JvmHost::destroy() noexcept {
    if (env_ != nullptr && bootstrap_class_ != nullptr) {
        env_->DeleteGlobalRef(bootstrap_class_);
    }
    bootstrap_class_ = nullptr;
    start_method_ = nullptr;
    on_tick_method_ = nullptr;
    managed_placement_method_ = nullptr;
    managed_break_method_ = nullptr;
    after_managed_break_method_ = nullptr;
    shutdown_method_ = nullptr;

    if (vm_ != nullptr) {
        vm_->DestroyJavaVM();
    }
    vm_ = nullptr;
    env_ = nullptr;
}

bool JvmHost::has_pending_exception() noexcept {
    return env_ != nullptr && env_->ExceptionCheck() == JNI_TRUE;
}

void JvmHost::describe_and_clear_exception() noexcept {
    if (env_ != nullptr && env_->ExceptionCheck() == JNI_TRUE) {
        env_->ExceptionDescribe();
        env_->ExceptionClear();
    }
}

bool JvmHost::check_exception(const char* context, std::string& error) {
    if (has_pending_exception()) {
        error = context;
        return true;
    }
    return false;
}

// ---------------------------------------------------------------------------
//  bind_shadow：把 gen_nms.shadow.ShadowMemory 的 7 个 native 方法绑定到
//  mc_shadow_* C API（宿主权威，Java 侧零 System.load）。
//  兼容层懒加载：shadow_requested==false 时立即返回（零探测/零绑定/零日志）。
//  请求了但影子类不在 classpath 上时返回 true 只记日志 —— 未构建影子树的机器照样跑。
// ---------------------------------------------------------------------------
bool JvmHost::bind_shadow(bool shadow_requested, std::string& error) {
    if (env_ == nullptr) {
        error = "JVM not created";
        return false;
    }
    // 兼容层懒加载：没请求影子能力时不探测类、不 RegisterNatives、不打日志。
    // 这正是"默认运行 stdout/stderr 逐字不变"的关键（无 shadow classes absent 行）。
    if (!shadow_requested) {
        return true;
    }
    jclass local = env_->FindClass("gen_nms/shadow/ShadowMemory");
    if (local == nullptr) {
        env_->ExceptionClear();
        std::fprintf(stderr,
                     "[host] shadow classes absent, ShadowMemory natives not bound\n");
        return true;
    }
    JNINativeMethod methods[] = {
        {const_cast<char*>("nAlloc"), const_cast<char*>("(I)J"), to_jni_fn(&mc_jni_shadowAlloc)},
        {const_cast<char*>("nFree"), const_cast<char*>("(J)V"), to_jni_fn(&mc_jni_shadowFree)},
        {const_cast<char*>("nPoolUsed"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_shadowPoolUsed)},
        {const_cast<char*>("nPoolPeak"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_shadowPoolPeak)},
        {const_cast<char*>("nPoolAllocs"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_shadowPoolAllocs)},
        {const_cast<char*>("nPoolFrees"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_shadowPoolFrees)},
        {const_cast<char*>("nJniCalls"), const_cast<char*>("()J"), to_jni_fn(&mc_jni_shadowJniCalls)},
    };
    const jint rc = env_->RegisterNatives(local, methods, static_cast<jint>(std::size(methods)));
    env_->DeleteLocalRef(local);
    if (rc != JNI_OK) {
        error = "RegisterNatives(ShadowMemory) returned " +
                std::to_string(static_cast<int>(rc));
        return false;
    }
    std::fprintf(stderr, "[host] ShadowMemory natives bound (7 methods)\n");

    // C 类影子方法的 C++ 分发表：绑定 ShadowDispatch 的 native 入口（宿主权威）。
    const int dispatch_bound = mc_shadow_dispatch_bind_jni(env_);
    if (dispatch_bound < 0) {
        error = "shadow dispatch bind failed";
        return false;
    }
    std::fprintf(stderr, "[host] ShadowDispatch natives bound (%d, table=%u)\n",
                 dispatch_bound, mc_shadow_dispatch_table_size());
    return true;
}

} // namespace mcchajian::host
