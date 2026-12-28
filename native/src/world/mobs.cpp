// ============================================================================
//  生物子系统实现（mobs.cpp）—— 设计边界/接口见 mobs.h
// ============================================================================
#include "mobs.h"

#include <algorithm>
#include <cmath>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

#include "blockupdates.h"
#include "combat.h"
#include "entitypool.h"
#include "itemdrop.h"
#include "mcchajian/bridge/abi.h"
#include "mcchajian/registry/api.h"
#include "mob_types.h"
#include "store.h"

#include <jni.h>

// 动态解析 JNI_GetCreatedJavaVMs（与 bridge/itemdrop.cpp 同款）：绝不静态导入 jvm.dll。
#if defined(_WIN32)
extern "C" {
__declspec(dllimport) void* __stdcall GetModuleHandleA(const char* module_name);
__declspec(dllimport) void* __stdcall GetProcAddress(void* module, const char* proc_name);
}
#else
#include <dlfcn.h>
#endif

extern "C" float runtime_attack_damage_for(const mc_mob_type_def* def);

namespace {

constexpr int kMaxMobs = 512;
constexpr int kTotalCap = 256;
constexpr int kHostileCapPerPlayer = 8;
constexpr int kPassiveCapPerPlayer = 6;
constexpr double kAggroRange = 16.0;
constexpr double kAttackReach = 2.2;
constexpr int kAttackCooldown = 20;
constexpr int kAttackDamageMilli = 3000;  // 3.0 (zombie-class melee)
constexpr double kDespawnRange = 64.0;
constexpr int kDespawnTicks = 600;
constexpr int kGravityMode = 0;

constexpr std::uint32_t kEntitySlotBytes = 48u;

struct Mob {
    bool active = false;
    std::uint32_t wire_id = 0;
    int pool_slot = -1;
    const mc_mob_type_def* def = nullptr;
    double x = 0.0, y = 0.0, z = 0.0;
    double vx = 0.0, vy = 0.0, vz = 0.0;
    float yaw = 0.0f, pitch = 0.0f;
    double health = 0.0;
    int age_ticks = 0;
    int attack_cooldown = 0;
    int hurt_ticks = 0;
    float attack_damage = 3.0f;  // 第 51 轮：运行时模组类型取真实 attack_damage；原版 3.0
    int wander_ticks = 0;
    double wander_dx = 0.0, wander_dz = 0.0;
    std::int32_t target_player = 0;
    bool on_ground = false;
    int out_of_range_ticks = 0;
    bool hurt_this_tick = false;
};

Mob g_mobs[kMaxMobs];
int g_count = 0;
mc_chunk_store* g_store = nullptr;
std::uint64_t g_rng = 0x9E3779B97F4A7C15ULL;
char g_last_error[256] = {0};
bool g_spawn_fast = false;
bool g_spawn_fast_env_read = false;
bool g_natural_spawning = true;
bool g_mob_loot = true;  // doMobLoot：玩家击杀 mob 是否生成掉落物（默认 true）
std::vector<mc_mob_attack_event> g_attacks;

// ---- 运行时模组实体类型表（Java content 注册时经 JNI 登记） --------------------------
// net id 从原版 157 个类型（0..156）之后按注册顺序分配（Java 侧按 content id 字典序注册）。
// std::deque 保证元素地址稳定：Mob::def 持有 &RuntimeMobType::def，且 def.name 指向
// RuntimeMobType::name.c_str()（emplace 后不再修改该 string）。mutex 保护并发登记/查找
// （JVM 启动线程登记；网络/tick 线程查找）。
struct RuntimeMobType {
    mc_mob_type_def def;
    std::string name;
    float attack_damage = 3.0f;  // 第 51 轮：Fabric DefaultAttributes attack_damage（默认 3.0）
};
std::deque<RuntimeMobType> g_runtime_types;
std::mutex g_runtime_types_mutex;

int runtime_mob_type_base() {
    size_t count = 0;
    (void)mc_mob_types_table(&count);
    return static_cast<int>(count);  // 原版 157 项 -> 运行时从 157 起
}

const mc_mob_type_def* runtime_type_find(const char* name) {
    if (name == nullptr || *name == '\0') return nullptr;
    std::lock_guard<std::mutex> lock(g_runtime_types_mutex);
    for (const auto& r : g_runtime_types) {
        if (r.name == name) return &r.def;
    }
    return nullptr;
}

// ---------------------------------------------------------------- 小工具

std::uint64_t rng_next() {
    // xorshift64*（确定性；不依赖 <random>，便于探针复现）。
    g_rng ^= g_rng >> 12;
    g_rng ^= g_rng << 25;
    g_rng ^= g_rng >> 27;
    return g_rng * 0x2545F4914F6CDD1DULL;
}

double rng_unit() {
    return static_cast<double>(rng_next() >> 11) * (1.0 / 9007199254740992.0);
}

void set_error(const char* msg) {
    std::snprintf(g_last_error, sizeof(g_last_error), "%s", msg ? msg : "");
}

void log_mob(const char* fmt, ...) {
    // 诊断只在显式环境变量下输出（默认零输出）。
    static const bool diag = [] {
        const char* v = std::getenv("MCCHAJIAN_MOBS_DIAG");
        return v != nullptr && v[0] != '\0' && std::strcmp(v, "0") != 0;
    }();
    if (!diag) return;
    va_list args;
    va_start(args, fmt);
    std::fprintf(stderr, "[mobs] ");
    std::vfprintf(stderr, fmt, args);
    std::fprintf(stderr, "\n");
    va_end(args);
}

bool valid_slot(int slot) {
    return slot >= 0 && static_cast<std::uint32_t>(slot) < mc_entity_pool_capacity();
}

void pool_write_position(int slot, double x, double y, double z) {
    if (!valid_slot(slot)) return;
    auto* pool = static_cast<std::uint8_t*>(mc_entity_pool());
    if (pool == nullptr) return;
    std::uint8_t* t = pool + static_cast<std::size_t>(slot) * kEntitySlotBytes;
    std::memcpy(t + 8, &x, sizeof(x));
    std::memcpy(t + 16, &y, sizeof(y));
    std::memcpy(t + 24, &z, sizeof(z));
}

std::uint32_t state_at(mc_chunk_store* s, int x, int y, int z) {
    return mc_store_get(s, x, y, z);
}

bool solid_at(mc_chunk_store* s, int x, int y, int z) {
    const std::uint32_t st = state_at(s, x, y, z);
    if (st == 0u) return false;
    const std::uint32_t block = mc_reg_block_of_state(st);
    return (mc_reg_flags(block) & MC_REG_FLAG_SOLID) != 0u;
}

// 找 (x,z) 列最高可站立位置：最高实心方块上方、且上方两格非实心。
bool find_surface(mc_chunk_store* s, int x, int z, int* out_y) {
    for (int y = 318; y >= -63; --y) {
        if (!solid_at(s, x, y, z)) continue;
        if (!solid_at(s, x, y + 1, z) && !solid_at(s, x, y + 2, z)) {
            *out_y = y + 1;
            return true;
        }
        return false;  // 顶部实心但上方被占：本列无合适落点
    }
    return false;
}

int find_mob_by_wire(std::uint32_t wire) {
    for (int i = 0; i < g_count; ++i) {
        if (g_mobs[i].active && g_mobs[i].wire_id == wire) return i;
    }
    return -1;
}

void remove_mob_at(int index) {
    if (index < 0 || index >= g_count) return;
    Mob& m = g_mobs[index];
    if (m.pool_slot >= 0) {
        mc_entity_despawn(m.pool_slot);
    }
    m = Mob{};
    if (index != g_count - 1) {
        g_mobs[index] = g_mobs[g_count - 1];
    }
    g_mobs[g_count - 1] = Mob{};
    --g_count;
}

// ---- 实体战利品表 upcall（第 31 轮）：击杀结算时让 Java LootTables 按真实实体表求值 ----
// 数据源：data/<ns>/loot_table/entities/<path>.json（世界数据包 + 模组 jar）。upcall 返回
// null / 通道不可用 → fetch_entity_loot 返回 false → 调用方回退内置 kDrops（原版生物）或
// 不掉落（模组生物），绝不编造物品；空数组 = 表存在且求值为无掉落。
using MobLootGetCreated = jint (*)(JavaVM**, jsize, jsize*);

struct MobLootJni {
    std::mutex init_mutex;
    bool init_tried = false;
    bool available = false;
    JavaVM* vm = nullptr;
    jclass cls = nullptr;
    jmethodID evaluate = nullptr;  // MobLootBridge.evaluateEntityLoot(String,int) -> int[]
};

MobLootJni& mob_loot_jni() {
    static MobLootJni instance;
    return instance;
}

bool mob_loot_java_init(MobLootJni& j) {
    std::lock_guard<std::mutex> guard(j.init_mutex);
    if (j.available) {
        return true;
    }
    // 注意：失败不置 init_tried（旧实现一旦首次 FindClass 瞬时失败就永久禁用实体掉落，
    // 表现为整局模组实体不掉落——heavy graveyard 偶发 flake 的根因）。
    JavaVM* vm = nullptr;
    jsize vm_count = 0;
    MobLootGetCreated get_created = nullptr;
#if defined(_WIN32)
    {
        void* const jvm_module = GetModuleHandleA("jvm.dll");
        if (jvm_module != nullptr) {
            get_created = reinterpret_cast<MobLootGetCreated>(
                GetProcAddress(jvm_module, "JNI_GetCreatedJavaVMs"));
        }
    }
#else
    get_created = reinterpret_cast<MobLootGetCreated>(
        dlsym(RTLD_DEFAULT, "JNI_GetCreatedJavaVMs"));
#endif
    if (get_created == nullptr || get_created(&vm, 1, &vm_count) != JNI_OK ||
        vm_count < 1 || vm == nullptr) {
        return false;  // JVM 未创建：不置 init_tried，下次击杀重试
    }
    j.vm = vm;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    jclass local = env->FindClass("com/mcchajian/rt/loot/MobLootBridge");
    if (local == nullptr) {
        env->ExceptionClear();
        // 附加的原生线程（无 Java 调用帧）上 FindClass 可能找不到应用类：退回系统类加载器。
        jclass clClass = env->FindClass("java/lang/ClassLoader");
        if (clClass != nullptr) {
            jmethodID getSys = env->GetStaticMethodID(
                clClass, "getSystemClassLoader", "()Ljava/lang/ClassLoader;");
            jmethodID load = env->GetMethodID(clClass, "loadClass",
                                              "(Ljava/lang/String;)Ljava/lang/Class;");
            if (getSys != nullptr && load != nullptr) {
                jobject cl = env->CallStaticObjectMethod(clClass, getSys);
                if (env->ExceptionCheck() == JNI_TRUE) {
                    env->ExceptionClear();
                    cl = nullptr;
                }
                if (cl != nullptr) {
                    jstring jname = env->NewStringUTF("com/mcchajian/rt/loot/MobLootBridge");
                    if (jname != nullptr) {
                        jobject loaded = env->CallObjectMethod(cl, load, jname);
                        if (env->ExceptionCheck() == JNI_TRUE) {
                            env->ExceptionClear();
                            loaded = nullptr;
                        }
                        if (loaded != nullptr) {
                            local = static_cast<jclass>(loaded);
                        }
                        env->DeleteLocalRef(jname);
                    }
                    env->DeleteLocalRef(cl);
                }
            }
            env->DeleteLocalRef(clClass);
        }
    }
    if (local == nullptr) {
        if (attached) {
            vm->DetachCurrentThread();
        }
        return false;  // 瞬时失败：下次击杀重试
    }
    j.cls = static_cast<jclass>(env->NewGlobalRef(local));
    env->DeleteLocalRef(local);
    if (j.cls != nullptr) {
        j.evaluate = env->GetStaticMethodID(j.cls, "evaluateEntityLoot",
                                            "(Ljava/lang/String;II)[I");
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
            j.evaluate = nullptr;
        }
    }
    j.available = (j.cls != nullptr && j.evaluate != nullptr);
    if (!j.available && j.cls != nullptr) {
        env->DeleteGlobalRef(j.cls);
        j.cls = nullptr;
    }
    j.init_tried = j.available;
    if (attached) {
        vm->DetachCurrentThread();
    }
    return j.available;
}

// 玩家攻击战利品上下文（一次性，下一次 mc_mobs_player_attack 消费）。
int g_pending_loot_looting = 0;
int g_pending_loot_smelts = 0;

bool fetch_entity_loot(const char* entity_name, int looting, int smelts_loot,
                       std::vector<std::pair<int, int>>& out) {
    if (entity_name == nullptr || *entity_name == '\0') {
        return false;
    }
    MobLootJni& j = mob_loot_jni();
    if (j.vm == nullptr || j.cls == nullptr) {
        if (!mob_loot_java_init(j) || j.vm == nullptr || j.cls == nullptr ||
            j.evaluate == nullptr) {
            return false;
        }
    }
    JNIEnv* env = nullptr;
    bool attached = false;
    if (j.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_8) != JNI_OK) {
        if (j.vm->AttachCurrentThread(reinterpret_cast<void**>(&env), nullptr) != JNI_OK ||
            env == nullptr) {
            return false;
        }
        attached = true;
    }
    bool ok = false;
    jstring name = env->NewStringUTF(entity_name);
    if (name != nullptr) {
        jintArray arr = static_cast<jintArray>(env->CallStaticObjectMethod(
            j.cls, j.evaluate, name, static_cast<jint>(looting),
            static_cast<jint>(smelts_loot != 0 ? 2 : 0)));
        if (env->ExceptionCheck() == JNI_TRUE) {
            env->ExceptionClear();
            arr = nullptr;
        }
        if (arr != nullptr) {
            const jsize n = env->GetArrayLength(arr);
            if (n > 0) {
                std::vector<jint> buf(static_cast<std::size_t>(n));
                env->GetIntArrayRegion(arr, 0, n, buf.data());
                if (env->ExceptionCheck() == JNI_TRUE) {
                    env->ExceptionClear();
                } else {
                    for (jsize i = 0; i + 1 < n; i += 2) {
                        out.emplace_back(static_cast<int>(buf[i]),
                                         static_cast<int>(buf[i + 1]));
                    }
                    ok = true;
                }
            } else {
                ok = true;  // 表存在且求值为空
            }
            env->DeleteLocalRef(arr);
        }
        env->DeleteLocalRef(name);
    }
    if (attached) {
        j.vm->DetachCurrentThread();
    }
    return ok;
}

// 死亡掉落表（物品网络 registry id 来自 reference/mcdata/items.json）。
struct DropDef {
    const char* mob;
    int item_id;
    int min_count;
    int max_count;
};
constexpr DropDef kDrops[] = {
    {"zombie", 1114, 1, 2},        // rotten_flesh
    {"husk", 1114, 1, 2},
    {"drowned", 1114, 1, 2},
    {"zombie_villager", 1114, 1, 2},
    {"skeleton", 1083, 1, 2},      // bone
    {"skeleton", 895, 0, 2},       // arrow
    {"stray", 1083, 1, 2},
    {"wither_skeleton", 1083, 1, 2},
    {"creeper", 950, 1, 2},        // gunpowder
    {"spider", 948, 1, 2},         // string
    {"cave_spider", 948, 1, 2},
    {"spider", 1122, 0, 1},        // spider_eye
    {"enderman", 1115, 0, 1},      // ender_pearl
    {"cow", 1110, 1, 3},           // beef
    {"cow", 1017, 0, 2},           // leather
    {"pig", 983, 1, 3},            // porkchop
    {"sheep", 1264, 1, 2},         // mutton
    {"sheep", 213, 1, 1},          // white_wool
    {"chicken", 1112, 1, 1},       // chicken
    {"chicken", 949, 0, 2},        // feather
};

void spawn_drops_for(Mob& m, int looting, int smelts_loot) {
    if (g_store == nullptr || m.def == nullptr) return;
    if (!g_mob_loot) {
        // round 130: doMobLoot=false — 击杀照常结算（伤害/死亡/移除/击退），仅不生成击杀掉落物。
        log_mob("mob loot suppressed (doMobLoot=false) mob=%s", m.def->name);
        return;
    }
    // 第 31 轮：先按真实实体战利品表（数据包 + 模组 jar）求值；表不存在/含不支持字段时
    // 回退内置 kDrops（原版生物）或明确不掉落（模组生物）。
    // 第 33 轮：带入玩家主手抢夺等级 / smelts_loot（火焰附加）上下文。
    {
        std::vector<std::pair<int, int>> loot;
        if (fetch_entity_loot(m.def->name, looting, smelts_loot, loot)) {
            int spawned = 0;
            int items = 0;
            for (const auto& entry : loot) {
                if (entry.first <= 0 || entry.second <= 0) continue;
                const int slot = mc_itemdrop_spawn(g_store, m.x, m.y + 0.5, m.z,
                                                   entry.first, entry.second);
                if (slot < 0) {
                    log_mob("drop spawn failed mob=%s item=%d count=%d", m.def->name,
                            entry.first, entry.second);
                } else {
                    ++spawned;
                    items += entry.second;
                }
            }
            log_mob("mob drops from entity loot table type=%s stacks=%d/%zu items=%d "
                    "looting=%d smelts_loot=%d",
                    m.def->name, spawned, loot.size(), items, looting, smelts_loot);
            return;
        }
    }
    for (const DropDef& d : kDrops) {
        if (std::strcmp(d.mob, m.def->name) != 0) continue;
        int count = d.min_count;
        if (d.max_count > d.min_count) {
            count += static_cast<int>(rng_next() % static_cast<std::uint64_t>(d.max_count - d.min_count + 1));
        }
        if (count <= 0) continue;
        const int slot = mc_itemdrop_spawn(g_store, m.x, m.y + 0.5, m.z, d.item_id, count);
        if (slot < 0) {
            log_mob("drop spawn failed mob=%s item=%d count=%d", m.def->name, d.item_id, count);
        }
    }
}

int summon_impl(const char* type, double x, double y, double z, bool raw) {
    if (type == nullptr || *type == '\0') {
        set_error("missing entity type");
        return -3;
    }
    if (!(std::isfinite(x) && std::isfinite(y) && std::isfinite(z))) {
        set_error("coordinates must be finite");
        return -3;
    }
    const mc_mob_type_def* def = mc_mob_type_find(type);
    if (def == nullptr) {
        // 模组实体：完整 ns:path 在运行时类型表里查（不剥 minecraft: 前缀）。
        def = runtime_type_find(type);
    }
    if (def == nullptr) {
        char msg[192];
        std::snprintf(msg, sizeof(msg), "unknown entity type '%s'", type);
        set_error(msg);
        return -1;
    }
    if (g_store == nullptr) {
        set_error("mob subsystem not initialized (no store)");
        return -4;
    }
    if (!raw) {
        const int cx = static_cast<int>(std::floor(x)) >> 4;
        const int cz = static_cast<int>(std::floor(z)) >> 4;
        if (!mc_store_has_chunk(g_store, cx, cz)) {
            char err[128] = {0};
            (void)mc_store_load_chunk(g_store, cx, cz, err, sizeof(err));
        }
        if (!mc_store_has_chunk(g_store, cx, cz)) {
            set_error("chunk is not loaded at target position");
            return -5;
        }
    }
    if (g_count >= kMaxMobs) {
        set_error("mob capacity reached");
        return -2;
    }
    const int slot = mc_entity_spawn(1u, x, y, z, static_cast<double>(def->max_health));
    if (slot < 0) {
        set_error("entity pool full");
        return -2;
    }
    const std::uint32_t wire = mc_entity_id(slot);
    if (wire == 0u) {
        mc_entity_despawn(slot);
        set_error("failed to allocate entity id");
        return -2;
    }
    Mob& m = g_mobs[g_count];
    m = Mob{};
    m.active = true;
    m.wire_id = wire;
    m.pool_slot = slot;
    m.def = def;
    m.attack_damage = runtime_attack_damage_for(def);
    m.x = x;
    m.y = y;
    m.z = z;
    m.health = static_cast<double>(def->max_health);
    m.on_ground = false;
    g_mobs[g_count] = m;
    ++g_count;
    set_error("");
    log_mob("summon type=%s net=%d wire=%u slot=%d pos=(%.2f,%.2f,%.2f) hp=%.1f",
            def->name, def->id, wire, slot, x, y, z, m.health);
    return static_cast<int>(wire);
}

// 选择一个自然刷怪目标（hostile 以夜晚为主 / passive 白天；fast 模式忽略昼夜）。
bool pick_natural_type(bool night, bool fast, bool* out_hostile) {
    static const char* const kHostile[] = {"zombie", "skeleton", "creeper", "spider"};
    static const char* const kPassive[] = {"cow", "pig", "sheep", "chicken"};
    const bool hostile = fast ? ((rng_next() & 1u) != 0u) : night;
    *out_hostile = hostile;
    return mc_mob_type_find(hostile ? kHostile[rng_next() % 4] : kPassive[rng_next() % 4]) != nullptr;
}

int try_natural_spawn(mc_chunk_store* store, const mc_mob_player& p, bool fast, int64_t day_time,
                      int* hostile_near, int* passive_near) {
    const bool night = (day_time >= 13000 && day_time < 23000);
    if (!fast && !night && (rng_next() % 4u) != 0u) {
        return 0;  // 白天降低尝试频率（避免每 20 tick 必刷）
    }
    for (int attempt = 0; attempt < 8; ++attempt) {
        const double angle = rng_unit() * 6.283185307179586;
        const double dist = fast ? (3.0 + rng_unit() * 4.0) : (14.0 + rng_unit() * 26.0);
        const int x = static_cast<int>(std::floor(p.x + std::cos(angle) * dist));
        const int z = static_cast<int>(std::floor(p.z + std::sin(angle) * dist));
        if (!mc_store_has_chunk(store, x >> 4, z >> 4)) continue;
        int sy = 0;
        if (!find_surface(store, x, z, &sy)) continue;
        bool hostile = false;
        if (!pick_natural_type(night, fast, &hostile)) continue;
        if (hostile && *hostile_near >= (fast ? 6 : kHostileCapPerPlayer)) return 0;
        if (!hostile && *passive_near >= (fast ? 4 : kPassiveCapPerPlayer)) return 0;
        const char* const type = hostile
            ? ([](void) -> const char* {
                  static const char* const kH[] = {"zombie", "skeleton", "creeper", "spider"};
                  return kH[rng_next() % 4];
              })()
            : ([](void) -> const char* {
                  static const char* const kP[] = {"cow", "pig", "sheep", "chicken"};
                  return kP[rng_next() % 4];
              })();
        // 生成前检查该处没有已占用的 mob（避免叠加）。
        bool occupied = false;
        for (int i = 0; i < g_count; ++i) {
            if (!g_mobs[i].active) continue;
            if (std::fabs(g_mobs[i].x - (x + 0.5)) < 0.9 &&
                std::fabs(g_mobs[i].z - (z + 0.5)) < 0.9 &&
                std::fabs(g_mobs[i].y - sy) < 1.5) {
                occupied = true;
                break;
            }
        }
        if (occupied) continue;
        const int wire = summon_impl(type, x + 0.5, sy, z + 0.5, true);
        if (wire > 0) {
            if (hostile) ++(*hostile_near); else ++(*passive_near);
            return 1;
        }
    }
    return 0;
}

// ---- 存档持久化辅助（mobs.dat；第 35 轮） ------------------------------------------
// 文件格式（本机字节序；小端 x64/arm64）：magic "MCMOBS1\n" (8B) + u32 count +
//   count 条记录：u16 name_len + name(utf8) + i32 net_type + f64 x,y,z,vx,vy,vz +
//   f32 yaw,pitch + f64 health + i32 age_ticks, attack_cooldown + u8 on_ground。
constexpr char kMobsFileMagic[8] = {'M', 'C', 'M', 'O', 'B', 'S', '1', '\n'};

std::string mobs_dat_path(const char* world_dir) {
    if (world_dir == nullptr || *world_dir == '\0') return {};
    std::string dir(world_dir);
    while (dir.size() > 1u && (dir.back() == '/' || dir.back() == '\\')) dir.pop_back();
    return dir + "/mobs.dat";
}

template <typename T>
bool mobs_write_raw(std::ofstream& out, const T& value) {
    out.write(reinterpret_cast<const char*>(&value), sizeof(T));
    return out.good();
}

template <typename T>
bool mobs_read_raw(std::ifstream& in, T& value) {
    in.read(reinterpret_cast<char*>(&value), sizeof(T));
    return in.good();
}
}  // namespace

extern "C" {

int mc_mobs_init(struct mc_chunk_store* store) {
    g_count = 0;
    for (auto& m : g_mobs) m = Mob{};
    g_store = store;
    g_rng = 0x9E3779B97F4A7C15ULL;
    g_last_error[0] = '\0';
    g_attacks.clear();
    if (!g_spawn_fast_env_read) {
        g_spawn_fast_env_read = true;
        const char* v = std::getenv("MCCHAJIAN_MOBS_SPAWN_FAST");
        g_spawn_fast = (v != nullptr && v[0] == '1');
        const char* d = std::getenv("MCCHAJIAN_MOBS_DISABLE");
        g_natural_spawning = !(d != nullptr && d[0] == '1');
    }
    return 0;
}

void mc_mobs_shutdown(void) {
    for (int i = 0; i < g_count; ++i) {
        if (g_mobs[i].active && g_mobs[i].pool_slot >= 0) {
            mc_entity_despawn(g_mobs[i].pool_slot);
        }
    }
    g_count = 0;
    for (auto& m : g_mobs) m = Mob{};
    g_attacks.clear();
    g_store = nullptr;
}

int mc_mobs_save(const char* world_dir) {
    const std::string path = mobs_dat_path(world_dir);
    if (path.empty()) return -1;
    std::vector<const Mob*> alive;
    alive.reserve(static_cast<std::size_t>(g_count));
    for (int i = 0; i < g_count; ++i) {
        if (g_mobs[i].active && g_mobs[i].def != nullptr) alive.push_back(&g_mobs[i]);
    }
    const std::string tmp = path + ".tmp";
    {
        std::ofstream out(tmp, std::ios::binary | std::ios::trunc);
        if (!out) return -1;
        out.write(kMobsFileMagic, sizeof(kMobsFileMagic));
        const std::uint32_t count = static_cast<std::uint32_t>(alive.size());
        if (!mobs_write_raw(out, count)) {
            out.close();
            std::error_code rm_ec;
            std::filesystem::remove(tmp, rm_ec);
            return -1;
        }
        for (const Mob* m : alive) {
            const std::string name = (m->def->name != nullptr) ? std::string(m->def->name) : "";
            const std::uint16_t name_len = static_cast<std::uint16_t>(
                name.size() > 240u ? 240u : name.size());
            if (!mobs_write_raw(out, name_len)) return -1;
            out.write(name.data(), static_cast<std::streamsize>(name_len));
            if (!out.good()) return -1;
            const std::int32_t net_type = static_cast<std::int32_t>(m->def->id);
            if (!mobs_write_raw(out, net_type)) return -1;
            for (const double v : {m->x, m->y, m->z, m->vx, m->vy, m->vz, m->health}) {
                if (!mobs_write_raw(out, v)) return -1;
            }
            for (const float v : {m->yaw, m->pitch}) {
                if (!mobs_write_raw(out, v)) return -1;
            }
            for (const std::int32_t v : {m->age_ticks, m->attack_cooldown}) {
                if (!mobs_write_raw(out, v)) return -1;
            }
            const std::uint8_t grounded = m->on_ground ? 1u : 0u;
            if (!mobs_write_raw(out, grounded)) return -1;
        }
        out.flush();
        if (!out.good()) {
            out.close();
            std::error_code rm_ec;
            std::filesystem::remove(tmp, rm_ec);
            return -1;
        }
    }
    std::error_code ec;
    std::filesystem::rename(tmp, path, ec);
    if (ec) {
        std::error_code rm_ec;
        std::filesystem::remove(path, rm_ec);
        ec.clear();
        std::filesystem::rename(tmp, path, ec);
        if (ec) {
            std::error_code tmp_ec;
            std::filesystem::remove(tmp, tmp_ec);
            return -1;
        }
    }
    log_mob("saved %zu mob(s) -> %s", alive.size(), path.c_str());
    return static_cast<int>(alive.size());
}

int mc_mobs_load(const char* world_dir) {
    const std::string path = mobs_dat_path(world_dir);
    if (path.empty()) return 0;
    std::ifstream in(path, std::ios::binary);
    if (!in) return 0;  // 无存档：正常运行（首次启动）
    char magic[8] = {0};
    in.read(magic, sizeof(magic));
    if (!in.good() || std::memcmp(magic, kMobsFileMagic, sizeof(kMobsFileMagic)) != 0) {
        return -1;
    }
    std::uint32_t count = 0;
    if (!mobs_read_raw(in, count)) return -1;
    if (count > static_cast<std::uint32_t>(kMaxMobs) * 4u) return -1;  // 损坏防护
    int restored = 0;
    int skipped = 0;
    for (std::uint32_t i = 0; i < count; ++i) {
        std::uint16_t name_len = 0;
        if (!mobs_read_raw(in, name_len) || name_len > 240u) break;
        std::string name(static_cast<std::size_t>(name_len), '\0');
        in.read(&name[0], static_cast<std::streamsize>(name_len));
        if (!in.good()) break;
        std::int32_t net_type = 0;
        double x = 0.0, y = 0.0, z = 0.0, vx = 0.0, vy = 0.0, vz = 0.0, health = 0.0;
        float yaw = 0.0f, pitch = 0.0f;
        std::int32_t age_ticks = 0, attack_cooldown = 0;
        std::uint8_t grounded = 0;
        if (!mobs_read_raw(in, net_type)) break;
        bool record_ok = true;
        for (double* v : {&x, &y, &z, &vx, &vy, &vz, &health}) {
            if (!mobs_read_raw(in, *v)) { record_ok = false; break; }
        }
        if (record_ok) {
            for (float* v : {&yaw, &pitch}) {
                if (!mobs_read_raw(in, *v)) { record_ok = false; break; }
            }
        }
        if (record_ok) {
            for (std::int32_t* v : {&age_ticks, &attack_cooldown}) {
                if (!mobs_read_raw(in, *v)) { record_ok = false; break; }
            }
        }
        if (record_ok && !mobs_read_raw(in, grounded)) record_ok = false;
        if (!record_ok) break;
        if (!(std::isfinite(x) && std::isfinite(y) && std::isfinite(z)
              && std::isfinite(vx) && std::isfinite(vy) && std::isfinite(vz)
              && std::isfinite(health) && std::isfinite(yaw) && std::isfinite(pitch))) {
            ++skipped;
            log_mob("load skip name=%s pos=(%.1f,%.1f,%.1f) reason=non-finite",
                    name.c_str(), x, y, z);
            continue;
        }
        const mc_mob_type_def* def = mc_mob_type_find(name.c_str());
        if (def == nullptr) def = runtime_type_find(name.c_str());
        if (def == nullptr) def = mc_mobs_type_by_id(net_type);
        if (def == nullptr) {
            ++skipped;
            log_mob("load skip name=%s net=%d pos=(%.1f,%.1f,%.1f) reason=unknown-type",
                    name.c_str(), static_cast<int>(net_type), x, y, z);
            continue;
        }
        if (g_store == nullptr || g_count >= kMaxMobs) {
            ++skipped;
            log_mob("load skip name=%s pos=(%.1f,%.1f,%.1f) reason=%s", name.c_str(), x, y, z,
                    g_store == nullptr ? "not-initialized" : "mob-capacity");
            continue;
        }
        // 恢复前确保所在区块可用：生物可能游荡进 lazy chunk（不在启动预装 4×4 网格内，
        // 运行期按需装载过）；启动时先按需从 region 装载该区块（失败则尝试世界生成），
        // 仍不可用才跳过（避免无地形上下文落池后重力下坠/移除）。
        {
            const int rcx = static_cast<int>(std::floor(x)) >> 4;
            const int rcz = static_cast<int>(std::floor(z)) >> 4;
            if (!mc_store_has_chunk(g_store, rcx, rcz)) {
                char chunk_err[160] = {0};
                (void)mc_store_load_chunk(g_store, rcx, rcz, chunk_err, sizeof(chunk_err));
            }
            if (!mc_store_has_chunk(g_store, rcx, rcz)) {
                ++skipped;
                log_mob("load skip name=%s pos=(%.1f,%.1f,%.1f) reason=chunk-unavailable(%d,%d)",
                        name.c_str(), x, y, z, rcx, rcz);
                continue;
            }
        }
        const double hp = std::max(1.0, std::min(static_cast<double>(def->max_health), health));
        const int slot = mc_entity_spawn(1u, x, y, z, static_cast<double>(def->max_health));
        if (slot < 0) {
            ++skipped;
            log_mob("load skip name=%s pos=(%.1f,%.1f,%.1f) reason=entity-pool-full",
                    name.c_str(), x, y, z);
            continue;
        }
        const std::uint32_t wire = mc_entity_id(slot);
        if (wire == 0u) {
            mc_entity_despawn(slot);
            ++skipped;
            log_mob("load skip name=%s pos=(%.1f,%.1f,%.1f) reason=wire-alloc-failed",
                    name.c_str(), x, y, z);
            continue;
        }
        Mob& m = g_mobs[g_count];
        m = Mob{};
        m.active = true;
        m.wire_id = wire;
        m.pool_slot = slot;
        m.def = def;
        m.attack_damage = runtime_attack_damage_for(def);
        m.x = x;
        m.y = y;
        m.z = z;
        m.vx = vx;
        m.vy = vy;
        m.vz = vz;
        m.yaw = yaw;
        m.pitch = pitch;
        m.health = hp;
        m.age_ticks = std::max(0, age_ticks);
        m.attack_cooldown = std::max(0, attack_cooldown);
        m.on_ground = grounded != 0u;
        g_mobs[g_count] = m;
        ++g_count;
        mc_entity_set_health(slot, hp);
        ++restored;
    }
    if (skipped > 0) {
        log_mob("load skipped %d mob(s) (unknown type / corrupt / capacity)", skipped);
    }
    log_mob("loaded %d mob(s) from %s", restored, path.c_str());
    return restored;
}

void mc_mobs_set_attack_loot_context(int looting, int smelts_loot) {
    g_pending_loot_looting = looting < 0 ? 0 : (looting > 255 ? 255 : looting);
    g_pending_loot_smelts = smelts_loot != 0 ? 1 : 0;
}

void mc_mobs_set_spawn_fast(int enabled) {
    g_spawn_fast = enabled != 0;
    g_spawn_fast_env_read = true;
}

void mc_mobs_set_natural_spawning(int enable) {
    g_natural_spawning = enable != 0;
    g_spawn_fast_env_read = true;  // 显式设置后禁止 init 用 env 覆盖
}

int mc_mobs_natural_spawning(void) {
    return g_natural_spawning ? 1 : 0;
}

void mc_mobs_set_loot_enabled(int enable) {
    g_mob_loot = enable != 0;
}

int mc_mobs_loot_enabled(void) {
    return g_mob_loot ? 1 : 0;
}

// 运行时模组实体类型登记：返回分配的 network entity_type id（>0）；失败 <=0。
// 幂等：同名已登记返回已有 id。name 必须是带命名空间的完整 id（ns:path）。
int mc_mobs_register_runtime_type(const char* name, float width, float height,
                                  float max_health, int32_t hostile) {
    if (name == nullptr || *name == '\0' || std::strchr(name, ':') == nullptr) {
        return -1;
    }
    if (!(width > 0.0f) || !(height > 0.0f) || !(max_health > 0.0f) ||
        !std::isfinite(width) || !std::isfinite(height) || !std::isfinite(max_health)) {
        return -1;
    }
    const int32_t hostile_flag = hostile != 0 ? 1 : 0;
    std::lock_guard<std::mutex> lock(g_runtime_types_mutex);
    for (const auto& r : g_runtime_types) {
        if (r.name == name) return r.def.id;
    }
    // 原版 157 + 运行时上限 4096；net id 必须为正且 VarInt 安全（远小于 2^31）。
    if (g_runtime_types.size() >= 4096u) return -1;
    const int base = runtime_mob_type_base();
    const int net = base + static_cast<int>(g_runtime_types.size());
    if (net <= 0 || net > 0x7FFFFFF) return -1;
    RuntimeMobType& entry = g_runtime_types.emplace_back();
    entry.name = name;
    entry.def.id = net;
    entry.def.name = entry.name.c_str();
    entry.def.width = width;
    entry.def.height = height;
    entry.def.max_health = max_health;
    entry.def.hostile = hostile_flag;
    log_mob("runtime mob type registered name=%s net=%d size=%.2fx%.2f hp=%.1f hostile=%d",
            entry.name.c_str(), net, static_cast<double>(width), static_cast<double>(height),
            static_cast<double>(max_health), static_cast<int>(hostile_flag));
    return net;
}

int mc_mobs_set_runtime_type_attributes(const char* name, float max_health,
                                        float attack_damage) {
    if (name == nullptr || *name == '\0' || std::strchr(name, ':') == nullptr) return 0;
    if (!(max_health >= 1.0f) || !(max_health <= 1024.0f) || !std::isfinite(max_health) ||
        !(attack_damage >= 0.0f) || !(attack_damage <= 2048.0f) ||
        !std::isfinite(attack_damage)) {
        return 0;
    }
    std::lock_guard<std::mutex> lock(g_runtime_types_mutex);
    for (auto& r : g_runtime_types) {
        if (r.name != name) continue;
        r.def.max_health = max_health;
        r.attack_damage = attack_damage;
        log_mob("runtime mob attributes name=%s hp=%.2f attack=%.2f", name,
                static_cast<double>(max_health), static_cast<double>(attack_damage));
        return 1;
    }
    return 0;
}

// 运行时模组类型的近战伤害（查不到=原版/未回填 → 3.0，与 kAttackDamageMilli 一致）。
float runtime_attack_damage_for(const mc_mob_type_def* def) {
    if (def == nullptr) return static_cast<float>(kAttackDamageMilli) / 1000.0f;
    std::lock_guard<std::mutex> lock(g_runtime_types_mutex);
    for (const auto& r : g_runtime_types) {
        if (&r.def == def || r.name == def->name) return r.attack_damage;
    }
    return static_cast<float>(kAttackDamageMilli) / 1000.0f;
}

// 先原版后运行时（acceptor 的受伤音效/显示名/碰撞箱查询走这里）。
const struct mc_mob_type_def* mc_mobs_type_by_id(int32_t net_type) {
    if (const mc_mob_type_def* vanilla = mc_mob_type_by_id(net_type)) {
        return vanilla;
    }
    std::lock_guard<std::mutex> lock(g_runtime_types_mutex);
    for (const auto& r : g_runtime_types) {
        if (r.def.id == net_type) return &r.def;
    }
    return nullptr;
}

int mc_mobs_summon(const char* type, double x, double y, double z) {
    return summon_impl(type, x, y, z, false);
}

int mc_mobs_summon_raw(const char* type, double x, double y, double z, double health) {
    const int wire = summon_impl(type, x, y, z, true);
    if (wire > 0 && health > 0.0) {
        const int idx = find_mob_by_wire(static_cast<std::uint32_t>(wire));
        if (idx >= 0 && g_mobs[idx].pool_slot >= 0) {
            g_mobs[idx].health = health;
            mc_entity_set_health(g_mobs[idx].pool_slot, health);
        }
    }
    return wire;
}

const char* mc_mobs_last_error(void) {
    return g_last_error;
}

int mc_mobs_count(void) {
    return g_count;
}

int mc_mobs_snapshot(struct mc_mob_view* out, int max) {
    if (out == nullptr || max <= 0) return 0;
    int n = 0;
    for (int i = 0; i < g_count && n < max; ++i) {
        const Mob& m = g_mobs[i];
        if (!m.active) continue;
        mc_mob_view& v = out[n++];
        std::memset(&v, 0, sizeof(v));
        v.wire_id = m.wire_id;
        v.pool_slot = m.pool_slot;
        v.net_type = m.def != nullptr ? m.def->id : 0;
        v.hostile = m.def != nullptr ? m.def->hostile : 0;
        v.x = m.x;
        v.y = m.y;
        v.z = m.z;
        v.vx = m.vx;
        v.vy = m.vy;
        v.vz = m.vz;
        v.yaw = m.yaw;
        v.pitch = m.pitch;
        v.health = m.health;
        v.flags = 0u;
        if (m.on_ground) v.flags |= MC_MOB_FLAG_ON_GROUND;
        if (m.def != nullptr && m.def->hostile) v.flags |= MC_MOB_FLAG_HOSTILE;
        if (m.hurt_this_tick) v.flags |= MC_MOB_FLAG_HURT;
        if (m.health <= 0.0) v.flags |= MC_MOB_FLAG_DEAD;
    }
    return n;
}

int mc_mobs_take_player_attacks(struct mc_mob_attack_event* out, int max) {
    if (out == nullptr || max <= 0) {
        g_attacks.clear();
        return 0;
    }
    const int n = static_cast<int>(std::min<std::size_t>(g_attacks.size(), static_cast<std::size_t>(max)));
    for (int i = 0; i < n; ++i) out[i] = g_attacks[static_cast<std::size_t>(i)];
    g_attacks.erase(g_attacks.begin(), g_attacks.begin() + n);
    return n;
}

int mc_mobs_pool_slot_of_wire(std::uint32_t wire_id) {
    const int idx = find_mob_by_wire(wire_id);
    return idx >= 0 ? g_mobs[idx].pool_slot : -1;
}

int mc_mobs_wire_alive(std::uint32_t wire_id) {
    return find_mob_by_wire(wire_id) >= 0 ? 1 : 0;
}

int mc_mobs_net_type(std::uint32_t wire_id) {
    const int idx = find_mob_by_wire(wire_id);
    return (idx >= 0 && g_mobs[idx].def != nullptr) ? g_mobs[idx].def->id : 0;
}

double mc_mobs_wire_x(std::uint32_t wire_id) {
    const int idx = find_mob_by_wire(wire_id);
    return idx >= 0 ? g_mobs[idx].x : 0.0;
}

double mc_mobs_wire_y(std::uint32_t wire_id) {
    const int idx = find_mob_by_wire(wire_id);
    return idx >= 0 ? g_mobs[idx].y : 0.0;
}

double mc_mobs_wire_z(std::uint32_t wire_id) {
    const int idx = find_mob_by_wire(wire_id);
    return idx >= 0 ? g_mobs[idx].z : 0.0;
}

int mc_mobs_player_attack(struct mc_bridge* bridge, std::uint32_t target_wire_id,
                          int attacker_pool_slot, double damage,
                          double ax, double ay, double az,
                          double* out_health, int* out_killed, int* out_slot) {
    (void)ax;
    (void)ay;
    (void)az;
    if (out_health != nullptr) *out_health = 0.0;
    if (out_killed != nullptr) *out_killed = 0;
    if (out_slot != nullptr) *out_slot = -1;
    // 第 33 轮：一次性消费攻击者的主手战利品上下文（抢夺 / smelts_loot）。
    const int loot_looting = g_pending_loot_looting;
    const int loot_smelts = g_pending_loot_smelts;
    g_pending_loot_looting = 0;
    g_pending_loot_smelts = 0;
    const int idx = find_mob_by_wire(target_wire_id);
    if (idx < 0) return 0;
    Mob& m = g_mobs[idx];
    if (m.pool_slot < 0 || attacker_pool_slot < 0) return -1;
    if (out_slot != nullptr) *out_slot = m.pool_slot;
    const int rc = mc_combat_attack(bridge, attacker_pool_slot, m.pool_slot,
                                    static_cast<float>(damage));
    if (rc == MC_COMBAT_IMMUNE || rc == MC_COMBAT_DEAD || rc == MC_COMBAT_INVULNERABLE) {
        return 0;
    }
    if (rc != MC_COMBAT_HIT && rc != MC_COMBAT_KILL) {
        return -1;
    }
    m.hurt_this_tick = true;
    m.hurt_ticks = 10;
    m.health = mc_entity_health(m.pool_slot);
    // 被攻击后立刻把目标切到攻击者玩家（若攻击者正是玩家槽，由 acceptor 传入的
    // target 选择在下一 tick 重新评估；这里不做额外状态）。
    const bool killed = (rc == MC_COMBAT_KILL) || (m.health <= 0.0);
    if (killed) {
        m.health = 0.0;
        if (out_health != nullptr) *out_health = 0.0;
        if (out_killed != nullptr) *out_killed = 1;
        // 先记下位置/类型供掉落与快照；remove 会清状态。
        const double dx = m.x, dy = m.y, dz = m.z;
        Mob dead = m;
        spawn_drops_for(dead, loot_looting, loot_smelts);
        log_mob("mob killed type=%s wire=%u pos=(%.2f,%.2f,%.2f) drops spawned",
                dead.def ? dead.def->name : "?", dead.wire_id, dx, dy, dz);
        remove_mob_at(idx);
        return 2;
    }
    if (out_health != nullptr) *out_health = m.health;
    log_mob("mob hurt type=%s wire=%u hp=%.2f", m.def ? m.def->name : "?", m.wire_id, m.health);
    return 1;
}

void mc_mobs_tick(std::uint64_t tick_index, struct mc_chunk_store* store,
                  const struct mc_mob_player* players, int player_count,
                  int64_t day_time) {
    if (store == nullptr) return;
    g_store = store;
    g_attacks.clear();
    if (g_count == 0 && (players == nullptr || player_count <= 0)) {
        return;  // 无玩家、无 mob：零成本
    }

    // 1) 自然刷怪（受上限约束；默认 20 tick 一次；fast 模式每 tick）。
    if (g_natural_spawning && players != nullptr && player_count > 0 && g_count < kTotalCap &&
        (g_spawn_fast || (tick_index % 20u) == 0u)) {
        for (int pi = 0; pi < player_count; ++pi) {
            const mc_mob_player& p = players[pi];
            int hostile_near = 0, passive_near = 0;
            for (int i = 0; i < g_count; ++i) {
                if (!g_mobs[i].active) continue;
                const double dx = g_mobs[i].x - p.x;
                const double dz = g_mobs[i].z - p.z;
                if (dx * dx + dz * dz > 64.0 * 64.0) continue;
                if (g_mobs[i].def && g_mobs[i].def->hostile) ++hostile_near;
                else ++passive_near;
            }
            if (g_count >= kTotalCap) break;
            if (try_natural_spawn(store, p, g_spawn_fast, day_time, &hostile_near, &passive_near) > 0) {
                log_mob("natural spawn tick=%llu player=%d count=%d",
                        static_cast<unsigned long long>(tick_index), p.entity_id, g_count);
                if (g_spawn_fast) break;  // fast 模式每 tick 最多 1 只，便于观察
            }
        }
    }

    // 2) 逐 mob 推进 AI / 物理 / 近战。
    for (int i = g_count - 1; i >= 0; --i) {
        Mob& m = g_mobs[i];
        if (!m.active) continue;
        ++m.age_ticks;
        m.hurt_this_tick = false;
        if (m.hurt_ticks > 0) --m.hurt_ticks;
        if (m.attack_cooldown > 0) --m.attack_cooldown;

        // 目标：最近的在 16 格内的玩家（仅 hostile）。
        std::int32_t target_id = 0;
        double target_dx = 0.0, target_dz = 0.0, target_dist = 1e9;
        double nearest_any = 1e9;
        if (players != nullptr) {
            for (int pi = 0; pi < player_count; ++pi) {
                const double dx = players[pi].x - m.x;
                const double dz = players[pi].z - m.z;
                const double d2 = dx * dx + dz * dz;
                if (d2 < nearest_any) nearest_any = d2;
                if (m.def != nullptr && m.def->hostile && d2 <= kAggroRange * kAggroRange &&
                    d2 < target_dist * target_dist) {
                    target_dist = std::sqrt(d2);
                    target_id = players[pi].entity_id;
                    target_dx = dx;
                    target_dz = dz;
                }
            }
        }
        m.target_player = target_id;

        double move_dx = 0.0, move_dz = 0.0, speed = 0.0;
        if (target_id != 0 && target_dist > 1.0e-6) {
            move_dx = target_dx / target_dist;
            move_dz = target_dz / target_dist;
            speed = 0.14;
            if (target_dist <= kAttackReach && m.attack_cooldown <= 0) {
                mc_mob_attack_event ev{};
                ev.wire_id = m.wire_id;
                ev.pool_slot = m.pool_slot;
                ev.target_player_entity_id = target_id;
                ev.damage = static_cast<double>(m.attack_damage > 0.0f
                        ? m.attack_damage
                        : static_cast<float>(kAttackDamageMilli) / 1000.0f);
                ev.x = m.x;
                ev.y = m.y;
                ev.z = m.z;
                g_attacks.push_back(ev);
                m.attack_cooldown = kAttackCooldown;
                log_mob("mob attack wire=%u -> player=%d dmg=%.2f", m.wire_id, target_id, ev.damage);
            }
        } else {
            // 游荡：每 60..120 tick 换一次方向。
            if (m.wander_ticks <= 0) {
                const double a = rng_unit() * 6.283185307179586;
                m.wander_dx = std::cos(a);
                m.wander_dz = std::sin(a);
                m.wander_ticks = 60 + static_cast<int>(rng_next() % 61u);
            }
            --m.wander_ticks;
            move_dx = m.wander_dx;
            move_dz = m.wander_dz;
            speed = 0.06;
        }

        // 水平移动 + 1 格台阶/碰撞检查（脚部/身体两格）。
        if (speed > 0.0) {
            const double step = speed;
            const double cand_x = m.x + move_dx * step;
            const double cand_z = m.z + move_dz * step;
            const int fy = static_cast<int>(std::floor(m.y + 0.01));
            const auto can_stand = [&](double cx, double cz, int base_y) {
                const int bx = static_cast<int>(std::floor(cx));
                const int bz = static_cast<int>(std::floor(cz));
                return !solid_at(store, bx, base_y, bz) && !solid_at(store, bx, base_y + 1, bz);
            };
            if (can_stand(cand_x, cand_z, fy)) {
                m.x = cand_x;
                m.z = cand_z;
            } else if (can_stand(cand_x, cand_z, fy + 1) && !solid_at(store, static_cast<int>(std::floor(cand_x)), fy, static_cast<int>(std::floor(cand_z)))) {
                // 上一格台阶：脚部原格与目标上方两格均可通行。
                m.y += 1.0;
                m.x = cand_x;
                m.z = cand_z;
            } else if (can_stand(cand_x, m.z, fy)) {
                m.x = cand_x;
            } else if (can_stand(m.x, cand_z, fy)) {
                m.z = cand_z;
            } else {
                m.wander_ticks = 0;  // 撞墙：重新选方向
            }
            if (std::fabs(move_dx) > 1.0e-6 || std::fabs(move_dz) > 1.0e-6) {
                // Minecraft yaw：0 = +Z（南），90 = -X（西）。
                m.yaw = static_cast<float>(std::atan2(-move_dx, move_dz) * 180.0 / 3.141592653589793);
            }
        }

        // 重力/落地。
        {
            const int bx = static_cast<int>(std::floor(m.x));
            const int bz = static_cast<int>(std::floor(m.z));
            const int below = static_cast<int>(std::floor(m.y - 0.001));
            const bool supported = solid_at(store, bx, below, bz);
            if (supported) {
                const double ground = static_cast<double>(below) + 1.0;
                if (m.y > ground + 0.02) {
                    m.vy = 0.0;
                    m.y = std::max(m.y - 0.25, ground);
                } else {
                    m.y = ground;
                    m.vy = 0.0;
                }
                m.on_ground = true;
            } else {
                if (m.vy > -1.2) m.vy -= 0.08;
                m.y += m.vy;
                m.on_ground = false;
            }
            if (m.y < -70.0) {
                log_mob("mob fell out of world wire=%u", m.wire_id);
                remove_mob_at(i);
                continue;
            }
        }

        // 远距消失（64 格内无玩家连续 600 tick）。
        if (m.age_ticks > 200 && nearest_any > kDespawnRange * kDespawnRange) {
            ++m.out_of_range_ticks;
            if (m.out_of_range_ticks > kDespawnTicks) {
                log_mob("mob despawn (out of range) wire=%u", m.wire_id);
                remove_mob_at(i);
                continue;
            }
        } else {
            m.out_of_range_ticks = 0;
        }

        // 同步实体池权威坐标/血量（战斗侧车/拾取等按槽读取）。
        if (m.pool_slot >= 0) {
            pool_write_position(m.pool_slot, m.x, m.y, m.z);
            mc_entity_set_health(m.pool_slot, m.health);
        }
    }
}

// ---------------------------------------------------------------- 探针
// 不依赖 acceptor/网络：直接验证类型表、summon、追踪移动、近战事件、
// 玩家攻击致死+掉落、自然刷怪与远距消失（用临时 store，不写 fixture）。
int mc_mobs_probe_run(struct mc_chunk_store* store) {
    std::printf("[mobs-probe] start store=%s\n", store != nullptr ? "yes" : "no");
    if (store == nullptr) {
        std::printf("[mobs-probe] FAIL: no store attached\n");
        return 1;
    }
    int fail = 0;
    auto check = [&](const char* name, bool ok, const char* detail) {
        std::printf("[mobs-probe] %s %s (%s)\n", ok ? "PASS" : "FAIL", name, detail ? detail : "");
        if (!ok) ++fail;
    };

    (void)mc_mobs_init(store);
    mc_mobs_set_spawn_fast(0);
    // 1) 类型表
    size_t type_count = 0;
    const mc_mob_type_def* types = mc_mob_types_table(&type_count);
    const mc_mob_type_def* zd = mc_mob_type_find("zombie");
    check("types", types != nullptr && type_count == 157 && zd != nullptr && zd->id == 150,
          "157 types, zombie net id 150");

    // 2) 地面与 summon
    int surf = 0;
    const bool has_surface = find_surface(store, 8, 8, &surf);
    check("surface", has_surface && surf > -64, has_surface ? "found standable surface at (8,8)" : "no surface at (8,8)");
    if (!has_surface) {
        mc_mobs_shutdown();
        return 1;
    }
    const int wire = mc_mobs_summon("zombie", 8.5, static_cast<double>(surf), 8.5);
    mc_mob_view views[8] = {};
    const int n0 = mc_mobs_snapshot(views, 8);
    check("summon", wire > 0 && n0 == 1 && views[0].net_type == 150 && views[0].health == 20.0 &&
                       views[0].pool_slot >= 0,
          "wire>0, snapshot zombie net=150 hp=20");
    if (wire <= 0) {
        mc_mobs_shutdown();
        return 1;
    }

    // 3) 追踪移动：玩家在东侧 10 格
    mc_mob_player player{};
    player.entity_id = 1001;
    player.x = 18.5;
    player.y = static_cast<double>(surf);
    player.z = 8.5;
    const double start_x = views[0].x;
    for (int t = 0; t < 40; ++t) {
        mc_mobs_tick(static_cast<std::uint64_t>(100 + t), store, &player, 1, 6000);
    }
    int n1 = mc_mobs_snapshot(views, 8);
    const bool moved = n1 == 1 && views[0].x > start_x + 1.0;
    check("chase", moved, "mob moved toward player (>1 block in 40 ticks)");
    if (n1 == 1) {
        std::printf("[mobs-probe] info chase x %.2f -> %.2f\n", start_x, views[0].x);
    }

    // 4) 近战攻击事件：把玩家放到 mob 旁边
    mc_mob_attack_event attacks[8] = {};
    int attack_seen = 0;
    for (int t = 0; t < 80 && attack_seen == 0; ++t) {
        mc_mobs_snapshot(views, 8);
        if (n1 != 1) break;
        player.x = views[0].x + 1.0;
        player.z = views[0].z;
        mc_mobs_tick(static_cast<std::uint64_t>(200 + t), store, &player, 1, 6000);
        n1 = mc_mobs_snapshot(views, 8);
        const int got = mc_mobs_take_player_attacks(attacks, 8);
        if (got > 0) {
            attack_seen = got;
            break;
        }
    }
    check("melee", attack_seen > 0 && attacks[0].target_player_entity_id == 1001 &&
                       attacks[0].damage >= 2.0 && attacks[0].pool_slot >= 0,
          "mob emitted melee attack event vs player");

    // 5) 玩家攻击 mob：5 点 x4（推进 host tick 越过无敌帧）→ 死亡 + 掉落
    mc_bridge* bridge = mc_bridge_create(64, 64);
    int killed_rc = 0;
    double last_hp = 0.0;
    bool dropped = false;
    if (bridge != nullptr) {
        mc_bridge_set_current(bridge);
        mc_bridge_begin_tick(bridge, 1);
        mc_mobs_snapshot(views, 8);
        if (n1 >= 1) {
            const int attacker_slot = mc_entity_spawn(0u, views[0].x - 1.0, views[0].y, views[0].z, 20.0);
            for (int hit = 0; hit < 6; ++hit) {
                mc_bridge_begin_tick(bridge, static_cast<std::uint64_t>(2 + hit * 12));
                mc_mob_view cur[8] = {};
                const int cn = mc_mobs_snapshot(cur, 8);
                if (cn <= 0) break;
                const std::uint32_t target_wire = cur[0].wire_id;
                const int before_active = mc_itemdrop_active_count();
                int out_killed = 0, out_slot = -1;
                const int rc = mc_mobs_player_attack(bridge, target_wire, attacker_slot, 5.0,
                                                     views[0].x - 1.0, views[0].y, views[0].z,
                                                     &last_hp, &out_killed, &out_slot);
                if (rc == 2) {
                    killed_rc = 2;
                    dropped = mc_itemdrop_active_count() > before_active;
                    break;
                }
                if (rc == 1) killed_rc = 1;
            }
            mc_entity_despawn(attacker_slot);
        }
        mc_bridge_set_current(nullptr);
        mc_bridge_destroy(bridge);
    }
    check("player-kill", killed_rc == 2 && dropped, "mob killed by player attack and dropped item entity");

    // 6) 自然刷怪 + doMobSpawning 门控（fast 模式，玩家在 (8.5, surf, 8.5)）
    (void)mc_mobs_init(store);
    mc_mobs_set_spawn_fast(1);
    player.x = 8.5;
    player.y = static_cast<double>(surf);
    player.z = 8.5;
    check("natural-spawn-gate-default", mc_mobs_natural_spawning() == 1,
          "default doMobSpawning = true");
    mc_mobs_set_natural_spawning(0);
    check("natural-spawn-gate-off-getter", mc_mobs_natural_spawning() == 0,
          "setter/getter false");
    int before = mc_mobs_count();
    for (int t = 0; t < 30; ++t) {
        mc_mobs_tick(static_cast<std::uint64_t>(1000 + t), store, &player, 1, 18000);
    }
    check("natural-spawn-gated-off", mc_mobs_count() == before,
          "no natural spawn while doMobSpawning=false");
    mc_mobs_set_natural_spawning(1);
    check("natural-spawn-gate-on-getter", mc_mobs_natural_spawning() == 1,
          "setter/getter true");
    for (int t = 0; t < 30 && mc_mobs_count() == before; ++t) {
        mc_mobs_tick(static_cast<std::uint64_t>(2000 + t), store, &player, 1, 18000);
    }
    const int after = mc_mobs_count();
    check("natural-spawn", after > before, "spawned at least one mob near player in fast mode");

    // 7) 清理
    mc_mobs_shutdown();
    mc_mobs_set_spawn_fast(0);
    std::printf("[mobs-probe] %s fail=%d\n", fail == 0 ? "RESULT PASS" : "RESULT FAIL", fail);
    return fail == 0 ? 0 : 1;
}

}  // extern "C"
