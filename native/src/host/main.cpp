// ============================================================================
//  宿主进程：创建桥 -> 嵌入 JVM -> RegisterNatives -> Bootstrap.start
//             -> 每 tick begin_tick（内部产出事件）/ onTick / drain_commands
//             -> Bootstrap.shutdown -> DestroyJavaVM -> bridge destroy
// ============================================================================
#include <algorithm>
#include <cctype>
#include <cerrno>
#include <charconv>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <exception>
#include <memory>
#include <map>
#include <new>
#include <stdexcept>
#include <string>
#ifdef _WIN32
#include <windows.h>   // P1-02：env_set 需要 UTF-8 -> UTF-16（MultiByteToWideChar/_wputenv_s）
#endif
#include "../world/worldtime.h"
#include "../world/worldgen.h"
#include "../world/dragon_egg.h"
#include "../world/forceload.h"
#include "../world/worldsave.h"   // N6：level.dat 退出写回（时间/天气持久化）
#include "../world/leveldat.h"    // P0：出生点（Data.SpawnX/Y/Z）读取
#include "../world/wire_replay.h"
#include "../world/blockupdates.h"  // P1-13：方块刻引擎（接线 + 内置最小规则）
#include "../world/redstone.h"      // G2：最小可用红石体系（规则/交互/延迟刻/探针）
#include "../world/experience_orbs.h"
#include "../world/projectiles.h"
#include "../net/dimension_bridge.h"
#include "../world/itemdrop_storage.h"
#include "../world/mobs.h"          // 生物子系统：/summon、AI、刷怪、网络同步、探针
#include "../world/worldplay.h"     // 世界模拟：流体/重力方块/随机刻/火（规则+tick）
#include "../world/light.h"         // P1-13：光照域缓存/增量重算（启动探针用）
#include "../world/serverprops.h"   // P1-02：server.properties 解析（纯 C ABI）
#include "../bridge/shadowdispatch.h"
#include <thread>

#include "anvil.h"
#include "attrs.h"
#include "chunk_metadata.h"
#include "tick_pacer.h"
#include "blockentity.h"
#include "store.h"
#include "chunk_extras.h"
#include "storeview.h"
#include "entitypool.h"
#include "regionwrite.h"
#include "layout.h"
#include "discovery.h"
#include "datapack.h"
#include "recipe.h"
#include "mcchajian/registry/state.h"
#include "acceptor.h"
#include "legacy340_session.h"
#include "modern778_preview.h"
#include "protocol_compat.h"
#include "../world/classic_754.h"
#include <filesystem>
#include "jvm_host.h"
#include "tick_control.h"   // /tick：冻结/单步/冲刺/目标速率（hold tick 循环）
#include "lite.h"
#include "threadpool.h"
#include "worldload.h"
#include "../astrium/host.h"   // 第21轮：Astrium 原生插件加载器（纯 C ABI）
#include "../astrium/bench.h"  // 第21轮：--astrium-bench 微基准
#include "mcchajian/bridge/abi.h"
#include "mcchajian/registry/selftest.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "mcchajian/version.h"

#include "../bridge/world.h" // 世界块 v1 布局（只读视图：magic/abi/bits/base）

namespace {

// ---------------------------------------------------------------------------
//  兼容层能力请求（C++ 侧判定；与 Java 侧 Capability.isRequested() 同源）
//   * mods   = --mods 目录 或 MCCHAJIAN_MODS_DIR（Fabric/Forge 模组）
//   * shadow = mods 或 MCCHAJIAN_SHADOW_CLASSES（影子类树 + ShadowMemory/ShadowDispatch natives）
//   * use_asm = mods（ASM 3 jar 只服务模组 mixin 变换；asm 是 C++ 关键字，故用 use_asm）
//  默认全部 false：影子树/ASM 不进 classpath，shadow natives 也不绑定（零日志、零开销）。
// ---------------------------------------------------------------------------
struct CapabilityRequests {
    bool mods = false;
    bool shadow = false;
    bool use_asm = false;
};

bool env_nonempty(const char* name) {
    const char* value = std::getenv(name);
    return value != nullptr && value[0] != '\0';
}

// P1-02：设置进程环境变量（宿主已有大量 #ifdef _WIN32 双写法，这里收敛成一处）。
// Windows 的环境块是 Unicode，而 _putenv_s 走 ANSI 代码页：UTF-8 的非 ASCII 值
// （如中文 motd/路径）转换失败时**静默不设置**（实测 Java System.getenv 读到 null）。
// 故这里显式 UTF-8 -> UTF-16 后走 _wputenv_s（CRT 与进程环境块同时更新）。
void env_set(const char* name, const char* value) {
#ifdef _WIN32
    const std::string text = (value != nullptr) ? std::string(value) : std::string();
    const int text_len = static_cast<int>(text.size());
    const int wlen = ::MultiByteToWideChar(CP_UTF8, 0, text.c_str(), text_len, nullptr, 0);
    std::wstring wide(static_cast<std::size_t>(wlen > 0 ? wlen : 0), L'\0');
    if (wlen > 0) {
        ::MultiByteToWideChar(CP_UTF8, 0, text.c_str(), text_len, wide.data(), wlen);
    }
    const int name_len = ::MultiByteToWideChar(CP_UTF8, 0, name, -1, nullptr, 0);
    std::wstring wname(static_cast<std::size_t>(name_len > 0 ? name_len : 0), L'\0');
    if (name_len > 0) {
        ::MultiByteToWideChar(CP_UTF8, 0, name, -1, wname.data(), name_len);
    }
    _wputenv_s(wname.c_str(), wide.c_str());
#else
    setenv(name, value, 1);
#endif
}

// "/a/b/server.properties" -> "/a/b"；无路径分隔符 -> ""（= 当前工作目录）。
std::string path_dir_of(const std::string& path) {
    const std::size_t slash = path.find_last_of("/\\");
    return (slash == std::string::npos) ? std::string() : path.substr(0, slash);
}

// 文件存在（只用 fopen 探测，不读内容；用于 whitelist.json/ops.json 同目录派生）。
bool file_exists(const std::string& path) {
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (f == nullptr) {
        return false;
    }
    std::fclose(f);
    return true;
}

// ---------------------------------------------------------------------------
//  level-seed 解析（vanilla `WorldOptions.parseSeed` 语义，Paper 1.21.11 反汇编）：
//    · trim（Java String.trim：去掉首尾 <= U+0020 的字符）后空串 = 未指定；
//      vanilla 此时随机生成 —— 本实现为**确定性**固定 0（流量比对可复现）；
//    · 严格十进制整数（Java Long.parseLong：可带 +/-，不允许尾随/前导杂物）
//      → 直接作为世界种子；
//    · 其它字符串 → (long)String.hashCode()（Java int 溢出语义，31 进制）。
//  返回值仅用于诊断，解析永远成功（未知字符串走 hashCode 分支）。
bool parse_level_seed_text(const char* text, std::int64_t* out) {
    if (out == nullptr) {
        return false;
    }
    *out = 0;
    if (text == nullptr || text[0] == '\0') {
        return true;  // 未配置 / 空串 → 确定性 0
    }
    std::string value(text);
    std::size_t begin = 0;
    std::size_t end = value.size();
    while (begin < end && static_cast<unsigned char>(value[begin]) <= 0x20U) {
        ++begin;
    }
    while (end > begin && static_cast<unsigned char>(value[end - 1]) <= 0x20U) {
        --end;
    }
    value = value.substr(begin, end - begin);
    if (value.empty()) {
        return true;  // trim 后空串 → 确定性 0
    }
    // Long.parseLong：整串必须是十进制整数。
    errno = 0;
    char* parsed_end = nullptr;
    const long long parsed = std::strtoll(value.c_str(), &parsed_end, 10);
    const bool has_digit = parsed_end != nullptr &&
                           parsed_end != value.c_str() &&
                           (*parsed_end == '\0');
    if (errno == 0 && has_digit) {
        *out = static_cast<std::int64_t>(parsed);
        return true;
    }
    // String.hashCode（Java）：h = 31*h + codeUnit；int32 溢出是语义的一部分。
    std::int32_t hash = 0;
    for (const char ch : value) {  // ASCII 属性文本与 Java codeUnit 逐字节一致
        hash = static_cast<std::int32_t>(31 * hash + static_cast<int>(ch));
    }
    *out = static_cast<std::int64_t>(hash);
    return true;
}

// deps-cp.txt 里的 ASM jar：路径段包含 org/ow2/asm/，或文件名为 asm-*.jar。
bool is_asm_dependency(const std::string& entry) {
    std::string normalized = entry;
    for (char& ch : normalized) {
        if (ch == '\\') {
            ch = '/';
        }
    }
    if (normalized.find("/org/ow2/asm/") != std::string::npos) {
        return true;
    }
    const std::size_t slash = normalized.find_last_of('/');
    const std::string name = (slash == std::string::npos) ? normalized : normalized.substr(slash + 1);
    return name.rfind("asm-", 0) == 0;
}

#if defined(_WIN32)
constexpr char kClassPathSeparator = ';';
#else
constexpr char kClassPathSeparator = ':';
#endif

// 运行时 classpath：默认目录 + 依赖 jar（排除 paper-api，避免真实 API 盖掉我们的生成壳）
// 兼容层懒加载：影子类树只在请求影子能力时加入；ASM 3 jar 只在请求模组能力时加入。
std::string build_classpath(const std::string& base, const CapabilityRequests& caps) {
    std::string cp = base;
    // M-A：生成的影子类树。只有请求了模组能力（--mods / MCCHAJIAN_MODS_DIR）或显式指定
    // MCCHAJIAN_SHADOW_CLASSES 时才探测并追加；未请求时连探测都不做、一行日志都不打。
    if (caps.shadow) {
        const char* shadow_env = std::getenv("MCCHAJIAN_SHADOW_CLASSES");
        const std::string shadow_dir = (shadow_env != nullptr && shadow_env[0] != '\0')
                                           ? std::string(shadow_env)
                                           : std::string("tools/codegen/gen-nms/classes-real-named");
        const std::string probe = shadow_dir + "/gen_nms/shadow/ShadowMemory.class";
        FILE* shadow_probe = std::fopen(probe.c_str(), "rb");
        if (shadow_probe != nullptr) {
            std::fclose(shadow_probe);
            cp.push_back(kClassPathSeparator);
            cp.append(shadow_dir);
            std::fprintf(stderr, "[host] classpath += shadow tree %s\n", shadow_dir.c_str());
        } else if (shadow_env != nullptr) {
            std::fprintf(stderr, "[host] MCCHAJIAN_SHADOW_CLASSES set but missing: %s\n",
                         shadow_dir.c_str());
        }
    }
    FILE* f = std::fopen("tools/codegen/deps-cp.txt", "rb");
    if (f == nullptr) return cp;
    std::string raw;
    char buf[4096];
    while (std::fgets(buf, sizeof(buf), f) != nullptr) raw.append(buf);
    std::fclose(f);

    // 去掉引号与换行，按本机 Java 类路径分隔符切分
    std::string cleaned;
    for (char ch : raw) {
        if (ch == '"' || ch == '\r' || ch == '\n') continue;
        cleaned.push_back(ch);
    }
    std::size_t start = 0;
    int added = 0;
    while (start < cleaned.size()) {
        const std::size_t semi = cleaned.find(kClassPathSeparator, start);
        const std::string entry = cleaned.substr(start, semi == std::string::npos ? std::string::npos : semi - start);
        start = (semi == std::string::npos) ? cleaned.size() : semi + 1;
        if (entry.empty()) continue;
        // 兼容层懒加载：ASM 只服务模组 mixin 变换，未请求模组能力时不进 classpath。
        if (!caps.use_asm && is_asm_dependency(entry)) continue;
        const std::size_t slash = entry.find_last_of("\\/");
        const std::string name = (slash == std::string::npos) ? entry : entry.substr(slash + 1);
        // 排除 paper-api 主 jar（它包含真实 org.bukkit.*，会盖掉生成壳）
        if (name.rfind("paper-api", 0) == 0) continue;
        cp.push_back(kClassPathSeparator);
        cp.append(entry);
        ++added;
    }
    std::fprintf(stderr, "[host] classpath += %d dep jar(s)\n", added);
    return cp;
}


// ---------------------------------------------------------------------------
//  B1：共享内存预算校验 + 遥测（store-only 与 JVM 两条路径共用）
//  返回 0 = 通过；2 = 预算超限（调用方应立即退出，不静默降级）。
// ---------------------------------------------------------------------------
static int check_shm_budget(unsigned store_area, unsigned players, unsigned max_mb,
                            bool report) {
    mc_shm_input in{};
    in.store_area = (store_area == 0) ? 4u : store_area;
    in.players = players;
    in.max_mb = max_mb;
    mc_shm_plan plan{};
    const int prc = mc_shm_make_plan(&in, &plan);
    // 成功返回 1（>0），参数无效返回 -1；语义成败看 plan.ok
    if (prc < 0 || plan.ok == 0) {
        std::fprintf(stderr, "[shm] 预算校验失败: %s\n",
                     plan.err[0] ? plan.err : "invalid sizing input");
        return 2;
    }
    if (plan.warn[0] != '\0') {
        std::fprintf(stderr, "[shm] note: %s\n", plan.warn);
    }
    if (report) {
        std::printf("[shm] total=%llu bytes max_mb=%u area=%u players=%u auto=1\n",
                    static_cast<unsigned long long>(plan.total_bytes),
                    max_mb, in.store_area, in.players);
        char buf[2048];
        if (mc_layout_format(buf, sizeof(buf)) > 0) {
            std::printf("%s", buf);
        }
        std::fflush(stdout);
    }
    return 0;
}

struct Options {
    int ticks = 40;
    bool fast = false;
    bool reg_selftest = false;
    bool state_selftest = false;
    bool reg_reverse = false;
    bool reg_table_dump = false;
    bool world_hash = false;
    bool world_strhash = false;
    std::string anvil_path;
    std::string load_world;
    std::string store_load;
    int store_area = 4;
    bool store_hash = false;
    bool store_fill = false;        // 第14轮：--store-fill <seed>
    std::uint32_t store_fill_seed = 0;
    std::string region_write_dir;   // P11：写回目标目录（禁止指向 fixture）
    // M1：并行度。0 = 硬件并发（默认）；1 = 旧单线程行为。
    int threads = 0;
    bool threads_given = false;
    // B1：共享内存尺寸接口（布局清单 + 自动推导）
    bool shm_report = false;        // --shm-report：打印布局清单与尺寸预算
    unsigned players_hint = 0;      // --players：预期玩家数（推导环/实体容量）
    unsigned shm_max_mb = astrium::lite::enabled() ? 256u : 2048u;     // --shm-max-mb：共享内存总预算上限
    // 稳态基准：同一进程内重复装载 N 轮，扣掉进程启动地板后看真实并行度
    unsigned bench_rounds = 1;      // --bench-rounds N（默认 1 = 旧行为）
    // P1：插件目录（C++ 扫 jar + plugin.yml）
    std::string plugins_dir;
    std::string mods_dir;   // 模组目录（fabric.mod.json / mods.toml）
    // 兼容层诊断：--capabilities 让 Java 侧能力注册表打印一行 [cap]（默认不打印任何 [cap] 行）
    bool capabilities_report = false;
    // 诊断探针/基准总开关：默认**全部诊断行照常打印**（它们被门禁断言，输出与改造前
    // 逐字一致）。两个反向开关都只在显式给出时改变行为：
    //   --probe / MCCHAJIAN_PROBE=1        → 额外 [perf] 相位计时诊断行（只新增行）
    //   --no-probe / MCCHAJIAN_NO_PROBE=1  → 生产裁剪：跳过诊断探针/基准（门禁不使用）
    bool probe = false;
    // 生产裁剪开关：--no-probe 或 MCCHAJIAN_NO_PROBE=1 时跳过诊断探针/基准
    bool no_probe = false;
    // N1：网络监听（SLP）。默认关闭，需显式 --net-port 或 MC_NET_PORT 才开
    unsigned net_port = 0;
    bool net_enabled = false;
    bool net_disabled = false;
    std::string legacy_world;
    std::string legacy_preview_build;
    int legacy_preview_sessions = 1;
    int legacy_preview_radius = 1;
    bool legacy_preview_mixed = false;
    bool legacy_preview_room = false;
    std::int32_t legacy_protocol = 0;
    std::string modern_world;
    std::string modern_registry;
    int modern_roam_radius = 0;
    bool modern_roam_given = false;
    std::int32_t modern_preview_sessions = 1;
    bool modern_preview_sessions_given = false;
    bool modern_preview_presence = false;
    std::string modern_preview_build;
    std::string modern_preview_263;
    std::map<int, std::string> compatibility_directories;
    std::string classic_world;
    bool create_classic = false;
    // 持续运行模式：tick 跑完后保持进程存活 N 秒（真实服务端行为；也用于自动化测试）
    unsigned hold_seconds = 0;
    // Tier 1：datapack 目录（纯 C++ 扫描/解析）
    std::string datapack_dir;
    // 诊断：打印若干 stateId 的规范字符串
    int reg_state_probe = -1;
    // 最大玩家数（0 = 未配置/0 人可进；配置后经 MCCHAJIAN_MAX_PLAYERS 传给 Java）
    int max_players = 0;
    // P1-02：服务器配置源。空 = 未配置（不自动读 ./server.properties，默认输出不变）。
    std::string server_properties;
    // CLI 显式参数优先级高于 server.properties（*_given = 本进程是否真的给了该参数）。
    bool motd_given = false;
    bool max_players_given = false;
    bool bind_ip_given = false;
    // 版本字符串（经系统属性传给 Java 的 Server.getVersion/...）
    std::string mc_version = "1.21.11";
    std::string motd = "AstriumCore";
    int world_time = 6000;   // 世界时间 0..23999（6000 = 正午）
    std::string bind_ip = "0.0.0.0";
    std::string api_version = "1.21.11-R0.1-SNAPSHOT";
    // 注：--load-world 的世界块固定 64³（=4×4 区块），故不提供 --load-area；
    // 规模化世界请走 --store-load/--store-attach（store 支持到 64×64=4096 区块）。
    bool store_set = false;
    bool store_emit = false;
    int  set_x = 0, set_y = 0, set_z = 0;
    unsigned set_state = 0;
    bool store_crosscheck = false;
    bool store_bench = false;
    bool attrs = false;
    std::string store_attach;
    // P1-12：世界群系/光照 API 自检（Java 侧 McWorld.worldApiSelfTest() 打印真实值/
    // 一致性/ns/op/线程约束）。默认关闭 → 默认 43 行输出逐字不变。
    bool world_probe = false;
    bool blockentities = false;
    std::string classpath = std::string("java/rt/build/classes") + kClassPathSeparator + "java/demo/build/classes";
    // 显式 --classes 覆盖：此时 classpath 与构建期 CDS 归档无关，跳过 CDS 规划。
    bool classpath_explicit = false;
    // 第21轮：Astrium 原生插件（纯 C ABI，0 JVM）
    std::string astrium_plugins_dir; // --astrium-plugins <dir>
    bool astrium_demo = false;       // --astrium-demo：端到端方块事件演示
    unsigned astrium_bench = 0;      // --astrium-bench [迭代数]
    std::string astrium_reload;      // --astrium-reload <id>：运行中热重载（tick 5 触发）
};

bool parse_args(int argc, char** argv, Options& opt, std::string& error) {
    for (int i = 1; i < argc; ++i) {
        const char* arg = argv[i];
        if (std::strcmp(arg, "--fast") == 0) {
            opt.fast = true;
        } else if (std::strcmp(arg, "--reg-selftest") == 0) {
            opt.reg_selftest = true;
        } else if (std::strcmp(arg, "--reg-table") == 0) {
            opt.reg_table_dump = true;
        } else if (std::strcmp(arg, "--reg-reverse") == 0) {
            opt.reg_reverse = true;
        } else if (std::strcmp(arg, "--state-selftest") == 0) {
            opt.state_selftest = true;
        } else if (std::strcmp(arg, "--world-hash") == 0) {
            opt.world_hash = true;
        } else if (std::strcmp(arg, "--world-strhash") == 0) {
            opt.world_strhash = true;
        } else if (std::strcmp(arg, "--store-attach") == 0) {
            if (i + 1 >= argc) { error = "--store-attach 需要 region 目录"; return false; }
            opt.store_attach = argv[++i];
        } else if (std::strcmp(arg, "--world-probe") == 0) {
            opt.world_probe = true;
        } else if (std::strcmp(arg, "--store-load") == 0) {
            if (i + 1 >= argc) { error = "--store-load 需要 region 目录"; return false; }
            opt.store_load = argv[++i];
        } else if (std::strcmp(arg, "--store-area") == 0) {
            if (i + 1 >= argc) { error = "--store-area 需要数字"; return false; }
            opt.store_area = std::atoi(argv[++i]);
        } else if (std::strcmp(arg, "--store-emit") == 0) {
            opt.store_emit = true;
        } else if (std::strcmp(arg, "--store-set") == 0) {
            if (i + 4 >= argc) { error = "--store-set 需要 x y z state"; return false; }
            opt.store_set = true;
            opt.set_x = std::atoi(argv[++i]);
            opt.set_y = std::atoi(argv[++i]);
            opt.set_z = std::atoi(argv[++i]);
            opt.set_state = static_cast<unsigned>(std::strtoul(argv[++i], nullptr, 10));
        } else if (std::strcmp(arg, "--store-fill") == 0) {
            if (i + 1 >= argc) { error = "--store-fill 需要 seed"; return false; }
            opt.store_fill = true;
            opt.store_fill_seed = static_cast<std::uint32_t>(std::strtoul(argv[++i], nullptr, 10));
        } else if (std::strcmp(arg, "--region-write") == 0) {
            if (i + 1 >= argc) { error = "--region-write 需要目标目录"; return false; }
            opt.region_write_dir = argv[++i];
        } else if (std::strcmp(arg, "--store-hash") == 0) {
            opt.store_hash = true;
        } else if (std::strcmp(arg, "--store-crosscheck") == 0) {
            opt.store_crosscheck = true;
        } else if (std::strcmp(arg, "--store-bench") == 0) {
            opt.store_bench = true;
        } else if (std::strcmp(arg, "--attrs") == 0) {
            opt.attrs = true;
        } else if (std::strcmp(arg, "--blockentities") == 0) {
            opt.blockentities = true;
        } else if (std::strcmp(arg, "--load-world") == 0) {
            if (i + 1 >= argc) {
                error = "--load-world 需要一个 region 目录";
                return false;
            }
            opt.load_world = argv[++i];
        } else if (std::strcmp(arg, "--anvil") == 0) {
            if (i + 1 >= argc) {
                error = "--anvil 需要一个 .mca 路径";
                return false;
            }
            opt.anvil_path = argv[++i];
        } else if (std::strcmp(arg, "--classes") == 0) {
            if (i + 1 >= argc) {
                error = "--classes 需要一个目录参数";
                return false;
            }
            opt.classpath = argv[++i];
            opt.classpath_explicit = true;
        } else if (std::strcmp(arg, "--hold-seconds") == 0) {
            if (i + 1 >= argc) { error = "--hold-seconds 需要秒数"; return false; }
            opt.hold_seconds = static_cast<unsigned>(std::strtoul(argv[++i], nullptr, 10));
        } else if (std::strcmp(arg, "--net-port") == 0) {
            if (i + 1 >= argc) { error = "--net-port 需要端口"; return false; }
            opt.net_port = static_cast<unsigned>(std::strtoul(argv[++i], nullptr, 10));
            opt.net_enabled = true;
        } else if (std::strcmp(arg, "--legacy-world") == 0) {
            if (i + 1 >= argc || argv[i + 1][0] == '\0' || std::strncmp(argv[i + 1], "--", 2) == 0) {
                error = "--legacy-world requires a Minecraft 1.12.2 world path";
                return false;
            }
            opt.legacy_world = argv[++i];
        } else if (std::strcmp(arg, "--legacy-preview-build") == 0 ||
                   std::strcmp(arg, "--legacy-preview-room") == 0) {
            if (!opt.legacy_preview_build.empty() || i + 1 >= argc || !*argv[i + 1] ||
                std::strncmp(argv[i + 1], "--", 2) == 0) {
                error = "Use --legacy-preview-build or --legacy-preview-room with one directory outside the save";
                return false;
            }
            opt.legacy_preview_room = std::strcmp(arg, "--legacy-preview-room") == 0;
            opt.legacy_preview_build = argv[++i];
        } else if (std::strcmp(arg, "--legacy-preview-sessions") == 0) {
            const char* message = "--legacy-preview-sessions requires one integer from 2 to 4";
            if (i + 1 >= argc || opt.legacy_preview_sessions != 1) { error = message; return false; }
            const char* first = argv[++i];
            const char* last = first + std::strlen(first);
            const auto parsed = std::from_chars(first, last, opt.legacy_preview_sessions);
            if (parsed.ec != std::errc{} || parsed.ptr != last ||
                opt.legacy_preview_sessions < 2 || opt.legacy_preview_sessions > 4) {
                error = message;
                return false;
            }
        } else if (std::strcmp(arg, "--legacy-preview-radius") == 0) {
            const char* message = "--legacy-preview-radius requires one integer from 2 to 6";
            if (i + 1 >= argc || opt.legacy_preview_radius != 1) { error = message; return false; }
            const auto* first = argv[++i];
            const auto* last = first + std::strlen(first);
            const auto parsed = std::from_chars(first, last, opt.legacy_preview_radius);
            if (parsed.ec != std::errc{} || parsed.ptr != last ||
                opt.legacy_preview_radius < 2 || opt.legacy_preview_radius > 6) {
                error = message;
                return false;
            }
        } else if (std::strcmp(arg, "--legacy-preview-mixed") == 0) {
            if (opt.legacy_preview_mixed) { error = "Repeated --legacy-preview-mixed"; return false; }
            opt.legacy_preview_mixed = true;
        } else if (std::strcmp(arg, "--legacy-protocol") == 0) {
            const char* message = "--legacy-protocol requires one of 340, 393, 401, 404, 477, 480, "
                                  "485, 490, 498, 573, 575, 578, 735, 736, 751, 753, 754, 755, 756, "
                                  "757, 758, 759, 760, 761, 762, 763, 764, 765, 766, 767, 768, 769, "
                                  "770, 771, 772, 773, 774, 775, 776, 777, 778 (build only)";
            if (i + 1 >= argc || opt.legacy_protocol != 0) { error = message; return false; }
            const char* first = argv[++i];
            const char* last = first + std::strlen(first);
            const auto parsed = std::from_chars(first, last, opt.legacy_protocol);
            if (parsed.ec != std::errc{} || parsed.ptr != last ||
                !mc::net::legacy340::version_name(opt.legacy_protocol)) {
                error = message;
                return false;
            }
        } else if (std::strcmp(arg, "--modern-world") == 0 ||
                   std::strcmp(arg, "--modern-registry") == 0) {
            if (i + 1 >= argc || argv[i + 1][0] == '\0' || std::strncmp(argv[i + 1], "--", 2) == 0) {
                error = std::string(arg) + " requires a path";
                return false;
            }
            auto& path = std::strcmp(arg, "--modern-world") == 0 ? opt.modern_world : opt.modern_registry;
            path = argv[++i];
        } else if (std::strcmp(arg, "--modern-roam-radius") == 0) {
            const char* message = "--modern-roam-radius requires an integer in 0..5 chunks";
            if (i + 1 >= argc || opt.modern_roam_given) { error = message; return false; }
            const char* first = argv[++i];
            const char* last = first + std::strlen(first);
            const auto parsed = std::from_chars(first, last, opt.modern_roam_radius);
            if (parsed.ec != std::errc{} || parsed.ptr != last || opt.modern_roam_radius < 0 ||
                opt.modern_roam_radius > mc::net::modern778::kMaxRoamRadius) {
                error = message;
                return false;
            }
            opt.modern_roam_given = true;
        } else if (std::strcmp(arg, "--new-world-754") == 0 || std::strcmp(arg, "--open-world-754") == 0) {
            if (!opt.classic_world.empty() || i + 1 >= argc || !*argv[i + 1] ||
                std::strncmp(argv[i + 1], "--", 2) == 0) {
                error = "Use --new-world-754 or --open-world-754 with one dedicated directory";
                return false;
            }
            opt.create_classic = std::strcmp(arg, "--new-world-754") == 0;
            opt.classic_world = argv[++i];
        } else if (const auto* format = mc::net::protocol_compat::find_option(arg)) {
            auto& directory = opt.compatibility_directories[format->protocol];
            if (!directory.empty() || i + 1 >= argc || !*argv[i + 1] ||
                std::strncmp(argv[i + 1], "--", 2) == 0) {
                error = std::string(arg) + " requires one directory with its pinned protocol table";
                return false;
            }
            directory = argv[++i];
        } else if (std::strcmp(arg, "--modern-preview-26-3") == 0) {
            if (!opt.modern_preview_263.empty() || i + 1 >= argc || !*argv[i + 1] ||
                std::strncmp(argv[i + 1], "--", 2) == 0) {
                error = "--modern-preview-26-3 requires one 26.3 registry and projection directory";
                return false;
            }
            opt.modern_preview_263 = argv[++i];
        } else if (std::strcmp(arg, "--modern-preview-presence") == 0) {
            if (opt.modern_preview_presence) { error = "duplicate --modern-preview-presence"; return false; }
            opt.modern_preview_presence = true;
        } else if (std::strcmp(arg, "--modern-preview-build") == 0) {
            if (!opt.modern_preview_build.empty() || i + 1 >= argc || !*argv[i + 1] ||
                std::strncmp(argv[i + 1], "--", 2) == 0) {
                error = "--modern-preview-build requires one dedicated directory outside the save";
                return false;
            }
            opt.modern_preview_build = argv[++i];
        } else if (std::strcmp(arg, "--modern-preview-sessions") == 0) {
            const char* message = "--modern-preview-sessions requires an integer in 1..4";
            if (i + 1 >= argc || opt.modern_preview_sessions_given) { error = message; return false; }
            const char* first = argv[++i];
            const char* last = first + std::strlen(first);
            const auto parsed = std::from_chars(first, last, opt.modern_preview_sessions);
            if (parsed.ec != std::errc{} || parsed.ptr != last || opt.modern_preview_sessions < 1 ||
                opt.modern_preview_sessions > mc::net::modern778::kMaxPreviewSessions) {
                error = message;
                return false;
            }
            opt.modern_preview_sessions_given = true;
        } else if (std::strcmp(arg, "--no-net") == 0) {
            opt.net_disabled = true;
        } else if (std::strcmp(arg, "--world-time") == 0) {
            if (i + 1 >= argc) { error = "--world-time 需要 0..23999"; return false; }
            const long v = std::strtol(argv[++i], nullptr, 10);
            if (v < 0 || v > 23999) { error = "--world-time 超出范围 (0..23999)"; return false; }
            opt.world_time = static_cast<int>(v);
        } else if (std::strcmp(arg, "--motd") == 0) {
            if (i + 1 >= argc) { error = "--motd 需要文本"; return false; }
            opt.motd = argv[++i];
            opt.motd_given = true;
        } else if (std::strcmp(arg, "--bind-ip") == 0) {
            if (i + 1 >= argc) { error = "--bind-ip 需要地址"; return false; }
            opt.bind_ip = argv[++i];
            opt.bind_ip_given = true;
        } else if (std::strcmp(arg, "--mc-version") == 0) {
            if (i + 1 >= argc) { error = "--mc-version 需要版本号"; return false; }
            opt.mc_version = argv[++i];
        } else if (std::strcmp(arg, "--api-version") == 0) {
            if (i + 1 >= argc) { error = "--api-version 需要版本号"; return false; }
            opt.api_version = argv[++i];
        } else if (std::strcmp(arg, "--max-players") == 0) {
            if (i + 1 >= argc) { error = "--max-players 需要数量"; return false; }
            const long v = std::strtol(argv[++i], nullptr, 10);
            if (v < 0 || v > 1000000) { error = "--max-players 超出范围 (0..1000000)"; return false; }
            opt.max_players = static_cast<int>(v);
            opt.max_players_given = true;
        } else if (std::strcmp(arg, "--server-properties") == 0) {
            if (i + 1 >= argc) { error = "--server-properties 需要文件路径"; return false; }
            opt.server_properties = argv[++i];
        } else if (std::strcmp(arg, "--reg-state") == 0) {
            if (i + 1 >= argc) { error = "--reg-state 需要 stateId"; return false; }
            opt.reg_state_probe = static_cast<int>(std::strtol(argv[++i], nullptr, 10));
        } else if (std::strcmp(arg, "--datapack") == 0) {
            if (i + 1 >= argc) { error = "--datapack 需要世界目录"; return false; }
            opt.datapack_dir = argv[++i];
        } else if (std::strcmp(arg, "--astrium-plugins") == 0) {
            if (i + 1 >= argc) { error = "--astrium-plugins 需要目录"; return false; }
            opt.astrium_plugins_dir = argv[++i];
        } else if (std::strcmp(arg, "--astrium-demo") == 0) {
            opt.astrium_demo = true;
        } else if (std::strcmp(arg, "--astrium-reload") == 0) {
            if (i + 1 >= argc) { error = "--astrium-reload 需要插件 id"; return false; }
            opt.astrium_reload = argv[++i];
        } else if (std::strcmp(arg, "--astrium-bench") == 0) {
            // 可选迭代数：不写 = 2000000；写了必须是正整数
            opt.astrium_bench = 2000000u;
            if (i + 1 < argc && std::isdigit(static_cast<unsigned char>(argv[i + 1][0])) != 0) {
                const long v = std::strtol(argv[++i], nullptr, 10);
                if (v <= 0 || v > 100000000L) {
                    error = "--astrium-bench 迭代数超出范围 (1..100000000)";
                    return false;
                }
                opt.astrium_bench = static_cast<unsigned>(v);
            }
        } else if (std::strcmp(arg, "--plugins") == 0) {
            if (i + 1 >= argc) { error = "--plugins 需要目录"; return false; }
            opt.plugins_dir = argv[++i];
        } else if (std::strcmp(arg, "--mods") == 0) {
            if (i + 1 >= argc) { error = "--mods 需要目录"; return false; }
            opt.mods_dir = argv[++i];
        } else if (std::strcmp(arg, "--capabilities") == 0) {
            opt.capabilities_report = true;
        } else if (std::strcmp(arg, "--probe") == 0) {
            // 额外 [perf] 相位计时诊断（只新增行；默认 43 行输出不变）
            opt.probe = true;
        } else if (std::strcmp(arg, "--no-probe") == 0) {
            // 生产裁剪：跳过诊断探针/基准（门禁脚本不使用本开关）
            opt.no_probe = true;
        } else if (std::strcmp(arg, "--bench-rounds") == 0) {
            if (i + 1 >= argc) { error = "--bench-rounds 需要整数"; return false; }
            opt.bench_rounds = static_cast<unsigned>(std::strtoul(argv[++i], nullptr, 10));
            if (opt.bench_rounds == 0) { opt.bench_rounds = 1; }
        } else if (std::strcmp(arg, "--shm-report") == 0) {
            opt.shm_report = true;
        } else if (std::strcmp(arg, "--players") == 0) {
            if (i + 1 >= argc) { error = "--players 需要整数"; return false; }
            opt.players_hint = static_cast<unsigned>(std::strtoul(argv[++i], nullptr, 10));
        } else if (std::strcmp(arg, "--shm-max-mb") == 0) {
            if (i + 1 >= argc) { error = "--shm-max-mb 需要整数"; return false; }
            opt.shm_max_mb = static_cast<unsigned>(std::strtoul(argv[++i], nullptr, 10));
        } else if (std::strcmp(arg, "--threads") == 0) {
            if (i + 1 >= argc) {
                error = "--threads 需要数字";
                return false;
            }
            const long v = std::strtol(argv[++i], nullptr, 10);
            if (v < 1 || v > 1024) {
                error = "--threads 超出范围 (1..1024)";
                return false;
            }
            opt.threads = static_cast<int>(v);
            opt.threads_given = true;
        } else if (arg[0] != '\0' && std::isdigit(static_cast<unsigned char>(arg[0])) != 0) {
            const long value = std::strtol(arg, nullptr, 10);
            if (value <= 0 || value > 1000000L) {
                error = std::string("tick 数超出范围: ") + arg;
                return false;
            }
            opt.ticks = static_cast<int>(value);
        } else {
            error = std::string("未知参数: ") + arg;
            return false;
        }
    }
    if (opt.legacy_preview_room) {
        opt.legacy_preview_mixed = true;
        if (opt.legacy_preview_sessions == 1) opt.legacy_preview_sessions = 4;
    }
    if (!opt.legacy_preview_build.empty() && opt.legacy_world.empty()) {
        error = "--legacy-preview-build and --legacy-preview-room require --legacy-world";
        return false;
    }
    if ((opt.legacy_preview_sessions != 1 || opt.legacy_protocol == 778) && opt.legacy_preview_build.empty()) {
        error = "--legacy-preview-sessions and --legacy-protocol 778 require --legacy-preview-build";
        return false;
    }
    if (opt.legacy_preview_mixed && opt.legacy_preview_sessions == 1) {
        error = "--legacy-preview-mixed requires --legacy-preview-sessions 2..4";
        return false;
    }
    if (opt.legacy_preview_radius != 1 && opt.legacy_preview_build.empty()) {
        error = "--legacy-preview-radius requires --legacy-preview-build or --legacy-preview-room";
        return false;
    }
    if (opt.legacy_protocol != 0 && opt.legacy_world.empty()) {
        error = "--legacy-protocol requires --legacy-world";
        return false;
    }
    return true;
}

// ---------------------------------------------------------------- 第21轮：原生插件基准
// 不创建 JVM：可选先用 --store-load 装一个真实 store（供 block_get 测量），
// 然后加载 --astrium-plugins 目录下的真实 DLL，跑派发 / 读取微基准。
static int run_astrium_bench(const Options& opt) {
    mc_chunk_store* bench_store = nullptr;
    if (!opt.store_load.empty()) {
        bench_store = mc_store_create();
        if (bench_store == nullptr) {
            std::fprintf(stderr, "[astrium-bench] store 创建失败\n");
            return 1;
        }
        mc_store_stats stats{};
        const int area = opt.store_area > 0 ? opt.store_area : 4;
        const int rc = mc_store_load_region(bench_store, opt.store_load.c_str(),
                                            0, 0, area, area, &stats);
        if (rc != 0) {
            std::fprintf(stderr, "[astrium-bench] store 装载失败: %s\n",
                         stats.error[0] ? stats.error : "unknown");
            mc_store_destroy(bench_store);
            return 8;
        }
        mc_store_set_current(bench_store);
        std::printf("[astrium-bench] store chunks=%llu\n",
                    static_cast<unsigned long long>(stats.chunks_loaded));
        std::fflush(stdout);
    }
    if (opt.astrium_plugins_dir.empty()) {
        std::fprintf(stderr, "[astrium-bench] 需要 --astrium-plugins <dir>\n");
        if (bench_store != nullptr) { mc_store_destroy(bench_store); }
        return 1;
    }
    if (astrium_host_init(nullptr, bench_store, opt.astrium_plugins_dir.c_str()) != 0) {
        std::fprintf(stderr, "[astrium-bench] 加载器初始化失败: %s\n", astrium_host_last_error());
        if (bench_store != nullptr) { mc_store_destroy(bench_store); }
        return 19;
    }
    (void) astrium_host_load_all();
    const int bench_rc = astrium_bench_run(opt.astrium_bench);
    astrium_host_shutdown();
    if (bench_store != nullptr) { mc_store_destroy(bench_store); }
    return bench_rc == 0 ? 0 : 20;
}

// ---------------------------------------------------------------- 第21轮：端到端演示
// 真实 store 写入 -> commit 产生 EV_BLOCK2 -> 事件泵翻译 -> 原生插件派发 ->
// 插件可取消 -> 宿主回滚。每一步都用真实数据（不是假事件）。
static void run_astrium_demo(mc_chunk_store* st) {
    if (st == nullptr) {
        std::printf("[astrium-demo] skipped: 需要 --store-attach/--store-load 提供 store\n");
        std::fflush(stdout);
        return;
    }
    struct Coord { int x, y, z; };
    const Coord coords[4] = {{1, -60, 1}, {2, -60, 2}, {3, -60, 3}, {4, -60, 4}};
    // 1) 先放已知非空气方块（state=10 dirt），让"破块被取消"可辨认
    for (const Coord& c : coords) {
        (void) mc_store_set(st, c.x, c.y, c.z, 10u);
    }
    const int placed = mc_store_commit(st);
    const int pumped_seed = astrium_host_pump_block_events();
    std::printf("[astrium-demo] seed place=%d pumped=%d\n", placed, pumped_seed);
    // 2) 破块（写 air=0）-> 派发 BLOCK_BREAK（插件可取消）
    for (const Coord& c : coords) {
        (void) mc_store_set(st, c.x, c.y, c.z, 0u);
    }
    const int broken = mc_store_commit(st);
    const int dispatched = astrium_host_pump_block_events();
    std::printf("[astrium-demo] break=%d dispatched=%d\n", broken, dispatched);
    // 3) 读回：10 = 被取消并回滚；0 = 破块生效
    int cancelled = 0;
    int applied = 0;
    for (const Coord& c : coords) {
        const unsigned back = mc_store_get(st, c.x, c.y, c.z);
        const char* note = (back == 10u) ? "(cancelled->reverted)"
                                          : (back == 0u ? "(applied)" : "(unexpected)");
        if (back == 10u) { ++cancelled; } else if (back == 0u) { ++applied; }
        std::printf("[astrium-demo] readback x=%d y=%d z=%d state=%u %s\n",
                    c.x, c.y, c.z, back, note);
    }
    std::printf("[astrium-demo] cancelled=%d applied=%d\n", cancelled, applied);
    std::fflush(stdout);
}

// 兼容层能力请求解析：--mods / MCCHAJIAN_MODS_DIR / MCCHAJIAN_SHADOW_CLASSES。
CapabilityRequests resolve_capability_requests(const Options& opt) {
    CapabilityRequests caps;
    caps.mods = !opt.mods_dir.empty() || env_nonempty("MCCHAJIAN_MODS_DIR");
    caps.shadow = caps.mods || env_nonempty("MCCHAJIAN_SHADOW_CLASSES");
    caps.use_asm = caps.mods;
    return caps;
}

// ===========================================================================
//  P1-13：方块刻引擎 + 光照随方块变更传播（宿主侧接线 / 观察者 / 诊断探针）
//
//  接线点：
//    · main() 在 store 装载、JVM 启动之后调用 host_world_tick_wiring_init()；
//    · tick 循环（主循环与 hold 循环）每 tick 调 host_blockupdates_tick() 之后
//      调 host_light_flush()；
//    · 默认（无 --store-attach）完全不初始化引擎 -> 默认输出逐字不变。
//
//  诊断开关（默认全关 -> 0 新增输出）：
//    MCCHAJIAN_BLOCKUPDATES_PROFILE=1 -> 每 tick 一行
//        [blockupdates] tick=.. active=.. applied=.. pending=.. ...
//    MCCHAJIAN_LIGHTPROP_PROFILE=1    -> 有变更时一行 [lightprop] ...
//    MCCHAJIAN_WORLD_TICK_PROBE=1     -> 启动时打印 [worldtick-probe] 行
//        （增量光照 vs 全量逐格一致性、单方块变更 µs、方块刻 100/1000 活跃 µs、
//          立地火把失去支撑掉落 applied>0 的真实规则演示）
// ===========================================================================
struct HostWorldTickWiring {
    struct mc_chunk_store* store = nullptr;
    bool engine_ready = false;
    bool dedup_wire = false;
    bool engine_diag = false; // MCCHAJIAN_BLOCKUPDATES_PROFILE
    bool light_diag = false;  // MCCHAJIAN_LIGHTPROP_PROFILE
};

HostWorldTickWiring g_tick_wiring;

bool host_env_on(const char* name) {
    const char* value = std::getenv(name);
    return value != nullptr && value[0] != '\0' && std::strcmp(value, "0") != 0;
}

struct HoldTickSample {
    std::uint64_t tick;
    std::int64_t start_ns;
    std::int64_t deadline_ns;
    std::int64_t work_ns;
};

// 仅显式请求时分配；与整 tick 样本按同一下标记录，退出循环后统一写盘。
struct HoldPhases {
    std::int64_t store, blocks, flush, plugins, java, net;
};

void write_hold_tick_samples(const char* path, const HoldTickSample* samples, std::size_t size,
                             const HoldPhases* phases) {
    std::FILE* file = std::fopen(path, "w");
    if (file == nullptr) {
        std::fprintf(stderr, "[tick-samples] cannot open %s\n", path);
        return;
    }
    std::fputs("tick,start_ns,deadline_ns,work_ns", file);
    if (phases) std::fputs(",store_ns,blocks_ns,flush_ns,plugins_ns,java_ns,net_ns,tail_ns", file);
    std::fputc('\n', file);
    for (std::size_t i = 0; i < size; ++i) {
        const auto& sample = samples[i];
        std::fprintf(file, "%llu,%lld,%lld,%lld",
                     static_cast<unsigned long long>(sample.tick),
                     static_cast<long long>(sample.start_ns),
                     static_cast<long long>(sample.deadline_ns),
                     static_cast<long long>(sample.work_ns));
        if (phases) {
            const auto& p = phases[i];
            const auto tail = sample.work_ns - p.store - p.blocks - p.flush - p.plugins - p.java - p.net;
            for (auto ns : {p.store, p.blocks, p.flush, p.plugins, p.java, p.net, tail}) {
                std::fprintf(file, ",%lld", static_cast<long long>(ns));
            }
        }
        std::fputc('\n', file);
    }
    if (std::fclose(file) != 0) {
        std::fprintf(stderr, "[tick-samples] write failed for %s\n", path);
    }
}

// ---------------------------------------------------------------------------
//  P0 持久化：脏区块登记的成本基准（env 门控；默认 0 输出、0 调用）
//
//  写路径每个方块写成功后调用 1 次 mc_world_dirty_mark_block（O(1) mutex+set
//  insert，不写盘）。这里直接量化它：热态（同一区块反复 mark，set 命中）与
//  冷态（2048 个不同区块）各 1e6 次，打印 ns/op —— 用于证明"落盘必须批量/异步"
//  约束下，登记本身对放块热路径的影响在噪声级。
// ---------------------------------------------------------------------------
void run_dirty_mark_bench() {
    if (!host_env_on("MCCHAJIAN_DIRTY_MARK_BENCH")) {
        return;
    }
    constexpr int kOps = 1000000;
    auto t0 = std::chrono::steady_clock::now();
    for (int i = 0; i < kOps; ++i) {
        (void)mc_world_dirty_mark_block(9, -59, 8);  // 同一区块：重复 mark
    }
    auto t1 = std::chrono::steady_clock::now();
    const double hot_ns =
        std::chrono::duration<double, std::nano>(t1 - t0).count() / kOps;
    (void)mc_world_dirty_clear();
    auto t2 = std::chrono::steady_clock::now();
    for (int i = 0; i < kOps; ++i) {
        (void)mc_world_dirty_mark_block((i & 2047) << 4, 0, ((i >> 11) & 2047) << 4);
    }
    auto t3 = std::chrono::steady_clock::now();
    const double cold_ns =
        std::chrono::duration<double, std::nano>(t3 - t2).count() / kOps;
    std::printf("[worldsave] dirty_mark_bench hot_ns_per_op=%.1f cold_ns_per_op=%.1f "
                "ops=%d dirty=%llu\n", hot_ns, cold_ns, kOps,
                static_cast<unsigned long long>(mc_world_dirty_count()));
    (void)mc_world_dirty_clear();
    std::fflush(stdout);
}

// ---------------------------------------------------------------------------
//  F-2：tick 线程异常护栏（审计 build/tmp/a2-guard/REPORT.md §2 F-2）
//
//  tick 循环（主循环 + 20 TPS hold 循环）内的任何 C++ 异常原先会一路穿出 main()
//  -> std::terminate（清理路径全不执行、玩家断线状态丢失）。与连接线程的
//  acceptor.cpp 双层护栏保持对称：捕获 -> 明确日志（含 what）+ 计数 -> 继续下一 tick；
//  连续 N 次（默认 100，MCCHAJIAN_TICK_EXCEPTION_LIMIT）则明确降级 -> 停机并照常走
//  既有统一清理路径（先停网络 -> 关引擎/插件/JVM -> destroy bridge）。
//
//  不吞异常：每次异常都写 stderr（`[tick-guard] Exception in ...`），并累计
//  total/consecutive；成功 tick 把 consecutive 归零。
//  零成本：正常路径只有 try 边界（MSVC x64 零成本异常模型不产生运行时指令，仅展开
//  表信息；见 build/tmp/tick-guard/perf_zero_cost 的独立 MSVC A/B）。
//
//  测试注入：MCCHAJIAN_TEST_INJECT_TICK_EXCEPTION=<n>
//    n=1      tick 3 抛一次（验证"捕获 + tick 继续 + 进程存活/正常退出"）
//    n=N      从 tick 3 起连续 N 个 tick 抛异常（n >= 阈值触发降级停机）
//    n=always 等价于极大值（连续注入 -> 必然降级）
//    默认 0/未设置 = 关闭（零日志、零行为差异）。
//  注入点 = tick body 末尾（本 tick 的 begin_tick/onTick/命令消费都已完成），
//  因此单次注入不改变 events_pushed/commands_drained 预算（默认 43 行输出不变）。
// ---------------------------------------------------------------------------
struct TickExceptionGuard {
    std::uint64_t total = 0;        // 累计异常次数
    std::uint64_t consecutive = 0;  // 连续异常次数（成功 tick 归零）
    std::uint64_t limit = 100;      // 连续异常降级阈值
    std::uint64_t injected = 0;     // 已注入次数
    std::uint64_t inject_limit = 0; // 0 = 关闭测试注入
    bool degraded = false;
};

TickExceptionGuard g_tick_guard;

void tick_guard_init() {
    if (env_nonempty("MCCHAJIAN_TICK_EXCEPTION_LIMIT")) {
        const unsigned long long parsed =
            std::strtoull(std::getenv("MCCHAJIAN_TICK_EXCEPTION_LIMIT"), nullptr, 10);
        if (parsed > 0) {
            g_tick_guard.limit = parsed;
        }
    }
    const char* inject = std::getenv("MCCHAJIAN_TEST_INJECT_TICK_EXCEPTION");
    if (inject != nullptr && inject[0] != '\0' && std::strcmp(inject, "0") != 0) {
        if (std::strcmp(inject, "always") == 0) {
            g_tick_guard.inject_limit = ~std::uint64_t{0};
        } else {
            g_tick_guard.inject_limit = std::strtoull(inject, nullptr, 10);
        }
    }
}

// 注入判断（仅测试路径；默认短路）。
bool tick_test_exception_injected(std::uint64_t tick_index) {
    if (g_tick_guard.inject_limit == 0 || tick_index < 3) {
        return false;
    }
    if (g_tick_guard.injected >= g_tick_guard.inject_limit) {
        return false;
    }
    ++g_tick_guard.injected;
    return true;
}

void tick_guard_maybe_inject(std::uint64_t tick_index) {
    if (!tick_test_exception_injected(tick_index)) {
        return;
    }
    throw std::runtime_error(
        "TEST INJECTION MCCHAJIAN_TEST_INJECT_TICK_EXCEPTION: forced C++ exception in tick "
        "loop (guard keeps the host alive and continues ticking)");
}

void tick_guard_record(const char* loop_name, std::uint64_t tick_index, const char* what) {
    ++g_tick_guard.total;
    ++g_tick_guard.consecutive;
    std::fprintf(stderr,
                 "[tick-guard] Exception in %s tick=%llu consecutive=%llu total=%llu: %s\n",
                 loop_name ? loop_name : "(unknown)",
                 static_cast<unsigned long long>(tick_index),
                 static_cast<unsigned long long>(g_tick_guard.consecutive),
                 static_cast<unsigned long long>(g_tick_guard.total),
                 (what != nullptr) ? what : "(null)");
    if (!g_tick_guard.degraded && g_tick_guard.consecutive >= g_tick_guard.limit) {
        g_tick_guard.degraded = true;
        std::fprintf(stderr,
                     "[tick-guard] DEGRADED: %llu consecutive tick exceptions (total=%llu) >= "
                     "limit=%llu -> stopping the tick loop and exiting through the normal "
                     "cleanup path (net -> engine -> plugins/JVM -> bridge)\n",
                     static_cast<unsigned long long>(g_tick_guard.consecutive),
                     static_cast<unsigned long long>(g_tick_guard.total),
                     static_cast<unsigned long long>(g_tick_guard.limit));
    }
}

void tick_guard_success() {
    g_tick_guard.consecutive = 0;
}

// 引擎 iface：读/写都走权威 store。
// 写路径 = mc_store_apply_silent（写段 + 只刷该 section 指针槽，**不发 EV_BLOCK2**）：
//   · 方块刻规则（火把掉落 / 红石线 / 红石灯 / 按钮复位）是**世界模拟**，不是玩家
//     破块/放块 —— 经 commit 推 EV_BLOCK2 会让 Java tick 线程对每次红石线衰减变化
//     派发一次假 BlockBreakEvent（既语义错误，也是 15 格传播 × 每秒多次事件洪水的
//     性能灾难）；
//   · 客户端同步由 observer 负责（0x08 Block Update + 光照 dirty -> 0x2C 重发），
//     存档/光照/区块包都直接读 store 段，不依赖事件；
//   · 与网络层 play_store_write_block 用的是同一个"静默写"原语（A-7），行为一致。
uint32_t host_bu_get_state(void* ctx, int x, int y, int z) {
    struct mc_chunk_store* store = static_cast<struct mc_chunk_store*>(ctx);
    return store == nullptr ? 0u : mc_store_get(store, x, y, z);
}

int host_bu_set_state(void* ctx, int x, int y, int z, uint32_t state) {
    struct mc_chunk_store* store = static_cast<struct mc_chunk_store*>(ctx);
    if (store == nullptr) {
        return 0;
    }
    if (mc_store_apply_silent(store, x, y, z, state) == 0) {
        return 0;
    }
    // P0 持久化接线：方块刻引擎写成功 -> 登记脏区块（O(1)、不写盘）。
    (void)mc_world_dirty_mark_block(x, y, z);
    return mc_store_get(store, x, y, z) == state ? 1 : 0;
}

// 引擎 observer：只对"真的写入成功"（old != new）的条目做客户端同步。
void host_bu_observer(void* obs_ctx, int x, int y, int z, uint32_t old_state,
                      uint32_t new_state) {
    (void)obs_ctx;
    if (old_state == new_state) {
        return; // recheck 通知：世界没变
    }
    if (g_tick_wiring.store == nullptr) {
        return;
    }
    // Redstone placement/QC/cache notifications for engine writes (wire/lamp/torch/
    // repeater/comparator/observer/piston rules write through this observer).
    mc_redstone_on_world_change(x, y, z, old_state, new_state);
    mc::net::play_broadcast_block_update(x, y, z, new_state);       // 0x08
    if (g_tick_wiring.dedup_wire) {
        static const int wire = mc_reg_find_block("redstone_wire");
        static const int lamp = mc_reg_find_block("redstone_lamp");
        const auto block = mc_reg_block_of_state(old_state);
        if (((wire >= 0 && block == static_cast<uint32_t>(wire)) ||
             (lamp >= 0 && block == static_cast<uint32_t>(lamp))) &&
            mc_reg_block_of_state(new_state) == block) {
            mc::net::play_light_mark_engine_redstone(x, y, z, old_state, new_state);
            return;
        }
    }
    mc::net::play_light_mark_change(x, y, z, old_state, new_state);
}

uint32_t host_blockupdates_tick(std::uint64_t tick_index) {
    HostWorldTickWiring& w = g_tick_wiring;
    if (!w.engine_ready || w.store == nullptr) {
        return 0u;
    }
    // G2：按钮交互由连接线程登记、tick 线程泵入（排 "当前 tick + 20" 的绝对复位刻）。
    // 必须每 tick 调用（与引擎队列是否为空无关），否则按下后无 tick 可排刻。
    mc_redstone_tick_pump(tick_index);
    // 世界模拟：随机刻采样 + 排程（水/重力/作物/树苗/树叶/火）；无待处理时低成本。
    mc_worldplay_tick(tick_index, w.store);
    mc_world_update_stats before{};
    mc_world_updates_stats(&before);
    if (before.pending == 0u) {
        return 0u; // 只对"有 dirty 条目"的 tick 工作（无待更新 = 0 成本）
    }
    mc_world_iface iface{};
    iface.ctx = w.store;
    iface.get_state = &host_bu_get_state;
    iface.set_state = &host_bu_set_state;
    const uint32_t applied =
        mc_world_updates_tick(tick_index, &iface, &host_bu_observer, nullptr);
    if (w.engine_diag) {
        mc_world_update_stats after{};
        mc_world_updates_stats(&after);
        std::fprintf(stderr,
                     "[blockupdates] tick=%llu active=%u applied=%u pending=%u "
                     "notified=%llu scheduled=%llu dropped=%llu\n",
                     static_cast<unsigned long long>(tick_index), before.pending,
                     applied, after.pending,
                     static_cast<unsigned long long>(after.notified),
                     static_cast<unsigned long long>(after.scheduled),
                     static_cast<unsigned long long>(after.dropped));
    }
    return applied;
}

void host_light_flush(std::uint64_t tick_index) {
    mc::net::play_light_flush(g_tick_wiring.store, tick_index, g_tick_wiring.light_diag);
}

int host_world_tick_wiring_init(struct mc_chunk_store* store) {
    g_tick_wiring = HostWorldTickWiring{};
    g_tick_wiring.store = store;
    g_tick_wiring.engine_diag = host_env_on("MCCHAJIAN_BLOCKUPDATES_PROFILE");
    g_tick_wiring.light_diag = host_env_on("MCCHAJIAN_LIGHTPROP_PROFILE");
    if (store == nullptr) {
        return 0; // 默认无 store：不初始化引擎，0 输出差异
    }
    if (mc_world_updates_init(65536u) != 0) {
        std::fprintf(stderr, "[host] blockupdates init failed (capacity/oom)\n");
        return -1;
    }
    const bool rule_ok = mc_world_updates_install_torch_support_rule(store) == 0;
    if (!rule_ok) {
        // 注册表没有 torch：引擎仍可接线（只做 recheck、不写世界），明确报告。
        std::fprintf(stderr,
                     "[host] blockupdates: torch support rule unavailable "
                     "(registry missing) -> neighbor updates do not write\n");
    } else {
        // 清掉启动期可能滞留的条目（store 装载/测试写入不参与 tick 循环语义）。
        mc_world_updates_shutdown();
        if (mc_world_updates_init(65536u) != 0 ||
            mc_world_updates_install_torch_support_rule(store) != 0) {
            g_tick_wiring.engine_ready = false;
            return -1;
        }
    }
    g_tick_wiring.engine_ready = true;
    // G2：最小可用红石体系（多规则表：红石线传播 / 红石灯 / 按钮复位 + 交互泵）。
    // 安装在"最终一次 init"之后：上面的 shutdown/init 会清空规则表，顺序不能反。
    // 安装失败（注册表缺元件 / state 映射自检不过）时**不装半套假规则**：引擎仍按
    // 火把支撑规则运行，错误以 stderr 明确报告（默认路径无此输出）。
    if (mc_redstone_install(store) != 0) {
        std::fprintf(stderr,
                     "[host] redstone: install failed (registry missing component or "
                     "state mapping selftest) -> redstone rules NOT installed\n");
    } else if (rule_ok && astrium::lite::enabled()) {
        // 独立实验开关，默认保留原来的下一 tick 重放。
        const char* value = std::getenv("ASTRIUM_LITE_WIRE_DEDUP");
        if (value && std::strcmp(value, "1") == 0) {
            mc::world::enable_wire_dedup();
            g_tick_wiring.dedup_wire = mc::world::can_skip_wire_replay();
        }
    }
    return 0;
}

void host_world_tick_wiring_shutdown() {
    if (g_tick_wiring.engine_ready) {
        mc_world_updates_shutdown();
    }
    g_tick_wiring.engine_ready = false;
    // 光照缓存（mc_light_domain，约 0.6 MB/区块 × 16 槽）在 tick 线程释放。
    mc::net::play_light_prop_release();
}

// ---- MCCHAJIAN_WORLD_TICK_PROBE：启动期自检（默认关闭、零输出）----
void run_world_tick_probe(struct mc_chunk_store* store) {
    if (store == nullptr) {
        std::fprintf(stderr, "[worldtick-probe] skipped: no store attached\n");
        return;
    }
    constexpr int kCx = 3; // fixture 里带 block light 数据的区块（见 light.cpp 实测注释）
    constexpr int kCz = 2;
    if (mc_store_has_chunk(store, kCx, kCz) == 0) {
        std::fprintf(stderr, "[worldtick-probe] skipped: chunk (%d,%d) not loaded\n", kCx,
                     kCz);
        return;
    }
    mc_light_domain* dom = mc_light_domain_create();
    if (dom == nullptr) {
        std::fprintf(stderr, "[worldtick-probe] light domain create failed\n");
        return;
    }
    const auto now = [] { return std::chrono::steady_clock::now(); };
    auto ms_since = [](const std::chrono::steady_clock::time_point& t0) {
        return std::chrono::duration<double, std::milli>(std::chrono::steady_clock::now() -
                                                         t0).count();
    };

    // 1) 全量 build（域缓存冷启动成本）
    const auto b0 = now();
    const int brc = mc_light_domain_build(dom, store, kCx, kCz);
    std::printf("[worldtick-probe] light full_build chunk=(%d,%d) rc=%d ms=%.3f\n", kCx,
                kCz, brc, ms_since(b0));
    if (brc != MC_LIGHT_OK) {
        mc_light_domain_destroy(dom);
        return;
    }

    // 2) 单方块变更：增量 vs 全量逐格一致性（放石头 -> 校验 -> 破掉 -> 校验）
    const int32_t stone_block = mc_reg_find_block("stone");
    const uint32_t stone_state =
        (stone_block >= 0)
            ? mc_reg_block_default_state(static_cast<std::uint32_t>(stone_block))
            : 0u;
    const int32_t torch_block = mc_reg_find_block("torch");
    const uint32_t torch_state =
        (torch_block >= 0)
            ? mc_reg_block_default_state(static_cast<std::uint32_t>(torch_block))
            : 0u;
    const int px = kCx * 16 + 8;
    const int pz = kCz * 16 + 8;
    // 取"地表上方一格"作为典型放块位置（阴影柱只延伸本格；顶层空中放块会把整列
    // 阳光挖掉 -> 全高窗口，属于罕见的慢路径，不作为 50 µs 基线场景）。
    int gy = MC_LIGHT_MIN_Y;
    for (int yy = MC_LIGHT_MIN_Y; yy <= MC_LIGHT_MAX_Y; ++yy) {
        if (mc_store_get(store, px, yy, pz) != 0u) {
            gy = yy;
        }
    }
    const int py = (gy >= MC_LIGHT_MIN_Y && gy + 1 <= MC_LIGHT_MAX_Y) ? gy + 1
                                                                     : MC_LIGHT_MAX_Y;
    if (stone_state != 0u) {
        uint32_t old_state = mc_store_get(store, px, py, pz);
        if (mc_store_set(store, px, py, pz, stone_state) != 0) {
            (void)mc_store_commit(store);
        }
        uint64_t inc_ns = 0;
        const int arc = mc_light_domain_apply_change(dom, store, px, py, pz, old_state,
                                                     stone_state, &inc_ns);
        uint64_t sky_diff = 0;
        uint64_t block_diff = 0;
        int fx = 0, fy = 0, fz = 0, fa = 0, fb = 0;
        const int vrc = mc_light_domain_verify(dom, store, &sky_diff, &block_diff, &fx, &fy,
                                               &fz, &fa, &fb);
        std::printf(
            "[worldtick-probe] light incremental place stone at (%d,%d,%d): rc=%d "
            "apply_us=%.2f verify=%d sky_diff=%llu block_diff=%llu"
            " (first_diff=%d,%d,%d %d->%d)\n",
            px, py, pz, arc, static_cast<double>(inc_ns) / 1000.0, vrc,
            static_cast<unsigned long long>(sky_diff),
            static_cast<unsigned long long>(block_diff), fx, fy, fz, fa, fb);
        // 复原：写回原 state + 增量重算 + 再校验
        if (mc_store_set(store, px, py, pz, old_state) != 0) {
            (void)mc_store_commit(store);
        }
        const int rrc = mc_light_domain_apply_change(dom, store, px, py, pz, stone_state,
                                                     old_state, &inc_ns);
        sky_diff = block_diff = 0;
        const int vrc2 = mc_light_domain_verify(dom, store, &sky_diff, &block_diff, &fx, &fy,
                                                &fz, &fa, &fb);
        std::printf(
            "[worldtick-probe] light incremental revert at (%d,%d,%d): rc=%d "
            "apply_us=%.2f verify=%d sky_diff=%llu block_diff=%llu\n",
            px, py, pz, rrc, static_cast<double>(inc_ns) / 1000.0, vrc2,
            static_cast<unsigned long long>(sky_diff),
            static_cast<unsigned long long>(block_diff));
        mc::net::play_light_cache_invalidate(); // 探测写过的世界：缓存作废
    }

    // 2b) 火把（方块光 emission 14 增/减）、空中高放（长阳光阴影柱）、区块边界列：
    //     每个场景都做"增量 vs 全量逐格一致"校验 + 复原。
    {
        auto probe_change = [&](const char* tag, int vx, int vy, int vz,
                                std::uint32_t to_state) {
            const std::uint32_t from = mc_store_get(store, vx, vy, vz);
            if (from == to_state) {
                std::printf("[worldtick-probe] light incremental %s skipped: no change\n",
                            tag);
                return;
            }
            (void)mc_store_set(store, vx, vy, vz, to_state);
            (void)mc_store_commit(store);
            std::uint64_t ns = 0;
            const int rc =
                mc_light_domain_apply_change(dom, store, vx, vy, vz, from, to_state, &ns);
            std::uint64_t sd = 0;
            std::uint64_t bd = 0;
            int fx = 0, fy = 0, fz = 0, fa = 0, fb = 0;
            const int vr = mc_light_domain_verify(dom, store, &sd, &bd, &fx, &fy, &fz, &fa,
                                                  &fb);
            std::printf(
                "[worldtick-probe] light incremental %s at (%d,%d,%d) state=%u->%u: rc=%d "
                "apply_us=%.2f verify=%d sky_diff=%llu block_diff=%llu\n",
                tag, vx, vy, vz, from, to_state, rc, static_cast<double>(ns) / 1000.0, vr,
                static_cast<unsigned long long>(sd),
                static_cast<unsigned long long>(bd));
            (void)mc_store_set(store, vx, vy, vz, from);
            (void)mc_store_commit(store);
            (void)mc_light_domain_apply_change(dom, store, vx, vy, vz, to_state, from, &ns);
            sd = bd = 0;
            const int vr2 = mc_light_domain_verify(dom, store, &sd, &bd, &fx, &fy, &fz, &fa,
                                                   &fb);
            std::printf(
                "[worldtick-probe] light incremental %s revert: rc=0 verify=%d "
                "sky_diff=%llu block_diff=%llu\n",
                tag, vr2, static_cast<unsigned long long>(sd),
                static_cast<unsigned long long>(bd));
            mc::net::play_light_cache_invalidate();
        };
        if (torch_state != 0u) {
            probe_change("place torch (block light)", px, py, pz, torch_state);
            probe_change("break torch (block light)", px, py, pz, 0u);
        }
        if (stone_state != 0u && py + 40 <= MC_LIGHT_MAX_Y) {
            probe_change("place stone mid-air (long sky shadow)", px, py + 40, pz,
                         stone_state);
        }
        if (stone_state != 0u) {
            probe_change("place stone chunk border column", kCx * 16, py, pz, stone_state);
        }
    }

    // 3) 增量重算耗时：200 次放/破（store 不写；域缓存自洽，测纯增量 CPU）
    {
        uint32_t cur = mc_store_get(store, px, py, pz);
        const int iters = 200;
        uint64_t total_ns = 0;
        uint64_t min_ns = UINT64_MAX;
        uint64_t max_ns = 0;
        for (int k = 0; k < iters; ++k) {
            const uint32_t to = (k & 1) ? 0u : stone_state;
            uint64_t ns = 0;
            const std::uint32_t from = cur;
            const int rc = mc_light_domain_apply_change(dom, store, px, py, pz, from, to, &ns);
            if (rc != MC_LIGHT_OK) {
                break;
            }
            cur = to;
            total_ns += ns;
            if (ns < min_ns) min_ns = ns;
            if (ns > max_ns) max_ns = ns;
        }
        std::printf(
            "[worldtick-probe] light incremental perf: iters=%d min_us=%.2f avg_us=%.2f "
            "max_us=%.2f\n",
            iters, static_cast<double>(min_ns) / 1000.0,
            static_cast<double>(total_ns) / static_cast<double>(iters) / 1000.0,
            static_cast<double>(max_ns) / 1000.0);
        // 还原到 store 里的真实状态：若探测期间改过（上面已复原），此处只做域缓存一致性
        uint64_t ns = 0;
        if (cur != mc_store_get(store, px, py, pz)) {
            (void)mc_light_domain_apply_change(dom, store, px, py, pz, cur,
                                               mc_store_get(store, px, py, pz), &ns);
        }
    }
    mc_light_domain_destroy(dom);

    // 4) 方块刻引擎吞吐：100 / 1000 个活跃方块刻（延迟刻最小堆的真实路径）
    {
        std::uint64_t tick_index = 3u;
        for (int count : {100, 1000}) {
            for (int k = 0; k < count; ++k) {
                // y=200 的空中格：邻居全 air -> 规则不写世界，只做 recheck 通知
                const int bx = (k * 3) % 1000;
                const int bz = (k * 5) % 1000;
                (void)mc_world_updates_schedule(bx, 200, bz, 0u, 0u);
            }
            mc_world_update_stats before{};
            mc_world_updates_stats(&before);
            mc_world_iface iface{};
            iface.ctx = g_tick_wiring.store;
            iface.get_state = &host_bu_get_state;
            iface.set_state = &host_bu_set_state;
            const auto t0 = now();
            const uint32_t applied =
                mc_world_updates_tick(tick_index, &iface, &host_bu_observer, nullptr);
            ++tick_index;
            const double us = ms_since(t0) * 1000.0;
            std::printf(
                "[worldtick-probe] blockupdates tick active=%u applied=%u us=%.2f\n",
                before.pending, applied, us);
        }
    }

    // 5) 真实规则演示：在实心地面放置立地火把 -> 打破其支撑方块 -> 引擎把火把变空气
    //    （确定性场景，不依赖 fixture 里是否恰好有火把；applied>0 即规则真的写世界）
    {
        const uint32_t support_old = mc_store_get(store, px, gy, pz);
        if (torch_state != 0u && support_old != 0u && py > MC_LIGHT_MIN_Y) {
            const uint32_t torch_old = mc_store_get(store, px, py, pz);
            // 放火把（store），再破坏下方支撑（store），最后 notify 支撑格 6 邻居。
            (void)mc_store_set(store, px, py, pz, torch_state);
            (void)mc_store_commit(store);
            (void)mc_store_set(store, px, gy, pz, 0u);
            (void)mc_store_commit(store);
            (void)mc_world_updates_notify(px, gy, pz, support_old, 0u);
            mc_world_update_stats before{};
            mc_world_updates_stats(&before);
            mc_world_iface iface{};
            iface.ctx = g_tick_wiring.store;
            iface.get_state = &host_bu_get_state;
            iface.set_state = &host_bu_set_state;
            const auto t0 = now();
            const uint32_t applied =
                mc_world_updates_tick(2u, &iface, &host_bu_observer, nullptr);
            std::printf(
                "[worldtick-probe] torch support demo: torch=(%d,%d,%d) state=%u, "
                "support_broken=(%d,%d,%d) old=%u -> active=%u applied=%u tick_us=%.2f "
                "torch_after=%u (0=air = pop applied)\n",
                px, py, pz, torch_state, px, gy, pz, support_old, before.pending, applied,
                ms_since(t0) * 1000.0, mc_store_get(store, px, py, pz));
            // 复原世界（并把引擎队列/光照缓存清空，避免探测写入影响后续 tick 语义）
            (void)mc_store_set(store, px, py, pz, torch_old);
            (void)mc_store_commit(store);
            (void)mc_store_set(store, px, gy, pz, support_old);
            (void)mc_store_commit(store);
            mc_world_updates_shutdown();
            (void)mc_world_updates_init(65536u);
            (void)mc_world_updates_install_torch_support_rule(store);
            mc::net::play_light_cache_invalidate();
        } else {
            std::printf("[worldtick-probe] torch support demo skipped: registry torch=%d "
                        "support_old=%u py=%d\n",
                        static_cast<int>(torch_block), support_old, py);
        }
    }
    std::fflush(stdout);
}

int run_modern_world(const Options& opt, const mc_serverprops& props) {
    if (opt.modern_world.empty() || opt.modern_registry.empty() || opt.net_disabled ||
        !opt.net_enabled || opt.net_port == 0 || opt.net_port > 65535 || opt.hold_seconds == 0) {
        std::fprintf(stderr, "[778] preview requires --modern-world, --modern-registry, --net-port and --hold-seconds\n");
        return 1;
    }
    if (!opt.legacy_world.empty() || (opt.bind_ip_given && opt.bind_ip != "127.0.0.1") ||
        (props.has_server_ip && props.server_ip[0] != '\0' &&
         std::strcmp(props.server_ip, "127.0.0.1") != 0) ||
        (props.has_online_mode && props.online_mode) ||
        !opt.store_attach.empty() || !opt.store_load.empty() || !opt.load_world.empty() ||
        !opt.region_write_dir.empty() || opt.store_fill || !opt.datapack_dir.empty() ||
        !opt.plugins_dir.empty() || !opt.mods_dir.empty() || !opt.astrium_plugins_dir.empty()) {
        std::fprintf(stderr, "[778] 26.4 preview is a loopback offline listener without plugins or mods\n");
        return 1;
    }
    if (opt.modern_preview_presence && opt.modern_preview_sessions < 2) {
        std::fprintf(stderr, "[778] --modern-preview-presence requires --modern-preview-sessions 2..4\n");
        return 1;
    }
    if ((opt.max_players_given && opt.max_players != opt.modern_preview_sessions) ||
        (!opt.max_players_given && props.has_max_players && props.max_players != opt.modern_preview_sessions)) {
        std::fprintf(stderr, "[778] max-players must match --modern-preview-sessions (default 1)\n");
        return 1;
    }
    std::string why;
    auto preview = mc::net::modern778::load_preview(opt.modern_world, opt.modern_registry, why,
                                                     opt.modern_roam_radius, opt.modern_preview_presence,
                                                     opt.modern_preview_build, opt.modern_preview_263);
    if (!preview) {
        std::fprintf(stderr, "[778] cannot open 26.4 preview: %s\n", why.c_str());
        return 1;
    }
    const auto chunks_bytes = preview->spawn_batch.size();
    const auto cached_chunks = preview->roam_chunks.size();
    const auto retained_bytes = preview->retained_terrain_bytes;
    mc::net::StatusConfig status;
    status.description = opt.motd + (preview->build ? " (26.4 creative preview)" : " (26.4 read-only preview)");
    if (preview->alternate) {
        status.description = opt.motd + (preview->build ? " (26.3/26.4 creative preview, sampled biomes)"
                                                      : " (26.3/26.4 read-only preview, sampled biomes)");
        std::printf("[777] projected 26.4 noise terrain, 26.3 biomes sampled at (2,2,2) per 4x4x4 cube, "
                    "source read-only, chunks=%zu retained_terrain_bytes=%zu\n",
                    preview->alternate->roam_chunks.size(), preview->alternate->retained_terrain_bytes);
    }
    mc::net::Acceptor listener(static_cast<std::uint16_t>(opt.net_port), std::move(preview), std::move(status),
                               opt.modern_preview_sessions);
    if (!listener.start(why)) {
        std::fprintf(stderr, "[778] %s\n", why.c_str());
        return 1;
    }
    if (opt.modern_roam_radius != 0) {
        std::printf("[778] roam cache radius=%d chunks=%zu retained_terrain_bytes=%zu\n",
                    opt.modern_roam_radius, cached_chunks, retained_bytes);
    }
    std::printf("[778] ready 127.0.0.1:%u chunks=%d batch_bytes=%zu world=%s\n",
                opt.net_port, mc::net::modern778::kPreviewChunkCount, chunks_bytes, opt.modern_world.c_str());
    std::this_thread::sleep_for(std::chrono::seconds(opt.hold_seconds));
    listener.stop();
    return 0;
}

int run_legacy_world(const Options& opt, const mc_serverprops& props) {
    if (opt.net_disabled || !opt.net_enabled || opt.net_port == 0 || opt.net_port > 65535 ||
        opt.hold_seconds == 0) {
        std::fprintf(stderr, "[legacy] --legacy-world requires --net-port and --hold-seconds\n");
        return 1;
    }
    if ((opt.bind_ip_given && opt.bind_ip != "127.0.0.1") ||
        (props.has_server_ip && props.server_ip[0] != '\0' &&
         std::strcmp(props.server_ip, "127.0.0.1") != 0) ||
        (props.has_online_mode && props.online_mode) ||
        !opt.store_attach.empty() || !opt.plugins_dir.empty() || !opt.mods_dir.empty() ||
        !opt.astrium_plugins_dir.empty() || (opt.max_players_given && opt.max_players != 1) ||
        (props.has_max_players && props.max_players != 1 && !opt.max_players_given)) {
        std::fprintf(stderr, "[legacy] preview requires loopback, offline mode and max-players=1; use preview options for capacity\n");
        return 1;
    }
    mc::net::legacy340::SessionConfig config;
    config.world_directory = opt.legacy_world;
    config.build_directory = opt.legacy_preview_build;
    config.max_sessions = static_cast<std::uint8_t>(opt.legacy_preview_sessions);
    config.mixed = opt.legacy_preview_mixed;
    config.show_players = opt.legacy_preview_room;
    config.build_radius = opt.legacy_preview_radius;
    if (opt.legacy_protocol != 0) config.protocol = opt.legacy_protocol;
    if (const char* value = mc_serverprops_get(&props, "legacy-preview-cache-mib")) {
        const auto* end = value + std::strlen(value);
        const auto parsed = std::from_chars(value, end, config.cache_mib);
        if (parsed.ec != std::errc{} || parsed.ptr != end || config.cache_mib > 32) {
            std::fprintf(stderr, "[legacy] legacy-preview-cache-mib requires 0..32\n");
            return 1;
        }
    }
    if (props.has_view_distance) config.view_distance = props.view_distance;
    std::int32_t threshold = -1;  // Uncompressed unless explicitly configured for this preview.
    if (const char* value = mc_serverprops_get(&props, "network-compression-threshold")) {
        const auto* end = value + std::strlen(value);
        const auto parsed = std::from_chars(value, end, threshold);
        if (parsed.ec != std::errc{} || parsed.ptr != end || threshold < -1 ||
            threshold > static_cast<std::int32_t>(mc::net::kMaxPacketLength)) {
            std::fprintf(stderr, "[legacy] network-compression-threshold requires -1..%zu\n",
                         mc::net::kMaxPacketLength);
            return 1;
        }
    }
    std::string why;
    const auto world = mc::net::legacy340::open_world(config, why);
    if (!world) {
        std::fprintf(stderr, "[legacy] cannot open 1.12.2 world: %s\n", why.c_str());
        return 1;
    }
    mc::net::StatusConfig status;
    status.description = opt.motd + (config.build_directory.empty()
        ? " (1.12.2 read-only preview)" : " (1.12.2 creative preview)");
    status.max_players = config.max_sessions;
    mc::net::Acceptor listener(static_cast<std::uint16_t>(opt.net_port), world, std::move(status), threshold);
    if (!listener.start(why)) {
        std::fprintf(stderr, "[legacy] %s\n", why.c_str());
        return 1;
    }
    std::printf("[legacy] ready 127.0.0.1:%u world=%s protocol=%d\n",
                opt.net_port, opt.legacy_world.c_str(), config.protocol);
    std::this_thread::sleep_for(std::chrono::seconds(opt.hold_seconds));
    listener.stop();
    const auto stats = mc::net::legacy340::world_cache_stats(*world);
    std::printf("[legacy] cache budget=%zu bytes=%zu entries=%zu hits=%llu misses=%llu stale=%llu evicted=%llu\n",
                stats.limit, stats.bytes, stats.entries, static_cast<unsigned long long>(stats.hits),
                static_cast<unsigned long long>(stats.misses), static_cast<unsigned long long>(stats.stale),
                static_cast<unsigned long long>(stats.evicted));
    return 0;
}

} // namespace

// 第 35 轮：mobs.dat 世界根目录 —— 由 region 目录（<world>/region）取父目录；
// 来源优先级：已挂载 store 的源目录 -> --store-attach -> --load-world -> --region-write-dir。
static std::string mobs_world_dir_for(const Options& opt, const mc_chunk_store* store) {
    std::string region;
    if (store != nullptr) {
        const char* src = mc_store_source_dir(store);
        if (src != nullptr && src[0] != '\0') region = src;
    }
    if (region.empty()) region = opt.store_attach;
    if (region.empty()) region = opt.load_world;
    if (region.empty()) region = opt.region_write_dir;
    while (region.size() > 1u && (region.back() == '/' || region.back() == '\\')) {
        region.pop_back();
    }
    const std::size_t slash = region.find_last_of("/\\");
    if (slash == std::string::npos) return std::string();
    return region.substr(0, slash);
}

// round 145：把 level.dat 的 game_rules 应用到运行期子系统（启动加载；缺失项不覆盖）。
// 幂等：可在 worldtime 初始化后先应用一次（天气循环等），并在 mobs/worldplay 初始化
// （会重置各自默认值）之后再应用一次。
static void apply_level_gamerules(const mc_leveldat& ld, mc_worldtime* wt, int fire_radius) {
    if (ld.has_pvp) {
        mc_acceptor_set_pvp(ld.pvp);
    }
    if (ld.has_do_tile_drops) {
        mc_acceptor_set_do_tile_drops(ld.do_tile_drops);
    }
    if (ld.has_do_mob_loot) {
        mc_mobs_set_loot_enabled(ld.do_mob_loot);
    }
    if (ld.has_do_mob_spawning) {
        mc_mobs_set_natural_spawning(ld.do_mob_spawning);
    }
    if (ld.has_random_tick_speed && ld.random_tick_speed >= 0 &&
        ld.random_tick_speed <= 4096) {
        (void)mc_worldplay_set_random_tick_speed(ld.random_tick_speed);
    }
    if (ld.has_do_fire_tick) {
        (void)mc_worldplay_set_fire_spread_radius(fire_radius);
    }
    if (ld.has_do_weather_cycle && wt != nullptr) {
        mc_worldtime_set_weather_cycle(wt, ld.do_weather_cycle);
    }
    if (ld.has_keep_inventory) {
        mc_acceptor_set_keep_inventory(ld.keep_inventory);
    }
    if (ld.has_immediate_respawn) {
        mc_acceptor_set_immediate_respawn(ld.immediate_respawn);
    }
    if (ld.has_max_block_modifications) {
        mc_acceptor_set_max_block_modifications(ld.max_block_modifications);
    }
}

int main(int argc, char** argv) {
    mc::dragon_egg::reset();

    // ---- 品牌横幅（第 17 轮：项目正式命名为 AstriumCore）--------------------
    // 唯一前缀 [astrium]，不与任何门禁断言行冲突；内部标识（mcchajian 包 /
    // MCCHAJIAN_* 环境变量 / mc_jni_* ABI 符号）保持不变（契约冻结）。
    {
        const char* profile = "debug";
#if defined(NDEBUG)
        profile = "release";
#endif
        std::printf("[astrium] AstriumCore v0.17.0 (%s) — C++ host + embedded JVM\n", profile);
        std::fflush(stdout);
    }

    std::setvbuf(stdout, nullptr, _IONBF, 0);

    Options opt;
    std::string error;
    if (!parse_args(argc, argv, opt, error)) {
        std::fprintf(stderr, "[host] %s\n", error.c_str());
        return 1;
    }

    // ---- P1-02：server.properties（纯 C++ 解析一次，缓存；坏文件拒绝启动）----
    // 缺文件 = "未配置"（不是错误、不套用 vanilla 默认值）；语法/值非法 = 明确报错并拒绝启动。
    mc_serverprops server_props{};
    bool server_props_loaded = false;
    if (!opt.server_properties.empty()) {
        const int prc = mc_serverprops_load(opt.server_properties.c_str(), &server_props);
        if (prc == MC_SERVERPROPS_OK) {
            server_props_loaded = true;
            std::printf("[host] server-properties=%s keys=%d\n",
                        opt.server_properties.c_str(), static_cast<int>(server_props.count));
            // 配置是默认值；CLI 显式参数优先（--motd/--max-players/--bind-ip）。
            if (!opt.motd_given && server_props.has_motd) {
                opt.motd = server_props.motd;
            }
            if (!opt.max_players_given && server_props.has_max_players) {
                opt.max_players = server_props.max_players;
            }
            if (!opt.bind_ip_given && server_props.has_server_ip &&
                server_props.server_ip[0] != '\0') {
                opt.bind_ip = server_props.server_ip;
            }
            // whitelist.json / ops.json：vanilla 布局 = 与 server.properties 同目录。
            const std::string prop_dir = path_dir_of(opt.server_properties);
            const std::string whitelist_path =
                (prop_dir.empty() ? std::string() : prop_dir + "/") + "whitelist.json";
            if (file_exists(whitelist_path)) {
                env_set("MCCHAJIAN_WHITELIST_JSON", whitelist_path.c_str());
                std::printf("[config] whitelist=%s\n", whitelist_path.c_str());
            }
            const std::string ops_path =
                (prop_dir.empty() ? std::string() : prop_dir + "/") + "ops.json";
            if (file_exists(ops_path)) {
                env_set("MCCHAJIAN_OPS_JSON", ops_path.c_str());
                std::printf("[config] ops=%s\n", ops_path.c_str());
            }
        } else if (prc == MC_SERVERPROPS_MISSING) {
            // 明确"未配置"：不把默认值当配置。
            std::fprintf(stderr, "[host] server-properties 未配置：%s\n", server_props.error);
        } else {
            // 坏文件（缺 '=' / 非法转义 / 非法值…）→ 带 <path>:<line>: <原因>，拒绝启动。
            std::fprintf(stderr, "[host] server-properties 解析失败：%s\n", server_props.error);
            return 1;
        }
    }

    const bool modern_preview = !opt.modern_world.empty() || !opt.modern_registry.empty() || opt.modern_roam_given ||
        opt.modern_preview_sessions_given || opt.modern_preview_presence || !opt.modern_preview_build.empty() ||
        !opt.modern_preview_263.empty();
    std::vector<std::shared_ptr<const mc::net::protocol_compat::Tables>> compatibility;
    const auto classic_count = static_cast<std::size_t>(std::count_if(
        opt.compatibility_directories.begin(), opt.compatibility_directories.end(),
        [](const auto& entry) { return mc::net::protocol_compat::classic_protocol(entry.first); }));
    const bool dedicated = classic_count != 0;
    if (dedicated != !opt.classic_world.empty() ||
        (dedicated && (opt.compatibility_directories.size() != classic_count || !opt.store_attach.empty() ||
            !opt.load_world.empty() || !opt.store_load.empty() || !opt.region_write_dir.empty() ||
            !opt.astrium_plugins_dir.empty() || !opt.mods_dir.empty() ||
            !opt.datapack_dir.empty() || opt.store_emit || opt.probe || opt.world_probe || opt.astrium_demo))) {
        std::fprintf(stderr, "[754] --compat-735/736/751/753/754 requires exactly one --new-world-754 or --open-world-754 "
                             "directory and cannot share a regular store, registry extension, or listener profile\n");
        return 1;
    }
    std::shared_ptr<void> classic_lease;
    // Share the selected store bounds with the embedded JVM. Override any
    // inherited value so a normal world always keeps its native height.
    env_set("MCCHAJIAN_INTERNAL_WORLD_754", dedicated ? "1" : "0");
    for (const auto& [protocol, directory] : opt.compatibility_directories) {
        if (modern_preview || !opt.legacy_world.empty() || opt.bind_ip != "127.0.0.1" ||
            opt.net_disabled || !opt.net_enabled || opt.net_port == 0 || opt.net_port > 65535) {
            std::fprintf(stderr, "[%d] --compat-%d requires the regular listener, --net-port and --bind-ip 127.0.0.1\n",
                         protocol, protocol);
            return 1;
        }
        if (protocol != 773 && server_props.has_online_mode && server_props.online_mode) {
            std::fprintf(stderr, "[%d] --compat-%d requires a local offline fixture\n", protocol, protocol);
            return 1;
        }
        std::string why;
        auto tables = mc::net::protocol_compat::Tables::open(protocol, directory, why);
        if (!tables) {
            std::fprintf(stderr, "[%d] %s\n", protocol, why.c_str());
            return 1;
        }
        if (!dedicated) {
            std::printf("[%d] enabled local %s compatibility on the writable 774 world\n",
                        protocol, tables->format().display);
        }
        compatibility.emplace_back(std::move(tables));
    }
    // Validate every selected codec before creating or locking the one shared world.
    if (dedicated) {
        std::error_code err;
        auto root = std::filesystem::absolute(opt.classic_world, err).lexically_normal();
        if (err || root.empty()) {
            std::fprintf(stderr, "[754] invalid world path\n");
            return 1;
        }
        std::string why;
        classic_lease = mc::classic754::open_world(root.string(), opt.create_classic, why);
        if (!classic_lease) {
            std::fprintf(stderr, "[754] %s\n", why.c_str());
            return 1;
        }
        opt.no_probe = true;
        opt.store_attach = (root / "region").string();
        for (const auto& tables : compatibility)
            std::printf("[%d] exclusive %s listener, dedicated flat world y=0..255\n",
                        tables->protocol(), tables->format().display);
    }
    if (modern_preview) {
        return run_modern_world(opt, server_props);
    }
    if (!opt.legacy_world.empty()) {
        return run_legacy_world(opt, server_props);
    }

    // 兼容层能力请求：classpath/natives 是否激活的唯一依据（默认全不激活）
    const CapabilityRequests cap_req = resolve_capability_requests(opt);

    // 诊断开关（默认全部诊断行照常打印；显式开关才改变行为）：
    //  * --probe / MCCHAJIAN_PROBE=1       ：额外 [perf] 相位计时（只新增行）
    //  * --no-probe / MCCHAJIAN_NO_PROBE=1 ：生产裁剪，跳过诊断探针/基准
    // 注意：默认路径**不门控任何既有输出** —— [world]/[hold]/[storeview] 等诊断行
    // 是 g3a/p6a/p6b/p6c/p6d/p7c/p8a 的断言对象，必须逐字保留。
    const char* probe_env = std::getenv("MCCHAJIAN_PROBE");
    const char* no_probe_env = std::getenv("MCCHAJIAN_NO_PROBE");
    const bool no_probe = opt.no_probe
        || (no_probe_env != nullptr && std::strcmp(no_probe_env, "1") == 0);
    const bool probe_on = !no_probe && (opt.probe
        || (probe_env != nullptr && probe_env[0] != '\0'
            && std::strcmp(probe_env, "0") != 0));
    if (no_probe) {
        _putenv_s("MCCHAJIAN_NO_PROBE", "1");
    }
    if (probe_on) {
        // 传给嵌入式 JVM（Bootstrap.probeExtraEnabled() 读同一开关）
        _putenv_s("MCCHAJIAN_PROBE", "1");
    }

    // ---- AppCDS dump 模式（构建期生成归档；build-native.ps1 设置 MCCHAJIAN_CDS_DUMP=1）----
    // 跑一次正常启动，在 DestroyJavaVM 时由 JVM 生成 dynamic 归档。java class 比源码
    // 旧时直接跳过（绝不生成可能包含过期类的归档）；构建脚本只记日志，不影响构建/启动。
    const bool cds_dump = mcchajian::host::cds_dump_requested();
    if (cds_dump) {
        std::string cds_msg;
        if (!mcchajian::host::cds_dump_preflight(cds_msg)) {
            std::fprintf(stderr, "[host] %s\n", cds_msg.c_str());
            return 0;
        }
    }

    // M1（启动优化）：线程池**懒启动** —— 默认运行（如 `40 --fast`）不建任何工作线程；
    // 只有真正要并行装载/写回（--store-load / --load-world / --store-attach 等）时，
    // 在第一个 ensure_pool() 处才启动。线程池未启动时 parallel_for 走顺序回退
    // （threadpool.h 契约），结果与之前逐字节一致。
    // `--threads N` 显式给定时仍立即启动并打印 [threads] 行（位置/格式不变）。
    // RAII 保证任何 return 路径都会 join 线程后退出。
    int pool_threads = 0;
    bool pool_started = false;
    auto ensure_pool = [&]() -> int {
        if (!pool_started) {
            pool_threads = mc_threadpool_start(opt.threads);
            pool_started = true;
            // 仅低内存模式报告实际启动数，显式 --threads 和共享预算仍由命令行优先。
            if (astrium::lite::enabled()) {
                std::printf("[lite] workers=%d shared_limit_mib=%u\n", pool_threads, opt.shm_max_mb);
            }
        }
        return pool_threads;
    };
    struct threadpool_guard {
        ~threadpool_guard() { mc_threadpool_shutdown(); }
    } tp_guard;
    (void) tp_guard;
    if (opt.threads_given) {
        std::printf("[threads] n=%d\n", ensure_pool());
        std::fflush(stdout);
    }

    if (opt.reg_table_dump) {
        const std::uint16_t* tbl = mc_reg_state_table();
        const std::uint32_t len = mc_reg_state_table_len();
        std::uint64_t fnv = 0xcbf29ce484222325ull;
        for (std::uint32_t i = 0; i < len; ++i) { fnv ^= tbl[i]; fnv *= 0x100000001b3ull; }
        std::printf("[regtable] len=%u fnv=0x%016llX\n", len, static_cast<unsigned long long>(fnv));
        char envbuf[32];
        std::snprintf(envbuf, sizeof(envbuf), "%llu",
                      static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(tbl)));
        _putenv_s("MCCHAJIAN_REG_TABLE", envbuf);
        return 0;
    }

    if (opt.reg_reverse) {
        const uint32_t total = mc_reg_state_count();
        std::uint64_t ok = 0, mismatches = 0, withProps = 0;
        for (uint32_t st = 0; st < total; ++st) {
            const uint32_t block = mc_reg_block_of_state_exact(st);
            const char* keys[16] = {nullptr};
            const char* vals[16] = {nullptr};
            const uint32_t n = mc_reg_state_props(st, keys, vals, 16);
            const uint32_t back = mc_reg_state_of(block, keys, vals, n);
            if (back == st) ++ok; else ++mismatches;
            if (n > 0) ++withProps;
        }
        std::printf("[regrev] total=%u roundtrip_ok=%llu mismatches=%llu withprops=%llu\n",
                    total, static_cast<unsigned long long>(ok),
                    static_cast<unsigned long long>(mismatches),
                    static_cast<unsigned long long>(withProps));
        // sample：air / dirt / 第一个带属性的状态
        const uint32_t samples[3] = {0u, 10u, 0u};
        for (int k = 0; k < 2; ++k) {
            const uint32_t st = samples[k];
            const uint32_t block = mc_reg_block_of_state_exact(st);
            const char* keys[16] = {nullptr};
            const char* vals[16] = {nullptr};
            const uint32_t n = mc_reg_state_props(st, keys, vals, 16);
            std::printf("[regrev] sample state=%u -> %s props=%u",
                        st, mc_reg_block_name(block), n);
            for (uint32_t j = 0; j < n && j < 4; ++j) {
                std::printf(" %s=%s", keys[j] ? keys[j] : "?", vals[j] ? vals[j] : "?");
            }
            std::printf("\n");
        }
        for (uint32_t st = 0; st < total; ++st) {
            const char* keys[16] = {nullptr};
            const char* vals[16] = {nullptr};
            const uint32_t n = mc_reg_state_props(st, keys, vals, 16);
            if (n > 0) {
                const uint32_t block = mc_reg_block_of_state_exact(st);
                std::printf("[regrev] sample state=%u -> %s props=%u", st, mc_reg_block_name(block), n);
                for (uint32_t j = 0; j < n && j < 4; ++j) {
                    std::printf(" %s=%s", keys[j] ? keys[j] : "?", vals[j] ? vals[j] : "?");
                }
                std::printf("\n");
                break;
            }
        }
        // 越界探测
        {
            const char* keys[4] = {nullptr};
            const char* vals[4] = {nullptr};
            const uint32_t b = mc_reg_block_of_state_exact(99999u);
            const uint32_t n = mc_reg_state_props(99999u, keys, vals, 4);
            std::printf("[regrev] oob block=%u props=%u name=%s\n", b, n, mc_reg_block_name(b));
        }
        return (mismatches == 0 && ok == total) ? 0 : 20;
    }

    if (opt.state_selftest) {
        char msg[4096] = {0};
        const int rc = mc_reg_state_selftest(msg, sizeof(msg));
        std::printf("[regstate] SELFTEST %s\n%s", rc == 0 ? "PASS" : "FAIL", msg);
        return rc;
    }

    if (opt.reg_selftest) {
        char msg[2048] = {0};
        const int rc = mc_reg_selftest(msg, sizeof(msg));
        std::printf("[reg] SELFTEST %s\n%s", rc == 0 ? "PASS" : "FAIL", msg);
        return rc;
    }

    if (!opt.anvil_path.empty()) {
        mc_anvil_stats st{};
        const int rc = mc_anvil_probe(opt.anvil_path.c_str(), &st);
        std::printf("[anvil] chunks=%llu read=%llu sections=%llu blocks=%llu unresolved=%llu max_state=%u bedrock_ok=%u\n",
                    static_cast<unsigned long long>(st.chunks_total),
                    static_cast<unsigned long long>(st.chunks_read),
                    static_cast<unsigned long long>(st.sections),
                    static_cast<unsigned long long>(st.blocks),
                    static_cast<unsigned long long>(st.palette_unresolved),
                    st.max_state, st.bedrock_ok);
        if (rc != 0) {
            std::fprintf(stderr, "[anvil] error: %s\n", st.error[0] ? st.error : "unknown");
            return 6;
        }
        std::printf("ANVIL-OK\n");
        return 0;
    }

    // ---- 第21轮：原生插件基准（不需要 JVM；可配合 --store-load 提供真实 store）----
    if (opt.astrium_bench > 0) {
        // 该路径会调用 mc_store_load_region（并行装载）→ 首次真正提交任务时才建池
        ensure_pool();
        return run_astrium_bench(opt);
    }

    if (!opt.store_load.empty()) {
        // 该路径会并行装载 store → 首次真正提交任务时才建池（默认 40 --fast 不建）
        ensure_pool();
        // 说明：--store-load 是**基准/诊断路径**（不创建 JVM、不启网络监听），跑完即退出。
        // 需要网络/插件/服务端行为请用 `--store-attach <region> --store-area N`
        // （该路径创建 store 视图并进入 JVM 主循环，可配合 --net-port/--hold-seconds）。
        if (opt.net_enabled || std::getenv("MC_NET_PORT") != nullptr) {
            std::fprintf(stderr,
                         "[host] 注意：--store-load 不启动网络；服务端请用 --store-attach\n");
        }
        mc_chunk_store* st = mc_store_create();
        if (st == nullptr) { std::fprintf(stderr, "[store] create failed\n"); return 1; }
        mc_store_stats ss{};
        const int area = opt.store_area > 0 ? opt.store_area : 4;
        const int rc = mc_store_load_region(st, opt.store_load.c_str(), 0, 0, area, area, &ss);
        // 第13轮：追加 chunks_with_data / sections_used（"chunks=225 但只有 36 个有数据"曾误导）
        std::printf("[store] chunks=%llu sections=%llu bytes=%llu blocks=%llu unresolved=%llu"
                    " chunks_with_data=%llu sections_used=%llu\n",
                    static_cast<unsigned long long>(ss.chunks_loaded),
                    static_cast<unsigned long long>(ss.sections_allocated),
                    static_cast<unsigned long long>(ss.bytes_allocated),
                    static_cast<unsigned long long>(ss.blocks_written),
                    static_cast<unsigned long long>(ss.palette_unresolved),
                    static_cast<unsigned long long>(ss.chunks_with_data),
                    static_cast<unsigned long long>(ss.sections_used));
        if (rc != 0) {
            std::fprintf(stderr, "[store] error: %s\n", ss.error[0] ? ss.error : "unknown");
            mc_store_destroy(st);
            return 8;
        }
        if (opt.store_set) {
            const int ok = mc_store_set(st, opt.set_x, opt.set_y, opt.set_z, opt.set_state);
            (void) mc_store_commit(st);
            const std::uint32_t back = mc_store_get(st, opt.set_x, opt.set_y, opt.set_z);
            std::printf("[storeset] x=%d y=%d z=%d state=%u ok=%d readback=%u\n",
                        opt.set_x, opt.set_y, opt.set_z, opt.set_state, ok, back);
        }
        if (opt.store_fill) {
            const std::uint64_t filled = mc_store_fill_dense(st, opt.store_fill_seed);
            // 用当前统计诚实报告"填满后有多少数据"（[store] 行仍报装载态，避免动既有格式）
            std::uint64_t cwd = 0, used = 0;
            mc_store_current_stats(st, &cwd, &used);
            std::printf("[storefill] seed=%u cells=%llu chunks_with_data=%llu sections_used=%llu\n",
                        opt.store_fill_seed,
                        static_cast<unsigned long long>(filled),
                        static_cast<unsigned long long>(cwd),
                        static_cast<unsigned long long>(used));
        }
        if (!opt.region_write_dir.empty()) {
            // 保护冻结 fixture：目标路径不得包含 world-20261209（大小写不敏感）
            {
                std::string lowered = opt.region_write_dir;
                for (char& ch : lowered) {
                    ch = static_cast<char>(std::tolower(static_cast<unsigned char>(ch)));
                    if (ch == '\\') {
                        ch = '/';
                    }
                }
                if (lowered.find("world-20261209") != std::string::npos) {
                    std::fprintf(stderr, "[regionwrite] 拒绝写入 fixture 目录\n");
                    return 17;
                }
            }
            mc_region_write_stats rw{};
            const int rw_rc = mc_region_write_from_store(st, opt.region_write_dir.c_str(), &rw);
            if (rw_rc != 0) {
                std::fprintf(stderr, "[regionwrite] failed: %s\n", rw.error[0] ? rw.error : "unknown");
                return 18;
            }
            std::printf("[regionwrite] chunks=%llu sections=%llu bytes=%llu\n",
                        static_cast<unsigned long long>(rw.chunks_written),
                        static_cast<unsigned long long>(rw.sections_replaced),
                        static_cast<unsigned long long>(rw.bytes_out));
        }
        // B1：store-only 路径在 JVM 之前就 return，故此处补一次清单注册 + 预算校验（幂等）
        {
            mc_layout_register_all();
            const int sbm = check_shm_budget(
                static_cast<unsigned>(opt.store_area > 0 ? opt.store_area : 4),
                opt.players_hint, opt.shm_max_mb, opt.shm_report);
            if (sbm != 0) {
                mc_store_destroy(st);
                return sbm;
            }
        }
        // ---- 稳态基准（--bench-rounds N）：同进程重复装载，扣掉启动地板 ----
        if (opt.bench_rounds > 1) {
            const int bench_area = opt.store_area > 0 ? opt.store_area : 4;
            double total_ms = 0.0;
            std::uint64_t last_hash = 0;
            for (unsigned r = 0; r < opt.bench_rounds; ++r) {
                const auto t0 = std::chrono::steady_clock::now();
                mc_store_stats bs{};
                const int brc = mc_store_load_region(st, opt.store_load.c_str(),
                                                     0, 0, bench_area, bench_area, &bs);
                const auto t1 = std::chrono::steady_clock::now();
                if (brc != 0) { std::fprintf(stderr, "[bench] round %u failed\n", r); break; }
                const double ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
                total_ms += ms;
                last_hash = mc_store_hash(st);
                if (r == 0 || r + 1 == opt.bench_rounds) {
                    std::printf("[bench] round=%u/%u load_ms=%.3f storehash=0x%016llX\n",
                                r + 1, opt.bench_rounds, ms,
                                static_cast<unsigned long long>(last_hash));
                }
            }
            std::printf("[bench] rounds=%u avg_load_ms=%.3f threads=%d\n",
                        opt.bench_rounds, total_ms / static_cast<double>(opt.bench_rounds),
                        mc_threadpool_threads());
            std::fflush(stdout);
        }
        if (opt.store_hash) {
            std::printf("[storehash] fnv=0x%016llX\n",
                        static_cast<unsigned long long>(mc_store_hash(st)));
        }
        mc_be_stats bs{};
        if (opt.attrs) {
            mc_attrs_stats as{};
            const int arc = mc_load_chunk_metadata(st, opt.store_load.c_str(), &as,
                                                    opt.blockentities ? &bs : nullptr);
            std::printf("[attrs] biomes=%llu heights=%llu lights=%llu\n",
                        static_cast<unsigned long long>(as.chunks_with_biomes),
                        static_cast<unsigned long long>(as.chunks_with_heightmap),
                        static_cast<unsigned long long>(as.sections_with_light));
            if (arc != 0) {
                std::fprintf(stderr, "[attrs] error: %s\n", as.error[0] ? as.error : "unknown");
                mc_store_destroy(st);
                return 9;
            }
            std::printf("[attrs] sample biome(0,0,0)=%u height(0,0)=%d sky(0,0,0)=%u block(0,0,0)=%u\n",
                        mc_attrs_biome(st, 0, 0, 0), mc_attrs_height(st, 0, 0),
                        mc_attrs_light_sky(st, 0, 0, 0), mc_attrs_light_block(st, 0, 0, 0));
        }
        if (opt.blockentities) {
            const int brc = opt.attrs ? 0 : mc_be_load(st, opt.store_load.c_str(), &bs);
            std::printf("[be] total=%llu with_items=%llu with_text=%llu\n",
                        static_cast<unsigned long long>(bs.total),
                        static_cast<unsigned long long>(bs.with_items),
                        static_cast<unsigned long long>(bs.with_text));
            if (brc != 0) {
                std::fprintf(stderr, "[be] error: %s\n", bs.error[0] ? bs.error : "unknown");
                mc_store_destroy(st);
                return 13;
            }
            if (mc_be_count(st) > 0) {
                mc_be_info bi{};
                if (mc_be_at(st, 0, &bi) == 0) {
                    std::printf("[be] sample %s x=%d y=%d z=%d items=%u lines=%u\n",
                                bi.id, bi.x, bi.y, bi.z,
                                static_cast<unsigned>(bi.item_count),
                                static_cast<unsigned>(bi.line_count));
                }
            }
        }
        if (opt.store_crosscheck) {
            mc_bridge* wb = mc_bridge_create(MC_BRIDGE_DEFAULT_COMMAND_CAPACITY,
                                             MC_BRIDGE_DEFAULT_EVENT_CAPACITY);
            if (wb == nullptr) { std::fprintf(stderr, "[store] bridge create failed\n"); mc_store_destroy(st); return 1; }
            mc_bridge_set_current(wb);
            mc_world_stats ws{};
            const int wrc = mc_world_load(wb, opt.store_load.c_str(), &ws);
            if (wrc != 0) {
                std::fprintf(stderr, "[store] world load failed: %s\n", ws.error);
                mc_bridge_destroy(wb); mc_store_destroy(st);
                return 10;
            }
            char msg[1024] = {0};
            const int crc = mc_store_crosscheck(st, wb, msg, sizeof(msg));
            std::printf("[crosscheck] %s\n%s", crc == 0 ? "PASS" : "FAIL", msg);
            mc_bridge_destroy(wb);
            if (crc != 0) { mc_store_destroy(st); return 11; }
        }
        if (opt.store_bench) {
            char msg[512] = {0};
            const int brc = mc_store_bench(st, msg, sizeof(msg));
            std::printf("[storebench] %s\n%s", brc == 0 ? "PASS" : "FAIL", msg);
            if (brc != 0) { mc_store_destroy(st); return 12; }
        }
        mc_store_destroy(st);
        return 0;
    }

    if (!opt.load_world.empty()) {
        // 该路径会并行装载 64³ 世界块 → 首次真正提交任务时才建池
        ensure_pool();
        mc_bridge* wb = mc_bridge_create(MC_BRIDGE_DEFAULT_COMMAND_CAPACITY,
                                         MC_BRIDGE_DEFAULT_EVENT_CAPACITY);
        if (wb == nullptr) {
            std::fprintf(stderr, "[wload] bridge create failed\n");
            return 1;
        }
        mc_bridge_set_current(wb);
        mc_world_stats st{};
        const int rc = mc_world_load(wb, opt.load_world.c_str(), &st);
        std::printf("[wload] chunks=%llu blocks=%llu fallbacks=%llu\n",
                    static_cast<unsigned long long>(st.chunks_loaded),
                    static_cast<unsigned long long>(st.blocks_written),
                    static_cast<unsigned long long>(st.state_fallbacks));
        if (rc != 0) {
            std::fprintf(stderr, "[wload] error: %s\n", st.error[0] ? st.error : "unknown");
            mc_bridge_destroy(wb);
            return 7;
        }
        if (opt.world_hash) {
            const std::uint64_t h = mc_world_hash(wb);
            std::printf("[hash] fnv=0x%016llX\n", static_cast<unsigned long long>(h));
        }
        if (opt.world_strhash) {
            const std::uint64_t h = mc_world_string_hash(wb);
            std::printf("[strhash] fnv=0x%016llX blocks=262144\n", static_cast<unsigned long long>(h));
        }
        mc_bridge_destroy(wb);
        return 0;
    }

    // P0 持久化：脏区块登记成本基准（env 门控；默认不执行、0 输出）。
    run_dirty_mark_bench();

    // ---- 1. 创建桥并登记为当前桥 ----
    mc_bridge* bridge = mc_bridge_create(MC_BRIDGE_DEFAULT_COMMAND_CAPACITY,
                                         MC_BRIDGE_DEFAULT_EVENT_CAPACITY);
    if (bridge == nullptr) {
        std::fprintf(stderr, "[host] bridge create failed\n");
        return 1;
    }
    mc_bridge_set_current(bridge);

    void* base = mc_bridge_base(bridge);
    const std::size_t bytes = mc_bridge_bytes(bridge);
    if (base == nullptr) {
        std::fprintf(stderr, "[host] bridge base is null\n");
        mc_bridge_destroy(bridge);
        return 1;
    }

    const auto* header = static_cast<const mc_bridge_header*>(base);
    const auto base_addr = reinterpret_cast<std::uintptr_t>(base);
    std::printf("[host] bridge abi=%llu base=0x%llX bytes=%zu\n",
                static_cast<unsigned long long>(header->abi_version),
                static_cast<unsigned long long>(base_addr),
                bytes);

    if (header->abi_version != MC_BRIDGE_ABI_VERSION) {
        std::fprintf(stderr, "[host] bridge abi mismatch: got=%llu expected=%u\n",
                     static_cast<unsigned long long>(header->abi_version),
                     static_cast<unsigned>(MC_BRIDGE_ABI_VERSION));
        mc_bridge_destroy(bridge);
        return 1;
    }

    // ---- 1b. 世界块（world-layout-v1）：读 reserved[0] 定位后喷一行 ----
    {
        const std::uint64_t world_offset = header->reserved[0];
        if (world_offset != 0) {
            const auto* world = reinterpret_cast<const mcchajian::bridge::world::header*>(
                static_cast<const unsigned char*>(base) + static_cast<std::size_t>(world_offset));
            const auto world_addr = reinterpret_cast<std::uintptr_t>(world);
            const std::uint64_t dim =
                (world->bits < 63U) ? (std::uint64_t{1} << world->bits) : 0ULL;
            std::printf("[host] world abi=%llu size=%llu base=0x%llX\n",
                        static_cast<unsigned long long>(world->abi),
                        static_cast<unsigned long long>(dim),
                        static_cast<unsigned long long>(world_addr));
        } else {
            std::printf("[host] world missing (reserved[0]=0)\n");
        }
    }

    // ---- 2. 创建 JVM ----
    // Construct before the JVM so early returns also drop Java references
    // before releasing the shared mapping. Own only stores created here.
    struct AttachedWorlds {
        mc_chunk_store* stores[3]{};
        void* view = nullptr;

        void unbind() const noexcept {
            for (auto* store : stores) if (store) mc_store_bind_bridge(store, nullptr);
        }

        ~AttachedWorlds() {
            if (view) {
                if (mc_store_view_ptr() == view) mc_store_view_set_current_ptr(nullptr);
                if (!mc_store_view_release(view)) {
                    std::fprintf(stderr, "[store-attach] view still in use at host shutdown\n");
                }
            }
            for (auto* store : stores) mc_store_destroy(store);
        }
    } worlds;
    mcchajian::host::JvmHost jvm;

    // ---- 统一清理路径（审计 #5）------------------------------------------------
    // 背景：网络 acceptor（下面的 g_net = new Acceptor）在 JVM bind/start 之前就已
    // 启动，连接线程会经 mc_bridge_current() 拿 bridge 再 mc_bridge_push_event()；
    // store 也持有 bridge 裸指针（s->bridge，commit / 命令环 drain 用）。**任何**
    // 销毁 bridge 的路径都必须先按下面的顺序收尾，否则就是真实 UAF / 悬垂指针：
    //   g_net->stop()（停 accept + 等连接线程排空）-> delete g_net
    //   -> 解绑 store->bridge + 清“当前桥”（此后 mc_bridge_current() 返回 nullptr）
    //   -> mc_bridge_destroy(bridge)
    // 错误返回路径与正常退出共用这三个 lambda，避免再出现“直接 destroy 不清理”。
    // JVM / 原生插件的关停只在各自创建成功后才需要，由调用点在这两步之间完成。
    mc::net::Acceptor* g_net = nullptr;        // 提前声明：所有清理路径都可见
    auto& attached_store = worlds.stores[0];
    auto shutdown_net = [&g_net]() noexcept {
        if (g_net != nullptr) {
            g_net->stop();  // 停 accept 线程并等连接线程 active_clients_ 归零
            delete g_net;   // 析构内部会再 stop()（幂等）
            g_net = nullptr;
        }
    };
    auto detach_bridge = [&worlds]() noexcept {
        worlds.unbind();
        mc_shadow_dispatch_unbind_worldtime();  // 影子层不再读 main() 局部的 world_time
        mc_bridge_set_current(nullptr);         // 此后连接线程拿不到 bridge
    };
    auto destroy_bridge = [&bridge, &detach_bridge]() noexcept {
        detach_bridge();
        mcchajian::host::release_host_world_data(); // P1-12：先释放光照缓存再销毁 bridge
        mc_bridge_destroy(bridge);
        bridge = nullptr;
    };

    // ---- P7c：装载 store 并把镜像地址通过环境变量交给 Java（0 JNI）----
    if (!opt.store_attach.empty()) {
        // 该路径会并行装载 store → 首次真正提交任务时才建池
        ensure_pool();
        mc_chunk_store* st = mc_store_create();
        attached_store = st;  // 统一清理路径据此解绑 store->bridge（成功绑定后才非空）
        if (dedicated) mc::classic754::use_store(st);
        mc_store_stats ss{};
        const int area = opt.store_area > 0 ? opt.store_area : 4;
        if (st == nullptr || mc_store_load_region(st, opt.store_attach.c_str(), 0, 0, area, area, &ss) != 0) {
            std::fprintf(stderr, "[store-attach] load failed: %s\n", ss.error[0] ? ss.error : "unknown");
            destroy_bridge();
            return 14;
        }
        mc_store_view_stats vs{};
        // 优先 v2（段指针表，零副本）；未实现或失败则回退 v1（完整镜像）
        void* vb = mc_store_view_build_ptr(st, 0, 0, area, area, &vs);
        if (vb == nullptr) {
            vs = mc_store_view_stats{};
            vb = mc_store_view_build(st, 0, 0, area, area, &vs);
        }
        if (vb == nullptr) {
            std::fprintf(stderr, "[store-attach] view build failed: %s\n", vs.error[0] ? vs.error : "unknown");
            destroy_bridge();
            return 15;
        }
        // v2 视图登记（v1 回退时 base 的 magic 不匹配，refresh 会自行判定为空操作）
        worlds.view = vb;
        mc_store_view_set_current_ptr(vb);
        std::printf("[store-attach] chunks=%llu bytes=%llu base=0x%llx\n",
                    static_cast<unsigned long long>(vs.chunks),
                    static_cast<unsigned long long>(vs.bytes),
                    static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(vb)));
        // The Java startup crosscheck uses the legacy 64³ copy in diagnostic runs.
        if (!no_probe || opt.store_emit) {
            mc_world_stats ws{};
            if (mc_world_load(bridge, opt.store_attach.c_str(), &ws) != 0) {
                std::fprintf(stderr, "[store-attach] world load failed: %s\n",
                             ws.error[0] ? ws.error : "unknown");
                destroy_bridge();
                return 16;
            }
            std::printf("[store-attach] world chunks=%llu blocks=%llu\n",
                        static_cast<unsigned long long>(ws.chunks_loaded),
                        static_cast<unsigned long long>(ws.blocks_written));
        }

        // 绑定必须在任何写入之前（普通 attach 运行同样需要：否则 commit 不发 EV_BLOCK2）
        mc_store_bind_bridge(st, bridge);

        if (opt.store_emit) {
            // P8b-2 自检：三条已知坐标 → 提交 → 打印事件与打包值
            const struct { int x, y, z, state; } seeds[3] = {
                {1, -64, 1, 85}, {5, -59, 5, 10}, {63, 63, 63, 7}
            };
            for (int k = 0; k < 3; ++k) {
                mc_store_set(st, seeds[k].x, seeds[k].y, seeds[k].z,
                             static_cast<std::uint32_t>(seeds[k].state));
            }
            const int committed = mc_store_commit(st);
            std::printf("[storeemit] committed=%d\n", committed);

            // 从事件环读出最近 3 条（真实环内容，非自报）
            if (bridge != nullptr) {
                auto* hdr = static_cast<mc_bridge_header*>(mc_bridge_base(bridge));
                const std::uint64_t pushed = hdr->events_pushed;
                const std::uint64_t consumed = hdr->reserved[1];
                const std::uint64_t cap = hdr->event_capacity;
                const std::uint64_t off = hdr->event_offset;
                auto* ring_base = static_cast<std::uint8_t*>(mc_bridge_base(bridge));
                const std::uint64_t avail = pushed - consumed;
                const std::uint64_t n = avail < 3 ? avail : 3;
                for (std::uint64_t k = 0; k < n; ++k) {
                    const std::uint64_t seq = consumed + k;
                    auto* rec = reinterpret_cast<const mc_event*>(
                        ring_base + off + (seq & (cap - 1)) * sizeof(mc_event));
                    std::printf("[storeemit] ev k=%llu type=%llu a=%llu b=%llu reserved=%llu\n",
                                static_cast<unsigned long long>(k),
                                static_cast<unsigned long long>(rec->type),
                                static_cast<unsigned long long>(rec->a),
                                static_cast<unsigned long long>(rec->b),
                                static_cast<unsigned long long>(rec->reserved));
                }
            }
        }

        mc_store_set_current(st);   // 供 JNI storeSet 下调用
        // B2：为同一世界创建下界 / 末地 store（<world>/DIM-1/region、<world>/DIM1/region）。
        // region 目录可不存在：worldgen 直接生成；写回时自动创建目录。
        mc_store_register_dimension(0, st);
        {
            std::string root = opt.store_attach;
            while (!root.empty() && (root.back() == '/' || root.back() == '\\')) {
                root.pop_back();
            }
            const auto slash = root.find_last_of("/\\");
            if (slash != std::string::npos) root = root.substr(0, slash);
            const struct { int dim; const char* rel; } dim_specs[2] = {
                {1, "/DIM-1/region"}, {2, "/DIM1/region"}};
            for (const auto& spec : dim_specs) {
                const std::string dim_region = root + spec.rel;
                mc_chunk_store* ds = mc_store_create();
                if (ds == nullptr) continue;
                mc_store_set_dimension(ds, spec.dim);
                if (dedicated) mc::classic754::use_store(ds);
                mc_store_stats dss{};
                const int drc = mc_store_load_region(ds, dim_region.c_str(), 0, 0, area,
                                                     area, &dss);
                if (drc != 0) {
                    std::fprintf(stderr, "[dim %d] store load failed: %s\n", spec.dim,
                                 dss.error[0] ? dss.error : "unknown");
                    mc_store_destroy(ds);
                    continue;
                }
                worlds.stores[spec.dim] = ds;
                mc_store_bind_bridge(ds, bridge);
                mc_store_register_dimension(spec.dim, ds);
                std::printf("[dim %d] store attached: region=%s chunks=%llu worldgen=%d\n",
                            spec.dim, dim_region.c_str(),
                            static_cast<unsigned long long>(dss.chunks_loaded),
                            mc::worldgen::env_enabled() ? 1 : 0);
            }
        }
        // Restore saved force-load tickets before plugins inspect any world.
        for (int dim = 0; dim < 3; ++dim) {
            auto* ds = mc_store_dimension_store(dim);
            if (!ds) continue;
            std::string why;
            if (!mc::tickets::restore(ds, why)) {
                std::fprintf(stderr, "[forceload] dim=%d restore failed, file left untouched: %s\n",
                             dim, why.c_str());
            }
        }
        char envbuf[32];
        std::snprintf(envbuf, sizeof(envbuf), "%llu",
                      static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(vb)));
        _putenv_s("MCCHAJIAN_STORE_VIEW", envbuf);
    }

    // ---- 第21轮：Astrium 原生插件（纯 C ABI；事件派发不经过 JVM）----
    // 时机：store 装载之后、JVM 创建之前 —— 插件在 tick 循环开始前完成 init/enable；
    // 关停时在 JVM/bridge 销毁之前 disable（插件仍可安全调用宿主 API）。
    struct AstriumShutdownGuard {
        ~AstriumShutdownGuard() { astrium_host_shutdown(); }
    } astrium_guard;
    (void) astrium_guard;
    bool astrium_active = false;
    if (!opt.astrium_plugins_dir.empty()) {
        if (astrium_host_init(bridge, mc_store_current(), opt.astrium_plugins_dir.c_str()) != 0) {
            std::fprintf(stderr, "[astrium-plugin] 初始化失败: %s\n", astrium_host_last_error());
            astrium_host_shutdown();  // 与 RAII guard 幂等；先 disable 再销毁 bridge
            destroy_bridge();
            return 19;
        }
        const int astrium_loaded = astrium_host_load_all();
        if (astrium_loaded < 0) {
            std::fprintf(stderr, "[astrium-plugin] 加载失败: %s\n", astrium_host_last_error());
            astrium_host_shutdown();
            destroy_bridge();
            return 19;
        }
        astrium_active = astrium_host_plugin_count() > 0;
        std::printf("[astrium-plugin] active=%d count=%zu\n",
                    astrium_active ? 1 : 0, astrium_host_plugin_count());
        std::fflush(stdout);
        if (opt.astrium_demo) {
            run_astrium_demo(mc_store_current());
        }
    }

    // 第4轮（A-1/A-2）：把 state→blockIndex 表地址交给 JVM（进程内地址，必须同进程设置）
    {
        const std::uint16_t* tbl = mc_reg_state_table();
        if (tbl != nullptr) {
            char envbuf[32];
            std::snprintf(envbuf, sizeof(envbuf), "%llu",
                          static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(tbl)));
            _putenv_s("MCCHAJIAN_REG_TABLE", envbuf);
        }
        // 第9轮（A-4）：实体池基址（0 JNI 直读）
        {
            void* pool = mc_entity_pool();
            if (pool != nullptr) {
                char envbuf3[32];
                std::snprintf(envbuf3, sizeof(envbuf3), "%llu",
                              static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(pool)));
                _putenv_s("MCCHAJIAN_ENTITY_POOL", envbuf3);
            }
        }
        const std::uint16_t* dflt = mc_reg_default_state_table();
        if (dflt != nullptr) {
            char envbuf2[32];
            std::snprintf(envbuf2, sizeof(envbuf2), "%llu",
                          static_cast<unsigned long long>(reinterpret_cast<std::uintptr_t>(dflt)));
            _putenv_s("MCCHAJIAN_DEFAULT_STATE", envbuf2);
        }
    }

    // ---- 兼容层诊断：--capabilities 让 Java 侧能力注册表打印一行 [cap] ----
    // 默认不设置该环境变量 → Bootstrap 不打印任何 [cap] 行（默认输出逐字不变）。
    //
    // astrium-native 能力：原生插件的加载/派发归 native/src/astrium（本进程内已完成），
    // Java 侧注册表只需要知道"该能力被请求了"即可参与诊断与顺序管理。
    if (!opt.astrium_plugins_dir.empty()) {
#ifdef _WIN32
        _putenv_s("MCCHAJIAN_ASTRIUM_PLUGINS", opt.astrium_plugins_dir.c_str());
#else
        setenv("MCCHAJIAN_ASTRIUM_PLUGINS", opt.astrium_plugins_dir.c_str(), 1);
#endif
    }
    if (opt.capabilities_report) {
#ifdef _WIN32
        _putenv_s("MCCHAJIAN_CAP_REPORT", "1");
#else
        setenv("MCCHAJIAN_CAP_REPORT", "1", 1);
#endif
    }

    std::string runtime_cp = build_classpath(opt.classpath, cap_req);

    // ---- AppCDS：启动规划（启用归档 / dump 模式强制 jar 布局 / 回退目录布局）----
    // 目录 classpath 里的类无法被 CDS 归档，故构建期把两个 class 目录 jar 化并用
    // jar 布局生成归档；这里在校验全部通过后才切换到 jar 布局 + 归档。任何不满足
    // 都回退目录 classpath（与无 CDS 逐字一致），并在 stderr 给出具体原因。
    const mcchajian::host::CdsPlan cds_plan = mcchajian::host::plan_cds(
        opt.classpath, runtime_cp, opt.classpath_explicit,
        cap_req.shadow || cap_req.use_asm, cds_dump, probe_on);
    if (!cds_plan.message.empty()) {
        std::fprintf(stderr, "%s\n", cds_plan.message.c_str());
    }
    if (!cds_plan.classpath.empty()) {
        runtime_cp = cds_plan.classpath;
    }

    // ---- P15：把 Java→C++ 写通知环基址交给 JVM（十进制，0 次 JNI）----
    // 必须在 JVM 创建前 _putenv_s：Bootstrap 启动时从环境变量直读（与 MCCHAJIAN_STORE_VIEW
    // 同风格）。环由 C++ 首次调用 mc_store_cmd_ring() 分配、进程内稳定；未挂载运行的
    // Java 侧不会产生环记录，drain 为空操作。
    {
        const std::uint64_t* ring = mc_store_cmd_ring();
        if (ring != nullptr) {
            char envbuf[32];
            std::snprintf(envbuf, sizeof(envbuf), "%llu",
                          static_cast<unsigned long long>(
                              reinterpret_cast<std::uintptr_t>(ring)));
            _putenv_s("MCCHAJIAN_CMD_RING", envbuf);
        }
    }

    // ---- B1：共享内存布局清单（统一描述所有区域，取代分散的环境变量）----
    // 清单是**快照语义**：所有区域（bridge/view/cmdring/entity/regtable/...）创建后
    // 统一拉取一次并发布；Java 侧通过 MCCHAJIAN_LAYOUT 读它（0 JNI）。
    {
        mc_layout_register_all();
        const mc_layout_manifest* mf = mc_layout();
        if (mf != nullptr) {
            char envbuf[32];
            std::snprintf(envbuf, sizeof(envbuf), "%llu",
                          static_cast<unsigned long long>(
                              reinterpret_cast<std::uintptr_t>(mf)));
            _putenv_s("MCCHAJIAN_LAYOUT", envbuf);
        }
    }
    // ---- B1：尺寸预算校验（超预算拒绝启动，不静默降级）----
    {
        const int sbm = check_shm_budget(
            static_cast<unsigned>(opt.store_area > 0 ? opt.store_area : 4),
            opt.players_hint, opt.shm_max_mb, opt.shm_report);
        if (sbm != 0) {
            astrium_host_shutdown();
            destroy_bridge();
            return sbm;
        }
    }

    // ---- 诊断：state -> 规范字符串（验证 mc_reg_state_string 逆运算）----
    if (opt.reg_state_probe >= 0) {
        char buf[512];
        const int n = mc_reg_state_string(static_cast<std::uint32_t>(opt.reg_state_probe),
                                          buf, sizeof(buf));
        std::printf("[reg] state=%d string='%s' need=%d\n", opt.reg_state_probe, buf, n);
    }

    // ---- Tier 1：C++ 扫描 datapack（数据驱动内容，0 Java）----
    if (!opt.datapack_dir.empty()) {
        mc_datapack_stats ds{};
        const int drc = mc_datapack_scan(opt.datapack_dir.c_str(), &ds);
        std::printf("[datapack] rc=%d packs=%u recipes=%u loot=%u tags=%u funcs=%u err='%s'\n",
                    drc, ds.packs_loaded, ds.recipes, ds.loot_tables, ds.tags, ds.functions, ds.error);
        if (drc == 0 && ds.recipes > 0) {
            static mc_recipe recs[256];
            const int rn = mc_datapack_load_recipes(opt.datapack_dir.c_str(), recs, 256);
            std::printf("[datapack] loaded_recipes=%d\n", rn);
            // Tier 1（第 22 轮）：配方扁平化导出诊断。mc_datapack_load_recipes 内部已
            // 调用 mc_datapack_recipes_load（构建进程内扁平表并发布 MCCHAJIAN_RECIPE_TABLE），
            // 这里只打印表头统计 + 「类型 X 未支持」明细（不伪造：未支持类型不进入表）。
            std::printf("[datapack] export recipes=%d unsupported_types=%d bytes=%llu\n",
                        mc_datapack_recipe_count(),
                        mc_datapack_recipe_unsupported_count(),
                        static_cast<unsigned long long>(mc_datapack_recipe_table_bytes()));
            for (int u = 0; u < mc_datapack_recipe_unsupported_count(); ++u) {
                mc_recipe_unsupported_type st{};
                if (mc_datapack_recipe_unsupported_get(u, &st) != 0) {
                    std::printf("[datapack] unsupported type=%s count=%u\n", st.type,
                                static_cast<unsigned>(st.count));
                }
            }
            for (int k = 0; k < rn && k < 3; ++k) {
                std::printf("[datapack]   %s type=%s result=%s x%u ingredients=%u\n",
                            recs[k].id, recs[k].type, recs[k].result_item,
                            static_cast<unsigned>(recs[k].result_count),
                            static_cast<unsigned>(recs[k].ingredient_count));
            }
        }
    }

    // ---- P1：C++ 扫描插件 jar + 解析 plugin.yml（纯 C++，0 Java）----
        std::string level_dat_path;   // N6：世界时间/天气数据源（探测成功才非空）
        // level.dat：从 region 目录的父目录派生（<world>/region -> <world>/level.dat）。
        // 真实存档值交给 Java（McWorld 的 getTime/getSeed/getSpawnLocation 等），失败不阻断。
        {
            std::string region_dir = opt.store_attach;
            if (region_dir.empty()) { region_dir = opt.load_world; }
            if (!region_dir.empty()) {
                std::string world_dir = region_dir;
                const std::size_t slash = world_dir.find_last_of("/\\");
                if (slash != std::string::npos) { world_dir.resize(slash); }
                const std::string lvl = world_dir + "/level.dat";
                if (std::FILE* lf = std::fopen(lvl.c_str(), "rb")) {
                    std::fclose(lf);
#ifdef _WIN32
                    _putenv_s("MCCHAJIAN_LEVEL_DAT", lvl.c_str());
#else
                    setenv("MCCHAJIAN_LEVEL_DAT", lvl.c_str(), 1);
#endif
                    std::printf("[world] level.dat=%s\n", lvl.c_str());
                    level_dat_path = lvl;
                }
            }
        }

        // 模组目录经环境变量交给 Java（模组发现自己扫，mixin 注册在 Bootstrap 内）。
        {
            const char* mods_env = std::getenv("MCCHAJIAN_MODS_DIR");
            const std::string mods = !opt.mods_dir.empty() ? opt.mods_dir
                                     : (mods_env != nullptr ? std::string(mods_env) : std::string());
            if (!mods.empty()) {
#ifdef _WIN32
                _putenv_s("MCCHAJIAN_MODS_DIR", mods.c_str());
#else
                setenv("MCCHAJIAN_MODS_DIR", mods.c_str(), 1);
#endif
                std::printf("[mod] dir=%s\n", mods.c_str());
            }
        }

    if (!opt.plugins_dir.empty()) {
        static mc_plugin_meta metas[64];
        const int ok = mc_plugin_scan_dir(opt.plugins_dir.c_str(), metas, 64);
        std::printf("[plugin] scanned=%d dir=%s\n", ok, opt.plugins_dir.c_str());
        for (int k = 0; k < ok; ++k) {
            const mc_plugin_meta& m = metas[k];
            std::printf("[plugin] name=%s version=%s main=%s api=%s depend=%u\n",
                        m.name, m.version, m.main_class, m.api_version,
                        static_cast<unsigned>(m.depend_count));
            for (std::uint32_t d = 0; d < m.depend_count && d < 8; ++d) {
                std::printf("[plugin]   depend=%s\n", m.depend[d]);
            }
        }
        // manifest 经**环境变量**传给 Java（0 JNI、0 临时文件）。
        // 不用文件的原因：宿主进程对 plugins/ 只有读权限（沙箱 token），写文件必然失败。
        {
            static char mfbuf[65536];   // v2 manifest 含 c|/p| 行，留足空间（env 上限 32KB）
            const int mfn = mc_plugin_build_manifest(opt.plugins_dir.c_str(), mfbuf, sizeof(mfbuf));
            if (mfn < 0) {
                std::printf("[plugin] manifest build failed rc=%d dir=%s\n", mfn, opt.plugins_dir.c_str());
            } else {
                std::printf("[plugin] manifest bytes=%d\n", mfn);
#ifdef _WIN32
                _putenv_s("MCCHAJIAN_PLUGIN_MANIFEST", mfbuf);
                _putenv_s("MCCHAJIAN_PLUGINS_DIR", opt.plugins_dir.c_str());
#else
                setenv("MCCHAJIAN_PLUGIN_MANIFEST", mfbuf, 1);
                setenv("MCCHAJIAN_PLUGINS_DIR", opt.plugins_dir.c_str(), 1);
#endif
            }
        }
    }

    const auto perf_jvm_t0 = std::chrono::steady_clock::now();
    if (!jvm.create(runtime_cp, cds_plan.options, error)) {
        std::printf("[host] jvm create failed: %s\n", error.c_str());
        astrium_host_shutdown();
        jvm.destroy();
        destroy_bridge();
        return 2;
    }
    if (probe_on) {
        const double perf_ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - perf_jvm_t0).count();
        std::printf("[perf] host.jvm_create_ms=%.2f\n", perf_ms);
        std::fflush(stdout);
    }

    // ---- 版本字符串：经环境变量传给 Java 侧 Server.getVersion/getBukkitVersion/getMinecraftVersion ----
    {
#ifdef _WIN32
        _putenv_s("MCCHAJIAN_MC_VERSION", opt.mc_version.c_str());
        _putenv_s("MCCHAJIAN_API_VERSION", opt.api_version.c_str());
#else
        setenv("MCCHAJIAN_MC_VERSION", opt.mc_version.c_str(), 1);
        setenv("MCCHAJIAN_API_VERSION", opt.api_version.c_str(), 1);
#endif
    }

    // ---- MOTD / 绑定地址：经环境变量传给 Java 侧（Server.getMotd/getIp）----
    // P1-02：走 env_set（Windows 下 UTF-8 -> UTF-16），中文 motd 才不会在 ANSI
    // 代码页转换失败时被静默丢弃（Java System.getenv 读不到）。
    {
        env_set("MCCHAJIAN_MOTD", opt.motd.c_str());
        env_set("MCCHAJIAN_BIND_IP", opt.bind_ip.c_str());
        {
            char wtbuf[16];
            std::snprintf(wtbuf, sizeof(wtbuf), "%d", opt.world_time);
#ifdef _WIN32
            _putenv_s("MC_WORLD_TIME", wtbuf);
#else
            setenv("MC_WORLD_TIME", wtbuf, 1);
#endif
        }
    }

    // ---- 最大玩家数：经环境变量传给 Java 侧 Server.getMaxPlayers ----
    // P1-02：配置来源可以是 CLI 或 server.properties；0 是合法值（无人可进）。
    const bool max_players_configured =
        opt.max_players_given || (server_props_loaded && server_props.has_max_players);
    if (max_players_configured) {
        char mpbuf[16];
        std::snprintf(mpbuf, sizeof(mpbuf), "%d", opt.max_players);
        env_set("MCCHAJIAN_MAX_PLAYERS", mpbuf);
        std::printf("[host] max-players=%d\n", opt.max_players);
    }

    // ---- P1-02：server.properties 其余字段 → Java（C++ 已解析/校验，Java 不再解析文本）----
    if (server_props_loaded) {
        env_set("MCCHAJIAN_SERVER_PROPS", opt.server_properties.c_str());
        char nbuf[32];
        if (server_props.has_server_port) {
            std::snprintf(nbuf, sizeof(nbuf), "%d", static_cast<int>(server_props.server_port));
            env_set("MCCHAJIAN_SERVER_PORT", nbuf);
        }
        if (server_props.has_server_ip) {
            env_set("MCCHAJIAN_SERVER_IP", server_props.server_ip);
        }
        if (server_props.has_view_distance) {
            std::snprintf(nbuf, sizeof(nbuf), "%d",
                          static_cast<int>(server_props.view_distance));
            env_set("MCCHAJIAN_VIEW_DISTANCE", nbuf);
        }
        if (server_props.has_simulation_distance) {
            std::snprintf(nbuf, sizeof(nbuf), "%d",
                          static_cast<int>(server_props.simulation_distance));
            env_set("MCCHAJIAN_SIMULATION_DISTANCE", nbuf);
        }
        if (server_props.has_online_mode) {
            env_set("MCCHAJIAN_ONLINE_MODE", server_props.online_mode != 0 ? "true" : "false");
        }
        if (server_props.has_allow_flight) {
            env_set("MCCHAJIAN_ALLOW_FLIGHT", server_props.allow_flight != 0 ? "true" : "false");
        }
        if (server_props.has_gamemode) {
            env_set("MCCHAJIAN_GAMEMODE", server_props.gamemode);
        }
        if (server_props.has_difficulty) {
            env_set("MCCHAJIAN_DIFFICULTY", server_props.difficulty);
        }
        if (server_props.has_level_name) {
            env_set("MCCHAJIAN_LEVEL_NAME", server_props.level_name);
        }
        if (server_props.has_white_list) {
            env_set("MCCHAJIAN_WHITE_LIST", server_props.white_list != 0 ? "true" : "false");
        }
        if (server_props.has_enable_command_block) {
            env_set("MCCHAJIAN_ENABLE_COMMAND_BLOCK",
                    server_props.enable_command_block != 0 ? "true" : "false");
        }
        if (server_props.has_pvp) {
            env_set("MCCHAJIAN_PVP", server_props.pvp != 0 ? "true" : "false");
        }
    }

    // Load the same native spawn for Bukkit, PLAY join/respawn and metadata saves.
    // Non-network test hosts can read the world but must not rewrite it on shutdown.
    const bool serving = !opt.net_disabled && (opt.net_enabled || std::getenv("MC_NET_PORT") != nullptr);
    mc_leveldat ld{};
    double spawn_pitch = 0.0;
    int fire_radius = 128;
    mc_gameplay_values gameplay{};
    const bool have_level = !level_dat_path.empty() &&
        mc_leveldat_load_gameplay(level_dat_path.c_str(), &ld, &spawn_pitch,
                                  &fire_radius, &gameplay) == MC_LEVELDAT_OK;
    mc::rules::initialize(have_level ? gameplay : mc_gameplay_values{});
    mc::net::PlayWorldSpawn spawn;
    if (have_level && ld.has_spawn_pos) {
        spawn = {ld.spawn_x, ld.spawn_y, ld.spawn_z,
                 static_cast<float>(ld.spawn_angle), static_cast<float>(spawn_pitch)};
    }
    mc::net::play_init_world_spawn(spawn, serving && have_level ? level_dat_path : std::string{});

    // ---- N1：启动 SLP 监听（纯 C++，独立线程；不阻塞 tick）----
    // g_net 已在上面（统一清理路径）提前声明：所有 return 路径都必须经它收尾。
    if (serving) {
        const std::uint16_t port = (opt.net_port != 0)
                                       ? static_cast<std::uint16_t>(opt.net_port)
                                       : mc::net::resolve_port(argc, argv);
        // 与 Join Game 使用同一个已解析的玩家上限，保留 StatusConfig 的缺省值。
        const bool has_max_players = opt.max_players_given ||
                                     (server_props_loaded && server_props.has_max_players);
        mc::net::StatusConfig status_cfg{};
        if (has_max_players) {
            status_cfg.max_players = opt.max_players;
        }
        if (opt.motd_given || (server_props_loaded && server_props.has_motd)) {
            status_cfg.description = opt.motd;
        }
        // ---- Join Game 全局字段（server.properties → 网络层；本接线在 net start 前）----
        //   5. maxPlayers       ：--max-players / server.properties（默认 20）
        //   6/7. view/simDistance：server.properties（缺失时保留网络层调试默认 2）
        //   13. hashedSeed      ：由 level-seed 的 vanilla obfuscateSeed 计算（非 0）
        // 数据来源优先级与 max-players 一致：CLI > server.properties > 默认。
        {
            mc::net::PlayJoinGameConfig join_cfg;
            if (has_max_players) {
                join_cfg.max_players = opt.max_players;  // 0 合法（无人可进）
            }
            if (server_props_loaded && server_props.has_view_distance) {
                join_cfg.view_distance = server_props.view_distance;
            }
            if (server_props_loaded && server_props.has_simulation_distance) {
                join_cfg.simulation_distance = server_props.simulation_distance;
            }
            if (server_props_loaded) {
                std::int64_t level_seed = 0;
                parse_level_seed_text(mc_serverprops_get(&server_props, "level-seed"),
                                      &level_seed);
                join_cfg.level_seed = level_seed;
            }
            if (!level_dat_path.empty()) {
                if (have_level && (ld.has_difficulty || ld.has_difficulty_locked)) {
                    auto state = mc::net::play_difficulty_state();
                    // Explicit dedicated-server configuration wins over an imported world.
                    if (ld.has_difficulty && !server_props.has_difficulty) {
                        state.difficulty = ld.difficulty;
                    }
                    if (ld.has_difficulty_locked) {
                        state.locked = ld.difficulty_locked != 0;
                    }
                    mc::net::play_store_difficulty_state(state);
                }
                if (have_level && ld.has_spawn_pos) {
                    std::printf("[world] spawn=(%d,%d,%d) yaw=%.1f pitch=%.1f source=level.dat\n",
                                spawn.x, spawn.y, spawn.z, spawn.yaw, spawn.pitch);
                } else if (have_level) {
                    std::printf("[world] spawn: level.dat 无 SpawnX/Y/Z 或 spawn.pos，"
                                "保持运行时默认\n");
                } else {
                    std::fprintf(stderr, "[world] level.dat 读取失败（出生点保持默认）: %s\n",
                                 mc_leveldat_error(&ld));
                }
            }
            mc::net::play_set_join_game_config(join_cfg);
        }
        g_net = new mc::net::Acceptor(port, status_cfg, opt.bind_ip, std::move(compatibility));
        g_net->set_login_ready(false);
        g_net->set_max_players(has_max_players ? opt.max_players : -1);
        // online-mode=true：正版加密/会话校验已启用（RSA-1024 + Encryption Response → sessionserver hasJoined）；net 层启动日志见 acceptor 的 online_mode=1 / rsa=RSA-1024。
        if (server_props_loaded && server_props.has_online_mode && server_props.online_mode != 0) {
            std::fprintf(stderr,
                         "[host] online-mode=true：正版加密/会话校验已启用（RSA-1024 + Encryption Response → sessionserver hasJoined），"
                         "AES-128-CFB8 出站加密；会话校验失败即断开（不会把未认证连接当作正版玩家）\n");
        }
        std::string net_error;
        if (!g_net->start(net_error)) {
            std::fprintf(stderr, "[host] net start failed: %s\n", net_error.c_str());
            shutdown_net();
            astrium_host_shutdown();
            jvm.destroy();
            destroy_bridge();
            return 7;
        } else {
            char portbuf[16];
            std::snprintf(portbuf, sizeof(portbuf), "%u",
                          static_cast<unsigned>(g_net->port()));
#ifdef _WIN32
            _putenv_s("MCCHAJIAN_PORT", portbuf);
#else
            setenv("MCCHAJIAN_PORT", portbuf, 1);
#endif
            std::printf("[host] slp listening port=%u protocol=%d\n",
                        static_cast<unsigned>(g_net->port()),
                        static_cast<int>(mc::net::kProtocolVersion));
            std::fflush(stdout);
        }
    }

    // N6：世界时间/天气（单写者 = 本 tick 线程）。level.dat 缺失 -> 晴天 + MC_WORLD_TIME 回退。
    mc_worldtime world_time{};
    {
        // Spawn, difficulty and time must use the same successful level.dat snapshot.
        mc_worldtime_init(&world_time, have_level ? &ld : nullptr);
        // round 145：level.dat game_rules → 运行期子系统（重启后恢复上次 /gamerule 值）。
        // 缺失的规则保持各子系统默认（不覆盖）；worldplay/mobs 初始化会重置各自默认值，
        // 故在 main 后段（mc_worldplay_init 之后）会再应用一次（幂等）。
        if (have_level) {
            apply_level_gamerules(ld, &world_time, fire_radius);
        }
        if (!have_level) {
            mc_worldtime_set_day_time(&world_time, mc::net::resolve_play_world_time());
        }
        if (g_net != nullptr) {   // 保持默认（无网）输出不变
            std::printf("[world] worldtime time=%lld day_time=%d daylight_cycle=%d weather_known=%d raining=%d thundering=%d\n",
                        static_cast<long long>(mc_worldtime_full_time(&world_time)),
                        static_cast<int>(mc_worldtime_day_time(&world_time)),
                        static_cast<int>(mc_worldtime_daylight_cycle(&world_time)),
                        static_cast<int>(mc_worldtime_weather_known(&world_time)),
                        static_cast<int>(mc_worldtime_raining(&world_time)),
                        static_cast<int>(mc_worldtime_thundering(&world_time)));
            if (have_level) {
                std::printf("[gamerules] loaded from level.dat: pvp=%d block_drops=%d "
                            "mob_drops=%d spawn_mobs=%d random_tick_speed=%d "
                            "advance_weather=%d fire_tick=%d keep_inventory=%d "
                            "immediate_respawn=%d max_block_modifications=%d\n",
                            mc_acceptor_pvp(), mc_acceptor_do_tile_drops(),
                            mc_mobs_loot_enabled(), mc_mobs_natural_spawning(),
                            mc_worldplay_random_tick_speed(),
                            mc_worldtime_weather_cycle(&world_time),
                            mc_worldplay_do_fire_tick(), mc_acceptor_keep_inventory(),
                            mc_acceptor_immediate_respawn(),
                            mc_acceptor_max_block_modifications());
            }
            g_net->set_world_state(&world_time);
        }
        // 影子分发表可读世界时间（Level.getDayTime 等）；未绑定时调用会显式报错，不返回假值。
        mc_shadow_dispatch_bind_worldtime(&world_time);
        // 世界时间 JNI 接线（NativeBridge.worldtime*）：把本 tick 线程独占的状态机交给
        // JVM 宿主，并记录调用线程 = tick 线程（6 个 worldtime JNI 入口据此拒绝越界
        // 线程）。必须在下面的 jvm.bind_bridge() 之前完成。
        mcchajian::host::set_host_worldtime(&world_time);
        // P1-12：世界群系/光照 JNI 通道（NativeBridge.worldBiome* / world*LightAt）。
        // 数据源 = 上面装载的 store + region 目录（光照引擎按需读存档/用 store 的
        // 真实方块 BFS 重算；群系 side 表在第一次 biome 查询时懒装载）。默认无
        // --store-attach 运行时 store 为空 -> JNI 明确抛"未接线"，绝不返回编造值。
        mcchajian::host::set_host_world_data(mc_store_current(),
                                             opt.store_attach.empty() ? nullptr
                                                                      : opt.store_attach.c_str());
    }

    // ---- 原版配方装载（P1，裁决项）：1.21.11 内嵌数据（1470 条）一次解压解析，
    // 构建进程内 0 拷贝扁平表并发布 MCCHAJIAN_RECIPE_TABLE。数据 embed 在构建产物
    // （native/gen/vanilla_recipes_blob.cpp），不依赖运行期文件；必须在 JVM 创建前
    // 完成（Java 侧 RecipeTable 首次查询时读同一进程内存）。本装载不打印任何输出，
    // 默认 43 行 stdout 逐字不变；诊断走 MCCHAJIAN_RECIPE_SELFTEST=1。
    // MCCHAJIAN_RECIPE_BENCH_SKIP=1 仅用于启动/RSS 的 A/B 基准测量（生产默认恒装载）。
    {
        const char* bench_skip = std::getenv("MCCHAJIAN_RECIPE_BENCH_SKIP");
        if (bench_skip == nullptr || std::strcmp(bench_skip, "1") != 0) {
            const auto load_begin = std::chrono::steady_clock::now();
            const int loaded = mc_datapack_recipes_load_vanilla();
            const auto load_end = std::chrono::steady_clock::now();
            // 诊断（仅 MCCHAJIAN_RECIPE_TIMING=1 时写 stderr；默认零输出）：
            // 单独量化 1470 条内嵌配方的装载耗时，供启动基线 A/B 对比。
            if (std::getenv("MCCHAJIAN_RECIPE_TIMING") != nullptr) {
                const double load_ms =
                    std::chrono::duration<double, std::milli>(load_end - load_begin).count();
                std::fprintf(stderr, "[recipe] vanilla_load recipes=%d ms=%.2f\n",
                             loaded, load_ms);
            }
        }
    }

    std::printf("[host] jvm created\n");

    // ---- 3. 绑定 NativeBridge 原生方法 ----
    if (!jvm.bind_bridge(error)) {
        jvm.describe_and_clear_exception();
        std::fprintf(stderr, "[host] register natives failed: %s\n", error.c_str());
        // #5：网络已监听，必须先停网络（等连接线程退出）再销毁 bridge，否则 UAF。
        shutdown_net();
        astrium_host_shutdown();  // 插件 disable 时 bridge/store 仍可用
        jvm.destroy();
        destroy_bridge();
        return 3;
    }

    // ---- 4. Bootstrap.start(base) ----
    // ---- 影子内存 native 绑定（宿主权威；Java 侧零 System.load）----
    if (!jvm.bind_shadow(cap_req.shadow, error)) {
        jvm.describe_and_clear_exception();
        std::fprintf(stderr, "[host] register shadow natives failed: %s\n", error.c_str());
        shutdown_net();  // #5：同上（此路径网络同样已启动）
        astrium_host_shutdown();
        jvm.destroy();
        destroy_bridge();
        return 3;
    }

    const auto perf_boot_t0 = std::chrono::steady_clock::now();
    if (!jvm.start(static_cast<std::uint64_t>(base_addr), g_net != nullptr, error)) {
        std::fprintf(stderr, "[host] bootstrap start failed: %s\n", error.c_str());
        jvm.describe_and_clear_exception();
        shutdown_net();  // #5：同上
        astrium_host_shutdown();
        jvm.destroy();
        destroy_bridge();
        return 4;
    }
    if (probe_on) {
        const double perf_ms = std::chrono::duration<double, std::milli>(
            std::chrono::steady_clock::now() - perf_boot_t0).count();
        std::printf("[perf] host.bootstrap_start_ms=%.2f\n", perf_ms);
        std::fflush(stdout);
    }

    // ---- P1-12：世界群系/光照 API 自检（--world-probe；tick 线程调用）----
    // 输出全部由 Java 侧打印（真实值/与 BFS 一致性/ns/op/非 tick 线程拒绝）；
    // 默认不触发 → 默认 43 行输出与既有门禁逐字不变。
    if (opt.world_probe) {
        std::string probe_error;
        if (!jvm.run_world_api_probe(probe_error)) {
            jvm.describe_and_clear_exception();
            std::fprintf(stderr, "[host] world-api probe failed: %s\n", probe_error.c_str());
            shutdown_net();
            astrium_host_shutdown();
            jvm.shutdown();
            jvm.destroy();
            destroy_bridge();
            return 20;
        }
        std::fflush(stdout);
    }

    // ---- P1-13：方块刻引擎 + 光照传播接线（tick 线程；默认输出不变）----
    //   · --store-attach 时初始化引擎（FIFO 邻居队列 + 延迟堆 + 内置立地火把支撑规则）；
    //   · 每次初始化都先 shutdown/init，清掉 store 装载期可能滞留的条目；
    //   · 诊断探针只在显式环境变量下运行并输出。
    {
        const int wiring_rc = host_world_tick_wiring_init(mc_store_current());
        if (wiring_rc != 0) {
            std::fprintf(stderr, "[host] world tick wiring init failed rc=%d\n", wiring_rc);
        }
        if (host_env_on("MCCHAJIAN_WORLD_TICK_PROBE")) {
            run_world_tick_probe(mc_store_current());
        }
        // G2：红石体系验收探针（场景状态 + 15 格传播 / 100 元件 / 按钮 20 tick 性能）。
        // 默认关闭（0 新增输出）；场景跑完把改过的格子恢复原状。
        if (host_env_on("MCCHAJIAN_REDSTONE_PROBE")) {
            (void)mc_redstone_probe_run(mc_store_current());
        }
        // G2：真机网络验收种子（固定坐标：拉杆 + 15 格红石线）。
        // 默认关闭（0 新增输出；写入不恢复，仅用于验收运行）。
        if (host_env_on("MCCHAJIAN_REDSTONE_NET_SEED")) {
            (void)mc_redstone_seed_net_demo(mc_store_current());
        }
        // 生物子系统：初始化（清空状态；/summon 与 tick 线程安全）。探针默认关闭。
        mc_mobs_init(mc_store_current());
        // 生物持久化（第 35 轮）：从 <world>/mobs.dat 恢复上次会话存活生物（原版 + 运行时模组
        // 类型；模组已在 Bootstrap.start 注册类型，先 init 再 load）。恢复的 mob 由
        // mob_net_tick 在玩家进服后以 Add Entity 同步；mobs_probe 在恢复之后独立运行（临时场景）。
        if (mc_store_current() != nullptr) {
            const std::string mobs_dir = mobs_world_dir_for(opt, mc_store_current());
            if (!mobs_dir.empty()) {
                const int drops = mc_itemdrop_storage_load(mobs_dir.c_str());
                if (drops > 0) {
                    std::printf("[itemdrop] restored %d drop(s) <- %s/item-drops.dat\n", drops, mobs_dir.c_str());
                } else if (drops < 0) {
                    std::fprintf(stderr, "[itemdrop] invalid or unreadable %s/item-drops.dat; preserving original\n",
                                 mobs_dir.c_str());
                }
                const int xp = mc_experience_load(mobs_dir.c_str());
                if (xp > 0) {
                    std::printf("[xp] restored %d orb(s) <- %s/experience-orbs.dat\n", xp, mobs_dir.c_str());
                } else if (xp < 0) {
                    std::fprintf(stderr, "[xp] failed to load %s/experience-orbs.dat; preserving original\n",
                                 mobs_dir.c_str());
                }
                if (!mc::net::load_ender_eyes(mobs_dir.c_str())) {
                    std::fprintf(stderr, "[eyes] invalid save, disabling throws: %s/ender-eyes.dat\n", mobs_dir.c_str());
                }
                const int arrows = mc::projectiles::load(mobs_dir.c_str());
                if (arrows > 0) {
                    std::printf("[projectiles] restored %d projectile(s) <- %s/projectiles.dat\n", arrows, mobs_dir.c_str());
                } else if (arrows < 0) {
                    std::fprintf(stderr, "[projectiles] failed to load %s/projectiles.dat; preserving original\n",
                                 mobs_dir.c_str());
                }
                const int restored = mc_mobs_load(mobs_dir.c_str());
                if (restored > 0) {
                    std::printf("[mobs] 从各维存档读取 %d 只生物（含暂未加载区块）<- %s 下的 mobs.dat\n", restored,
                                mobs_dir.c_str());
                } else if (restored < 0) {
                    std::fprintf(stderr, "[mobs] %s 下部分维度 mobs.dat 损坏或不可读，已保留原文件\n",
                                 mobs_dir.c_str());
                }
            }
        }
        if (host_env_on("MCCHAJIAN_MOBS_PROBE")) {
            (void)mc_mobs_probe_run(mc_store_current());
        }
        // 世界模拟：在红石规则之后安装水/重力/随机刻 3 条规则（总 7 ≤ MAX_RULES=8）。
        if (mc_store_current() != nullptr) {
            if (mc_worldplay_init(mc_store_current()) != 0) {
                std::fprintf(stderr,
                             "[host] worldplay: init failed (registry/rule slots) -> "
                             "fluids/gravity/random ticks NOT installed\n");
            }
            if (host_env_on("MCCHAJIAN_WORLDSIM_PROBE")) {
                (void)mc_worldplay_probe_run(mc_store_current());
            }
        }
        // round 145：mobs_init/worldplay_init 已重置默认值 → 再应用一次 level.dat 规则
        // （random_tick_speed / do_fire_tick 等必须覆盖 init 后的默认值；幂等）。
        if (have_level) {
            apply_level_gamerules(ld, &world_time, fire_radius);
        }
        // An isolated probe can start quiet even when the copied level enables
        // spawning. Commands can still change the rule after login.
        if (host_env_on("MCCHAJIAN_MOBS_DISABLE")) mc_mobs_set_natural_spawning(0);
    }

    // ---- 5. 主循环 ----
    std::uint64_t events_pushed = 0;
    std::uint64_t commands_drained = 0;
    const auto tick_period = std::chrono::milliseconds(mcchajian::kTickMs);
    mc::host::TickPacer tick_pacer;
    auto next_tick = std::chrono::steady_clock::now();

    tick_guard_init();
    if (g_net != nullptr && !mcchajian::host::shutdown_requested()) {
        g_net->set_login_ready(true);
    }
    for (int i = 0; i < opt.ticks && !mcchajian::host::shutdown_requested(); ++i) {
        const auto tick_index = static_cast<std::uint64_t>(i);
        if (!opt.fast) {
            next_tick += tick_period;
        }

        try {
        // 上一 tick 的 store 写入在本次 tick 前提交（产生 EV_BLOCK2）
        if (mc_store_current() != nullptr) {
            // P15：先 drain Java 直写通知环（逐条发 EV_BLOCK2 + 标脏），再走覆盖层慢路径。
            // **时机 = Bootstrap.onTick 之前（也在 begin_tick 之前）**：onTick 内部是
            // "plugin.onTick 写世界 -> drainEvents 消费本 tick 事件"；只有在 begin_tick/onTick
            // 之前 drain，本 tick 的 onTick 才能看到这些事件，与旧 storeSet 同步 commit 的
            // "同 tick 可见"窗口对齐（若放到 onTick 之后，事件要等下一 tick 才被消费，等于
            // 整体推迟一格）。tick0 会一并补发 Bootstrap.start 期间的直写（与旧同步 commit
            // 的事件顺序一致：start 期记录在第一次 drain 时最先发出）。
            const std::uint64_t drain_n = mc_store_cmd_ring_drain(mc_store_current());
            const int commit_n = mc_store_commit(mc_store_current());
            // P1-12：本 tick 有方块写入落地 -> 逐区块光照缓存失效（下一 tick 首次查询
            // 按最新方块重算 BFS；缓存失效的代价由"有写入的 tick"承担，稳态读 0 成本）。
            if (drain_n != 0ULL || commit_n > 0) {
                mcchajian::host::host_world_invalidate_light();
                // P1-13：外部（插件 Java 直写 / 覆盖层 commit）改了世界 -> 光照域缓存
                // 的 opacity/emission 可能不新；作废缓存（下次变更走全量重建）。
                mc::net::play_light_cache_invalidate();
            }
        }
        // P1-13：方块刻引擎（只对"有 dirty pending"的 tick 工作）+ 光照随方块变更传播。
        //   顺序：引擎先写世界（observer 广播 Block Update(0x08) + 登记光照 dirty），
        //   flush 随后把同一 tick 的变更（含引擎写入）以 Level Chunk With Light(0x2C)
        //   重发。无变更时两者都是一次统计查询 + 一次 mutex 判断，0 输出差异。
        if (g_tick_wiring.engine_ready) {
            (void)host_blockupdates_tick(tick_index);
        }
        host_light_flush(tick_index);
        mc_bridge_begin_tick(bridge, tick_index);
        jvm.advance_worldtime(&world_time);

        // ---- 第21轮：原生插件 tick 事件 + 方块事件泵（仅 --astrium-plugins 时执行）----
        // 全在 tick 线程同步执行；未启用插件时这里是两个 bool 判断，0 输出差异。
        if (astrium_active) {
            astrium_host_set_tick_index(tick_index);
            AstriumTickEvent astrium_tick{};
            astrium_tick.tick_index = tick_index;
            (void) astrium_host_dispatch(ASTRIUM_EV_TICK, &astrium_tick);
            (void) astrium_host_pump_block_events();
            // 第21轮：热重载验收 —— tick 5 时对指定插件做 disable+FreeLibrary+Load+init+enable
            if (!opt.astrium_reload.empty() && tick_index == 5) {
                const int reload_rc = astrium_host_reload(opt.astrium_reload.c_str());
                std::printf("[astrium-plugin] reload runtime id=%s rc=%d err=%s\n",
                            opt.astrium_reload.c_str(), reload_rc,
                            reload_rc == 0 ? "-" : astrium_host_last_error());
                std::fflush(stdout);
            }
        }

        // EV_TICK / EV_BLOCK 统一由 mc_bridge_begin_tick 内部产出（契约 events-v1），
        // 宿主这里只计数，避免每 tick 重复推事件。
        ++events_pushed;

        if (!jvm.tick(tick_index, error)) {
            std::fprintf(stderr, "[host] %s\n", error.c_str());
            jvm.describe_and_clear_exception();
            // #5：主循环失败路径原先直接 mc_bridge_destroy，网络仍在监听 -> 连接
            // 线程可能经 mc_bridge_current()/store->bridge 触碰已释放的桥（UAF）。
            // 统一顺序：先停网络并等连接线程退出，再关插件/JVM，最后解绑 + 销毁。
            shutdown_net();
            astrium_host_shutdown(); // 第21轮：bridge/store 销毁前先 disable 原生插件
            jvm.shutdown();
            jvm.destroy();
            destroy_bridge();
            return 4;
        }

        // Publish after JVM commands so even a one-tick weather change is visible.
        if (g_net != nullptr) { g_net->tick_world(&world_time); }

        // 消费本 tick 命令（环可能一次装不下，循环直至取空）。
        for (;;) {
            mc_command commands[128];
            const std::size_t count = mc_bridge_drain_commands(bridge, commands, 128);
            for (std::size_t k = 0; k < count; ++k) {
                if (commands[k].op == MC_CMD_LOG) {
                    std::printf("[host] cmd op=%llu tick=%llu seq=%llu\n",
                                static_cast<unsigned long long>(commands[k].op),
                                static_cast<unsigned long long>(commands[k].a),
                                static_cast<unsigned long long>(commands[k].seq));
                }
            }
            commands_drained += count;
            if (count < 128) {
                break;
            }
        }

        // 测试注入点：本 tick 的 begin_tick/onTick/命令消费都已完成 -> 单次注入
        // 不改变 events_pushed/commands_drained 预算（默认 43 行输出不变）。
        tick_guard_maybe_inject(tick_index);
        tick_guard_success();
        } catch (const std::exception& e) {
            tick_guard_record("main", tick_index, e.what());
        } catch (...) {
            tick_guard_record("main", tick_index, "non-standard C++ exception");
        }

        if (!opt.fast) {
            const auto now = std::chrono::steady_clock::now();
            if (now < next_tick) {
                tick_pacer.wait_until(next_tick);
            } else {
                next_tick = now;
            }
        }
        if (g_tick_guard.degraded) {
            break;  // 连续异常超阈值：停机，但照常走下方统一清理路径
        }
    }

    const auto expected_ticks = static_cast<std::uint64_t>(opt.ticks);
    const auto expected_commands = expected_ticks / 20U;
    const bool tick_budget_ok =
        events_pushed == expected_ticks && commands_drained == expected_commands;

    // ---- 5b. 持续运行窗口（JVM 与 bridge 必须仍存活！）----
    // 网络服务期间的破块/放块/聊天需要：
    //   1) JVM 活着 —— 插件事件（BlockBreakEvent 等）才派发得出去；
    //   2) bridge 活着 —— store 写入的 bridge 指针才不是悬垂的；
    //   3) **每 tick 继续 upcall Bootstrap.onTick** —— EV_BLOCK2 只在 onTick 内 drain 并派发给
    //      插件；只 sleep 不 tick 会让 hold 期间零事件、事件环装满 1024 后静默丢弃（审计 #4）。
    // 因此本窗口必须在 jvm.shutdown()/mc_bridge_destroy() **之前**，且按 20 TPS 驱动 tick。
    if (tick_budget_ok && opt.hold_seconds > 0 && !mcchajian::host::shutdown_requested()) {
        std::printf("[host] holding for %u s (net port=%u)\n", opt.hold_seconds,
                    g_net != nullptr ? static_cast<unsigned>(g_net->port()) : 0u);
        std::fflush(stdout);
        const auto deadline = std::chrono::steady_clock::now() +
                              std::chrono::seconds(opt.hold_seconds);
        auto hold_next = std::chrono::steady_clock::now();
        std::uint64_t hold_index = static_cast<std::uint64_t>(opt.ticks);
        const bool profile_hold = host_env_on("MCCHAJIAN_PROFILE_HOLD_TICKS");
        const char* sample_path = std::getenv("MCCHAJIAN_HOLD_TICK_CSV");
        constexpr std::uint64_t kMaxSamples = 1000000;
        const auto sample_capacity = static_cast<std::size_t>(
            std::min(static_cast<std::uint64_t>(opt.hold_seconds) * 20 + 1, kMaxSamples));
        std::unique_ptr<HoldTickSample[]> samples;
        if (sample_path != nullptr && sample_path[0] != '\0') {
            std::printf("[tick-samples] tick wait=%s\n",
                        tick_pacer.high_resolution() ? "high-resolution" : "standard");
            samples.reset(new (std::nothrow) HoldTickSample[sample_capacity]);
            if (!samples) {
                std::fprintf(stderr, "[tick-samples] cannot allocate sample buffer\n");
            }
        }
        std::unique_ptr<HoldPhases[]> phases;
        if (samples && host_env_on("MCCHAJIAN_HOLD_PHASES")) {
            phases.reset(new (std::nothrow) HoldPhases[sample_capacity]{});
            if (!phases) std::fprintf(stderr, "[tick-samples] cannot allocate phases\n");
        }
        std::size_t sample_count = 0;
        const auto hold_start = hold_next;
        using HoldClock = std::chrono::steady_clock;
        while (HoldClock::now() < deadline && !mcchajian::host::shutdown_requested()) {
            const auto tick_start = (profile_hold || samples) ? HoldClock::now() : HoldClock::time_point{};
            // /tick：冻结期间（且无待执行单步）跳过全部世界/游戏 tick，只服务 JVM tick
            // （网络命令经 Bootstrap.onTick -> CommandBridge.processPending 执行）与命令队列。
            if (!mcchajian::host::tickctl::should_run_world_tick()) {
                std::string frozen_error;
                if (!jvm.tick(hold_index, frozen_error)) {
                    jvm.describe_and_clear_exception();
                    std::fprintf(stderr, "[host] frozen tick failed: %s\n", frozen_error.c_str());
                    break;
                }
                for (;;) {
                    mc_command commands[128];
                    const std::size_t count = mc_bridge_drain_commands(bridge, commands, 128);
                    for (std::size_t k = 0; k < count; ++k) {
                        if (commands[k].op == MC_CMD_LOG) {
                            std::printf("[host] cmd op=%llu tick=%llu seq=%llu\n",
                                        static_cast<unsigned long long>(commands[k].op),
                                        static_cast<unsigned long long>(commands[k].a),
                                        static_cast<unsigned long long>(commands[k].seq));
                        }
                    }
                    commands_drained += count;
                    if (count < 128) {
                        break;
                    }
                }
                const auto frozen_period = std::chrono::microseconds(
                    1000000 / mcchajian::host::tickctl::rate());
                hold_next = HoldClock::now() + frozen_period;
                tick_pacer.wait_until(hold_next);
                if (g_tick_guard.degraded) {
                    break;
                }
                continue;
            }
            const bool sprint_tick = mcchajian::host::tickctl::sprinting();
            const auto sampled_tick = hold_index;
            const bool timed = phases && sample_count < sample_capacity;
            try {
            // 与主循环同一顺序：先 drain Java 直写通知环（产生 EV_BLOCK2）+ commit，
            // 再 begin_tick（产出本 tick 事件），最后 onTick 消费并派发给插件。
            if (mc_store_current() != nullptr) {
                const std::uint64_t hold_drain_n = mc_store_cmd_ring_drain(mc_store_current());
                const int hold_commit_n = mc_store_commit(mc_store_current());
                if (hold_drain_n != 0ULL || hold_commit_n > 0) {
                    mcchajian::host::host_world_invalidate_light(); // P1-12
                    mc::net::play_light_cache_invalidate();         // P1-13：同上
                }
            }
            const auto blocks_start = timed ? HoldClock::now() : HoldClock::time_point{};
            // P1-13：hold 窗口 = 真实服务端行为窗口，方块刻/光照传播同样逐 tick 驱动。
            if (g_tick_wiring.engine_ready) {
                (void)host_blockupdates_tick(hold_index);
            }
            const auto flush_start = timed ? HoldClock::now() : HoldClock::time_point{};
            host_light_flush(hold_index);
            const auto plugins_start = timed ? HoldClock::now() : HoldClock::time_point{};
            mc_bridge_begin_tick(bridge, hold_index);
            jvm.advance_worldtime(&world_time);
            // 第21轮：原生插件在 hold 期间同样按 tick 派发（未启用时 0 输出差异）。
            if (astrium_active) {
                astrium_host_set_tick_index(hold_index);
                AstriumTickEvent astrium_tick{};
                astrium_tick.tick_index = hold_index;
                (void) astrium_host_dispatch(ASTRIUM_EV_TICK, &astrium_tick);
                (void) astrium_host_pump_block_events();
            }
            ++events_pushed;
            const auto java_start = (profile_hold || timed) ? HoldClock::now() : HoldClock::time_point{};
            std::string hold_error;
            if (!jvm.tick(hold_index, hold_error)) {
                jvm.describe_and_clear_exception();
                std::fprintf(stderr, "[host] hold tick failed: %s\n", hold_error.c_str());
                break;
            }
            const auto net_start = (profile_hold || timed) ? HoldClock::now() : HoldClock::time_point{};
            if (g_net != nullptr) { g_net->tick_world(&world_time); }
            if (profile_hold || timed) {
                const auto end = HoldClock::now();
                if (timed) {
                    const auto ns = [](auto dt) {
                        return std::chrono::duration_cast<std::chrono::nanoseconds>(dt).count();
                    };
                    phases[sample_count] = {ns(blocks_start - tick_start), ns(flush_start - blocks_start),
                        ns(plugins_start - flush_start), ns(java_start - plugins_start),
                        ns(net_start - java_start), ns(end - net_start)};
                }
                if (profile_hold && end - tick_start >= std::chrono::milliseconds(45)) {
                    using Ms = std::chrono::duration<double, std::milli>;
                    std::fprintf(stderr, "[hold-tick] tick=%llu prepare_ms=%.3f java_ms=%.3f net_ms=%.3f\n",
                                 static_cast<unsigned long long>(hold_index),
                                 Ms(java_start - tick_start).count(), Ms(net_start - java_start).count(),
                                 Ms(end - net_start).count());
                }
            }
            ++hold_index;
            // 消费 hold tick 内的命令（与主循环同格式）。
            for (;;) {
                mc_command commands[128];
                const std::size_t count = mc_bridge_drain_commands(bridge, commands, 128);
                for (std::size_t k = 0; k < count; ++k) {
                    if (commands[k].op == MC_CMD_LOG) {
                        std::printf("[host] cmd op=%llu tick=%llu seq=%llu\n",
                                    static_cast<unsigned long long>(commands[k].op),
                                    static_cast<unsigned long long>(commands[k].a),
                                    static_cast<unsigned long long>(commands[k].seq));
                    }
                }
                commands_drained += count;
                if (count < 128) {
                    break;
                }
            }
            // 测试注入点：hold tick 的 begin_tick/onTick/命令消费都已完成。
            tick_guard_maybe_inject(hold_index);
            tick_guard_success();
            } catch (const std::exception& e) {
                tick_guard_record("hold", hold_index, e.what());
            } catch (...) {
                tick_guard_record("hold", hold_index, "non-standard C++ exception");
            }
            // 本次真实世界 tick 完成：消耗 /tick step 单步与 /tick sprint 计数。
            mcchajian::host::tickctl::note_world_tick_done();
            // 节拍：默认 20 TPS = 50ms；/tick rate 改周期（1e6/rate 微秒）；
            // /tick sprint 的 tick 不等待节拍，结束后从当前时刻重新对齐（不积压欠账）。
            const auto period = std::chrono::microseconds(
                1000000 / mcchajian::host::tickctl::rate());
            if (sprint_tick) {
                hold_next = HoldClock::now() + period;
            } else {
                hold_next += period;
                if (samples && sample_count < sample_capacity) {
                    using Ns = std::chrono::nanoseconds;
                    const auto tick_end = HoldClock::now();
                    samples[sample_count++] = {
                        sampled_tick,
                        std::chrono::duration_cast<Ns>(tick_start - hold_start).count(),
                        std::chrono::duration_cast<Ns>(hold_next - hold_start).count(),
                        std::chrono::duration_cast<Ns>(tick_end - tick_start).count(),
                    };
                }
                tick_pacer.wait_until(hold_next);
            }
            if (g_tick_guard.degraded) {
                break;  // 连续异常超阈值：停机（下方统一清理路径照常执行）
            }
        }
        if (samples) {
            write_hold_tick_samples(sample_path, samples.get(), sample_count, phases.get());
        }
    }
    // #5：正常退出同样走统一清理顺序（先网络、再插件/JVM、最后解绑 + destroy bridge）。
    const bool net_session_ran = (g_net != nullptr);  // 只有真实服务端会话才写回存档
    if (net_session_ran) jvm.finish_player_events();
    shutdown_net();
    // ---- N6（新接线）：时间 / 天气持久化 --------------------------------------
    // 时机：g_net->stop() 之后（连接线程已排空、世界状态不再被 tick 推进）、
    //       mc_bridge_destroy() 之前（写回是纯文件事务，不需要 bridge / JVM）。
    // 只写受管字段（时间、天气、昼夜循环、难度及有修改的世界出生点），
    // 保留全部原有标签；.bak 备份 + 写后回读校验（失败自动
    // 从 .bak 还原），实现见 native/src/world/worldsave.cpp 的 mc_world_save_leveldat。
    // 只在"真实服务端会话 + level.dat 成功加载"时执行：默认（无网）输出与
    // --load-world / --store-attach 的只读路径逐字不变、不碰任何存档文件。
    if (net_session_ran && have_level) {
        mc_ws_leveldat_patch ld_patch{};
        ld_patch.set_time = 1;
        ld_patch.time = mc_worldtime_game_time(&world_time);
        ld_patch.set_day_time = 1;
        ld_patch.day_time = mc_worldtime_full_time(&world_time);
        ld_patch.set_advance_time = 1;
        ld_patch.advance_time = world_time.daylight_cycle;
        // round 145：运行期 gamerules 写回 level.dat（重启后由上方启动块与 Java
        // McWorld.initRuntimeGamerulesFromLevelDat 读回）。
        ld_patch.set_gamerules = 1;
        ld_patch.gr_pvp = mc_acceptor_pvp();
        ld_patch.gr_do_tile_drops = mc_acceptor_do_tile_drops();
        ld_patch.gr_do_mob_loot = mc_mobs_loot_enabled();
        ld_patch.gr_do_mob_spawning = mc_mobs_natural_spawning();
        ld_patch.gr_random_tick_speed = mc_worldplay_random_tick_speed();
        ld_patch.gr_do_weather_cycle = mc_worldtime_weather_cycle(&world_time);
        ld_patch.gr_do_fire_tick = mc_worldplay_do_fire_tick();
        mc::net::play_store_fire_spread_radius(mc_worldplay_fire_spread_radius());
        ld_patch.gr_keep_inventory = mc_acceptor_keep_inventory();
        ld_patch.gr_immediate_respawn = mc_acceptor_immediate_respawn();
        ld_patch.gr_max_block_modifications = mc_acceptor_max_block_modifications();
        const auto difficulty_state = mc::net::play_difficulty_state();
        ld_patch.set_difficulty = 1;
        ld_patch.difficulty = difficulty_state.difficulty;
        ld_patch.set_difficulty_locked = 1;
        ld_patch.difficulty_locked = difficulty_state.locked ? 1 : 0;
        if (mc_worldtime_weather_known(&world_time) != 0) {
            ld_patch.set_rain_time = 1;
            ld_patch.rain_time = mc_worldtime_rain_time(&world_time);
            ld_patch.set_thunder_time = 1;
            ld_patch.thunder_time = mc_worldtime_thunder_time(&world_time);
            ld_patch.set_clear_weather_time = 1;
            ld_patch.clear_weather_time = mc_worldtime_clear_weather_time(&world_time);
            ld_patch.set_raining = 1;
            ld_patch.raining = mc_worldtime_raining(&world_time);
            ld_patch.set_thundering = 1;
            ld_patch.thundering = mc_worldtime_thundering(&world_time);
        }
        mc_ws_leveldat_stats ld_stats{};
        const int ld_rc = mc::net::play_save_world_metadata(ld_stats, &ld_patch);
        if (ld_rc != MC_WS_OK) {
            std::fprintf(stderr, "[worldsave] level.dat 写回失败 rc=%d: %s\n", ld_rc,
                         ld_stats.error);
        }
    }
    // ---- P0 持久化接线：region（区块）写回 -------------------------------------
    // 玩家建造/破坏/红石/方块刻引擎的修改在运行时只落在权威 store 内存里，
    // 写路径用 mc_world_dirty_mark_block 登记脏区块（O(1)、不写盘）；这里统一
    // 落盘，写脏区块与模拟过的居住时长（其他槽位逐字节保留，走 worldsave 的原子事务：
    // .tmp + fsync + rename，强杀也不会留下半写文件）。
    // 时机：网络已停（连接线程排空、不再有并发写）、store 仍存活、bridge 尚未
    // 销毁 —— 与 level.dat 写回同一收尾段。
    if (attached_store != nullptr) {
        // 收尾兜底：通知环里可能还有上一个 tick 的 Java 直写记录（未 drain 即停服）
        // —— 先登记脏区块再统一落盘，避免"最后一次插件写世界"丢失。
        (void)mc_world_dirty_mark_from_ring();
        // B2：逐维度写回（0 overworld / 1 nether / 2 end）。
        for (int dim = 0; dim < 3; ++dim) {
            mc_chunk_store* ds = dim == 0 ? attached_store : mc_store_dimension_store(dim);
            if (ds == nullptr) continue;
            std::string ticket_error;
            if (!mc::tickets::flush(ds, ticket_error)) {
                std::fprintf(stderr, "[forceload] dim=%d save failed: %s\n", dim, ticket_error.c_str());
            }
            const std::uint64_t dirty_chunks = mc_world_dirty_count_dim(dim);
            if (dirty_chunks == 0 && !mc::chunkdata::has_activity(ds)) continue;
            // 证据行（stderr）：本次只写这些区块（不含全量重写）。
            int dcx[32] = {0};
            int dcz[32] = {0};
            const std::size_t dsnap = mc_world_dirty_snapshot_dim(dim, dcx, dcz, 32);
            std::fprintf(stderr, "[worldsave] 脏区块清单 dim=%d(%zu/%llu):", dim, dsnap,
                         static_cast<unsigned long long>(dirty_chunks));
            for (std::size_t di = 0; di < dsnap; ++di) {
                std::fprintf(stderr, " (%d,%d)", dcx[di], dcz[di]);
            }
            std::fprintf(stderr, "\n");
            const char* src_dir = mc_store_source_dir(ds);
            const std::string region_dir =
                (src_dir != nullptr && src_dir[0] != '\0') ? std::string(src_dir)
                                                           : (dim == 0 ? opt.store_attach
                                                                       : std::string());
            if (region_dir.empty()) continue;
            mc_ws_stats ws_stats{};
            const int ws_rc = mc_world_dirty_flush(ds, region_dir.c_str(),
                                                   MC_WS_COMPRESS_ZLIB, &ws_stats);
            if (ws_rc == MC_WS_OK) {
                std::printf("[worldsave] region 写回 dim=%d：dirty=%llu written=%llu "
                            "sections=%llu bytes=%llu dir=%s\n",
                            dim, static_cast<unsigned long long>(dirty_chunks),
                            static_cast<unsigned long long>(ws_stats.chunks_written),
                            static_cast<unsigned long long>(ws_stats.sections_replaced),
                            static_cast<unsigned long long>(ws_stats.bytes_out),
                            region_dir.c_str());
            } else {
                std::fprintf(stderr, "[worldsave] region 写回失败 dim=%d rc=%d dirty=%llu: %s\n",
                             dim, ws_rc, static_cast<unsigned long long>(dirty_chunks),
                             ws_stats.error);
            }
        }
    }
    // 生物持久化（第 35 轮）：先写 mobs.dat（在 mc_mobs_shutdown 释放实体池槽之前；worldsave
    // 之后同一收尾阶段）。空表也写文件以清掉旧存档。
    {
        const mc_chunk_store* mobs_store =
            attached_store != nullptr ? attached_store : mc_store_current();
        const std::string mobs_dir = mobs_world_dir_for(opt, mobs_store);
        if (!mobs_dir.empty()) {
            if (!mc::net::save_ender_eyes(mobs_dir.c_str())) {
                std::fprintf(stderr, "[eyes] save skipped or failed: %s/ender-eyes.dat\n", mobs_dir.c_str());
            }
            const int drops = mc_itemdrop_storage_save(mobs_dir.c_str());
            if (drops > 0) {
                std::printf("[itemdrop] saved %d drop(s) -> %s/item-drops.dat\n", drops, mobs_dir.c_str());
            } else if (drops < 0) {
                std::fprintf(stderr, "[itemdrop] save skipped or failed: %s/item-drops.dat\n", mobs_dir.c_str());
            }
            const int xp = mc_experience_save(mobs_dir.c_str());
            if (xp > 0) {
                std::printf("[xp] saved %d orb(s) -> %s/experience-orbs.dat\n", xp, mobs_dir.c_str());
            } else if (xp < 0) {
                std::fprintf(stderr, "[xp] save failed: %s/experience-orbs.dat\n", mobs_dir.c_str());
            }
            const int arrows = mc::projectiles::save(mobs_dir.c_str());
            if (arrows > 0) {
                std::printf("[projectiles] saved %d projectile(s) -> %s/projectiles.dat\n", arrows, mobs_dir.c_str());
            } else if (arrows < 0) {
                std::fprintf(stderr, "[projectiles] save skipped or failed: %s/projectiles.dat\n", mobs_dir.c_str());
            }
            const int saved = mc_mobs_save(mobs_dir.c_str());
            if (saved >= 0) {
                std::printf("[mobs] 已按维度写回 %d 只生物 -> %s 下的 mobs.dat\n", saved,
                            mobs_dir.c_str());
            } else {
                std::fprintf(stderr, "[mobs] %s 下部分维度 mobs.dat 写回失败或被保护\n",
                             mobs_dir.c_str());
            }
        }
    }
    // 生物子系统：回收全部 mob（释放实体池槽；网络已停，不再发包）。
    mc_mobs_shutdown();
    mc::dragon_egg::reset();
    // 世界模拟：释放内部队列/规则状态（引擎本身由 host_world_tick_wiring_shutdown 停）。
    mc_worldplay_shutdown();
    // P1-13：先停方块刻引擎 + 释放光照域缓存（tick 线程；网络已停，不再发包）。
    host_world_tick_wiring_shutdown();

    // ---- 6. 收尾：原生插件 disable -> Java shutdown -> DestroyJavaVM -> bridge destroy ----
    // 原生插件必须在 bridge/store 销毁之前关停（disable 回调仍可调用宿主 API）。
    astrium_host_shutdown();
    jvm.shutdown();
    jvm.destroy();
    // dump 模式：JVM 在 DestroyJavaVM 时写出 dynamic 归档 → 原子发布 + 写元数据。
    if (cds_dump) {
        mcchajian::host::cds_dump_finalize(cds_plan);
    }
    destroy_bridge();

    std::printf("[host] ticks=%d events_pushed=%llu commands_drained=%llu\n",
                opt.ticks,
                static_cast<unsigned long long>(events_pushed),
                static_cast<unsigned long long>(commands_drained));

    if (g_tick_guard.degraded) {
        std::fprintf(stderr,
                     "[tick-guard] host stopped after degraded tick loop: total exceptions=%llu "
                     "last-consecutive=%llu limit=%llu (cleanup path executed)\n",
                     static_cast<unsigned long long>(g_tick_guard.total),
                     static_cast<unsigned long long>(g_tick_guard.consecutive),
                     static_cast<unsigned long long>(g_tick_guard.limit));
        return 6;  // 明确降级/停机（与有序失败 4/5 区分）
    }

    if (mcchajian::host::shutdown_requested()) {
        std::printf("[host] plugin-requested shutdown complete\n");
        return 0;
    }
    if (tick_budget_ok) {
        std::printf("G1-OK\n");
        return 0;
    }
    return 5;
}
