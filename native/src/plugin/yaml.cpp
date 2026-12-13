// ============================================================================
//  插件生态：plugin.yml 的 YAML 子集解析实现（见 yaml.h 顶部说明）
//
//  实现要点：
//   - 流式逐行扫描（不建行表），递归下降：parse_map / parse_seq / parse_value；
//   - 递归深度用 MC_YAML_MAX_DEPTH 卡死（超限 -> MC_YAML_ERR_DEPTH，带行号），
//     不会栈溢出；
//   - 节点池固定大小（MC_YAML_MAX_NODES），全部就地写入调用方的 mc_yaml_doc，
//     0 malloc（多行块标量用 std::string 临时拼接后截断拷贝）；
//   - 所有致命错误写 "第 N 行: 原因"，绝不静默返回空。
// ============================================================================
#include "yaml.h"

#include <stdarg.h>
#include <stdio.h>
#include <string.h>

#include <string>
#include <vector>

namespace {

constexpr uint32_t kNoNode = 0xFFFFFFFFu;

bool is_blank(char c) { return c == ' ' || c == '\t'; }

bool all_blank(const char* s, size_t n) {
    for (size_t i = 0; i < n; ++i) {
        if (!is_blank(s[i])) return false;
    }
    return true;
}

void trim(const char*& s, size_t& n) {
    while (n > 0 && is_blank(*s)) {
        ++s;
        --n;
    }
    while (n > 0 && (is_blank(s[n - 1]) || s[n - 1] == '\r')) --n;
}

void copy_trunc(char* dst, size_t cap, const char* src, size_t n) {
    if (!dst || cap == 0) return;
    if (n > cap - 1) n = cap - 1;
    if (n > 0) memcpy(dst, src, n);
    dst[n] = '\0';
}

bool view_equals(const char* s, size_t n, const char* lit) {
    const size_t m = strlen(lit);
    return n == m && (n == 0 || memcmp(s, lit, n) == 0);
}

char lower_ascii(char c) { return (c >= 'A' && c <= 'Z') ? (char)(c - 'A' + 'a') : c; }

bool view_iequals(const char* s, size_t n, const char* lit) {
    const size_t m = strlen(lit);
    if (n != m) return false;
    for (size_t i = 0; i < n; ++i) {
        if (lower_ascii(s[i]) != lower_ascii(lit[i])) return false;
    }
    return true;
}

bool starts_with_dash(const char* s, size_t n) {
    return n > 0 && s[0] == '-' && (n == 1 || is_blank(s[1]));
}

// 在引号外查找"键分隔冒号"：':' 且（在行尾 或 后随空白）。
// 找不到返回 n。双引号内的反斜杠转义会跳过。
size_t find_key_colon(const char* s, size_t n) {
    bool in_dq = false;
    bool in_sq = false;
    for (size_t i = 0; i < n; ++i) {
        const char c = s[i];
        if (in_dq) {
            if (c == '\\') {
                ++i;
            } else if (c == '"') {
                in_dq = false;
            }
        } else if (in_sq) {
            if (c == '\'') in_sq = false;
        } else if (c == '"') {
            in_dq = true;
        } else if (c == '\'') {
            in_sq = true;
        } else if (c == ':') {
            if (i + 1 >= n || is_blank(s[i + 1])) return i;
        }
    }
    return n;
}

// 剥掉行尾注释（引号外、位于行首或前一字符是空白的 '#'），返回剩余区间。
void strip_comment(const char* s, size_t n, const char** out, size_t* out_n) {
    bool in_dq = false;
    bool in_sq = false;
    for (size_t i = 0; i < n; ++i) {
        const char c = s[i];
        if (in_dq) {
            if (c == '\\') {
                ++i;
            } else if (c == '"') {
                in_dq = false;
            }
        } else if (in_sq) {
            if (c == '\'') in_sq = false;
        } else if (c == '"') {
            in_dq = true;
        } else if (c == '\'') {
            in_sq = true;
        } else if (c == '#') {
            if (i == 0 || is_blank(s[i - 1])) {
                *out = s;
                *out_n = i;
                return;
            }
        }
    }
    *out = s;
    *out_n = n;
}

// UTF-8 编码（返回写入字节数）。
size_t utf8_encode(uint32_t cp, char* out) {
    if (cp < 0x80u) {
        out[0] = (char)cp;
        return 1;
    }
    if (cp < 0x800u) {
        out[0] = (char)(0xC0u | (cp >> 6));
        out[1] = (char)(0x80u | (cp & 0x3Fu));
        return 2;
    }
    if (cp < 0x10000u) {
        out[0] = (char)(0xE0u | (cp >> 12));
        out[1] = (char)(0x80u | ((cp >> 6) & 0x3Fu));
        out[2] = (char)(0x80u | (cp & 0x3Fu));
        return 3;
    }
    out[0] = (char)(0xF0u | (cp >> 18));
    out[1] = (char)(0x80u | ((cp >> 12) & 0x3Fu));
    out[2] = (char)(0x80u | ((cp >> 6) & 0x3Fu));
    out[3] = (char)(0x80u | (cp & 0x3Fu));
    return 4;
}

int hex_digit(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

// 去引号 + 转义。返回 false = 引号未闭合。
bool unquote(const char* s, size_t n, char* dst, size_t cap, bool* quoted) {
    if (quoted) *quoted = false;
    if (n < 2) {
        copy_trunc(dst, cap, s, n);
        return true;
    }
    const char q = s[0];
    if ((q != '"' && q != '\'') || s[n - 1] != q) {
        copy_trunc(dst, cap, s, n);
        return true;
    }
    if (quoted) *quoted = true;
    size_t i = 1;
    const size_t end = n - 1;
    size_t o = 0;
    if (q == '\'') {
        // YAML 单引号：'' 表示一个字面单引号，其余原样。
        while (i < end && o + 1 < cap) {
            if (s[i] == '\'' && i + 1 < end && s[i + 1] == '\'') {
                dst[o++] = '\'';
                i += 2;
            } else {
                dst[o++] = s[i++];
            }
        }
        dst[o] = '\0';
        return true;
    }
    while (i < end && o + 1 < cap) {
        if (s[i] != '\\') {
            dst[o++] = s[i++];
            continue;
        }
        if (i + 1 >= end) { // 行尾孤立反斜杠：忽略
            ++i;
            break;
        }
        const char esc = s[i + 1];
        i += 2;
        switch (esc) {
            case 'n': dst[o++] = '\n'; break;
            case 'r': dst[o++] = '\r'; break;
            case 't': dst[o++] = '\t'; break;
            case '0': dst[o++] = '\0'; break;
            case 'a': dst[o++] = '\a'; break;
            case 'b': dst[o++] = '\b'; break;
            case 'f': dst[o++] = '\f'; break;
            case 'v': dst[o++] = '\v'; break;
            case '\\': dst[o++] = '\\'; break;
            case '"': dst[o++] = '"'; break;
            case '/': dst[o++] = '/'; break;
            case ' ': dst[o++] = ' '; break;
            case 'x': {
                if (i + 2 <= end) {
                    const int h1 = hex_digit(s[i]);
                    const int h2 = hex_digit(s[i + 1]);
                    if (h1 >= 0 && h2 >= 0) {
                        const uint32_t cp = (uint32_t)((h1 << 4) | h2);
                        if (o + 4 < cap) o += utf8_encode(cp, dst + o);
                        i += 2;
                        break;
                    }
                }
                dst[o++] = 'x';
                break;
            }
            case 'u':
            case 'U': {
                const size_t digits = (esc == 'u') ? 4u : 8u;
                if (i + digits <= end) {
                    uint32_t cp = 0;
                    bool ok = true;
                    for (size_t k = 0; k < digits; ++k) {
                        const int h = hex_digit(s[i + k]);
                        if (h < 0) {
                            ok = false;
                            break;
                        }
                        cp = (cp << 4) | (uint32_t)h;
                    }
                    if (ok && o + 4 < cap) {
                        o += utf8_encode(cp, dst + o);
                        i += digits;
                        break;
                    }
                }
                dst[o++] = esc;
                break;
            }
            default:
                dst[o++] = esc; // 未知转义：去掉反斜杠
                break;
        }
    }
    dst[o] = '\0';
    return true;
}

// 无引号标量的类型推断 + 规范化文本。
void classify_plain(const char* s, size_t n, int* out_type, char* out, size_t cap) {
    if (n == 0 || view_equals(s, n, "~") || view_iequals(s, n, "null")) {
        *out_type = MC_YAML_NULL;
        copy_trunc(out, cap, "", 0);
        return;
    }
    if (view_iequals(s, n, "true") || view_iequals(s, n, "yes") ||
        view_iequals(s, n, "on")) {
        *out_type = MC_YAML_BOOL;
        copy_trunc(out, cap, "true", 4);
        return;
    }
    if (view_iequals(s, n, "false") || view_iequals(s, n, "no") ||
        view_iequals(s, n, "off")) {
        *out_type = MC_YAML_BOOL;
        copy_trunc(out, cap, "false", 5);
        return;
    }

    size_t i = 0;
    if (i < n && (s[i] == '+' || s[i] == '-')) ++i;
    const size_t digits_begin = i;
    if (i + 1 < n && s[i] == '0' && (s[i + 1] == 'x' || s[i + 1] == 'X')) {
        bool hex_ok = true;
        for (size_t k = i + 2; k < n; ++k) {
            if (hex_digit(s[k]) < 0) {
                hex_ok = false;
                break;
            }
        }
        if (hex_ok && n > i + 2) {
            *out_type = MC_YAML_INT;
            copy_trunc(out, cap, s, n);
            return;
        }
    }
    while (i < n && s[i] >= '0' && s[i] <= '9') ++i;
    const bool has_int_digits = i > digits_begin;
    if (has_int_digits) {
        size_t k = i;
        bool is_float = false;
        if (k < n && s[k] == '.') {
            ++k;
            while (k < n && s[k] >= '0' && s[k] <= '9') ++k;
            is_float = true;
        }
        if (k < n && (s[k] == 'e' || s[k] == 'E')) {
            size_t e = k + 1;
            if (e < n && (s[e] == '+' || s[e] == '-')) ++e;
            const size_t exp_begin = e;
            while (e < n && s[e] >= '0' && s[e] <= '9') ++e;
            if (e > exp_begin) {
                k = e;
                is_float = true;
            }
        }
        if (k == n) {
            *out_type = is_float ? MC_YAML_FLOAT : MC_YAML_INT;
            copy_trunc(out, cap, s, n);
            return;
        }
    }
    *out_type = MC_YAML_STRING;
    copy_trunc(out, cap, s, n);
}

// ---------------------------------------------------------------- 行
struct Line {
    const char* raw; // 去掉行首缩进后的原始内容（保留行尾空白，注释未剥）
    size_t raw_len;
    size_t indent;
    uint32_t lineno;
};

class Parser {
public:
    Parser(const char* text, size_t len, mc_yaml_doc* doc)
        : text_(text), len_(len), doc_(doc) {}

    int run();

private:
    // ---- 行扫描 ----
    bool read_line(Line* out);
    const Line* peek_raw() {
        if (!has_look_) {
            if (!read_line(&look_)) return nullptr;
            has_look_ = true;
        }
        return &look_;
    }
    void consume_raw() { has_look_ = false; }
    // 下一条"有内容"的行（跳过空行 / 纯注释行 / 文档标记），不消费。
    const Line* next_content_line();

    // ---- 错误 ----
    void fatal(int code, uint32_t line, const char* fmt, ...);
    void warn(uint32_t line, const char* fmt, ...);
    bool failed() const { return doc_->error_code != 0; }

    // ---- 节点（内部用下标；链接时换成指针）----
    uint32_t new_node(int type, int depth, uint32_t line);
    void append_child(uint32_t parent, uint32_t child);
    void set_key(uint32_t node, const char* key, size_t key_len);
    mc_yaml_node* node_at(uint32_t idx) const {
        return (idx >= doc_->node_count) ? nullptr : &doc_->nodes[idx];
    }

    // ---- 解析 ----
    uint32_t parse_block(size_t indent, int depth);
    uint32_t parse_map_block(size_t indent, int depth, uint32_t line);
    bool parse_map_body(uint32_t node, size_t indent, int depth);
    uint32_t parse_seq_block(size_t indent, int depth, uint32_t line);
    bool parse_seq_body(uint32_t node, size_t indent, int depth);
    uint32_t parse_value(const char* s, size_t n, size_t parent_indent, int depth,
                         uint32_t line, bool allow_plain_fold);
    uint32_t parse_inline_list(const char* s, size_t n, int depth, uint32_t line);
    uint32_t parse_inline_map(const char* s, size_t n, int depth, uint32_t line);
    void parse_block_scalar(uint32_t node, const char* indicator, size_t indicator_len,
                            uint32_t line, size_t parent_indent);
    // 一条 map 键值对。line_pending=true 表示当前行还没被消费（由本函数消费）。
    bool parse_map_entry(uint32_t parent, int parent_depth, size_t key_indent,
                         const char* key, size_t key_len, const char* val, size_t val_len,
                         uint32_t line, bool line_pending);
    uint32_t parse_compact_map_item(size_t key_indent, int depth, const char* pair,
                                    size_t pair_len, uint32_t line);

    const char* text_;
    size_t len_;
    size_t pos_ = 0;
    bool done_ = false;
    uint32_t lineno_ = 0;
    Line look_{nullptr, 0, 0, 0};
    bool has_look_ = false;
    mc_yaml_doc* doc_;
};

bool Parser::read_line(Line* out) {
    if (done_) return false;
    size_t end = pos_;
    while (end < len_ && text_[end] != '\n') ++end;
    const size_t start = pos_;
    size_t n = end - start;
    if (end >= len_) {
        done_ = true;
    } else {
        pos_ = end + 1;
    }
    if (n > 0 && text_[start + n - 1] == '\r') --n;
    ++lineno_;
    size_t i = 0;
    while (i < n && text_[start + i] == ' ') ++i;
    if (i < n && text_[start + i] == '\t') {
        fatal(MC_YAML_ERR_SYNTAX, lineno_, "缩进含 TAB（YAML 不允许；请改用空格）");
        return false;
    }
    out->raw = text_ + start + i;
    out->raw_len = n - i;
    out->indent = i;
    out->lineno = lineno_;
    return true;
}

const Line* Parser::next_content_line() {
    for (;;) {
        const Line* l = peek_raw();
        if (!l) return nullptr;
        const char* content = nullptr;
        size_t content_len = 0;
        strip_comment(l->raw, l->raw_len, &content, &content_len);
        trim(content, content_len);
        if (content_len == 0) { // 空行 / 纯注释
            consume_raw();
            continue;
        }
        if (l->indent == 0) {
            if (view_equals(content, content_len, "---") ||
                view_equals(content, content_len, "...") ||
                (content_len >= 5 && memcmp(content, "%YAML", 5) == 0)) {
                consume_raw(); // 文档标记 / 指令行
                continue;
            }
        }
        return l;
    }
}

void Parser::fatal(int code, uint32_t line, const char* fmt, ...) {
    if (doc_->error_code != 0) return;
    doc_->error_code = code;
    doc_->error_line = line;
    char msg[MC_YAML_MAX_ERROR];
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(msg, sizeof(msg), fmt, ap);
    va_end(ap);
    if (line > 0) {
        (void)snprintf(doc_->error, sizeof(doc_->error), "第 %u 行: %s",
                       (unsigned)line, msg);
    } else {
        (void)snprintf(doc_->error, sizeof(doc_->error), "%s", msg);
    }
}

void Parser::warn(uint32_t line, const char* fmt, ...) {
    if (doc_->warning[0] != '\0') return;
    doc_->warning_line = line;
    char msg[MC_YAML_MAX_ERROR];
    va_list ap;
    va_start(ap, fmt);
    (void)vsnprintf(msg, sizeof(msg), fmt, ap);
    va_end(ap);
    if (line > 0) {
        (void)snprintf(doc_->warning, sizeof(doc_->warning), "第 %u 行: %s",
                       (unsigned)line, msg);
    } else {
        (void)snprintf(doc_->warning, sizeof(doc_->warning), "%s", msg);
    }
}

uint32_t Parser::new_node(int type, int depth, uint32_t line) {
    if (depth > MC_YAML_MAX_DEPTH) {
        fatal(MC_YAML_ERR_DEPTH, line,
              "嵌套深度超过上限 %d 层（防栈溢出，拒绝继续解析）",
              (int)MC_YAML_MAX_DEPTH);
        return kNoNode;
    }
    if (doc_->node_count >= (uint32_t)MC_YAML_MAX_NODES) {
        fatal(MC_YAML_ERR_TOO_BIG, line, "节点数超过上限 %d（文档过大）",
              (int)MC_YAML_MAX_NODES);
        return kNoNode;
    }
    const uint32_t idx = doc_->node_count++;
    mc_yaml_node* node = &doc_->nodes[idx];
    memset(node, 0, sizeof(*node));
    node->type = (uint8_t)type;
    node->depth = (uint16_t)depth;
    node->line = line;
    node->first_child = nullptr;
    node->next_sibling = nullptr;
    return idx;
}

void Parser::append_child(uint32_t parent, uint32_t child) {
    mc_yaml_node* p = node_at(parent);
    mc_yaml_node* c = node_at(child);
    if (!p || !c) return;
    if (p->first_child == nullptr) {
        p->first_child = c;
        return;
    }
    mc_yaml_node* cur = p->first_child;
    while (cur->next_sibling != nullptr) cur = cur->next_sibling;
    cur->next_sibling = c;
}

void Parser::set_key(uint32_t node, const char* key, size_t key_len) {
    mc_yaml_node* n = node_at(node);
    if (!n) return;
    bool quoted = false;
    char buf[MC_YAML_MAX_KEY];
    (void)unquote(key, key_len, buf, sizeof(buf), &quoted);
    copy_trunc(n->key, sizeof(n->key), buf, strlen(buf));
}

// ---------------------------------------------------------------- 解析入口

int Parser::run() {
    const Line* first = next_content_line();
    if (!first) {
        fatal(MC_YAML_ERR_SYNTAX, 1, "文档为空（没有任何可解析内容）");
        return MC_YAML_ERR_SYNTAX;
    }
    if (first->indent != 0) {
        fatal(MC_YAML_ERR_SYNTAX, first->lineno,
              "顶层内容必须从第 0 列开始（实际缩进 %u 列）", (unsigned)first->indent);
        return MC_YAML_ERR_SYNTAX;
    }
    doc_->root = parse_block(0, 0);
    if (failed()) return doc_->error_code;
    if (doc_->root == kNoNode) {
        fatal(MC_YAML_ERR_SYNTAX, 1, "文档为空（没有解析出任何节点）");
        return MC_YAML_ERR_SYNTAX;
    }
    const mc_yaml_node* root = &doc_->nodes[doc_->root];
    if (root->type == MC_YAML_MAP) {
        doc_->key_count = 0;
        for (const mc_yaml_node* c = root->first_child; c; c = c->next_sibling) {
            ++doc_->key_count;
        }
        if (doc_->key_count == 0) {
            fatal(MC_YAML_ERR_SYNTAX, root->line, "顶层 map 没有任何键");
            return MC_YAML_ERR_SYNTAX;
        }
    } else if (root->type == MC_YAML_SEQ) {
        doc_->key_count = 0;
        for (const mc_yaml_node* c = root->first_child; c; c = c->next_sibling) {
            ++doc_->key_count;
        }
        if (doc_->key_count == 0) {
            fatal(MC_YAML_ERR_SYNTAX, root->line, "顶层序列没有任何项");
            return MC_YAML_ERR_SYNTAX;
        }
    } else {
        fatal(MC_YAML_ERR_SYNTAX, root->line, "顶层必须是 map 或列表，实际是标量");
        return MC_YAML_ERR_SYNTAX;
    }
    return MC_YAML_OK;
}

uint32_t Parser::parse_block(size_t indent, int depth) {
    if (depth > MC_YAML_MAX_DEPTH) {
        fatal(MC_YAML_ERR_DEPTH, lineno_,
              "嵌套深度超过上限 %d 层（防栈溢出，拒绝继续解析）",
              (int)MC_YAML_MAX_DEPTH);
        return kNoNode;
    }
    const Line* l = next_content_line();
    if (!l) return kNoNode;
    const uint32_t line = l->lineno;
    if (starts_with_dash(l->raw, l->raw_len)) return parse_seq_block(indent, depth, line);
    return parse_map_block(indent, depth, line);
}

uint32_t Parser::parse_map_block(size_t indent, int depth, uint32_t line) {
    const uint32_t node = new_node(MC_YAML_MAP, depth, line);
    if (node == kNoNode) return kNoNode;
    if (!parse_map_body(node, indent, depth)) return kNoNode;
    return node;
}

uint32_t Parser::parse_seq_block(size_t indent, int depth, uint32_t line) {
    const uint32_t node = new_node(MC_YAML_SEQ, depth, line);
    if (node == kNoNode) return kNoNode;
    if (!parse_seq_body(node, indent, depth)) return kNoNode;
    return node;
}

bool Parser::parse_map_body(uint32_t node, size_t indent, int depth) {
    for (;;) {
        if (failed()) return false;
        const Line* l = next_content_line();
        if (!l) return true;
        if (l->indent < indent) return true;
        if (l->indent > indent) {
            fatal(MC_YAML_ERR_SYNTAX, l->lineno,
                  "缩进不一致：期望 %u 列（当前 map 的键列），实际 %u 列",
                  (unsigned)indent, (unsigned)l->indent);
            return false;
        }
        const char* content = nullptr;
        size_t content_len = 0;
        strip_comment(l->raw, l->raw_len, &content, &content_len);
        trim(content, content_len);
        if (content_len == 0) { // 理论上 next_content_line 已跳过
            consume_raw();
            continue;
        }
        if (starts_with_dash(content, content_len)) {
            fatal(MC_YAML_ERR_SYNTAX, l->lineno,
                  "map 中不允许出现序列项（'- ' 开头）；该行: %.60s", content);
            return false;
        }
        const size_t colon = find_key_colon(content, content_len);
        if (colon == content_len) {
            fatal(MC_YAML_ERR_SYNTAX, l->lineno, "缺少键值分隔 ':'（该行: %.60s）",
                  content);
            return false;
        }
        const char* key = content;
        size_t key_len = colon;
        trim(key, key_len);
        if (key_len == 0) {
            fatal(MC_YAML_ERR_SYNTAX, l->lineno, "空键（':' 前没有键名）");
            return false;
        }
        const char* val = content + colon + 1;
        size_t val_len = content_len - colon - 1;
        trim(val, val_len);
        if (!parse_map_entry(node, depth, indent, key, key_len, val, val_len, l->lineno,
                             true)) {
            return false;
        }
    }
}

bool Parser::parse_map_entry(uint32_t parent, int parent_depth, size_t key_indent,
                             const char* key, size_t key_len, const char* val,
                             size_t val_len, uint32_t line, bool line_pending) {
    const int child_depth = parent_depth + 1;

    // 重复键：warning + 丢弃后一个（同时把它的嵌套块消费掉，避免结构错位）。
    {
        char kbuf[MC_YAML_MAX_KEY];
        bool quoted = false;
        (void)unquote(key, key_len, kbuf, sizeof(kbuf), &quoted);
        if (mc_yaml_get(node_at(parent), kbuf) != nullptr) {
            warn(line, "重复键 '%s' 被忽略（保留第一次出现的值）", kbuf);
            if (line_pending) consume_raw();
            if (val_len == 0) {
                const Line* nxt = next_content_line();
                if (nxt && nxt->indent > key_indent) {
                    (void)parse_block(nxt->indent, child_depth);
                } else if (nxt && nxt->indent == key_indent &&
                           starts_with_dash(nxt->raw, nxt->raw_len)) {
                    (void)parse_seq_block(key_indent, child_depth, nxt->lineno);
                }
            }
            return !failed();
        }
    }

    uint32_t child = kNoNode;
    if (val_len > 0 && (val[0] == '|' || val[0] == '>')) {
        if (line_pending) consume_raw();
        child = new_node(MC_YAML_STRING, child_depth, line);
        if (child == kNoNode) return false;
        parse_block_scalar(child, val, val_len, line, key_indent);
    } else if (val_len == 0) {
        if (line_pending) consume_raw();
        const Line* nxt = next_content_line();
        if (!nxt) {
            child = new_node(MC_YAML_NULL, child_depth, line);
        } else if (nxt->indent > key_indent) {
            child = parse_block(nxt->indent, child_depth);
        } else if (nxt->indent == key_indent &&
                   starts_with_dash(nxt->raw, nxt->raw_len)) {
            // YAML 允许块列表与父键同缩进（Bukkit plugin.yml 常见）：
            //   depend:
            //   - Foo
            child = parse_seq_block(key_indent, child_depth, nxt->lineno);
        } else {
            child = new_node(MC_YAML_NULL, child_depth, line);
        }
    } else {
        if (line_pending) consume_raw();
        child = parse_value(val, val_len, key_indent, child_depth, line, true);
    }
    if (child == kNoNode) return false;
    set_key(child, key, key_len);
    append_child(parent, child);
    return !failed();
}

uint32_t Parser::parse_compact_map_item(size_t key_indent, int depth, const char* pair,
                                        size_t pair_len, uint32_t line) {
    const uint32_t node = new_node(MC_YAML_MAP, depth, line);
    if (node == kNoNode) return kNoNode;
    const size_t colon = find_key_colon(pair, pair_len);
    if (colon == pair_len) {
        fatal(MC_YAML_ERR_SYNTAX, line, "紧凑 map 项缺少 ':'（该行: %.60s）", pair);
        return kNoNode;
    }
    const char* key = pair;
    size_t key_len = colon;
    trim(key, key_len);
    const char* val = pair + colon + 1;
    size_t val_len = pair_len - colon - 1;
    trim(val, val_len);
    // 当前行已在 seq 循环里消费过 -> line_pending=false。
    if (!parse_map_entry(node, depth, key_indent, key, key_len, val, val_len, line,
                         false)) {
        return kNoNode;
    }
    if (!parse_map_body(node, key_indent, depth)) return kNoNode;
    return node;
}

bool Parser::parse_seq_body(uint32_t node, size_t indent, int depth) {
    for (;;) {
        if (failed()) return false;
        const Line* l = next_content_line();
        if (!l) return true;
        if (l->indent < indent) return true;
        if (l->indent > indent) {
            fatal(MC_YAML_ERR_SYNTAX, l->lineno,
                  "序列项缩进不一致：期望 %u 列，实际 %u 列", (unsigned)indent,
                  (unsigned)l->indent);
            return false;
        }
        const char* content = nullptr;
        size_t content_len = 0;
        strip_comment(l->raw, l->raw_len, &content, &content_len);
        trim(content, content_len);
        if (content_len == 0) {
            consume_raw();
            continue;
        }
        if (!starts_with_dash(content, content_len)) return true; // 回到父 map

        const uint32_t line = l->lineno;
        const size_t item_indent = l->indent;
        const char* rest = content + 1;
        size_t rest_len = content_len - 1;
        trim(rest, rest_len);
        const size_t rest_off = (size_t)(rest - l->raw); // rest 在 raw 里的列偏移
        consume_raw();

        uint32_t child = kNoNode;
        if (rest_len == 0) {
            const Line* nxt = next_content_line();
            if (nxt && nxt->indent > item_indent) {
                child = parse_block(nxt->indent, depth + 1);
            } else {
                child = new_node(MC_YAML_NULL, depth + 1, line);
            }
        } else if (rest[0] == '|' || rest[0] == '>') {
            child = new_node(MC_YAML_STRING, depth + 1, line);
            if (child == kNoNode) return false;
            parse_block_scalar(child, rest, rest_len, line, item_indent);
        } else if (rest[0] != '[' && rest[0] != '{' && rest[0] != '"' &&
                   rest[0] != '\'' && find_key_colon(rest, rest_len) != rest_len) {
            // 紧凑 map 项：`- name: value`，后续键与 name 同列。
            child = parse_compact_map_item(item_indent + rest_off, depth + 1, rest,
                                           rest_len, line);
        } else {
            child = parse_value(rest, rest_len, item_indent, depth + 1, line, true);
        }
        if (child == kNoNode) return false;
        append_child(node, child);
    }
}

void Parser::parse_block_scalar(uint32_t node, const char* indicator,
                                size_t indicator_len, uint32_t line,
                                size_t parent_indent) {
    char chomp = 0;
    for (size_t i = 1; i < indicator_len; ++i) {
        const char c = indicator[i];
        if (c == '-' || c == '+') {
            chomp = c;
        } else if (!is_blank(c)) {
            fatal(MC_YAML_ERR_SYNTAX, line,
                  "不支持的块标量指示符 '%c'（只支持 | > 及 -/+ 修饰）", c);
            return;
        }
    }
    const bool literal = (indicator[0] == '|');

    struct RawLine {
        const char* p;
        size_t n;
        size_t indent;
        bool blank;
    };
    std::vector<RawLine> lines;
    for (;;) {
        const Line* l = peek_raw();
        if (!l) break;
        const bool blank = all_blank(l->raw, l->raw_len);
        if (!blank && l->indent <= parent_indent) break;
        RawLine r;
        r.p = l->raw;
        r.n = l->raw_len;
        r.indent = l->indent;
        r.blank = blank;
        lines.push_back(r);
        consume_raw();
    }
    // 内容缩进 = 第一条非空行的缩进。
    size_t content_indent = parent_indent + 1;
    for (const RawLine& r : lines) {
        if (r.blank) continue;
        content_indent = r.indent;
        break;
    }

    std::string out;
    if (literal) {
        for (const RawLine& r : lines) {
            if (r.blank) {
                out.push_back('\n');
                continue;
            }
            // r.p 已在 read_line 里去掉行首缩进，这里只再去掉"超出内容缩进"的部分。
            const size_t extra = r.indent > content_indent ? r.indent - content_indent : 0;
            out.append(r.p + extra, r.n - extra);
            out.push_back('\n');
        }
    } else {
        bool prev_nonblank = false;
        for (const RawLine& r : lines) {
            if (r.blank) {
                out.push_back('\n');
                prev_nonblank = false;
                continue;
            }
            if (prev_nonblank) out.push_back(' ');
            const size_t extra = r.indent > content_indent ? r.indent - content_indent : 0;
            out.append(r.p + extra, r.n - extra);
            prev_nonblank = true;
        }
    }
    // chomping：'-' 去掉全部行尾换行；'+' 保留；默认 clip = 恰好一个换行。
    while (!out.empty() && out.back() == '\n') out.pop_back();
    if (chomp != '-' && !out.empty()) {
        out.push_back('\n');
        if (chomp == '+') out.push_back('\n');
    }
    mc_yaml_node* n = node_at(node);
    if (n) {
        if (out.size() >= (size_t)MC_YAML_MAX_VALUE) {
            warn(line, "块标量超过 %d 字节被截断", (int)MC_YAML_MAX_VALUE);
        }
        copy_trunc(n->value, sizeof(n->value), out.data(), out.size());
    }
}

uint32_t Parser::parse_value(const char* s, size_t n, size_t parent_indent, int depth,
                             uint32_t line, bool allow_plain_fold) {
    if (n == 0) return new_node(MC_YAML_NULL, depth, line);
    const char c = s[0];
    if (c == '[') return parse_inline_list(s, n, depth, line);
    if (c == '{') return parse_inline_map(s, n, depth, line);
    if (c == '&' || c == '!') {
        // 锚点/标签前缀：跳过标记本身（值不变），记录 warning。
        size_t i = 0;
        while (i < n && !is_blank(s[i])) ++i;
        const char* rest = s + i;
        size_t rest_len = n - i;
        trim(rest, rest_len);
        char tag[MC_YAML_MAX_KEY];
        copy_trunc(tag, sizeof(tag), s, i);
        warn(line, "不支持 YAML 锚点/标签，已跳过前缀 '%s'", tag);
        return parse_value(rest, rest_len, parent_indent, depth, line, allow_plain_fold);
    }
    if (c == '*') {
        fatal(MC_YAML_ERR_SYNTAX, line, "不支持 YAML 别名引用（无法解析，拒绝猜测）: %.60s",
              s);
        return kNoNode;
    }

    const uint32_t node = new_node(MC_YAML_STRING, depth, line);
    if (node == kNoNode) return kNoNode;
    mc_yaml_node* nd = node_at(node);

    if (c == '"' || c == '\'') {
        if (n < 2 || s[n - 1] != c) {
            fatal(MC_YAML_ERR_SYNTAX, line, "字符串引号未闭合（该值: %.60s）", s);
            return kNoNode;
        }
        char buf[MC_YAML_MAX_VALUE];
        bool quoted = false;
        (void)unquote(s, n, buf, sizeof(buf), &quoted);
        nd->quoted = 1;
        nd->type = MC_YAML_STRING;
        copy_trunc(nd->value, sizeof(nd->value), buf, strlen(buf));
        return node;
    }

    // 无引号标量（可能带续行折叠）。
    char buf[MC_YAML_MAX_VALUE];
    int type = MC_YAML_STRING;
    classify_plain(s, n, &type, buf, sizeof(buf));
    std::string joined;
    if (type == MC_YAML_STRING) joined.assign(s, n);

    if (allow_plain_fold) {
        for (;;) {
            const Line* l = peek_raw();
            if (!l) break;
            if (all_blank(l->raw, l->raw_len)) break;
            if (l->indent <= parent_indent) break;
            const char* content = nullptr;
            size_t content_len = 0;
            strip_comment(l->raw, l->raw_len, &content, &content_len);
            trim(content, content_len);
            consume_raw();
            if (content_len == 0) continue;
            if (type != MC_YAML_STRING) {
                // 数字/布尔后又出现续行：整体退化为字符串（不伪造类型）。
                joined.assign(buf, strlen(buf));
                type = MC_YAML_STRING;
            }
            joined.push_back(' ');
            joined.append(content, content_len);
        }
    }
    nd->type = (uint8_t)type;
    if (type == MC_YAML_STRING) {
        copy_trunc(nd->value, sizeof(nd->value), joined.data(), joined.size());
    } else {
        copy_trunc(nd->value, sizeof(nd->value), buf, strlen(buf));
    }
    return node;
}

uint32_t Parser::parse_inline_list(const char* s, size_t n, int depth, uint32_t line) {
    if (depth > MC_YAML_MAX_DEPTH) {
        fatal(MC_YAML_ERR_DEPTH, line, "嵌套深度超过上限 %d 层", (int)MC_YAML_MAX_DEPTH);
        return kNoNode;
    }
    if (n < 2 || s[n - 1] != ']') {
        fatal(MC_YAML_ERR_SYNTAX, line,
              "行内列表缺少结尾 ']'（不支持跨行行内列表；该值: %.60s）", s);
        return kNoNode;
    }
    const uint32_t node = new_node(MC_YAML_SEQ, depth, line);
    if (node == kNoNode) return kNoNode;
    const char* body = s + 1;
    const size_t body_n = n - 2;
    size_t begin = 0;
    int nest = 0;
    bool in_dq = false;
    bool in_sq = false;
    for (size_t i = 0; i <= body_n; ++i) {
        const bool at_end = (i == body_n);
        const char c = at_end ? ',' : body[i];
        if (!at_end) {
            if (in_dq) {
                if (c == '\\') {
                    ++i;
                    continue;
                }
                if (c == '"') in_dq = false;
                continue;
            }
            if (in_sq) {
                if (c == '\'') in_sq = false;
                continue;
            }
            if (c == '"') {
                in_dq = true;
                continue;
            }
            if (c == '\'') {
                in_sq = true;
                continue;
            }
            if (c == '[' || c == '{') {
                ++nest;
                continue;
            }
            if (c == ']' || c == '}') {
                if (nest > 0) --nest;
                continue;
            }
        }
        if (!at_end && (c != ',' || nest != 0)) continue;
        const char* item = body + begin;
        size_t item_len = i - begin;
        trim(item, item_len);
        begin = i + 1;
        if (item_len == 0) continue;
        const uint32_t child = parse_value(item, item_len, 0, depth + 1, line, false);
        if (child == kNoNode) return kNoNode;
        append_child(node, child);
    }
    return node;
}

uint32_t Parser::parse_inline_map(const char* s, size_t n, int depth, uint32_t line) {
    if (depth > MC_YAML_MAX_DEPTH) {
        fatal(MC_YAML_ERR_DEPTH, line, "嵌套深度超过上限 %d 层", (int)MC_YAML_MAX_DEPTH);
        return kNoNode;
    }
    if (n < 2 || s[n - 1] != '}') {
        fatal(MC_YAML_ERR_SYNTAX, line, "行内 map 缺少结尾 '}'（该值: %.60s）", s);
        return kNoNode;
    }
    const uint32_t node = new_node(MC_YAML_MAP, depth, line);
    if (node == kNoNode) return kNoNode;
    const char* body = s + 1;
    const size_t body_n = n - 2;
    size_t begin = 0;
    int nest = 0;
    bool in_dq = false;
    bool in_sq = false;
    for (size_t i = 0; i <= body_n; ++i) {
        const bool at_end = (i == body_n);
        const char c = at_end ? ',' : body[i];
        if (!at_end) {
            if (in_dq) {
                if (c == '\\') {
                    ++i;
                    continue;
                }
                if (c == '"') in_dq = false;
                continue;
            }
            if (in_sq) {
                if (c == '\'') in_sq = false;
                continue;
            }
            if (c == '"') {
                in_dq = true;
                continue;
            }
            if (c == '\'') {
                in_sq = true;
                continue;
            }
            if (c == '[' || c == '{') {
                ++nest;
                continue;
            }
            if (c == ']' || c == '}') {
                if (nest > 0) --nest;
                continue;
            }
        }
        if (!at_end && (c != ',' || nest != 0)) continue;
        const char* part = body + begin;
        size_t part_len = i - begin;
        begin = i + 1;
        trim(part, part_len);
        if (part_len == 0) continue;
        const size_t colon = find_key_colon(part, part_len);
        if (colon == part_len) {
            fatal(MC_YAML_ERR_SYNTAX, line, "行内 map 条目缺少 ':'（该条目: %.60s）",
                  part);
            return kNoNode;
        }
        const char* key = part;
        size_t key_len = colon;
        trim(key, key_len);
        const char* val = part + colon + 1;
        size_t val_len = part_len - colon - 1;
        trim(val, val_len);
        const uint32_t child = parse_value(val, val_len, 0, depth + 1, line, false);
        if (child == kNoNode) return kNoNode;
        set_key(child, key, key_len);
        append_child(node, child);
    }
    return node;
}

} // namespace

// ---------------------------------------------------------------- 公开入口

int mc_yaml_parse(const char* text, size_t len, mc_yaml_doc* out) {
    if (!out) return MC_YAML_ERR_ARG;
    memset(out, 0, sizeof(*out));
    out->root = kNoNode;
    if (!text) {
        out->error_code = MC_YAML_ERR_ARG;
        (void)snprintf(out->error, sizeof(out->error), "text 为空指针");
        return MC_YAML_ERR_ARG;
    }

    // 跳过 UTF-8 BOM。
    if (len >= 3 && (unsigned char)text[0] == 0xEFu &&
        (unsigned char)text[1] == 0xBBu && (unsigned char)text[2] == 0xBFu) {
        text += 3;
        len -= 3;
    }

    Parser parser(text, len, out);
    const int rc = parser.run();
    if (rc != MC_YAML_OK && out->error_code == 0) out->error_code = rc;
    return rc;
}

// ---------------------------------------------------------------- 树访问

const mc_yaml_node* mc_yaml_root(const mc_yaml_doc* doc) {
    if (!doc || doc->root >= doc->node_count) return nullptr;
    return &doc->nodes[doc->root];
}

const mc_yaml_node* mc_yaml_child(const mc_yaml_node* node, uint32_t index) {
    if (!node) return nullptr;
    uint32_t i = 0;
    for (const mc_yaml_node* c = node->first_child; c; c = c->next_sibling, ++i) {
        if (i == index) return c;
    }
    return nullptr;
}

uint32_t mc_yaml_count(const mc_yaml_node* node) {
    if (!node) return 0;
    uint32_t n = 0;
    for (const mc_yaml_node* c = node->first_child; c; c = c->next_sibling) ++n;
    return n;
}

const mc_yaml_node* mc_yaml_get(const mc_yaml_node* map, const char* key) {
    if (!map || !key || map->type != MC_YAML_MAP) return nullptr;
    for (const mc_yaml_node* c = map->first_child; c; c = c->next_sibling) {
        if (strcmp(c->key, key) == 0) return c;
    }
    return nullptr;
}

int mc_yaml_type(const mc_yaml_node* node) {
    return node ? (int)node->type : MC_YAML_NULL;
}

const char* mc_yaml_key(const mc_yaml_node* node) { return node ? node->key : ""; }

const char* mc_yaml_text(const mc_yaml_node* node) {
    if (!node) return nullptr;
    switch (node->type) {
        case MC_YAML_BOOL:
        case MC_YAML_INT:
        case MC_YAML_FLOAT:
        case MC_YAML_STRING:
            return node->value;
        default:
            return nullptr;
    }
}

int mc_yaml_bool_value(const mc_yaml_node* node, int* out) {
    if (!node) return 0;
    if (node->type == MC_YAML_BOOL) {
        if (out) *out = (strcmp(node->value, "true") == 0) ? 1 : 0;
        return 1;
    }
    if (node->type == MC_YAML_STRING) {
        const char* v = node->value;
        if (strcmp(v, "true") == 0 || strcmp(v, "yes") == 0 || strcmp(v, "on") == 0) {
            if (out) *out = 1;
            return 1;
        }
        if (strcmp(v, "false") == 0 || strcmp(v, "no") == 0 || strcmp(v, "off") == 0) {
            if (out) *out = 0;
            return 1;
        }
    }
    return 0;
}

int mc_yaml_int_value(const mc_yaml_node* node, long long* out) {
    if (!node) return 0;
    if (node->type == MC_YAML_BOOL) {
        if (out) *out = (strcmp(node->value, "true") == 0) ? 1 : 0;
        return 1;
    }
    if (node->type != MC_YAML_INT) return 0;
    const char* s = node->value;
    bool neg = false;
    if (*s == '+' || *s == '-') {
        neg = (*s == '-');
        ++s;
    }
    long long v = 0;
    if (s[0] == '0' && (s[1] == 'x' || s[1] == 'X')) {
        s += 2;
        while (*s) {
            const int h = hex_digit(*s);
            if (h < 0) return 0;
            v = v * 16 + h;
            ++s;
        }
    } else {
        while (*s >= '0' && *s <= '9') {
            v = v * 10 + (*s - '0');
            ++s;
        }
        if (*s != '\0') return 0;
    }
    if (out) *out = neg ? -v : v;
    return 1;
}

int mc_yaml_float_value(const mc_yaml_node* node, double* out) {
    if (!node) return 0;
    if (node->type != MC_YAML_FLOAT && node->type != MC_YAML_INT) return 0;
    char* end = nullptr;
    const double v = strtod(node->value, &end);
    if (end == node->value || (end && *end != '\0')) return 0;
    if (out) *out = v;
    return 1;
}

// ---------------------------------------------------------------- 兼容查询

const char* mc_yaml_scalar(const mc_yaml_doc* doc, const char* key) {
    if (!doc || !key) return nullptr;
    const mc_yaml_node* root = mc_yaml_root(doc);
    const mc_yaml_node* n = mc_yaml_get(root, key);
    if (!n) return nullptr;
    return mc_yaml_text(n);
}

uint32_t mc_yaml_item_count(const mc_yaml_doc* doc, const char* key) {
    if (!doc || !key) return 0;
    const mc_yaml_node* root = mc_yaml_root(doc);
    const mc_yaml_node* n = mc_yaml_get(root, key);
    return n ? mc_yaml_count(n) : 0;
}

const char* mc_yaml_item(const mc_yaml_doc* doc, const char* key, uint32_t index) {
    if (!doc || !key) return nullptr;
    const mc_yaml_node* root = mc_yaml_root(doc);
    const mc_yaml_node* n = mc_yaml_get(root, key);
    if (!n) return nullptr;
    const mc_yaml_node* item = mc_yaml_child(n, index);
    return item ? mc_yaml_text(item) : nullptr;
}
