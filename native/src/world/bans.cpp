// ============================================================================
//  native/src/world/bans.cpp —— 封禁 / IP 封禁 / 白名单（规格见 bans.h）
//
//  文件布局与 vanilla 一致：banned-players.json / banned-ips.json / whitelist.json
//  均在服务器目录（server.properties 同目录）。
//
//  实现要点：
//  1) 严格 JSON：根必须是数组、元素必须是对象、字段必须是字符串；损坏文件
//     返回 MC_BANS_ERR_JSON（登录路径 fail-closed，绝不放行被禁玩家）。
//  2) 快照不可变：装载/修改生成新 Snapshot，std::atomic<shared_ptr> 发布；登录检查
//     只做一次原子 load + 预计算键的开放寻址哈希查表（零锁、零分配、无文件 IO）。
//  3) 修改即持久化：先在副本上改动 → 原子写盘成功后才发布新快照（写失败回滚，
//     不出现"内存已 ban、重启又恢复"的分裂），写盘 = 同目录 .tmp + 原子替换。
//  4) 过期 = 不拦截（expires != 0 且 now > expires）；条目保留在文件里。
//  5) 白名单只在 white-list 开启时判定；开启但文件缺失 ⇒ 空名单 ⇒ 全拒。
// ============================================================================
#include "bans.h"

#include <algorithm>
#include <atomic>
#include <cerrno>
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <memory>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

#if defined(_WIN32)
#  ifndef WIN32_LEAN_AND_MEAN
#    define WIN32_LEAN_AND_MEAN
#  endif
#  ifndef NOMINMAX
#    define NOMINMAX
#  endif
#  include <winsock2.h>
#  include <ws2tcpip.h>
#else
#  include <arpa/inet.h>
#  include <sys/socket.h>
#endif

namespace {

// ============================================================================
//  小工具
// ============================================================================
std::string trim_copy(const std::string& s) {
    std::size_t b = 0;
    std::size_t e = s.size();
    while (b < e && (s[b] == ' ' || s[b] == '\t' || s[b] == '\r' || s[b] == '\n')) {
        ++b;
    }
    while (e > b && (s[e - 1] == ' ' || s[e - 1] == '\t' || s[e - 1] == '\r' ||
                     s[e - 1] == '\n')) {
        --e;
    }
    return s.substr(b, e - b);
}

// 登录热路径专用：把名字就地转小写到定长栈缓冲（MC 名字 ≤16；不做堆分配）。
// 超长/空 → 返回 0（调用方视为不匹配）。
int lowercase_into(const char* name, char* out, std::size_t cap) {
    if (name == nullptr || out == nullptr || cap < 2) {
        return 0;
    }
    std::size_t i = 0;
    for (; name[i] != '\0'; ++i) {
        if (i + 1 >= cap) {
            return 0;
        }
        char c = name[i];
        if (c >= 'A' && c <= 'Z') {
            c = static_cast<char>(c - 'A' + 'a');
        }
        out[i] = c;
    }
    out[i] = '\0';
    return static_cast<int>(i);
}

std::string lower_ascii(std::string s) {
    for (char& c : s) {
        if (c >= 'A' && c <= 'Z') {
            c = static_cast<char>(c - 'A' + 'a');
        }
    }
    return s;
}

void copy_cstr(char* dst, std::size_t cap, const std::string& src) {
    if (dst == nullptr || cap == 0) {
        return;
    }
    const std::size_t n = std::min(cap - 1, src.size());
    if (n != 0) {
        std::memcpy(dst, src.data(), n);
    }
    dst[n] = '\0';
}

bool is_all_digits(const char* s) {
    if (s == nullptr || *s == '\0') {
        return false;
    }
    for (const char* p = s; *p != '\0'; ++p) {
        if (*p < '0' || *p > '9') {
            return false;
        }
    }
    return true;
}

int64_t now_unix_ms() {
    return std::chrono::duration_cast<std::chrono::milliseconds>(
               std::chrono::system_clock::now().time_since_epoch())
        .count();
}

// ============================================================================
//  时间：civil <-> epoch（Howard Hinnant days_from_civil，无时区依赖）
// ============================================================================
int64_t days_from_civil(int64_t y, unsigned m, unsigned d) {
    y -= m <= 2 ? 1 : 0;
    const int64_t era = (y >= 0 ? y : y - 399) / 400;
    const unsigned yoe = static_cast<unsigned>(y - era * 400);
    const unsigned mp = (m > 2U) ? (m - 3U) : (m + 9U);
    const unsigned doy = (153U * mp + 2U) / 5U + d - 1U;
    const unsigned doe = yoe * 365U + yoe / 4U - yoe / 100U + doy;
    return era * 146097 + static_cast<int64_t>(doe) - 719468;
}

bool parse_uint_field(const char*& p, const char* end, int min_digits, int max_digits,
                      int64_t& out) {
    const char* start = p;
    int64_t v = 0;
    int n = 0;
    while (p < end && *p >= '0' && *p <= '9' && n < max_digits) {
        v = v * 10 + (*p - '0');
        ++p;
        ++n;
    }
    if (p - start < min_digits) {
        p = start;
        return false;
    }
    out = v;
    return true;
}

// 解析 "yyyy-MM-dd HH:mm:ss" 或 "yyyy-MM-ddTHH:mm:ss"，可选尾随时区：
//   "Z" / "+HHMM" / "-HHMM" / "+HH:MM" / "-HH:MM"；无时区 → 本地时间（mktime）。
// 成功返回 1 并写 UTC epoch 毫秒；失败返回 0（不移动调用方状态）。
bool parse_datetime_utc_ms(const char* text, int64_t& out_ms) {
    if (text == nullptr) {
        return false;
    }
    const char* p = text;
    const char* end = text + std::strlen(text);
    int64_t y = 0, mo = 0, d = 0, h = 0, mi = 0, s = 0;
    if (!parse_uint_field(p, end, 4, 4, y) || p >= end || *p != '-') {
        return false;
    }
    ++p;
    if (!parse_uint_field(p, end, 1, 2, mo) || p >= end || *p != '-') {
        return false;
    }
    ++p;
    if (!parse_uint_field(p, end, 1, 2, d)) {
        return false;
    }
    if (p >= end || (*p != ' ' && *p != 'T')) {
        return false;
    }
    ++p;
    if (!parse_uint_field(p, end, 1, 2, h) || p >= end || *p != ':') {
        return false;
    }
    ++p;
    if (!parse_uint_field(p, end, 1, 2, mi) || p >= end || *p != ':') {
        return false;
    }
    ++p;
    if (!parse_uint_field(p, end, 1, 2, s)) {
        return false;
    }
    if (y < 1970 || y > 9999 || mo < 1 || mo > 12 || d < 1 || d > 31 || h > 23 ||
        mi > 59 || s > 60) {
        return false;
    }
    int64_t tz_seconds = 0;
    bool has_tz = false;
    while (p < end && *p == ' ') {
        ++p;
    }
    if (p < end) {
        if (*p == 'Z') {
            has_tz = true;
            ++p;
        } else if (*p == '+' || *p == '-') {
            const int sign = (*p == '+') ? 1 : -1;
            ++p;
            int64_t th = 0, tm = 0;
            if (!parse_uint_field(p, end, 1, 2, th)) {
                return false;
            }
            if (p < end && *p == ':') {
                ++p;
            }
            if (!parse_uint_field(p, end, 1, 2, tm)) {
                return false;
            }
            if (th > 23 || tm > 59) {
                return false;
            }
            tz_seconds = sign * (th * 3600 + tm * 60);
            has_tz = true;
        }
        if (p != end) {
            return false;
        }
    }
    const int64_t secs =
        days_from_civil(y, static_cast<unsigned>(mo), static_cast<unsigned>(d)) * 86400 +
        h * 3600 + mi * 60 + s;
    if (has_tz) {
        out_ms = (secs - tz_seconds) * 1000;
        return true;
    }
    // 无时区 = 本地时间（与 vanilla 写出的 "yyyy-MM-dd HH:mm:ss Z" 无 Z 的旧式格式一致）
    std::tm tm{};
    tm.tm_year = static_cast<int>(y - 1900);
    tm.tm_mon = static_cast<int>(mo - 1);
    tm.tm_mday = static_cast<int>(d);
    tm.tm_hour = static_cast<int>(h);
    tm.tm_min = static_cast<int>(mi);
    tm.tm_sec = static_cast<int>(s);
    tm.tm_isdst = -1;
#if defined(_WIN32)
    const std::time_t t = _mktime64(&tm);
#else
    const std::time_t t = std::mktime(&tm);
#endif
    if (t == static_cast<std::time_t>(-1)) {
        return false;
    }
    out_ms = static_cast<int64_t>(t) * 1000;
    return true;
}

// ============================================================================
//  严格 JSON 解析（对象/数组/字符串/number/bool/null；文件很小）
// ============================================================================
struct JsonValue {
    enum Kind { kNull, kBool, kNumber, kString, kArray, kObject } kind = kNull;
    bool boolean = false;
    double number = 0.0;
    std::string raw_number;  // 原始文本（整数走 int64 无精度损失）
    std::string str;
    std::vector<JsonValue> array;
    std::vector<std::pair<std::string, JsonValue>> object;

    const JsonValue* find(const char* key) const {
        if (kind != kObject || key == nullptr) {
            return nullptr;
        }
        for (const auto& kv : object) {
            if (kv.first == key) {
                return &kv.second;
            }
        }
        return nullptr;
    }
};

class JsonReader {
public:
    JsonReader(const std::string& text, std::string& err) : p_(text.data()), end_(p_ + text.size()), err_(err) {}

    bool parse(JsonValue& out) {
        skip_ws();
        if (!parse_value(out, 0)) {
            return false;
        }
        skip_ws();
        if (p_ != end_) {
            return fail("JSON 结束后仍有残留内容");
        }
        return true;
    }

private:
    bool fail(const char* msg) {
        if (err_.empty()) {
            err_ = msg;
        }
        return false;
    }

    void skip_ws() {
        while (p_ < end_ && (*p_ == ' ' || *p_ == '\t' || *p_ == '\r' || *p_ == '\n')) {
            ++p_;
        }
    }

    bool parse_value(JsonValue& out, int depth) {
        if (depth > 64) {
            return fail("JSON 嵌套过深");
        }
        skip_ws();
        if (p_ >= end_) {
            return fail("JSON 意外结束");
        }
        const char c = *p_;
        if (c == '{') {
            return parse_object(out, depth);
        }
        if (c == '[') {
            return parse_array(out, depth);
        }
        if (c == '"') {
            out.kind = JsonValue::kString;
            return parse_string(out.str);
        }
        if (c == 't' && end_ - p_ >= 4 && std::memcmp(p_, "true", 4) == 0) {
            p_ += 4;
            out.kind = JsonValue::kBool;
            out.boolean = true;
            return true;
        }
        if (c == 'f' && end_ - p_ >= 5 && std::memcmp(p_, "false", 5) == 0) {
            p_ += 5;
            out.kind = JsonValue::kBool;
            out.boolean = false;
            return true;
        }
        if (c == 'n' && end_ - p_ >= 4 && std::memcmp(p_, "null", 4) == 0) {
            p_ += 4;
            out.kind = JsonValue::kNull;
            return true;
        }
        if (c == '-' || (c >= '0' && c <= '9')) {
            return parse_number(out);
        }
        return fail("JSON 非法字符");
    }

    bool parse_object(JsonValue& out, int depth) {
        out.kind = JsonValue::kObject;
        ++p_;  // '{'
        skip_ws();
        if (p_ < end_ && *p_ == '}') {
            ++p_;
            return true;
        }
        for (;;) {
            skip_ws();
            if (p_ >= end_ || *p_ != '"') {
                return fail("JSON object 的键必须是字符串");
            }
            std::string key;
            if (!parse_string(key)) {
                return false;
            }
            skip_ws();
            if (p_ >= end_ || *p_ != ':') {
                return fail("JSON object 缺少 ':'");
            }
            ++p_;
            JsonValue value;
            if (!parse_value(value, depth + 1)) {
                return false;
            }
            out.object.emplace_back(std::move(key), std::move(value));
            skip_ws();
            if (p_ >= end_) {
                return fail("JSON object 未闭合");
            }
            if (*p_ == ',') {
                ++p_;
                continue;
            }
            if (*p_ == '}') {
                ++p_;
                return true;
            }
            return fail("JSON object 缺少 ',' 或 '}'");
        }
    }

    bool parse_array(JsonValue& out, int depth) {
        out.kind = JsonValue::kArray;
        ++p_;  // '['
        skip_ws();
        if (p_ < end_ && *p_ == ']') {
            ++p_;
            return true;
        }
        for (;;) {
            JsonValue value;
            if (!parse_value(value, depth + 1)) {
                return false;
            }
            out.array.push_back(std::move(value));
            skip_ws();
            if (p_ >= end_) {
                return fail("JSON array 未闭合");
            }
            if (*p_ == ',') {
                ++p_;
                continue;
            }
            if (*p_ == ']') {
                ++p_;
                return true;
            }
            return fail("JSON array 缺少 ',' 或 ']'");
        }
    }

    bool parse_string(std::string& out) {
        ++p_;  // '"'
        out.clear();
        while (p_ < end_) {
            const char c = *p_++;
            if (c == '"') {
                return true;
            }
            if (c == '\\') {
                if (p_ >= end_) {
                    return fail("JSON 字符串转义截断");
                }
                const char e = *p_++;
                switch (e) {
                    case '"': out.push_back('"'); break;
                    case '\\': out.push_back('\\'); break;
                    case '/': out.push_back('/'); break;
                    case 'b': out.push_back('\b'); break;
                    case 'f': out.push_back('\f'); break;
                    case 'n': out.push_back('\n'); break;
                    case 'r': out.push_back('\r'); break;
                    case 't': out.push_back('\t'); break;
                    case 'u': {
                        if (end_ - p_ < 4) {
                            return fail("JSON \\uXXXX 截断");
                        }
                        unsigned cp = 0;
                        for (int i = 0; i < 4; ++i) {
                            const char h = *p_++;
                            cp <<= 4;
                            if (h >= '0' && h <= '9') {
                                cp |= static_cast<unsigned>(h - '0');
                            } else if (h >= 'a' && h <= 'f') {
                                cp |= static_cast<unsigned>(h - 'a' + 10);
                            } else if (h >= 'A' && h <= 'F') {
                                cp |= static_cast<unsigned>(h - 'A' + 10);
                            } else {
                                return fail("JSON \\uXXXX 非十六进制");
                            }
                        }
                        // 代理对：高位 + 低位合成后再编码 UTF-8
                        if (cp >= 0xD800U && cp <= 0xDBFFU && end_ - p_ >= 6 &&
                            p_[0] == '\\' && p_[1] == 'u') {
                            const char* save = p_;
                            p_ += 2;
                            unsigned lo = 0;
                            bool ok = true;
                            for (int i = 0; i < 4; ++i) {
                                const char h = *p_++;
                                lo <<= 4;
                                if (h >= '0' && h <= '9') {
                                    lo |= static_cast<unsigned>(h - '0');
                                } else if (h >= 'a' && h <= 'f') {
                                    lo |= static_cast<unsigned>(h - 'a' + 10);
                                } else if (h >= 'A' && h <= 'F') {
                                    lo |= static_cast<unsigned>(h - 'A' + 10);
                                } else {
                                    ok = false;
                                    break;
                                }
                            }
                            if (ok && lo >= 0xDC00U && lo <= 0xDFFFU) {
                                cp = 0x10000U + ((cp - 0xD800U) << 10) + (lo - 0xDC00U);
                            } else {
                                p_ = save;
                            }
                        }
                        // UTF-8 编码（孤立代理项按 U+FFFD 处理，不产生非法 UTF-8）
                        if (cp >= 0xD800U && cp <= 0xDFFFU) {
                            cp = 0xFFFDU;
                        }
                        if (cp < 0x80U) {
                            out.push_back(static_cast<char>(cp));
                        } else if (cp < 0x800U) {
                            out.push_back(static_cast<char>(0xC0U | (cp >> 6)));
                            out.push_back(static_cast<char>(0x80U | (cp & 0x3FU)));
                        } else if (cp < 0x10000U) {
                            out.push_back(static_cast<char>(0xE0U | (cp >> 12)));
                            out.push_back(static_cast<char>(0x80U | ((cp >> 6) & 0x3FU)));
                            out.push_back(static_cast<char>(0x80U | (cp & 0x3FU)));
                        } else {
                            out.push_back(static_cast<char>(0xF0U | (cp >> 18)));
                            out.push_back(static_cast<char>(0x80U | ((cp >> 12) & 0x3FU)));
                            out.push_back(static_cast<char>(0x80U | ((cp >> 6) & 0x3FU)));
                            out.push_back(static_cast<char>(0x80U | (cp & 0x3FU)));
                        }
                        break;
                    }
                    default:
                        return fail("JSON 非法转义");
                }
                continue;
            }
            if (static_cast<unsigned char>(c) < 0x20U) {
                return fail("JSON 字符串含未转义控制字符");
            }
            out.push_back(c);
        }
        return fail("JSON 字符串未闭合");
    }

    bool parse_number(JsonValue& out) {
        const char* start = p_;
        if (p_ < end_ && *p_ == '-') {
            ++p_;
        }
        bool any = false;
        while (p_ < end_ && *p_ >= '0' && *p_ <= '9') {
            ++p_;
            any = true;
        }
        if (!any) {
            return fail("JSON 数字非法");
        }
        if (p_ < end_ && *p_ == '.') {
            ++p_;
            bool frac = false;
            while (p_ < end_ && *p_ >= '0' && *p_ <= '9') {
                ++p_;
                frac = true;
            }
            if (!frac) {
                return fail("JSON 数字小数部分非法");
            }
        }
        if (p_ < end_ && (*p_ == 'e' || *p_ == 'E')) {
            ++p_;
            if (p_ < end_ && (*p_ == '+' || *p_ == '-')) {
                ++p_;
            }
            bool exp_digits = false;
            while (p_ < end_ && *p_ >= '0' && *p_ <= '9') {
                ++p_;
                exp_digits = true;
            }
            if (!exp_digits) {
                return fail("JSON 数字指数部分非法");
            }
        }
        out.kind = JsonValue::kNumber;
        out.raw_number.assign(start, p_);
        out.number = std::strtod(out.raw_number.c_str(), nullptr);
        return true;
    }

    const char* p_;
    const char* end_;
    std::string& err_;
};

bool json_parse(const std::string& text, JsonValue& out, std::string& err) {
    err.clear();
    JsonReader reader(text, err);
    const bool ok = reader.parse(out);
    if (!ok && err.empty()) {
        err = "JSON 解析失败";
    }
    return ok;
}

// ============================================================================
//  文件读取 / 原子写
// ============================================================================
enum class ReadStatus { kOk, kMissing, kError };

ReadStatus read_text_file(const std::string& path, std::string& out, std::string& err) {
    out.clear();
    std::FILE* f = std::fopen(path.c_str(), "rb");
    if (f == nullptr) {
        if (errno == ENOENT) {
            err.clear();
            return ReadStatus::kMissing;  // 文件不存在 = 空表/未配置（不是失败）
        }
        err = std::string("打开失败: ") + std::strerror(errno);
        return ReadStatus::kError;
    }
    char buf[8192];
    for (;;) {
        const std::size_t n = std::fread(buf, 1, sizeof(buf), f);
        if (n != 0) {
            out.append(buf, n);
        }
        if (n != sizeof(buf)) {
            break;
        }
    }
    const bool bad = std::ferror(f) != 0;
    std::fclose(f);
    if (bad) {
        err = "读取失败";
        return ReadStatus::kError;
    }
    if (out.size() > 16U * 1024U * 1024U) {
        err = "文件过大（>16 MiB）";
        return ReadStatus::kError;
    }
    return ReadStatus::kOk;
}

bool write_file_atomic(const std::string& path, const std::string& text, std::string& err) {
    namespace fs = std::filesystem;
    std::error_code ec;
    const fs::path target(path);
    fs::path dir = target.parent_path();
    if (dir.empty()) {
        dir = ".";
    }
    const fs::path tmp =
        dir / (target.filename().string() + ".tmp." +
               std::to_string(static_cast<unsigned long long>(
                   std::chrono::steady_clock::now().time_since_epoch().count())));
    {
        std::FILE* f = std::fopen(tmp.string().c_str(), "wb");
        if (f == nullptr) {
            err = std::string("创建临时文件失败: ") + std::strerror(errno);
            return false;
        }
        const std::size_t n = text.empty() ? 0U : std::fwrite(text.data(), 1, text.size(), f);
        const bool flushed = std::fflush(f) == 0;
        const bool closed = std::fclose(f) == 0;
        if (n != text.size() || !flushed || !closed) {
            err = "写入临时文件失败（磁盘满/权限？）";
            fs::remove(tmp, ec);
            return false;
        }
    }
    fs::rename(tmp, target, ec);  // Windows: MoveFileExW + REPLACE_EXISTING；POSIX: rename(2)
    if (ec) {
        // 极少数文件系统不支持覆盖改名：退化为先删再改名（仍保证不写半截文件）
        fs::remove(tmp, ec);
        err = "原子替换失败";
        return false;
    }
    return true;
}

// ============================================================================
//  JSON 写出
// ============================================================================
void json_append_escaped(std::string& out, const std::string& s) {
    out.push_back('"');
    for (const char c : s) {
        switch (c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(c) < 0x20U) {
                    char esc[8];
                    std::snprintf(esc, sizeof(esc), "\\u%04x",
                                  static_cast<unsigned>(static_cast<unsigned char>(c)));
                    out += esc;
                } else {
                    out.push_back(c);
                }
        }
    }
    out.push_back('"');
}

void json_append_field(std::string& out, const char* key, const std::string& value,
                       bool first) {
    if (!first) {
        out.push_back(',');
    }
    json_append_escaped(out, key);
    out.push_back(':');
    json_append_escaped(out, value);
}

std::string format_date_or_forever(int64_t ms) {
    if (ms == 0) {
        return "forever";
    }
    char buf[64];
    if (mc_bans_format_date_ms(ms, buf, sizeof(buf)) <= 0) {
        return "forever";
    }
    return buf;
}

// ============================================================================
//  UUID / IP 规范化
// ============================================================================
bool hex_nibble(char c, unsigned& out) {
    if (c >= '0' && c <= '9') {
        out = static_cast<unsigned>(c - '0');
        return true;
    }
    if (c >= 'a' && c <= 'f') {
        out = static_cast<unsigned>(c - 'a' + 10);
        return true;
    }
    if (c >= 'A' && c <= 'F') {
        out = static_cast<unsigned>(c - 'A' + 10);
        return true;
    }
    return false;
}

// IP 规范化：IPv4 → "a.b.c.d"；IPv6 → 压缩小写规范文本；解析失败返回空。
std::string normalize_ip(const char* text) {
    if (text == nullptr) {
        return {};
    }
    const std::string s = trim_copy(text);
    if (s.empty() || s.size() >= 64) {
        return {};
    }
    unsigned char buf[16] = {};
    if (::inet_pton(AF_INET, s.c_str(), buf) == 1) {
        char out[INET_ADDRSTRLEN] = {};
        if (::inet_ntop(AF_INET, buf, out, sizeof(out)) == nullptr) {
            return {};
        }
        return out;
    }
    if (::inet_pton(AF_INET6, s.c_str(), buf) == 1) {
        // IPv4-mapped IPv6（::ffff:1.2.3.4）归一化为 IPv4，避免同一地址两种文本漏拦
        static const unsigned char kMappedPrefix[12] = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                                                        0xFF, 0xFF};
        if (std::memcmp(buf, kMappedPrefix, 12) == 0) {
            char out[INET_ADDRSTRLEN] = {};
            if (::inet_ntop(AF_INET, buf + 12, out, sizeof(out)) == nullptr) {
                return {};
            }
            return out;
        }
        char out[INET6_ADDRSTRLEN] = {};
        if (::inet_ntop(AF_INET6, buf, out, sizeof(out)) == nullptr) {
            return {};
        }
        return lower_ascii(std::string(out));
    }
    return {};
}

// 32 位混合哈希（黄金比例乘子；UUID 用 16 字节两路合并）。
uint32_t mix32(uint32_t x) {
    x ^= x >> 16;
    x *= 0x7FEB352DU;
    x ^= x >> 15;
    x *= 0x846CA68BU;
    x ^= x >> 16;
    return x;
}

uint32_t hash_uuid(const uint8_t uuid[16]) {
    uint64_t a = 0;
    uint64_t b = 0;
    std::memcpy(&a, uuid, 8);
    std::memcpy(&b, uuid + 8, 8);
    const uint64_t combined = a ^ (b + 0x9E3779B97F4A7C15ULL + (a << 6) + (a >> 2));
    return mix32(static_cast<uint32_t>(combined) ^
                 mix32(static_cast<uint32_t>(combined >> 32)));
}

uint32_t hash_bytes(const std::string& s) {
    uint32_t h = 2166136261U;
    for (const char c : s) {
        h ^= static_cast<unsigned char>(c);
        h *= 16777619U;
    }
    return mix32(h);
}

// 热路径零分配版本（名字 → 小写栈缓冲后哈希）。
uint32_t hash_cstr(const char* text) {
    uint32_t h = 2166136261U;
    for (const char* p = text; *p != '\0'; ++p) {
        h ^= static_cast<unsigned char>(*p);
        h *= 16777619U;
    }
    return mix32(h);
}

uint32_t hash_ip_key(const uint8_t key[16], uint8_t family) {
    uint64_t a = 0;
    uint64_t b = 0;
    std::memcpy(&a, key, 8);
    std::memcpy(&b, key + 8, 8);
    return mix32(static_cast<uint32_t>(a) ^ mix32(static_cast<uint32_t>(b)) ^
                 (static_cast<uint32_t>(family) << 24));
}

// ============================================================================
//  数据模型
// ============================================================================
struct PlayerBan {
    std::string uuid;    // 规范小写
    std::string name;
    std::string source;
    std::string reason;
    int64_t created_ms = 0;
    int64_t expires_ms = 0;
    // 热路径预计算（build_indexes 填）：UUID 原始 16B + 小写名字
    uint8_t uuid_raw[16] = {};
    char name_lower[MC_BANS_NAME_CAP] = {};
};

struct IpBan {
    std::string text;    // 规范文本（分享给列表/写回）
    uint8_t key[16] = {};
    uint8_t family = 0;  // 4 / 6；0 = 无法解析（只保留不参与匹配）
    std::string source;
    std::string reason;
    int64_t created_ms = 0;
    int64_t expires_ms = 0;
};

struct WhitelistEntry {
    std::string uuid;
    std::string name;
    uint8_t uuid_raw[16] = {};
    char name_lower[MC_BANS_NAME_CAP] = {};
};

constexpr uint32_t kEmpty = 0xFFFFFFFFU;

// 开放寻址哈希表：key 已由调用方算好，值 = entries 下标。
struct SlotTable {
    std::vector<uint32_t> slots;

    void reset(std::size_t expected) {
        std::size_t cap = 16;
        while (cap < expected * 2) {
            cap <<= 1;
        }
        slots.assign(cap, kEmpty);
    }
    void insert(uint32_t hash, uint32_t index) {
        const std::size_t mask = slots.size() - 1;
        std::size_t pos = hash & mask;
        for (;;) {
            if (slots[pos] == kEmpty) {
                slots[pos] = index;
                return;
            }
            pos = (pos + 1) & mask;
        }
    }
    std::size_t size() const { return slots.size(); }
};

struct Snapshot {
    std::string players_path;
    std::string ips_path;
    std::string whitelist_path;
    bool white_list_enabled = false;

    std::vector<PlayerBan> players;
    std::vector<IpBan> ips;
    std::vector<WhitelistEntry> whitelist;

    SlotTable player_uuid_slots;
    SlotTable player_name_slots;
    SlotTable ip_slots;
    SlotTable wl_uuid_slots;
    SlotTable wl_name_slots;

    void build_indexes() {
        player_uuid_slots.reset(players.size());
        player_name_slots.reset(players.size());
        ip_slots.reset(ips.size());
        wl_uuid_slots.reset(whitelist.size());
        wl_name_slots.reset(whitelist.size());

        for (std::size_t i = 0; i < players.size(); ++i) {
            uint8_t raw[16] = {};
            if (mc_bans_uuid_parse(players[i].uuid.c_str(), raw) != 0) {
                std::memcpy(players[i].uuid_raw, raw, 16);
                player_uuid_slots.insert(hash_uuid(raw), static_cast<uint32_t>(i));
            }
            if (!players[i].name.empty()) {
                const std::string lower = lower_ascii(players[i].name);
                copy_cstr(players[i].name_lower, sizeof(players[i].name_lower), lower);
                player_name_slots.insert(hash_bytes(lower), static_cast<uint32_t>(i));
            }
        }
        for (std::size_t i = 0; i < ips.size(); ++i) {
            if (ips[i].family != 0) {
                ip_slots.insert(hash_ip_key(ips[i].key, ips[i].family),
                                static_cast<uint32_t>(i));
            }
        }
        for (std::size_t i = 0; i < whitelist.size(); ++i) {
            uint8_t raw[16] = {};
            if (mc_bans_uuid_parse(whitelist[i].uuid.c_str(), raw) != 0) {
                std::memcpy(whitelist[i].uuid_raw, raw, 16);
                wl_uuid_slots.insert(hash_uuid(raw), static_cast<uint32_t>(i));
            }
            if (!whitelist[i].name.empty()) {
                const std::string lower = lower_ascii(whitelist[i].name);
                copy_cstr(whitelist[i].name_lower, sizeof(whitelist[i].name_lower), lower);
                wl_name_slots.insert(hash_bytes(lower), static_cast<uint32_t>(i));
            }
        }
    }

    bool white_list_source_known = false;  // 白名单文件是否成功装载（启用时全拒的诊断依据）
};

// ============================================================================
//  全局状态
// ============================================================================
struct State {
    // 读路径零锁：登录检查只做一次 atomic<shared_ptr> load（旧快照由 shared_ptr 保活，
    // 换入后最后一个读者释放时才析构，无 UAF、无锁竞争）。
    // 写路径（configure/reload/add/remove）用互斥锁串行化（封禁变更频率极低）。
    std::mutex mutex;
    std::atomic<std::shared_ptr<const Snapshot>> snapshot{nullptr};
    bool configured = false;
    bool initialized = false;
    bool init_failed = false;
    int64_t generation = 0;

    std::string server_dir;        // 显式 configure 覆盖；空 = 用环境变量推导
    std::string level_name;
    std::string whitelist_override;
    int white_list_override = -1;  // -1 = 未覆盖

    char last_error[MC_BANS_ERROR_CAP] = {};
};

State& state() {
    static State s;
    return s;
}

void set_error(const char* msg) {
    copy_cstr(state().last_error, sizeof(state().last_error),
              msg != nullptr ? std::string(msg) : std::string());
}

void set_errorf(const char* fmt, ...) {
    char buf[MC_BANS_ERROR_CAP];
    std::va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    copy_cstr(state().last_error, sizeof(state().last_error), buf);
}

// 环境变量读取（返回值；未设置返回 nullptr）。
const char* env_or_null(const char* name) {
    const char* v = std::getenv(name);
    return (v != nullptr && v[0] != '\0') ? v : nullptr;
}

std::string path_dir_of(const std::string& path) {
    const std::size_t pos = path.find_last_of("/\\");
    if (pos == std::string::npos) {
        return {};
    }
    return path.substr(0, pos);
}

std::string path_join(const std::string& dir, const char* name) {
    if (dir.empty()) {
        return std::string(name);
    }
    return dir + "/" + name;
}

// 解析路径配置（显式 → 环境变量 → 当前目录）。
void resolve_paths(const State& st, std::string& server_dir, std::string& level_name,
                   std::string& whitelist_path) {
    if (!st.server_dir.empty()) {
        server_dir = st.server_dir;
    } else if (const char* props = env_or_null("MCCHAJIAN_SERVER_PROPS")) {
        server_dir = path_dir_of(props);
    }
    if (!st.level_name.empty()) {
        level_name = st.level_name;
    } else if (const char* lvl = env_or_null("MCCHAJIAN_LEVEL_NAME")) {
        level_name = lvl;
    } else {
        level_name = "world";
    }
    if (!st.whitelist_override.empty()) {
        whitelist_path = st.whitelist_override;
    } else if (const char* wl = env_or_null("MCCHAJIAN_WHITELIST_JSON")) {
        whitelist_path = wl;
    } else {
        whitelist_path = path_join(server_dir, "whitelist.json");
    }
    (void)level_name;
}

// ============================================================================
//  JSON → 模型
// ============================================================================
bool entry_field(const JsonValue& obj, const char* key, std::string& out) {
    const JsonValue* v = obj.find(key);
    if (v == nullptr || v->kind != JsonValue::kString) {
        out.clear();
        return false;
    }
    out = v->str;
    return true;
}

std::string canonicalize_uuid_text(const std::string& raw) {
    uint8_t parsed[16] = {};
    if (mc_bans_uuid_parse(raw.c_str(), parsed) == 0) {
        return {};
    }
    char text[37] = {};
    mc_bans_uuid_format(parsed, text);
    return text;
}

bool parse_entry_date(const std::string& text, bool allow_forever, int64_t& out_ms,
                      std::string& err) {
    const std::string t = trim_copy(text);
    if (allow_forever && (t == "forever" || t.empty())) {
        out_ms = 0;
        return true;
    }
    if (t.empty()) {
        out_ms = 0;
        return true;
    }
    if (is_all_digits(t.c_str())) {
        out_ms = std::strtoll(t.c_str(), nullptr, 10);
        return true;
    }
    if (mc_bans_parse_date_ms(t.c_str(), &out_ms) != 0) {
        return true;
    }
    err = "日期无法解析: " + t;
    return false;
}

bool load_players_json(const std::string& text, Snapshot& snap, std::string& err) {
    JsonValue root;
    if (!json_parse(text, root, err)) {
        return false;
    }
    if (root.kind != JsonValue::kArray) {
        err = "根必须是数组";
        return false;
    }
    snap.players.clear();
    snap.players.reserve(root.array.size());
    for (const JsonValue& item : root.array) {
        if (item.kind != JsonValue::kObject) {
            err = "数组元素必须是对象";
            return false;
        }
        PlayerBan ban;
        std::string uuid_raw;
        if (!entry_field(item, "uuid", uuid_raw)) {
            err = "玩家封禁条目缺少 uuid";
            return false;
        }
        ban.uuid = canonicalize_uuid_text(uuid_raw);
        if (ban.uuid.empty()) {
            err = "玩家封禁 uuid 非法: " + uuid_raw;
            return false;
        }
        entry_field(item, "name", ban.name);
        entry_field(item, "source", ban.source);
        entry_field(item, "reason", ban.reason);
        std::string created_text;
        std::string expires_text;
        entry_field(item, "created", created_text);
        entry_field(item, "expires", expires_text);
        if (!parse_entry_date(created_text, false, ban.created_ms, err)) {
            return false;
        }
        if (!parse_entry_date(expires_text, true, ban.expires_ms, err)) {
            return false;
        }
        if (snap.players.size() >= static_cast<std::size_t>(MC_BANS_MAX_PLAYERS)) {
            err = "玩家封禁条目超上限";
            return false;
        }
        snap.players.push_back(std::move(ban));
    }
    return true;
}

bool load_ips_json(const std::string& text, Snapshot& snap, std::string& err) {
    JsonValue root;
    if (!json_parse(text, root, err)) {
        return false;
    }
    if (root.kind != JsonValue::kArray) {
        err = "根必须是数组";
        return false;
    }
    snap.ips.clear();
    snap.ips.reserve(root.array.size());
    for (const JsonValue& item : root.array) {
        if (item.kind != JsonValue::kObject) {
            err = "数组元素必须是对象";
            return false;
        }
        IpBan ban;
        std::string ip_raw;
        if (!entry_field(item, "ip", ip_raw)) {
            err = "IP 封禁条目缺少 ip";
            return false;
        }
        ban.text = normalize_ip(ip_raw.c_str());
        if (!ban.text.empty()) {
            unsigned char raw[16] = {};
            if (::inet_pton(AF_INET, ban.text.c_str(), raw) == 1) {
                std::memcpy(ban.key, raw, 4);
                ban.family = 4;
            } else if (::inet_pton(AF_INET6, ban.text.c_str(), raw) == 1) {
                std::memcpy(ban.key, raw, 16);
                ban.family = 6;
            }
        } else {
            // 非法 IP 文本：保留原文本用于写回，但不参与匹配（并记录诊断）
            ban.text = trim_copy(ip_raw);
        }
        entry_field(item, "source", ban.source);
        entry_field(item, "reason", ban.reason);
        std::string created_text;
        std::string expires_text;
        entry_field(item, "created", created_text);
        entry_field(item, "expires", expires_text);
        if (!parse_entry_date(created_text, false, ban.created_ms, err)) {
            return false;
        }
        if (!parse_entry_date(expires_text, true, ban.expires_ms, err)) {
            return false;
        }
        if (snap.ips.size() >= static_cast<std::size_t>(MC_BANS_MAX_IPS)) {
            err = "IP 封禁条目超上限";
            return false;
        }
        snap.ips.push_back(std::move(ban));
    }
    return true;
}

bool load_whitelist_json(const std::string& text, Snapshot& snap, std::string& err) {
    JsonValue root;
    if (!json_parse(text, root, err)) {
        return false;
    }
    if (root.kind != JsonValue::kArray) {
        err = "根必须是数组";
        return false;
    }
    snap.whitelist.clear();
    snap.whitelist.reserve(root.array.size());
    for (const JsonValue& item : root.array) {
        if (item.kind != JsonValue::kObject) {
            err = "数组元素必须是对象";
            return false;
        }
        WhitelistEntry entry;
        std::string uuid_raw;
        if (!entry_field(item, "uuid", uuid_raw)) {
            err = "白名单条目缺少 uuid";
            return false;
        }
        entry.uuid = canonicalize_uuid_text(uuid_raw);
        if (entry.uuid.empty()) {
            err = "白名单 uuid 非法: " + uuid_raw;
            return false;
        }
        entry_field(item, "name", entry.name);
        if (snap.whitelist.size() >= static_cast<std::size_t>(MC_BANS_MAX_WHITELIST)) {
            err = "白名单条目超上限";
            return false;
        }
        snap.whitelist.push_back(std::move(entry));
    }
    return true;
}

// ============================================================================
//  模型 → JSON 文本
// ============================================================================
std::string players_to_json(const Snapshot& snap) {
    std::string out = "[";
    bool first = true;
    for (const PlayerBan& ban : snap.players) {
        if (!first) {
            out.push_back(',');
        }
        first = false;
        out.push_back('{');
        json_append_field(out, "uuid", ban.uuid, true);
        json_append_field(out, "name", ban.name, false);
        json_append_field(out, "created", format_date_or_forever(ban.created_ms), false);
        json_append_field(out, "source", ban.source, false);
        json_append_field(out, "expires", format_date_or_forever(ban.expires_ms), false);
        json_append_field(out, "reason", ban.reason, false);
        out.push_back('}');
    }
    out.push_back(']');
    return out;
}

std::string ips_to_json(const Snapshot& snap) {
    std::string out = "[";
    bool first = true;
    for (const IpBan& ban : snap.ips) {
        if (!first) {
            out.push_back(',');
        }
        first = false;
        out.push_back('{');
        json_append_field(out, "ip", ban.text, true);
        json_append_field(out, "created", format_date_or_forever(ban.created_ms), false);
        json_append_field(out, "source", ban.source, false);
        json_append_field(out, "expires", format_date_or_forever(ban.expires_ms), false);
        json_append_field(out, "reason", ban.reason, false);
        out.push_back('}');
    }
    out.push_back(']');
    return out;
}

std::string whitelist_to_json(const Snapshot& snap) {
    std::string out = "[";
    bool first = true;
    for (const WhitelistEntry& entry : snap.whitelist) {
        if (!first) {
            out.push_back(',');
        }
        first = false;
        out.push_back('{');
        json_append_field(out, "uuid", entry.uuid, true);
        json_append_field(out, "name", entry.name, false);
        out.push_back('}');
    }
    out.push_back(']');
    return out;
}

// ============================================================================
//  装载 / 发布（调用方必须持有 State::mutex 的写锁）
// ============================================================================
bool load_locked(State& st, std::unique_ptr<Snapshot>& out_snapshot) {
    std::string server_dir;
    std::string level_name;
    std::string whitelist_path;
    resolve_paths(st, server_dir, level_name, whitelist_path);
    (void)level_name;

    auto snap = std::make_unique<Snapshot>();
    snap->players_path = path_join(server_dir, "banned-players.json");
    snap->ips_path = path_join(server_dir, "banned-ips.json");
    snap->whitelist_path = whitelist_path;
    if (st.white_list_override >= 0) {
        snap->white_list_enabled = st.white_list_override != 0;
    } else if (const char* wl = env_or_null("MCCHAJIAN_WHITE_LIST")) {
        snap->white_list_enabled =
            (std::strcmp(wl, "true") == 0 || std::strcmp(wl, "1") == 0);
    }
    std::string err;

    // 玩家封禁
    {
        std::string text;
        const ReadStatus stt = read_text_file(snap->players_path, text, err);
        if (stt == ReadStatus::kError) {
            set_errorf("banned-players.json: %s", err.c_str());
            return false;
        }
        if (stt == ReadStatus::kOk) {
            const std::string body = trim_copy(text);
            if (!body.empty()) {
                if (!load_players_json(body, *snap, err)) {
                    set_errorf("banned-players.json: %s", err.c_str());
                    return false;
                }
            }
        }
    }
    // IP 封禁
    {
        std::string text;
        const ReadStatus stt = read_text_file(snap->ips_path, text, err);
        if (stt == ReadStatus::kError) {
            set_errorf("banned-ips.json: %s", err.c_str());
            return false;
        }
        if (stt == ReadStatus::kOk) {
            const std::string body = trim_copy(text);
            if (!body.empty()) {
                if (!load_ips_json(body, *snap, err)) {
                    set_errorf("banned-ips.json: %s", err.c_str());
                    return false;
                }
            }
        }
    }
    // 白名单
    {
        std::string text;
        const ReadStatus stt = read_text_file(snap->whitelist_path, text, err);
        if (stt == ReadStatus::kError) {
            set_errorf("whitelist.json: %s", err.c_str());
            return false;
        }
        snap->white_list_source_known = (stt == ReadStatus::kOk);
        if (stt == ReadStatus::kOk) {
            const std::string body = trim_copy(text);
            if (!body.empty()) {
                if (!load_whitelist_json(body, *snap, err)) {
                    set_errorf("whitelist.json: %s", err.c_str());
                    return false;
                }
            }
        }
    }
    snap->build_indexes();
    out_snapshot = std::move(snap);
    return true;
}

// 发布新快照（写锁内调用）。shared_ptr 保证仍在使用旧快照的读者安全。
void publish_locked(State& st, std::unique_ptr<Snapshot> snap) {
    std::shared_ptr<const Snapshot> published = std::move(snap);
    st.snapshot.store(std::move(published), std::memory_order_release);
    ++st.generation;
}

// 无锁读取当前快照（登录热路径唯一入口）。
std::shared_ptr<const Snapshot> snapshot_load() {
    return state().snapshot.load(std::memory_order_acquire);
}

// 在写锁内复制当前快照（无当前快照则先装载）。
std::unique_ptr<Snapshot> clone_current_locked(State& st, int& rc) {
    std::shared_ptr<const Snapshot> current =
        st.snapshot.load(std::memory_order_acquire);
    if (current == nullptr) {
        std::unique_ptr<Snapshot> loaded;
        if (!load_locked(st, loaded)) {
            st.init_failed = true;
            rc = MC_BANS_ERR_JSON;
            return nullptr;
        }
        st.initialized = true;
        st.init_failed = false;
        current = std::shared_ptr<const Snapshot>(std::move(loaded));
        st.snapshot.store(current, std::memory_order_release);
    }
    rc = MC_BANS_OK;
    return std::make_unique<Snapshot>(*current);
}

// 落盘三类文件；失败返回负错误码（awkward 但保证"文件先于内存"）。
int save_snapshot_files(const Snapshot& snap) {
    std::string err;
    if (!write_file_atomic(snap.players_path, players_to_json(snap), err)) {
        set_errorf("banned-players.json 写回失败: %s", err.c_str());
        return MC_BANS_ERR_IO;
    }
    if (!write_file_atomic(snap.ips_path, ips_to_json(snap), err)) {
        set_errorf("banned-ips.json 写回失败: %s", err.c_str());
        return MC_BANS_ERR_IO;
    }
    if (!write_file_atomic(snap.whitelist_path, whitelist_to_json(snap), err)) {
        set_errorf("whitelist.json 写回失败: %s", err.c_str());
        return MC_BANS_ERR_IO;
    }
    return MC_BANS_OK;
}

// ============================================================================
//  热路径查表（无锁；只读不可变快照，预计算键避免堆分配）
// ============================================================================
const PlayerBan* find_player_ban(const Snapshot& snap, const uint8_t uuid[16]) {
    if (snap.player_uuid_slots.size() == 0) {
        return nullptr;
    }
    const std::size_t mask = snap.player_uuid_slots.size() - 1;
    std::size_t pos = hash_uuid(uuid) & mask;
    for (;;) {
        const uint32_t idx = snap.player_uuid_slots.slots[pos];
        if (idx == kEmpty) {
            return nullptr;
        }
        const PlayerBan& ban = snap.players[idx];
        // 预计算 16B UUID：两次 8 字节比较（无解析、无分配）
        if (std::memcmp(ban.uuid_raw, uuid, 16) == 0) {
            return &ban;
        }
        pos = (pos + 1) & mask;
    }
}

const PlayerBan* find_player_ban_by_name(const Snapshot& snap, const char* name) {
    if (name == nullptr || name[0] == '\0' || snap.player_name_slots.size() == 0) {
        return nullptr;
    }
    char lower[MC_BANS_NAME_CAP];
    if (lowercase_into(name, lower, sizeof(lower)) == 0) {
        return nullptr;
    }
    const uint32_t hash = hash_cstr(lower);
    const std::size_t mask = snap.player_name_slots.size() - 1;
    std::size_t pos = hash & mask;
    for (;;) {
        const uint32_t idx = snap.player_name_slots.slots[pos];
        if (idx == kEmpty) {
            return nullptr;
        }
        if (std::strcmp(snap.players[idx].name_lower, lower) == 0) {
            return &snap.players[idx];
        }
        pos = (pos + 1) & mask;
    }
}

// IP 文本 → 规范化键。IPv4 走零分配快解析（登录来源地址绝大多数是 IPv4）；
// 其它交给 inet_pton（IPv6 合法文本），失败返回 false（不视为被封禁）。
bool parse_ip_key(const char* ip, uint8_t key[16], uint8_t& family) {
    family = 0;
    std::memset(key, 0, 16);
    if (ip == nullptr || ip[0] == '\0') {
        return false;
    }
    // IPv4 快路径：严格 4 段 0..255
    {
        unsigned parts[4] = {};
        int part = 0;
        unsigned value = 0;
        int digits = 0;
        const char* p = ip;
        bool is_v4 = true;
        for (;;) {
            const char c = *p;
            if (c >= '0' && c <= '9') {
                value = value * 10U + static_cast<unsigned>(c - '0');
                if (++digits > 3) {
                    is_v4 = false;
                    break;
                }
                ++p;
                continue;
            }
            if (digits == 0 || value > 255U || part > 3) {
                is_v4 = false;
                break;
            }
            parts[part++] = value;
            value = 0;
            digits = 0;
            if (c == '\0') {
                break;
            }
            if (c != '.') {
                is_v4 = false;
                break;
            }
            ++p;
        }
        if (is_v4 && part == 4) {
            for (int i = 0; i < 4; ++i) {
                key[i] = static_cast<uint8_t>(parts[i]);
            }
            family = 4;
            return true;
        }
    }
    unsigned char raw[16] = {};
    if (::inet_pton(AF_INET6, ip, raw) == 1) {
        std::memcpy(key, raw, 16);
        family = 6;
        return true;
    }
    return false;
}

const IpBan* find_ip_ban(const Snapshot& snap, const char* ip) {
    if (snap.ip_slots.size() == 0) {
        return nullptr;
    }
    uint8_t key[16] = {};
    uint8_t family = 0;
    if (!parse_ip_key(ip, key, family)) {
        return nullptr;
    }
    const std::size_t mask = snap.ip_slots.size() - 1;
    std::size_t pos = hash_ip_key(key, family) & mask;
    for (;;) {
        const uint32_t idx = snap.ip_slots.slots[pos];
        if (idx == kEmpty) {
            return nullptr;
        }
        const IpBan& ban = snap.ips[idx];
        if (ban.family == family && std::memcmp(ban.key, key, 16) == 0) {
            return &ban;
        }
        pos = (pos + 1) & mask;
    }
}

bool find_whitelist(const Snapshot& snap, const uint8_t uuid[16], const char* name) {
    if (snap.wl_uuid_slots.size() != 0) {
        const std::size_t mask = snap.wl_uuid_slots.size() - 1;
        std::size_t pos = hash_uuid(uuid) & mask;
        for (;;) {
            const uint32_t idx = snap.wl_uuid_slots.slots[pos];
            if (idx == kEmpty) {
                break;
            }
            if (std::memcmp(snap.whitelist[idx].uuid_raw, uuid, 16) == 0) {
                return true;
            }
            pos = (pos + 1) & mask;
        }
    }
    if (name != nullptr && name[0] != '\0' && snap.wl_name_slots.size() != 0) {
        char lower[MC_BANS_NAME_CAP];
        if (lowercase_into(name, lower, sizeof(lower)) != 0) {
            const std::size_t mask = snap.wl_name_slots.size() - 1;
            std::size_t pos = hash_cstr(lower) & mask;
            for (;;) {
                const uint32_t idx = snap.wl_name_slots.slots[pos];
                if (idx == kEmpty) {
                    break;
                }
                if (std::strcmp(snap.whitelist[idx].name_lower, lower) == 0) {
                    return true;
                }
                pos = (pos + 1) & mask;
            }
        }
    }
    return false;
}

bool entry_expired(int64_t expires_ms, int64_t now_ms) {
    return expires_ms != 0 && now_ms > expires_ms;
}

// 确保已初始化（读路径的慢速入口；未初始化时执行一次装载）。
bool ensure_initialized() {
    State& st = state();
    if (st.snapshot.load(std::memory_order_acquire) != nullptr) {
        return true;
    }
    std::lock_guard<std::mutex> write_lock(st.mutex);
    if (st.snapshot.load(std::memory_order_acquire) != nullptr) {
        return true;
    }
    std::unique_ptr<Snapshot> loaded;
    if (!load_locked(st, loaded)) {
        st.init_failed = true;
        st.initialized = true;
        return false;
    }
    st.init_failed = false;
    publish_locked(st, std::move(loaded));
    st.initialized = true;
    return true;
}

// 匹配玩家封禁：UUID 优先，其次名字（vanilla 同时按两者判定）。
const PlayerBan* match_player_ban(const Snapshot& snap, const uint8_t uuid[16],
                                  const char* name, int64_t now_ms) {
    const PlayerBan* by_uuid = (uuid != nullptr) ? find_player_ban(snap, uuid) : nullptr;
    if (by_uuid != nullptr && !entry_expired(by_uuid->expires_ms, now_ms)) {
        return by_uuid;
    }
    if (name != nullptr && name[0] != '\0') {
        const PlayerBan* by_name = find_player_ban_by_name(snap, name);
        if (by_name != nullptr && !entry_expired(by_name->expires_ms, now_ms)) {
            return by_name;
        }
    }
    return nullptr;
}

// 修改类操作公共骨架：克隆 → 改 → 落盘 → 发布。
template <typename Fn>
int mutate(const Fn& fn) {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mutex);
    int rc = MC_BANS_OK;
    std::unique_ptr<Snapshot> next = clone_current_locked(st, rc);
    if (next == nullptr) {
        return rc;
    }
    const int apply_rc = fn(*next);
    if (apply_rc != MC_BANS_OK) {
        return apply_rc;
    }
    next->build_indexes();
    const int save_rc = save_snapshot_files(*next);
    if (save_rc != MC_BANS_OK) {
        return save_rc;  // 内存不变（回滚）
    }
    publish_locked(st, std::move(next));
    set_error("");
    return MC_BANS_OK;
}

}  // namespace

// ============================================================================
//  C ABI 实现
// ============================================================================
extern "C" int mc_bans_uuid_parse(const char* text, uint8_t out[16]) {
    if (text == nullptr || out == nullptr) {
        return 0;
    }
    // 允许 "uuid" 带连字符（8-4-4-4-12）；也接受 32 位无连字符。
    unsigned char bytes[16] = {};
    int byte_index = 0;
    int nibble_index = 0;
    for (const char* p = text; *p != '\0'; ++p) {
        if (*p == '-') {
            continue;
        }
        unsigned nibble = 0;
        if (!hex_nibble(*p, nibble)) {
            return 0;
        }
        if (byte_index >= 16) {
            return 0;
        }
        if ((nibble_index & 1) == 0) {
            bytes[byte_index] = static_cast<unsigned char>(nibble << 4);
        } else {
            bytes[byte_index] = static_cast<unsigned char>(bytes[byte_index] | nibble);
            ++byte_index;
        }
        ++nibble_index;
    }
    if (byte_index != 16 || nibble_index != 32) {
        return 0;
    }
    std::memcpy(out, bytes, 16);
    return 1;
}

extern "C" void mc_bans_uuid_format(const uint8_t uuid[16], char out[37]) {
    static const char* kHex = "0123456789abcdef";
    if (out == nullptr) {
        return;
    }
    if (uuid == nullptr) {
        out[0] = '\0';
        return;
    }
    int o = 0;
    for (int i = 0; i < 16; ++i) {
        if (i == 4 || i == 6 || i == 8 || i == 10) {
            out[o++] = '-';
        }
        out[o++] = kHex[(uuid[i] >> 4) & 0xF];
        out[o++] = kHex[uuid[i] & 0xF];
    }
    out[o] = '\0';
}

extern "C" int mc_bans_parse_date_ms(const char* text, int64_t* out_ms) {
    if (text == nullptr || out_ms == nullptr) {
        return 0;
    }
    const std::string t = trim_copy(text);
    if (t.empty()) {
        return 0;
    }
    if (is_all_digits(t.c_str())) {
        *out_ms = std::strtoll(t.c_str(), nullptr, 10);
        return 1;
    }
    int64_t ms = 0;
    if (!parse_datetime_utc_ms(t.c_str(), ms)) {
        return 0;
    }
    *out_ms = ms;
    return 1;
}

extern "C" int mc_bans_format_date_ms(int64_t ms, char* out, size_t cap) {
    if (out == nullptr || cap == 0) {
        return 0;
    }
    const std::time_t t = static_cast<std::time_t>(ms / 1000);
    std::tm tm{};
#if defined(_WIN32)
    if (_localtime64_s(&tm, &t) != 0) {
        out[0] = '\0';
        return 0;
    }
#else
    if (localtime_r(&t, &tm) == nullptr) {
        out[0] = '\0';
        return 0;
    }
#endif
    char buf[64] = {};
    if (std::strftime(buf, sizeof(buf), "%Y-%m-%d %H:%M:%S %z", &tm) == 0) {
        out[0] = '\0';
        return 0;
    }
    const std::size_t n = std::strlen(buf);
    if (n + 1 > cap) {
        out[0] = '\0';
        return 0;
    }
    std::memcpy(out, buf, n + 1);
    return static_cast<int>(n);
}

extern "C" int mc_bans_configure(const char* server_dir, const char* level_name,
                                 const char* whitelist_path, int white_list_enabled) {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mutex);
    st.server_dir = (server_dir != nullptr) ? server_dir : "";
    st.level_name = (level_name != nullptr) ? level_name : "";
    st.whitelist_override = (whitelist_path != nullptr) ? whitelist_path : "";
    st.white_list_override = (white_list_enabled >= 0) ? white_list_enabled : -1;
    st.configured = true;
    std::unique_ptr<Snapshot> loaded;
    if (!load_locked(st, loaded)) {
        st.init_failed = true;
        st.initialized = true;
        return MC_BANS_ERR_JSON;
    }
    st.init_failed = false;
    publish_locked(st, std::move(loaded));
    st.initialized = true;
    set_error("");
    return MC_BANS_OK;
}

extern "C" int mc_bans_init(void) {
    return ensure_initialized() ? MC_BANS_OK : MC_BANS_ERR_JSON;
}

extern "C" int mc_bans_reload(void) {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mutex);
    std::unique_ptr<Snapshot> loaded;
    if (!load_locked(st, loaded)) {
        st.init_failed = true;
        return MC_BANS_ERR_JSON;
    }
    st.init_failed = false;
    publish_locked(st, std::move(loaded));
    st.initialized = true;
    set_error("");
    return MC_BANS_OK;
}

extern "C" void mc_bans_shutdown(void) {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mutex);
    st.snapshot.store(nullptr, std::memory_order_release);
    st.initialized = false;
    st.init_failed = false;
}

extern "C" const char* mc_bans_last_error(void) {
    return state().last_error;
}

extern "C" int mc_bans_login_check(const uint8_t uuid[16], const char* name,
                                   const char* ip, int64_t now_ms) {
    if (now_ms == 0) {
        now_ms = now_unix_ms();
    }
    // 初始化失败 = 数据源配置了但损坏：fail-closed（绝不放行）。
    if (!ensure_initialized()) {
        return MC_BANS_DENY_NO_DATA;
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap == nullptr) {
        return MC_BANS_DENY_NO_DATA;
    }
    if (uuid != nullptr && match_player_ban(*snap, uuid, name, now_ms) != nullptr) {
        return MC_BANS_DENY_PLAYER_BAN;
    }
    if (ip != nullptr && ip[0] != '\0') {
        const IpBan* ban = find_ip_ban(*snap, ip);
        if (ban != nullptr && !entry_expired(ban->expires_ms, now_ms)) {
            return MC_BANS_DENY_IP_BAN;
        }
    }
    if (snap->white_list_enabled && !snap->white_list_source_known) {
        return MC_BANS_DENY_NO_DATA;  // 白名单启用但文件缺失：全拒（vanilla 语义）
    }
    if (snap->white_list_enabled &&
        (uuid == nullptr || !find_whitelist(*snap, uuid, name))) {
        return MC_BANS_DENY_WHITELIST;
    }
    return MC_BANS_ALLOW;
}

extern "C" int mc_bans_describe_denial(int code, const uint8_t uuid[16],
                                       const char* name, const char* ip, char* out,
                                       size_t cap) {
    if (out == nullptr || cap == 0) {
        return 0;
    }
    out[0] = '\0';
    (void)ip;
    switch (code) {
        case MC_BANS_DENY_WHITELIST:
            return std::snprintf(out, cap, "You are not white-listed on this server!");
        case MC_BANS_DENY_IP_BAN:
            return std::snprintf(out, cap, "Your IP address is banned from this server!");
        case MC_BANS_DENY_NO_DATA:
            return std::snprintf(out, cap,
                                 "Server data source unavailable; login denied (fail-closed).");
        case MC_BANS_DENY_PLAYER_BAN: {
            const std::shared_ptr<const Snapshot> snap = snapshot_load();
            const PlayerBan* ban = nullptr;
            if (snap != nullptr) {
                const int64_t now_ms = now_unix_ms();
                ban = (uuid != nullptr) ? find_player_ban(*snap, uuid) : nullptr;
                if (ban == nullptr && name != nullptr && name[0] != '\0') {
                    ban = find_player_ban_by_name(*snap, name);
                }
                (void)now_ms;
            }
            const std::string reason =
                (ban != nullptr && !ban->reason.empty()) ? ban->reason : std::string("-");
            if (ban != nullptr && ban->expires_ms != 0) {
                char date[64] = {};
                if (mc_bans_format_date_ms(ban->expires_ms, date, sizeof(date)) > 0) {
                    return std::snprintf(
                        out, cap,
                        "You are banned from this server.\nReason: %s\nYour ban will be "
                        "removed on %s",
                        reason.c_str(), date);
                }
            }
            return std::snprintf(out, cap,
                                 "You are banned from this server.\nReason: %s\nYou are "
                                 "permanently banned.",
                                 reason.c_str());
        }
        default:
            return 0;
    }
}

extern "C" int mc_bans_is_player_banned(const uint8_t uuid[16], const char* name) {
    if (!ensure_initialized()) {
        return 1;  // fail-closed
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap == nullptr) {
        return 1;
    }
    return match_player_ban(*snap, uuid, name, now_unix_ms()) != nullptr ? 1 : 0;
}

extern "C" int mc_bans_is_ip_banned(const char* ip) {
    if (!ensure_initialized()) {
        return 1;
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap == nullptr) {
        return 1;
    }
    const IpBan* ban = find_ip_ban(*snap, ip);
    return (ban != nullptr && !entry_expired(ban->expires_ms, now_unix_ms())) ? 1 : 0;
}

extern "C" int mc_bans_whitelist_contains(const uint8_t uuid[16], const char* name) {
    if (!ensure_initialized()) {
        return 0;
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap == nullptr || uuid == nullptr) {
        return 0;
    }
    return find_whitelist(*snap, uuid, name) ? 1 : 0;
}

extern "C" int mc_bans_white_list_enabled(void) {
    if (!ensure_initialized()) {
        return 1;  // 配置损坏：按"已启用"处理（fail-closed）
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    return (snap != nullptr && snap->white_list_enabled) ? 1 : 0;
}

extern "C" int mc_bans_counts(int* out_players, int* out_ips, int* out_whitelist) {
    if (!ensure_initialized()) {
        if (out_players != nullptr) {
            *out_players = 0;
        }
        if (out_ips != nullptr) {
            *out_ips = 0;
        }
        if (out_whitelist != nullptr) {
            *out_whitelist = 0;
        }
        return MC_BANS_ERR_JSON;
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    const int64_t now_ms = now_unix_ms();
    int players = 0;
    int ips = 0;
    if (snap != nullptr) {
        for (const PlayerBan& ban : snap->players) {
            if (!entry_expired(ban.expires_ms, now_ms)) {
                ++players;
            }
        }
        for (const IpBan& ban : snap->ips) {
            if (!entry_expired(ban.expires_ms, now_ms)) {
                ++ips;
            }
        }
    }
    if (out_players != nullptr) {
        *out_players = players;
    }
    if (out_ips != nullptr) {
        *out_ips = ips;
    }
    if (out_whitelist != nullptr) {
        *out_whitelist = snap != nullptr ? static_cast<int>(snap->whitelist.size()) : 0;
    }
    return MC_BANS_OK;
}

namespace {

void fill_entry(const PlayerBan& ban, int64_t now_ms, mc_bans_entry& out) {
    std::memset(&out, 0, sizeof(out));
    copy_cstr(out.uuid, sizeof(out.uuid), ban.uuid);
    copy_cstr(out.name, sizeof(out.name), ban.name);
    copy_cstr(out.source, sizeof(out.source), ban.source);
    copy_cstr(out.reason, sizeof(out.reason), ban.reason);
    out.created_ms = ban.created_ms;
    out.expires_ms = ban.expires_ms;
    out.expired = entry_expired(ban.expires_ms, now_ms) ? 1 : 0;
}

void fill_entry(const IpBan& ban, int64_t now_ms, mc_bans_entry& out) {
    std::memset(&out, 0, sizeof(out));
    copy_cstr(out.ip, sizeof(out.ip), ban.text);
    copy_cstr(out.source, sizeof(out.source), ban.source);
    copy_cstr(out.reason, sizeof(out.reason), ban.reason);
    out.created_ms = ban.created_ms;
    out.expires_ms = ban.expires_ms;
    out.expired = entry_expired(ban.expires_ms, now_ms) ? 1 : 0;
}

}  // namespace

extern "C" int mc_bans_list_players(mc_bans_entry* out, int cap) {
    if (!ensure_initialized()) {
        return MC_BANS_ERR_JSON;
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap == nullptr) {
        return 0;
    }
    const int64_t now_ms = now_unix_ms();
    int count = 0;
    for (const PlayerBan& ban : snap->players) {
        if (entry_expired(ban.expires_ms, now_ms)) {
            continue;
        }
        if (out != nullptr && count < cap) {
            fill_entry(ban, now_ms, out[count]);
        }
        ++count;
    }
    return count;
}

extern "C" int mc_bans_list_ips(mc_bans_entry* out, int cap) {
    if (!ensure_initialized()) {
        return MC_BANS_ERR_JSON;
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap == nullptr) {
        return 0;
    }
    const int64_t now_ms = now_unix_ms();
    int count = 0;
    for (const IpBan& ban : snap->ips) {
        if (entry_expired(ban.expires_ms, now_ms)) {
            continue;
        }
        if (out != nullptr && count < cap) {
            fill_entry(ban, now_ms, out[count]);
        }
        ++count;
    }
    return count;
}

extern "C" int mc_bans_list_whitelist(mc_bans_entry* out, int cap) {
    if (!ensure_initialized()) {
        return MC_BANS_ERR_JSON;
    }
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap == nullptr) {
        return 0;
    }
    int count = 0;
    for (const WhitelistEntry& entry : snap->whitelist) {
        if (out != nullptr && count < cap) {
            std::memset(&out[count], 0, sizeof(mc_bans_entry));
            copy_cstr(out[count].uuid, sizeof(out[count].uuid), entry.uuid);
            copy_cstr(out[count].name, sizeof(out[count].name), entry.name);
        }
        ++count;
    }
    return count;
}

extern "C" int mc_bans_add_player_full(const char* uuid, const char* name,
                                        const char* source, const char* reason,
                                        int64_t created_ms, int64_t expires_ms) {
    if (uuid == nullptr) {
        set_error("uuid 为空");
        return MC_BANS_ERR_ARG;
    }
    const std::string canonical = canonicalize_uuid_text(uuid);
    if (canonical.empty()) {
        set_errorf("uuid 非法: %s", uuid);
        return MC_BANS_ERR_ARG;
    }
    const std::string name_text = (name != nullptr) ? name : "";
    const std::string source_text = (source != nullptr) ? source : "Console";
    const std::string reason_text = (reason != nullptr) ? reason : "Banned by an operator.";
    return mutate([&](Snapshot& snap) {
        const int64_t created = created_ms > 0 ? created_ms : now_unix_ms();
        for (PlayerBan& ban : snap.players) {
            if (lower_ascii(ban.uuid) == canonical) {
                ban.name = name_text;
                ban.source = source_text;
                ban.reason = reason_text;
                ban.created_ms = created;
                ban.expires_ms = expires_ms;
                return MC_BANS_OK;
            }
        }
        if (snap.players.size() >= static_cast<std::size_t>(MC_BANS_MAX_PLAYERS)) {
            set_error("玩家封禁条目超上限");
            return MC_BANS_ERR_CAPACITY;
        }
        PlayerBan ban;
        ban.uuid = canonical;
        ban.name = name_text;
        ban.source = source_text;
        ban.reason = reason_text;
        ban.created_ms = created;
        ban.expires_ms = expires_ms;
        snap.players.push_back(std::move(ban));
        return MC_BANS_OK;
    });
}

extern "C" int mc_bans_remove_player(const char* uuid) {
    if (uuid == nullptr) {
        set_error("uuid 为空");
        return MC_BANS_ERR_ARG;
    }
    const std::string canonical = canonicalize_uuid_text(uuid);
    if (canonical.empty()) {
        set_errorf("uuid 非法: %s", uuid);
        return MC_BANS_ERR_ARG;
    }
    return mutate([&](Snapshot& snap) {
        const auto it = std::remove_if(snap.players.begin(), snap.players.end(),
                                       [&](const PlayerBan& ban) {
                                           return lower_ascii(ban.uuid) == canonical;
                                       });
        if (it == snap.players.end()) {
            set_error("该玩家不在封禁列表中");
            return MC_BANS_ERR_STATE;
        }
        snap.players.erase(it, snap.players.end());
        return MC_BANS_OK;
    });
}

extern "C" int mc_bans_add_player(const char* uuid, const char* name,
                                  const char* source, const char* reason,
                                  int64_t expires_ms) {
    return mc_bans_add_player_full(uuid, name, source, reason, 0, expires_ms);
}

extern "C" int mc_bans_add_ip_full(const char* ip, const char* source, const char* reason,
                                   int64_t created_ms, int64_t expires_ms) {
    if (ip == nullptr) {
        set_error("ip 为空");
        return MC_BANS_ERR_ARG;
    }
    const std::string normalized = normalize_ip(ip);
    if (normalized.empty()) {
        set_errorf("ip 非法: %s", ip);
        return MC_BANS_ERR_ARG;
    }
    const std::string source_text = (source != nullptr) ? source : "Console";
    const std::string reason_text = (reason != nullptr) ? reason : "Banned by an operator.";
    return mutate([&](Snapshot& snap) {
        const int64_t created = created_ms > 0 ? created_ms : now_unix_ms();
        for (IpBan& ban : snap.ips) {
            if (ban.text == normalized) {
                ban.source = source_text;
                ban.reason = reason_text;
                ban.created_ms = created;
                ban.expires_ms = expires_ms;
                return MC_BANS_OK;
            }
        }
        if (snap.ips.size() >= static_cast<std::size_t>(MC_BANS_MAX_IPS)) {
            set_error("IP 封禁条目超上限");
            return MC_BANS_ERR_CAPACITY;
        }
        IpBan ban;
        ban.text = normalized;
        unsigned char raw[16] = {};
        if (::inet_pton(AF_INET, normalized.c_str(), raw) == 1) {
            std::memcpy(ban.key, raw, 4);
            ban.family = 4;
        } else if (::inet_pton(AF_INET6, normalized.c_str(), raw) == 1) {
            std::memcpy(ban.key, raw, 16);
            ban.family = 6;
        }
        ban.source = source_text;
        ban.reason = reason_text;
        ban.created_ms = created;
        ban.expires_ms = expires_ms;
        snap.ips.push_back(std::move(ban));
        return MC_BANS_OK;
    });
}

extern "C" int mc_bans_add_ip(const char* ip, const char* source, const char* reason,
                              int64_t expires_ms) {
    return mc_bans_add_ip_full(ip, source, reason, 0, expires_ms);
}

extern "C" int mc_bans_remove_ip(const char* ip) {
    if (ip == nullptr) {
        set_error("ip 为空");
        return MC_BANS_ERR_ARG;
    }
    const std::string normalized = normalize_ip(ip);
    if (normalized.empty()) {
        set_errorf("ip 非法: %s", ip);
        return MC_BANS_ERR_ARG;
    }
    return mutate([&](Snapshot& snap) {
        const auto it = std::remove_if(snap.ips.begin(), snap.ips.end(),
                                       [&](const IpBan& ban) {
                                           return ban.text == normalized;
                                       });
        if (it == snap.ips.end()) {
            set_error("该 IP 不在封禁列表中");
            return MC_BANS_ERR_STATE;
        }
        snap.ips.erase(it, snap.ips.end());
        return MC_BANS_OK;
    });
}

extern "C" int mc_bans_whitelist_add(const char* uuid, const char* name) {
    if (uuid == nullptr) {
        set_error("uuid 为空");
        return MC_BANS_ERR_ARG;
    }
    const std::string canonical = canonicalize_uuid_text(uuid);
    if (canonical.empty()) {
        set_errorf("uuid 非法: %s", uuid);
        return MC_BANS_ERR_ARG;
    }
    const std::string name_text = (name != nullptr) ? name : "";
    return mutate([&](Snapshot& snap) {
        for (WhitelistEntry& entry : snap.whitelist) {
            if (entry.uuid == canonical) {
                entry.name = name_text;
                return MC_BANS_OK;
            }
        }
        if (snap.whitelist.size() >= static_cast<std::size_t>(MC_BANS_MAX_WHITELIST)) {
            set_error("白名单条目超上限");
            return MC_BANS_ERR_CAPACITY;
        }
        WhitelistEntry entry;
        entry.uuid = canonical;
        entry.name = name_text;
        snap.whitelist.push_back(std::move(entry));
        return MC_BANS_OK;
    });
}

extern "C" int mc_bans_whitelist_remove(const char* uuid) {
    if (uuid == nullptr) {
        set_error("uuid 为空");
        return MC_BANS_ERR_ARG;
    }
    const std::string canonical = canonicalize_uuid_text(uuid);
    if (canonical.empty()) {
        set_errorf("uuid 非法: %s", uuid);
        return MC_BANS_ERR_ARG;
    }
    return mutate([&](Snapshot& snap) {
        const auto it =
            std::remove_if(snap.whitelist.begin(), snap.whitelist.end(),
                           [&](const WhitelistEntry& entry) {
                               return entry.uuid == canonical;
                           });
        if (it == snap.whitelist.end()) {
            set_error("该玩家不在白名单中");
            return MC_BANS_ERR_STATE;
        }
        snap.whitelist.erase(it, snap.whitelist.end());
        return MC_BANS_OK;
    });
}

extern "C" int mc_bans_set_white_list(int enabled) {
    State& st = state();
    {
        std::lock_guard<std::mutex> lock(st.mutex);
        st.white_list_override = (enabled != 0) ? 1 : 0;
    }
    return mc_bans_reload();
}

extern "C" int mc_bans_save_all(void) {
    State& st = state();
    std::lock_guard<std::mutex> lock(st.mutex);
    int clone_rc = MC_BANS_OK;
    std::unique_ptr<Snapshot> next = clone_current_locked(st, clone_rc);
    if (next == nullptr) {
        return clone_rc;
    }
    next->build_indexes();
    const int rc = save_snapshot_files(*next);
    if (rc == MC_BANS_OK) {
        publish_locked(st, std::move(next));
        set_error("");
    }
    return rc;
}

extern "C" void mc_bans_paths(char* players_out, size_t players_cap, char* ips_out,
                              size_t ips_cap, char* whitelist_out,
                              size_t whitelist_cap) {
    const std::shared_ptr<const Snapshot> snap = snapshot_load();
    if (snap != nullptr) {
        if (players_out != nullptr && players_cap != 0) {
            copy_cstr(players_out, players_cap, snap->players_path);
        }
        if (ips_out != nullptr && ips_cap != 0) {
            copy_cstr(ips_out, ips_cap, snap->ips_path);
        }
        if (whitelist_out != nullptr && whitelist_cap != 0) {
            copy_cstr(whitelist_out, whitelist_cap, snap->whitelist_path);
        }
        return;
    }
    if (players_out != nullptr && players_cap != 0) {
        players_out[0] = '\0';
    }
    if (ips_out != nullptr && ips_cap != 0) {
        ips_out[0] = '\0';
    }
    if (whitelist_out != nullptr && whitelist_cap != 0) {
        whitelist_out[0] = '\0';
    }
}
