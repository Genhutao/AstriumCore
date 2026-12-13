// ============================================================================
//  native/src/world/serverprops.h —— server.properties 解析（纯 C ABI）
//
//  数据来源：Minecraft / Bukkit 服务端的 <server dir>/server.properties。
//  本模块只做"文件 → 内存快照"的解析与类型化缓存，**不碰 JVM / 不碰网络**：
//  宿主在 JVM 创建前解析一次，把关键字段经环境变量交给 Java（见 main.cpp 接线），
//  Java 侧只读环境变量、不再解析文件 —— 配置解析只有这一份实现。
//
//  格式（**完整** java.util.Properties.load 语义；权威 = vanilla Settings.loadFromFile
//  的 UTF-8 解码 + Properties.load，与 Paper/vanilla 行为逐项一致）：
//    - 每行 `key=value`（`=` 也可写成 `:`）；也接受**空白分隔**（`key value`）；
//    - 裸键（整行没有分隔符）合法，value = 空串；空 key（`=value` / `=`）也合法；
//    - 行首（跳过空白后）`#` / `!` 为注释（注释行不做续行拼接）；空行忽略；
//    - 行尾**奇数个**反斜杠 = 续行（去掉该反斜杠、下一行行首空白丢弃）；
//      EOF 处行尾奇数反斜杠同样去掉一个（LineReader 语义）；
//    - 转义：`t` `n` `r` `f` 输出控制符；`uXXXX` 必须恰好 4 位十六进制（否则按
//      Java 的 "Malformed \uxxxx encoding." 报错）；**其它任何转义**（`o`、`=`、
//      `:`、`#`、空白、引号、`C:\Users` 的 `U` ...）都丢弃反斜杠、原样输出该
//      字符（Java loadConvert 的 default 分支，绝不判坏文件）；
//    - 代理：成对 `\uD8xx\uDCxx` 合成非 BMP 码点；**孤立代理不报错**（Java String
//      允许未配对代理，转 UTF-8 时按 Java 替换规则输出 '?'）；`\u0000` 合法（NUL）；
//    - `=` / 空白之后的**尾随空白属于值**（`motd=hi  ` 的值是 "hi  "）；
//      分隔符后 / 值前导空白按 Java Properties 语义丢弃；
//    - key 字符集不限制（Java 允许任意字节，含 `\=` 解码出的 '='）；
//    - 未知键原样保留（可经 mc_serverprops_get 读取），不做语义校验；
//    - 重复键 = 后者覆盖前者（Java Properties / vanilla 语义），并计 duplicate_keys；
//    - UTF-8 BOM 自动跳过（Java 把 BOM 当键前缀；我们更宽容，属登记备查的良性差异）；
//    - 表示限制：`\u0000` 解码出的 NUL 无法经 C 字符串 ABI 表达，key / value 查询
//      在首个 NUL 处截断（文件仍算合法接受）。
//
//  失败语义（**坏文件绝不返回"看起来正常的全默认值"**）：
//    - 文件不存在                    -> MC_SERVERPROPS_MISSING（= 未配置，不是错误）
//    - 打开/读取失败                  -> MC_SERVERPROPS_ERR_IO
//    - 非法 UTF-8（过长编码 / UTF-16
//      代理区 / > U+10FFFF / 孤立续字
//      节 / 截断的多字节）            -> MC_SERVERPROPS_ERR_SYNTAX（vanilla 的 UTF-8
//      REPORT 解码同样拒绝启动）
//    - 语法错误（`\uXXXX` 非 4 位
//      十六进制、行/值过长）          -> MC_SERVERPROPS_ERR_SYNTAX（error_line 带行号）
//    - 已知键值非法（类型/范围）       -> MC_SERVERPROPS_ERR_VALUE （error_line 带行号）
//    - 键数/文本区容量超限            -> MC_SERVERPROPS_ERR_CAPACITY
//  失败时 valid=0、status<0、error 写 `<path>:<line>: <原因>`；失效内容不得使用。
//
//  未知键 / 缺失键的查询一律返回 NULL，绝不拿 vanilla 默认值冒充"已配置"。
//
//  线程模型：无全局状态；调用方持有快照（结构体内无堆内存、无指针，可直接
//  memcpy/放栈上），解析后只读查询天然线程安全（与 mc_leveldat 同风格）。
// ============================================================================
#pragma once

#include <stddef.h>
#include <stdint.h>
#include <string.h>
#if defined(_MSC_VER)
#include <intrin.h>
#endif

#ifdef __cplusplus
extern "C" {
#endif

// ------------------------------------------------------------------ 状态码
#define MC_SERVERPROPS_OK            0   // 解析成功
#define MC_SERVERPROPS_MISSING       1   // 文件不存在 = 未配置（不是失败）
#define MC_SERVERPROPS_ERR_ARG     (-1)  // path / out 为空
#define MC_SERVERPROPS_ERR_IO      (-2)  // 打开 / 读取失败（非 ENOENT）
#define MC_SERVERPROPS_ERR_SYNTAX  (-3)  // 语法错误（error_line 为 1 起行号）
#define MC_SERVERPROPS_ERR_VALUE   (-4)  // 已知键的值非法（error_line 为 1 起行号）
#define MC_SERVERPROPS_ERR_CAPACITY (-5) // 键数 / 文本区 / 行超长

// ------------------------------------------------------------------ 容量
// server.properties 正常 < 8 KiB、< 128 键；上限公开以便调用方判断"文件异常"。
#define MC_SERVERPROPS_MAX_KEYS     128
#define MC_SERVERPROPS_TEXT_CAP     16384
#define MC_SERVERPROPS_KEY_CAP      64
#define MC_SERVERPROPS_VALUE_CAP    2048
#define MC_SERVERPROPS_ERROR_CAP    256
#define MC_SERVERPROPS_BUCKET_COUNT 256   // 2 的幂；MAX_KEYS/COUNT 载入因子 ≤ 0.5
#define MC_SERVERPROPS_MOTD_CAP     1024
#define MC_SERVERPROPS_IP_CAP       64
#define MC_SERVERPROPS_NAME_CAP     128
#define MC_SERVERPROPS_TOKEN_CAP    16    // gamemode / difficulty 名字

// 一条键值：key/value 都从 text 区按偏移取（NUL 结尾），line = 逻辑行首行号。
typedef struct mc_serverprops_entry {
    uint32_t key_off;
    uint32_t value_off;
    uint32_t hash32; // 乘法混合哈希缓存：查表先比哈希再比 key
    int32_t  line;   // 1 起；续行记逻辑行首（= 出现问题的行）
    uint16_t key_len;// 键长（内联比较用，免 strcmp；键上限 63）
    uint16_t reserved;
    uint64_t head;   // 键前 8 字节缓存：命中路径不再回读 text（省 2 次依赖加载）
    uint64_t tail;   // 键末 8 字节缓存（len<8 时与 head 相同）
} mc_serverprops_entry;

// 解析快照（约 21 KiB；无堆内存、无内部指针，可安全放栈上 / 拷贝）。
typedef struct mc_serverprops {
    int32_t status;        // MC_SERVERPROPS_*
    int32_t valid;         // 1 = status==OK；0 = 未配置 / 解析失败
    int32_t error_line;    // 1 起行号；0 = 无行号（IO/容量等）
    int32_t count;         // 已解析键值数（重复键只留 1 条，后者覆盖）
    int32_t duplicate_keys;// 重复键出现次数（诊断用；语义 = 后者覆盖）
    char    error[MC_SERVERPROPS_ERROR_CAP];  // 失败原因（UTF-8，NUL 结尾）

    // ---- 已知键的类型化缓存（has_* = 文件里出现且校验通过；否则禁止使用）----
    int32_t has_server_port;
    int32_t server_port;                    // 1..65535
    int32_t has_server_ip;
    char    server_ip[MC_SERVERPROPS_IP_CAP];   // 原值（可为空 = 监听全部）
    int32_t has_max_players;
    int32_t max_players;                    // 0..1000000（0 = 无人可进）
    int32_t has_motd;
    char    motd[MC_SERVERPROPS_MOTD_CAP];  // 原值（转义已解码）
    int32_t has_view_distance;
    int32_t view_distance;                  // 2..32
    int32_t has_simulation_distance;
    int32_t simulation_distance;            // 2..32
    int32_t has_online_mode;
    int32_t online_mode;                    // 0/1
    int32_t has_allow_flight;
    int32_t allow_flight;                   // 0/1
    int32_t has_gamemode;
    char    gamemode[MC_SERVERPROPS_TOKEN_CAP];   // 规范化小写：survival/creative/adventure/spectator
    int32_t has_difficulty;
    char    difficulty[MC_SERVERPROPS_TOKEN_CAP]; // 规范化小写：peaceful/easy/normal/hard
    int32_t has_level_name;
    char    level_name[MC_SERVERPROPS_NAME_CAP];
    int32_t has_white_list;
    int32_t white_list;                     // 0/1
    int32_t has_enable_command_block;
    int32_t enable_command_block;           // 0/1
    int32_t has_pvp;
    int32_t pvp;                            // 0/1

    // ---- 通用键值表（内部结构，调用方只用 mc_serverprops_get / *_count）----
    uint32_t text_used;
    uint16_t buckets[MC_SERVERPROPS_BUCKET_COUNT];      // entry 下标 + 1；0 = 空
    mc_serverprops_entry entries[MC_SERVERPROPS_MAX_KEYS];
    char text[MC_SERVERPROPS_TEXT_CAP];                 // key\0value\0 连续存放
} mc_serverprops;

// ------------------------------------------------------------------ 内联热路径
// 强制内联：查询热路径必须零函数调用（MSVC 对含循环的 static inline 不一定展开）。
#if defined(_MSC_VER)
#define MC_SERVERPROPS_INLINE __forceinline
#elif defined(__GNUC__) || defined(__clang__)
#define MC_SERVERPROPS_INLINE static inline __attribute__((always_inline))
#else
#define MC_SERVERPROPS_INLINE static inline
#endif

// 查询 = 纯内存：乘法混合哈希（长度 + 8 字节块，键 13 字符约 2 次乘法）+ 开放寻址
// + 32 位哈希预筛 + strcmp 兜底。定义在头内，调用方（宿主/自测）可完全内联，
// 不经过 DLL 函数调用。导出符号 mc_serverprops_get 与此同语义（供 ABI 使用者）。
// 约束：key 必须是 NUL 结尾字符串（本模块不越过 NUL 读取）。
// 安全的分块 strlen：按 8 字节对齐块读取，先对齐到块首再扫。
// 安全性：第 k 块只有在前面所有块都无 NUL 时才会被读，即字符串必然延伸到该块，
// 该块必然已映射；首块按 s 所在 8 字节块对齐，块内偏移前的字节强制视为非零。
// 普通 13 字符键 ≈ 2 次对齐读取，比 CRT strlen 调用快（避免跨模块调用开销）。
// 64 位尾零计数（检测到零字节后定位其字节下标；比 8 次循环比较快）。
MC_SERVERPROPS_INLINE int mc_serverprops_ctz64(uint64_t x) {
#if defined(_MSC_VER)
    unsigned long index = 0;
    _BitScanForward64(&index, x);
    return (int)index;
#elif defined(__GNUC__) || defined(__clang__)
    return __builtin_ctzll(x);
#else
    int n = 0;
    while ((x & 1ULL) == 0U) {
        x >>= 1;
        ++n;
    }
    return n;
#endif
}

MC_SERVERPROPS_INLINE size_t mc_serverprops_strlen(const char* s) {
    const uintptr_t start_addr = (uintptr_t)s;
    const char* block = (const char*)(start_addr & ~(uintptr_t)7U);
    const size_t lead = (size_t)(start_addr & 7U);
    size_t scanned = 0;
    for (;;) {
        uint64_t word = 0;
        memcpy(&word, block, 8);
        if (scanned == 0U && lead != 0U) {
            /* s 之前的 lead 个字节：置 0xFF 保证不被当作 NUL */
            word |= (0xFFFFFFFFFFFFFFFFULL >> ((8U - lead) * 8U));
        }
        const uint64_t zero_mask =
            (word - 0x0101010101010101ULL) & ~word & 0x8080808080808080ULL;
        if (zero_mask != 0U) {
            const size_t byte = static_cast<size_t>(mc_serverprops_ctz64(zero_mask)) >> 3;
            if (((word >> (byte * 8U)) & 0xFFU) == 0U) {
                return scanned + byte - lead;
            }
            // 零检测的借位伪阳性：退回逐字节核实（极罕见）
            for (size_t i = 0; i < 8U; ++i) {
                if (((word >> (i * 8U)) & 0xFFU) == 0U) {
                    return scanned + i - lead;
                }
            }
        }
        scanned += 8U;
        block += 8;
    }
}

// 键准备结果（一次扫描得到：长度、首 8 字节、末 8 字节、哈希）。
// 查询与插入共用同一份准备逻辑；首/末 8 字节同时用于内联比较（避免再读一遍 key）。
typedef struct mc_serverprops_keyprep {
    uint64_t head;    // 前 8 字节（len<8 时为所有字节打包到低位）
    uint64_t tail;    // 末 8 字节（len<8 时与 head 相同）
    uint32_t hash;    // 32 位乘法混合哈希
    uint32_t key_len; // 键字节长度（< 64，由解析器保证）
} mc_serverprops_keyprep;

MC_SERVERPROPS_INLINE uint64_t mc_serverprops_pack_bytes(const char* s, size_t len) {
    uint64_t word = 0;
    for (size_t i = 0; i < len; ++i) {
        word = (word << 8) | (uint64_t)(unsigned char)s[i];
    }
    return word;
}

// 键哈希：len + 前 8 字节 + 末 8 字节（重叠）乘法混合。
// 对 len<=16 的键 head/tail 覆盖全部字节；更长的键不覆盖中间段（碰撞由逐字节比较
// 兜底，只影响探查步数、不影响正确性）。
MC_SERVERPROPS_INLINE void mc_serverprops_prepare_key(const char* s,
                                                      mc_serverprops_keyprep* out) {
    const size_t len = mc_serverprops_strlen(s);
    out->key_len = (uint32_t)len;
    uint64_t h = 0xCBF29CE484222325ULL ^ (uint64_t)len;
    if (len >= 8U) {
        memcpy(&out->head, s, 8);
        memcpy(&out->tail, s + len - 8U, 8);
        /* 两条乘法相互独立（并行），再异或 */
        const uint64_t a = (h ^ out->head) * 0x9E3779B97F4A7C15ULL;
        const uint64_t b = (out->tail ^ ((uint64_t)len * 0xBF58476D1CE4E5B9ULL)) *
                           0x94D049BB133111EBULL;
        h = a ^ b;
    } else {
        out->head = mc_serverprops_pack_bytes(s, len);
        out->tail = out->head;
        h = (h ^ out->head) * 0x9E3779B97F4A7C15ULL;
    }
    h ^= h >> 32;
    out->hash = (uint32_t)h;
}

// 兼容：只要哈希/长度（解析期登记用）。
MC_SERVERPROPS_INLINE uint32_t mc_serverprops_hash_key_len(const char* s, size_t* out_len) {
    mc_serverprops_keyprep prep;
    mc_serverprops_prepare_key(s, &prep);
    if (out_len != NULL) {
        *out_len = (size_t)prep.key_len;
    }
    return prep.hash;
}

MC_SERVERPROPS_INLINE uint32_t mc_serverprops_hash_key(const char* s) {
    mc_serverprops_keyprep prep;
    mc_serverprops_prepare_key(s, &prep);
    return prep.hash;
}

// 首/末 8 字节相等后，检查 len>16 的中间段（len<=16 已由 head/tail 完全确定相等）。
MC_SERVERPROPS_INLINE int mc_serverprops_key_middle_equals(const char* stored,
                                                           const char* query, size_t len) {
    size_t i = 8;
    const size_t end = len - 8U;
    while (i + 8U <= end) {
        uint64_t a = 0;
        uint64_t b = 0;
        memcpy(&a, stored + i, 8);
        memcpy(&b, query + i, 8);
        if (a != b) {
            return 0;
        }
        i += 8U;
    }
    for (; i < end; ++i) {
        if (stored[i] != query[i]) {
            return 0;
        }
    }
    return 1;
}

MC_SERVERPROPS_INLINE const char* mc_serverprops_get_inline(const mc_serverprops* props,
                                                            const char* key) {
    if (props == NULL || key == NULL || props->valid == 0) {
        return NULL;
    }
    mc_serverprops_keyprep prep;
    mc_serverprops_prepare_key(key, &prep);
    uint32_t bucket = prep.hash & (MC_SERVERPROPS_BUCKET_COUNT - 1U);
    for (;;) {
        const uint16_t slot = props->buckets[bucket];
        if (slot == 0) {
            return NULL;
        }
        const int index = (int)slot - 1;
        const mc_serverprops_entry* entry = &props->entries[index];
        if (entry->hash32 == prep.hash && entry->key_len == prep.key_len) {
            if (entry->head == prep.head && entry->tail == prep.tail &&
                (prep.key_len <= 16U ||
                 mc_serverprops_key_middle_equals(props->text + entry->key_off, key,
                                                 (size_t)prep.key_len) != 0)) {
                return props->text + entry->value_off;
            }
        }
        bucket = (bucket + 1U) & (MC_SERVERPROPS_BUCKET_COUNT - 1U);
    }
}

// ------------------------------------------------------------------ 生命周期
// 清零为"未配置"状态（幂等；不释放任何资源 —— 结构体无堆内存）。
void mc_serverprops_init(mc_serverprops* out);

// 解析文件到 out（每次调用先重置 out）。
// 返回 MC_SERVERPROPS_OK / MC_SERVERPROPS_MISSING / 负错误码；
// 非 OK 时 out->valid = 0，out->error 写原因（MISSING 也写"未配置"路径）。
int mc_serverprops_load(const char* path, mc_serverprops* out);

// ------------------------------------------------------------------ 查询
// 取原始值（转义已解码、尾随空白保留）；键不存在返回 NULL。
// 纯内存查表（FNV-1a + 开放寻址），不分配、不加锁。
const char* mc_serverprops_get(const mc_serverprops* props, const char* key);

// 键是否存在（含未知键）。props/key 为 NULL 返回 0。
int mc_serverprops_has(const mc_serverprops* props, const char* key);

// 已解析的键值数（MISSING/失败为 0）。
int mc_serverprops_count(const mc_serverprops* props);

// 状态码含义（诊断用；未知码返回 "unknown"）。
const char* mc_serverprops_status_name(int status);

#ifdef __cplusplus
}
#endif
