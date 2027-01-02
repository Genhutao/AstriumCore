// ============================================================================
//  方块实体（冻结接口；实现由 native/src/bridge/blockentity.cpp 提供）
//  契约：docs/contracts/blockentity-v1.md
// ============================================================================
#pragma once

#include <cstdint>

struct mc_chunk_store;

#ifdef __cplusplus
extern "C" {
#endif

typedef struct mc_be_info {
    char     id[64];
    int32_t  x, y, z;
    uint32_t item_count;
    uint32_t line_count;
} mc_be_info;

typedef struct mc_be_stats {
    uint64_t total;
    uint64_t with_items;
    uint64_t with_text;
    char     error[256];
} mc_be_stats;

int      mc_be_load(struct mc_chunk_store* s, const char* region_dir, mc_be_stats* out);
uint64_t mc_be_count(const struct mc_chunk_store* s);
int      mc_be_at(const struct mc_chunk_store* s, uint64_t i, mc_be_info* out);

// ---------------------------------------------------- 容器扩展（task-190）
// 容器 tick（tick 线程）：推进已跟踪/已装载区块内的 hopper 传输与 dispenser/
// dropper 触发；原地更新 BE 槽位/NBT、按需写方块状态、生成掉落物/放置方块请求。
// 返回本 tick 发生变化的 BE/方块条目数（0 = 无变化）。不直接发网络包；宿主
// acceptor 的 play_container_tick 消费 tick_containers 的变更做 0x08/比较器通知。
// 无客户端探针可直接调用本函数驱动节拍。
int mc_container_tick(struct mc_chunk_store* store);

// 容器槽位读写（探针/宿主辅助；不改方块状态，仅 BE 槽位）：
//   mc_container_set_slot: 在已存在的容器/发射器/漏斗 BE 上设置槽位；count=0 清空。
//     item 为 "minecraft:name"（缺命名空间自动补 minecraft:）；返回 0 成功，<0 失败。
//   mc_container_get_slot: 读取槽位；item_out 写 NUL 结尾 id（cap 不足截断并返回 -2）；
//     count_out 写数量（空槽写 0）。返回 0 成功，<0 失败。
int mc_container_set_slot(struct mc_chunk_store* store, int x, int y, int z, int slot,
                          const char* item, int count);
int mc_container_get_slot(struct mc_chunk_store* store, int x, int y, int z, int slot,
                          char* item_out, int item_cap, int* count_out);

// ---------------------------------------------------- 容器第二轮（task-193）
// 带磁盘 NBT 载荷的槽位读写（药水等带组件物品；payload 为块实体 Items 里
// 除 Slot/id/count 之外的 unnamed compound 序列化字节，空 = 原型物品）：
//   mc_container_set_slot_nbt: payload_len<=0 / payload==NULL 等价无载荷；
//     count=0 清空（忽略 payload）。返回 0 成功，<0 失败。
//   mc_container_get_slot_nbt: payload_out 容量不足时返回 -2（payload_len_out 写
//     实际长度；item/count 仍写出）；成功返回 0。
int mc_container_set_slot_nbt(struct mc_chunk_store* store, int x, int y, int z, int slot,
                              const char* item, int count, const unsigned char* payload,
                              int payload_len);
int mc_container_get_slot_nbt(struct mc_chunk_store* store, int x, int y, int z, int slot,
                              char* item_out, int item_cap, int* count_out,
                              unsigned char* payload_out, int payload_cap,
                              int* payload_len_out);

// 酿造台读取辅助（探针/宿主）：仅当坐标是 brewing_stand BE 时成功。
//   mc_brewing_state: 写 BrewTime（默认配方 0..400，可由插件调整）与 Fuel（剩余酿造次数）；返回 0/-1。
//   mc_brewing_potion: 读 slot 的 potion 状态（如 "minecraft:healing"；非药水返回 -1）。
int mc_brewing_state(struct mc_chunk_store* store, int x, int y, int z, int* brew_time_out,
                     int* fuel_out);
int mc_brewing_potion(struct mc_chunk_store* store, int x, int y, int z, int slot,
                      char* potion_out, int cap);

// /data get block 只读 NBT 视图（round 134）：把坐标处容器方块实体的权威快照输出为
// SNBT：{id:"minecraft:chest",x:..,y:..,z:..,Items:[{Slot:0b,id:"minecraft:stone",
// count:6},...]}，另附容器计时字段（hopper TransferCooldown；dispenser/dropper
// Triggered；熔炉族 BurnTime/CookTime/CookTimeTotal；酿造台 BrewTime/Fuel）。
// 返回：0 成功（out 写 SNBT）；1 该坐标不是方块实体；2 是方块实体但本运行时不暴露
// NBT（非容器 BE；id_out 写其 id）；-1 参数/未加载区块/读取失败（err_out 写原因）；
// -2 out 缓冲不足。物品的额外 NBT 载荷（药水等）暂不输出（只输出 Slot/id/count）。
int mc_be_data_snbt(const struct mc_chunk_store* store, int x, int y, int z,
                    char* out, int cap, char* id_out, int id_cap,
                    char* err_out, int err_cap);

// 命令的“读快照 → 修改 → 整批提交”。revision 是仅限当前版本的凭据；slot_count
// 来自容器本身（含酿造台燃料槽）。读取不创建缺失的磁盘 BE，旧接口语义不变。
int mc_be_data_snbt_versioned(const struct mc_chunk_store* store, int x, int y, int z,
                              char* out, int cap, char* id_out, int id_cap,
                              char* err_out, int err_cap, uint64_t* revision, int* slot_count);
typedef struct mc_container_command_slot {
    const char* item; // count==0 时为空
    int count;
    int source;       // -1 为新栈，或原快照中的唯一来源槽（复用服务端物品组件）
} mc_container_command_slot;

// 必须完整提交 slot_count 个槽，全部候选校验完成后才发布。0 成功，-1 无效，-2 快照已过期。
int mc_container_commit_items(const struct mc_chunk_store* store, int x, int y, int z,
                              uint64_t revision, const mc_container_command_slot* slots,
                              int slot_count);

// /item：版本凭据与上述快照一致。读取返回载荷实际长度，容量不足时不复制。
// replace 仅接收服务器物品编解码器产生的磁盘 NBT。copy 在同一把锁内核对两端
// 的版本并复制整栈，保留不经过 Java 物品模型的原始组件。-2 过期，-1 参数或数据无效。
#define MC_CONTAINER_COMMAND_MAX_PAYLOAD (2 * 1024 * 1024)
// An optional payload per slot, all taken from the same version. New non-empty
// stacks only. The complete batch shares the command payload byte budget.
typedef struct mc_container_component_view {
    const unsigned char* bytes;
    int length;
} mc_container_component_view;
int mc_container_commit_items_with_payloads(const struct mc_chunk_store* store,
        int x, int y, int z, uint64_t revision, const mc_container_command_slot* slots,
        int slot_count, const mc_container_component_view* payloads);

int mc_container_command_payload(const struct mc_chunk_store* store, int x, int y, int z,
                                 uint64_t revision, int slot, unsigned char* out, int capacity);
int mc_container_command_replace(const struct mc_chunk_store* store, int x, int y, int z,
                                 uint64_t revision, int slot, const char* item, int count,
                                 const unsigned char* payload, int payload_len);
int mc_container_command_copy(const struct mc_chunk_store* store, int x, int y, int z,
                              uint64_t revision, int slot, int sx, int sy, int sz,
                              uint64_t source_revision, int source_slot);

#ifdef __cplusplus
}

#include <array>
#include <compare>
#include <map>
#include <memory>
#include <optional>
#include <span>
#include <utility>
#include <string_view>
#include <string>
#include <vector>

struct mc_nbt_tag;

namespace mc::containers {

enum class Kind {
    none,
    chest,
    trapped_chest,
    furnace,
    blast_furnace,
    smoker,
    hopper,
    dispenser,
    dropper,
    brewing_stand,
    // 第 45 轮（B1a）：木桶与潜影盒（27 槽容器；追加在末尾以保持既有 Kind 数值稳定）。
    barrel,
    shulker_box
};
enum class Status { ok, absent, stale, invalid, unreadable, loot_pending };
using Revision = std::uint64_t;
inline constexpr int kMaxSlots = 27;

struct Position {
    int x, y, z;
    auto operator<=>(const Position&) const = default;
};

struct CommandCompareBudget {
    int cold_reads = 32;
    std::size_t bytes = 16U * 1024U * 1024U;
};
int compare_command_data(const mc_chunk_store* store, Kind kind, Position a, Position b,
                         CommandCompareBudget& budget);

struct Stack {
    std::string id;
    int count = 0;
    // Complete unnamed NBT compound of the original item fields other than Slot, id,
    // and count. Empty means no additional fields. Pass only server-owned payloads.
    std::vector<std::uint8_t> payload;
    bool operator==(const Stack&) const = default;
};

struct FurnaceTimers {
    int lit_time_remaining = 0;
    int lit_total_time = 0;
    int cooking_time_spent = 0;
    int cooking_total_time = 0;
    bool operator==(const FurnaceTimers&) const = default;
};

struct MenuProgress {
    std::array<int, 4> values{};
    int count = 0;
};

struct Snapshot {
    Kind kind = Kind::none;
    Revision revision = 0;
    Revision incarnation = 0;  // Stable for the lifetime of this block entity.
    int slot_count = 0;
    std::array<Stack, kMaxSlots> slots;
    FurnaceTimers timers;
    double cook_speed = 1.0;
    int brew_length = 400;
    bool has_recipe_history = false;
    // 容器扩展（task-190）：
    int transfer_cooldown = 0;  // hopper: NBT TransferCooldown（服务端 tick 冷却）
    bool triggered = false;     // dispenser/dropper: NBT Triggered 兼容镜像（状态以方块状态为准）
    // 容器第二轮（task-193）：brewing_stand 计时（NBT BrewTime / Fuel）。
    int brew_time = 0;          // 剩余酿造 tick（默认 400gt/次，0 = 未在酿造）
    int brew_fuel = 0;          // 剩余可酿造次数（烈焰粉每次充能 20）
    // Null on ordinary storage. Slot/timer changes share this immutable
    // document. An open listener changing a name or lock replaces it.
    std::shared_ptr<const std::vector<std::uint8_t>> presentation;
    Revision slot_revision = 0;
    // Progress and transfer cooldowns never invalidate a click. Slot edits,
    // including changing a slot and changing it back, always invalidate one.
    bool ticking_menu() const noexcept {
        return kind == Kind::hopper || kind == Kind::brewing_stand || kind == Kind::furnace ||
               kind == Kind::blast_furnace || kind == Kind::smoker;
    }
    Revision menu_revision() const noexcept {
        return ticking_menu() ? (slot_revision ? slot_revision : incarnation) : revision;
    }
    MenuProgress progress() const noexcept {
        if (kind == Kind::brewing_stand) return {{brew_time, brew_fuel}, 2};
        if (kind == Kind::furnace || kind == Kind::blast_furnace || kind == Kind::smoker)
            return {{timers.lit_time_remaining, timers.lit_total_time,
                     timers.cooking_time_spent, timers.cooking_total_time}, 4};
        return {};
    }
};

// The connection owns menu updates, including progress and the carried stack.
// Tick notifications describe only changes that also affect the world.
struct FurnaceTickChange {
    Position position;
    bool slots_changed = false;
    bool lit_changed = false;
    std::uint32_t block_state = 0;
};

using CookingOutputs = std::map<std::string_view, std::vector<std::uint8_t>>;
// Returns the number of changed furnaces, including pure progress changes.
int tick_furnaces(mc_chunk_store* store, std::vector<FurnaceTickChange>& out,
                  const CookingOutputs* components = nullptr);

// One hopper/dispenser/dropper tick change (task-190). Emitted by tick_containers().
//  * slots_changed: BE 槽位发生变化（宿主据此通知相邻比较器刷新模拟输出）。
//  * state_changed: 本 BE 的方块状态发生变化（hopper enabled / dispenser triggered），
//    block_state 为写回后的状态；宿主广播 0x08。
//  * block_changed: 发射器放置方块或漏斗操作堆肥桶，位置 = block_position。
//    宿主负责 0x08 广播 + 方块更新/红石通知；堆肥投料未升层时同值只发 1500。
struct ContainerTickChange {
    Position position{};
    Kind kind = Kind::none;
    Revision revision = 0;
    bool slots_changed = false;
    bool state_changed = false;
    std::uint32_t block_state = 0;
    bool block_changed = false;
    Position block_position{};
    std::uint32_t block_old_state = 0;
    std::uint32_t block_new_state = 0;
};

// Advance hopper/dispenser/dropper block entities by one server tick.
// Hopper: 8gt cooldown, push-then-pull (vanilla HopperBlockEntity order), pulls from
// container above or item entities above, pushes to facing container; stops while
// powered and mirrors block-state `enabled`. Dispenser/dropper: rising redstone edge
// schedules a 4gt dispense (triggered state mirrored); dropper inserts into facing
// container or drops 1 item; dispenser places block items into the facing cell when
// replaceable, otherwise drops like dropper. Returns number of emitted changes.
int tick_containers(mc_chunk_store* store, std::vector<ContainerTickChange>& out);

struct SlotEdit { int slot; Stack after; };
// A tile update owns only the fields selected here. Unrecognized chunk tags
// and unedited item stacks remain byte-for-byte in the repository.
struct TilePatch {
    static constexpr int persistent_data = 1, custom_name = 2, lock = 4;
    static constexpr int furnace_timers = 8, cooldown = 16, brewing_time = 32, fuel = 64;
    static constexpr int cooking = 128;
    static constexpr int metadata = persistent_data | custom_name | lock | cooking;
    int fields = 0;
    std::vector<std::uint8_t> values;
    FurnaceTimers timers{};
    int transfer_cooldown = 0;
    int brew_time = 0;
    int brew_fuel = 0;
};

struct TilePart {
    Position position{};
    std::uint32_t state = 0;
    Revision revision = 0, incarnation = 0, slot_revision = 0;
    int size = 0;
    std::vector<std::uint8_t> entity;
};

struct TileView {
    std::array<TilePart, 2> parts{};
    int count = 0;  // 0 = unchanged version poll
};

struct TileRequest {
    bool joined = false;
    std::array<Revision, 2> revisions{}, incarnations{}, slot_revisions{};
    std::span<SlotEdit> slots;
    const TilePatch* change = nullptr;  // nullptr = read
};

Status tile_inventory(const mc_chunk_store* store, Position hit, const TileRequest& request,
                      TileView& result);

struct Edit {
    Position position;
    Revision expected;
    std::span<const SlotEdit> slots;
    const FurnaceTimers* timers = nullptr;
    // task-190：hopper 冷却（TransferCooldown int）与 dispenser/dropper 兼容 Triggered。
    // nullptr = 不改该字段（既有调用方逐字节不变）。
    const int* transfer_cooldown = nullptr;
    const bool* triggered = nullptr;
    // task-193：brewing_stand 计时（BrewTime short / Fuel byte）。
    const int* brew_time = nullptr;
    const int* brew_fuel = nullptr;
    const TilePatch* tile = nullptr;
    const char* finished_recipe = nullptr;
    int* earned_xp = nullptr;
};

// Read a matching authoritative block. Retain the returned revision for commit. Revisions are allocated by the repository and expire
// on modification, destruction, replacement, or forget(store).
Status read(const mc_chunk_store* store, Position position, Kind kind, Snapshot& out);
Status commit(const mc_chunk_store* store, Position position, Revision expected,
              std::span<const SlotEdit> slots, const FurnaceTimers* timers = nullptr);
// All revisions and candidate changes are checked under the same repository lock.
// The dirty writer persists changes through its existing per-region atomic commit.
Status commit_many(const mc_chunk_store* store, std::span<const Edit> edits);

// 菜单顺序由 ChestBlock.getBlockType 决定，不由点击位置决定。两个独立的
// 27 槽实体保留各自的生命周期和 NBT；连接只需留存这个版本凭据。
struct ChestLayout {
    Kind kind = Kind::none;
    Position first{};                 // single 或 RIGHT（菜单 0..26）
    std::optional<Position> second;   // LEFT（菜单 27..53）
    bool operator==(const ChestLayout&) const = default;
};
struct ChestBinding {
    ChestLayout layout;
    std::array<Revision, 2> incarnations{};
    std::array<Revision, 2> revisions{};
};
Status read_chest(const mc_chunk_store* store, Position hit, Kind kind, ChestBinding& binding,
                  Snapshot& first, std::optional<Snapshot>& second);
bool chest_current(const mc_chunk_store* store, const ChestBinding& binding);
// 消费菜单编辑缓冲：原地按半箱切分并重映射为实体本地槽号。空编辑半同样参与 CAS。
Status commit_chest(const mc_chunk_store* store, const ChestBinding& binding,
                    std::span<SlotEdit> slots);

Kind kind_of_state(std::uint32_t state);
constexpr bool chest_kind(Kind kind) { return kind == Kind::chest || kind == Kind::trapped_chest; }

// 玩家操作只改变邻箱的 type，不替换其实体。事件前预览，提交时同锁重算并核对凭据。
struct ChestNeighbor {
    Position position;
    std::uint32_t before, after;
    Revision generation;
    bool operator==(const ChestNeighbor&) const = default;
};
struct ChestAction {
    float yaw = 0;
    std::optional<Position> secondary_hit;  // 潜行时仅允许与侧击的箱子连接
    std::optional<ChestNeighbor> neighbor;
};
bool preview_chest_action(const mc_chunk_store* store, Position position, std::uint32_t before,
                          std::uint32_t& after, ChestAction& action);

// Generation for an event proposal. Zero means this coordinate has no repository entry.
// This tracks managed block transitions and container edits. Ordinary state-only ABA is
// outside this witness. The final commit also checks the expected block state.
Revision block_generation(const mc_chunk_store* store, Position position);
Revision menu_generation(const mc_chunk_store* store, Position position, MenuProgress* progress = nullptr);
Status commit_ticking_menu(const mc_chunk_store* store, Position position, const Snapshot& seen,
                           std::span<const SlotEdit> slots, int* earned_xp = nullptr);

// Call after a positive event decision. Checks and publishes the block and its matching
// container generation under one repository lock. A supplied zero generation requires an
// untouched coordinate. For lossless drops, preflight with read(), pass its revision, and
// convert the returned removed snapshot only after success.
Status apply_block(mc_chunk_store* store, Position position, std::uint32_t expected_state,
                   std::uint32_t new_state, std::optional<Revision> expected_generation = {},
                   Snapshot* removed = nullptr, const ChestAction* chest = nullptr,
                   std::span<const std::uint8_t> shulker = {});

// Call synchronously on the authoritative block-write path, after the write and any
// cancellation/rollback. Real replacements are ordered in that same path. For a delayed
// removal pass the recorded revision. Attribute-only updates leave the revision alone.
// For lossless drops, preflight with read() while the old block is live, and pass its
// revision and `removed` after the write is confirmed. A successful removal moves the
// complete previous snapshot into `removed`. Drop conversion belongs to the caller.
Status block_changed(const mc_chunk_store* store, Position position, Kind before, Kind after,
                     Revision expected = 0, Snapshot* removed = nullptr);
// Call after the final flush and before store destruction or reloading its contents.
void forget(const mc_chunk_store* store);

// Internal worldsave hooks. The callback selects chunks and copies their block states
// under the repository lock. It must not reenter the repository or perform I/O. The
// returned coordinate span must remain valid until capture_for_save returns.
using ChunkCoordinate = std::pair<int, int>;
using ChunkUpdates = std::map<Position, std::vector<std::uint8_t>>;
using SaveUpdates = std::map<ChunkCoordinate, ChunkUpdates>;
using CaptureBlockStates = std::span<const ChunkCoordinate> (*)(void* context);
SaveUpdates capture_for_save(const mc_chunk_store* store, void* context,
                             CaptureBlockStates capture_states);
bool apply_chunk(const ChunkUpdates& updates, mc_nbt_tag* chunk, std::string& error);

}  // namespace mc::containers
#endif