// ============================================================================
//  native/src/world/playerdata.h —— 玩家存档（playerdata/*.dat）+ 统计（stats/*.json）
//
//  数据来源（vanilla / Bukkit / Paper 真实布局）：
//    <server dir>/<level-name>/playerdata/<uuid>.dat —— gzip 压缩的单条 NBT；
//    <server dir>/<level-name>/stats/<uuid>.json     —— 统计（vanilla 格式）；
//    <server dir>/usercache.json                     —— 玩家名 ↔ UUID 缓存。
//  本模块是上述文件的**唯一解析/写回实现**：C++ 网络层（进服读/退服写）与 Java
//  Bukkit API（OfflinePlayer / 统计）都经它，避免两份解析器产生不同答案。
//
//  设计（与 world-save 同款"外科手术式"写回）：
//    · 读：gzip 解压 → mc_nbt_parse()（bridge/nbt.h 通用 NBT 树）→ 按路径取
//      Pos/Rotation/Health/foodLevel/XpLevel/XpP/XpTotal/playerGameType/
//      bukkit.{firstPlayed,lastPlayed,lastKnownName}/Paper.{LastLogin,LastSeen}/
//      SpawnX,Y,Z+SpawnWorld；
//    · 写：在原 NBT 字节流里按精确偏移覆写同宽标量，按需拼接 Inventory 和缺失的
//      SelectedItemSlot。其他字节逐字节保留；写回前用 mc_nbt_parse 复验（标签数
//      符合预期、关键字段回读等于写入值），再 gzip 压缩 + 原子替换；
//    · 新玩家（文件不存在）：生成一份 vanilla 兼容的最小 .dat（Pos/Health/
//      Inventory/UUID/bukkit/Paper 等），不是"空文件假成功"；
//    · 失败语义：坏 gzip / 坏 NBT / 写回校验失败 → 明确错误码与 error 文本，
//      绝不静默写坏存档。
//
//  线程模型：读接口无全局可变状态；会话（进服读 → 退服写）是**线程局部**的，
//  每条连接线程各自持有（acceptor 每连接一个线程）。
//
//  环境变量（宿主在 JVM 创建前设置；Java 独立运行时可显式 configure）：
//    MCCHAJIAN_SERVER_PROPS → 服务器目录 = 其 dirname
//    MCCHAJIAN_LEVEL_NAME   → 世界名（默认 "world"）
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// ------------------------------------------------------------------ 状态码
#define MC_PD_OK              0
#define MC_PD_ERR_ARG       (-1)  // 参数为空/非法
#define MC_PD_ERR_IO        (-2)  // 打开/读取/写入失败
#define MC_PD_ERR_GZIP      (-3)  // gzip 头/体/CRC/长度非法
#define MC_PD_ERR_NBT       (-4)  // 解压后不是合法 NBT（或必需结构缺失）
#define MC_PD_ERR_VERIFY    (-5)  // 写回后复验失败（值回读不一致）
#define MC_PD_ERR_STATE     (-6)  // 会话状态错误（未 begin / 重复 begin）
#define MC_PD_ERR_JSON      (-7)  // 统计 JSON 非法
#define MC_PD_ERR_CAPACITY  (-8)  // 容量不足/文件过大

#define MC_PD_ERR_CONFLICT  (-9)  // A newer player file won the write race.

#define MC_PD_UUID_CAP      37
#define MC_PD_NAME_CAP      64
#define MC_PD_WORLD_CAP     128
#define MC_PD_ERROR_CAP     256
#define MC_PD_STAT_CAP      64
#define MC_PD_PATH_CAP      512
#define MC_PD_RECIPE_BOOK_CAP (1024U * 1024U)

// fix-reconnect-state（A3/A4）：玩家背包条目（vanilla Inventory 列表 → 本地槽序）。
#define MC_PD_INVENTORY_SLOTS 41   // 本地背包槽数：0..8 hotbar、9..35 main、36..39 armor、40 offhand
#define MC_PD_ITEM_ID_CAP     48   // "minecraft:xxx"（最长真实物品名 << 48）

// 玩家档案（值类型；无堆指针）。has_* = 存档里是否真实存在该字段。
// 背包条目（值类型；item_id 是 vanilla NBT 的 "id" 字符串，如 "minecraft:stone"）。
typedef struct mc_pd_item {
    int32_t local_slot;              // 本地背包槽序 0..40（不是 NBT 的 vanilla Slot 号）
    int32_t count;                   // ItemStack 数量（> 0）
    char    item_id[MC_PD_ITEM_ID_CAP];
} mc_pd_item;

typedef struct mc_player_profile {
    int32_t valid;                          // 1 = 文件存在且解析成功
    char    error[MC_PD_ERROR_CAP];         // 失败原因（UTF-8）

    char    uuid[MC_PD_UUID_CAP];           // 规范连字符小写 UUID
    char    name[MC_PD_NAME_CAP];           // bukkit.lastKnownName
    int32_t has_name;

    double  pos[3];                         // Pos
    int32_t has_pos;
    double  rotation[2];                    // Rotation（yaw, pitch）
    int32_t has_rotation;
    double  health;                         // Health
    int32_t has_health;
    int32_t food_level;                     // foodLevel
    int32_t has_food_level;
    double  food_saturation;                // foodSaturationLevel
    int32_t has_food_saturation;
    int32_t xp_level;                       // XpLevel
    int32_t has_xp_level;
    double  xp_p;                           // XpP
    int32_t has_xp_p;
    int32_t xp_total;                       // XpTotal
    int32_t has_xp_total;
    int32_t game_type;                      // playerGameType
    int32_t has_game_type;
    int32_t dimension_id;                   // 0=overworld 1=nether 2=end（由 Dimension 派生）
    int32_t has_dimension;

    // 床重生点（vanilla 玩家数据顶层 SpawnX/SpawnY/SpawnZ + SpawnWorld）
    int32_t spawn[3];
    char    spawn_world[MC_PD_WORLD_CAP];
    int32_t has_spawn;

    // ---- fix-reconnect-state：背包 / 手持槽（A3/A4，vanilla 顶层标签）----
    // Inventory = List<Compound>{Slot:Byte, id:String, count:Int}；
    // 这里按**本地背包槽序**（0..40，与服务端 PlayerInventory 一致）归并，
    // 而不是原样保存 NBT 的 vanilla 槽号（0..35 / 100..103 / -106）。
    int32_t   has_inventory;       // 存档里存在 Inventory 列表
    int32_t   inventory_count;     // 归并后的非空条目数（0..MC_PD_INVENTORY_SLOTS）
    mc_pd_item inventory[MC_PD_INVENTORY_SLOTS];
    int32_t   selected_item_slot;  // SelectedItemSlot（hotbar 0..8）
    int32_t   has_selected_item_slot;

    int64_t first_played_ms;                // bukkit.firstPlayed
    int32_t has_first_played;
    int64_t last_played_ms;                 // bukkit.lastPlayed
    int32_t has_last_played;
    int64_t last_login_ms;                  // Paper.LastLogin
    int32_t has_last_login;
    int64_t last_seen_ms;                   // Paper.LastSeen
    int32_t has_last_seen;

    int32_t tag_count;                      // 顶层 NBT 复合子标签总数（未知标签保留证据）
    int64_t nbt_bytes;                       // 解压后 NBT 字节数
    int64_t file_size;                       // 压缩文件字节数
    int64_t file_mtime_ms;                   // 文件修改时间（UTC epoch ms）
} mc_player_profile;

// ------------------------------------------------------------------ 配置/生命周期
// 显式配置数据目录（NULL = 回退环境变量/当前目录）。幂等。
int mc_playerdata_configure(const char* server_dir, const char* level_name);
int mc_playerdata_init(void);
void mc_playerdata_shutdown(void);
const char* mc_playerdata_last_error(void);

// 路径查询（诊断/自测）。uuid 可为 NULL（返回目录本身）。
int mc_playerdata_playerdata_path(const char* uuid, char* out, size_t cap);
int mc_playerdata_stats_path(const char* uuid, char* out, size_t cap);

// 数据文件是否存在（1/0；参数非法 -1）。
int mc_playerdata_exists(const char* uuid);

// ------------------------------------------------------------------ 读
// 读取 <playerdata>/<uuid>.dat 到 out。返回 MC_PD_OK；文件不存在返回 1
// （out=>valid=0，不是错误）；损坏返回负错误码。
int mc_playerdata_read(const char* uuid, mc_player_profile* out);
// 按显式路径读取（自测/工具用）。
int mc_playerdata_read_path(const char* path, mc_player_profile* out);

// 覆盖写：按 profile 里的 has_* 字段写回既有文件（无文件则生成最小存档）。
// 保留全部未知标签。成功 0；失败负错误码。
int mc_playerdata_write(const char* uuid, const mc_player_profile* in);

// ------------------------------------------------------------------ 进服读 / 退服写会话（线程局部）
// begin：读档（无文件 = 新玩家，out->valid=0）；成功 0，损坏负错误码。
int mc_playerdata_session_begin(const char* uuid, mc_player_profile* out);
int mc_playerdata_session_active(void);
// Publish immutable file bytes, never a pointer to the connection's TLS. A
// checkpoint uses its own temporary session, closed by end / accept / abort.
// The owner must prepare_close *before* capturing the final live values.
int mc_playerdata_session_publish(int entity_id, const char* name);
int mc_playerdata_checkpoint_begin(int entity_id, int reload);
int mc_playerdata_checkpoint_accept(void);
int mc_playerdata_session_prepare_close(void);
// 会话期间更新将要写回的字段（战斗/移动/经验接线预留）。
int mc_playerdata_session_set_health(double health);
int mc_playerdata_session_set_pos(double x, double y, double z);
int mc_playerdata_session_set_rotation(float yaw, float pitch);
int mc_playerdata_session_set_food(int food_level);
// Extended food state is kept in the active connection session. The public
// mc_player_profile layout and existing getter/setter signatures stay intact.
int mc_playerdata_session_read_metabolism(float* exhaustion, int* timer);
int mc_playerdata_session_set_metabolism(float saturation, float exhaustion, int timer);

// Optional session sidecar. No change to the published mc_player_profile layout.
// -1 denotes a cleared point, 0/1/2 the three attached vanilla dimensions.
typedef struct mc_pd_point {
    int32_t dimension;
    int32_t pos[3];
    float yaw, pitch;
    int32_t forced;
} mc_pd_point;
typedef struct mc_pd_points {
    mc_pd_point respawn;
    mc_pd_point last_death;
    int32_t changed;  // bit 0 respawn, bit 1 LastDeathLocation
} mc_pd_points;
int mc_playerdata_session_read_points(mc_pd_points* out);
int mc_playerdata_session_set_points(const mc_pd_points* points);
int mc_playerdata_session_set_xp(int level, int total, double progress);
// 设置写回时的玩家名（bukkit.lastKnownName；新玩家建档用）。
int mc_playerdata_session_set_name(const char* name);
// fix-reconnect-state：会话期间更新将要写回的状态（退服前由 Java 真实状态回填）。
// set_inventory：count<=0 表示清空（写回空 Inventory 列表）；items 为本地槽序。
// set_game_type：写回 playerGameType（必须等于运行时 gamemode，A5）。
int mc_playerdata_session_set_inventory(const mc_pd_item* items, int count);
// Extra stack fields for the current local slot as a disk NBT Compound with an empty root name.
// Slot, id, count and Count are omitted. Returns NULL and size 0 if no payload is present.
// The returned bytes belong to the session and are valid until the session changes.
const uint8_t* mc_playerdata_session_inventory_payload(int local_slot, size_t* size);
// Replace the inventory with an authoritative snapshot. Payload arrays follow items[] order.
// Each NULL/0 pair explicitly clears extra fields for that item. With count == 0 all arrays
// may be NULL. Every entry is validated and copied before any session state changes.
int mc_playerdata_session_set_inventory_payloads(const mc_pd_item* items, int count,
                                                 const uint8_t* const* payloads,
                                                 const size_t* sizes);
int mc_playerdata_session_set_selected_slot(int slot);
int mc_playerdata_session_set_game_type(int game_type);
// B2：退服写回 Dimension（0=overworld / 1=the_nether / 2=the_end）。
int mc_playerdata_session_set_dimension(int dimension_id);
// Vanilla PortalCooldown is a remaining tick count, not a host tick number.
int mc_playerdata_session_portal_cooldown(void);
int mc_playerdata_session_set_portal_cooldown(int ticks);
// The server-local recipeBook payload includes the compound's TAG_End and excludes its
// tag type and name. Returns 1 for a usable saved tag, 0 if absent, or a negative error.
// The returned byte span belongs to the session until end/abort.
int mc_playerdata_session_read_recipe_book(const uint8_t** data, size_t* size);
// Validate and copy a Java snapshot. NULL/0 preserves the current snapshot.
int mc_playerdata_session_set_recipe_book(const uint8_t* data, size_t size);

// Named documents include tag type and name. Returning zero signals a missing
// field. Setting zero bytes removes a field, while not setting it preserves it.
#define MC_PD_VALUES_CAP (2U * 1024U * 1024U)
enum { MC_PD_BUKKIT_VALUES, MC_PD_ABILITIES, MC_PD_ENDER_ITEMS, MC_PD_DOCUMENTS };
int mc_playerdata_session_read_document(int field, const uint8_t** data, size_t* size);
int mc_playerdata_session_set_document(int field, const uint8_t* data, size_t size);

int mc_playerdata_session_snapshot(mc_player_profile* out);
// Bit i denotes a single canonical Slot/id/count entry with no extra NBT in local slot i.
uint64_t mc_playerdata_session_prototype_slots(void);
// 会话基线（诊断）：1 = 会话活跃，0 = 无会话。
// out_has_file = begin 时是否已有存档；out_tag_count / out_nbt_bytes = 读入时的值。
int mc_playerdata_session_info(int* out_has_file, int* out_tag_count,
                               int64_t* out_nbt_bytes);

// end：把当前会话值写回 .dat（未知标签保留）。0 = 已写；1 = 无会话/未开始；
// 失败负错误码。out_after 非空时填入写回后的复验结果（tag_count 可对比）。
int mc_playerdata_session_end(mc_player_profile* out_after);
void mc_playerdata_session_abort(void);

// ------------------------------------------------------------------ 统计（vanilla stats/<uuid>.json）
// 读一条统计：1 = 存在，0 = 不存在（Bukkit 语义 = 0），负 = 错误。
int mc_stats_get(const char* uuid, const char* category, const char* key,
                 int64_t* out_value);
// 写一条统计（读-改-写整个 JSON，保留未知分类/键；原子替换）。
int mc_stats_set(const char* uuid, const char* category, const char* key,
                 int64_t value);
// 统计文件是否存在 / 统计条数（诊断）。
int mc_stats_exists(const char* uuid);
int mc_stats_count(const char* uuid, int* out_count);

// ------------------------------------------------------------------ usercache.json
// 按 UUID 查玩家名：1 = 找到；0 = 未找到；负 = 文件损坏。
int mc_usercache_lookup_name(const char* uuid, char* name_out, size_t cap);
// 按玩家名（大小写不敏感）查 UUID：1 = 找到；0 = 未找到；负 = 文件损坏。
int mc_usercache_lookup_uuid(const char* name, char* uuid_out, size_t cap);
// 缓存条目数；负 = 文件损坏。
int mc_usercache_count(void);

// ------------------------------------------------------------------ 自测/基准
// 读基准：重复 mc_playerdata_read_path iterations 次，返回总纳秒（失败 -1）。
int64_t mc_playerdata_bench_read(const char* path, int iterations);
// 统计读取基准：重复 mc_stats_get iterations 次，返回总纳秒（失败 -1）。
int64_t mc_stats_bench_get(const char* uuid, const char* category, const char* key,
                           int iterations);

#ifdef __cplusplus
}
#endif
