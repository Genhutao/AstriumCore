// ============================================================================
//  native/src/world/bans.h —— 玩家封禁 / IP 封禁 / 白名单（纯 C ABI）
//
//  数据来源（vanilla / Bukkit 真实文件，全部与 server.properties 同目录）：
//    - banned-players.json：
//        [{"uuid":"<uuid>","name":"<name>","created":"<date>","source":"<src>",
//          "expires":"forever"|<date>,"reason":"<text>"}]
//    - banned-ips.json：
//        [{"ip":"<ip>","created":"<date>","source":"<src>",
//          "expires":"forever"|<date>,"reason":"<text>"}]
//    - whitelist.json：
//        [{"uuid":"<uuid>","name":"<name>"}]
//  日期为 vanilla 的 "yyyy-MM-dd HH:mm:ss Z"（本地时区，如 "2027-01-10 01:33:36 +0800"）；
//  解析同时接受 ISO-8601（"2027-01-10T01:33:36Z"）与 epoch 毫秒数字串。
//
//  设计（铁律：C++ 优先 + 不留遗留）：
//    · 本模块是封禁/白名单数据的**唯一权威**：C++ 登录路径（acceptor）与 Java
//      Bukkit API（BanList / OfflinePlayer / Server.getWhitelistedPlayers）都经这里，
//      数据只有一份，不会出现 Java/C++ 各解析一份的分裂；
//    · 登录热路径零文件 IO：首次使用时一次性装载成**不可变快照**，检查是纯内存
//      （UUID/IP 开放寻址哈希表 + 过期时间比较）；改快照（add/remove/reload）走
//      互斥锁并整体换入（读路径只在入口做一次 acquire 读）；
//    · 写回：add/remove 立即更新快照并原子落盘（同目录 tmp + 原子替换），
//      重启后仍生效；
//    · 过期语义：expires_ms != 0 且 now > expires_ms ⇒ 该条目视为失效（不拦截），
//      文件里的条目仍保留（与 vanilla 一致，pardon 才删除）；
//    · 白名单只在 white_list_enabled=1 时生效（server.properties 的 white-list，
//      或 Bukkit Server#setWhitelist 的运行期覆盖）；启用但没有 whitelist.json
//      ⇒ 名单为空 ⇒ 所有人被拒（vanilla 语义，绝不把"文件缺失"当成"不限制"）；
//    · 失败语义：文件不存在 = 空表（不是错误）；JSON 损坏 / 字段非法 = 明确错误码
//      + error 文本（登录路径按"拒绝并记录诊断"处理，绝不放行成假成功）。
//
//  线程模型：内部互斥保护可变状态；mc_bans_login_check 之类读接口线程安全。
//  环境变量（宿主在 JVM 创建前设置；Java 独立运行时可显式 configure）：
//    MCCHAJIAN_SERVER_PROPS  → 服务器目录 = 其 dirname（白名单/封禁/世界数据的根）
//    MCCHAJIAN_LEVEL_NAME    → 世界名（默认 "world"）
//    MCCHAJIAN_WHITELIST_JSON→ whitelist.json 完整路径（优先）
//    MCCHAJIAN_WHITE_LIST    → "true"/"false"（server.properties 的 white-list）
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// ------------------------------------------------------------------ 登录判定
#define MC_BANS_ALLOW            0  // 放行
#define MC_BANS_DENY_PLAYER_BAN  1  // 玩家封禁
#define MC_BANS_DENY_IP_BAN      2  // IP 封禁
#define MC_BANS_DENY_WHITELIST   3  // 不在白名单（white-list=true 时）
#define MC_BANS_DENY_NO_DATA     4  // 白名单启用但数据源不可用（明确拒绝，非放行）

// ------------------------------------------------------------------ 状态码
#define MC_BANS_OK              0
#define MC_BANS_ERR_ARG        (-1) // 参数为空/非法
#define MC_BANS_ERR_IO         (-2) // 打开/写入失败
#define MC_BANS_ERR_JSON       (-3) // JSON 语法/字段不合法
#define MC_BANS_ERR_CAPACITY   (-4) // 条目超上限
#define MC_BANS_ERR_STATE      (-5) // 未初始化/内部状态错误

// ------------------------------------------------------------------ 容量
// vanilla 服务器封禁表正常 < 200 条；上限公开以便诊断"文件异常"。
#define MC_BANS_MAX_PLAYERS     1024
#define MC_BANS_MAX_IPS         1024
#define MC_BANS_MAX_WHITELIST   4096
#define MC_BANS_UUID_CAP        37
#define MC_BANS_NAME_CAP        64
#define MC_BANS_IP_CAP          64
#define MC_BANS_SOURCE_CAP      128
#define MC_BANS_REASON_CAP      256
#define MC_BANS_ERROR_CAP       256
#define MC_BANS_PATH_CAP        512
#define MC_BANS_DENIAL_CAP      1024

// 一条封禁/白名单记录（值类型，无堆指针；列表查询按值拷贝给调用方）。
typedef struct mc_bans_entry {
    char    uuid[MC_BANS_UUID_CAP];      // 玩家/白名单：规范连字符小写 UUID；IP 条目为空
    char    name[MC_BANS_NAME_CAP];      // 玩家名（可空）
    char    ip[MC_BANS_IP_CAP];          // IP 封禁：规范化后的 IP 文本；玩家条目为空
    char    source[MC_BANS_SOURCE_CAP];  // 操作者（可空）
    char    reason[MC_BANS_REASON_CAP];  // 原因（可空）
    int64_t created_ms;                  // UTC epoch 毫秒；0 = 未知
    int64_t expires_ms;                  // UTC epoch 毫秒；0 = forever
    int32_t expired;                     // 1 = 当前时刻已过期（仅列表查询填充）
    int32_t reserved;
} mc_bans_entry;

// ------------------------------------------------------------------ 生命周期
// 显式配置数据源（NULL 字段 = 回退到环境变量/默认值）。幂等；成功后已装载文件。
// 返回 MC_BANS_OK 或负错误码（error 文本经 mc_bans_last_error 取）。
int mc_bans_configure(const char* server_dir, const char* level_name,
                      const char* whitelist_path, int white_list_enabled);

// 懒装载（读环境变量 + 三个 JSON 文件）。可重复调用；仅首次真正读盘。
int mc_bans_init(void);

// 重新读盘（/whitelist reload、/ban 外部编辑后的显式刷新）。
int mc_bans_reload(void);

// 释放内部快照（自测/进程收尾用；释放后再调用会自动重新懒装载）。
void mc_bans_shutdown(void);

// 最近一次失败原因（UTF-8，永不为 nullptr；成功时为 ""）。线程局部，可在调用线程读取。
const char* mc_bans_last_error(void);

// ------------------------------------------------------------------ 登录检查
// uuid：16 字节离线 UUID（不可为 nullptr）；name：登录名（可为 nullptr）；
// ip：连接来源 IP 文本（可为 nullptr = 无 IP 封禁检查）。
// 返回 MC_BANS_ALLOW / MC_BANS_DENY_*。纯内存、线程安全、无文件 IO。
int mc_bans_login_check(const uint8_t uuid[16], const char* name, const char* ip,
                        int64_t now_ms);

// 生成人类可读的拒绝文案（vanilla 风格，写进 out；返回写入长度，0 = 无需/参数错）。
// 文案示例：
//   "You are banned from this server!\nReason: griefing\nYour ban will be removed on ..."
//   "You have been IP banned."
//   "You are not white-listed on this server!"
int mc_bans_describe_denial(int code, const uint8_t uuid[16], const char* name,
                            const char* ip, char* out, size_t cap);

// ------------------------------------------------------------------ 查询（线程安全）
int mc_bans_is_player_banned(const uint8_t uuid[16], const char* name);
int mc_bans_is_ip_banned(const char* ip);
int mc_bans_whitelist_contains(const uint8_t uuid[16], const char* name);
int mc_bans_white_list_enabled(void);
// 当前有效（未过期）条目数；过期条目不计入。
int mc_bans_counts(int* out_players, int* out_ips, int* out_whitelist);

// 列表查询（只返回未过期条目；out 可为 nullptr 时只计数）。返回条目数或负错误码。
int mc_bans_list_players(mc_bans_entry* out, int cap);
int mc_bans_list_ips(mc_bans_entry* out, int cap);
int mc_bans_list_whitelist(mc_bans_entry* out, int cap);

// ------------------------------------------------------------------ 修改（写回文件）
// 添加/替换封禁：uuid 必须为规范连字符 UUID 格式（大小写不敏感）；
// expires_ms==0 表示 forever。成功后立即落盘（原子替换）。
int mc_bans_add_player(const char* uuid, const char* name, const char* source,
                       const char* reason, int64_t expires_ms);
int mc_bans_remove_player(const char* uuid);
int mc_bans_add_ip(const char* ip, const char* source, const char* reason,
                   int64_t expires_ms);
// 带显式 created_ms 的变体（BanEntry#setCreated 写回用；created_ms==0 → 当前时间）。
int mc_bans_add_player_full(const char* uuid, const char* name, const char* source,
                            const char* reason, int64_t created_ms,
                            int64_t expires_ms);
int mc_bans_add_ip_full(const char* ip, const char* source, const char* reason,
                        int64_t created_ms, int64_t expires_ms);
int mc_bans_remove_ip(const char* ip);
int mc_bans_whitelist_add(const char* uuid, const char* name);
int mc_bans_whitelist_remove(const char* uuid);
// 白名单开关（进程内覆盖；持久化由调用方写 server.properties，不在本模块职责内）。
int mc_bans_set_white_list(int enabled);

// 全量写回三个文件（用于 reload 后修复/自测）。
int mc_bans_save_all(void);

// 数据源路径（诊断/自测；未配置时返回 ""）。
void mc_bans_paths(char* players_out, size_t players_cap, char* ips_out,
                   size_t ips_cap, char* whitelist_out, size_t whitelist_cap);

// UUID 文本工具：解析规范连字符 UUID（大小写不敏感）到 16 字节；成功 1，失败 0。
int mc_bans_uuid_parse(const char* text, uint8_t out[16]);
// 16 字节 → 规范连字符小写字符串（out 至少 37 字节）。
void mc_bans_uuid_format(const uint8_t uuid[16], char out[37]);

// 日期工具（vanilla 格式 + ISO-8601 + epoch 毫秒；解析失败返回 0）：
int mc_bans_parse_date_ms(const char* text, int64_t* out_ms);
// 格式化 vanilla 的 "yyyy-MM-dd HH:mm:ss Z"（本地时区）。返回写入长度。
int mc_bans_format_date_ms(int64_t ms, char* out, size_t cap);

#ifdef __cplusplus
}
#endif
