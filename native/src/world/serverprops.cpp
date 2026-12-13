// ============================================================================
//  server.properties 解析实现（规格见 serverprops.h）
//
//  单次顺序扫描：读文件 -> 切片为"逻辑行"（处理 \r\n / \r / \n 与奇数反斜杠续行）
//  -> 逐行解码 key / value（转义解码、UTF-8 输出）-> 写入固定文本区 + 开放寻址
//  哈希索引 -> 第二遍校验 14 个已知键并写类型化缓存（int/bool/字符串）。
//
//  设计要点（性能）：
//    - 启动时解析一次；全部数据在结构体内（无堆内存、无指针），查询 = 纯内存查表；
//    - 已知键的类型化字段是直接结构体读取（~1 ns），通用键走 FNV-1a 哈希（~3-6 ns）；
//    - 解析不做任何堆分配（文件内容一次读入 vector，之后全程定长缓冲）。
//
//  失败语义：任何错误都写 status / error_line / error，valid=0；绝不静默降级为默认值。
// ============================================================================
#include "serverprops.h"

#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <vector>

namespace {

// server.properties 正常 < 8 KiB（vanilla 写 ~40 键）。4 MiB 是拒绝垃圾文件的护栏。
constexpr std::size_t kMaxFileBytes = 4U * 1024U * 1024U;
// 单条逻辑行（含续行拼接后）上限：key + '=' + value 再留少量转义膨胀余量。
constexpr std::size_t kMaxLogicalLine =
    MC_SERVERPROPS_KEY_CAP + MC_SERVERPROPS_VALUE_CAP + 64U;
constexpr std::size_t kBucketMask = MC_SERVERPROPS_BUCKET_COUNT - 1U;

bool is_prop_ws(char c) {
    return c == ' ' || c == '\t' || c == '\f';
}

int hex_digit(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

// 严格 UTF-8 校验（与 Java `UTF_8` CharsetDecoder(REPORT) 一致）。
// vanilla `Settings.loadFromFile` 用 UTF-8 REPORT 解码 server.properties：过长编码
// （overlong）、UTF-16 代理区（ED A0..BF）、> U+10FFFF、孤立续字节、截断的多字节
// 序列都抛 MalformedInputException → 启动失败。这里同样明确拒绝（返回 1）。
// 失败时写 *out_offset（首个非法字节下标，0 起）与 *out_line（1 起行号）。
int find_invalid_utf8(const char* data, std::size_t len, std::size_t* out_offset,
                      int* out_line) {
    std::size_t i = 0;
    int line = 1;
    while (i < len) {
        const unsigned char c = static_cast<unsigned char>(data[i]);
        if (c < 0x80U) {
            if (c == '\n') {
                ++line;
            } else if (c == '\r') {
                ++line;
                if (i + 1U < len && data[i + 1U] == '\n') {
                    ++i;
                }
            }
            ++i;
            continue;
        }
        int need = 0;
        unsigned char lo = 0x80U;
        unsigned char hi = 0xBFU;
        if (c >= 0xC2U && c <= 0xDFU) {
            need = 1;
        } else if (c == 0xE0U) {
            need = 2;
            lo = 0xA0U;  // 排除 overlong
        } else if (c >= 0xE1U && c <= 0xECU) {
            need = 2;
        } else if (c == 0xEDU) {
            need = 2;
            hi = 0x9FU;  // 排除 UTF-16 代理区
        } else if (c >= 0xEEU && c <= 0xEFU) {
            need = 2;
        } else if (c == 0xF0U) {
            need = 3;
            lo = 0x90U;  // 排除 overlong
        } else if (c >= 0xF1U && c <= 0xF3U) {
            need = 3;
        } else if (c == 0xF4U) {
            need = 3;
            hi = 0x8FU;  // 排除 > U+10FFFF
        } else {
            *out_offset = i;  // 0x80..0xBF 孤立续字节 / 0xC0 / 0xC1 / 0xF5..0xFF
            *out_line = line;
            return 1;
        }
        if (i + static_cast<std::size_t>(need) >= len) {
            *out_offset = i;  // 截断的多字节序列
            *out_line = line;
            return 1;
        }
        const unsigned char c1 = static_cast<unsigned char>(data[i + 1U]);
        if (c1 < lo || c1 > hi) {
            *out_offset = i;
            *out_line = line;
            return 1;
        }
        for (int k = 2; k <= need; ++k) {
            const unsigned char ck = static_cast<unsigned char>(data[i + static_cast<std::size_t>(k)]);
            if (ck < 0x80U || ck > 0xBFU) {
                *out_offset = i;
                *out_line = line;
                return 1;
            }
        }
        i += static_cast<std::size_t>(need) + 1U;
    }
    return 0;
}

bool append_utf8(uint32_t cp, char* out, std::size_t out_cap, std::size_t& out_len) {
    char tmp[4];
    std::size_t n = 0;
    if (cp < 0x80U) {
        tmp[n++] = static_cast<char>(cp);
    } else if (cp < 0x800U) {
        tmp[n++] = static_cast<char>(0xC0U | (cp >> 6));
        tmp[n++] = static_cast<char>(0x80U | (cp & 0x3FU));
    } else if (cp < 0x10000U) {
        tmp[n++] = static_cast<char>(0xE0U | (cp >> 12));
        tmp[n++] = static_cast<char>(0x80U | ((cp >> 6) & 0x3FU));
        tmp[n++] = static_cast<char>(0x80U | (cp & 0x3FU));
    } else {
        tmp[n++] = static_cast<char>(0xF0U | (cp >> 18));
        tmp[n++] = static_cast<char>(0x80U | ((cp >> 12) & 0x3FU));
        tmp[n++] = static_cast<char>(0x80U | ((cp >> 6) & 0x3FU));
        tmp[n++] = static_cast<char>(0x80U | (cp & 0x3FU));
    }
    if (out_len + n + 1U > out_cap) {
        return false;
    }
    std::memcpy(out + out_len, tmp, n);
    out_len += n;
    return true;
}

// 失败出口：统一填 status / valid / error_line / error。
int fail_at(const char* path, mc_serverprops* out, int code, int line, const char* fmt, ...) {
    char detail[192];
    va_list ap;
    va_start(ap, fmt);
    const int wrote = std::vsnprintf(detail, sizeof(detail), fmt, ap);
    va_end(ap);
    if (wrote < 0) {
        detail[0] = '\0';
    }
    out->valid = 0;
    out->status = code;
    out->error_line = line;
    if (line > 0) {
        std::snprintf(out->error, sizeof(out->error), "%s:%d: %s", path, line, detail);
    } else {
        std::snprintf(out->error, sizeof(out->error), "%s: %s", path, detail);
    }
    return code;
}

// 查表实现见头文件内联函数 mc_serverprops_hash_key / mc_serverprops_get_inline；
// 本 TU 内复用同一份哈希/探测逻辑（返回 entry 下标，解析期用；避免两份实现漂移）。
static int find_entry(const mc_serverprops* p, const char* key) {
    if (p == NULL || key == NULL) {
        return -1;
    }
    mc_serverprops_keyprep prep;
    mc_serverprops_prepare_key(key, &prep);
    uint32_t bucket = prep.hash & kBucketMask;
    for (;;) {
        const uint16_t slot = p->buckets[bucket];
        if (slot == 0) {
            return -1;
        }
        const int index = static_cast<int>(slot) - 1;
        const mc_serverprops_entry* entry = &p->entries[index];
        if (entry->hash32 == prep.hash && entry->key_len == prep.key_len &&
            entry->head == prep.head && entry->tail == prep.tail &&
            (prep.key_len <= 16U ||
             mc_serverprops_key_middle_equals(p->text + entry->key_off, key,
                                              static_cast<std::size_t>(prep.key_len)) != 0)) {
            return index;
        }
        bucket = (bucket + 1U) & kBucketMask;
    }
}

// 把 key/value 追加进文本区并登记（value 已存在时只换 value = "后者覆盖"）。
// 返回 0 成功；-1 文本区满。
int store_entry(mc_serverprops* p, const char* key, std::size_t key_len, const char* value,
                std::size_t value_len, int line) {
    if (p->text_used + key_len + value_len + 2U > MC_SERVERPROPS_TEXT_CAP) {
        return -1;
    }
    const int existing = find_entry(p, key);
    if (existing >= 0) {
        const uint32_t value_off = p->text_used;
        std::memcpy(p->text + p->text_used, value, value_len);
        p->text[p->text_used + value_len] = '\0';
        p->text_used += static_cast<uint32_t>(value_len) + 1U;
        p->entries[existing].value_off = value_off;
        p->entries[existing].line = line;
        ++p->duplicate_keys;
        return 0;
    }
    if (p->count >= MC_SERVERPROPS_MAX_KEYS) {
        return -2;
    }
    const uint32_t key_off = p->text_used;
    std::memcpy(p->text + p->text_used, key, key_len);
    p->text[p->text_used + key_len] = '\0';
    p->text_used += static_cast<uint32_t>(key_len) + 1U;
    const uint32_t value_off = p->text_used;
    std::memcpy(p->text + p->text_used, value, value_len);
    p->text[p->text_used + value_len] = '\0';
    p->text_used += static_cast<uint32_t>(value_len) + 1U;

    mc_serverprops_keyprep prep;
    mc_serverprops_prepare_key(key, &prep);
    const uint32_t hash = prep.hash;
    const int index = p->count;
    p->entries[index].key_off = key_off;
    p->entries[index].value_off = value_off;
    p->entries[index].hash32 = hash;
    p->entries[index].line = line;
    p->entries[index].key_len = static_cast<uint16_t>(key_len);
    p->entries[index].reserved = 0;
    p->entries[index].head = prep.head;
    p->entries[index].tail = prep.tail;
    ++p->count;

    uint32_t bucket = hash & kBucketMask;
    while (p->buckets[bucket] != 0) {
        bucket = (bucket + 1U) & kBucketMask;
    }
    p->buckets[bucket] = static_cast<uint16_t>(index + 1);
    return 0;
}

// 解码一个转义序列（buf[pos] == '\\'）；成功时写入 out 并推进 pos。
// 语义权威 = java.util.Properties#loadConvert（vanilla 服务端就用 java.util.Properties）：
//   - `\t` `\n` `\r` `\f` 输出对应控制符；
//   - **任何其它转义**（`\o`、`\=`、`\:`、`\#`、`\ `、`\"`、`\U` ...）都丢弃反斜杠、
//     原样输出被转义字符（Java loadConvert 的 default 分支）——绝不因此判坏文件；
//   - `\uXXXX` 必须恰好 4 位十六进制，否则报错（Java 抛 IllegalArgumentException
//     "Malformed \uxxxx encoding."）；孤立代理**不报错**（Java String 允许未配对代理，
//     转 UTF-8 时按 Java 的替换规则输出 '?'）；成对代理合成一个非 BMP 码点；
//   - `\u0000` 合法（NUL 写进值字节；C 字符串查询会在 NUL 处截断，见头文件说明）。
// 失败返回 false（不写 error，调用方按上下文报行号）。end 为该段（key/value）右边界。
bool decode_escape(const char* buf, std::size_t end, std::size_t& pos, char* out,
                   std::size_t out_cap, std::size_t& out_len) {
    // pos 指向反斜杠
    if (pos + 1U >= end) {
        return false;  // 反斜杠后面没有字符（正常续行已在切行阶段去掉）
    }
    const char esc = buf[pos + 1U];
    switch (esc) {
        case 't':
            return append_utf8(0x09U, out, out_cap, out_len) ? (pos += 2, true) : false;
        case 'n':
            return append_utf8(0x0AU, out, out_cap, out_len) ? (pos += 2, true) : false;
        case 'r':
            return append_utf8(0x0DU, out, out_cap, out_len) ? (pos += 2, true) : false;
        case 'f':
            return append_utf8(0x0CU, out, out_cap, out_len) ? (pos += 2, true) : false;
        case 'u': {
            // Java loadConvert：剩余不足 4 个十六进制字符时抛 Malformed \uxxxx。
            if (end - pos < 6U) {
                return false;
            }
            const int h0 = hex_digit(buf[pos + 2U]);
            const int h1 = hex_digit(buf[pos + 3U]);
            const int h2 = hex_digit(buf[pos + 4U]);
            const int h3 = hex_digit(buf[pos + 5U]);
            if (h0 < 0 || h1 < 0 || h2 < 0 || h3 < 0) {
                return false;
            }
            uint32_t cp = static_cast<uint32_t>((h0 << 12) | (h1 << 8) | (h2 << 4) | h3);
            std::size_t next = pos + 6U;
            if (cp >= 0xD800U && cp <= 0xDBFFU) {
                // 高代理：紧跟 \uDC00-\uDFFF 时合成为非 BMP 码点（= Java String 的
                // 代理对转 UTF-8 结果）；否则孤立代理按 Java 的 UTF-8 替换输出 '?'。
                if (end - next >= 6U && buf[next] == '\\' && buf[next + 1U] == 'u') {
                    const int l0 = hex_digit(buf[next + 2U]);
                    const int l1 = hex_digit(buf[next + 3U]);
                    const int l2 = hex_digit(buf[next + 4U]);
                    const int l3 = hex_digit(buf[next + 5U]);
                    if (l0 < 0 || l1 < 0 || l2 < 0 || l3 < 0) {
                        return false;  // 第二个 \u 本身非法：Java 同样抛错
                    }
                    const uint32_t low =
                        static_cast<uint32_t>((l0 << 12) | (l1 << 8) | (l2 << 4) | l3);
                    if (low >= 0xDC00U && low <= 0xDFFFU) {
                        cp = 0x10000U + ((cp - 0xD800U) << 10) + (low - 0xDC00U);
                        next += 6U;
                    } else {
                        cp = 0x3FU;  // 孤立高代理：不消费第二个转义
                    }
                } else {
                    cp = 0x3FU;  // 孤立高代理
                }
            } else if (cp >= 0xDC00U && cp <= 0xDFFFU) {
                cp = 0x3FU;  // 孤立低代理
            }
            if (!append_utf8(cp, out, out_cap, out_len)) {
                return false;
            }
            pos = next;
            return true;
        }
        default:
            // Java loadConvert 的 default 分支：丢弃反斜杠、输出字符本身。
            return append_utf8(static_cast<uint32_t>(static_cast<unsigned char>(esc)), out,
                               out_cap, out_len)
                       ? (pos += 2, true)
                       : false;
    }
}

// 解析一条逻辑行（续行已拼接）：按 java.util.Properties#load0 语义切分 key / value。
//   · key 结束于第一个**未转义**的 '=' / ':' / 空白（空格、TAB、FF）；
//   · 越过分隔符后跳过空白；若 key 是被空白终止的，允许再吃掉一个 '=' / ':'，
//     其后的空白同样跳过（等价 Java 的两段 while 扫描）；
//   · value = 剩余全部字节（尾随空白保留、转义解码、不做内容校验）；
//   · 裸键（整行无分隔符）合法，value = 空串；空 key（`=value` / `=`）同样合法。
// 返回 MC_SERVERPROPS_OK 或负错误码（语法 / 容量）。
int parse_logical_line(const char* path, mc_serverprops* p, const char* buf, std::size_t len,
                       int line) {
    std::size_t pos = 0;
    if (line == 1 && len >= 3U && static_cast<unsigned char>(buf[0]) == 0xEFU &&
        static_cast<unsigned char>(buf[1]) == 0xBBU &&
        static_cast<unsigned char>(buf[2]) == 0xBFU) {
        pos = 3U;  // UTF-8 BOM（Java 会把 BOM 当键的一部分；我们更宽容，见头文件）
    }
    while (pos < len && is_prop_ws(buf[pos])) {
        ++pos;
    }
    if (pos >= len || buf[pos] == '#' || buf[pos] == '!') {
        return MC_SERVERPROPS_OK;  // 空行 / 注释
    }

    // ---- 切分 key / value 边界（转义感知，等价 Java load0 的两段扫描）----
    std::size_t key_end = len;
    std::size_t value_start = len;
    bool has_sep = false;
    bool preceding_backslash = false;
    for (std::size_t i = pos; i < len; ++i) {
        const char c = buf[i];
        if (!preceding_backslash) {
            if (c == '=' || c == ':') {
                key_end = i;
                value_start = i + 1U;
                has_sep = true;
                break;
            }
            if (is_prop_ws(c)) {
                key_end = i;
                value_start = i + 1U;
                break;
            }
        }
        if (c == '\\') {
            preceding_backslash = !preceding_backslash;
        } else {
            preceding_backslash = false;
        }
    }
    // 跳过分隔符后的空白；key 由空白终止时允许再吃掉一个 '=' / ':'（Java 语义）。
    while (value_start < len) {
        const char c = buf[value_start];
        if (!is_prop_ws(c)) {
            if (!has_sep && (c == '=' || c == ':')) {
                has_sep = true;
            } else {
                break;
            }
        }
        ++value_start;
    }

    // ---- key（转义解码；Java 不限制 key 字符集，故不再校验字符）----
    char key[MC_SERVERPROPS_KEY_CAP];
    std::size_t key_len = 0;
    for (std::size_t i = pos; i < key_end;) {
        const char c = buf[i];
        if (c == '\\') {
            if (!decode_escape(buf, key_end, i, key, sizeof(key), key_len)) {
                return fail_at(path, p, MC_SERVERPROPS_ERR_SYNTAX, line,
                               "invalid escape sequence in key (near byte %zu)", i);
            }
        } else {
            if (key_len + 1U >= sizeof(key)) {
                return fail_at(path, p, MC_SERVERPROPS_ERR_SYNTAX, line,
                               "key too long (> %d bytes)", MC_SERVERPROPS_KEY_CAP - 1);
            }
            key[key_len++] = c;
            ++i;
        }
    }
    // `\u0000` 解码出的 NUL 无法经 C 字符串 ABI 表达：键在首个 NUL 处截断（值因
    // memcpy 保留完整字节，但查询同样在首个 NUL 处截断）。属表示限制，不影响接受文件。
    for (std::size_t i = 0; i < key_len; ++i) {
        if (key[i] == '\0') {
            key_len = i;
            break;
        }
    }
    key[key_len] = '\0';

    // ---- value（尾随空白保留；转义解码）----
    char value[MC_SERVERPROPS_VALUE_CAP];
    std::size_t value_len = 0;
    for (std::size_t i = value_start; i < len;) {
        const char c = buf[i];
        if (c == '\\') {
            if (!decode_escape(buf, len, i, value, sizeof(value), value_len)) {
                return fail_at(path, p, MC_SERVERPROPS_ERR_SYNTAX, line,
                               "invalid escape sequence in value of \"%.32s\"", key);
            }
        } else {
            if (value_len + 1U >= sizeof(value)) {
                return fail_at(path, p, MC_SERVERPROPS_ERR_SYNTAX, line,
                               "value too long (> %d bytes) for \"%.32s\"",
                               MC_SERVERPROPS_VALUE_CAP - 1, key);
            }
            value[value_len++] = c;
            ++i;
        }
    }
    value[value_len] = '\0';

    const int stored = store_entry(p, key, key_len, value, value_len, line);
    if (stored == -1) {
        return fail_at(path, p, MC_SERVERPROPS_ERR_CAPACITY, line,
                       "text arena full (> %d bytes; max %d keys)", MC_SERVERPROPS_TEXT_CAP,
                       MC_SERVERPROPS_MAX_KEYS);
    }
    if (stored == -2) {
        return fail_at(path, p, MC_SERVERPROPS_ERR_CAPACITY, line, "too many keys (> %d)",
                       MC_SERVERPROPS_MAX_KEYS);
    }
    return MC_SERVERPROPS_OK;
}

// ---------------------------------------------------------------- 已知键校验
const char* entry_value(const mc_serverprops* p, const char* key, int* out_line) {
    const int index = find_entry(p, key);
    if (index < 0) {
        return nullptr;
    }
    if (out_line != nullptr) {
        *out_line = p->entries[index].line;
    }
    return p->text + p->entries[index].value_off;
}

// 去首尾空白后严格十进制 int32；不接受 "0x10" / "1.5" / 空串。
bool parse_int32(const char* raw, int32_t& out) {
    const char* begin = raw;
    while (is_prop_ws(*begin)) {
        ++begin;
    }
    const char* end = begin + std::strlen(begin);
    while (end > begin && is_prop_ws(end[-1])) {
        --end;
    }
    if (begin == end) {
        return false;
    }
    std::int64_t value = 0;
    bool negative = false;
    const char* it = begin;
    if (*it == '-' || *it == '+') {
        negative = (*it == '-');
        ++it;
        if (it == end) {
            return false;
        }
    }
    for (; it != end; ++it) {
        if (*it < '0' || *it > '9') {
            return false;
        }
        value = value * 10 + static_cast<std::int64_t>(*it - '0');
        if (value > 2147483648LL) {
            return false;
        }
    }
    if (negative) {
        value = -value;
    }
    if (value < -2147483647LL - 1LL || value > 2147483647LL) {
        return false;
    }
    out = static_cast<int32_t>(value);
    return true;
}

// 去空白后仅接受 true/false（大小写不敏感）；与 Java Boolean.parseBoolean 的差别：
// 其它值明确报错而不是静默当 false（坏配置不伪装）。
bool parse_bool(const char* raw, int32_t& out) {
    const char* begin = raw;
    while (is_prop_ws(*begin)) {
        ++begin;
    }
    const char* end = begin + std::strlen(begin);
    while (end > begin && is_prop_ws(end[-1])) {
        --end;
    }
    const std::size_t len = static_cast<std::size_t>(end - begin);
    if (len == 4U) {
        if ((begin[0] == 't' || begin[0] == 'T') && (begin[1] == 'r' || begin[1] == 'R') &&
            (begin[2] == 'u' || begin[2] == 'U') && (begin[3] == 'e' || begin[3] == 'E')) {
            out = 1;
            return true;
        }
    }
    if (len == 5U) {
        if ((begin[0] == 'f' || begin[0] == 'F') && (begin[1] == 'a' || begin[1] == 'A') &&
            (begin[2] == 'l' || begin[2] == 'L') && (begin[3] == 's' || begin[3] == 'S') &&
            (begin[4] == 'e' || begin[4] == 'E')) {
            out = 0;
            return true;
        }
    }
    return false;
}

// 去首尾空白并转 ASCII 小写；超长返回 false。
bool normalize_token(const char* raw, char* out, std::size_t out_cap) {
    const char* begin = raw;
    while (is_prop_ws(*begin)) {
        ++begin;
    }
    const char* end = begin + std::strlen(begin);
    while (end > begin && is_prop_ws(end[-1])) {
        --end;
    }
    const std::size_t len = static_cast<std::size_t>(end - begin);
    if (len == 0U || len + 1U > out_cap) {
        return false;
    }
    for (std::size_t i = 0; i < len; ++i) {
        char c = begin[i];
        if (c >= 'A' && c <= 'Z') {
            c = static_cast<char>(c - 'A' + 'a');
        }
        out[i] = c;
    }
    out[len] = '\0';
    return true;
}

// 复制字符串字段（超长明确报错，绝不静默截断）。
bool copy_string_field(const char* raw, char* out, std::size_t out_cap) {
    const std::size_t len = std::strlen(raw);
    if (len + 1U > out_cap) {
        return false;
    }
    std::memcpy(out, raw, len + 1U);
    return true;
}

int validate_known_keys(const char* path, mc_serverprops* p) {
    int line = 0;
    const char* v = nullptr;

#define SERVERPROPS_INT_FIELD(field, key, lo, hi)                                            \
    if ((v = entry_value(p, key, &line)) != nullptr) {                                       \
        int32_t parsed = 0;                                                                  \
        if (!parse_int32(v, parsed) || parsed < (lo) || parsed > (hi)) {                     \
            return fail_at(path, p, MC_SERVERPROPS_ERR_VALUE, line,                          \
                           "invalid value \"%.48s\" for %s (expected integer %d..%d)", v,    \
                           key, static_cast<int>(lo), static_cast<int>(hi));                 \
        }                                                                                    \
        p->has_##field = 1;                                                                  \
        p->field = parsed;                                                                   \
    }

#define SERVERPROPS_BOOL_FIELD(field, key)                                                   \
    if ((v = entry_value(p, key, &line)) != nullptr) {                                       \
        int32_t parsed = 0;                                                                  \
        if (!parse_bool(v, parsed)) {                                                        \
            return fail_at(path, p, MC_SERVERPROPS_ERR_VALUE, line,                          \
                           "invalid value \"%.48s\" for %s (expected true|false)", v, key);  \
        }                                                                                    \
        p->has_##field = 1;                                                                  \
        p->field = parsed;                                                                   \
    }

#define SERVERPROPS_STR_FIELD(field, dst, key)                                               \
    if ((v = entry_value(p, key, &line)) != nullptr) {                                       \
        if (!copy_string_field(v, p->dst, sizeof(p->dst))) {                                 \
            return fail_at(path, p, MC_SERVERPROPS_ERR_VALUE, line,                          \
                           "value of %s too long (max %d bytes)", key,                       \
                           static_cast<int>(sizeof(p->dst) - 1U));                           \
        }                                                                                    \
        p->has_##field = 1;                                                                  \
    }

    SERVERPROPS_INT_FIELD(server_port, "server-port", 1, 65535)
    SERVERPROPS_INT_FIELD(max_players, "max-players", 0, 1000000)
    SERVERPROPS_INT_FIELD(view_distance, "view-distance", 2, 32)
    SERVERPROPS_INT_FIELD(simulation_distance, "simulation-distance", 2, 32)
    SERVERPROPS_BOOL_FIELD(online_mode, "online-mode")
    SERVERPROPS_BOOL_FIELD(allow_flight, "allow-flight")
    SERVERPROPS_BOOL_FIELD(white_list, "white-list")
    SERVERPROPS_BOOL_FIELD(enable_command_block, "enable-command-block")
    SERVERPROPS_BOOL_FIELD(pvp, "pvp")
    SERVERPROPS_STR_FIELD(server_ip, server_ip, "server-ip")
    SERVERPROPS_STR_FIELD(motd, motd, "motd")
    SERVERPROPS_STR_FIELD(level_name, level_name, "level-name")

    // gamemode / difficulty：名字规范化小写；兼容旧版数字写法（0..3 映射到名字）。
    if ((v = entry_value(p, "gamemode", &line)) != nullptr) {
        char token[MC_SERVERPROPS_TOKEN_CAP];
        if (!normalize_token(v, token, sizeof(token))) {
            return fail_at(path, p, MC_SERVERPROPS_ERR_VALUE, line,
                           "invalid value \"%.48s\" for gamemode", v);
        }
        const char* canonical = nullptr;
        if (std::strcmp(token, "0") == 0) {
            canonical = "survival";
        } else if (std::strcmp(token, "1") == 0) {
            canonical = "creative";
        } else if (std::strcmp(token, "2") == 0) {
            canonical = "adventure";
        } else if (std::strcmp(token, "3") == 0) {
            canonical = "spectator";
        } else if (std::strcmp(token, "survival") == 0 || std::strcmp(token, "creative") == 0 ||
                   std::strcmp(token, "adventure") == 0 ||
                   std::strcmp(token, "spectator") == 0) {
            canonical = token;
        } else {
            return fail_at(path, p, MC_SERVERPROPS_ERR_VALUE, line,
                           "invalid value \"%.48s\" for gamemode "
                           "(expected survival|creative|adventure|spectator)",
                           v);
        }
        std::snprintf(p->gamemode, sizeof(p->gamemode), "%s", canonical);
        p->has_gamemode = 1;
    }
    if ((v = entry_value(p, "difficulty", &line)) != nullptr) {
        char token[MC_SERVERPROPS_TOKEN_CAP];
        if (!normalize_token(v, token, sizeof(token))) {
            return fail_at(path, p, MC_SERVERPROPS_ERR_VALUE, line,
                           "invalid value \"%.48s\" for difficulty", v);
        }
        const char* canonical = nullptr;
        if (std::strcmp(token, "0") == 0) {
            canonical = "peaceful";
        } else if (std::strcmp(token, "1") == 0) {
            canonical = "easy";
        } else if (std::strcmp(token, "2") == 0) {
            canonical = "normal";
        } else if (std::strcmp(token, "3") == 0) {
            canonical = "hard";
        } else if (std::strcmp(token, "peaceful") == 0 || std::strcmp(token, "easy") == 0 ||
                   std::strcmp(token, "normal") == 0 || std::strcmp(token, "hard") == 0) {
            canonical = token;
        } else {
            return fail_at(path, p, MC_SERVERPROPS_ERR_VALUE, line,
                           "invalid value \"%.48s\" for difficulty "
                           "(expected peaceful|easy|normal|hard)",
                           v);
        }
        std::snprintf(p->difficulty, sizeof(p->difficulty), "%s", canonical);
        p->has_difficulty = 1;
    }

#undef SERVERPROPS_INT_FIELD
#undef SERVERPROPS_BOOL_FIELD
#undef SERVERPROPS_STR_FIELD

    return MC_SERVERPROPS_OK;
}

}  // namespace

// ---------------------------------------------------------------------------
//  C ABI
// ---------------------------------------------------------------------------
void mc_serverprops_init(mc_serverprops* out) {
    if (out == nullptr) {
        return;
    }
    std::memset(out, 0, sizeof(*out));
    out->status = MC_SERVERPROPS_MISSING;
    out->valid = 0;
}

int mc_serverprops_load(const char* path, mc_serverprops* out) {
    if (out == nullptr) {
        return MC_SERVERPROPS_ERR_ARG;
    }
    mc_serverprops_init(out);
    if (path == nullptr || path[0] == '\0') {
        return fail_at("(null)", out, MC_SERVERPROPS_ERR_ARG, 0, "path is null/empty");
    }

    errno = 0;
    std::FILE* file = std::fopen(path, "rb");
    if (file == nullptr) {
        const int saved = errno;
        if (saved == ENOENT) {
            out->status = MC_SERVERPROPS_MISSING;
            out->valid = 0;
            std::snprintf(out->error, sizeof(out->error), "%s: not found (未配置)", path);
            return MC_SERVERPROPS_MISSING;
        }
        return fail_at(path, out, MC_SERVERPROPS_ERR_IO, 0, "open failed (errno=%d)", saved);
    }

    if (std::fseek(file, 0, SEEK_END) != 0) {
        std::fclose(file);
        return fail_at(path, out, MC_SERVERPROPS_ERR_IO, 0, "seek failed");
    }
    const long size = std::ftell(file);
    if (size < 0) {
        std::fclose(file);
        return fail_at(path, out, MC_SERVERPROPS_ERR_IO, 0, "tell failed");
    }
    if (static_cast<unsigned long>(size) > kMaxFileBytes) {
        std::fclose(file);
        return fail_at(path, out, MC_SERVERPROPS_ERR_IO, 0,
                       "file too large (%ld bytes; max %lu)", size,
                       static_cast<unsigned long>(kMaxFileBytes));
    }
    if (std::fseek(file, 0, SEEK_SET) != 0) {
        std::fclose(file);
        return fail_at(path, out, MC_SERVERPROPS_ERR_IO, 0, "seek back failed");
    }
    std::vector<char> data(static_cast<std::size_t>(size) + 1U);
    const std::size_t read = std::fread(data.data(), 1, static_cast<std::size_t>(size), file);
    std::fclose(file);
    if (read != static_cast<std::size_t>(size)) {
        return fail_at(path, out, MC_SERVERPROPS_ERR_IO, 0, "short read (%zu of %ld bytes)", read,
                       size);
    }
    data[read] = '\0';
    const std::size_t total = read;

    // ---- 原始字节 UTF-8 校验（vanilla Settings.loadFromFile = UTF-8 REPORT）----
    // Java 用 CharsetDecoder(REPORT) 读 server.properties：非法 UTF-8 抛
    // MalformedInputException -> 启动失败。这里同样明确拒绝，绝不把非法字节带进运行期。
    {
        std::size_t bad_off = 0;
        int bad_line = 1;
        if (find_invalid_utf8(data.data(), total, &bad_off, &bad_line) != 0) {
            return fail_at(path, out, MC_SERVERPROPS_ERR_SYNTAX, bad_line,
                           "invalid UTF-8 (byte 0x%02X at offset %zu)",
                           static_cast<unsigned>(static_cast<unsigned char>(data[bad_off])),
                           bad_off);
        }
    }

    // ---- 逐逻辑行解析（切行语义 = java.util.Properties 的 LineReader）----
    //   · 换行：\r\n / \r / \n；
    //   · 行尾**奇数个**反斜杠 = 续行（去掉一个反斜杠，下一行行首空白丢弃）；
    //   · EOF 处行尾奇数反斜杠同样去掉一个（LineReader 的 `if (precedingBackslash) len--`）；
    //   · 注释行（跳过行首空白后的 '#' / '!'）**不做续行拼接**（LineReader 的
    //     isCommentLine 分支一直跳到行尾）。
    char logical[kMaxLogicalLine];
    std::size_t pos = 0;
    int line = 1;
    while (pos < total) {
        const int first_line = line;
        // 注释行：整行丢弃，不参与续行（Java LineReader 语义）。
        {
            std::size_t probe = pos;
            while (probe < total && is_prop_ws(data[probe])) {
                ++probe;
            }
            if (probe < total && (data[probe] == '#' || data[probe] == '!')) {
                while (pos < total && data[pos] != '\n' && data[pos] != '\r') {
                    ++pos;
                }
                if (pos < total) {
                    if (data[pos] == '\r') {
                        ++pos;
                        if (pos < total && data[pos] == '\n') {
                            ++pos;
                        }
                    } else {
                        ++pos;
                    }
                    ++line;
                }
                continue;
            }
        }
        std::size_t len = 0;
        for (;;) {
            while (pos < total && data[pos] != '\n' && data[pos] != '\r') {
                if (len >= kMaxLogicalLine) {
                    return fail_at(path, out, MC_SERVERPROPS_ERR_CAPACITY, first_line,
                                   "line too long (> %zu bytes)", kMaxLogicalLine);
                }
                logical[len++] = data[pos++];
            }
            if (pos >= total) {
                // EOF：行尾奇数反斜杠表示续行但没有下一行 -> 去掉最后一个（LineReader）。
                std::size_t trailing = 0;
                while (trailing < len && logical[len - 1U - trailing] == '\\') {
                    ++trailing;
                }
                if ((trailing & 1U) != 0U) {
                    --len;
                }
                break;
            }
            // 消费换行（\r\n / \r / \n）
            if (data[pos] == '\r') {
                ++pos;
                if (pos < total && data[pos] == '\n') {
                    ++pos;
                }
            } else {
                ++pos;
            }
            ++line;
            // 奇数个行尾反斜杠 = 续行；续行行首空白丢弃（Java Properties 语义）
            std::size_t backslashes = 0;
            while (backslashes < len && logical[len - 1U - backslashes] == '\\') {
                ++backslashes;
            }
            if ((backslashes & 1U) == 0U) {
                break;
            }
            --len;  // 去掉续行反斜杠
            while (pos < total && is_prop_ws(data[pos])) {
                ++pos;
            }
            if (pos >= total) {
                break;  // 续行在 EOF 结束
            }
        }
        const int rc = parse_logical_line(path, out, logical, len, first_line);
        if (rc != MC_SERVERPROPS_OK) {
            return rc;
        }
    }

    // ---- 已知键类型化校验 ----
    const int vrc = validate_known_keys(path, out);
    if (vrc != MC_SERVERPROPS_OK) {
        return vrc;
    }

    out->status = MC_SERVERPROPS_OK;
    out->valid = 1;
    out->error[0] = '\0';
    out->error_line = 0;
    return MC_SERVERPROPS_OK;
}

const char* mc_serverprops_get(const mc_serverprops* props, const char* key) {
    return mc_serverprops_get_inline(props, key);
}

int mc_serverprops_has(const mc_serverprops* props, const char* key) {
    return mc_serverprops_get(props, key) != nullptr ? 1 : 0;
}

int mc_serverprops_count(const mc_serverprops* props) {
    return (props == nullptr || props->valid == 0) ? 0 : props->count;
}

const char* mc_serverprops_status_name(int status) {
    switch (status) {
        case MC_SERVERPROPS_OK:
            return "ok";
        case MC_SERVERPROPS_MISSING:
            return "missing";
        case MC_SERVERPROPS_ERR_ARG:
            return "err-arg";
        case MC_SERVERPROPS_ERR_IO:
            return "err-io";
        case MC_SERVERPROPS_ERR_SYNTAX:
            return "err-syntax";
        case MC_SERVERPROPS_ERR_VALUE:
            return "err-value";
        case MC_SERVERPROPS_ERR_CAPACITY:
            return "err-capacity";
        default:
            return "unknown";
    }
}
