// ============================================================================
//  通用 NBT 树实现（P11-1）
//  契约：docs/contracts/anvil-write-v1.md §3.1
//
//  设计：
//  - 一个节点 = kind + name + 统一 payload + children；
//    Compound 的子节点各自带名字（name 存在子节点上），List 的元素共用父节点的
//    elem_kind（空 List 也需要保留原始 elem_kind，才能 parse→serialize 逐字节可逆）。
//  - 整数统一存 int64（Byte/Short/Int 符号扩展），Float/Double 存原始位模式
//    （fbits），ByteArray 存字节，IntArray/LongArray 存 int64；序列化时按原类型
//    收窄回原宽度。因此负数、NaN 位模式、超长字符串都不会在往返中改变。
//  - 不做全局状态；分配 new/delete 成对。解析失败只返回 false/nullptr，
//    不把异常抛过 C 边界（C 边界处 try/catch 兜底）。
//  - 防御损坏文件：深度上限、元素数上限、数组长度按剩余字节数校验，
//    避免巨额分配；不设全局可变状态。
// ============================================================================
#include "nbt.h"

#include <cstdint>
#include <cstring>
#include <memory>
#include <string>
#include <utility>
#include <vector>

#include "miniz.h"

struct mc_nbt_tag {
    std::uint8_t kind = 0;       // MC_NBT_*；0=End（只会出现在空 List 的 elem_kind）
    std::uint8_t elem_kind = 0;  // 仅 List 使用：元素类型
    std::string name;            // Compound 子项名；List 元素为空
    std::int64_t inum = 0;       // Byte/Short/Int/Long（符号扩展后的值）
    std::uint64_t fbits = 0;     // Float（低 32 位）/ Double 的原始位模式
    std::string str;             // String 载荷（原始字节，按 u16 长度写出）
    std::vector<std::uint8_t> bytes;   // ByteArray
    std::vector<std::int64_t> longs;   // IntArray / LongArray
    std::vector<mc_nbt_tag> children;  // List 元素 / Compound 子项
};

namespace {

// NBT 最大嵌套深度（Minecraft 亦用 512），防御恶意/损坏文件打爆栈。
constexpr std::size_t kMaxDepth = 512;
// 防御损坏文件导致的巨额分配。
constexpr std::int64_t kMaxElements = INT64_C(1) << 26;

// ------------------------------------------------------------------ 大端读
class Reader {
public:
    Reader(const std::uint8_t* data, std::size_t size) : p_(data), len_(size) {}

    bool ok() const { return ok_; }
    std::size_t remaining() const { return ok_ ? (len_ - pos_) : 0; }

    bool need(std::size_t n) {
        if (!ok_) {
            return false;
        }
        if (n > len_ - pos_) {
            ok_ = false;
            return false;
        }
        return true;
    }

    std::uint8_t u8() {
        if (!need(1)) {
            return 0;
        }
        return p_[pos_++];
    }

    std::uint16_t u16() {
        if (!need(2)) {
            return 0;
        }
        const std::uint16_t v =
            static_cast<std::uint16_t>((static_cast<std::uint16_t>(p_[pos_]) << 8) |
                                       static_cast<std::uint16_t>(p_[pos_ + 1]));
        pos_ += 2;
        return v;
    }

    std::uint32_t u32() {
        if (!need(4)) {
            return 0;
        }
        const std::uint32_t v = (static_cast<std::uint32_t>(p_[pos_]) << 24) |
                                (static_cast<std::uint32_t>(p_[pos_ + 1]) << 16) |
                                (static_cast<std::uint32_t>(p_[pos_ + 2]) << 8) |
                                static_cast<std::uint32_t>(p_[pos_ + 3]);
        pos_ += 4;
        return v;
    }

    std::uint64_t u64() {
        const std::uint64_t hi = static_cast<std::uint64_t>(u32());
        const std::uint64_t lo = static_cast<std::uint64_t>(u32());
        return (hi << 32) | lo;
    }

    bool read_bytes(std::uint8_t* dst, std::size_t n) {
        if (!need(n)) {
            return false;
        }
        if (n != 0) {
            std::memcpy(dst, p_ + pos_, n);
        }
        pos_ += n;
        return true;
    }

private:
    const std::uint8_t* p_;
    std::size_t len_;
    std::size_t pos_ = 0;
    bool ok_ = true;
};

// ------------------------------------------------------------------ 大端写
// 两遍式：先以 out=nullptr 计数（cap 传 SIZE_MAX），再真实写出。
class Writer {
public:
    Writer(std::uint8_t* out, std::size_t cap) : out_(out), cap_(cap) {}

    bool ok() const { return ok_; }
    std::size_t pos() const { return pos_; }

    void raw(const void* src, std::size_t n) {
        if (!ok_) {
            return;
        }
        // 不变式：pos_ <= cap_。pos_ + n 溢出也在这里被拦截。
        if (n > cap_ - pos_) {
            ok_ = false;
            return;
        }
        if (out_ != nullptr && n != 0) {
            std::memcpy(out_ + pos_, src, n);
        }
        pos_ += n;
    }

    void u8(std::uint8_t v) { raw(&v, 1); }

    void u16(std::uint16_t v) {
        const std::uint8_t b[2] = {static_cast<std::uint8_t>(v >> 8),
                                   static_cast<std::uint8_t>(v)};
        raw(b, sizeof(b));
    }

    void u32(std::uint32_t v) {
        const std::uint8_t b[4] = {static_cast<std::uint8_t>(v >> 24),
                                   static_cast<std::uint8_t>(v >> 16),
                                   static_cast<std::uint8_t>(v >> 8),
                                   static_cast<std::uint8_t>(v)};
        raw(b, sizeof(b));
    }

    void u64(std::uint64_t v) {
        u32(static_cast<std::uint32_t>(v >> 32));
        u32(static_cast<std::uint32_t>(v));
    }

    void i32(std::int32_t v) { u32(static_cast<std::uint32_t>(v)); }

private:
    std::uint8_t* out_;
    std::size_t cap_;
    std::size_t pos_ = 0;
    bool ok_ = true;
};

// ------------------------------------------------------------------ 字符串
// NBT 字符串长度是 u16（wire format 限制 65535 字节）。
bool read_string(Reader& r, std::string& out) {
    const std::uint16_t n = r.u16();
    if (!r.ok()) {
        return false;
    }
    out.resize(n);
    return r.read_bytes(reinterpret_cast<std::uint8_t*>(out.data()), n);
}

bool write_string(Writer& w, const std::string& s) {
    if (s.size() > 0xFFFFU) {
        return false;
    }
    w.u16(static_cast<std::uint16_t>(s.size()));
    w.raw(s.data(), s.size());
    return w.ok();
}

// ------------------------------------------------------------------ 解析
bool read_payload(Reader& r, mc_nbt_tag& out, std::uint8_t kind,
                  std::size_t depth) {
    if (depth > kMaxDepth) {
        return false;
    }
    out.kind = kind;
    switch (kind) {
    case MC_NBT_BYTE:
        out.inum = static_cast<std::int64_t>(static_cast<std::int8_t>(r.u8()));
        return r.ok();
    case MC_NBT_SHORT:
        out.inum = static_cast<std::int64_t>(static_cast<std::int16_t>(r.u16()));
        return r.ok();
    case MC_NBT_INT:
        out.inum = static_cast<std::int64_t>(static_cast<std::int32_t>(r.u32()));
        return r.ok();
    case MC_NBT_LONG:
        out.inum = static_cast<std::int64_t>(r.u64());
        return r.ok();
    case MC_NBT_FLOAT:
        out.fbits = static_cast<std::uint64_t>(r.u32());
        return r.ok();
    case MC_NBT_DOUBLE:
        out.fbits = r.u64();
        return r.ok();
    case MC_NBT_BYTE_ARRAY: {
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!r.ok() || n < 0) {
            return false;
        }
        const std::size_t un = static_cast<std::size_t>(n);
        if (un > r.remaining()) {
            return false;
        }
        out.bytes.resize(un);
        return r.read_bytes(out.bytes.data(), un);
    }
    case MC_NBT_STRING:
        return read_string(r, out.str);
    case MC_NBT_LIST: {
        const std::uint8_t elem_kind = r.u8();
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!r.ok() || n < 0) {
            return false;
        }
        const std::size_t un = static_cast<std::size_t>(n);
        // 每个元素至少 1 字节，长度不得超过剩余字节数。
        if (static_cast<std::int64_t>(n) > kMaxElements || un > r.remaining()) {
            return false;
        }
        out.elem_kind = elem_kind;
        out.children.reserve(un);
        for (std::size_t i = 0; i < un; ++i) {
            mc_nbt_tag child;
            if (!read_payload(r, child, elem_kind, depth + 1)) {
                return false;
            }
            out.children.push_back(std::move(child));
        }
        return r.ok();
    }
    case MC_NBT_COMPOUND: {
        for (;;) {
            const std::uint8_t child_kind = r.u8();
            if (!r.ok()) {
                return false;
            }
            if (child_kind == MC_NBT_END) {
                break; // Compound 以 End 终止
            }
            if (child_kind > MC_NBT_LONG_ARRAY) {
                return false; // 未知 tag 类型
            }
            if (out.children.size() >= static_cast<std::size_t>(kMaxElements)) {
                return false;
            }
            std::string child_name;
            if (!read_string(r, child_name)) {
                return false;
            }
            mc_nbt_tag child;
            child.name = std::move(child_name);
            if (!read_payload(r, child, child_kind, depth + 1)) {
                return false;
            }
            out.children.push_back(std::move(child));
        }
        return true;
    }
    case MC_NBT_INT_ARRAY: {
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!r.ok() || n < 0) {
            return false;
        }
        const std::size_t un = static_cast<std::size_t>(n);
        if (static_cast<std::int64_t>(n) > kMaxElements ||
            un > r.remaining() / 4U) {
            return false;
        }
        out.longs.reserve(un);
        for (std::size_t i = 0; i < un; ++i) {
            out.longs.push_back(
                static_cast<std::int64_t>(static_cast<std::int32_t>(r.u32())));
        }
        return r.ok();
    }
    case MC_NBT_LONG_ARRAY: {
        const std::int32_t n = static_cast<std::int32_t>(r.u32());
        if (!r.ok() || n < 0) {
            return false;
        }
        const std::size_t un = static_cast<std::size_t>(n);
        if (static_cast<std::int64_t>(n) > kMaxElements ||
            un > r.remaining() / 8U) {
            return false;
        }
        out.longs.reserve(un);
        for (std::size_t i = 0; i < un; ++i) {
            out.longs.push_back(static_cast<std::int64_t>(r.u64()));
        }
        return r.ok();
    }
    default:
        return false; // End 不能作为 payload；未知类型同样失败
    }
}

// ------------------------------------------------------------------ 序列化
bool write_payload(Writer& w, const mc_nbt_tag& t, std::size_t depth);

// P3-02：预序列化子树的内部 kind 在 wire 上一律按 Compound 输出。
std::uint8_t wire_kind_of(std::uint8_t kind) {
    return (kind == MC_NBT_RAW_COMPOUND)
               ? static_cast<std::uint8_t>(MC_NBT_COMPOUND)
               : kind;
}

bool write_named(Writer& w, const mc_nbt_tag& t, std::size_t depth) {
    if (depth > kMaxDepth) {
        return false;
    }
    w.u8(wire_kind_of(t.kind)); // type
    if (!write_string(w, t.name)) {
        return false;
    }
    return write_payload(w, t, depth);
}

bool write_payload(Writer& w, const mc_nbt_tag& t, std::size_t depth) {
    if (depth > kMaxDepth) {
        return false;
    }
    switch (t.kind) {
    case MC_NBT_BYTE:
        w.u8(static_cast<std::uint8_t>(static_cast<std::uint64_t>(t.inum)));
        return w.ok();
    case MC_NBT_SHORT:
        w.u16(static_cast<std::uint16_t>(static_cast<std::uint64_t>(t.inum)));
        return w.ok();
    case MC_NBT_INT:
        w.u32(static_cast<std::uint32_t>(static_cast<std::uint64_t>(t.inum)));
        return w.ok();
    case MC_NBT_LONG:
        w.u64(static_cast<std::uint64_t>(t.inum));
        return w.ok();
    case MC_NBT_FLOAT:
        w.u32(static_cast<std::uint32_t>(t.fbits));
        return w.ok();
    case MC_NBT_DOUBLE:
        w.u64(t.fbits);
        return w.ok();
    case MC_NBT_BYTE_ARRAY: {
        if (t.bytes.size() > static_cast<std::size_t>(INT32_MAX)) {
            return false;
        }
        w.i32(static_cast<std::int32_t>(t.bytes.size()));
        w.raw(t.bytes.data(), t.bytes.size());
        return w.ok();
    }
    case MC_NBT_STRING:
        return write_string(w, t.str);
    case MC_NBT_LIST: {
        w.u8(t.elem_kind);
        if (t.children.size() > static_cast<std::size_t>(INT32_MAX)) {
            return false;
        }
        w.i32(static_cast<std::int32_t>(t.children.size()));
        for (const mc_nbt_tag& child : t.children) {
            if (child.kind != t.elem_kind) {
                return false; // List 元素类型必须单一
            }
            if (!write_payload(w, child, depth + 1)) {
                return false;
            }
        }
        return w.ok();
    }
    case MC_NBT_COMPOUND: {
        for (const mc_nbt_tag& child : t.children) {
            w.u8(wire_kind_of(child.kind));
            if (!write_string(w, child.name)) {
                return false;
            }
            if (!write_payload(w, child, depth + 1)) {
                return false;
            }
        }
        w.u8(MC_NBT_END);
        return w.ok();
    }
    case MC_NBT_INT_ARRAY: {
        if (t.longs.size() > static_cast<std::size_t>(INT32_MAX)) {
            return false;
        }
        w.i32(static_cast<std::int32_t>(t.longs.size()));
        for (const std::int64_t v : t.longs) {
            w.i32(static_cast<std::int32_t>(static_cast<std::uint64_t>(v)));
        }
        return w.ok();
    }
    case MC_NBT_LONG_ARRAY: {
        if (t.longs.size() > static_cast<std::size_t>(INT32_MAX)) {
            return false;
        }
        w.i32(static_cast<std::int32_t>(t.longs.size()));
        for (const std::int64_t v : t.longs) {
            w.u64(static_cast<std::uint64_t>(v));
        }
        return w.ok();
    }
    case MC_NBT_RAW_COMPOUND: {
        // P3-02：预序列化的 Compound 载荷，原样写（type/name 已由 write_named 写出）。
        w.raw(t.bytes.data(), t.bytes.size());
        return w.ok();
    }
    default:
        return false;
    }
}

// 计数模式：out 为 nullptr、cap 为 SIZE_MAX（只累加 pos，不写内存）。
bool measure_size(const mc_nbt_tag& root, std::size_t& out_size) {
    Writer measure(nullptr, static_cast<std::size_t>(-1));
    if (!write_named(measure, root, 0)) {
        return false;
    }
    out_size = measure.pos();
    return true;
}

// 构造节点（kind + 可选名字）。
mc_nbt_tag* alloc_tag(std::uint8_t kind, const char* name) {
    try {
        std::unique_ptr<mc_nbt_tag> tag(new mc_nbt_tag());
        tag->kind = kind;
        if (name != nullptr) {
            tag->name = name;
        }
        return tag.release();
    } catch (...) {
        return nullptr;
    }
}

// 按名字找 Compound 直接子项下标；未命中返回 children.size()。
std::size_t find_child_index(const mc_nbt_tag& parent, const char* name) {
    for (std::size_t i = 0; i < parent.children.size(); ++i) {
        if (parent.children[i].name == name) {
            return i;
        }
    }
    return parent.children.size();
}

} // namespace

// ============================================================================
//  契约 §3.1 接口
// ============================================================================
extern "C" mc_nbt_tag* mc_nbt_parse(const std::uint8_t* buf, std::size_t len) {
    if (buf == nullptr || len < 3) {
        return nullptr;
    }
    try {
        Reader r(buf, len);
        const std::uint8_t kind = r.u8();
        if (!r.ok() || kind != MC_NBT_COMPOUND) {
            return nullptr; // root 必须是 Compound
        }
        std::unique_ptr<mc_nbt_tag> root(new mc_nbt_tag());
        root->kind = kind;
        if (!read_string(r, root->name) || !read_payload(r, *root, kind, 0)) {
            return nullptr;
        }
        return root.release();
    } catch (...) {
        return nullptr;
    }
}

extern "C" size_t mc_nbt_serialize(const mc_nbt_tag* root, std::uint8_t* out,
                                   std::size_t cap) {
    if (root == nullptr || out == nullptr) {
        return 0;
    }
    try {
        std::size_t need = 0;
        if (!measure_size(*root, need) || cap < need) {
            return 0;
        }
        Writer w(out, cap);
        if (!write_named(w, *root, 0)) {
            return 0;
        }
        return w.pos();
    } catch (...) {
        return 0;
    }
}

extern "C" void mc_nbt_free(mc_nbt_tag* root) { delete root; }

extern "C" mc_nbt_tag* mc_nbt_find(mc_nbt_tag* parent, const char* name) {
    if (parent == nullptr || name == nullptr ||
        parent->kind != MC_NBT_COMPOUND) {
        return nullptr;
    }
    const std::size_t idx = find_child_index(*parent, name);
    if (idx >= parent->children.size()) {
        return nullptr;
    }
    return &parent->children[idx];
}

extern "C" int mc_nbt_remove(mc_nbt_tag* parent, const char* name) {
    if (parent == nullptr || name == nullptr ||
        parent->kind != MC_NBT_COMPOUND) {
        return 0;
    }
    const std::size_t idx = find_child_index(*parent, name);
    if (idx >= parent->children.size()) {
        return 0;
    }
    parent->children.erase(parent->children.begin() +
                           static_cast<std::ptrdiff_t>(idx));
    return 1;
}

// ============================================================================
//  只读辅助 API
// ============================================================================
extern "C" std::size_t mc_nbt_serialized_size(const mc_nbt_tag* root) {
    if (root == nullptr) {
        return 0;
    }
    try {
        std::size_t need = 0;
        if (!measure_size(*root, need)) {
            return 0;
        }
        return need;
    } catch (...) {
        return 0;
    }
}

extern "C" int mc_nbt_type(const mc_nbt_tag* t) {
    return t == nullptr ? static_cast<int>(MC_NBT_END)
                        : static_cast<int>(t->kind);
}

extern "C" const char* mc_nbt_name(const mc_nbt_tag* t) {
    return t == nullptr ? nullptr : t->name.c_str();
}

extern "C" std::size_t mc_nbt_count(const mc_nbt_tag* t) {
    if (t == nullptr) {
        return 0;
    }
    if (t->kind == MC_NBT_COMPOUND || t->kind == MC_NBT_LIST) {
        return t->children.size();
    }
    return 0;
}

extern "C" mc_nbt_tag* mc_nbt_at(mc_nbt_tag* parent, std::size_t index) {
    if (parent == nullptr) {
        return nullptr;
    }
    if (parent->kind != MC_NBT_COMPOUND && parent->kind != MC_NBT_LIST) {
        return nullptr;
    }
    if (index >= parent->children.size()) {
        return nullptr;
    }
    return &parent->children[index];
}

extern "C" std::int64_t mc_nbt_get_int(const mc_nbt_tag* t,
                                       std::int64_t fallback) {
    if (t == nullptr) {
        return fallback;
    }
    if (t->kind == MC_NBT_BYTE || t->kind == MC_NBT_SHORT ||
        t->kind == MC_NBT_INT || t->kind == MC_NBT_LONG) {
        return t->inum;
    }
    return fallback;
}

extern "C" double mc_nbt_get_double(const mc_nbt_tag* t, double fallback) {
    if (t == nullptr) {
        return fallback;
    }
    if (t->kind == MC_NBT_FLOAT) {
        const std::uint32_t bits = static_cast<std::uint32_t>(t->fbits);
        float f = 0.0F;
        std::memcpy(&f, &bits, sizeof(f));
        return static_cast<double>(f);
    }
    if (t->kind == MC_NBT_DOUBLE) {
        double d = 0.0;
        std::memcpy(&d, &t->fbits, sizeof(d));
        return d;
    }
    return fallback;
}

extern "C" const char* mc_nbt_get_string(const mc_nbt_tag* t) {
    if (t == nullptr || t->kind != MC_NBT_STRING) {
        return nullptr;
    }
    return t->str.c_str();
}

extern "C" std::size_t mc_nbt_array_len(const mc_nbt_tag* t) {
    if (t == nullptr) {
        return 0;
    }
    if (t->kind == MC_NBT_BYTE_ARRAY) {
        return t->bytes.size();
    }
    if (t->kind == MC_NBT_INT_ARRAY || t->kind == MC_NBT_LONG_ARRAY) {
        return t->longs.size();
    }
    return 0;
}

extern "C" std::int64_t mc_nbt_array_at(const mc_nbt_tag* t,
                                        std::size_t index,
                                        std::int64_t fallback) {
    if (t == nullptr) {
        return fallback;
    }
    if (t->kind == MC_NBT_BYTE_ARRAY) {
        if (index >= t->bytes.size()) {
            return fallback;
        }
        return static_cast<std::int64_t>(t->bytes[index]);
    }
    if (t->kind == MC_NBT_INT_ARRAY || t->kind == MC_NBT_LONG_ARRAY) {
        if (index >= t->longs.size()) {
            return fallback;
        }
        return t->longs[index];
    }
    return fallback;
}

extern "C" const std::uint8_t* mc_nbt_byte_array_data(const mc_nbt_tag* t,
                                                      std::size_t* out_len) {
    if (out_len != nullptr) {
        *out_len = 0;
    }
    if (t == nullptr || t->kind != MC_NBT_BYTE_ARRAY) {
        return nullptr;
    }
    if (out_len != nullptr) {
        *out_len = t->bytes.size();
    }
    return t->bytes.data();
}

// ============================================================================
//  构造/修改辅助 API
// ============================================================================
extern "C" mc_nbt_tag* mc_nbt_new_compound(const char* name) {
    return alloc_tag(MC_NBT_COMPOUND, name);
}

extern "C" mc_nbt_tag* mc_nbt_new_list(const char* name, int elem_type) {
    if (elem_type < MC_NBT_END || elem_type > MC_NBT_LONG_ARRAY) {
        return nullptr;
    }
    mc_nbt_tag* tag = alloc_tag(MC_NBT_LIST, name);
    if (tag == nullptr) {
        return nullptr;
    }
    tag->elem_kind = static_cast<std::uint8_t>(elem_type);
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_int(const char* name, std::int32_t value) {
    mc_nbt_tag* tag = alloc_tag(MC_NBT_INT, name);
    if (tag == nullptr) {
        return nullptr;
    }
    tag->inum = static_cast<std::int64_t>(value);
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_string(const char* name, const char* value) {
    mc_nbt_tag* tag = alloc_tag(MC_NBT_STRING, name);
    if (tag == nullptr) {
        return nullptr;
    }
    if (value != nullptr) {
        try {
            tag->str = value;
        } catch (...) {
            delete tag;
            return nullptr;
        }
    }
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_long_array(const char* name,
                                             const std::int64_t* values,
                                             std::size_t count) {
    if (values == nullptr && count != 0) {
        return nullptr;
    }
    mc_nbt_tag* tag = alloc_tag(MC_NBT_LONG_ARRAY, name);
    if (tag == nullptr) {
        return nullptr;
    }
    if (count != 0) {
        try {
            tag->longs.assign(values, values + count);
        } catch (...) {
            delete tag;
            return nullptr;
        }
    }
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_raw_compound(const char* name,
                                               const std::uint8_t* payload,
                                               std::size_t len) {
    if (payload == nullptr && len != 0) {
        return nullptr;
    }
    mc_nbt_tag* tag = alloc_tag(MC_NBT_RAW_COMPOUND, name);
    if (tag == nullptr) {
        return nullptr;
    }
    if (len != 0) {
        try {
            tag->bytes.assign(payload, payload + len);
        } catch (...) {
            delete tag;
            return nullptr;
        }
    }
    return tag;
}

extern "C" int mc_nbt_append(mc_nbt_tag* parent, mc_nbt_tag* child) {
    if (parent == nullptr || child == nullptr || child->kind == MC_NBT_END) {
        return 0;
    }
    try {
        if (parent->kind == MC_NBT_COMPOUND) {
            parent->children.push_back(std::move(*child));
            delete child;
            return 1;
        }
        if (parent->kind == MC_NBT_LIST) {
            if (!parent->children.empty() &&
                parent->elem_kind != child->kind) {
                return 0; // 元素类型必须单一
            }
            parent->elem_kind = child->kind;
            parent->children.push_back(std::move(*child));
            delete child;
            return 1;
        }
        return 0;
    } catch (...) {
        return 0;
    }
}

extern "C" int mc_nbt_set(mc_nbt_tag* parent, mc_nbt_tag* child) {
    if (parent == nullptr || child == nullptr ||
        parent->kind != MC_NBT_COMPOUND) {
        return 0;
    }
    const std::size_t idx = find_child_index(*parent, child->name.c_str());
    if (idx < parent->children.size()) {
        try {
            parent->children[idx] = std::move(*child);
            delete child;
            return 1;
        } catch (...) {
            return 0;
        }
    }
    return mc_nbt_append(parent, child);
}

// ============================================================================
//  全类型构造 / 标量改写（worldsave / playerdata / config_state 写路径共用）
// ============================================================================
extern "C" mc_nbt_tag* mc_nbt_new_byte(const char* name, std::int8_t value) {
    mc_nbt_tag* tag = alloc_tag(MC_NBT_BYTE, name);
    if (tag == nullptr) {
        return nullptr;
    }
    tag->inum = static_cast<std::int64_t>(value);
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_short(const char* name, std::int16_t value) {
    mc_nbt_tag* tag = alloc_tag(MC_NBT_SHORT, name);
    if (tag == nullptr) {
        return nullptr;
    }
    tag->inum = static_cast<std::int64_t>(value);
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_long(const char* name, std::int64_t value) {
    mc_nbt_tag* tag = alloc_tag(MC_NBT_LONG, name);
    if (tag == nullptr) {
        return nullptr;
    }
    tag->inum = value;
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_float(const char* name, float value) {
    mc_nbt_tag* tag = alloc_tag(MC_NBT_FLOAT, name);
    if (tag == nullptr) {
        return nullptr;
    }
    std::uint32_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    tag->fbits = static_cast<std::uint64_t>(bits);
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_double(const char* name, double value) {
    mc_nbt_tag* tag = alloc_tag(MC_NBT_DOUBLE, name);
    if (tag == nullptr) {
        return nullptr;
    }
    std::uint64_t bits = 0;
    std::memcpy(&bits, &value, sizeof(bits));
    tag->fbits = bits;
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_byte_array(const char* name, const std::uint8_t* data,
                                             std::size_t count) {
    if (data == nullptr && count != 0) {
        return nullptr;
    }
    if (count > static_cast<std::size_t>(INT32_MAX)) {
        return nullptr;
    }
    mc_nbt_tag* tag = alloc_tag(MC_NBT_BYTE_ARRAY, name);
    if (tag == nullptr) {
        return nullptr;
    }
    if (count != 0) {
        try {
            tag->bytes.assign(data, data + count);
        } catch (...) {
            delete tag;
            return nullptr;
        }
    }
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_int_array(const char* name, const std::int32_t* values,
                                            std::size_t count) {
    if (values == nullptr && count != 0) {
        return nullptr;
    }
    if (count > static_cast<std::size_t>(INT32_MAX)) {
        return nullptr;
    }
    mc_nbt_tag* tag = alloc_tag(MC_NBT_INT_ARRAY, name);
    if (tag == nullptr) {
        return nullptr;
    }
    if (count != 0) {
        try {
            tag->longs.reserve(count);
            for (std::size_t i = 0; i < count; ++i) {
                tag->longs.push_back(static_cast<std::int64_t>(values[i]));
            }
        } catch (...) {
            delete tag;
            return nullptr;
        }
    }
    return tag;
}

extern "C" mc_nbt_tag* mc_nbt_new_integer(const char* name, int kind,
                                          std::int64_t value) {
    switch (kind) {
    case MC_NBT_BYTE:
        if (value < INT8_MIN || value > INT8_MAX) {
            return nullptr;
        }
        return mc_nbt_new_byte(name, static_cast<std::int8_t>(value));
    case MC_NBT_SHORT:
        if (value < INT16_MIN || value > INT16_MAX) {
            return nullptr;
        }
        return mc_nbt_new_short(name, static_cast<std::int16_t>(value));
    case MC_NBT_INT:
        if (value < INT32_MIN || value > INT32_MAX) {
            return nullptr;
        }
        return mc_nbt_new_int(name, static_cast<std::int32_t>(value));
    case MC_NBT_LONG:
        return mc_nbt_new_long(name, value);
    default:
        return nullptr;
    }
}

extern "C" int mc_nbt_set_int(mc_nbt_tag* t, std::int64_t value) {
    if (t == nullptr) {
        return 0;
    }
    switch (t->kind) {
    case MC_NBT_BYTE:
        if (value < INT8_MIN || value > INT8_MAX) {
            return 0;
        }
        break;
    case MC_NBT_SHORT:
        if (value < INT16_MIN || value > INT16_MAX) {
            return 0;
        }
        break;
    case MC_NBT_INT:
        if (value < INT32_MIN || value > INT32_MAX) {
            return 0;
        }
        break;
    case MC_NBT_LONG:
        break;
    default:
        return 0;
    }
    t->inum = value;
    return 1;
}

// ============================================================================
//  C++ 辅助：序列化 / 压缩 / 解压（唯一实现，所有调用方委托到这里）
// ============================================================================
namespace mc_nbt {

mc_nbt_tag* clone(const mc_nbt_tag* source) {
    if (!source) return nullptr;
    try {
        return new mc_nbt_tag(*source);
    } catch (...) {
        return nullptr;
    }
}

bool edit_list(mc_nbt_tag* list, std::size_t index, mc_nbt_tag* child) noexcept {
    if (!list || list->kind != MC_NBT_LIST || index >= list->children.size()) return false;
    if (!child) {
        list->children.erase(list->children.begin() + static_cast<std::ptrdiff_t>(index));
    } else {
        if (child->kind != list->elem_kind || !child->name.empty()) return false;
        list->children[index] = std::move(*child);
        delete child;
    }
    return true;
}

bool serialize_to(const mc_nbt_tag* root, std::vector<std::uint8_t>& out) {
    out.clear();
    if (root == nullptr) {
        return false;
    }
    const std::size_t need = mc_nbt_serialized_size(root);
    if (need == 0) {
        return false;
    }
    try {
        out.resize(need);
    } catch (...) {
        return false;
    }
    if (mc_nbt_serialize(root, out.data(), out.size()) != need) {
        out.clear();
        return false;
    }
    return true;
}

bool serialize_unnamed_to(const mc_nbt_tag* root, std::vector<std::uint8_t>& out) {
    out.clear();
    std::vector<std::uint8_t> full;
    if (!serialize_to(root, full)) {
        return false;
    }
    // full = <type:1><name_len:2(=0)><payload>
    if (full.size() < 3U || full[0] != MC_NBT_COMPOUND || full[1] != 0U ||
        full[2] != 0U) {
        return false;  // 网络侧只写 Compound 根，且根名必须为空
    }
    try {
        out.reserve(full.size() - 2U);
        out.push_back(full[0]);
        out.insert(out.end(), full.begin() + 3, full.end());
    } catch (...) {
        out.clear();
        return false;
    }
    return true;
}

namespace {

// tinfl 流式解压到 vector（flags: 0=raw deflate，TINFL_FLAG_PARSE_ZLIB_HEADER=zlib）。
bool tinfl_to_vector(const std::uint8_t* src, std::size_t len, unsigned int flags,
                     std::vector<std::uint8_t>& out, std::string& err) {
    if (src == nullptr && len != 0) {
        err = "解压输入为空";
        return false;
    }
    if (len == 0) {
        err = flags == 0U ? "deflate 体为空" : "zlib 体为空";
        return false;
    }
    std::size_t out_len = 0;
    void* heap = tinfl_decompress_mem_to_heap(src, len, &out_len, flags);
    if (heap == nullptr) {
        err = flags == 0U ? "deflate 解压失败" : "zlib 解压失败";
        return false;
    }
    const auto* begin = static_cast<const std::uint8_t*>(heap);
    try {
        out.assign(begin, begin + out_len);
    } catch (...) {
        mz_free(heap);
        err = "内存不足";
        return false;
    }
    mz_free(heap);
    return true;
}

std::uint32_t le32_of(const std::uint8_t* p) {
    return static_cast<std::uint32_t>(p[0]) |
           (static_cast<std::uint32_t>(p[1]) << 8) |
           (static_cast<std::uint32_t>(p[2]) << 16) |
           (static_cast<std::uint32_t>(p[3]) << 24);
}

void put_le32(std::uint8_t* p, std::uint32_t v) {
    p[0] = static_cast<std::uint8_t>(v);
    p[1] = static_cast<std::uint8_t>(v >> 8);
    p[2] = static_cast<std::uint8_t>(v >> 16);
    p[3] = static_cast<std::uint8_t>(v >> 24);
}

}  // namespace

bool gzip_body_offset(const std::uint8_t* src, std::size_t len, std::size_t& body,
                      std::string& err) {
    constexpr std::size_t kHeaderMin = 10;
    constexpr std::size_t kTrailer = 8;  // CRC32 + ISIZE
    body = 0;
    if (src == nullptr) {
        err = "gzip 输入为空";
        return false;
    }
    if (len < kHeaderMin + kTrailer) {
        err = "gzip 太短（不足头+尾）";
        return false;
    }
    if (src[0] != 0x1F || src[1] != 0x8B) {
        err = "不是 gzip（magic 不是 1f 8b）";
        return false;
    }
    if (src[2] != 0x08) {
        err = "gzip 压缩方法不是 deflate";
        return false;
    }
    // FLG bit5-7 为 RFC 1952 保留位：写侧必须置 0，读侧不得因此拒绝（Java
    // GZIPInputStream 同样忽略）。历史上有的实现拒绝、有的接受，此处统一为接受。
    const std::uint8_t flg = src[3];
    std::size_t p = kHeaderMin;
    if ((flg & 0x04U) != 0U) {  // FEXTRA
        if (p + 2 > len) {
            err = "gzip FEXTRA 越界";
            return false;
        }
        const std::size_t xlen = static_cast<std::size_t>(src[p]) |
                                 (static_cast<std::size_t>(src[p + 1]) << 8);
        p += 2;
        if (p + xlen > len) {
            err = "gzip FEXTRA 越界";
            return false;
        }
        p += xlen;
    }
    if ((flg & 0x08U) != 0U) {  // FNAME（NUL 结尾）
        while (p < len && src[p] != 0) {
            ++p;
        }
        if (p >= len) {
            err = "gzip FNAME 未以 NUL 结尾";
            return false;
        }
        ++p;
    }
    if ((flg & 0x10U) != 0U) {  // FCOMMENT（NUL 结尾）
        while (p < len && src[p] != 0) {
            ++p;
        }
        if (p >= len) {
            err = "gzip FCOMMENT 未以 NUL 结尾";
            return false;
        }
        ++p;
    }
    if ((flg & 0x02U) != 0U) {  // FHCRC
        if (p + 2 > len) {
            err = "gzip 头越界（FHCRC）";
            return false;
        }
        p += 2;
    }
    if (p + kTrailer > len) {
        err = "gzip 缺尾部（CRC32/ISIZE）";
        return false;
    }
    if (len - p - kTrailer == 0) {
        err = "gzip 体为空（截断）";
        return false;
    }
    body = p;
    return true;
}

bool inflate_raw(const std::uint8_t* src, std::size_t len, std::vector<std::uint8_t>& out,
                 std::string& err) {
    return tinfl_to_vector(src, len, 0U, out, err);
}

bool inflate_zlib(const std::uint8_t* src, std::size_t len,
                  std::vector<std::uint8_t>& out, std::string& err) {
    return tinfl_to_vector(src, len, TINFL_FLAG_PARSE_ZLIB_HEADER, out, err);
}

bool gzip_decompress(const std::uint8_t* src, std::size_t len,
                     std::vector<std::uint8_t>& out, std::string& err) {
    out.clear();
    std::size_t body = 0;
    if (!gzip_body_offset(src, len, body, err)) {
        return false;
    }
    if (!inflate_raw(src + body, len - body - 8U, out, err)) {
        return false;
    }
    const std::uint32_t want_isize = le32_of(src + len - 4U);
    const std::uint32_t got_isize = static_cast<std::uint32_t>(out.size() & 0xFFFFFFFFU);
    if (want_isize != got_isize) {
        out.clear();
        err = "gzip ISIZE 与实际长度不一致";
        return false;
    }
    const std::uint32_t want_crc = le32_of(src + len - 8U);
    const std::uint32_t got_crc = static_cast<std::uint32_t>(
        mz_crc32(MZ_CRC32_INIT, out.data(), out.size()));
    if (want_crc != got_crc) {
        out.clear();
        err = "gzip CRC32 校验失败";
        return false;
    }
    return true;
}

bool decompress_payload(const std::uint8_t* src, std::size_t len, std::uint8_t comp,
                        std::vector<std::uint8_t>& out, std::string& err) {
    out.clear();
    switch (comp) {
    case 3:
        if (src == nullptr) {
            if (len != 0) {
                err = "压缩类型 none 但载荷为空指针";
                return false;
            }
            return true;
        }
        try {
            out.assign(src, src + len);
        } catch (...) {
            err = "内存不足";
            return false;
        }
        return true;
    case 2:
        return inflate_zlib(src, len, out, err);
    case 1:
        return gzip_decompress(src, len, out, err);
    default:
        err = "不支持的压缩类型";
        return false;
    }
}

bool gzip_compress(const std::vector<std::uint8_t>& in, std::vector<std::uint8_t>& out,
                   std::string& err) {
    out.clear();
    static const std::uint8_t kEmpty = 0;
    const std::uint8_t* src = in.empty() ? &kEmpty : in.data();
    std::size_t deflated_len = 0;
    void* heap = tdefl_compress_mem_to_heap(src, in.size(), &deflated_len, 0);
    if (heap == nullptr) {
        err = "deflate 压缩失败";
        return false;
    }
    try {
        // gzip member：10 字节头（mtime=0, OS=255）+ raw deflate + CRC32/ISIZE（小端）。
        out.reserve(10U + deflated_len + 8U);
        out.push_back(0x1FU);
        out.push_back(0x8BU);
        out.push_back(0x08U);  // CM = deflate
        out.push_back(0x00U);  // FLG
        out.push_back(0x00U);  // MTIME 0..3
        out.push_back(0x00U);
        out.push_back(0x00U);
        out.push_back(0x00U);
        out.push_back(0x00U);  // XFL
        out.push_back(0xFFU);  // OS = unknown
        const auto* deflated = static_cast<const std::uint8_t*>(heap);
        out.insert(out.end(), deflated, deflated + deflated_len);
    } catch (...) {
        mz_free(heap);
        out.clear();
        err = "内存不足";
        return false;
    }
    mz_free(heap);
    const std::uint32_t crc = static_cast<std::uint32_t>(
        mz_crc32(MZ_CRC32_INIT, in.data(), in.size()));
    std::uint8_t tail[8];
    put_le32(tail, crc);
    put_le32(tail + 4, static_cast<std::uint32_t>(in.size() & 0xFFFFFFFFU));
    try {
        out.insert(out.end(), tail, tail + 8);
    } catch (...) {
        out.clear();
        err = "内存不足";
        return false;
    }
    return true;
}

bool zlib_compress(const std::vector<std::uint8_t>& in, std::vector<std::uint8_t>& out,
                   std::string& err) {
    out.clear();
    const mz_ulong bound = mz_compressBound(static_cast<mz_ulong>(in.size()));
    if (bound == 0) {
        err = "zlib 压缩失败；" + std::string("无法分配输出缓冲");
        return false;
    }
    try {
        out.resize(static_cast<std::size_t>(bound));
    } catch (...) {
        err = "内存不足";
        return false;
    }
    mz_ulong out_len = bound;
    const int rc = mz_compress2(out.data(), &out_len, in.data(),
                                static_cast<mz_ulong>(in.size()), 6);
    if (rc != MZ_OK) {
        out.clear();
        err = "zlib 压缩失败";
        return false;
    }
    out.resize(static_cast<std::size_t>(out_len));
    return true;
}

}  // namespace mc_nbt
