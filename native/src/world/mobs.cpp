// ============================================================================
//  生物子系统实现（mobs.cpp）—— 设计边界/接口见 mobs.h
// ============================================================================
#include "mobs.h"
#include "gameplay_rules.h"
#include "end_battle.h"

#include <algorithm>
#include <bit>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <filesystem>
#include <fstream>
#include <memory>
#include <mutex>
#include <string>
#include <string_view>
#include <vector>

#include "blockupdates.h"
#include "combat.h"
#include "entitypool.h"
#include "itemdrop.h"
#include "mcchajian/bridge/abi.h"
#include "mcchajian/registry/api.h"
#include "mob_types.h"
#include "../../gen/mob_attributes.gen.h"
#include "mob_collision.h"
#include "trial_potions.h"
#include "ghast.h"
#include "blaze.h"
#include "shulker.h"
#include "skeleton.h"
#include "fortress_spawn.h"
#include "gameplay_sky.h"
#include "enderman.h"
#include "mob_navigation.h"
#include "melee_reach.h"
#include "mob_worlds.h"
#include "spawn_rules.h"
#include "spawner_light.h"
#include "blast_resistance.h"
#include "sky_exposure.h"
#include "dragon_parts.h"
#include "mob_breeding.h"
#include "projectiles.h"
#include "mob_index.h"
#include "chunk_extras.h"
#include "classic_754.h"
#include "worldgen.h"
#include "villager_sites.h"
#include "structure_starts.h"
#include "mcchajian/registry/state.h"
#include "nbt.h"
#include <limits>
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

constexpr int kMaxMobs = mc::mobs::kCapacity;
constexpr int kTotalCap = 256;
constexpr int kHostileCapPerPlayer = 8;
constexpr int kPassiveCapPerPlayer = 6;
constexpr double kAggroRange = 16.0;
constexpr int kAttackCooldown = 20;
constexpr int kAttackDamageMilli = 3000;  // 3.0 (zombie-class melee)
constexpr double kDespawnRange = 32.0;
constexpr int kDespawnTicks = 600;
constexpr int kGravityMode = 0;

constexpr std::uint32_t kEntitySlotBytes = 48u;

struct Mob : mc::mobs::State {
    bool active = false;
    std::uint32_t wire_id = 0;
    int pool_slot = -1;
    const mc_mob_type_def* def = nullptr;
    int hurt_ticks = 0;
    float attack_damage = 3.0f;  // Runtime override or generated per-species base value.
    int wander_ticks = 0;
    double wander_dx = 0.0, wander_dz = 0.0;
    std::int32_t target_player = 0;
    mc::mobs::enderman::Focus focus;
    mc::mobs::navigation::Route route;
    mc::mobs::breeding::Courtship court;
    std::shared_ptr<mc::mobs::dragon::Pose> dragon_parts;
    std::shared_ptr<mc::mobs::ghast::Flight> flight;
    mc::mobs::blaze::Volley volley;
    mc::mobs::shulker::Attack shell;
    mc::mobs::skeleton::Bow bow;
    mc::mobs::creeper::Fuse fuse;
    bool charging() const noexcept { return volley.charging() || (flight && flight->charging()); }
    std::uint64_t feed_revision = 0;
    bool hurt_this_tick = false;
    bool glow_added_this_tick = false;
    bool poison_hit = false;
    bool regen_hit = false;
    bool pending_spawn = false;
};

// Storage is reused, but membership is rebuilt from this tick's players.
// Keep a coordinate cursor instead of retaining stale tile handles.
struct CageSweep {
    using Chunk = std::pair<int,int>;
    std::vector<Chunk> centers, nearby;
    Chunk resume{};
    std::size_t row{};
    bool paused{};
};

struct MobWorld {
    Mob mobs[kMaxMobs];
    int spawn_protocol = 774;
    int dimension = 0;
    int count = 0;
    int path_cursor = (std::numeric_limits<int>::max)();
    mc_chunk_store* store = nullptr;
    std::uint64_t rng = 0;
    std::vector<mc_mob_attack_event> attacks;
    std::vector<mc::mobs::PotionPulse> potions;
    std::vector<mc::mobs::enderman::Request> attention;
    mc::mobs::SkyConditions weather;
    CageSweep cages;
    std::vector<mc::mobs::Record> pending;
    std::vector<std::pair<std::uint32_t,std::uint32_t>> births;
    mc::mobs::Breed breeding;
    bool writable = true;
    mc::mobs::end::Battle battle;
    mc::mobs::end::Arena arena;
    mc::mobs::villager::Settlements settlements;
    mc::mobs::villager::District district;
    mc::mobs::shulker::Scan city;
    std::vector<std::uint32_t> unanchored;
    std::vector<mc::mobs::wither::Event> wither_events;
};

MobWorld worlds[mc::mobs::WireIndex::dimensions];
struct SpawnerSource {
    int dimension, wire;
    const mc::chunkdata::Spawner& cage;
};
thread_local const SpawnerSource* pending_spawner = nullptr;
mc::mobs::WireIndex wire_index;
int active_dragons = 0;
bool valid_dimension(int dimension) {
    return dimension >= 0 && dimension < mc::mobs::WireIndex::dimensions;
}

bool loaded(const MobWorld& world, double x, double z) {
    return world.store && mc_store_chunk_is_loaded(world.store, static_cast<int>(std::floor(x)) >> 4,
                                                  static_cast<int>(std::floor(z)) >> 4) != 0;
}

char g_last_error[256] = {0};
bool g_spawn_fast = false;
bool g_spawn_fast_env_read = false;
bool g_natural_spawning = true;
bool g_mob_loot = true;  // doMobLoot：玩家击杀 mob 是否生成掉落物（默认 true）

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

std::uint64_t rng_next(MobWorld& world) {
    // xorshift64*（确定性；不依赖 <random>，便于探针复现）。
    world.rng ^= world.rng >> 12;
    world.rng ^= world.rng << 25;
    world.rng ^= world.rng >> 27;
    return world.rng * 0x2545F4914F6CDD1DULL;
}

double rng_unit(MobWorld& world) {
    return static_cast<double>(rng_next(world) >> 11) * (1.0 / 9007199254740992.0);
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

// Find the top supporting face in a loaded column. Do not spawn ground mobs
// inside a lower slab, on the tip of a fence, or under a partial obstruction.
bool find_surface(mc_chunk_store* s, int x, int z, int* out_y) {
    for (int section = 23; section >= 0; --section) {
        if (!mc_store_section_ptr(s, x >> 4, z >> 4, section)) continue;
        for (int offset = 15; offset >= 0; --offset) {
            const int y = section * 16 - 64 + offset;
            const auto state = mc_store_get(s, x, y, z);
            if (!state) continue;
            const auto shape = mc::collision::bounds(state, x, y, z);
            if (shape.empty()) continue;
            const double top = shape.surface(x + .49, z + .49, x + .51, z + .51, y + 2.0);
            if (top != y + 1 || y >= 319) return false;
            *out_y = y + 1;
            return true;
        }
    }
    return false;
}

struct MobLookup {
    MobWorld* world = nullptr;
    int index = -1;
    const Mob* mob() const { return world ? &world->mobs[index] : nullptr; }
};

MobLookup locate(std::uint32_t wire) {
    const auto address = wire_index.find(wire);
    if (!address) return {};
    auto& world = worlds[address.dimension];
    if (address.row >= world.count) return {};
    const auto& mob = world.mobs[address.row];
    if (!mob.active || mob.wire_id != wire) return {};
    return {&world, address.row};
}

void remove_mob_at(MobWorld& world, int index) {
    if (index < 0 || index >= world.count) return;
    Mob& m = world.mobs[index];
    const int last = world.count - 1;
    const bool erased = wire_index.erase_swap(world.dimension, index, last, m.wire_id, world.mobs[last].wire_id);
    if (m.dragon_parts) --active_dragons;
    if (m.pool_slot >= 0) mc_entity_despawn(m.pool_slot);
    if (index != last) m = std::move(world.mobs[last]);
    world.mobs[last] = Mob{};
    --world.count;
    if (!erased) {
        // The dense rows remain authoritative if an invariant ever fails.
        std::fprintf(stderr, "[mobs] rebuilding inconsistent entity index dimension=%d row=%d\n",
                     world.dimension, index);
        wire_index.clear();
        for (const auto& source : worlds) {
            for (int i = 0; i < source.count; ++i) {
                wire_index.insert(source.mobs[i].wire_id, source.dimension, i);
            }
        }
    }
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
    {"wither", 1240, 1, 1},
    {"creeper", 950, 1, 2},        // gunpowder
    {"spider", 948, 1, 2},         // string
    {"cave_spider", 948, 1, 2},
    {"spider", 1122, 0, 1},        // spider_eye
    {"blaze", 1116, 0, 1},         // blaze_rod
    {"shulker", mc::mobs::shulker::shell, 0, 1},
    {"ghast", 1117, 0, 1},         // ghast_tear
    {"ghast", 950, 0, 2},          // gunpowder
    {"zombified_piglin", 1114, 0, 1},
    {"zombified_piglin", 1118, 0, 1}, // gold_nugget
    {"enderman", 1115, 0, 1},      // ender_pearl
    {"cow", 1110, 1, 3},           // beef
    {"cow", 1017, 0, 2},           // leather
    {"pig", 983, 1, 3},            // porkchop
    {"sheep", 1264, 1, 2},         // mutton
    {"sheep", 213, 1, 1},          // white_wool
    {"chicken", 1112, 1, 1},       // chicken
    {"chicken", 949, 0, 2},        // feather
};

void spawn_drops_for(MobWorld& world, Mob& m, int looting, int smelts_loot) {
    if (world.store == nullptr || m.def == nullptr || m.growth_ticks) return;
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
                const int slot = mc_itemdrop_spawn(world.store, m.x, m.y + 0.5, m.z,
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
        if (d.item_id == mc::mobs::shulker::shell) {
            count = mc::mobs::shulker::shell_roll(static_cast<std::uint32_t>(rng_next(world)),looting) ? 1 : 0;
        } else if (d.max_count > d.min_count) {
            count += static_cast<int>(rng_next(world) % static_cast<std::uint64_t>(d.max_count - d.min_count + 1));
        }
        if (count <= 0) continue;
        const int slot = mc_itemdrop_spawn(world.store, m.x, m.y + 0.5, m.z, d.item_id, count);
        if (slot < 0) {
            log_mob("drop spawn failed mob=%s item=%d count=%d", m.def->name, d.item_id, count);
        }
    }
}

#include "villager_init.inl"

int summon_impl(MobWorld& world, const char* type, double x, double y, double z,
                bool raw, bool restoring = false, bool medium_slime = false) {
    if (type == nullptr || *type == '\0') {
        set_error("missing entity type");
        return -3;
    }
    if (!(std::fabs(x) <= 30000000.0 && std::fabs(z) <= 30000000.0 && std::fabs(y) <= 4096.0)) {
        set_error("coordinates must be finite and within world bounds");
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
    if (medium_slime) {
        if (def->id != mc::mobs::trials::slime) return -3;
        // Survive dense-array moves with a shared, immutable species record.
        static const auto medium = [] {
            auto value = *mc_mob_type_by_id(mc::mobs::trials::slime);
            value.width *= 2;
            value.height *= 2;
            value.max_health = 4;
            return value;
        }();
        def = &medium;
    }
    if (world.store == nullptr) {
        set_error("mob subsystem not initialized (no store)");
        return -4;
    }
    if (!raw) {
        const int cx = static_cast<int>(std::floor(x)) >> 4;
        const int cz = static_cast<int>(std::floor(z)) >> 4;
        if (!mc_store_has_chunk(world.store, cx, cz)) {
            char err[128] = {0};
            (void)mc_store_load_chunk(world.store, cx, cz, err, sizeof(err));
        }
        if (!mc_store_has_chunk(world.store, cx, cz)) {
            set_error("chunk is not loaded at target position");
            return -5;
        }
    }
    if (world.count >= kMaxMobs ||
        (!restoring && world.pending.size() >= static_cast<std::size_t>(kMaxMobs - world.count))) {
        set_error("mob capacity reached");
        return -2;
    }
    std::shared_ptr<mc::mobs::villager::Profile> resident;
    if (def->id == mc::mobs::villager::type && !restoring) {
        resident = new_villager(world,x,y,z);
        if (!resident) { set_error("villager identity exhausted"); return -2; }
    }
    auto boss = def->id==mc::mobs::wither::type && !restoring ?
        std::make_shared<mc::mobs::wither::Controller>() : nullptr;
    const bool multipart = def->id == mc::mobs::kDragonType;
    auto parts = multipart ? std::make_shared<mc::mobs::dragon::Pose>() : nullptr;
    auto flight = def->id == mc::mobs::kGhastType ? std::make_shared<mc::mobs::ghast::Flight>() : nullptr;
    const int slot = multipart ?
        mcchajian::bridge::hot::spawn_multipart(1u, x, y, z, def->max_health, 1+mc::mobs::kDragonParts) :
        mc_entity_spawn(1u, x, y, z, static_cast<double>(def->max_health));
    if (slot < 0) {
        set_error("entity pool full");
        return -2;
    }
    const std::uint32_t wire = mc_entity_id(slot);
    if (!wire_index.insert(wire, world.dimension, world.count)) {
        mc_entity_despawn(slot);
        set_error("failed to reserve unique mob entity id");
        return -2;
    }
    Mob& m = world.mobs[world.count];
    m = Mob{};
    m.active = true;
    m.wire_id = wire;
    m.pool_slot = slot;
    m.def = def;
    m.flight = std::move(flight);
    m.villager_data = std::move(resident);
    m.boss=std::move(boss);
    if (multipart) {
        m.dragon_parts = std::move(parts);
        ++active_dragons;
    }
    m.attack_damage = medium_slime ? 2.f : def->id==mc::mobs::fortress::swordsman ?
            mc::mobs::fortress::sword_damage : runtime_attack_damage_for(def);
    m.x = x;
    m.y = y;
    m.z = z;
    m.health = static_cast<double>(def->max_health);
    m.on_ground = false;
    ++world.count;
    set_error("");
    log_mob("summon type=%s net=%d wire=%u slot=%d pos=(%.2f,%.2f,%.2f) hp=%.1f",
            def->name, def->id, wire, slot, x, y, z, m.health);
    return static_cast<int>(wire);
}

// Never hold an array reference across plugin dispatch. A nested summon is
// allowed and a veto can compact the pool before the outer event returns.
int authorize_spawn(MobWorld& world, int wire, mc::mobs::Origin origin, mc::mobs::SpawnGate gate) {
    if (wire <= 0) return wire;
    auto& candidate = world.mobs[world.count - 1];
    candidate.origin = origin;
    if (!gate) return wire;
    candidate.pending_spawn = true;
    auto accepted = gate(world.dimension,wire,static_cast<int>(origin));
    if (accepted && origin == mc::mobs::Origin::spawner && pending_spawner) {
        // A listener may remove or reconfigure the cage before publication.
        const auto& source = pending_spawner->cage;
        const auto rows = mc::chunkdata::spawners_in(world.store,source.x>>4,source.z>>4);
        accepted = rows && std::any_of(rows->begin(),rows->end(),[&](const auto& current) {
            return current.instance == source.instance && current.data == source.data;
        });
    }
    if (!mc::mobs::finish_spawn(static_cast<std::uint32_t>(wire),accepted)) {
        set_error(accepted ? "target is no longer loaded" : "cancelled by CreatureSpawnEvent");
        return -6;
    }
    set_error("");
    return wire;
}

#include "villager_houses.inl"
#include "villager_ai.inl"
#include "shulker_sites.inl"

// Java 1.21.11 biome spawn_costs. Warped forests charge endermen 1.0
// with a 0.12 budget. Charged mobs across a soul-sand valley boundary
// still count at their own biome's 0.7 charge.
int warped_id() {
    static const int id = mc_worldgen_biome_wire_id("minecraft:warped_forest");
    return id;
}

bool natural_space(const MobWorld& world, mc_chunk_store* store, const mc_mob_type_def& type,
                   int x, int y, int z) {
    using namespace mc::mobs::motion;
    const auto body = Size(type).body(x + .5, y, z + .5);
    if (!Obstacles(store,body).empty()) return false;
    const bool warped = world.dimension == 1 && type.id == 41;
    double potential = 0;
    for (int i=0;i<world.count;++i) {
        const auto& m = world.mobs[i];
        if (!m.active || !m.def) continue;
        if (intersects(body,Size(*m.def,m.size_scale()).body(m.x,m.y,m.z))) return false;
        if (!warped) continue;
        const int id = m.def->id;
        if (id != 41 && id != mc::mobs::kGhastType && id != 115 && id != 129) continue;
        const int bx = static_cast<int>(std::floor(m.x)), by = static_cast<int>(std::floor(m.y));
        const int bz = static_cast<int>(std::floor(m.z));
        const int biome = mc_worldgen_biome_at_store(store,bx,by,bz);
        if (biome < 0) continue;
        static const int valley = mc_worldgen_biome_wire_id("minecraft:soul_sand_valley");
        const double charge = biome == valley ? .7 : id == 41 && biome == warped_id() ? 1. : 0.;
        if (!charge) continue;
        const double dx = bx - x, dy = by - y, dz = bz - z;
        const double d2 = dx*dx + dy*dy + dz*dz;
        if (d2 == 0 || (potential += charge/std::sqrt(d2)) > .12) return false;
    }
    return true;
}

// In a cavern the highest surface is often the roof. Inspect nearby floors
// in distance order, without loading chunks or accepting fluids as clearance.
const char* cavern_spawn(MobWorld& world, mc_chunk_store* store, int x, int z, double player_y, int& feet,
                         const mc::mobs::fortress::Group** group=nullptr) {
    const int dimension = world.dimension;
    if (!std::isfinite(player_y) || player_y < -88 || player_y > 343) return nullptr;
    const int center = static_cast<int>(std::floor(player_y));
    const auto name = [&](int y) -> std::string_view {
        const auto state = mc_store_get(store, x, y, z);
        if (state == 0) return "air";
        if (state >= mc_reg_state_count()) return {};
        const auto* key = mc_reg_block_name(mc_reg_block_of_state(state));
        return key ? key : "";
    };
    const auto air = [&](int y) {
        const auto key = name(y);
        return key == "air" || key == "cave_air" || key == "void_air";
    };
    for (int step = 0; step <= 48; ++step) {
        const int y = center + (step % 2 ? -(step + 1) / 2 : step / 2);
        if (y < 1 || y > (dimension == 1 ? 125 : 253)) continue;
        const auto state = mc_store_get(store, x, y - 1, z);
        if (!state || !air(y) || !air(y + 1) || (dimension == 2 && !air(y + 2))) continue;
        const auto base = name(y - 1);
        if (base.empty() || base == "bedrock" || base == "magma_block") continue;
        const auto shape = mc::collision::bounds(state, x, y - 1, z);
        if (shape.empty() || shape.surface(x + .49, z + .49, x + .51, z + .51, y + 1.) != y) continue;
        feet = y;
        if (dimension == 2) return "enderman";
        if (base == "nether_bricks") {
            const auto& selection=mc::mobs::fortress::pick(rng_next(world));
            if (selection.id==mc::mobs::fortress::swordsman && !air(y+2)) continue;
            if (group) *group=&selection;
            return selection.name;
        }
        // The live biome cell also covers reloaded worlds and /fillbiome.
        // A 2.9-block enderman must not appear under a low ceiling.
        if (warped_id() >= 0 && mc_worldgen_biome_at_store(store,x,y,z) == warped_id()) {
            if (!air(y+2)) continue;
            return "enderman";
        }
        // Keep the existing cavern population on narrow ledges. A ghast needs
        // a wide dry launch volume and the 1-in-20 vanilla spawn check.
        if ((base == "netherrack" || base == "basalt" || base == "blackstone" ||
             base == "soul_sand" || base == "soul_soil") && rng_next(world) % 20u == 0 &&
            mc::mobs::ghast::clearance(store, x, y, z)) {
            feet += 2;
            return "ghast";
        }
        return "zombified_piglin";
    }
    return nullptr;
}

// Check the leading corners when a walking or strafing step first
// reaches another column. Entity physics still applies
// impulses and gravity, even when the chosen walking direction is unsafe.
bool safe_ground_column(mc_chunk_store* store, int x, int y, int z) {
    if (!mc_store_has_chunk(store,x>>4,z>>4)) return false;
    for (int floor=y;floor>=y-2;--floor) {
        const auto state = mc_store_get(store,x,floor,z);
        if (!state) continue;
        if (state >= mc_reg_state_count()) return false;
        const char* name = mc_reg_block_name(mc_reg_block_of_state(state));
        if (!name) return false;
        const std::string_view key(name);
        if (key == "lava" || key == "water" || key == "fire" || key == "soul_fire" ||
                key == "magma_block" || key == "campfire" || key == "soul_campfire") return false;
        const auto shape = mc::collision::bounds(state,x,floor,z);
        if (!shape.empty())
            return shape.surface(x+.49,z+.49,x+.51,z+.51,y+1.) >= y-1.;
    }
    return false;
}

bool safe_ground_step(mc_chunk_store* store, const Mob& m, double dx, double dz) {
    const auto cell = [](double value) { return static_cast<int>(std::floor(value)); };
    // The walker's 0.6-wide box is centred on its feet. Probe only on
    // transitions, including diagonal motion across a corner.
    const int x = cell(m.x), z = cell(m.z), y = cell(m.y+1.e-7);
    for (const double ex : {-.3,.3}) for (const double ez : {-.3,.3}) {
        const int nx=cell(m.x+ex+dx), nz=cell(m.z+ez+dz);
        if (nx == x && nz == z) continue;
        if (nx == cell(m.x+ex) && nz == cell(m.z+ez) &&
                cell(m.x+dx) == x && cell(m.z+dz) == z) continue;
        if (!safe_ground_column(store,nx,y,nz)) return false;
    }
    return true;
}

// A warped-forest group gets four attempts, not four guaranteed births.
// Keep the vanilla triangular random walk at the first spawn's feet Y;
// every member must still pass this host's loaded, distance and cap gates.
int warped_pack(MobWorld& world, mc_chunk_store* store, const mc_mob_player& player, bool fast,
                int x, int y, int z, const mc_mob_type_def& type, int& nearby,
                mc::mobs::SpawnGate gate,const mc_mob_player* players,int player_count) {
    int accepted = 1;
    const auto shift = [&]() {
        const int a = static_cast<int>(rng_next(world) % 6u);
        return a - static_cast<int>(rng_next(world) % 6u);
    };
    for (int member=1;member<4;++member) {
        if (nearby >= (fast ? 6 : kHostileCapPerPlayer) || world.count >= kTotalCap ||
                !g_natural_spawning || !mc::rules::enabled(mc::rules::Id::SpawnMonsters)) break;
        x += shift();
        z += shift();
        const double dx=x+.5-player.x, dz=z+.5-player.z, d2=dx*dx+dz*dz;
        if ((fast ? d2<9. : !mc::spawning::outside_players(players,player_count,x,y,z)) ||
                d2 > (fast ? 49. : 1600.) || !mc_store_has_chunk(store,x>>4,z>>4) ||
                mc_worldgen_biome_at_store(store,x,y,z) != warped_id()) continue;
        int feet = 0;
        const char* next = cavern_spawn(world,store,x,z,y,feet);
        if (!next || feet != y || std::strcmp(next,"enderman") != 0 ||
                !natural_space(world,store,type,x,y,z)) continue;
        const int wire = summon_impl(world,next,x+.5,y,z+.5,true);
        if (wire <= 0 || authorize_spawn(world,wire,mc::mobs::Origin::natural,gate) <= 0) break;
        ++nearby;
        ++accepted;
    }
    return accepted;
}

// A successful fortress selection samples the group size only once.
// Neighbour attempts never roll another species or leak across the edge of
// the deck. Honour callback cancellation and the same player caps as the lead.
int fortress_pack(MobWorld& world,mc_chunk_store* store,const mc_mob_player& player,bool fast,
                  int x,int y,int z,const mc::mobs::fortress::Group& group,const mc_mob_type_def& type,
                  int& nearby,mc::mobs::SpawnGate gate,const mc_mob_player* players,int player_count) {
    const int size=group.minimum+static_cast<int>(rng_next(world)%(group.maximum+1-group.minimum));
    const auto offset=[&] {
        const int a=static_cast<int>(rng_next(world)%6u);
        return a-static_cast<int>(rng_next(world)%6u);
    };
    auto name=[&](int px,int py,int pz)->std::string_view {
        auto state=mc_store_get(store,px,py,pz);
        if (!state) return "air";
        if (state>=mc_reg_state_count()) return {};
        const auto* value=mc_reg_block_name(mc_reg_block_of_state(state));
        return value ? value : "";
    };
    int accepted=1;
    for (int i=1;i<size;++i) {
        if (!g_natural_spawning || !mc::rules::enabled(mc::rules::Id::SpawnMonsters) ||
            nearby>=(fast ? 6 : kHostileCapPerPlayer) || world.count>=kTotalCap) break;
        x+=offset(); z+=offset();
        const double dx=x+.5-player.x,dz=z+.5-player.z,d2=dx*dx+dz*dz;
        if ((fast ? d2<9. : !mc::spawning::outside_players(players,player_count,x,y,z)) ||
            d2>(fast ? 49. : 1600.) || !mc_store_chunk_is_loaded(store,x>>4,z>>4) ||
            name(x,y-1,z)!="nether_bricks") continue;
        bool clear=true;
        const int height=group.id==mc::mobs::fortress::swordsman ? 3 : 2;
        for (int j=0;j<height;++j) {
            const auto block=name(x,y+j,z);
            if (block!="air" && block!="cave_air" && block!="void_air") { clear=false; break; }
        }
        if (!clear || !natural_space(world,store,type,x,y,z)) continue;
        const auto wire=summon_impl(world,group.name,x+.5,y,z+.5,true);
        if (wire<=0 || authorize_spawn(world,wire,mc::mobs::Origin::natural,gate)<=0) break;
        ++nearby;
        ++accepted;
    }
    return accepted;
}

bool cage_range(const mc::chunkdata::Spawner& row, const mc_mob_player& player) {
    const double dx = player.x - (row.x + .5), dy = player.y - (row.y + .5), dz = player.z - (row.z + .5);
    return dx*dx + dy*dy + dz*dz < row.activation * row.activation;
}

bool cage_site(MobWorld& world, mc::spawners::Rule rule, int x, int y, int z, int& light_budget) {
    using mc::spawners::Rule;
    if (rule == Rule::any_light) return true;
    if (rule == Rule::pasture || rule == Rule::piglin) {
        const auto floor = mc_store_get(world.store,x,y-1,z);
        const auto* key = mc_reg_block_name(mc_reg_block_of_state(floor));
        if (!key) return false;
        const std::string_view block(key);
        if (rule == Rule::piglin) return block!="nether_wart_block";
        if (block!="grass_block") return false;
    }
    const auto& sky = world.weather;
    if (!sky.light) return false;
    const int light = sky.light(world.store,x,y,z,light_budget);
    const auto random = rule == Rule::dark ? static_cast<unsigned>(rng_next(world)) : 0u;
    return mc::spawners::lit(rule,world.dimension,light,sky.darkening,sky.storm,random);
}

bool cage_dry(mc_chunk_store* store, const mc::mobs::motion::Box& box) {
    const auto lo=[](double axis) { return static_cast<int>(std::floor(axis)); };
    const auto hi=[](double axis) { return static_cast<int>(std::floor(axis-mc::mobs::motion::tolerance)); };
    for (int x=lo(box.x0); x<=hi(box.x1); ++x)
        for (int y=lo(box.y0); y<=hi(box.y1); ++y)
            for (int z=lo(box.z0); z<=hi(box.z1); ++z) {
                const auto state = mc_store_get(store,x,y,z);
                if (!mc::blast::known(state) || mc::blast::has_fluid(state)) return false;
            }
    return true;
}

// A cage is independent of the ordinary per-player natural monster cap.
// Bound the work by the active players' 16-block neighbourhood, never load
// remote chunks and keep no pointers to mobs across synchronous listeners.
void tick_cage(MobWorld& world, const mc::chunkdata::Spawner& row, const mc_mob_player* players,
               int count, mc::mobs::SpawnGate gate, int& attempts, int& light_budget) {
    using namespace mc::mobs;
    using namespace mc::mobs::motion;
    auto* store = world.store;
    const auto* def = mc_mob_type_by_id(row.entity_type);
    const auto policy = mc::spawners::rule(row.entity_type);
    if (!def || policy==mc::spawners::Rule::unsupported) return;
    const auto reset = [&] {
        const int span = row.max_delay - row.min_delay;
        const int delay = row.min_delay + (span > 0 ?
            static_cast<int>(rng_next(world) % static_cast<unsigned>(span)) : 0);
        return mc::chunkdata::set_spawner_delay(store,row,delay);
    };
    const double radius = row.range;
    const Box vicinity{row.x-radius,row.y-radius,row.z-radius,
                       row.x+1+radius,row.y+1+radius,row.z+1+radius};
    const auto full = [&] {
        int nearby = 0;
        for (int i=0;i<world.count;++i) {
            const auto& mob = world.mobs[i];
            if (mob.active && mob.def == def && intersects(vicinity,Size(*def).body(mob.x,mob.y,mob.z)) &&
                ++nearby >= row.limit) return true;
        }
        return false;
    };
    if (row.delay < 0 || world.count >= kTotalCap || full()) {
        (void)reset();
        return;
    }
    const bool tall = world.dimension == 0 && !mc::classic754::enabled(store);
    const int lower = tall ? -64 : 0;
    const int upper = tall ? 320 : 256;
    bool reserved = false;
    for (int attempt=0;attempt<row.count && attempts>0 && world.count<kTotalCap;++attempt) {
        --attempts;
        const auto random_axis = [&](int origin) {
            const double left = rng_unit(world), right = rng_unit(world);
            return origin + .5 + radius * (left-right);
        };
        const double x = random_axis(row.x), z = random_axis(row.z);
        const int y = row.y + static_cast<int>(rng_next(world) % 3u) - 1;
        if (y < lower || y + static_cast<double>(def->height) > upper || !loaded(world,x,z)) continue;
        const auto box = Size(*def).body(x,y,z);
        if (!Obstacles(store,box).empty()) continue;
        const int bx = static_cast<int>(std::floor(x)), bz = static_cast<int>(std::floor(z));
        if (!cage_dry(store,box) || !cage_site(world,policy,bx,y,bz,light_budget)) continue;
        bool occupied = false;
        for (int i=0;i<world.count && !occupied;++i) {
            const auto& mob = world.mobs[i];
            if (mob.active && mob.def)
                occupied = intersects(box,Size(*mob.def,mob.size_scale()).body(mob.x,mob.y,mob.z));
        }
        for (int i=0;i<count && !occupied;++i) {
            const auto& p = players[i];
            occupied = box.overlaps(p.x-.3,p.y,p.z-.3,p.x+.3,p.y+1.8,p.z+.3);
        }
        if (occupied) continue;
        if (!reserved && !reset()) return;
        reserved = true;
        const int wire = summon_impl(world,def->name,x,y,z,true);
        if (wire<=0) return;
        const SpawnerSource source{world.dimension,wire,row};
        const auto* previous = pending_spawner;
        pending_spawner = &source;
        const int result = authorize_spawn(world,wire,Origin::spawner,gate);
        pending_spawner = previous;
        if (result<=0 || full()) return;
    }
}

#include "spawner_tick.inl"
#include "land_spawn.inl"

// The standalone C probe uses its original deterministic clock-only policy.
// Production overworld sessions always supply the authoritative light sampler.
int try_natural_spawn(MobWorld& world, mc_chunk_store* store, const mc_mob_player& p, bool fast, int64_t day_time,
                      int* hostile_near, int* passive_near, mc::mobs::SpawnGate gate,
                      const mc_mob_player* players,int player_count) {
    const bool night = (day_time >= 13000 && day_time < 23000);
    if (world.dimension != 0 && (!mc::rules::enabled(mc::rules::Id::SpawnMonsters) ||
        *hostile_near >= (fast ? 6 : kHostileCapPerPlayer))) return 0;
    if (world.dimension == 0 && !fast && !night && (rng_next(world) % 4u) != 0u) {
        return 0;  // 白天降低尝试频率（避免每 20 tick 必刷）
    }
    for (int attempt = 0; attempt < 8; ++attempt) {
        const double angle = rng_unit(world) * 6.283185307179586;
        const double dist = fast ? (3.0 + rng_unit(world) * 4.0) : (24.0 + rng_unit(world) * 16.0);
        const int x = static_cast<int>(std::floor(p.x + std::cos(angle) * dist));
        const int z = static_cast<int>(std::floor(p.z + std::sin(angle) * dist));
        if (!mc_store_has_chunk(store, x >> 4, z >> 4)) continue;
        int sy = 0;
        const mc::mobs::fortress::Group* fortress=nullptr;
        const char* type = nullptr;
        bool hostile = true;
        if (world.dimension == 0) {
            if (!find_surface(store, x, z, &sy)) continue;
            static const char* const monsters[] = {"zombie", "skeleton", "creeper", "spider"};
            static const char* const animals[] = {"cow", "pig", "sheep", "chicken"};
            hostile = fast ? (rng_next(world) & 1u) != 0u : night;
            if (hostile && !mc::rules::enabled(mc::rules::Id::SpawnMonsters)) continue;
            if (hostile && *hostile_near >= (fast ? 6 : kHostileCapPerPlayer)) return 0;
            if (!hostile && *passive_near >= (fast ? 4 : kPassiveCapPerPlayer)) return 0;
            // Pearls must be obtainable before the first trip to the End.
            // Give endermen a rare night slot and require three dry air cells.
            if (hostile && night && rng_next(world) % 32u == 0) {
                if (sy > 317 || mc_store_get(store,x,sy,z) || mc_store_get(store,x,sy+1,z) ||
                    mc_store_get(store,x,sy+2,z)) continue;
                type = "enderman";
            } else {
                type = (hostile ? monsters : animals)[rng_next(world) % 4];
            }
        } else {
            type = cavern_spawn(world, store, x, z, p.y, sy, &fortress);
            if (!type) continue;
        }
        if (!fast && !mc::spawning::outside_players(players,player_count,x,sy,z)) continue;
        const auto* def = mc_mob_type_find(type);
        if (!def || !natural_space(world,store,*def,x,sy,z)) continue;
        const int wire = summon_impl(world, type, x + 0.5, sy, z + 0.5, true);
        if (wire > 0) {
            // A plugin veto must not retry eight times for the same player.
            if (authorize_spawn(world,wire,mc::mobs::Origin::natural,gate) <= 0) return 0;
            if (hostile) ++(*hostile_near); else ++(*passive_near);
            if (world.dimension == 1 && def->id == 41)
                return warped_pack(world,store,p,fast,x,sy,z,*def,*hostile_near,gate,players,player_count);
            if (fortress && fortress->id==def->id)
                return fortress_pack(world,store,p,fast,x,sy,z,*fortress,*def,*hostile_near,gate,players,player_count);
            return 1;
        }
    }
    return 0;
}

// Validation finishes for the whole file before any entity slot is published.
// Unknown mod names and unloaded chunks stay intact and can become live later.
void activate_pending(MobWorld& world) {
    if (!world.store || world.pending.empty()) return;
    auto& rows = world.pending;
    std::size_t retained = 0;
    for (std::size_t i = 0; i < rows.size(); ++i) {
        const auto& record = rows[i];
        const auto& row = record.state;
        if (loaded(world, row.x, row.z) &&
                summon_impl(world, record.name.c_str(), row.x, row.y, row.z, true, true,
                            row.origin == mc::mobs::Origin::potion && record.net_type == mc::mobs::trials::slime) > 0) {
            Mob& mob = world.mobs[world.count - 1];
            static_cast<mc::mobs::State&>(mob) = row;
            if (mob.fire_ticks>0) {
                auto& time=mcchajian::bridge::hot::combat_state()->slots[mob.pool_slot].fire_until_tick;
                time=mcchajian::bridge::hot::host_tick(nullptr)+static_cast<std::uint64_t>(mob.fire_ticks);
                mob.fire_ticks=0;
            }
            if (mob.origin == mc::mobs::Origin::end_battle) {
                world.battle.wire = static_cast<int>(mob.wire_id);
                world.battle.age = mob.age_ticks;
                world.battle.phase = mc::mobs::end::path(mob.age_ticks).phase;
                world.arena.last_phase = world.battle.phase;
                mc::mobs::dragon_pose(mob.wire_id, world.battle.phase >= 5 && world.battle.phase <= 7);
            }
            mob.health = (std::min)(mob.health, static_cast<double>(mob.def->max_health));
            mc_entity_set_health(mob.pool_slot, mob.health);
        } else {
            if (retained != i) rows[retained] = std::move(rows[i]);
            ++retained;
        }
    }
    rows.resize(retained);
}

int save_world(const char* root, const MobWorld& world) {
    if (!world.writable) return -1;
    if (!world.store && world.count == 0 && world.pending.empty()) return 0;
    auto records = world.pending;
    records.reserve(records.size() + world.count);
    for (int i = 0; i < world.count; ++i) {
        const auto& mob = world.mobs[i];
        if (mob.pending_spawn) continue;
        if (!mob.active || !mob.def || !mob.def->name) return -1;
        records.push_back({mob.def->name, static_cast<std::int32_t>(mob.def->id), mob});
        auto& state=records.back().state;
        if (mob.fuse.force) state.explosive.elapsed=state.explosive.length;
        if (mob.pool_slot>=0) {
            const auto until=mcchajian::bridge::hot::combat_state()->slots[mob.pool_slot].fire_until_tick;
            if (until) {
                const auto now=mcchajian::bridge::hot::host_tick(nullptr);
                if (until>now) state.fire_ticks=static_cast<int>((std::min<std::uint64_t>)(until-now,INT32_MAX));
            }
        }
    }
    auto path = mc::mobs::save_path(root, world.dimension);
    // Bottle collection can commit between the last simulation step and
    // shutdown. Never persist a consumed cloud or reject the entire world.
    const auto* arena = &world.arena;
    mc::mobs::end::Arena clean;
    if (std::any_of(arena->breaths.begin(),arena->breaths.end(),[](const auto& b){return b.removed;})) {
        clean = *arena;
        std::erase_if(clean.breaths,[](const auto& b){return b.removed;});
        arena = &clean;
    }
    if (!mc::mobs::save_records(path, world.dimension, records, world.battle.defeated, arena, &world.settlements)) return -1;
    return static_cast<int>(records.size());
}
}  // namespace

extern "C" {

int mc_mobs_init(struct mc_chunk_store* store) {
    mc_mobs_shutdown();
    for (int i = 0; i < mc::mobs::WireIndex::dimensions; ++i) {
        auto& world = worlds[i];
        world.dimension = i;
        world.spawn_protocol = i == 0 ? mc::worldgen::env_structure_protocol() : 774;
        world.store = i == 0 ? store : mc_store_dimension_store(i);
        world.rng = 0x9E3779B97F4A7C15ULL ^ (static_cast<std::uint64_t>(i) << 32);
        world.writable = true;
    }
    g_last_error[0] = '\0';
    if (!g_spawn_fast_env_read) {
        g_spawn_fast_env_read = true;
        const char* v = std::getenv("MCCHAJIAN_MOBS_SPAWN_FAST");
        g_spawn_fast = (v != nullptr && v[0] == '1');
        const char* d = std::getenv("MCCHAJIAN_MOBS_DISABLE");
        // Without an explicit test override keep the gamerule loaded from level.dat.
        if (d && d[0] == '1') g_natural_spawning = false;
    }
    return 0;
}

void mc_mobs_shutdown(void) {
    for (auto& world : worlds) {
        while (world.count > 0) remove_mob_at(world, world.count - 1);
        world.attacks.clear();
        world.potions.clear();
        world.pending.clear();
        world.settlements = {};
        world.district = {};
        world.cages = {};
        world.city = {};
        world.unanchored.clear();
        world.wither_events.clear();
        world.births.clear();
        world.breeding = {};
        world.battle = {};
        world.arena = {};
        world.store = nullptr;
    }
    wire_index.clear();
}

int mc_mobs_save(const char* world_dir) {
    int total = 0;
    bool failed = false;
    for (const auto& world : worlds) {
        int saved = -1;
        try { saved = save_world(world_dir, world); } catch (...) {}
        if (saved < 0) {
            std::fprintf(stderr, "[mobs] save failed or disabled for dimension=%d; preserving file\n",
                         world.dimension);
            failed = true;
        } else {
            total += saved;
        }
    }
    return failed ? -1 : total;
}

int mc_mobs_load(const char* world_dir) {
    int total = 0;
    bool failed = false;
    for (auto& world : worlds) {
        if (world.count || !world.pending.empty()) return -1;
        if (!world.store) continue;
        world.writable = false;
        try {
            auto path = mc::mobs::save_path(world_dir, world.dimension);
            world.writable = mc::mobs::load_records(path, world.dimension, world.pending,
                                                     &world.battle.defeated, &world.arena, &world.settlements);
            if (world.writable) {
                for (auto& row : world.pending) {
                    if (row.name != "villager") continue;
                    auto& live = row.state;
                    // Migrate even cold command villagers before the next save.
                    if (!live.villager_data) live.villager_data = new_villager(world,live.x,live.y,live.z);
                    if (!live.villager_data) { world.writable=false; break; }
                    live.villager_data->revision = villager_revision();
                }
                for (auto& c : world.arena.crystals) c.wire = static_cast<int>(mc_entity_alloc_id());
                for (auto& b : world.arena.breaths) b.wire = static_cast<int>(mc_entity_alloc_id());
                if (world.arena.death.remaining)
                    world.arena.death.wire = static_cast<int>(
                        mcchajian::bridge::hot::itemdrop_alloc_entity_ids(1 + mc::mobs::kDragonParts));
                if (world.arena.legacy) {
                    // v6 stored a much smaller orbit above the former high
                    // platform. Reproject only the bound dragon, never a mod
                    // or command summon occupying the same chunk.
                    for (auto& record : world.pending) {
                        auto& m = record.state;
                        if (m.origin != mc::mobs::Origin::end_battle) continue;
                        const auto p = mc::mobs::end::path(m.age_ticks);
                        m.x = p.x; m.y = p.y; m.z = p.z; m.yaw = p.yaw;
                        m.vx = m.vy = m.vz = 0;
                    }
                }
            }
        } catch (...) {}
        if (!world.writable) {
            std::fprintf(stderr, "[mobs] invalid or unreadable dimension=%d; preserving original\n",
                         world.dimension);
            failed = true;
            continue;
        }
        total += static_cast<int>(world.pending.size());
        activate_pending(world);
        log_mob("dimension=%d restored %d, pending %zu", world.dimension, world.count, world.pending.size());
    }
    return failed ? -1 : total;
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
    if (const auto* base = mc::mobs::defaults(def->id); base && base->attack > 0.f) return base->attack;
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
    return mc::mobs::summon(0, type, x, y, z);
}

int mc_mobs_summon_raw(const char* type, double x, double y, double z, double health) {
    auto& world = worlds[0];
    const int wire = summon_impl(world, type, x, y, z, true);
    if (wire > 0 && health > 0.0) {
        Mob& added = world.mobs[world.count - 1];
        added.health = health;
        mc_entity_set_health(added.pool_slot, health);
    }
    return wire;
}

const char* mc_mobs_last_error(void) {
    return g_last_error;
}

int mc_mobs_count(void) {
    return worlds[0].count;
}

int mc_mobs_snapshot(struct mc_mob_view* out, int max) {
    return mc::mobs::snapshot(0, out, max);
}

int mc_mobs_take_player_attacks(struct mc_mob_attack_event* out, int max) {
    return mc::mobs::take_attacks(0, out, max);
}

int mc_mobs_pool_slot_of_wire(std::uint32_t wire_id) {
    const auto* m = locate(wire_id).mob();
    return m ? m->pool_slot : -1;
}

int mc_mobs_wire_alive(std::uint32_t wire_id) {
    return locate(wire_id).world ? 1 : 0;
}

int mc_mobs_net_type(std::uint32_t wire_id) {
    const auto* m = locate(wire_id).mob();
    return m && m->def ? m->def->id : 0;
}

double mc_mobs_wire_x(std::uint32_t wire_id) {
    const auto* m = locate(wire_id).mob();
    return m ? m->x : 0;
}

double mc_mobs_wire_y(std::uint32_t wire_id) {
    const auto* m = locate(wire_id).mob();
    return m ? m->y : 0;
}

double mc_mobs_wire_z(std::uint32_t wire_id) {
    const auto* m = locate(wire_id).mob();
    return m ? m->z : 0;
}

int mc_mobs_player_attack(struct mc_bridge* bridge, std::uint32_t target_wire_id,
                          int attacker_pool_slot, double damage,
                          double ax, double ay, double az,
                          double* out_health, int* out_killed, int* out_slot) {
    if (out_health != nullptr) *out_health = 0.0;
    if (out_killed != nullptr) *out_killed = 0;
    if (out_slot != nullptr) *out_slot = -1;
    // 第 33 轮：一次性消费攻击者的主手战利品上下文（抢夺 / smelts_loot）。
    const int loot_looting = g_pending_loot_looting;
    const int loot_smelts = g_pending_loot_smelts;
    g_pending_loot_looting = 0;
    g_pending_loot_smelts = 0;
    int dimension = -1;
    mc_mob_view parent{};
    mc::mobs::HitBox box;
    if (!mc::mobs::lookup_hit(target_wire_id,dimension,parent,box)) return 0;
    if (parent.net_type == mc::mobs::kDragonType) {
        damage = mc::mobs::dragon_damage(box.part,damage);
        if (!(damage > 0)) return 0;
    }
    return mc::mobs::player_hit(bridge, parent.wire_id, attacker_pool_slot, damage, ax, ay, az, -1.0,
                                loot_looting, loot_smelts, out_health, out_killed, out_slot,
                                false,0.,1.62,nullptr,box.part);
}

void mc_mobs_tick(std::uint64_t tick_index, struct mc_chunk_store* store,
                  const struct mc_mob_player* players, int player_count,
                  int64_t day_time) {
    mc::mobs::tick(0, tick_index, store, players, player_count, day_time);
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

namespace mc::mobs {

void shulker::settle(int dimension, const mc_mob_player* players, int count, MoveGate gate) {
    if (!valid_dimension(dimension)) return;
    auto& world=worlds[dimension];
    if (!world.store || world.unanchored.empty()) return;
    for (const auto wire : world.unanchored) {
        const auto pending=[&]() {
            const auto f=locate(wire);
            const auto* m=f.mob();
            if (f.world!=&world || !m || !m->active || m->pending_spawn || m->health<=0. ||
                !m->shell.detached || !loaded(world,m->x,m->z)) return -1;
            return f.index;
        };
        const auto before=pending();
        if (before<0) continue;
        const auto src=city_residents::cell(world.mobs[before]);
        Site to{};
        if (city_residents::clear_anchor(world,src) ||
            !city_residents::choose(world,src,to,players,count,before) ||
            (gate && !gate(dimension,static_cast<int>(wire),to))) continue;
        // No array reference survives a plugin callback. A listener can
        // repair the original support, redirect, fill the destination, or
        // replace a creature in the same pool slot.
        const auto index=pending();
        if (index<0) continue;
        auto& mob=world.mobs[index];
        const auto here=city_residents::cell(mob);
        if (here.x!=src.x || here.y!=src.y || here.z!=src.z ||
            city_residents::clear_anchor(world,src) ||
            !city_residents::destination(world,src,to,players,count,index)) continue;
        mob.x=to.x+.5; mob.y=to.y; mob.z=to.z+.5;
        mob.shell={};
        mob.on_ground=true;
        pool_write_position(mob.pool_slot,mob.x,mob.y,mob.z);
    }
    world.unanchored.clear();
}

end::Battle end::state() { return worlds[2].battle; }
end::Arena& end::arena(int dimension) { return worlds[dimension].arena; }
bool end::writable(int dimension) {
    return valid_dimension(dimension) && worlds[dimension].store && worlds[dimension].writable;
}

bool end::mend(int wire, double expected, double amount) {
    if (!wire || state().wire != wire || !std::isfinite(amount) || amount <= 0) return false;
    const auto found = locate(wire);
    auto* mob = found.world ? &found.world->mobs[found.index] : nullptr;
    if (!mob || mob->health != expected || expected <= 0 || expected >= 200 ||
        mc_entity_health(mob->pool_slot) != expected) return false;
    mob->health = static_cast<float>(std::min(200., expected + amount));
    mc_entity_set_health(mob->pool_slot,mob->health);
    return true;
}

bool end::backlash(int wire, double expected, double damage) {
    if (!wire || state().wire != wire || !std::isfinite(damage) || damage <= 0) return false;
    const auto found = locate(wire);
    auto* mob = found.world ? &found.world->mobs[found.index] : nullptr;
    if (!mob || mob->health != expected || !(expected > 0) || mc_entity_health(mob->pool_slot) != expected)
        return false;
    // Like a lethal blow during flight, the linked crystal can force the
    // dragon to return to the podium. Its final hit goes through MobDeath.
    mob->health = static_cast<float>(std::max(1.,expected-damage));
    mc_entity_set_health(mob->pool_slot,mob->health);
    mob->hurt_this_tick = true;
    mob->hurt_ticks = 10;
    if (mob->health <= 1) mob->age_ticks = cycle-35;
    return true;
}

bool end::change_phase(int wire, int phase) {
    auto& b = worlds[2].battle;
    if (!wire || b.wire != wire || phase < 0 || phase > 10) return false;
    b.phase = phase;
    b.override_until = path((b.age % cycle)+1).phase;
    dragon_pose(static_cast<std::uint32_t>(wire),phase >= 5 && phase <= 7);
    return true;
}

bool end::enter(SpawnGate gate, bool respawn) {
    auto& world = worlds[2];
    if (!world.writable || !world.store || world.arena.death.remaining ||
        (respawn ? (!world.battle.defeated || world.arena.phase != Finished) : world.battle.defeated)) return false;
    if (world.battle.wire) return true;
    activate_pending(world);
    if (world.battle.wire) return true;
    for (const auto& saved : world.pending)
        if (saved.state.origin == Origin::end_battle) return false;
    const auto p = path(0);
    if (!loaded(world,p.x,p.z)) return false;
    const int wire = summon_impl(world, "ender_dragon", p.x, p.y, p.z, true);
    if (authorize_spawn(world, wire, Origin::end_battle, gate) <= 0) return false;
    world.battle = {wire, false, p.phase};
    dragon_pose(static_cast<std::uint32_t>(wire), p.phase == 6);
    return true;
}

bool spawner_source(int dimension, int wire, int& x, int& y, int& z) noexcept {
    const auto* source = pending_spawner;
    if (!source || source->dimension != dimension || source->wire != wire) return false;
    x = source->cage.x;
    y = source->cage.y;
    z = source->cage.z;
    return true;
}

int summon(int dimension, const char* type, double x, double y, double z, SpawnGate gate) {
    if (!valid_dimension(dimension)) {
        set_error("invalid dimension");
        return -3;
    }
    auto& world = worlds[dimension];
    if (!world.store && dimension) world.store = mc_store_dimension_store(dimension);
    const auto wire = summon_impl(world,type,x,y,z,false);
    return authorize_spawn(world,wire,Origin::command,gate);
}

#include "trial_spawns.inl"
#include "villager_state.inl"
#include "wither_state.inl"

int begin_hatch(int dimension, const char* type, double x, double y, double z, float yaw,
                int face, bool ageable, std::uint8_t variant) {
    if (!valid_dimension(dimension) || !type || !*type || !std::isfinite(yaw) ||
        !(std::abs(x) <= 30000000 && std::abs(z) <= 30000000 && std::abs(y) <= 4096)) return 0;
    auto& world = worlds[dimension];
    if (!world.store || !loaded(world, x, z) || world.count >= kMaxMobs ||
            world.pending.size() >= static_cast<std::size_t>(kMaxMobs - world.count)) return 0;
    const auto* def = mc_mob_type_find(type);
    if (!def || !(def->width > 0 && def->height > 0)) return 0;
    const motion::Size size(*def,ageable ? .5 : 1.);
    // The hit position lies on a face. Move the newborn's body clear of
    // that face and never materialize it inside a wall or an unloaded cell.
    constexpr double pad = .0001;
    switch (face) {
        case 0: y -= size.height + pad; break;
        case 1: y += pad; break;
        case 2: z -= size.radius + pad; break;
        case 3: z += size.radius + pad; break;
        case 4: x -= size.radius + pad; break;
        case 5: x += size.radius + pad; break;
    }
    if (!loaded(world,x,z) || !motion::Obstacles(world.store,size.body(x,y,z)).empty()) return 0;
    const auto id = summon_impl(world,type,x,y,z,true);
    if (id <= 0) return 0;
    auto& child = world.mobs[world.count - 1];
    child.pending_spawn = true;
    child.origin = Origin::egg;
    child.yaw = yaw;
    if (ageable) {
        child.growth_ticks = breeding::growth;
        child.hatched = def->id == 26 && (variant == 2 || variant == 3) ? variant : 1;
    }
    return id;
}

bool finish_spawn(std::uint32_t wire, bool published) {
    const auto found = locate(wire);
    if (!found.world) return false;
    auto& candidate = found.world->mobs[found.index];
    if (!candidate.pending_spawn || found.world->breeding.child == wire) return false;
    if (!published || !loaded(*found.world,candidate.x,candidate.z)) {
        remove_mob_at(*found.world,found.index);
        return false;
    }
    candidate.pending_spawn = false;
    return true;
}

namespace {
Mob* live_animal(MobWorld& world, std::uint32_t wire) {
    const auto found = locate(wire);
    if (found.world != &world) return nullptr;
    auto& animal = world.mobs[found.index];
    return !animal.pending_spawn && animal.def && animal.health > 0 &&
           loaded(world, animal.x, animal.z) ? &animal : nullptr;
}

void stop_courtship(Mob& animal) {
    animal.court = {};
    animal.route.cancel();
}

Mob* find_mate(MobWorld& world, Mob& animal) {
    if (animal.court.partner) {
        auto* mate = live_animal(world, animal.court.partner);
        if (mate && mate->court.partner == animal.wire_id && mate->love_ticks &&
                mate->def == animal.def && breeding::distance_sq(animal, *mate) <= breeding::search_sq) {
            return mate;
        }
        stop_courtship(animal);
    }
    if (animal.court.retry) {
        --animal.court.retry;
        return nullptr;
    }
    // A failed search is retried at staggered intervals. Idle animals never
    // scan the population and an established pair uses two wire lookups.
    animal.court.retry = static_cast<std::uint8_t>(9 + animal.wire_id % 7);
    double best = breeding::search_sq;
    Mob* mate = nullptr;
    for (int i = 0; i < world.count; ++i) {
        auto& other = world.mobs[i];
        if (!other.love_ticks || other.def != animal.def || other.court.partner ||
                &other == &animal || !other.active || other.pending_spawn || other.health <= 0) continue;
        const auto distance = breeding::distance_sq(animal, other);
        if (distance > best || (mate && distance == best && mate->wire_id < other.wire_id) ||
                !loaded(world, other.x, other.z)) continue;
        best = distance;
        mate = &other;
    }
    if (mate) {
        stop_courtship(animal);
        stop_courtship(*mate);
        animal.court.partner = mate->wire_id;
        mate->court.partner = animal.wire_id;
    }
    return mate;
}

// Check both actors again after event dispatch. A nested callback may have
// killed one of them or compacted the pool. Never use a cached row number.
bool ready(MobWorld& world, const Mob* a, const Mob* b) {
    if (!a || !b || a == b || a->def != b->def || !a->love_ticks || !b->love_ticks ||
            a->court.partner != b->wire_id || b->court.partner != a->wire_id ||
            a->court.elapsed < breeding::approach ||
            breeding::distance_sq(*a, *b) >= breeding::contact_sq) return false;
    const auto eye = combat::mob_eye_height(*a->def);
    return combat::melee_in_reach(world.store, a->x,a->y,a->z, b->x,b->y,b->z,
                                   breeding::contact_sq, eye, eye);
}
} // namespace

bool plan_feed(int dimension, std::uint32_t wire, int item, FeedPlan& plan) {
    plan = {};
    if (!valid_dimension(dimension)) return false;
    const auto* animal = live_animal(worlds[dimension], wire);
    if (!animal || !breeding::available(*animal) || !breeding::food(animal->def->name, item)) return false;
    plan = {dimension, item, wire, animal->growth_ticks != 0, animal->feed_revision, animal->age_ticks};
    return true;
}

bool commit_feed(const FeedPlan& plan, const std::uint8_t breeder[16], int love_ticks) {
    FeedPlan check;
    if (!plan_feed(plan.dimension, plan.wire, plan.item, check) || check != plan) return false;
    auto& animal = worlds[plan.dimension].mobs[locate(plan.wire).index];
    if (!breeding::feed(animal, plan.item, breeder, love_ticks)) return false;
    ++animal.feed_revision;
    animal.out_of_range_ticks = 0;
    stop_courtship(animal);
    return true;
}

bool breed_cause(int dimension, std::uint32_t wire, std::uint8_t out[16]) {
    if (!out || !valid_dimension(dimension)) return false;
    const auto* animal = live_animal(worlds[dimension], wire);
    if (!animal || !animal->love_ticks || animal->breeder == std::array<std::uint8_t,16>{}) return false;
    std::copy(animal->breeder.begin(),animal->breeder.end(),out);
    return true;
}

bool begin_breed(int dimension, Breed& row) {
    if (!valid_dimension(dimension)) return false;
    auto& world = worlds[dimension];
    if (world.breeding.child || world.births.empty() || world.count >= kMaxMobs ||
            world.pending.size() >= static_cast<std::size_t>(kMaxMobs - world.count)) return false;
    while (!world.births.empty()) {
        const auto parents = world.births.back();
        world.births.pop_back();
        const auto* a = live_animal(world, parents.first);
        const auto* b = live_animal(world, parents.second);
        if (!ready(world,a,b)) continue;
        const auto variant = (rng_next(world) & 1u) ? a->hatched : b->hatched;
        const auto child = begin_hatch(dimension,a->def->name,a->x,a->y,a->z,0,-1,true,variant);
        if (child <= 0) continue; // Full pool or obstructed position. Leave both parents eligible.
        world.mobs[world.count - 1].origin = Origin::breeding;
        row = {dimension, a->love_item, 1 + static_cast<int>(rng_next(world) % 7u),
               a->wire_id, b->wire_id, static_cast<std::uint32_t>(child), a->breeder, a->x,a->y,a->z};
        world.breeding = row;
        return true;
    }
    return false;
}

namespace {
bool settle_breed(const Breed& row, bool accepted, bool veto) {
    if (!valid_dimension(row.dimension) || !row.child) return false;
    auto& world = worlds[row.dimension];
    const auto& request = world.breeding;
    if (request.child != row.child || request.first != row.first || request.second != row.second)
        return false;
    world.breeding = {};
    auto* a = live_animal(world, row.first);
    auto* b = live_animal(world, row.second);
    const auto found = locate(row.child);
    if (found.world != &world || !found.mob()->pending_spawn || found.mob()->origin != Origin::breeding)
        return false;
    if (!accepted && !veto) {
        // The caller could not reserve an XP row. Give other pairs a turn
        // instead of allocating a fresh child ID for this pair every tick.
        if (a && a->court.partner == row.second) a->court.retry = 9;
        finish_spawn(row.child,false);
        return false;
    }
    if (!(accepted ? ready(world,a,b) : a && b && a->court.partner == row.second &&
            b->court.partner == row.first && a->love_ticks && b->love_ticks)) {
        finish_spawn(row.child,false);
        return false;
    }
    if (accepted) {
        const auto& child = *found.mob();
        const motion::Size size(*child.def,child.size_scale());
        if (!motion::Obstacles(world.store,size.body(child.x,child.y,child.z)).empty()) {
            finish_spawn(row.child,false);
            return false;
        }
        if (!finish_spawn(row.child,true)) return false;
    }
    for (auto* parent : {a,b}) {
        breeding::settle(*parent,accepted);
        stop_courtship(*parent);
    }
    if (!accepted) finish_spawn(row.child,false);
    return accepted;
}
} // namespace

bool finish_breed(const Breed& row, bool accepted) {
    return settle_breed(row,accepted,!accepted);
}

void defer_breed(const Breed& row) {
    (void)settle_breed(row,false,false);
}

bool needs_tick(int dimension) {
    if (!valid_dimension(dimension)) return false;
    const auto& world = worlds[dimension];
    return world.count != 0 || !world.pending.empty() || !world.attacks.empty() ||
        g_natural_spawning || mc::chunkdata::has_spawners(world.store) ||
        (dimension==2 && world.arena.ship_frame.stage==end::ShipFrame::Unknown &&
         loaded(world,end::ShipFrame::x,end::ShipFrame::z));
}

std::vector<std::int32_t> fallback_drops(const char* name) {
    std::vector<std::int32_t> entries;
    for (const auto& drop : kDrops) {
        if (std::strcmp(name, drop.mob) == 0) {
            entries.insert(entries.end(), {drop.item_id, drop.min_count, drop.max_count});
        }
    }
    return entries;
}

namespace {
bool live_dragon(const MobLookup& found, int slot) {
    const auto* mob = found.mob();
    return mob && mob->dragon_parts && mob->pool_slot == slot && !mob->pending_spawn &&
           mob->health > 0 && loaded(*found.world,mob->x,mob->z);
}

bool contact_box(const Mob& m, int part, HitBox& box) {
    if (!m.def || part < 0 || part > kDragonParts) return false;
    if (m.dragon_parts) {
        // The parent is not pickable in vanilla. Direct damage to it is
        // treated as a body hit, never as a hit on its 16 x 8 visual extent.
        box = m.dragon_parts->boxes(m)[part ? part-1 : 2];
        box.part = part;
        return true;
    }
    if (part) return false;
    const auto height=m.def->id==shulker::type ? shulker::height(m.shell.extension) : m.def->height*m.size_scale();
    box = {m.x,m.y,m.z,m.def->width*m.size_scale(),height,0};
    return true;
}
} // namespace

void dragon_pose(std::uint32_t wire, bool sitting, float y_rot_a) {
    const auto* m = locate(wire).mob();
    if (m && m->dragon_parts && std::isfinite(y_rot_a))
        m->dragon_parts->record(m->y,m->yaw,sitting,y_rot_a);
}

bool dragon_sitting(std::uint32_t wire) {
    const auto* m = locate(wire).mob();
    return m && m->dragon_parts && m->dragon_parts->sitting();
}

bool dragon_boxes(const mc_mob_view& parent, std::array<HitBox,kDragonParts>& boxes) {
    if (parent.net_type != kDragonType) return false;
    const auto found = locate(parent.wire_id);
    if (!live_dragon(found,parent.pool_slot)) return false;
    const auto& m = *found.mob();
    boxes = m.dragon_parts->boxes(m);
    return true;
}

double dragon_contact(const projectiles::Arrow& arrow, const mc_mob_view& parent, int& part) {
    part = 0;
    const auto found = locate(parent.wire_id);
    if (parent.net_type != kDragonType || !live_dragon(found,parent.pool_slot) ||
        arrow.dimension != found.world->dimension || arrow.removed || arrow.grounded()) return 1.;
    const auto& m = *found.mob();
    double nearest = 1.;
    for (const auto& box : m.dragon_parts->boxes(m)) {
        const double t = projectiles::contact(arrow,box.x,box.y,box.z,box.width,box.height);
        if (t < nearest) {
            nearest = t;
            part = box.part;
        }
    }
    return nearest;
}

double dragon_damage(int part, double raw) noexcept {
    if (part < 0 || part > kDragonParts || !std::isfinite(raw) || !(raw > 0)) return 0.;
    const auto damage = part == 1 ? raw : raw * .25 + (std::min)(raw,1.);
    return damage < .01f ? 0. : damage;
}

bool hit_box(const mc_mob_view& parent, int part, HitBox& box) {
    const auto found = locate(parent.wire_id);
    const auto* m = found.mob();
    return m && m->pool_slot == parent.pool_slot && !m->pending_spawn && m->health > 0 &&
           m->def && m->def->id == parent.net_type && loaded(*found.world,m->x,m->z) &&
           contact_box(*m,part,box);
}

bool lookup_hit(std::uint32_t target, int& dimension, mc_mob_view& parent, HitBox& box,
                int viewer_protocol) {
    // Only misses in a world set with dragons need to consider child offsets.
    // This also survives dense-row swaps, despawn and world reload.
    if (!target || target > 0x7ffffffeu) return false;
    const unsigned last = active_dragons ? kDragonParts : 0;
    for (std::uint32_t offset = 0; offset <= last && offset < target; ++offset) {
        const auto found = locate(target-offset);
        const auto* m = found.mob();
        if (!m) continue;
        // EnderDragon.recreateFromPacket used parent + i in 1.20.2-1.21.3.
        // Since 1.21.4 it uses parent + i + 1. Never shift any other entity,
        // and do not let an old client claim an unadvertised ninth part.
        const bool zero_based = m->dragon_parts && viewer_protocol >= 764 && viewer_protocol < 769;
        const int part = static_cast<int>(offset) + (zero_based ? 1 : 0);
        if ((offset && !m->dragon_parts) || m->pending_spawn || !(m->health > 0) ||
            !loaded(*found.world,m->x,m->z) || !contact_box(*m,part,box)) return false;
        return lookup(m->wire_id,dimension,parent);
    }
    return false;
}

static int finish_hit(MobWorld& world, int idx, int rc, double impulse, int loot_looting,
                      int loot_smelts, bool handled_loot, double* out_health, int* out_killed, bool* infested) {
    Mob& m = world.mobs[idx];
    if (rc == MC_COMBAT_IMMUNE || rc == MC_COMBAT_DEAD || rc == MC_COMBAT_INVULNERABLE) {
        return 0;
    }
    if (rc != MC_COMBAT_HIT && rc != MC_COMBAT_KILL) {
        return -1;
    }
    if (infested) *infested = m.tipped.has(PotionTimers::infested);
    if (m.boss && !m.boss->destroy) m.boss->destroy=20;
    if (m.love_ticks) {
        breeding::reset(m);
        stop_courtship(m);
    }
    if ((m.dragon_parts || (m.def && m.def->id==shulker::type)) && rc == MC_COMBAT_HIT) {
        auto& combat = mcchajian::bridge::hot::combat_state()->slots[m.pool_slot];
        combat.velocity_x = combat.velocity_y = combat.velocity_z = 0;
    } else if (impulse >= 0 && rc == MC_COMBAT_HIT) {
        // The pool stores an impulse, not a second independent mob velocity.
        // Transfer it once. The world simulation applies collision and drag.
        auto& combat = mcchajian::bridge::hot::combat_state()->slots[m.pool_slot];
        m.vx = std::clamp(m.vx * 0.5 + combat.velocity_x, -3.2, 3.2);
        m.vz = std::clamp(m.vz * 0.5 + combat.velocity_z, -3.2, 3.2);
        if (m.on_ground) m.vy = std::min(0.4, m.vy * 0.5 + combat.velocity_y);
        combat.velocity_x = combat.velocity_y = combat.velocity_z = 0;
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
        if (!handled_loot) spawn_drops_for(world, dead, loot_looting, loot_smelts);
        log_mob("mob killed type=%s wire=%u pos=(%.2f,%.2f,%.2f) loot=%s",
                dead.def ? dead.def->name : "?", dead.wire_id, dx, dy, dz,
                handled_loot ? "event" : "native");
        if (dead.origin == Origin::end_battle) {
            world.battle = {0, true, 9};
            // The mob has already left combat. Keep a non-interactive visual
            // and any outstanding reward together in the dimension snapshot.
            world.arena.breaths.clear();
            world.arena.last_phase = -1;
            auto& d = world.arena.death;
            d = {};
            d.remaining = end::kDeathTime;
            d.wire = static_cast<int>(dead.wire_id);
            d.x = dx; d.y = dy; d.z = dz; d.yaw = dead.yaw;
        }
        remove_mob_at(world, idx);
        return 2;
    }
    if (out_health != nullptr) *out_health = m.health;
    log_mob("mob hurt type=%s wire=%u hp=%.2f", m.def ? m.def->name : "?", m.wire_id, m.health);
    return 1;
}

#include "enderman_ai.inl"

int player_hit(mc_bridge* bridge, std::uint32_t target_wire_id, int attacker_pool_slot,
               double damage, double ax, double ay, double az, double impulse,
               int loot_looting, int loot_smelts, double* out_health, int* out_killed, int* out_slot,
               bool handled_loot, double revive_health, double eye_height, const projectiles::Arrow* arrow,
               int part,int attacker_wire,const std::uint8_t* attacker_uuid, bool* infested) {
    const auto found = locate(target_wire_id);
    if (!found.world) return 0;
    auto& world = *found.world;
    const int idx = found.index;
    Mob& m = world.mobs[idx];
    if (m.pool_slot < 0 || attacker_pool_slot < 0) return -1;
    if (m.boss && (m.boss->meta.ticks>0 || (arrow && !arrow->throwable() &&
                    m.health<=wither::max_health/2))) return 0;
    HitBox box;
    if (m.pending_spawn || !loaded(world,m.x,m.z) || !contact_box(m,part,box)) return 0;
    if (arrow) {
        projectiles::Impact wall;
        if (arrow->dimension != world.dimension || arrow->removed || arrow->grounded() ||
            (m.def->id==shulker::type && !m.shell.opened() && !arrow->throwable()) ||
            (m.dragon_parts && m.dragon_parts->sitting() && !arrow->throwable()) ||
            !projectiles::sweep(*arrow,world.store,wall) ||
            projectiles::contact(*arrow,box.x,box.y,box.z,box.width,box.height) >= wall.t) return 0;
    } else if (!mc::combat::player_melee_in_reach(world.store, ax, ay, az, eye_height,
            box.x, box.y, box.z, box.width, box.height, 36.0)) return 0;
    if ((m.dragon_parts || m.def->id==shulker::type) && impulse > 0) impulse = 0.;
    if (out_slot != nullptr) *out_slot = m.pool_slot;
    const int rc = impulse < 0 ?
        mc_combat_attack(bridge, attacker_pool_slot, m.pool_slot, static_cast<float>(damage)) :
        mcchajian::bridge::hot::combat_attack_resolved(bridge, attacker_pool_slot, m.pool_slot,
            static_cast<float>(damage), false, impulse, m.on_ground, revive_health,
            arrow ? arrow->vx : 0., arrow ? arrow->vz : 0.);
    if (rc==MC_COMBAT_HIT && m.boss) m.boss->retaliation=attacker_wire;
    if (rc==MC_COMBAT_HIT) enderman::retaliate(world,m,attacker_wire,attacker_uuid);
    return finish_hit(world,idx,rc,impulse,loot_looting,loot_smelts,handled_loot,out_health,out_killed,infested);
}

int impact_hit(mc_bridge* bridge, int dimension, const mc_mob_view& expected, int source_slot,
               double damage, double impulse, double dx, double dz, bool handled_loot,
               double revive_health, bool* infested) {
    const auto found = locate(expected.wire_id);
    if (!found.world || found.world->dimension != dimension || !bridge ||
        !(damage > 0 && damage <= 1e12) || !(impulse >= 0 && impulse <= 3.2) ||
        !std::isfinite(dx) || !std::isfinite(dz)) return 0;
    auto& world = *found.world;
    auto& m = world.mobs[found.index];
    if (m.pending_spawn || m.pool_slot < 0 || m.pool_slot != expected.pool_slot ||
        m.x != expected.x || m.y != expected.y || m.z != expected.z ||
        m.health != expected.health || mc_entity_health(m.pool_slot) != expected.health ||
        !loaded(world,m.x,m.z) || m.health <= 0) return 0;
    if (m.boss && m.boss->meta.ticks>0) return 0;
    if (m.dragon_parts || (m.def && m.def->id==shulker::type)) impulse = 0;
    int rc;
    if (source_slot >= 0 && source_slot != m.pool_slot) {
        rc = mcchajian::bridge::hot::combat_attack_resolved(bridge,source_slot,m.pool_slot,
            static_cast<float>(damage),false,impulse,m.on_ground,revive_health,dx,dz);
    } else {
        // Environmental explosion (ritual) or a blast hitting its own source.
        auto& pool = mcchajian::bridge::hot::combat_state()->slots[m.pool_slot];
        const auto tick = mcchajian::bridge::hot::host_tick(bridge);
        if (pool.invulnerable || pool.hurt_until_tick > tick) return 0;
        pool.hurt_until_tick = tick + MC_COMBAT_HURT_TICKS;
        const auto hp = m.health > damage ? m.health - damage : revive_health;
        mc_entity_set_health(m.pool_slot,hp);
        const double distance = std::sqrt(dx*dx + dz*dz);
        if (distance > 1e-5) {
            pool.velocity_x = impulse*dx/distance;
            pool.velocity_z = impulse*dz/distance;
        }
        pool.velocity_y = m.on_ground ? (std::min)(.4,impulse) : 0.;
        rc = hp > 0 ? MC_COMBAT_HIT : MC_COMBAT_KILL;
    }
    return finish_hit(world,found.index,rc,impulse,0,0,handled_loot,nullptr,nullptr,infested);
}

bool lookup(std::uint32_t wire, int& dimension, mc_mob_view& out) {
    const auto found = locate(wire);
    const auto* mob = found.mob();
    if (!mob || mob->pending_spawn) return false;
    dimension = found.world->dimension;
    out.wire_id = wire;
    out.net_type = mob->def ? mob->def->id : 0;
    out.hostile = mob->def ? mob->def->hostile : 0;
    out.health = mob->health;
    out.yaw = mob->yaw;
    out.pitch = mob->pitch;
    out.pool_slot = mob->pool_slot;
    out.x = mob->x;
    out.y = mob->y;
    out.z = mob->z;
    out.vx = mob->vx;
    out.vy = mob->vy;
    out.vz = mob->vz;
    out.flags = mob->on_ground ? MC_MOB_FLAG_ON_GROUND : 0u;
    if (mob->growth_ticks) out.flags |= MC_MOB_FLAG_BABY;
    if (mob->head.item) out.flags |= MC_MOB_FLAG_HEAD;
    if (mob->head.burns(out.net_type)) out.flags |= MC_MOB_FLAG_SUN_SENSITIVE;
    if (mob->charging()) out.flags |= MC_MOB_FLAG_CHARGING;
    if (mob->shell.opened()) out.flags |= MC_MOB_SHULKER_OPEN;
    out.flags |= static_cast<std::uint32_t>(mob->shell.extension)<<shulker::extension_shift;
    if (mob->focus.screaming) out.flags |= MC_MOB_FLAG_SCREAMING;
    if (mob->focus.stared) out.flags |= MC_MOB_FLAG_STARED;
    return true;
}

void plugin_snapshot(int dimension, std::uint32_t wanted, std::vector<std::int64_t>& rows, bool traits) {
    rows.clear();
    if (!valid_dimension(dimension)) return;
    const auto& world = worlds[dimension];
    if (!world.count) return;
    // The entity pool already supplies position and health to Java. Only
    // return identity and fields that would otherwise require per-mob calls.
    const auto pair = [](std::uint32_t high, std::uint32_t low) {
        return std::bit_cast<std::int64_t>((static_cast<std::uint64_t>(high) << 32) | low);
    };
    const auto append = [&](const Mob& m) {
        if (!m.active || !m.def || m.pool_slot < 0 || m.health <= 0 || !loaded(world, m.x, m.z) ||
                (m.pending_spawn && wanted != m.wire_id)) return;
        rows.push_back(pair(m.wire_id, static_cast<std::uint32_t>(m.pool_slot)));
        // Preserve the original low bit. Remaining ticks fit in 31 bits.
        const auto* glow = m.tipped.get(PotionTimers::glowing);
        const int remaining = glow ? (glow->ticks < 0 ? (std::numeric_limits<int>::max)() : glow->ticks) : m.glow_ticks;
        const auto flags = (static_cast<std::uint32_t>(remaining) << 1) | (m.on_ground ? 1u : 0u);
        rows.push_back(pair(static_cast<std::uint32_t>(m.def->id), flags));
        // The earlier seven-word bridge carried hatch data in the unused
        // target-ID field of passive mobs. The extended row also preserves
        // a hostile target and all lifecycle data without a second JNI call.
        const auto life = static_cast<std::uint32_t>(m.growth_ticks) |
                (static_cast<std::uint32_t>(m.hatched) << 16) | (m.pending_spawn ? 0x40000u : 0u);
        const auto target = !traits && life ? 0x80000000u | life : static_cast<std::uint32_t>(m.target_player);
        rows.push_back(pair(static_cast<std::uint32_t>(m.age_ticks), target));
        rows.push_back(pair(std::bit_cast<std::uint32_t>(m.yaw), std::bit_cast<std::uint32_t>(m.pitch)));
        rows.push_back(std::bit_cast<std::int64_t>(m.vx));
        rows.push_back(std::bit_cast<std::int64_t>(m.vy));
        rows.push_back(std::bit_cast<std::int64_t>(m.vz));
        if (traits) {
            const auto status = life | ((static_cast<std::uint32_t>(m.origin) & 7u) << 19) |
                    (static_cast<std::uint32_t>(m.love_ticks) << 22);
            // Bits 32..47 carry the unsigned breeding cooldown. No bits are
            // borrowed from the full-width glowing timer or hostile target ID.
            const auto extra=(m.charging() ? 1u<<16 : 0u) | (m.bow.seen ? 1u<<17 : 0u) |
                    (static_cast<std::uint32_t>(m.bow.draw)<<18) |
                    (m.focus.screaming ? 1u<<23 : 0u) | (m.focus.stared ? 1u<<24 : 0u) |
                    (static_cast<unsigned>(m.origin)>=8 ? 1u<<25 : 0u) | (m.shell.opened() ? 1u<<26 : 0u) |
                    (static_cast<std::uint32_t>(m.shell.extension)<<27);
            rows.push_back(pair(extra | m.cooldown, status));
        }
    };
    if (wanted) {
        const auto found = locate(wanted);
        if (found.world == &world) {
            rows.reserve(traits ? 8 : 7);
            append(*found.mob());
        }
        return;
    }
    rows.reserve(static_cast<std::size_t>(world.count) * (traits ? 8u : 7u));
    for (int i = 0; i < world.count; ++i) append(world.mobs[i]);
}

namespace creeper {
namespace {
Mob* resolve(int dimension,int wire) {
    if (wire<=0) return nullptr;
    const auto found=locate(static_cast<std::uint32_t>(wire));
    if (!found.world || found.world->dimension!=dimension) return nullptr;
    auto& mob=found.world->mobs[found.index];
    return mob.def && mob.def->id==type && mob.health>0 && loaded(*found.world,mob.x,mob.z) ? &mob : nullptr;
}
} // namespace

bool read(int dimension,int wire,Row& row) {
    const auto* mob=resolve(dimension,wire);
    if (!mob) return false;
    row=mob->fuse.snapshot(mob->explosive);
    return true;
}

bool action(int dimension,int wire,int op,int value,int revision) {
    auto* mob=resolve(dimension,wire);
    return mob && mob->fuse.edit(mob->explosive,op,value,revision);
}

bool begin(int dimension,int wire,int revision) {
    auto* mob=resolve(dimension,wire);
    if (!mob || mob->pending_spawn || mob->fuse.committing || mob->fuse.revision!=revision ||
        !mob->fuse.ready(mob->explosive)) return false;
    mob->fuse.committing=true;
    return true;
}

bool active(int dimension,int wire) {
    const auto* mob=resolve(dimension,wire);
    return mob && mob->fuse.committing;
}

void finish(int dimension,int wire,bool detonated) {
    if (wire<=0) return;
    const auto found=locate(static_cast<std::uint32_t>(wire));
    if (!found.world || found.world->dimension!=dimension) return;
    auto& mob=found.world->mobs[found.index];
    if (!mob.fuse.committing) return;
    if (detonated) remove_mob_at(*found.world,found.index);
    else mob.fuse.reset(mob.explosive);
}
} // namespace creeper

HeadItem head_item(std::uint32_t wire) {
    const auto* m=locate(wire).mob();
    return m && m->health>0 && !m->pending_spawn ? m->head.item : nullptr;
}

bool edit_head(int dimension,int wire,int op,HeadBytes& value) {
    if (wire<=0 || op<0 || op>4) return false;
    const auto found=locate(static_cast<std::uint32_t>(wire));
    if (!found.world || found.world->dimension!=dimension) return false;
    auto& m=found.world->mobs[found.index];
    if (!m.def || !(m.health>0) || m.pool_slot<0 || m.dragon_parts) return false;
    // Pending spawns already own their slot. If the spawn is vetoed both
    // the override and equipment are discarded with the candidate.
    auto& head=m.head;
    if (op>=2) {
        if (op!=2) head.sunlight=default_sunlight(m.def->id)==(op==4) ? -1 : op==4 ? 1 : 0;
        value.assign(1,head.burns(m.def->id) ? 1 : 0);
    } else if (op==1) {
        if (value.size()==1 && value[0]==0) head.item.reset();
        else {
            if (!valid_head(value)) return false;
            if (!head.item || *head.item!=value) head.item=std::make_shared<const HeadBytes>(value);
        }
    } else if (head.item) value=*head.item;
    else value.assign(1,0);
    return true;
}

std::uint64_t arrow_effects(std::uint32_t wire) {
    const auto* mob=locate(wire).mob();
    return mob && mob->health>0 && !mob->pending_spawn ? mob->tipped.packed() : 0;
}

bool apply_arrow_effect(const mc_mob_view& expected,int kind) {
    const auto found=locate(expected.wire_id);
    if (!found.world) return false;
    auto& m=found.world->mobs[found.index];
    if (m.pool_slot!=expected.pool_slot || m.pending_spawn || m.health<=0.) return false;
    switch (kind) {
    case 1: return m.tipped.put(PotionTimers::slowness, 600, 0);
    case 2: return m.tipped.put(PotionTimers::poison, 100, 0);
    case 3: return m.tipped.put(PotionTimers::weakness, 600, 0);
    default: return false;
    }
}

bool potion_effect(const mc_mob_view& expected, int effect, int duration, int amplifier) {
    const auto found = locate(expected.wire_id);
    if (!found.world) return false;
    auto& mob = found.world->mobs[found.index];
    return mob.pool_slot == expected.pool_slot && mob.health > 0 && !mob.pending_spawn &&
           mob.tipped.put(effect, duration, amplifier);
}

bool potion_heal(const mc_mob_view& expected, double amount) {
    const auto found = locate(expected.wire_id);
    if (!found.world || !(amount > 0) || !std::isfinite(amount)) return false;
    auto& mob = found.world->mobs[found.index];
    if (!mob.def || mob.pool_slot != expected.pool_slot || mob.pending_spawn ||
        mob.health != expected.health || mob.health <= 0 || mob.health >= mob.def->max_health ||
        mc_entity_health(mob.pool_slot) != mob.health) return false;
    mob.health = static_cast<float>((std::min)(static_cast<double>(mob.def->max_health), mob.health + amount));
    mc_entity_set_health(mob.pool_slot, mob.health);
    return true;
}

int potion_snapshot(std::uint32_t wire, std::int32_t* result, int capacity) {
    const auto* mob = locate(wire).mob();
    if (!mob || !result || mob->pending_spawn || mob->health <= 0) return 0;
    int n = 0;
    const auto& effects = mob->tipped;
    for (const auto& row : effects.entries) {
        if (n >= capacity) break;
        const int remaining = row.ticks < 0 ? 65535 : (std::min)(65535, row.ticks);
        result[n++] = (row.id << 24) | (row.amplifier << 16) | remaining;
    }
    return n;
}

namespace {
Mob* potion_target(int dimension, std::uint32_t wire) {
    auto found = locate(wire);
    if (!found.world || found.world->dimension != dimension) return nullptr;
    auto& mob = found.world->mobs[found.index];
    return mob.pending_spawn || mob.health <= 0 ? nullptr : &mob;
}

std::uint64_t potion_value(const Mob& mob, int id) {
    if (id == PotionTimers::glowing && mob.glow_ticks > 0) {
        return PotionState{PotionTimers::glowing,0,PotionState::defaults,mob.glow_ticks}.pack();
    }
    return mob.tipped.query(id);
}
} // namespace

std::int64_t potion_state(int dimension, std::uint32_t wire, int effect) {
    const auto* mob = potion_target(dimension,wire);
    if (!mob) return -1;
    return static_cast<std::int64_t>(potion_value(*mob,effect));
}

int potion_states(int dimension, std::uint32_t wire, std::int64_t* result, int capacity) {
    const auto* mob = potion_target(dimension,wire);
    if (!mob || !result) return 0;
    int n = 0;
    if (mob->glow_ticks > 0 && n < capacity)
        result[n++] = static_cast<std::int64_t>(potion_value(*mob,PotionTimers::glowing));
    for (const auto& row : mob->tipped.entries) {
        if (n >= capacity) break;
        result[n++] = static_cast<std::int64_t>(row.pack());
    }
    return n;
}

bool update_potion(int dimension, std::uint32_t wire, int effect, std::uint64_t expected, std::uint64_t next) {
    auto* mob = potion_target(dimension, wire);
    if (!mob || !mob->def || mob->def->id == kDragonType || !PotionTimers::supported(effect) ||
        potion_value(*mob, effect) != expected || (!next && !expected)) return false;
    if (next) {
        const auto entry = PotionState::unpack(next);
        if (entry.id != effect || entry.pack() != next || !mob->tipped.set(entry)) return false;
    } else mob->tipped.erase(effect);
    // The original spectral arrow timer and the extended row represent one
    // effect. They must never survive in parallel after a plugin mutation.
    if (effect == PotionTimers::glowing) {
        mob->glow_added_this_tick = false;
        mob->glow_ticks = 0;
    }
    return true;
}

const std::vector<PotionPulse>& potion_pulses(int dimension) {
    static const std::vector<PotionPulse> empty;
    return valid_dimension(dimension) ? worlds[dimension].potions : empty;
}

bool mark_glowing(const mc_mob_view& expected, int duration) {
    const auto found = locate(expected.wire_id);
    if (!found.world || duration <= 0) return false;
    auto& mob = found.world->mobs[found.index];
    if (mob.pool_slot != expected.pool_slot || mob.health <= 0) return false;
    mob.tipped.erase(PotionTimers::glowing);
    mob.glow_ticks = duration;
    mob.glow_added_this_tick = true;
    return true;
}

bool replace_motion(const mc_mob_view& expected, double x, double y, double z) {
    const auto found = locate(expected.wire_id);
    if (!found.world) return false;
    auto* mob = &found.world->mobs[found.index];
    if (mob->pool_slot != expected.pool_slot || !mob->active ||
        mob->vx != expected.vx || mob->vy != expected.vy || mob->vz != expected.vz ||
        !std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z)) return false;
    mob->vx = std::clamp(x, -3.2, 3.2);
    mob->vy = std::clamp(y, -3.2, 3.2);
    mob->vz = std::clamp(z, -3.2, 3.2);
    return true;
}

int snapshot(int dimension, mc_mob_view* out, int max) {
    if (!valid_dimension(dimension)) return 0;
    const auto& world = worlds[dimension];
    if (out == nullptr || max <= 0) return 0;
    int n = 0;
    for (int i = 0; i < world.count && n < max; ++i) {
        const Mob& m = world.mobs[i];
        if (!m.active || m.pending_spawn || !loaded(world, m.x, m.z)) continue;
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
        if (m.def && m.def->id == kDragonType) {
            const int phase = m.origin == Origin::end_battle ? world.battle.phase : 10;
            v.flags |= static_cast<std::uint32_t>(phase) << MC_MOB_DRAGON_PHASE_SHIFT;
        }
        if (!m.dragon_parts) {
            if (m.head.item) v.flags |= MC_MOB_FLAG_HEAD;
            if (m.head.burns(v.net_type)) v.flags |= MC_MOB_FLAG_SUN_SENSITIVE;
        }
        if (m.on_ground) v.flags |= MC_MOB_FLAG_ON_GROUND;
        if (m.def != nullptr && m.def->hostile) v.flags |= MC_MOB_FLAG_HOSTILE;
        if (m.hurt_this_tick) v.flags |= MC_MOB_FLAG_HURT;
        if (m.health <= 0.0) v.flags |= MC_MOB_FLAG_DEAD;
        if (m.glow_ticks > 0 || m.tipped.has(PotionTimers::glowing)) v.flags |= MC_MOB_FLAG_GLOWING;
        if (m.tipped.has(PotionTimers::invisibility)) v.flags |= MC_MOB_FLAG_INVISIBLE;
        if (m.growth_ticks) v.flags |= MC_MOB_FLAG_BABY;
        if (m.origin == Origin::potion && v.net_type == trials::slime) v.flags |= MC_MOB_SLIME_MEDIUM;
        if (m.shell.opened()) v.flags |= MC_MOB_SHULKER_OPEN;
        v.flags |= static_cast<std::uint32_t>(m.shell.extension)<<shulker::extension_shift;
        if (m.hatched == 2) v.flags |= MC_MOB_FLAG_COLD_CHICKEN;
        if (m.hatched == 3) v.flags |= MC_MOB_FLAG_WARM_CHICKEN;
        if (m.charging()) v.flags |= MC_MOB_FLAG_CHARGING;
        if (m.poison_hit) v.flags |= MC_MOB_FLAG_POISON_HIT;
        if (m.regen_hit) v.flags |= MC_MOB_FLAG_REGEN_HIT;
        if (m.focus.screaming) v.flags |= MC_MOB_FLAG_SCREAMING;
        if (m.focus.stared) v.flags |= MC_MOB_FLAG_STARED;
        if (m.bow.draw) v.flags |= MC_MOB_FLAG_DRAWING;
        if (m.bow.seen) v.flags |= MC_MOB_FLAG_AGGRESSIVE;
        if (v.net_type==creeper::type) {
            if (m.fuse.swelling) v.flags|=MC_MOB_FLAG_SWELLING;
            if (m.fuse.swelling && m.explosive.elapsed==1) v.flags|=MC_MOB_FLAG_PRIMED_NOW;
            if (m.explosive.powered) v.flags|=MC_MOB_FLAG_POWERED;
            if (m.explosive.ignited) v.flags|=MC_MOB_FLAG_IGNITED;
            if (m.fuse.ready(m.explosive)) v.flags|=MC_MOB_FLAG_DETONATE;
        }
    }
    return n;
}

int take_attacks(int dimension, mc_mob_attack_event* out, int max) {
    if (!valid_dimension(dimension)) return 0;
    auto& world = worlds[dimension];
    if (out == nullptr || max <= 0) {
        world.attacks.clear();
        return 0;
    }
    const int n = static_cast<int>(std::min<std::size_t>(world.attacks.size(), static_cast<std::size_t>(max)));
    for (int i = 0; i < n; ++i) out[i] = world.attacks[static_cast<std::size_t>(i)];
    world.attacks.erase(world.attacks.begin(), world.attacks.begin() + n);
    return n;
}

#include "wither_ai.inl"

void tick(int dimension, std::uint64_t tick_index, mc_chunk_store* store,
          const mc_mob_player* players, int player_count, std::int64_t day_time,
          const TargetState* targets, SpawnGate gate, bool peaceful, int difficulty, SkyConditions sky) {
    if (!valid_dimension(dimension)) return;
    auto& world = worlds[dimension];
    world.potions.clear();
    world.district.tasks.clear();
    world.wither_events.clear();
    world.district.first_slot=world.district.next_slot;
    world.district.next_slot=kMaxMobs;
    world.district.scan_budget=2;
    world.district.time=day_time;
    world.district.tick=tick_index;
    if (store == nullptr) return;
    world.store = store;
    world.attacks.clear();
    world.attention.clear();
    world.unanchored.clear();
    world.weather=sky;
    if (!world.pending.empty() && tick_index % 10 == 0) activate_pending(world);
    if (peaceful) {
        // Peaceful removes only species disallowed in that difficulty. This
        // is a despawn, so never invoke death, XP or loot handlers. Rows in
        // unloaded chunks are evaluated when they actually resume ticking.
        for (int i = world.count - 1; i >= 0; --i) {
            const Mob& m = world.mobs[i];
            if (!m.active || m.pending_spawn || !m.def) continue;
            const auto* base = defaults(m.def->id);
            if (base && !base->peaceful && loaded(world,m.x,m.z)) remove_mob_at(world,i);
        }
    }
    if (world.count == 0 && (players == nullptr || player_count <= 0)) {
        return;  // 无玩家、无 mob：零成本
    }

    // Cages and ordinary spawns share the same per-dimension cache-miss budget.
    int light_budget=1;
    tick_spawners(world,players,player_count,gate,peaceful,light_budget);
    if (dimension == 0 && g_natural_spawning) residents::discover(world,players,player_count,tick_index,gate);
    if (dimension==2 && players && player_count>0) {
        city_residents::discover_frame(world,tick_index);
        if (g_natural_spawning && !peaceful) city_residents::discover(world,players,player_count,tick_index,gate);
    }
    // 1) 自然刷怪（受上限约束；默认 20 tick 一次；fast 模式每 tick）。
    const bool surface=dimension==0 && !g_spawn_fast && sky.light;
    if (g_natural_spawning && players && player_count > 0 && world.count < kTotalCap &&
        (surface || g_spawn_fast || (tick_index % 20u) == 0u)) {
        for (int pi = 0; pi < player_count; ++pi) {
            const mc_mob_player& p = players[pi];
            // Spread work over the second, including the cold lighting budget.
            if (surface && tick_index%20u!=static_cast<unsigned>(p.entity_id)%20u) continue;
            int hostile_near = peaceful ? kTotalCap : 0, passive_near = 0;
            for (int i = 0; i < world.count; ++i) {
                if (!world.mobs[i].active) continue;
                const double dx = world.mobs[i].x - p.x;
                const double dz = world.mobs[i].z - p.z;
                if (dx * dx + dz * dz > 64.0 * 64.0) continue;
                if (world.mobs[i].def && world.mobs[i].def->hostile) ++hostile_near;
                else ++passive_near;
            }
            if (world.count >= kTotalCap) break;
            // Passive creatures use the slower 400-tick cycle. Stagger its
            // phase too, keeping the one-second monster cadence independent.
            const bool animals=tick_index%400u==static_cast<unsigned>(p.entity_id)%400u;
            const auto accepted=surface ? land_spawn::spawn(world,p,players,player_count,
                    kHostileCapPerPlayer-hostile_near,animals?kPassiveCapPerPlayer-passive_near:0,light_budget,gate)
                : try_natural_spawn(world,store,p,g_spawn_fast,day_time,&hostile_near,&passive_near,gate,
                                    players,player_count);
            if (accepted>0) {
                log_mob("natural spawn tick=%llu player=%d count=%d",
                        static_cast<unsigned long long>(tick_index), p.entity_id, world.count);
                if (g_spawn_fast) break;  // fast 模式每 tick 最多 1 只，便于观察
            }
        }
    }

    // 2) 逐 mob 推进 AI / 物理 / 近战。
    world.births.clear();
    navigation::Budget path_budget;
    path_budget.first = world.path_cursor;
    world.path_cursor = path_budget.next;
    for (int i = world.count - 1; i >= 0; --i) {
        Mob& m = world.mobs[i];
        if (!m.active || m.pending_spawn || !loaded(world, m.x, m.z)) continue;
        if (m.origin == Origin::end_battle && (!players || !player_count)) continue;
        if (m.age_ticks < (std::numeric_limits<int>::max)()) ++m.age_ticks;
        if (m.villager_data && m.villager_data->shake) --m.villager_data->shake;
        breeding::age(m);
        if (!m.love_ticks && m.court.partner) stop_courtship(m);
        m.hurt_this_tick = false;
        if (m.hurt_ticks > 0) --m.hurt_ticks;
        if (m.attack_cooldown > 0 && !m.flight) --m.attack_cooldown;
        if (m.glow_added_this_tick) m.glow_added_this_tick = false;
        else if (m.glow_ticks > 0 && --m.glow_ticks == 0) {
            world.potions.push_back({m.wire_id,m.pool_slot,{PotionTimers::glowing,0,PotionState::defaults,1},false});
        }
        int slowed=0, swiftness=0, weak=0, strength=0, jump=0, lift=0;
        bool slow_fall=false;
        m.poison_hit = m.regen_hit = false;
        if (m.tipped.active) {
            slowed = m.tipped.level(PotionTimers::slowness);
            swiftness = m.tipped.level(PotionTimers::speed);
            weak = m.tipped.level(PotionTimers::weakness);
            strength = m.tipped.level(PotionTimers::strength);
            jump = m.tipped.level(PotionTimers::jump_boost);
            lift = m.tipped.level(PotionTimers::levitation);
            slow_fall = m.tipped.has(PotionTimers::slow_falling);
            m.poison_hit = m.health > 1. && m.tipped.due(PotionTimers::poison,25,m.age_ticks);
            m.regen_hit = m.health < m.def->max_health && m.tipped.due(PotionTimers::regeneration,50,m.age_ticks);
            m.tipped.advance(m.wire_id,m.pool_slot,m.age_ticks,m.poison_hit,m.regen_hit,world.potions);
        }

        if (m.def && m.def->id == shulker::type) {
            city_residents::tick_shell(world,m,players,player_count,targets,peaceful);
            continue;
        }
        if (m.boss) {
            wither::step(world,m,players,player_count,targets,difficulty);
            pool_write_position(m.pool_slot,m.x,m.y,m.z);
            continue;
        }
        if (m.origin == Origin::end_battle) {
            const auto next = end::path(m.age_ticks);
            if (!loaded(world, next.x, next.z)) {
                --m.age_ticks;
                continue;
            }
            if (world.battle.override_until != next.phase) {
                world.battle.override_until = -1;
                world.battle.phase = next.phase;
            }
            world.battle.age = m.age_ticks;
            m.vx = next.x - m.x;
            m.vy = next.y - m.y;
            m.vz = next.z - m.z;
            m.x = next.x;
            m.y = next.y;
            m.z = next.z;
            m.yaw = next.yaw;
            m.on_ground = false;
            pool_write_position(m.pool_slot, m.x, m.y, m.z);
            dragon_pose(m.wire_id, world.battle.phase >= 5 && world.battle.phase <= 7);
            // Contact damage is rechecked by the host after plugin callbacks.
            if (!m.attack_cooldown) {
                bool touched = false;
                for (int pi = 0; pi < player_count; ++pi) {
                    if (targets && !targets[pi].attackable) continue;
                    const auto& p = players[pi];
                    const auto eye = targets ? targets[pi].eye_height : 1.62;
                    if (!mc::combat::melee_in_reach(store, m.x,m.y,m.z,p.x,p.y,p.z,16.,1.5,eye)) continue;
                    world.attacks.push_back({m.wire_id,m.pool_slot,p.entity_id,6.,m.x,m.y,m.z});
                    touched = true;
                }
                if (touched) m.attack_cooldown = 40;
            }
            continue;
        }

        if (m.dragon_parts) {
            // A command-spawned dragon has no battle AI. Keep the displayed
            // hover phase and its geometry instead of running ground AI.
            m.vx = m.vy = m.vz = 0;
            m.on_ground = false;
            continue;
        }

        if (m.flight) ghast::move(store, dimension, m, *m.flight, [&] { return rng_unit(world); });

        const bool is_enderman=m.def && m.def->id==enderman::type;
        const bool is_piglin=m.def && m.def->id==enderman::piglin;
        const bool neutral=is_enderman || is_piglin;
        const bool hostile=!peaceful && m.def && m.def->hostile && (!neutral || m.anger_ticks);
        int watching=0;
        double observer_sq=enderman::follow_sq, observer_dx=0., observer_dz=0.;
        const bool is_blaze = m.def && m.def->id == blaze::type;
        // Ranged attackers require a clear, loaded ray to the victim's eyes.
        std::int32_t target_id = 0;
        double target_dx = 0.0, target_dz = 0.0, target_distance_sq = 1e9, target_y = 0;
        double target_eye = 1.62;
        double nearest_any = 1e9;
        bool former_in_range = false;
        if (players != nullptr) {
            for (int pi = 0; pi < player_count; ++pi) {
                const double dx = players[pi].x - m.x;
                const double dy = players[pi].y - m.y;
                const double dz = players[pi].z - m.z;
                const double d2 = dx * dx + dy * dy + dz * dz;
                if (d2 < nearest_any) nearest_any = d2;
                // Creative observers keep the world active without diverting
                // aggro. A mode change also invalidates the former route below.
                if (targets && !targets[pi].attackable) continue;
                if (neutral && m.anger_ticks) {
                    if (m.anger_target==std::array<std::uint8_t,16>{}) {
                        if (!mc::rules::enabled(mc::rules::Id::UniversalAnger)) continue;
                    } else if (!targets || targets[pi].uuid!=m.anger_target) continue;
                }
                if (is_enderman && !peaceful && targets && d2<observer_sq &&
                    enderman::looking(targets[pi].look,-dx,enderman::eye-dy-targets[pi].eye_height,-dz) &&
                    ghast::sight(store,m,players[pi].x,players[pi].y,players[pi].z,
                                  targets[pi].eye_height,enderman::eye)) {
                    watching=players[pi].entity_id;
                    observer_sq=d2;
                    observer_dx=dx;
                    observer_dz=dz;
                }
                if (!hostile || d2 >= target_distance_sq) continue;
                if (neutral) {
                    if (d2>(is_enderman ? enderman::follow_sq : 35.*35.)) continue;
                } else if (m.flight) {
                    if (!(d2 < ghast::range_sq)) continue;
                    const bool retained = m.target_player == players[pi].entity_id;
                    if (retained) former_in_range = true;
                    if (!retained && std::abs(dy) > 4.) continue;
                    if (!ghast::sight(store, m, players[pi].x, players[pi].y, players[pi].z,
                                      targets ? targets[pi].eye_height : 1.62)) continue;
                } else if (is_blaze) {
                    if (!(d2 < blaze::range_sq) ||
                        !ghast::sight(store, m, players[pi].x, players[pi].y, players[pi].z,
                                      targets ? targets[pi].eye_height : 1.62, blaze::eye)) continue;
                } else if (!(d2 <= kAggroRange * kAggroRange)) continue;
                target_distance_sq = d2;
                target_id = players[pi].entity_id;
                target_dx = dx;
                target_y = players[pi].y;
                if (targets) target_eye = targets[pi].eye_height;
                target_dz = dz;
            }
        }
        if (m.anger_ticks && is_enderman && target_id!=m.target_player)
            m.focus.screaming=target_id!=0;
        if (m.anger_ticks && (!target_id || m.anger_target==std::array<std::uint8_t,16>{}) && --m.anger_ticks==0) {
            target_id=0;
            m.anger_target={};
            m.focus={};
        }
        bool freeze=false;
        if (is_enderman) {
            auto& focus=m.focus;
            if (focus.teleport_delay>0) --focus.teleport_delay;
            const bool wet=!peaceful && m.age_ticks%10==0 && enderman::soaked(world,m);
            if (wet) world.attention.push_back({m.wire_id,0,enderman::Reason::water});
            const bool leave=!wet && !peaceful && !focus.teleport_delay && dimension==0 &&
                sky.open && sky.darkening<4 && m.age_ticks-focus.target_age>=600 &&
                mc::sky::exposed_roll(sky.darkening,static_cast<float>(rng_unit(world))) &&
                enderman::daylight(world,m);
            if (leave) {
                // One request at most. Do not simultaneously start a stare or
                // melee attack when breaking off a pursuit in bright sunlight.
                world.attention.push_back({m.wire_id,0,enderman::Reason::daylight});
                focus.teleport_delay=10;
                m.anger_ticks=0;
                m.anger_target={};
                m.target_player=target_id=0;
                focus.screaming=focus.stared=false;
                focus.observe(0);
                m.route.cancel();
                freeze=true;
            } else if (!m.anger_ticks) {
                if (focus.observe(watching) && !wet)
                    world.attention.push_back({m.wire_id,watching,enderman::Reason::acquire});
                freeze=watching && focus.ticks<=enderman::attention && !focus.retry;
            } else {
                freeze=watching && watching==target_id && target_distance_sq<=256.;
                if (!wet && !focus.teleport_delay && freeze && target_distance_sq<16.) {
                    world.attention.push_back({m.wire_id,target_id,enderman::Reason::stare});
                    focus.teleport_delay=10;
                }
                if (!wet && target_id && !watching && target_distance_sq>256.) {
                    if (++focus.distant>=30 && !focus.teleport_delay) {
                        world.attention.push_back({m.wire_id,target_id,enderman::Reason::toward});
                        focus.distant=0;
                    }
                } else focus.distant=0;
            }
        }
        const bool archer=m.def && skeleton::archer(m.def->id);
        if (archer) {
            const bool seen=target_id && target_distance_sq<=skeleton::range_sq &&
                ghast::sight(store,m,m.x+target_dx,target_y,m.z+target_dz,target_eye,skeleton::eye);
            if (m.bow.advance(m.attack_cooldown,m.def->id,difficulty,seen,target_id!=m.target_player,
                              target_distance_sq,[&] { return rng_unit(world); }))
                world.attacks.push_back({m.wire_id,m.pool_slot,target_id,0.,m.x,m.y,m.z});
        }
        const bool is_creeper=m.def && m.def->id==creeper::type;
        if (is_creeper) {
            const bool seen=target_id && target_distance_sq<=creeper::maintain_sq &&
                ghast::sight(store,m,m.x+target_dx,target_y,m.z+target_dz,target_eye,
                             mc::combat::mob_eye_height(*m.def));
            m.fuse.advance(m.explosive,seen,target_distance_sq);
        }
        const bool swelling=is_creeper && (m.fuse.swelling || m.fuse.ready(m.explosive));
        const bool volley = is_blaze && target_id && target_distance_sq >= blaze::melee_sq;
        if (is_blaze && m.volley.advance(m.attack_cooldown,volley,target_id != m.target_player))
            world.attacks.push_back({m.wire_id,m.pool_slot,target_id,0.,m.x,m.y,m.z});
        if (m.target_player != target_id || volley || swelling) m.route.cancel();
        if (m.flight) {
            // Cover unwinds the charge. A new target, death, a dimension
            // change or switching to creative/spectator cancels it outright.
            if (target_id != 0 && target_id != m.target_player) m.flight->charge = 0;
            if (target_id != 0 || !former_in_range) m.target_player = target_id;
            if (m.flight->shoot(m, m.target_player != 0, target_id != 0)) {
                world.attacks.push_back({m.wire_id,m.pool_slot,target_id,0.,m.x,m.y,m.z});
            }
        } else m.target_player = target_id;
        const motion::Size size(*m.def,m.size_scale());

        double move_dx = 0.0, move_dz = 0.0, speed = 0.0;
        Mob* mate = m.love_ticks ? find_mate(world,m) : nullptr;
        if (m.flight) {
            move_dx = target_id ? target_dx : m.vx;
            move_dz = target_id ? target_dz : m.vz;
        } else if (freeze) {
            m.route.cancel();
            move_dx=observer_dx;
            move_dz=observer_dz;
        } else if (archer && m.bow.seen) {
            // Hold a stable aim through the initial draw. Once established,
            // strafe at half pace, testing the leading corners for hazards.
            if (m.bow.strafing(target_distance_sq)) {
                const auto horizontal=std::hypot(target_dx,target_dz);
                if (horizontal>1.e-6 && m.on_ground) {
                    const auto side=m.bow.clockwise ? 1. : -1.;
                    const auto forward=m.bow.backwards ? -1. : 1.;
                    move_dx=(forward*target_dx-side*target_dz)/horizontal;
                    move_dz=(forward*target_dz+side*target_dx)/horizontal;
                    speed=.075;
                    if (!safe_ground_step(store,m,move_dx*speed,move_dz*speed)) {
                        m.bow.clockwise=!m.bow.clockwise;
                        speed=0.;
                    }
                }
            }
            m.yaw=static_cast<float>(std::atan2(-target_dx,target_dz)*180./3.141592653589793);
        } else if (swelling) {
            move_dx = target_dx;
            move_dz = target_dz;
        } else if (volley) {
            move_dx = target_dx;
            move_dz = target_dz;
            // Blazes rise to acquire elevated targets. Collision is still
            // resolved by motion::move, including ceilings and knockback.
            if (target_y + target_eye > m.y + blaze::eye + .5)
                m.vy += (.3 - m.vy) * .3;
        } else if (m.villager_data) {
            const auto heading=residents::step(world,m,players,player_count,tick_index,day_time,path_budget,i);
            world.path_cursor=path_budget.next;
            move_dx=heading.x;
            move_dz=heading.z;
            speed=heading.speed;
        } else if (mate) {
            const auto heading = navigation::steer(store, size, m, mate->x, mate->y, mate->z,
                                                   m.route, path_budget, m.wire_id, i);
            world.path_cursor = path_budget.next;
            move_dx = heading.x;
            move_dz = heading.z;
            speed = heading.speed;
            if (m.court.advance(m.wire_id, breeding::distance_sq(m,*mate))) {
                world.births.emplace_back(m.wire_id,mate->wire_id);
            }
        } else if (target_id != 0) {
            // Stop at contact range. Advancing a fixed step through the target's
            // centre made a stationary pair oscillate and emit movement every tick.
            const auto heading = navigation::steer(store, size, m, m.x + target_dx,
                target_y, m.z + target_dz, m.route, path_budget, m.wire_id, i);
            world.path_cursor = path_budget.next;
            move_dx = heading.x;
            move_dz = heading.z;
            speed = heading.speed;

            if (!is_creeper && !archer && target_distance_sq <= kAttackReachSq && m.attack_cooldown <= 0 &&
                mc::combat::melee_in_reach(store, m.x, m.y, m.z,
                    m.x + target_dx, target_y, m.z + target_dz, kAttackReachSq,
                    mc::combat::mob_eye_height(*m.def), target_eye)) {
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
                // A zero damage entry would otherwise be routed as a ranged attack.
                if (weak || strength) ev.damage=(std::max)(0.,ev.damage - 4. * weak + 3. * strength);
                if (ev.damage>0.) world.attacks.push_back(ev);
                m.attack_cooldown = kAttackCooldown;
                log_mob("mob attack wire=%u -> player=%d dmg=%.2f", m.wire_id, target_id, ev.damage);
            }
        } else {
            // 游荡：每 60..120 tick 换一次方向。
            if (m.wander_ticks <= 0) {
                const double a = rng_unit(world) * 6.283185307179586;
                m.wander_dx = std::cos(a);
                m.wander_dz = std::sin(a);
                m.wander_ticks = 60 + static_cast<int>(rng_next(world) % 61u);
            }
            --m.wander_ticks;
            move_dx = m.wander_dx;
            move_dz = m.wander_dz;
            speed = 0.06;
            if (dimension == 1 && m.def->id == 41 && m.on_ground &&
                    !safe_ground_step(store,m,move_dx*speed,move_dz*speed)) {
                m.wander_ticks = 0;
                speed = 0;
            }
        }

        if (slowed || swiftness) speed = std::clamp(speed * (1. - .15 * slowed) * (1. + .2 * swiftness), 0., 3.2);
        const double old_x = m.x, old_z = m.z;
        if (is_blaze && !m.on_ground && m.vy < 0.) m.vy *= .6;
        if (!m.flight) {
            const double dx = move_dx * speed, dz = move_dz * speed;
            const bool moved = jump || slow_fall || lift
                ? motion::move<true>(store, size, m, dx, dz, jump, slow_fall, lift)
                : motion::move(store, size, m, dx, dz);
            if (!moved && m.on_ground) m.wander_ticks = 0;
        }
        if (!m.flight && !volley && !swelling && !m.bow.seen && !freeze && (target_id != 0 || mate || m.villager_data)) m.route.feedback(m, old_x, old_z, move_dx, move_dz, speed);
        if (!m.bow.seen && (speed > 0.0 || m.flight || volley || swelling || freeze) && (std::fabs(move_dx) > 1.0e-6 || std::fabs(move_dz) > 1.0e-6)) {
            m.yaw = static_cast<float>(std::atan2(-move_dx, move_dz) * 180.0 / 3.141592653589793);
        }
        if (m.y < -70.0) {
            log_mob("mob fell out of world wire=%u", m.wire_id);
            remove_mob_at(world, i);
            continue;
        }

        // Leaving a farm, going through a portal or logging off must not
        // erase livestock. Only compare with players present in this world.
        if (!m.boss && m.def && m.def->hostile && !m.hatched && !m.love_ticks && !m.cooldown &&
            player_count>0 && nearest_any>kDespawnRange*kDespawnRange) {
            if (m.out_of_range_ticks<=kDespawnTicks) ++m.out_of_range_ticks;
            if (nearest_any>128.*128. || (m.out_of_range_ticks>kDespawnTicks && rng_next(world)%800u==0)) {
                log_mob("mob despawn (out of range) wire=%u",m.wire_id);
                remove_mob_at(world,i);
                continue;
            }
        } else {
            m.out_of_range_ticks=0;
        }

        // 同步实体池权威坐标/血量（战斗侧车/拾取等按槽读取）。
        if (m.pool_slot >= 0) {
            pool_write_position(m.pool_slot, m.x, m.y, m.z);
            mc_entity_set_health(m.pool_slot, m.health);
        }
    }
}

} // namespace mc::mobs
