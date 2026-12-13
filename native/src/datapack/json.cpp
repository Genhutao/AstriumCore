// ============================================================================
//  datapack / 最小 JSON 解析器实现
//
//  手写递归下降：value = object | array | string | number | true | false | null。
//  所有偏移都在 size_t 里推进，读取前先判 [i_, i_+need) 在 len_ 内，
//  因此任意截断/垃圾输入只会得到错误码，不会越界。
// ============================================================================
#include "json.h"

#include <charconv>
#include <cstdio>
#include <cstring>
#include <new>
#include <string>
#include <vector>

namespace {

struct JsonNode {
    int                     kind    = MC_JSON_KIND_NULL;
    bool                    boolean = false;
    double                  number  = 0.0;
    std::string             text;      // string 值
    std::vector<int>        children;  // array 元素 / object 值
    std::vector<std::string> keys;     // object 键（与 children 一一对应）
};

// 把 Unicode 码点按 UTF-8 追加到 out。
void append_utf8(unsigned cp, std::string& out) {
    if (cp <= 0x7Fu) {
        out.push_back(static_cast<char>(cp));
    } else if (cp <= 0x7FFu) {
        out.push_back(static_cast<char>(0xC0u | (cp >> 6)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp <= 0xFFFFu) {
        out.push_back(static_cast<char>(0xE0u | (cp >> 12)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else {
        out.push_back(static_cast<char>(0xF0u | (cp >> 18)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 12) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    }
}

bool is_digit(char c) { return c >= '0' && c <= '9'; }

bool is_hex(char c) {
    return is_digit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
}

unsigned hex_value(char c) {
    if (c >= '0' && c <= '9') return static_cast<unsigned>(c - '0');
    if (c >= 'a' && c <= 'f') return static_cast<unsigned>(c - 'a') + 10u;
    return static_cast<unsigned>(c - 'A') + 10u;
}

// ---------------------------------------------------------------- 递归下降解析器
class Parser {
public:
    Parser(const char* data, size_t len, std::vector<JsonNode>& nodes)
        : data_(data), len_(len), pos_(0), nodes_(nodes) {}

    bool run(int& root) {
        // 容忍 UTF-8 BOM（部分工具写出的 datapack 带 BOM）
        if (len_ >= 3u && static_cast<unsigned char>(data_[0]) == 0xEF &&
            static_cast<unsigned char>(data_[1]) == 0xBB &&
            static_cast<unsigned char>(data_[2]) == 0xBF) {
            pos_ = 3u;
        }
        skip_ws();
        if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unexpected end of input");
        int index = -1;
        if (!parse_value(0, index)) return false;
        skip_ws();
        if (pos_ != len_) return fail(MC_JSON_ERR_SYNTAX, "trailing characters after JSON value");
        root = index;
        return true;
    }

    int         error() const { return error_; }
    size_t      offset() const { return pos_; }
    const std::string& message() const { return message_; }

private:
    bool fail(int code, const char* message) {
        if (error_ == MC_JSON_OK) {
            error_ = code;
            message_ = message;
        }
        return false;
    }

    void skip_ws() {
        while (pos_ < len_) {
            const char c = data_[pos_];
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                ++pos_;
            } else {
                break;
            }
        }
    }

    int add_node(const JsonNode& node) {
        const int index = static_cast<int>(nodes_.size());
        nodes_.push_back(node);
        return index;
    }

    bool parse_value(int depth, int& out) {
        if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unexpected end of input");
        switch (data_[pos_]) {
            case '{': return parse_object(depth, out);
            case '[': return parse_array(depth, out);
            case '"': {
                JsonNode node;
                node.kind = MC_JSON_KIND_STRING;
                if (!parse_string(node.text)) return false;
                out = add_node(node);
                return true;
            }
            case 't':
                if (!expect_literal("true")) return false;
                {
                    JsonNode node;
                    node.kind    = MC_JSON_KIND_BOOL;
                    node.boolean = true;
                    out = add_node(node);
                }
                return true;
            case 'f':
                if (!expect_literal("false")) return false;
                {
                    JsonNode node;
                    node.kind    = MC_JSON_KIND_BOOL;
                    node.boolean = false;
                    out = add_node(node);
                }
                return true;
            case 'n':
                if (!expect_literal("null")) return false;
                {
                    JsonNode node;
                    node.kind = MC_JSON_KIND_NULL;
                    out = add_node(node);
                }
                return true;
            default:
                if (data_[pos_] == '-' || is_digit(data_[pos_])) return parse_number(out);
                return fail(MC_JSON_ERR_SYNTAX, "unexpected character while parsing value");
        }
    }

    bool expect_literal(const char* literal) {
        const size_t n = std::strlen(literal);
        if (len_ - pos_ < n) return fail(MC_JSON_ERR_TRUNCATED, "unexpected end of input");
        if (std::memcmp(data_ + pos_, literal, n) != 0) {
            return fail(MC_JSON_ERR_SYNTAX, "invalid literal (expected true/false/null)");
        }
        pos_ += n;
        return true;
    }

    bool parse_object(int depth, int& out) {
        if (depth >= MC_JSON_MAX_DEPTH) {
            return fail(MC_JSON_ERR_DEPTH, "maximum JSON nesting depth exceeded");
        }
        ++pos_; // '{'
        JsonNode node;
        node.kind    = MC_JSON_KIND_OBJECT;
        const int index = add_node(node);
        skip_ws();
        if (pos_ < len_ && data_[pos_] == '}') {
            ++pos_;
            out = index;
            return true;
        }
        for (;;) {
            skip_ws();
            if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unterminated object");
            if (data_[pos_] != '"') return fail(MC_JSON_ERR_SYNTAX, "expected string key");
            std::string key;
            if (!parse_string(key)) return false;
            skip_ws();
            if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unterminated object");
            if (data_[pos_] != ':') return fail(MC_JSON_ERR_SYNTAX, "expected ':' after key");
            ++pos_;
            skip_ws();
            int child = -1;
            if (!parse_value(depth + 1, child)) return false;
            nodes_[static_cast<size_t>(index)].keys.push_back(std::move(key));
            nodes_[static_cast<size_t>(index)].children.push_back(child);
            skip_ws();
            if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unterminated object");
            if (data_[pos_] == ',') {
                ++pos_;
                continue;
            }
            if (data_[pos_] == '}') {
                ++pos_;
                out = index;
                return true;
            }
            return fail(MC_JSON_ERR_SYNTAX, "expected ',' or '}' in object");
        }
    }

    bool parse_array(int depth, int& out) {
        if (depth >= MC_JSON_MAX_DEPTH) {
            return fail(MC_JSON_ERR_DEPTH, "maximum JSON nesting depth exceeded");
        }
        ++pos_; // '['
        JsonNode node;
        node.kind    = MC_JSON_KIND_ARRAY;
        const int index = add_node(node);
        skip_ws();
        if (pos_ < len_ && data_[pos_] == ']') {
            ++pos_;
            out = index;
            return true;
        }
        for (;;) {
            skip_ws();
            int child = -1;
            if (!parse_value(depth + 1, child)) return false;
            nodes_[static_cast<size_t>(index)].children.push_back(child);
            skip_ws();
            if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unterminated array");
            if (data_[pos_] == ',') {
                ++pos_;
                continue;
            }
            if (data_[pos_] == ']') {
                ++pos_;
                out = index;
                return true;
            }
            return fail(MC_JSON_ERR_SYNTAX, "expected ',' or ']' in array");
        }
    }

    bool parse_string(std::string& out) {
        ++pos_; // '"'
        out.clear();
        for (;;) {
            if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unterminated string");
            const unsigned char c = static_cast<unsigned char>(data_[pos_++]);
            if (c == '"') return true;
            if (c == '\\') {
                if (!parse_escape(out)) return false;
                continue;
            }
            if (c < 0x20u) return fail(MC_JSON_ERR_SYNTAX, "control character in string");
            out.push_back(static_cast<char>(c));
        }
    }

    bool parse_escape(std::string& out) {
        if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "unterminated escape");
        const char e = data_[pos_++];
        switch (e) {
            case '"':  out.push_back('"');  return true;
            case '\\': out.push_back('\\'); return true;
            case '/':  out.push_back('/');  return true;
            case 'b':  out.push_back('\b'); return true;
            case 'f':  out.push_back('\f'); return true;
            case 'n':  out.push_back('\n'); return true;
            case 'r':  out.push_back('\r'); return true;
            case 't':  out.push_back('\t'); return true;
            case 'u':  return parse_unicode_escape(out);
            default:
                return fail(MC_JSON_ERR_ESCAPE, "invalid escape sequence");
        }
    }

    bool read_hex4(unsigned& cp) {
        if (len_ - pos_ < 4u) return fail(MC_JSON_ERR_TRUNCATED, "truncated \\u escape");
        unsigned value = 0u;
        for (int k = 0; k < 4; ++k) {
            const char c = data_[pos_ + static_cast<size_t>(k)];
            if (!is_hex(c)) return fail(MC_JSON_ERR_ESCAPE, "invalid \\u escape (non-hex digit)");
            value = (value << 4) | hex_value(c);
        }
        pos_ += 4u;
        cp = value;
        return true;
    }

    bool parse_unicode_escape(std::string& out) {
        unsigned cp = 0u;
        if (!read_hex4(cp)) return false;
        if (cp >= 0xD800u && cp <= 0xDBFFu) { // 高代理项，必须跟低代理项
            if (len_ - pos_ < 2u || data_[pos_] != '\\' || data_[pos_ + 1u] != 'u') {
                return fail(MC_JSON_ERR_ESCAPE, "unpaired high surrogate in \\u escape");
            }
            pos_ += 2u;
            unsigned low = 0u;
            if (!read_hex4(low)) return false;
            if (low < 0xDC00u || low > 0xDFFFu) {
                return fail(MC_JSON_ERR_ESCAPE, "invalid low surrogate in \\u escape");
            }
            cp = 0x10000u + ((cp - 0xD800u) << 10) + (low - 0xDC00u);
        } else if (cp >= 0xDC00u && cp <= 0xDFFFu) {
            return fail(MC_JSON_ERR_ESCAPE, "unexpected low surrogate in \\u escape");
        }
        append_utf8(cp, out);
        return true;
    }

    bool parse_number(int& out) {
        const size_t start = pos_;
        if (data_[pos_] == '-') {
            ++pos_;
            if (pos_ >= len_) return fail(MC_JSON_ERR_TRUNCATED, "truncated number");
        }
        if (data_[pos_] == '0') {
            ++pos_;
        } else if (data_[pos_] >= '1' && data_[pos_] <= '9') {
            ++pos_;
            while (pos_ < len_ && is_digit(data_[pos_])) ++pos_;
        } else {
            return fail(MC_JSON_ERR_SYNTAX, "invalid number (leading zero or no digits)");
        }
        if (pos_ < len_ && data_[pos_] == '.') {
            ++pos_;
            if (pos_ >= len_ || !is_digit(data_[pos_])) {
                return fail(MC_JSON_ERR_SYNTAX, "invalid number (missing fraction digits)");
            }
            while (pos_ < len_ && is_digit(data_[pos_])) ++pos_;
        }
        if (pos_ < len_ && (data_[pos_] == 'e' || data_[pos_] == 'E')) {
            ++pos_;
            if (pos_ < len_ && (data_[pos_] == '+' || data_[pos_] == '-')) ++pos_;
            if (pos_ >= len_ || !is_digit(data_[pos_])) {
                return fail(MC_JSON_ERR_SYNTAX, "invalid number (missing exponent digits)");
            }
            while (pos_ < len_ && is_digit(data_[pos_])) ++pos_;
        }
        double value = 0.0;
        const auto result = std::from_chars(data_ + start, data_ + pos_, value);
        if (result.ec != std::errc() || result.ptr != data_ + pos_) {
            return fail(MC_JSON_ERR_SYNTAX, "number out of range");
        }
        JsonNode node;
        node.kind   = MC_JSON_KIND_NUMBER;
        node.number = value;
        out = add_node(node);
        return true;
    }

    const char*             data_;
    size_t                  len_;
    size_t                  pos_;
    std::vector<JsonNode>&  nodes_;
    int                     error_ = MC_JSON_OK;
    std::string             message_;
};

} // namespace

// ---------------------------------------------------------------------------
//  C ABI（类型在头文件里是 extern "C" 的不完整类型，这里给出唯一定义）
// ---------------------------------------------------------------------------

struct mc_json_doc {
    std::vector<JsonNode> nodes;
    int                   root = -1;
    char                  error[512] = {};
};

namespace {

const JsonNode* node_at(const mc_json_doc* doc, int node) {
    if (!doc || node < 0) return nullptr;
    const size_t index = static_cast<size_t>(node);
    if (index >= doc->nodes.size()) return nullptr;
    return &doc->nodes[index];
}

} // namespace

int mc_json_parse(const char* data, size_t len, mc_json_doc** out_doc) {
    if (out_doc) *out_doc = nullptr;
    if (!data || !out_doc) return MC_JSON_ERR_ARG;
    if (len > MC_JSON_MAX_BYTES) return MC_JSON_ERR_SIZE;

    mc_json_doc* doc = new (std::nothrow) mc_json_doc();
    if (!doc) return MC_JSON_ERR_MEMORY;

    Parser parser(data, len, doc->nodes);
    try {
        int root = -1;
        if (!parser.run(root)) {
            const int code = parser.error();
            std::snprintf(doc->error, sizeof(doc->error),
                          "JSON error at offset %zu: %s", parser.offset(),
                          parser.message().c_str());
            *out_doc = doc;
            return code;
        }
        doc->root = root;
        *out_doc = doc;
        return MC_JSON_OK;
    } catch (const std::bad_alloc&) {
        std::snprintf(doc->error, sizeof(doc->error), "JSON error: out of memory");
        *out_doc = doc;
        return MC_JSON_ERR_MEMORY;
    } catch (...) {
        std::snprintf(doc->error, sizeof(doc->error), "JSON error: internal failure");
        *out_doc = doc;
        return MC_JSON_ERR_SYNTAX;
    }
}

void mc_json_free(mc_json_doc* doc) {
    delete doc;
}

const char* mc_json_error(const mc_json_doc* doc) {
    return doc ? doc->error : "";
}

int mc_json_root(const mc_json_doc* doc) {
    return doc ? doc->root : -1;
}

int mc_json_kind(const mc_json_doc* doc, int node) {
    const JsonNode* n = node_at(doc, node);
    return n ? n->kind : -1;
}

int mc_json_bool(const mc_json_doc* doc, int node) {
    const JsonNode* n = node_at(doc, node);
    return (n && n->kind == MC_JSON_KIND_BOOL) ? (n->boolean ? 1 : 0) : 0;
}

double mc_json_number(const mc_json_doc* doc, int node) {
    const JsonNode* n = node_at(doc, node);
    return (n && n->kind == MC_JSON_KIND_NUMBER) ? n->number : 0.0;
}

const char* mc_json_string(const mc_json_doc* doc, int node) {
    const JsonNode* n = node_at(doc, node);
    return (n && n->kind == MC_JSON_KIND_STRING) ? n->text.c_str() : nullptr;
}

int mc_json_array_size(const mc_json_doc* doc, int node) {
    const JsonNode* n = node_at(doc, node);
    if (!n || n->kind != MC_JSON_KIND_ARRAY) return -1;
    return static_cast<int>(n->children.size());
}

int mc_json_array_at(const mc_json_doc* doc, int node, int index) {
    const JsonNode* n = node_at(doc, node);
    if (!n || n->kind != MC_JSON_KIND_ARRAY || index < 0) return -1;
    const size_t idx = static_cast<size_t>(index);
    if (idx >= n->children.size()) return -1;
    return n->children[idx];
}

int mc_json_object_size(const mc_json_doc* doc, int node) {
    const JsonNode* n = node_at(doc, node);
    if (!n || n->kind != MC_JSON_KIND_OBJECT) return -1;
    return static_cast<int>(n->children.size());
}

const char* mc_json_object_key(const mc_json_doc* doc, int node, int index) {
    const JsonNode* n = node_at(doc, node);
    if (!n || n->kind != MC_JSON_KIND_OBJECT || index < 0) return nullptr;
    const size_t idx = static_cast<size_t>(index);
    if (idx >= n->keys.size()) return nullptr;
    return n->keys[idx].c_str();
}

int mc_json_object_at(const mc_json_doc* doc, int node, int index) {
    const JsonNode* n = node_at(doc, node);
    if (!n || n->kind != MC_JSON_KIND_OBJECT || index < 0) return -1;
    const size_t idx = static_cast<size_t>(index);
    if (idx >= n->children.size()) return -1;
    return n->children[idx];
}

int mc_json_object_get(const mc_json_doc* doc, int node, const char* key) {
    const JsonNode* n = node_at(doc, node);
    if (!n || n->kind != MC_JSON_KIND_OBJECT || !key) return -1;
    for (size_t i = n->keys.size(); i > 0; --i) {
        if (n->keys[i - 1] == key) return n->children[i - 1];
    }
    return -1;
}
