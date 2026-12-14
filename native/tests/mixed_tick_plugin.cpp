// Test-only native plugin. Only run on a disposable 4x4 chunk fixture.
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include "astrium/plugin.h"
#include "mcchajian/registry/api.h"
#include "mcchajian/registry/state.h"
#include "store.h"
#include "entitypool.h"
#include "itemdrop.h"
#include "blockupdates.h"
#include "redstone.h"

namespace {
const AstriumHostApi* api;
int lanes, mobs, drops, ids[512], errors, length, backup;
uint64_t last_writes, last_evals, start_tick;
uint32_t wire, stone, source, lamp, lamp_on;
uint64_t half_period = 1, lamp_checks, lamp_lit;
uint64_t frames, updates, aged, digest = 14695981039346656037ULL;
int option(const char* key, int limit) {
    const char* raw = std::getenv(key);
    const int n = raw ? std::atoi(raw) : -1;
    return n >= 0 && n <= limit ? n : -1;
}
uint32_t state(const char* name) {
    const int id = mc_reg_find_block(name);
    return id < 0 ? 0 : mc_reg_block_default_state(static_cast<uint32_t>(id));
}
// 只在开始带载时采样一次，区分玩家绑定、其他活跃槽和实际可分配槽。
void report_slots() {
    auto* host = static_cast<AstriumHost*>(api->host);
    if (!api->query_capability) return;
    auto* pool = static_cast<const AstriumEntityApi*>(api->query_capability(host, ASTRIUM_CAP_ENTITY_POOL));
    if (!pool || pool->struct_size < sizeof(AstriumEntityApi)) return;
    const auto capacity = pool->capacity(host);
    const auto online = pool->player_count(host);
    unsigned players = 0, others = 0, mapped = 0;
    for (uint32_t i = 0; i < capacity; ++i) {
        AstriumEntityState e{};
        if (!pool->state(host, i, &e)) continue;
        if (e.type == mc_entity_type_player) ++players;
        else ++others;
    }
    for (uint32_t i = 0; i < online; ++i) {
        AstriumPlayerState player{};
        AstriumEntityState e{};
        if (pool->player_at(host, i, &player) && player.slot < capacity &&
            pool->state(host, player.slot, &e) && e.type == mc_entity_type_player) ++mapped;
    }
    std::printf("[pool-sample] capacity=%u online=%u mapped=%u player_slots=%u other_slots=%u free=%u\n",
                capacity, online, mapped, players, others, capacity - players - others);
    if (std::getenv("ASTRIUM_POOL_DEBUG") != nullptr) {
        for (uint32_t i = 0; i < capacity; ++i) {
            AstriumEntityState e{};
            if (!pool->state(host, i, &e)) continue;
            if (e.type != mc_entity_type_player) continue;
            bool mapped_here = false;
            for (uint32_t p = 0; p < online; ++p) {
                AstriumPlayerState player{};
                if (pool->player_at(host, p, &player) && player.slot == static_cast<int32_t>(i)) {
                    mapped_here = true;
                    break;
                }
            }
            std::printf("[pool-debug] slot=%u entity_id=%u mapped=%d pos=(%.2f,%.2f,%.2f)\n",
                        i, e.uid, mapped_here ? 1 : 0, e.x, e.y, e.z);
        }
    }
}
#ifdef ASTRIUM_ROOF_BENCH
#include "roof_churn.h"
#endif
#ifdef ASTRIUM_ROOF_STRESS_BENCH
#include "roof_stress.h"
#endif
void tick(void*, AstriumEventKind, void* ptr) {
    auto* store = mc_store_current();
    // 等待两个观察者进入 PLAY，再从同一个绝对 tick 开始输入。
    const auto index = static_cast<AstriumTickEvent*>(ptr)->tick_index;
    if (index < start_tick) return;
    const auto t = index - start_tick;
    if (!store || !mc_redstone_is_ready() || errors) { ++errors; return; }
#ifdef ASTRIUM_ROOF_BENCH
    tick_roof(store, t);
#endif
#ifdef ASTRIUM_ROOF_STRESS_BENCH
    tick_roof_stress(store, t);
#endif
    // 本 tick 观察上次输入。灯断电后延迟 4 tick 复核；周期模式验证每条线的灯。
    const bool periodic = half_period > 1;
    const bool expect_lit = t && ((t - 1) % (2 * half_period) < half_period + 4);
    const bool switched = t && (t - 1) % half_period == 0;
    // 独立电路分散在三个起点列，留两格空隙。
    for (int i = 0; i < lanes; ++i) {
        const int x = 1 + (i % 3) * 20, z = 1 + (i / 3) * 3, y = 96;
        if (!t) {
            for (int k = 0; k <= length + 1; ++k) {
                if (!mc_store_apply_silent(store, x+k, y-1, z, stone) ||
                    !mc_store_apply_silent(store, x+k, y, z,
                        k == 0 ? 0u : (k == length + 1 ? (backup ? source : lamp) : wire))) ++errors;
            }
            if (backup) mc_world_updates_notify(x + length + 1, y, z, 0, source);
        } else {
            for (int k = 1; k <= length + 1; ++k) {
                const auto current = mc_store_get(store, x+k, y, z);
                if (periodic && k == length + 1) {
                    ++lamp_checks;
                    lamp_lit += current == lamp_on;
                    if (current != (expect_lit ? lamp_on : lamp)) {
                        if (!errors) std::printf("[lamp-error] t=%llu lane=%d actual=%u lit=%d\n",
                                                 t, i, current, static_cast<int>(expect_lit));
                        ++errors;
                    }
                }
                digest ^= current;
                digest *= 1099511628211ULL;
            }
        }
        if (periodic && t % half_period != 0) continue;
        const auto prev = mc_store_get(store, x, y, z);
        const auto next = ((t / half_period) & 1) ? 0u : source;
        if (!mc_store_apply_silent(store, x, y, z, next) ||
            mc_world_updates_notify(x, y, z, prev, next) < 0) ++errors;
    }
    if (!t) {
        report_slots();
        for (int i = 0; i < mobs; ++i) {
            ids[i] = mc_entity_spawn(1, 1 + (i % 32) * 2, 100, 1 + (i / 32) * 2, 20.0);
            if (ids[i] < 0) ++errors;
        }
    }
    if (errors) return;
    for (int i = 0; i < mobs; ++i) {
        mc_entity_set_health(ids[i], 20.0);
        mc_entity_damage(ids[i], 1.0);
        if (mc_entity_health(ids[i]) != 19.0) ++errors;
        ++updates;
    }
    // 用真实年龄确认网络 tick 推进了物理；过期后重新补入，不用空槽充数。
    int live = mc_itemdrop_active_count();
    for (int i = 0; i < live; ++i) {
        mc_itemdrop_view view{};
        if (mc_itemdrop_view_at(i, &view) && view.age_ticks) ++aged;
    }
    for (int i = live; i < drops; ++i) {
        // 64×64 网格全部落在已装载的 4×4 区块内，间距 1 格（>0.5 合并半径）。
        const double x = 0.5 + (i % 64);
        const double z = 0.5 + (i / 64);
        if (mc_itemdrop_spawn(store, x, 114.0, z, 1, 1) < 0) ++errors;
    }
    // 在引擎关闭前取累计值，未触发传播或队列溢出的样本不用于性能比较。
    mc_redstone_stats rs{};
    mc_world_update_stats queue{};
    mc_redstone_stats_get(&rs);
    mc_world_updates_stats(&queue);
    if (queue.dropped || (switched && lanes && rs.wire_writes == last_writes)) ++errors;
    last_writes = rs.wire_writes;
    last_evals = rs.wire_evals;
    if (errors || t == 39 || (t && t % 200 == 0)) {
        std::printf("[load] tick=%llu wire=%llu evals=%llu dropped=%llu pending=%u hash=%016llx\n",
                    t, rs.wire_writes, rs.wire_evals, queue.dropped, queue.pending, digest);
    }
    ++frames;
}
}
extern "C" ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_init(const AstriumHostApi* host, AstriumPluginInfo* info) {
    if (!host || host->abi_version != ASTRIUM_ABI_VERSION || !info) return -1;
    api = host;
    *info = {"mixed-tick", "Mixed tick benchmark", "1", ASTRIUM_ABI_VERSION};
    return 0;
}
extern "C" ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_enable(AstriumPlugin* self) {
    const auto* opt = std::getenv("ASTRIUM_DISPOSABLE_BENCH");
    if (!opt || std::strcmp(opt, "1")) return -1;
    start_tick = option("BENCH_SYNC", 1) == 1 ? 100u : 0u;
    length = option("BENCH_WIRE_LENGTH", 15);
    backup = option("BENCH_BACKUP", 1);
    if (length < 2 || backup < 0) return -1;
    lanes = option("BENCH_LANES", 60);
    mobs = option("BENCH_MOBS", 512);
    drops = option("BENCH_DROPS", 65535);
    wire = state("redstone_wire"); source = state("redstone_block"); stone = state("stone"); lamp = state("redstone_lamp");
    if (lanes < 0 || mobs < 0 || drops < 0 || !wire || !source || !stone || !lamp) return -1;
    if (std::getenv("BENCH_LAMP_HALF")) {
        const int half = option("BENCH_LAMP_HALF", 200);
        if (half != 1) {
            if (half < 5 || backup || !lanes) return -1;
            const auto id = static_cast<uint32_t>(mc_reg_find_block("redstone_lamp"));
            const char* key = "lit";
            const char* value = "true";
            lamp_on = mc_reg_state_of(id, &key, &value, 1);
            value = "false";
            if (mc_reg_state_of(id, &key, &value, 1) != lamp || lamp_on == lamp ||
                mc_reg_block_of_state(lamp_on) != id) return -1;
            half_period = static_cast<uint64_t>(half);
        }
    }
#if defined(ASTRIUM_ROOF_BENCH) || defined(ASTRIUM_ROOF_STRESS_BENCH)
    if (half_period != 1 || backup || !start_tick) return -1;
    const char* key = "lit";
    const char* value = "true";
    lamp_on = mc_reg_state_of(static_cast<uint32_t>(mc_reg_find_block("redstone_lamp")), &key, &value, 1);
    if (!lamp_on || lamp_on == lamp) return -1;
#endif
    return api->subscribe(self, ASTRIUM_EV_TICK, tick, nullptr);
}
extern "C" ASTRIUM_PLUGIN_EXPORT int ASTRIUM_CALL astrium_plugin_disable(AstriumPlugin*) {
    if (half_period > 1) {
        std::printf("[lamp-check] half=%llu checked=%llu lit=%llu\n", half_period, lamp_checks, lamp_lit);
    }
#ifdef ASTRIUM_ROOF_BENCH
    std::printf("[roof] checked=%llu edges=%llu\n", roof_checked, roof_edges);
#endif
#ifdef ASTRIUM_ROOF_STRESS_BENCH
    std::printf("[roof-stress] checked=%llu edges=%llu\n", roof_stress_checked, roof_stress_edges);
#endif
    std::printf("[mixed] frames=%llu updates=%llu aged=%llu hash=%016llx errors=%d wire=%llu evals=%llu\n",
                frames, updates, aged, digest, errors, last_writes, last_evals);
    return 0;
}
