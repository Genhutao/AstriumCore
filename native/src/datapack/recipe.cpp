// ============================================================================
//  datapack / 配方解析实现（流式扫描，无 DOM）
//  见 recipe.h 顶部说明。路径解析只做字符串判断；内容解析用**流式 JSON 扫描器**
//  （不建节点树、不为每个节点分配 std::string/vector）——1470 条原版配方的装载
//  在宿主启动期，DOM 解析实测 ~120 ms；流式扫描把同一批数据降到毫秒级。
//  任何格式不符的配方静默跳过，不影响其它配方。
// ============================================================================
#include "recipe.h"
#include "recipe_details.h"

#include <charconv>
#include <cmath>
#include <limits>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>

namespace {

constexpr size_t kItemCap = MC_DP_RECIPE_ITEM_MAX;
constexpr size_t kTypeCap = MC_DP_RECIPE_TYPE_MAX;

void copy_truncated(char* dst, size_t dst_cap, const char* src) {
    if (!dst || dst_cap == 0) return;
    const size_t len = src ? std::strlen(src) : 0;
    size_t n = len;
    if (n > dst_cap - 1u) n = dst_cap - 1u;
    if (n != 0) std::memcpy(dst, src, n);
    dst[n] = '\0';
}

bool ends_with(const std::string& text, const char* suffix) {
    const size_t n = std::strlen(suffix);
    return text.size() >= n && text.compare(text.size() - n, n, suffix) == 0;
}

// type 允许带或不带 "minecraft:" 前缀。
bool type_is(const char* type, const char* base) {
    if (!type || !base) return false;
    const char* name = std::strrchr(type, ':');
    name = name ? name + 1 : type;
    return std::strcmp(name, base) == 0;
}

// crafting_special_* / crafting_decorated_pot：无 ingredients/result 的特殊配方。
bool type_is_special(const char* type) {
    if (!type) return false;
    const char* name = std::strrchr(type, ':');
    name = name ? name + 1 : type;
    if (std::strcmp(name, "crafting_decorated_pot") == 0) return true;
    return std::strncmp(name, "crafting_special_", std::strlen("crafting_special_")) == 0;
}

// data/<ns>/recipe(s)/<path>.json -> id = "<ns>:<path>"
bool parse_recipe_path(const std::string& relative, std::string& id) {
    if (relative.rfind("data/", 0) != 0) return false;
    const size_t ns_end = relative.find('/', 5);
    if (ns_end == std::string::npos || ns_end == 5) return false;
    const std::string ns = relative.substr(5, ns_end - 5);
    const std::string rest = relative.substr(ns_end + 1);
    size_t prefix = 0;
    if (rest.rfind("recipe/", 0) == 0) {
        prefix = std::strlen("recipe/");
    } else if (rest.rfind("recipes/", 0) == 0) {
        prefix = std::strlen("recipes/");
    } else {
        return false;
    }
    std::string path = rest.substr(prefix);
    if (!ends_with(path, ".json")) return false;
    path.resize(path.size() - std::strlen(".json"));
    if (path.empty() || ns.empty()) return false;
    id = ns + ":" + path;
    return true;
}

// ---------------------------------------------------------------- 字符辅助

bool is_digit(unsigned char c) { return c >= '0' && c <= '9'; }

bool is_hex(unsigned char c) {
    return is_digit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
}

unsigned hex_value(unsigned char c) {
    if (is_digit(c)) return static_cast<unsigned>(c - '0');
    if (c >= 'a' && c <= 'f') return static_cast<unsigned>(c - 'a') + 10u;
    return static_cast<unsigned>(c - 'A') + 10u;
}

bool is_space(unsigned char c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r';
}

// 把 Unicode 码点按 UTF-8 追加到定长缓冲区（超长截断；out_len 记录逻辑长度）。
void append_utf8(unsigned cp, char* out, size_t cap, size_t& out_len) {
    unsigned char bytes[4];
    size_t count = 0;
    if (cp <= 0x7Fu) {
        bytes[count++] = static_cast<unsigned char>(cp);
    } else if (cp <= 0x7FFu) {
        bytes[count++] = static_cast<unsigned char>(0xC0u | (cp >> 6));
        bytes[count++] = static_cast<unsigned char>(0x80u | (cp & 0x3Fu));
    } else if (cp <= 0xFFFFu) {
        bytes[count++] = static_cast<unsigned char>(0xE0u | (cp >> 12));
        bytes[count++] = static_cast<unsigned char>(0x80u | ((cp >> 6) & 0x3Fu));
        bytes[count++] = static_cast<unsigned char>(0x80u | (cp & 0x3Fu));
    } else {
        bytes[count++] = static_cast<unsigned char>(0xF0u | (cp >> 18));
        bytes[count++] = static_cast<unsigned char>(0x80u | ((cp >> 12) & 0x3Fu));
        bytes[count++] = static_cast<unsigned char>(0x80u | ((cp >> 6) & 0x3Fu));
        bytes[count++] = static_cast<unsigned char>(0x80u | (cp & 0x3Fu));
    }
    if (out && cap != 0) {
        for (size_t i = 0; i < count; ++i) {
            if (out_len + i + 1u < cap) {
                out[out_len + i] = static_cast<char>(bytes[i]);
            }
        }
    }
    out_len += count;
}

// ---------------------------------------------------------------- 流式 JSON 扫描器

class Scanner {
public:
    Scanner(const unsigned char* data, size_t size) : data_(data), size_(size) {}

    bool ok() const { return ok_; }
    void fail() { ok_ = false; }
    bool at_end() const { return pos_ >= size_; }

    void skip_ws() {
        while (pos_ < size_ && is_space(data_[pos_])) ++pos_;
    }

    // 跳过空白后判断下一个字符（不移动游标）。
    bool peek_is(unsigned char c) {
        skip_ws();
        return pos_ < size_ && data_[pos_] == c;
    }

    bool consume(unsigned char c) {
        skip_ws();
        if (pos_ < size_ && data_[pos_] == c) {
            ++pos_;
            return true;
        }
        fail();
        return false;
    }

    // 读 JSON 字符串到定长缓冲区（out 可为 nullptr 且 cap=0：只扫描不保存）。
    bool read_string(char* out, size_t cap) {
        if (out && cap != 0) out[0] = '\0';
        if (!consume('"')) return false;
        size_t out_len = 0;
        while (pos_ < size_) {
            const unsigned char c = data_[pos_];
            if (c == '"') {
                ++pos_;
                if (out && cap != 0) {
                    const size_t term = (out_len < cap) ? out_len : cap - 1u;
                    out[term] = '\0';
                }
                return true;
            }
            if (c == '\\') {
                ++pos_;
                if (pos_ >= size_) break;
                const unsigned char esc = data_[pos_];
                ++pos_;
                unsigned cp = 0;
                switch (esc) {
                    case '"': cp = '"'; break;
                    case '\\': cp = '\\'; break;
                    case '/': cp = '/'; break;
                    case 'b': cp = '\b'; break;
                    case 'f': cp = '\f'; break;
                    case 'n': cp = '\n'; break;
                    case 'r': cp = '\r'; break;
                    case 't': cp = '\t'; break;
                    case 'u': {
                        unsigned value = 0;
                        if (!read_hex4(value)) return false;
                        cp = value;
                        if (cp >= 0xD800u && cp <= 0xDBFFu) {
                            // 代理对：只有紧跟合法的 "\uDC00..\uDFFF" 才合并；
                            // 否则按单个码点保留（不消费后续字节）。
                            if (pos_ + 1u < size_ && data_[pos_] == '\\' &&
                                data_[pos_ + 1u] == 'u' && pos_ + 6u <= size_) {
                                unsigned low = 0;
                                bool hex_ok = true;
                                for (size_t i = 0; i < 4u; ++i) {
                                    const unsigned char hc = data_[pos_ + 2u + i];
                                    if (!is_hex(hc)) {
                                        hex_ok = false;
                                        break;
                                    }
                                    low = (low << 4) | hex_value(hc);
                                }
                                if (hex_ok && low >= 0xDC00u && low <= 0xDFFFu) {
                                    cp = 0x10000u + ((cp - 0xD800u) << 10) + (low - 0xDC00u);
                                    pos_ += 6u;
                                }
                            }
                        }
                        break;
                    }
                    default:
                        fail();
                        return false;
                }
                append_utf8(cp, out, cap, out_len);
                continue;
            }
            if (c < 0x20u) {
                fail();
                return false;
            }
            if (out && cap != 0) {
                if (out_len + 1u < cap) out[out_len] = static_cast<char>(c);
            }
            ++out_len;
            ++pos_;
        }
        fail();
        return false;
    }

    // 递归跳过任意 JSON 值（深度上限 64，防恶意嵌套爆栈）。
    bool skip_value(int depth) {
        if (depth > 64) {
            fail();
            return false;
        }
        skip_ws();
        if (pos_ >= size_) {
            fail();
            return false;
        }
        const unsigned char c = data_[pos_];
        if (c == '"') return read_string(nullptr, 0);
        if (c == '{') {
            ++pos_;
            skip_ws();
            if (pos_ < size_ && data_[pos_] == '}') {
                ++pos_;
                return true;
            }
            while (true) {
                if (!read_string(nullptr, 0)) return false;
                if (!consume(':')) return false;
                if (!skip_value(depth + 1)) return false;
                skip_ws();
                if (pos_ >= size_) {
                    fail();
                    return false;
                }
                if (data_[pos_] == ',') {
                    ++pos_;
                    continue;
                }
                if (data_[pos_] == '}') {
                    ++pos_;
                    return true;
                }
                fail();
                return false;
            }
        }
        if (c == '[') {
            ++pos_;
            skip_ws();
            if (pos_ < size_ && data_[pos_] == ']') {
                ++pos_;
                return true;
            }
            while (true) {
                if (!skip_value(depth + 1)) return false;
                skip_ws();
                if (pos_ >= size_) {
                    fail();
                    return false;
                }
                if (data_[pos_] == ',') {
                    ++pos_;
                    continue;
                }
                if (data_[pos_] == ']') {
                    ++pos_;
                    return true;
                }
                fail();
                return false;
            }
        }
        const size_t begin = pos_;
        while (pos_ < size_ && !is_space(data_[pos_]) && data_[pos_] != ',' &&
               data_[pos_] != '}' && data_[pos_] != ']' && data_[pos_] != ':') {
            ++pos_;
        }
        if (pos_ == begin) {
            fail();
            return false;
        }
        return true;
    }

    // 读 JSON 数字（语法校验 + from_chars；失败返回 false 并置 ok=false）。
    bool read_number(double& value) {
        skip_ws();
        if (pos_ >= size_) {
            fail();
            return false;
        }
        const size_t start = pos_;
        if (data_[pos_] == '-') ++pos_;
        if (pos_ >= size_ || !is_digit(data_[pos_])) {
            fail();
            pos_ = start;
            return false;
        }
        while (pos_ < size_ && is_digit(data_[pos_])) ++pos_;
        if (pos_ < size_ && data_[pos_] == '.') {
            ++pos_;
            if (pos_ >= size_ || !is_digit(data_[pos_])) {
                fail();
                return false;
            }
            while (pos_ < size_ && is_digit(data_[pos_])) ++pos_;
        }
        if (pos_ < size_ && (data_[pos_] == 'e' || data_[pos_] == 'E')) {
            ++pos_;
            if (pos_ < size_ && (data_[pos_] == '+' || data_[pos_] == '-')) ++pos_;
            if (pos_ >= size_ || !is_digit(data_[pos_])) {
                fail();
                return false;
            }
            while (pos_ < size_ && is_digit(data_[pos_])) ++pos_;
        }
        const auto result = std::from_chars(
            reinterpret_cast<const char*>(data_) + start,
            reinterpret_cast<const char*>(data_) + pos_, value);
        if (result.ec != std::errc() ||
            result.ptr != reinterpret_cast<const char*>(data_) + pos_) {
            fail();
            pos_ = start;
            return false;
        }
        return true;
    }

    // 读无符号 32 位计数（小数/越界失败；与旧 DOM 解析一致：0..4294967295）。
    bool read_count(uint32_t& value) {
        double number = 0.0;
        if (!read_number(number)) return false;
        if (number < 0.0 || number > 4294967295.0) {
            fail();
            return false;
        }
        value = static_cast<uint32_t>(number);
        return true;
    }

private:
    bool read_hex4(unsigned& value) {
        if (pos_ >= size_ || size_ - pos_ < 4u) {
            fail();
            return false;
        }
        unsigned v = 0;
        for (size_t i = 0; i < 4u; ++i) {
            const unsigned char c = data_[pos_ + i];
            if (!is_hex(c)) {
                fail();
                return false;
            }
            v = (v << 4) | hex_value(c);
        }
        pos_ += 4u;
        value = v;
        return true;
    }

public:
    const unsigned char* current() const noexcept { return data_ + pos_; }
private:
    const unsigned char* data_;
    size_t size_;
    size_t pos_ = 0;
    bool ok_ = true;
};

// ---------------------------------------------------------------- 配方字段

// 顶层 JSON 中与配方构建相关的最小字段集（键顺序无关；其余字段扫描后丢弃）。
struct RecipeFields {
    mc::recipes::Details* details = nullptr;
    std::array<mc::recipes::Choices, 32> symbols;
    char type[kTypeCap] = {};
    char pattern[3][8] = {};
    int pattern_rows = 0;
    char key_symbol[32] = {};
    char key_value[32][kItemCap] = {};
    int key_count = 0;
    char ingredients[9][kItemCap] = {};
    int ingredients_len = 0;
    char single_item[kItemCap] = {};
    bool has_single = false;
    char template_item[kItemCap] = {};
    bool has_template = false;
    // smithing_trim: the single trim-pattern registry id ("minecraft:bolt").
    char trim_pattern[kItemCap] = {};
    bool has_trim_pattern = false;
    char base_item[kItemCap] = {};
    bool has_base = false;
    char addition_item[kItemCap] = {};
    bool has_addition = false;
    mc::recipes::Choices input_choices, material_choices;
    char input_item[kItemCap] = {};
    bool has_input = false;
    char material_item[kItemCap] = {};
    bool has_material = false;
    char result_item[kItemCap] = {};
    uint32_t result_count = 0;
    bool has_result = false;
};

bool parse_ingredient(Scanner& scanner, char* out, size_t cap, int depth,
                      mc::recipes::Choices* choices = nullptr);

// 解析数组/对象/字符串形式的原料，统一成 "ns:path" 或 "#ns:tag"（多候选取第一个）。
bool parse_ingredient(Scanner& scanner, char* out, size_t cap, int depth,
                      mc::recipes::Choices* choices) {
    if (depth > 8) return false;
    if (out && cap != 0) out[0] = '\0';
    if (scanner.peek_is('"')) {
        return scanner.read_string(out, cap) && (out == nullptr || cap == 0 || out[0] != '\0');
    }
    if (scanner.peek_is('{')) {
        if (!scanner.consume('{')) return false;
        bool resolved = false;
        scanner.skip_ws();
        if (scanner.peek_is('}')) {
            scanner.consume('}');
            return false;
        }
        while (true) {
            char key[32] = {};
            if (!scanner.read_string(key, sizeof(key))) return false;
            if (!scanner.consume(':')) return false;
            if (std::strcmp(key, "item") == 0 || std::strcmp(key, "id") == 0) {
                char value[kItemCap] = {};
                if (!scanner.read_string(value, sizeof(value))) return false;
                if (!resolved && value[0] != '\0') {
                    copy_truncated(out, cap, value);
                    resolved = true;
                }
            } else if (std::strcmp(key, "tag") == 0) {
                char value[kItemCap] = {};
                if (!scanner.read_string(value, sizeof(value))) return false;
                if (!resolved && value[0] != '\0') {
                    char tagged[kItemCap + 2] = {};
                    std::snprintf(tagged, sizeof(tagged), "#%s", value);
                    copy_truncated(out, cap, tagged);
                    resolved = true;
                }
            } else if (!scanner.skip_value(depth + 1)) {
                return false;
            }
            scanner.skip_ws();
            if (scanner.peek_is(',')) {
                if (!scanner.consume(',')) return false;
                continue;
            }
            if (scanner.peek_is('}')) {
                if (!scanner.consume('}')) return false;
                break;
            }
            scanner.fail();
            return false;
        }
        return resolved;
    }
    if (scanner.peek_is('[')) {
        if (!scanner.consume('[')) return false;
        char first[kItemCap] = {};
        bool has_first = false;
        scanner.skip_ws();
        if (scanner.peek_is(']')) {
            if (!scanner.consume(']')) return false;
        } else {
            while (true) {
                char candidate[kItemCap] = {};
                const auto before = choices ? choices->size() : 0;
                const bool resolved = parse_ingredient(scanner, candidate, sizeof(candidate),
                                                       depth + 1, choices);
                if (!scanner.ok()) return false;
                if (resolved && choices && before == choices->size()) {
                    if (before >= 4096) {
                        scanner.fail();
                        return false;
                    }
                    choices->emplace_back(candidate);
                }
                if (!has_first && resolved) {
                    copy_truncated(first, sizeof(first), candidate);
                    has_first = true;
                }
                scanner.skip_ws();
                if (scanner.peek_is(',')) {
                    if (!scanner.consume(',')) return false;
                    continue;
                }
                if (scanner.peek_is(']')) {
                    if (!scanner.consume(']')) return false;
                    break;
                }
                scanner.fail();
                return false;
            }
        }
        if (!has_first) return false;
        copy_truncated(out, cap, first);
        return true;
    }
    return false;
}

// result：{"id"/"item": "...", "count": N} 或直接字符串（默认 count=1）。
bool parse_result(Scanner& scanner, char* out, size_t cap, uint32_t& count, bool& has_result,
                  mc::recipes::Details* details) {
    if (out && cap != 0) out[0] = '\0';
    count = 1;
    has_result = false;
    if (scanner.peek_is('"')) {
        if (!scanner.read_string(out, cap)) return false;
        has_result = (out != nullptr && cap != 0 && out[0] != '\0');
        return has_result;
    }
    if (!scanner.peek_is('{')) return false;
    if (!scanner.consume('{')) return false;
    bool got_id = false;
    scanner.skip_ws();
    if (scanner.peek_is('}')) {
        scanner.consume('}');
        return false;
    }
    while (true) {
        char key[32] = {};
        if (!scanner.read_string(key, sizeof(key))) return false;
        if (!scanner.consume(':')) return false;
        if (std::strcmp(key, "item") == 0 || std::strcmp(key, "id") == 0) {
            char value[kItemCap] = {};
            if (!scanner.read_string(value, sizeof(value))) return false;
            if (value[0] != '\0') {
                copy_truncated(out, cap, value);
                got_id = true;
            }
        } else if (std::strcmp(key, "count") == 0) {
            uint32_t value = 1;
            if (!scanner.read_count(value)) return false;
            count = value;
        } else if (details && std::strcmp(key, "components") == 0) {
            scanner.skip_ws();
            const auto* first = scanner.current();
            if (!scanner.peek_is('{') || !scanner.skip_value(1)) return false;
            const auto bytes = scanner.current() - first;
            if (bytes > 65536) return false;
            details->components.assign(reinterpret_cast<const char*>(first), static_cast<size_t>(bytes));
        } else if (!scanner.skip_value(1)) {
            return false;
        }
        scanner.skip_ws();
        if (scanner.peek_is(',')) {
            if (!scanner.consume(',')) return false;
            continue;
        }
        if (scanner.peek_is('}')) {
            if (!scanner.consume('}')) return false;
            break;
        }
        scanner.fail();
        return false;
    }
    has_result = got_id;
    return got_id;
}

bool parse_pattern(Scanner& scanner, RecipeFields& fields) {
    if (!scanner.consume('[')) return false;
    fields.pattern_rows = 0;
    scanner.skip_ws();
    if (scanner.peek_is(']')) return scanner.consume(']');
    while (true) {
        if (fields.pattern_rows >= 3) {
            scanner.fail();
            return false;
        }
        char row[8] = {};
        if (!scanner.read_string(row, sizeof(row))) return false;
        copy_truncated(fields.pattern[fields.pattern_rows], sizeof(fields.pattern[0]), row);
        ++fields.pattern_rows;
        scanner.skip_ws();
        if (scanner.peek_is(',')) {
            if (!scanner.consume(',')) return false;
            continue;
        }
        if (scanner.peek_is(']')) return scanner.consume(']');
        scanner.fail();
        return false;
    }
}

bool parse_key_map(Scanner& scanner, RecipeFields& fields) {
    if (!scanner.consume('{')) return false;
    fields.key_count = 0;
    scanner.skip_ws();
    if (scanner.peek_is('}')) return scanner.consume('}');
    while (true) {
        if (fields.key_count >= 32) {
            scanner.fail();
            return false;
        }
        char symbol[8] = {};
        if (!scanner.read_string(symbol, sizeof(symbol))) return false;
        if (!scanner.consume(':')) return false;
        char value[kItemCap] = {};
        const bool resolved = parse_ingredient(scanner, value, sizeof(value), 1,
            fields.details ? &fields.symbols[fields.key_count] : nullptr);
        if (!scanner.ok()) return false;
        fields.key_symbol[fields.key_count] = (symbol[0] != '\0') ? symbol[0] : '?';
        copy_truncated(fields.key_value[fields.key_count], kItemCap, resolved ? value : "");
        ++fields.key_count;
        scanner.skip_ws();
        if (scanner.peek_is(',')) {
            if (!scanner.consume(',')) return false;
            continue;
        }
        if (scanner.peek_is('}')) return scanner.consume('}');
        scanner.fail();
        return false;
    }
}

bool parse_ingredients_array(Scanner& scanner, RecipeFields& fields) {
    if (!scanner.consume('[')) return false;
    fields.ingredients_len = 0;
    scanner.skip_ws();
    if (scanner.peek_is(']')) return scanner.consume(']');
    while (true) {
        if (fields.ingredients_len >= 9) {
            scanner.fail();
            return false;
        }
        char value[kItemCap] = {};
        const bool resolved = parse_ingredient(scanner, value, sizeof(value), 1,
            fields.details ? &fields.details->choices[fields.ingredients_len] : nullptr);
        if (!scanner.ok()) return false;
        copy_truncated(fields.ingredients[fields.ingredients_len], kItemCap,
                       resolved ? value : "");
        ++fields.ingredients_len;
        scanner.skip_ws();
        if (scanner.peek_is(',')) {
            if (!scanner.consume(',')) return false;
            continue;
        }
        if (scanner.peek_is(']')) return scanner.consume(']');
        scanner.fail();
        return false;
    }
}

// 顶层对象：只解析与配方构建相关的键，未知键整体跳过。
bool parse_fields(Scanner& scanner, RecipeFields& fields) {
    if (!scanner.consume('{')) return false;
    scanner.skip_ws();
    if (scanner.peek_is('}')) return scanner.consume('}');
    while (true) {
        char key[64] = {};
        if (!scanner.read_string(key, sizeof(key))) return false;
        if (!scanner.consume(':')) return false;
        if (std::strcmp(key, "type") == 0) {
            if (!scanner.read_string(fields.type, sizeof(fields.type))) return false;
        } else if (std::strcmp(key, "pattern") == 0) {
            // shaped 的 pattern 是字符串数组；smithing_trim 的 pattern 是单个
            // trim pattern 注册表 id（"minecraft:bolt"），smithing 索引需要它。
            if (scanner.peek_is('[')) {
                if (!parse_pattern(scanner, fields)) return false;
            } else {
                if (!scanner.read_string(fields.trim_pattern, sizeof(fields.trim_pattern))) {
                    return false;
                }
                fields.has_trim_pattern = true;
            }
        } else if (std::strcmp(key, "key") == 0) {
            if (!parse_key_map(scanner, fields)) return false;
        } else if (std::strcmp(key, "ingredients") == 0) {
            if (!parse_ingredients_array(scanner, fields)) return false;
        } else if (std::strcmp(key, "ingredient") == 0) {
            if (!parse_ingredient(scanner, fields.single_item, kItemCap, 1,
                    fields.details ? &fields.details->choices[0] : nullptr)) return false;
            fields.has_single = true;
        } else if (fields.details && scanner.peek_is('"') &&
                   (std::strcmp(key, "group") == 0 || std::strcmp(key, "category") == 0)) {
            char value[1024]{};
            if (!scanner.read_string(value, sizeof(value))) return false;
            (key[0] == 'g' ? fields.details->group : fields.details->category) = value;
        } else if (std::strcmp(key, "cookingtime") == 0) {
            double ticks;
            if (!scanner.read_number(ticks) || ticks < 1 || ticks > INT16_MAX || std::trunc(ticks) != ticks)
                return false;
            if (fields.details) fields.details->cooking_time = static_cast<int>(ticks);
        } else if (std::strcmp(key, "experience") == 0) {
            double xp;
            if (!scanner.read_number(xp) || !std::isfinite(xp) || xp < 0 ||
                xp > (std::numeric_limits<float>::max)()) return false;
            if (fields.details) fields.details->experience = static_cast<float>(xp);
        } else if (std::strcmp(key, "result") == 0) {
            if (!parse_result(scanner, fields.result_item, kItemCap, fields.result_count,
                              fields.has_result, fields.details)) {
                return false;
            }
        } else if (std::strcmp(key, "template") == 0) {
            if (!parse_ingredient(scanner, fields.template_item, kItemCap, 1)) return false;
            fields.has_template = true;
        } else if (std::strcmp(key, "base") == 0) {
            if (!parse_ingredient(scanner, fields.base_item, kItemCap, 1)) return false;
            fields.has_base = true;
        } else if (std::strcmp(key, "addition") == 0) {
            if (!parse_ingredient(scanner, fields.addition_item, kItemCap, 1)) return false;
            fields.has_addition = true;
        } else if (std::strcmp(key, "input") == 0) {
            if (!parse_ingredient(scanner, fields.input_item, kItemCap, 1,
                    fields.details ? &fields.input_choices : nullptr)) return false;
            fields.has_input = true;
        } else if (std::strcmp(key, "material") == 0) {
            if (!parse_ingredient(scanner, fields.material_item, kItemCap, 1,
                    fields.details ? &fields.material_choices : nullptr)) return false;
            fields.has_material = true;
        } else if (!scanner.skip_value(1)) {
            return false;
        }
        scanner.skip_ws();
        if (scanner.peek_is(',')) {
            if (!scanner.consume(',')) return false;
            continue;
        }
        if (scanner.peek_is('}')) return scanner.consume('}');
        scanner.fail();
        return false;
    }
}

// ---------------------------------------------------------------- 字段 → mc_recipe

void copy_result(const RecipeFields& fields, mc_recipe* recipe) {
    copy_truncated(recipe->result_item, sizeof(recipe->result_item), fields.result_item);
    recipe->result_count = fields.result_count;
}

bool fill_shaped(const RecipeFields& fields, mc_recipe* recipe) {
    if (fields.pattern_rows <= 0 || fields.pattern_rows > 3) return false;
    for (int row = 0; row < fields.pattern_rows; ++row) {
        const char* pattern_row = fields.pattern[row];
        const size_t width = std::strlen(pattern_row);
        if (width == 0 || width > 3) return false;
        for (size_t col = 0; col < width; ++col) {
            const char symbol = pattern_row[col];
            if (symbol == ' ') continue;
            const size_t slot = static_cast<size_t>(row) * 3u + col;
            if (slot >= 9u) continue;
            for (int k = 0; k < fields.key_count; ++k) {
                if (fields.key_symbol[k] == symbol) {
                    const char* value = fields.key_value[k];
                    if (value[0] != '\0') {
                        copy_truncated(recipe->ingredients[slot],
                                       sizeof(recipe->ingredients[slot]), value);
                        if (fields.details && !fields.symbols[k].empty())
                            fields.details->choices[slot] = fields.symbols[k];
                        ++recipe->ingredient_count;
                    }
                    break;
                }
            }
        }
    }
    return true;
}

bool fill_shapeless(const RecipeFields& fields, mc_recipe* recipe) {
    if (fields.ingredients_len <= 0 || fields.ingredients_len > 9) return false;
    for (int i = 0; i < fields.ingredients_len; ++i) {
        const char* value = fields.ingredients[i];
        copy_truncated(recipe->ingredients[i], sizeof(recipe->ingredients[i]), value);
        if (value[0] != '\0') ++recipe->ingredient_count;
    }
    return recipe->ingredient_count != 0;
}

bool fill_single(const RecipeFields& fields, mc_recipe* recipe) {
    if (!fields.has_single || fields.single_item[0] == '\0') return false;
    copy_truncated(recipe->ingredients[0], sizeof(recipe->ingredients[0]),
                   fields.single_item);
    recipe->ingredient_count = 1;
    return true;
}

bool fill_smithing(const RecipeFields& fields, mc_recipe* recipe) {
    if (!fields.has_template || !fields.has_base || !fields.has_addition) return false;
    if (fields.template_item[0] == '\0' || fields.base_item[0] == '\0' ||
        fields.addition_item[0] == '\0') {
        return false;
    }
    copy_truncated(recipe->ingredients[0], sizeof(recipe->ingredients[0]),
                   fields.template_item);
    copy_truncated(recipe->ingredients[1], sizeof(recipe->ingredients[1]),
                   fields.base_item);
    copy_truncated(recipe->ingredients[2], sizeof(recipe->ingredients[2]),
                   fields.addition_item);
    recipe->ingredient_count = 3;
    return true;
}

bool fill_transmute(const RecipeFields& fields, mc_recipe* recipe) {
    if (!fields.has_input || !fields.has_material) return false;
    if (fields.details) {
        fields.details->choices[0] = fields.input_choices;
        fields.details->choices[1] = fields.material_choices;
    }
    if (fields.input_item[0] == '\0' || fields.material_item[0] == '\0') return false;
    copy_truncated(recipe->ingredients[0], sizeof(recipe->ingredients[0]),
                   fields.input_item);
    copy_truncated(recipe->ingredients[1], sizeof(recipe->ingredients[1]),
                   fields.material_item);
    recipe->ingredient_count = 2;
    return true;
}

// 返回 MC_RECIPE_PARSE_*。
int build_recipe(const RecipeFields& fields, mc_recipe* recipe, char* unsupported_type,
                 size_t unsupported_cap) {
    if (unsupported_type && unsupported_cap != 0) unsupported_type[0] = '\0';
    if (fields.type[0] == '\0') return MC_RECIPE_PARSE_FAILED;
    copy_truncated(recipe->type, sizeof(recipe->type), fields.type);

    bool ok = false;
    if (type_is(fields.type, "crafting_shaped")) {
        ok = fill_shaped(fields, recipe) && fields.has_result;
        if (ok) copy_result(fields, recipe);
    } else if (type_is(fields.type, "crafting_shapeless")) {
        ok = fill_shapeless(fields, recipe) && fields.has_result;
        if (ok) copy_result(fields, recipe);
    } else if (type_is(fields.type, "smelting") || type_is(fields.type, "blasting") ||
               type_is(fields.type, "smoking") || type_is(fields.type, "campfire_cooking") ||
               type_is(fields.type, "stonecutting")) {
        ok = fill_single(fields, recipe) && fields.has_result;
        if (ok) copy_result(fields, recipe);
    } else if (type_is(fields.type, "smithing_transform")) {
        ok = fill_smithing(fields, recipe) && fields.has_result;
        if (ok) copy_result(fields, recipe);
    } else if (type_is(fields.type, "smithing_trim")) {
        // 官方 JSON 无 result（产物由模板/底材派生）：收录，result 留空。
        // pattern id 存在第 4 个原料槽（槽 0..2 是 template/base/addition），
        // 记录 ABI 不变（ingredients 本来就有 9 槽）。
        ok = fill_smithing(fields, recipe);
        if (ok) {
            if (!fields.has_trim_pattern || fields.trim_pattern[0] == '\0') {
                ok = false;
            } else {
                copy_truncated(recipe->ingredients[3], sizeof(recipe->ingredients[3]),
                               fields.trim_pattern);
            }
        }
    } else if (type_is(fields.type, "crafting_transmute")) {
        ok = fill_transmute(fields, recipe) && fields.has_result;
        if (ok) copy_result(fields, recipe);
    } else if (type_is_special(fields.type)) {
        // crafting_special_* / crafting_decorated_pot：官方 JSON 无 ingredients/result。
        ok = true;
    } else {
        copy_truncated(unsupported_type, unsupported_cap, fields.type);
        return MC_RECIPE_PARSE_UNSUPPORTED;
    }
    return ok ? MC_RECIPE_PARSE_OK : MC_RECIPE_PARSE_FAILED;
}

int parse_recipe_json(const unsigned char* data, size_t size, mc_recipe* recipe,
                      char* unsupported_type, size_t unsupported_cap,
                      mc::recipes::Details* details = nullptr) {
    if (unsupported_type && unsupported_cap != 0) unsupported_type[0] = '\0';
    if (!data || size == 0) return MC_RECIPE_PARSE_FAILED;
    // 容忍 UTF-8 BOM（部分工具写出的 datapack 带 BOM）。
    size_t offset = 0u;
    if (size >= 3u && data[0] == 0xEFu && data[1] == 0xBBu && data[2] == 0xBFu) {
        offset = 3u;
    }
    Scanner scanner(data + offset, size - offset);
    RecipeFields fields;
    fields.details = details;
    if (!parse_fields(scanner, fields)) return MC_RECIPE_PARSE_FAILED;
    scanner.skip_ws();
    if (!scanner.at_end()) return MC_RECIPE_PARSE_FAILED; // 尾随垃圾 = 非法 JSON
    return build_recipe(fields, recipe, unsupported_type, unsupported_cap);
}

} // namespace

int mc::recipes::parse(const unsigned char* data, std::size_t size, mc_recipe* recipe,
                       char* unsupported_type, std::size_t unsupported_cap, Details& details) {
    return parse_recipe_json(data, size, recipe, unsupported_type, unsupported_cap, &details);
}

int mc_datapack_recipe_path_to_id(const char* relative_path, char* out, size_t cap) {
    if (!relative_path || !out || cap == 0) return 0;
    out[0] = '\0';
    std::string id;
    if (!parse_recipe_path(std::string(relative_path), id)) return 0;
    copy_truncated(out, cap, id.c_str());
    return 1;
}

int mc_datapack_parse_recipe(const unsigned char* data, size_t size, mc_recipe* out,
                             char* unsupported_type_out, size_t unsupported_cap) {
    if (!data || size == 0 || !out) return MC_RECIPE_PARSE_FAILED;
    mc_recipe recipe{};
    const int status = parse_recipe_json(data, size, &recipe, unsupported_type_out,
                                         unsupported_cap);
    if (status == MC_RECIPE_PARSE_OK) {
        *out = recipe;
    }
    return status;
}

// 兼容入口：先构建扁平表（同时发布 MCCHAJIAN_RECIPE_TABLE），再把前 max_out 条
// 转成旧 mc_recipe 形状。数据与 mc_datapack_recipes_load 完全同源。
int mc_datapack_load_recipes(const char* world_dir, mc_recipe* out, int max_out) {
    if (!world_dir || !out || max_out <= 0) return -1;
    const int total = mc_datapack_recipes_load(world_dir);
    if (total < 0) return -1;
    const mc_recipe_record* records = mc_datapack_recipe_records();
    if (records == nullptr) return 0;
    const int n = (total < max_out) ? total : max_out;
    for (int i = 0; i < n; ++i) {
        mc_recipe recipe{};
        copy_truncated(recipe.id, sizeof(recipe.id), records[i].info.id);
        copy_truncated(recipe.type, sizeof(recipe.type), records[i].info.type);
        copy_truncated(recipe.result_item, sizeof(recipe.result_item),
                       records[i].info.result);
        recipe.result_count = records[i].info.result_count;
        recipe.ingredient_count = records[i].info.ingredient_count;
        for (int slot = 0; slot < MC_DP_RECIPE_SLOTS; ++slot) {
            copy_truncated(recipe.ingredients[slot], sizeof(recipe.ingredients[slot]),
                           records[i].ingredients[slot]);
        }
        out[i] = recipe;
    }
    return n;
}
